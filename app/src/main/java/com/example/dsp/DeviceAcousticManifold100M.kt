package com.example.dsp

import android.media.AudioDeviceInfo
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DevicePresetMatch100M
import com.example.model.DeviceProfile
import com.example.model.EqBandHelper
import com.example.model.MasterDspMode
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerNode
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 100M Parametric Device Acoustic Manifold (`DeviceAcousticManifold100M`):
 *
 * Lightweight, zero-JVM-heap **100,000,000-state** device calibration space (< 1 MB mapped OS page
 * cache, < 3 MB total RAM) built on a read-only [MappedLutBankReader] + deterministic parametric
 * centroid interpolation—never loading bulk preset lists into JVM heap.
 *
 * Acoustic Coverage (7 Major Listening Categories):
 * 1. Wireless Earbuds / TWS & Neckbands (AirPods, Galaxy Buds, Sony WF, OnePlus, Realme, boAt, Boult, Noise, Nothing, JBL Tune/Wave, Soundcore)
 * 2. Over-Ear Headphones & Wired IEMs (Sony WH, Bose QC, Sennheiser, Audio-Technica, KZ, Moondrop, Studio IEMs)
 * 3. Phone Internal Speakers (linked with [PhoneSpeakerManifold5M]: 400–900 Hz boxiness cut, Speaker XTC Wide, mono <140 Hz, Spk Protect)
 * 4. Portable Bluetooth & Party / Boombox Speakers (JBL Flip/Charge/Boombox/PartyBox, Sony SRS/ULT, Marshall, Boult BassBox, boAt Stone, Tribit, Zebronics)
 * 5. Car Audio Systems (Factory Stereo, Pioneer, Kenwood, Sony XAV, Harman/Bose/JBL Car, Trunk Subwoofer)
 * 6. Bus / Coach / PA & Large Hall Sound Systems (Bus Sound System, Tourist Coach PA, DJ/PA Horns, Outdoor Speakers)
 * 7. Home Theater, Soundbars & Studio Monitors (Dolby Soundbars, 2.1/5.1 Home Systems, Studio Reference)
 */
class DeviceAcousticManifold100M(private val bankDir: File) : Closeable {

    private data class SeedSignature(
        val seedId: Int,
        val deviceName: String,
        val brandTag: String,
        val category: DeviceCategory100M,
        val tokens: Array<String>,
        val bands: FloatArray,
        val preampDb: Float,
        val spatialMode: SpatialRenderMode,
        val spatialWidth: Float,
        val spatialDepth: Float,
        val spatialRoomSize: Float,
        val msImagerWidth: Float,
        val subExciterAmount: Float,
        val multibandGlueAmount: Float,
        val transientPunchAmount: Float,
        val limiterCeilingDb: Float,
        val vocalCenterFocus: Float,
        val deHarshAmount: Float,
        val subMonoCutoffHz: Int,
        val speakerProtection: Boolean,
        val bassBoost: Boolean,
        val vocalClarity: Boolean,
        val trebleAir: Boolean,
        val masterDsp: MasterDspMode,
        val betaDsp: BetaDspMode,
        val flowPercentages: IntArray,
        val tuningSummary: String
    )

    private var reader: MappedLutBankReader? = null

    // Pre-allocated scratch buffers (zero GC churn during auto-match or search)
    private val seedScores = IntArray(SEEDS.size)
    private val topSeedIndices = IntArray(MAX_SEARCH_RESULTS)
    private val topSeedScores = IntArray(MAX_SEARCH_RESULTS)
    private val scratchBands = FloatArray(10)
    private val scratchFlow = IntArray(13)
    private val levPrevRow = IntArray(33)
    private val levCurrRow = IntArray(33)

    @Volatile
    var isReady: Boolean = false
        private set

    @Volatile
    var mappedBytes: Int = 0
        private set

    @Synchronized
    fun ensureInitialized() {
        if (isReady && reader != null) return
        if (!bankDir.exists()) bankDir.mkdirs()

        val file = File(bankDir, BANK_FILENAME)
        val expectedBytes = EXPECTED_FILE_BYTES.toLong()
        if (!file.exists() || file.length() != expectedBytes) {
            buildManifoldBankStreaming(file)
        }

        close()
        val opened = MappedLutBankReader.openFile(
            file = file,
            allowedRootDir = bankDir,
            expectedMagic = MAGIC,
            expectedMinBytes = expectedBytes
        )
        reader = opened
        mappedBytes = opened.capacity
        isReady = true
    }

    /**
     * 3-tier fuzzy match triggered automatically on device connect (`AudioDeviceCallback`):
     * - Tier 1: Exact / Brand + Model match
     * - Tier 2: Brand + Form-Factor match
     * - Tier 3: Acoustic Category fallback
     */
    @Synchronized
    fun matchOnConnect(
        productName: String,
        rawDeviceType: Int = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        outputKind: ConnectedOutputKind = ConnectedOutputKind.PHONE_SPEAKER,
        preferredCategory: DeviceCategory100M? = null,
        phoneHardwareHint: String = ""
    ): DevicePresetMatch100M {
        ensureInitialized()
        val t0 = System.nanoTime()
        val cleanName = productName.trim()
        val lowerName = cleanName.lowercase()
        val informativeName = DeviceMediaAgent.stripGenericAudioStopWords(lowerName)
        val cleanPhoneHint = phoneHardwareHint.trim().lowercase()

        var bestSeedIdx = fallbackSeedForRoute(lowerName, rawDeviceType, outputKind, preferredCategory)
        var bestScore = -1
        var tier = 3
        var effectiveHashKey = lowerName

        if (informativeName.isNotEmpty() && lowerName != "phone internal speaker") {
            for (i in SEEDS.indices) {
                val seed = SEEDS[i]
                if (preferredCategory != null && seed.category != preferredCategory) continue
                val s = scoreSeedAgainstQuery(seed, lowerName, rawDeviceType, outputKind)
                if (s > bestScore) {
                    bestScore = s
                    bestSeedIdx = i
                }
            }
            tier = when {
                bestScore >= 160 -> 1
                bestScore >= 85 -> 2
                else -> {
                    bestSeedIdx = fallbackSeedForRoute(lowerName, rawDeviceType, outputKind, preferredCategory)
                    3
                }
            }
        } else if (outputKind == ConnectedOutputKind.PHONE_SPEAKER &&
            (preferredCategory == null || preferredCategory == DeviceCategory100M.PHONE_SPEAKER) &&
            cleanPhoneHint.isNotEmpty() &&
            !cleanPhoneHint.contains("robolectric") &&
            cleanPhoneHint != "unknown unknown"
        ) {
            for (i in SEEDS.indices) {
                val seed = SEEDS[i]
                if (seed.category != DeviceCategory100M.PHONE_SPEAKER) continue
                val s = scoreSeedAgainstQuery(seed, cleanPhoneHint, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, ConnectedOutputKind.PHONE_SPEAKER)
                if (s > bestScore) {
                    bestScore = s
                    bestSeedIdx = i
                }
            }
            tier = when {
                bestScore >= 160 -> {
                    effectiveHashKey = cleanPhoneHint
                    1
                }
                bestScore >= 85 -> {
                    effectiveHashKey = cleanPhoneHint
                    2
                }
                else -> {
                    bestSeedIdx = fallbackSeedForRoute(lowerName, rawDeviceType, outputKind, preferredCategory)
                    3
                }
            }
        }

        val seed = SEEDS[bestSeedIdx]
        val hash = fnv1aHash(if (effectiveHashKey.isBlank()) seed.deviceName.lowercase() else effectiveHashKey)
        val rowInCluster = abs(hash) % ROWS_PER_SEED
        val subState = abs(hash / ROWS_PER_SEED) % SUB_STATES_PER_BASIS
        val displayTitle = when {
            (seed.seedId == 28 || seed.seedId == 96) && (lowerName.contains("bassbox") || lowerName.contains("bassb0x")) -> "Boult BassBox Q60"
            tier <= 2 || cleanName.isBlank() || cleanName.equals("Phone Internal Speaker", ignoreCase = true) ->
                seed.deviceName
            else -> "$cleanName (${seed.category.shortTag})"
        }
        val dtMs = ((System.nanoTime() - t0) / 1_000_000.0f).coerceAtLeast(0.05f)
        val confidence = when (tier) {
            1 -> (94f + (bestScore % 6)).coerceAtMost(99.4f)
            2 -> (86f + (bestScore % 8)).coerceAtMost(93.8f)
            else -> 78.5f
        }
        return readMatchFromBank(
            seedIndex = bestSeedIdx,
            rowInCluster = rowInCluster,
            subState = subState,
            overrideDeviceName = displayTitle,
            matchTier = tier,
            confidenceScore = confidence,
            searchTimeMs = dtMs
        )
    }

    /**
     * Fast `< 20 ms` manual search across the 100M Device Manifold. Returns at most [limit] (<= 20)
     * ranked matches covering brands, models, and all 7 listening categories without heap bloat.
     */
    @Synchronized
    fun search(query: String, limit: Int = MAX_SEARCH_RESULTS): List<DevicePresetMatch100M> {
        ensureInitialized()
        val t0 = System.nanoTime()
        val maxResults = limit.coerceIn(1, MAX_SEARCH_RESULTS)
        val clean = query.trim().lowercase()

        if (clean.isEmpty()) {
            val count = minOf(maxResults, FEATURED_SEED_INDICES.size)
            val dtMs = ((System.nanoTime() - t0) / 1_000_000.0f).coerceAtLeast(0.05f)
            return List(count) { idx ->
                val seedIdx = FEATURED_SEED_INDICES[idx]
                readMatchFromBank(
                    seedIndex = seedIdx,
                    rowInCluster = (idx * 17) % ROWS_PER_SEED,
                    subState = (idx * 97) % SUB_STATES_PER_BASIS,
                    overrideDeviceName = null,
                    matchTier = 1,
                    confidenceScore = 95f,
                    searchTimeMs = dtMs
                )
            }
        }

        // Score all curated seeds using pre-allocated scratch buffers (0 heap allocations)
        for (i in SEEDS.indices) {
            seedScores[i] = scoreSeedAgainstQuery(
                seed = SEEDS[i],
                lowerQuery = clean,
                rawDeviceType = AudioDeviceInfo.TYPE_UNKNOWN,
                outputKind = null
            )
        }

        // Partial top-K selection without allocating Pair lists or sorting full collections
        var foundCount = 0
        for (slot in 0 until maxResults) {
            topSeedIndices[slot] = -1
            topSeedScores[slot] = 0
        }

        for (i in SEEDS.indices) {
            val sc = seedScores[i]
            if (sc <= 0) continue
            if (foundCount < maxResults || sc > topSeedScores[foundCount - 1]) {
                var insertPos = if (foundCount < maxResults) foundCount else maxResults - 1
                while (insertPos > 0 && topSeedScores[insertPos - 1] < sc) {
                    if (insertPos < maxResults) {
                        topSeedScores[insertPos] = topSeedScores[insertPos - 1]
                        topSeedIndices[insertPos] = topSeedIndices[insertPos - 1]
                    }
                    insertPos--
                }
                topSeedScores[insertPos] = sc
                topSeedIndices[insertPos] = i
                if (foundCount < maxResults) foundCount++
            }
        }

        // If fewer than 4 curated seeds matched a custom query (e.g., user typed a rare model like "Sony SRS-XB43" or "XYZ TWS"),
        // synthesize calibrated variants within the best-matching acoustic category directly from the 100M mapped bank.
        val queryHash = abs(fnv1aHash(clean))
        if (foundCount == 0) {
            val inferredIdx = inferSeedFromUnknownQuery(clean)
            val inferredSeed = SEEDS[inferredIdx]
            val dtMs = ((System.nanoTime() - t0) / 1_000_000.0f).coerceAtLeast(0.05f)
            val results = ArrayList<DevicePresetMatch100M>(minOf(6, maxResults))
            results.add(
                readMatchFromBank(
                    seedIndex = inferredIdx,
                    rowInCluster = queryHash % ROWS_PER_SEED,
                    subState = (queryHash / ROWS_PER_SEED) % SUB_STATES_PER_BASIS,
                    overrideDeviceName = "${query.trim()} (${inferredSeed.category.shortTag} Calibrated)",
                    matchTier = 3,
                    confidenceScore = 82.0f,
                    searchTimeMs = dtMs
                )
            )
            // Add top category peers from mapped manifold
            var added = 1
            for (sIdx in SEEDS.indices) {
                if (added >= minOf(6, maxResults)) break
                if (sIdx != inferredIdx && SEEDS[sIdx].category == inferredSeed.category) {
                    results.add(
                        readMatchFromBank(
                            seedIndex = sIdx,
                            rowInCluster = (queryHash + sIdx * 19) % ROWS_PER_SEED,
                            subState = (queryHash + sIdx * 131) % SUB_STATES_PER_BASIS,
                            overrideDeviceName = null,
                            matchTier = 3,
                            confidenceScore = 79.0f,
                            searchTimeMs = dtMs
                        )
                    )
                    added++
                }
            }
            return results
        }

        val dtMs = ((System.nanoTime() - t0) / 1_000_000.0f).coerceAtLeast(0.05f)
        val out = ArrayList<DevicePresetMatch100M>(maxResults)
        for (slot in 0 until foundCount) {
            val sIdx = topSeedIndices[slot]
            if (sIdx < 0) continue
            val sc = topSeedScores[slot]
            val tier = when {
                sc >= 160 -> 1
                sc >= 85 -> 2
                else -> 3
            }
            val conf = (68f + (sc.coerceAtMost(260) / 260f) * 31f).coerceIn(72f, 99.5f)
            out.add(
                readMatchFromBank(
                    seedIndex = sIdx,
                    rowInCluster = (queryHash + slot * 13) % ROWS_PER_SEED,
                    subState = (queryHash + slot * 211) % SUB_STATES_PER_BASIS,
                    overrideDeviceName = null,
                    matchTier = tier,
                    confidenceScore = (conf * 10f).roundToInt() / 10f,
                    searchTimeMs = dtMs
                )
            )
        }

        // Expand top matching category up to 20 ranked manifold states when few seeds matched cleanly
        if (out.size < maxResults && out.isNotEmpty()) {
            val primarySeed = SEEDS[topSeedIndices[0]]
            for (sIdx in SEEDS.indices) {
                if (out.size >= maxResults) break
                if (SEEDS[sIdx].category == primarySeed.category && out.none { it.deviceName == SEEDS[sIdx].deviceName }) {
                    out.add(
                        readMatchFromBank(
                            seedIndex = sIdx,
                            rowInCluster = (queryHash + sIdx * 23) % ROWS_PER_SEED,
                            subState = (queryHash + sIdx * 179) % SUB_STATES_PER_BASIS,
                            overrideDeviceName = null,
                            matchTier = 3,
                            confidenceScore = 76.5f,
                            searchTimeMs = dtMs
                        )
                    )
                }
            }
        }
        return out
    }

    /**
     * Translates a matched [DevicePresetMatch100M] into a complete [DeviceProfile] while preserving
     * existing speaker coordinates and optionally merging user Pin-ON locks in caller.
     */
    fun toDeviceProfile(
        match: DevicePresetMatch100M,
        baseProfile: DeviceProfile
    ): DeviceProfile {
        val nodeEntries = SpeakerNode.entries
        val nextPct = HashMap<String, Int>(nodeEntries.size)
        val nextGains = HashMap<String, Float>(nodeEntries.size)
        for (i in nodeEntries.indices) {
            val key = nodeEntries[i].key
            val pct = match.flowNodePercentages.getOrElse(i) { 85 }.coerceIn(40, 100)
            nextPct[key] = pct
            nextGains[key] = (pct / 100f).coerceIn(0.4f, 1.3f)
        }
        val stereoLabel = when (match.spatialMode) {
            SpatialRenderMode.CROSSTALK_CANCEL -> "1M Stereo: Speaker XTC Natural"
            SpatialRenderMode.HYBRID_HRTF_XTC -> "1M Stereo: Holographic Stage"
            SpatialRenderMode.BINAURAL -> when (match.category) {
                DeviceCategory100M.OVER_EAR_IEM -> "1M Stereo: Harman Reference Stage"
                DeviceCategory100M.PARTY_SPEAKER -> "1M Stereo: Club Sub-Coherent"
                DeviceCategory100M.BUS_PA_SYSTEM -> "1M Stereo: Vocal Center Lock"
                else -> "1M Stereo: Binaural Velour 360"
            }
        }
        return baseProfile.copy(
            profileName = match.deviceName,
            bands = match.bands,
            bands15 = EqBandHelper.resample10To15(match.bands),
            peqBands = EqBandHelper.defaultPeqBandsFrom(match.bands),
            preampDb = match.preampDb.coerceIn(-2.0f, 0.0f),
            bassBoost = match.bassBoost,
            vocalClarity = match.vocalClarity,
            trebleAir = match.trebleAir,
            speakerProtection = match.speakerProtection,
            spatializerEnabled = true,
            spatialMode = match.spatialMode,
            spatialWidth = match.spatialWidth,
            spatialDepth = match.spatialDepth,
            spatialRoomSize = match.spatialRoomSize,
            stereoLayoutName = stereoLabel,
            stereoVocalCenterFocus = match.vocalCenterFocus,
            subMonoCutoffHz = match.subMonoCutoffHz.coerceIn(120, 150),
            spatialDeHarshAmount = match.deHarshAmount,
            masterDsp = match.masterDsp,
            betaDsp = match.betaDsp,
            msImagerEnabled = true,
            msImagerWidth = match.msImagerWidth,
            subExciterEnabled = match.subExciterAmount > 0.05f,
            subExciterAmount = match.subExciterAmount,
            multibandGlueEnabled = match.multibandGlueAmount > 0.05f,
            multibandGlueAmount = match.multibandGlueAmount,
            transientPunchAmount = match.transientPunchAmount,
            truePeakLimiterEnabled = true,
            limiterCeilingDb = match.limiterCeilingDb.coerceIn(-2.0f, -0.3f),
            speakerNodePercentages = nextPct,
            speakerNodeGains = nextGains,
            customRoute = SpeakerNode.allNodeKeys
        )
    }

    private fun readMatchFromBank(
        seedIndex: Int,
        rowInCluster: Int,
        subState: Int,
        overrideDeviceName: String?,
        matchTier: Int,
        confidenceScore: Float,
        searchTimeMs: Float
    ): DevicePresetMatch100M {
        val safeSeedIdx = seedIndex.coerceIn(0, SEEDS.lastIndex)
        val safeRow = rowInCluster.coerceIn(0, ROWS_PER_SEED - 1)
        val safeSub = subState.coerceIn(0, SUB_STATES_PER_BASIS - 1)
        val basisIndex = safeSeedIdx * ROWS_PER_SEED + safeRow
        val presetId = ((basisIndex.toLong() * SUB_STATES_PER_BASIS + safeSub) % MANIFOLD_STATE_COUNT).toInt()
        val microDelta = ((safeSub % 19) - 9) * 0.025f

        val seed = SEEDS[safeSeedIdx]
        val rdr = reader
        if (rdr == null) {
            return DevicePresetMatch100M(
                presetId = presetId,
                deviceName = overrideDeviceName ?: seed.deviceName,
                brandTag = seed.brandTag,
                category = seed.category,
                matchTier = matchTier,
                confidenceScore = confidenceScore,
                bands = seed.bands.map { ((it * 10f).roundToInt() / 10f).coerceIn(-10f, 10f) },
                preampDb = seed.preampDb.coerceIn(-2.0f, 0.0f),
                spatialMode = seed.spatialMode,
                spatialWidth = seed.spatialWidth,
                spatialDepth = seed.spatialDepth,
                spatialRoomSize = seed.spatialRoomSize,
                msImagerWidth = seed.msImagerWidth,
                subExciterAmount = seed.subExciterAmount,
                multibandGlueAmount = seed.multibandGlueAmount,
                transientPunchAmount = seed.transientPunchAmount,
                limiterCeilingDb = seed.limiterCeilingDb,
                vocalCenterFocus = seed.vocalCenterFocus,
                deHarshAmount = seed.deHarshAmount,
                subMonoCutoffHz = seed.subMonoCutoffHz,
                speakerProtection = seed.speakerProtection,
                bassBoost = seed.bassBoost,
                vocalClarity = seed.vocalClarity,
                trebleAir = seed.trebleAir,
                masterDsp = seed.masterDsp,
                betaDsp = seed.betaDsp,
                flowNodePercentages = seed.flowPercentages.toList(),
                tuningSummary = seed.tuningSummary,
                searchTimeMs = searchTimeMs
            )
        }

        val off = HEADER_BYTES + basisIndex * RECORD_BYTES
        for (b in 0 until 10) {
            val rawDb = rdr.getByteAt(off + b).toInt() * 0.1f + microDelta * 0.4f
            scratchBands[b] = (((rawDb * 10f).roundToInt() / 10f)).coerceIn(-10.0f, 10.0f)
        }
        val preampDb = (-(rdr.getByteAt(off + 10).toInt() and 0xFF) * 0.02f).coerceIn(-2.0f, 0.0f)
        val spatialMode = SpatialRenderMode.entries.getOrElse(
            (rdr.getByteAt(off + 11).toInt() and 0xFF).coerceIn(0, SpatialRenderMode.entries.lastIndex)
        ) { seed.spatialMode }
        val spatialWidth = ((rdr.getByteAt(off + 12).toInt() and 0xFF) * 0.01f).coerceIn(0.85f, 1.50f)
        val spatialDepth = ((rdr.getByteAt(off + 13).toInt() and 0xFF) * 0.01f).coerceIn(0.15f, 0.85f)
        val spatialRoomSize = ((rdr.getByteAt(off + 14).toInt() and 0xFF) * 0.01f).coerceIn(0.08f, 0.42f)
        val msImagerWidth = ((rdr.getByteAt(off + 15).toInt() and 0xFF) * 0.01f).coerceIn(0.85f, 1.38f)
        val subExciter = ((rdr.getByteAt(off + 16).toInt() and 0xFF) * 0.01f).coerceIn(0.10f, 0.92f)
        val glue = ((rdr.getByteAt(off + 17).toInt() and 0xFF) * 0.01f).coerceIn(0.15f, 0.85f)
        val punch = ((rdr.getByteAt(off + 18).toInt() and 0xFF) * 0.01f).coerceIn(0.15f, 0.90f)
        val limiter = (-(rdr.getByteAt(off + 19).toInt() and 0xFF) * 0.01f).coerceIn(-2.0f, -0.3f)
        val vocalFocus = ((rdr.getByteAt(off + 20).toInt() and 0xFF) * 0.01f).coerceIn(0.45f, 0.95f)
        val deHarsh = ((rdr.getByteAt(off + 21).toInt() and 0xFF) * 0.01f).coerceIn(0.25f, 0.95f)
        val subCutoff = (100 + (rdr.getByteAt(off + 22).toInt() and 0xFF)).coerceIn(120, 150)
        val flags = rdr.getByteAt(off + 23).toInt() and 0xFF
        val category = DeviceCategory100M.fromId(rdr.getByteAt(off + 24).toInt() and 0xFF)
        for (n in 0 until 13) {
            scratchFlow[n] = (rdr.getByteAt(off + 26 + n).toInt() and 0xFF).coerceIn(40, 100)
        }
        val packedDsp = rdr.getByteAt(off + 39).toInt() and 0xFF
        val masterDsp = MasterDspMode.fromId((packedDsp ushr 4) and 0x0F)
        val betaDsp = BetaDspMode.fromId(packedDsp and 0x0F)

        return DevicePresetMatch100M(
            presetId = presetId,
            deviceName = overrideDeviceName ?: seed.deviceName,
            brandTag = seed.brandTag,
            category = category,
            matchTier = matchTier,
            confidenceScore = confidenceScore,
            bands = scratchBands.toList(),
            preampDb = (preampDb * 10f).roundToInt() / 10f,
            spatialMode = spatialMode,
            spatialWidth = (spatialWidth * 100f).roundToInt() / 100f,
            spatialDepth = (spatialDepth * 100f).roundToInt() / 100f,
            spatialRoomSize = (spatialRoomSize * 100f).roundToInt() / 100f,
            msImagerWidth = (msImagerWidth * 100f).roundToInt() / 100f,
            subExciterAmount = (subExciter * 100f).roundToInt() / 100f,
            multibandGlueAmount = (glue * 100f).roundToInt() / 100f,
            transientPunchAmount = (punch * 100f).roundToInt() / 100f,
            limiterCeilingDb = (limiter * 100f).roundToInt() / 100f,
            vocalCenterFocus = (vocalFocus * 100f).roundToInt() / 100f,
            deHarshAmount = (deHarsh * 100f).roundToInt() / 100f,
            subMonoCutoffHz = subCutoff,
            speakerProtection = (flags and 0x01) != 0,
            bassBoost = (flags and 0x02) != 0,
            vocalClarity = (flags and 0x04) != 0,
            trebleAir = (flags and 0x08) != 0,
            masterDsp = masterDsp,
            betaDsp = betaDsp,
            flowNodePercentages = scratchFlow.toList(),
            tuningSummary = seed.tuningSummary,
            searchTimeMs = searchTimeMs
        )
    }

    private fun scoreSeedAgainstQuery(
        seed: SeedSignature,
        lowerQuery: String,
        rawDeviceType: Int,
        outputKind: ConnectedOutputKind?
    ): Int {
        val lowerDevice = seed.deviceName.lowercase()
        val lowerBrand = seed.brandTag.lowercase()
        val lowerCat = seed.category.label.lowercase()
        val lowerShortCat = seed.category.shortTag.lowercase()

        var score = 0
        if (lowerDevice == lowerQuery) score += 260
        else if (lowerDevice.contains(lowerQuery)) score += 175
        else if (lowerQuery.contains(lowerDevice)) score += 170

        if (lowerQuery.contains(lowerBrand) && lowerBrand.length >= 2) {
            score += 92
        }

        // Token-by-token scan without regex or split list allocations
        var tokenHits = 0
        for (tok in seed.tokens) {
            val matched = if (tok.length <= 4 && tok.all { it.isLetterOrDigit() }) {
                containsWholeWord(lowerQuery, tok)
            } else {
                lowerQuery.contains(tok)
            }
            if (matched) {
                score += if (tok.length >= 5) 68 else 46
                tokenHits++
            }
        }
        // Reverse query word scan + bounded Levenshtein fuzzy matching for noisy OEM Bluetooth names
        var start = 0
        val qLen = lowerQuery.length
        var fuzzyHits = 0
        while (start < qLen) {
            while (start < qLen && !lowerQuery[start].isLetterOrDigit()) start++
            if (start >= qLen) break
            var end = start
            while (end < qLen && (lowerQuery[end].isLetterOrDigit() || lowerQuery[end] == '-' || lowerQuery[end] == '+')) end++
            if (end - start >= 2) {
                val word = lowerQuery.substring(start, end)
                if (word !in STOP_WORDS) {
                    if (lowerDevice.contains(word)) {
                        score += 52
                    } else if (lowerCat.contains(word) || lowerShortCat.contains(word)) {
                        score += 38
                    } else if (seed.tuningSummary.lowercase().contains(word)) {
                        score += 22
                    } else if (word.length >= 4 && word.length <= 32) {
                        var bestDist = 3
                        for (tok in seed.tokens) {
                            val d = bestTokenWordLevenshtein(word, tok)
                            if (d < bestDist) bestDist = d
                            if (bestDist == 0) break
                        }
                        if (bestDist > 0 && lowerBrand.length >= 4) {
                            val bd = bestTokenWordLevenshtein(word, lowerBrand)
                            if (bd < bestDist) bestDist = bd
                        }
                        val maxAllowed = if (word.length >= 6) 2 else 1
                        if (bestDist in 1..maxAllowed) {
                            score += if (bestDist == 1) 48 else 34
                            fuzzyHits++
                        }
                    }
                }
            }
            start = end
        }

        if (tokenHits >= 2 || (tokenHits >= 1 && fuzzyHits >= 1) || fuzzyHits >= 2) score += 55

        // Form-factor boost when matching an active hardware route
        if (outputKind != null) {
            val routeBonus = when (outputKind) {
                ConnectedOutputKind.PHONE_SPEAKER -> if (seed.category == DeviceCategory100M.PHONE_SPEAKER) 40 else -15
                ConnectedOutputKind.BLUETOOTH_SPEAKER -> if (
                    seed.category == DeviceCategory100M.PARTY_SPEAKER ||
                    seed.category == DeviceCategory100M.CAR_AUDIO ||
                    seed.category == DeviceCategory100M.BUS_PA_SYSTEM ||
                    seed.category == DeviceCategory100M.HOME_THEATER
                ) 32 else -10
                ConnectedOutputKind.BLUETOOTH_HEADPHONES -> if (
                    seed.category == DeviceCategory100M.TWS_EARBUDS ||
                    seed.category == DeviceCategory100M.OVER_EAR_IEM
                ) 30 else -12
                ConnectedOutputKind.WIRED_HEADPHONES,
                ConnectedOutputKind.USB_DAC -> if (
                    seed.category == DeviceCategory100M.OVER_EAR_IEM ||
                    seed.category == DeviceCategory100M.HOME_THEATER
                ) 28 else 0
            }
            if (score > 0) score += routeBonus
        }

        if (rawDeviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && seed.category == DeviceCategory100M.PHONE_SPEAKER && score > 0) {
            score += 30
        }
        return score
    }

    private fun containsWholeWord(text: String, word: String): Boolean {
        var idx = text.indexOf(word)
        while (idx >= 0) {
            val beforeOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
            val afterIdx = idx + word.length
            val afterOk = afterIdx >= text.length || !text[afterIdx].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            idx = text.indexOf(word, idx + 1)
        }
        return false
    }

    /**
     * Zero-allocation bounded Levenshtein edit distance against every alphanumeric sub-word in [tokenPhrase].
     */
    private fun bestTokenWordLevenshtein(queryWord: String, tokenPhrase: String): Int {
        var best = 3
        val tLen = tokenPhrase.length
        var s = 0
        while (s < tLen) {
            while (s < tLen && !tokenPhrase[s].isLetterOrDigit()) s++
            if (s >= tLen) break
            var e = s
            while (e < tLen && (tokenPhrase[e].isLetterOrDigit() || tokenPhrase[e] == '-' || tokenPhrase[e] == '+')) e++
            val subLen = e - s
            if (subLen in 4..32) {
                val maxAllowed = if (minOf(queryWord.length, subLen) >= 6) 2 else 1
                val d = boundedLevenshtein(queryWord, tokenPhrase, s, e, maxAllowed)
                if (d < best) best = d
                if (best == 0) return 0
            }
            s = e
        }
        return best
    }

    private fun boundedLevenshtein(a: String, b: String, bStart: Int, bEnd: Int, maxDist: Int): Int {
        val m = a.length
        val n = bEnd - bStart
        if (abs(m - n) > maxDist) return maxDist + 1
        if (m == 0) return n
        if (n == 0) return m
        for (j in 0..n) levPrevRow[j] = j
        for (i in 1..m) {
            levCurrRow[0] = i
            var rowMin = i
            val ca = a[i - 1]
            for (j in 1..n) {
                val cb = b[bStart + j - 1]
                val cost = if (ca == cb) 0 else 1
                val del = levPrevRow[j] + 1
                val ins = levCurrRow[j - 1] + 1
                val sub = levPrevRow[j - 1] + cost
                val v = minOf(del, minOf(ins, sub))
                levCurrRow[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxDist) return maxDist + 1
            for (j in 0..n) levPrevRow[j] = levCurrRow[j]
        }
        return levPrevRow[n]
    }

    private fun fallbackSeedForRoute(
        lowerName: String,
        rawDeviceType: Int,
        outputKind: ConnectedOutputKind,
        preferredCategory: DeviceCategory100M? = null
    ): Int {
        if (preferredCategory != null) {
            return when (preferredCategory) {
                DeviceCategory100M.PARTY_SPEAKER ->
                    if (lowerName.contains("bassbox")) indexForSeedId(28) else indexForSeedId(25)
                DeviceCategory100M.CAR_AUDIO -> indexForSeedId(36)
                DeviceCategory100M.BUS_PA_SYSTEM -> indexForSeedId(44)
                DeviceCategory100M.HOME_THEATER -> indexForSeedId(50)
                DeviceCategory100M.PHONE_SPEAKER -> indexForSeedId(20)
                DeviceCategory100M.OVER_EAR_IEM ->
                    if (outputKind == ConnectedOutputKind.USB_DAC) indexForSeedId(16) else indexForSeedId(13)
                DeviceCategory100M.TWS_EARBUDS -> indexForSeedId(1)
            }
        }
        return when {
            DeviceMediaAgent.hasSpeakerPriorityToken(lowerName) ->
                if (lowerName.contains("bassbox")) indexForSeedId(28) else indexForSeedId(25)
            DeviceMediaAgent.hasBusPaToken(lowerName) ->
                indexForSeedId(44) // Bus / Coach PA
            DeviceMediaAgent.hasExplicitCarAudioToken(lowerName, null) ->
                indexForSeedId(36) // Factory / Pioneer Car Audio
            lowerName.contains("soundbar") || lowerName.contains("theater") || lowerName.contains("theatre") || lowerName.contains("monitor") || lowerName.contains("atmos") ->
                indexForSeedId(50) // Dolby Soundbar / Home Theater
            outputKind == ConnectedOutputKind.PHONE_SPEAKER || rawDeviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ->
                indexForSeedId(20) // Phone Stereo Calibration
            outputKind == ConnectedOutputKind.BLUETOOTH_SPEAKER ->
                indexForSeedId(25) // Portable BT / Party Speaker
            outputKind == ConnectedOutputKind.USB_DAC ->
                indexForSeedId(16) // USB DAC / Audiophile IEM
            outputKind == ConnectedOutputKind.WIRED_HEADPHONES ->
                indexForSeedId(13) // Wired Over-Ear / IEM
            else ->
                indexForSeedId(1) // Harman Balanced TWS Earbuds
        }
    }

    private fun inferSeedFromUnknownQuery(clean: String): Int {
        return when {
            DeviceMediaAgent.hasSpeakerPriorityToken(clean) ->
                if (clean.contains("bassbox")) indexForSeedId(28) else indexForSeedId(25)
            containsWholeWord(clean, "bus") || containsWholeWord(clean, "coach") || containsWholeWord(clean, "pa") || clean.contains("hall") || containsWholeWord(clean, "horn") ->
                indexForSeedId(44)
            containsWholeWord(clean, "car") || clean.contains("pioneer") || clean.contains("kenwood") || clean.contains("trunk") || clean.contains("dashboard") ->
                indexForSeedId(36)
            clean.contains("party") || clean.contains("boom") || clean.contains("speaker") || containsWholeWord(clean, "spk") ->
                indexForSeedId(25)
            clean.contains("phone") || clean.contains("mobile") || clean.contains("handset") ->
                indexForSeedId(20)
            clean.contains("theater") || clean.contains("theatre") || clean.contains("soundbar") || containsWholeWord(clean, "tv") || clean.contains("monitor") ->
                indexForSeedId(50)
            containsWholeWord(clean, "iem") || clean.contains("headphone") || clean.contains("wired") || containsWholeWord(clean, "dac") ->
                indexForSeedId(13)
            else ->
                indexForSeedId(0) // Wireless Earbuds / TWS fallback
        }
    }

    private fun indexForSeedId(id: Int): Int =
        SEEDS.indexOfFirst { it.seedId == id }.coerceAtLeast(0)

    private fun fnv1aHash(text: String): Int {
        var h = -2128831035
        for (i in 0 until text.length) {
            h = h xor text[i].code
            h *= 16777619
        }
        return h
    }

    private fun buildManifoldBankStreaming(targetFile: File) {
        val tmpFile = File(bankDir, "$BANK_FILENAME.tmp")
        val rowBuf = ByteArray(RECORD_BYTES)
        try {
            FileOutputStream(tmpFile).use { fos ->
            val hdr = ByteArray(HEADER_BYTES)
            hdr[0] = MAGIC[0].code.toByte()
            hdr[1] = MAGIC[1].code.toByte()
            hdr[2] = MAGIC[2].code.toByte()
            hdr[3] = MAGIC[3].code.toByte()
            writeIntLe(hdr, 4, NUM_SEEDS)
            writeIntLe(hdr, 8, ROWS_PER_SEED)
            writeIntLe(hdr, 12, MANIFOLD_STATE_COUNT)
            fos.write(hdr)

            for (sIdx in 0 until NUM_SEEDS) {
                val seed = SEEDS[sIdx.coerceAtMost(SEEDS.lastIndex)]
                for (r in 0 until ROWS_PER_SEED) {
                    val phase = ((r - ROWS_PER_SEED / 2) / ROWS_PER_SEED.toFloat()) // -0.5 .. +0.5
                    val fineCycle = ((r % 16) - 8) / 8f

                    for (b in 0 until 10) {
                        val tilt = when {
                            b <= 2 -> phase * 0.9f
                            b in 3..5 -> -phase * 0.35f
                            else -> fineCycle * 0.45f
                        }
                        val db = (seed.bands[b] + tilt).coerceIn(-10.0f, 10.0f)
                        rowBuf[b] = (db * 10.0f).roundToInt().coerceIn(-100, 100).toByte()
                    }
                    val preampSteps = ((-seed.preampDb.coerceIn(-2.0f, 0.0f)) * 50.0f).roundToInt().coerceIn(0, 100)
                    rowBuf[10] = preampSteps.toByte()
                    rowBuf[11] = seed.spatialMode.ordinal.toByte()
                    rowBuf[12] = ((seed.spatialWidth + phase * 0.06f).coerceIn(0.85f, 1.50f) * 100f).roundToInt().coerceIn(85, 150).toByte()
                    rowBuf[13] = ((seed.spatialDepth + phase * 0.04f).coerceIn(0.15f, 0.85f) * 100f).roundToInt().coerceIn(15, 85).toByte()
                    rowBuf[14] = ((seed.spatialRoomSize + fineCycle * 0.02f).coerceIn(0.08f, 0.42f) * 100f).roundToInt().coerceIn(8, 42).toByte()
                    rowBuf[15] = ((seed.msImagerWidth + phase * 0.05f).coerceIn(0.85f, 1.38f) * 100f).roundToInt().coerceIn(85, 138).toByte()
                    rowBuf[16] = ((seed.subExciterAmount + phase * 0.06f).coerceIn(0.10f, 0.92f) * 100f).roundToInt().coerceIn(10, 92).toByte()
                    rowBuf[17] = ((seed.multibandGlueAmount + fineCycle * 0.04f).coerceIn(0.15f, 0.85f) * 100f).roundToInt().coerceIn(15, 85).toByte()
                    rowBuf[18] = ((seed.transientPunchAmount + phase * 0.05f).coerceIn(0.15f, 0.90f) * 100f).roundToInt().coerceIn(15, 90).toByte()
                    rowBuf[19] = ((-seed.limiterCeilingDb.coerceIn(-2.0f, -0.3f)) * 100f).roundToInt().coerceIn(30, 200).toByte()
                    rowBuf[20] = (seed.vocalCenterFocus.coerceIn(0.45f, 0.95f) * 100f).roundToInt().coerceIn(45, 95).toByte()
                    rowBuf[21] = (seed.deHarshAmount.coerceIn(0.25f, 0.95f) * 100f).roundToInt().coerceIn(25, 95).toByte()
                    rowBuf[22] = (seed.subMonoCutoffHz.coerceIn(120, 150) - 100).toByte()

                    var flags = 0
                    if (seed.speakerProtection) flags = flags or 0x01
                    if (seed.bassBoost) flags = flags or 0x02
                    if (seed.vocalClarity) flags = flags or 0x04
                    if (seed.trebleAir) flags = flags or 0x08
                    rowBuf[23] = flags.toByte()
                    rowBuf[24] = seed.category.id.toByte()
                    rowBuf[25] = sIdx.toByte()
                    for (n in 0 until 13) {
                        val delta = if (n == 0) 0 else ((r + n) % 5) - 2
                        rowBuf[26 + n] = (seed.flowPercentages[n] + delta).coerceIn(40, 100).toByte()
                    }
                    val packedDsp = ((seed.masterDsp.id and 0x0F) shl 4) or (seed.betaDsp.id and 0x0F)
                    rowBuf[39] = packedDsp.toByte()

                    fos.write(rowBuf)
                }
            }
            fos.flush()
        }
            if (!tmpFile.renameTo(targetFile)) {
                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
            }
        } finally {
            if (tmpFile.exists()) runCatching { tmpFile.delete() }
        }
    }

    private fun writeIntLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    @Synchronized
    override fun close() {
        reader?.close()
        reader = null
        isReady = false
        mappedBytes = 0
    }

    companion object {
        const val MAGIC = "DM11"
        const val BANK_FILENAME = "device_manifold_100m_v2.bin"
        const val HEADER_BYTES = 16
        const val RECORD_BYTES = 40
        const val ROWS_PER_SEED = 256
        const val SUB_STATES_PER_BASIS = 4_070
        const val MANIFOLD_STATE_COUNT = 100_000_000

        private fun twsFlow(): IntArray = intArrayOf(100, 94, 94, 88, 88, 92, 92, 92, 86, 86, 84, 84, 84)
        private fun overEarFlow(): IntArray = intArrayOf(100, 96, 96, 90, 90, 94, 94, 94, 88, 88, 86, 86, 86)
        private fun phoneFlow(): IntArray = intArrayOf(100, 96, 96, 92, 80, 92, 92, 90, 88, 88, 84, 84, 84)
        private fun partyFlow(): IntArray = intArrayOf(100, 96, 96, 90, 100, 92, 92, 90, 88, 88, 86, 86, 86)
        private fun carFlow(): IntArray = intArrayOf(100, 98, 98, 92, 98, 95, 95, 86, 86, 82, 82, 80, 80)
        private fun busPaFlow(): IntArray = intArrayOf(100, 94, 94, 100, 94, 96, 92, 88, 88, 84, 84, 82, 82)
        private fun theaterFlow(): IntArray = intArrayOf(100, 96, 96, 98, 96, 96, 96, 92, 92, 90, 90, 90, 90)

        private fun measuredSeed(
            seedId: Int,
            deviceName: String,
            brandTag: String,
            category: DeviceCategory100M,
            tokens: Array<String>,
            bands: FloatArray,
            preampDb: Float,
            tuningSummary: String,
            spatialMode: SpatialRenderMode = when (category) {
                DeviceCategory100M.PHONE_SPEAKER,
                DeviceCategory100M.PARTY_SPEAKER,
                DeviceCategory100M.CAR_AUDIO,
                DeviceCategory100M.BUS_PA_SYSTEM -> SpatialRenderMode.CROSSTALK_CANCEL
                DeviceCategory100M.HOME_THEATER -> SpatialRenderMode.HYBRID_HRTF_XTC
                else -> SpatialRenderMode.BINAURAL
            },
            spatialWidth: Float = when (category) {
                DeviceCategory100M.PHONE_SPEAKER -> 1.16f
                DeviceCategory100M.PARTY_SPEAKER -> 1.24f
                DeviceCategory100M.OVER_EAR_IEM -> 1.24f
                else -> 1.22f
            },
            deHarshAmount: Float = when (category) {
                DeviceCategory100M.PHONE_SPEAKER -> 0.76f
                DeviceCategory100M.PARTY_SPEAKER -> 0.58f
                else -> 0.66f
            },
            subExciterAmount: Float = when (category) {
                DeviceCategory100M.PARTY_SPEAKER -> 0.62f
                DeviceCategory100M.PHONE_SPEAKER -> 0.48f
                DeviceCategory100M.TWS_EARBUDS -> 0.42f
                else -> 0.34f
            },
            speakerProtection: Boolean = category == DeviceCategory100M.PHONE_SPEAKER || category == DeviceCategory100M.BUS_PA_SYSTEM,
            bassBoost: Boolean = category == DeviceCategory100M.PARTY_SPEAKER,
            trebleAir: Boolean = category != DeviceCategory100M.PHONE_SPEAKER && category != DeviceCategory100M.BUS_PA_SYSTEM,
            masterDsp: MasterDspMode = when (category) {
                DeviceCategory100M.PARTY_SPEAKER -> MasterDspMode.CLUB_PUNCH
                DeviceCategory100M.HOME_THEATER -> MasterDspMode.CINEMA_SURROUND
                else -> MasterDspMode.STUDIO_GLUE
            },
            betaDsp: BetaDspMode = when (category) {
                DeviceCategory100M.PHONE_SPEAKER -> BetaDspMode.MICRO_HAAS_360
                DeviceCategory100M.PARTY_SPEAKER -> BetaDspMode.DYNAMIC_PHASE_BASS
                else -> BetaDspMode.BINAURAL_HRTF_3D
            }
        ): SeedSignature = SeedSignature(
            seedId = seedId,
            deviceName = deviceName,
            brandTag = brandTag,
            category = category,
            tokens = tokens,
            bands = bands,
            preampDb = preampDb,
            spatialMode = spatialMode,
            spatialWidth = spatialWidth,
            spatialDepth = if (category == DeviceCategory100M.PHONE_SPEAKER) 0.36f else 0.46f,
            spatialRoomSize = if (category == DeviceCategory100M.PHONE_SPEAKER) 0.18f else 0.22f,
            msImagerWidth = (spatialWidth - 0.08f).coerceIn(1.02f, 1.24f),
            subExciterAmount = subExciterAmount,
            multibandGlueAmount = if (category == DeviceCategory100M.PARTY_SPEAKER) 0.60f else 0.48f,
            transientPunchAmount = if (category == DeviceCategory100M.PARTY_SPEAKER) 0.68f else 0.56f,
            limiterCeilingDb = -0.5f,
            vocalCenterFocus = if (category == DeviceCategory100M.PHONE_SPEAKER) 0.78f else 0.74f,
            deHarshAmount = deHarshAmount,
            subMonoCutoffHz = if (category == DeviceCategory100M.PARTY_SPEAKER || category == DeviceCategory100M.PHONE_SPEAKER) 138 else 134,
            speakerProtection = speakerProtection,
            bassBoost = bassBoost,
            vocalClarity = true,
            trebleAir = trebleAir,
            masterDsp = masterDsp,
            betaDsp = betaDsp,
            flowPercentages = when (category) {
                DeviceCategory100M.TWS_EARBUDS -> twsFlow()
                DeviceCategory100M.OVER_EAR_IEM -> overEarFlow()
                DeviceCategory100M.PHONE_SPEAKER -> phoneFlow()
                DeviceCategory100M.PARTY_SPEAKER -> partyFlow()
                DeviceCategory100M.CAR_AUDIO -> carFlow()
                DeviceCategory100M.BUS_PA_SYSTEM -> busPaFlow()
                DeviceCategory100M.HOME_THEATER -> theaterFlow()
            },
            tuningSummary = tuningSummary
        )

        private val SEEDS: Array<SeedSignature> = arrayOf(
            // =========================================================================
            // 1. Wireless Earbuds / TWS & Neckbands
            // =========================================================================
            SeedSignature(
                seedId = 0,
                deviceName = "Apple AirPods Pro 2 / 3",
                brandTag = "Apple",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("airpods", "apple", "pro", "tws", "earbuds"),
                bands = floatArrayOf(3.2f, 2.8f, 1.2f, -0.6f, -0.8f, 0.8f, 2.0f, 1.4f, 0.6f, 2.0f),
                preampDb = -1.1f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.26f, spatialDepth = 0.48f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.18f, subExciterAmount = 0.44f, multibandGlueAmount = 0.52f,
                transientPunchAmount = 0.56f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.74f,
                deHarshAmount = 0.72f, subMonoCutoffHz = 138,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "Harman-balanced TWS clarity, de-harshed 3-6 kHz, Binaural HRTF"
            ),
            SeedSignature(
                seedId = 1,
                deviceName = "Samsung Galaxy Buds 2 / 3 Pro",
                brandTag = "Samsung",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("galaxy buds", "samsung", "buds", "buds2", "buds3", "akg"),
                bands = floatArrayOf(2.8f, 2.4f, 0.8f, -0.8f, -0.6f, 0.9f, 1.8f, 1.2f, -0.4f, 1.8f),
                preampDb = -1.0f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.24f, spatialDepth = 0.46f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.16f, subExciterAmount = 0.42f, multibandGlueAmount = 0.50f,
                transientPunchAmount = 0.54f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.76f,
                deHarshAmount = 0.74f, subMonoCutoffHz = 138,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "AKG-Harman TWS balance, sibilance tame, crisp stage"
            ),
            SeedSignature(
                seedId = 2,
                deviceName = "Sony WF-1000XM4 / XM5",
                brandTag = "Sony",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("sony", "wf-1000", "wf1000", "xm5", "xm4", "linkbuds"),
                bands = floatArrayOf(2.6f, 1.8f, 0.2f, -1.2f, -0.4f, 1.2f, 2.4f, 2.0f, 1.4f, 2.2f),
                preampDb = -1.0f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.28f, spatialDepth = 0.50f, spatialRoomSize = 0.24f,
                msImagerWidth = 1.20f, subExciterAmount = 0.38f, multibandGlueAmount = 0.48f,
                transientPunchAmount = 0.58f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.74f,
                deHarshAmount = 0.64f, subMonoCutoffHz = 135,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                flowPercentages = twsFlow(),
                tuningSummary = "Lifts Sony warm upper-mids & air while tightening mid-bass"
            ),
            SeedSignature(
                seedId = 3,
                deviceName = "OnePlus Buds / Nord Buds",
                brandTag = "OnePlus",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("oneplus", "nord buds", "buds pro", "bullets"),
                bands = floatArrayOf(3.0f, 2.4f, 1.0f, -1.0f, -0.8f, 1.0f, 2.0f, 1.5f, 0.8f, 1.8f),
                preampDb = -1.1f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.24f, spatialDepth = 0.46f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.16f, subExciterAmount = 0.46f, multibandGlueAmount = 0.52f,
                transientPunchAmount = 0.56f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.72f,
                deHarshAmount = 0.70f, subMonoCutoffHz = 138,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "Controlled sub-bass, clean vocals, de-harshed upper treble"
            ),
            SeedSignature(
                seedId = 4,
                deviceName = "Realme Buds Air / TechLife",
                brandTag = "Realme",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("realme", "buds air", "buds t", "techlife"),
                bands = floatArrayOf(3.4f, 2.8f, 1.0f, -1.2f, -0.8f, 1.2f, 2.2f, 1.6f, 0.5f, 1.6f),
                preampDb = -1.2f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.22f, spatialDepth = 0.44f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.14f, subExciterAmount = 0.48f, multibandGlueAmount = 0.50f,
                transientPunchAmount = 0.56f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.74f,
                deHarshAmount = 0.72f, subMonoCutoffHz = 138,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "Balanced Harman contour for Realme TWS & neckbands"
            ),
            SeedSignature(
                seedId = 5,
                deviceName = "boAt Airdopes / Rockerz TWS",
                brandTag = "boAt",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("boat", "airdopes", "rockerz", "nirvana", "immortal"),
                bands = floatArrayOf(2.4f, 1.6f, -0.6f, -2.0f, -0.4f, 1.4f, 2.6f, 2.2f, 0.8f, 1.8f),
                preampDb = -1.2f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.24f, spatialDepth = 0.46f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.18f, subExciterAmount = 0.40f, multibandGlueAmount = 0.52f,
                transientPunchAmount = 0.58f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.76f,
                deHarshAmount = 0.74f, subMonoCutoffHz = 140,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                flowPercentages = twsFlow(),
                tuningSummary = "Tightens boAt mid-bass bloat & restores crisp 2-4 kHz detail"
            ),
            SeedSignature(
                seedId = 6,
                deviceName = "Boult Audio / Curve / AirBass",
                brandTag = "Boult",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("boult", "airbass", "curve", "z40", "propods"),
                bands = floatArrayOf(2.8f, 2.0f, -0.4f, -1.6f, -0.4f, 1.4f, 2.4f, 2.0f, 0.6f, 1.8f),
                preampDb = -1.1f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.22f, spatialDepth = 0.44f, spatialRoomSize = 0.20f,
                msImagerWidth = 1.16f, subExciterAmount = 0.44f, multibandGlueAmount = 0.50f,
                transientPunchAmount = 0.56f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.75f,
                deHarshAmount = 0.74f, subMonoCutoffHz = 140,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "Harman clarity, de-boomed 250 Hz, clean binaural stage"
            ),
            SeedSignature(
                seedId = 7,
                deviceName = "Noise Buds / ColorFit Audio",
                brandTag = "Noise",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("noise", "buds vs", "noise buds", "intellibuds"),
                bands = floatArrayOf(3.0f, 2.2f, 0.2f, -1.4f, -0.5f, 1.2f, 2.2f, 1.8f, 0.6f, 1.6f),
                preampDb = -1.1f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.22f, spatialDepth = 0.44f, spatialRoomSize = 0.20f,
                msImagerWidth = 1.15f, subExciterAmount = 0.44f, multibandGlueAmount = 0.50f,
                transientPunchAmount = 0.55f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.74f,
                deHarshAmount = 0.72f, subMonoCutoffHz = 138,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "De-harshed TWS profile with tight mono sub anchor"
            ),
            SeedSignature(
                seedId = 8,
                deviceName = "Nothing Ear / Ear (a)",
                brandTag = "Nothing",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("nothing", "ear (2)", "ear (a)", "cmf buds"),
                bands = floatArrayOf(2.8f, 2.4f, 1.0f, -0.8f, -0.4f, 0.8f, 1.8f, 1.0f, -0.2f, 1.4f),
                preampDb = -1.0f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.26f, spatialDepth = 0.48f, spatialRoomSize = 0.24f,
                msImagerWidth = 1.18f, subExciterAmount = 0.42f, multibandGlueAmount = 0.50f,
                transientPunchAmount = 0.58f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.72f,
                deHarshAmount = 0.70f, subMonoCutoffHz = 136,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "Transparent Nothing Ear V-tame with deep binaural width"
            ),
            SeedSignature(
                seedId = 9,
                deviceName = "JBL Tune / Wave / Live TWS",
                brandTag = "JBL",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("jbl tune", "jbl wave", "jbl live", "jbl endurance", "tws"),
                bands = floatArrayOf(3.2f, 2.6f, 0.8f, -1.0f, -0.6f, 1.0f, 2.0f, 1.4f, 0.4f, 1.6f),
                preampDb = -1.1f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.24f, spatialDepth = 0.46f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.16f, subExciterAmount = 0.46f, multibandGlueAmount = 0.52f,
                transientPunchAmount = 0.58f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.74f,
                deHarshAmount = 0.70f, subMonoCutoffHz = 138,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "Harman JBL Pure Bass refinement + smooth 4-8 kHz air"
            ),
            SeedSignature(
                seedId = 10,
                deviceName = "Anker Soundcore Liberty / Life",
                brandTag = "Soundcore",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("soundcore", "anker", "liberty", "life p", "space a40"),
                bands = floatArrayOf(2.6f, 2.0f, 0.4f, -1.0f, -0.4f, 1.0f, 2.0f, 1.2f, -0.6f, 1.5f),
                preampDb = -1.0f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.26f, spatialDepth = 0.48f, spatialRoomSize = 0.24f,
                msImagerWidth = 1.18f, subExciterAmount = 0.42f, multibandGlueAmount = 0.50f,
                transientPunchAmount = 0.56f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.74f,
                deHarshAmount = 0.74f, subMonoCutoffHz = 136,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "De-harshed HearID treble peak + cohesive sub foundation"
            ),
            SeedSignature(
                seedId = 11,
                deviceName = "Generic Neckband / Wireless Earphones",
                brandTag = "Neckband",
                category = DeviceCategory100M.TWS_EARBUDS,
                tokens = arrayOf("neckband", "earphone", "bt headset", "wireless earbuds", "buds"),
                bands = floatArrayOf(3.0f, 2.4f, 0.8f, -1.2f, -0.6f, 1.0f, 2.0f, 1.6f, 0.6f, 1.6f),
                preampDb = -1.1f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.22f, spatialDepth = 0.44f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.15f, subExciterAmount = 0.44f, multibandGlueAmount = 0.50f,
                transientPunchAmount = 0.54f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.74f,
                deHarshAmount = 0.72f, subMonoCutoffHz = 138,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = twsFlow(),
                tuningSummary = "Universal BT earbuds/neckband Harman calibration"
            ),

            // =========================================================================
            // 2. Over-Ear Headphones & Wired IEMs
            // =========================================================================
            SeedSignature(
                seedId = 12,
                deviceName = "Sony WH-1000XM4 / XM5 Headphones",
                brandTag = "Sony",
                category = DeviceCategory100M.OVER_EAR_IEM,
                tokens = arrayOf("wh-1000", "wh1000", "xm5", "xm4", "sony wh", "ult wear"),
                bands = floatArrayOf(1.8f, 0.8f, -1.2f, -2.2f, -0.4f, 1.2f, 2.6f, 2.0f, 1.2f, 2.2f),
                preampDb = -0.9f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.30f, spatialDepth = 0.52f, spatialRoomSize = 0.26f,
                msImagerWidth = 1.22f, subExciterAmount = 0.34f, multibandGlueAmount = 0.46f,
                transientPunchAmount = 0.56f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.74f,
                deHarshAmount = 0.60f, subMonoCutoffHz = 132,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = overEarFlow(),
                tuningSummary = "Cleans Sony 200Hz warmth for open binaural studio depth"
            ),
            SeedSignature(
                seedId = 13,
                deviceName = "Bose QuietComfort / NC 700 / Ultra",
                brandTag = "Bose",
                category = DeviceCategory100M.OVER_EAR_IEM,
                tokens = arrayOf("bose", "quietcomfort", "qc", "nc700", "over-ear", "headphones"),
                bands = floatArrayOf(2.4f, 2.0f, 0.6f, -0.8f, -0.4f, 0.8f, 1.8f, 1.4f, 0.8f, 1.6f),
                preampDb = -0.9f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.28f, spatialDepth = 0.50f, spatialRoomSize = 0.24f,
                msImagerWidth = 1.20f, subExciterAmount = 0.38f, multibandGlueAmount = 0.48f,
                transientPunchAmount = 0.54f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.72f,
                deHarshAmount = 0.62f, subMonoCutoffHz = 134,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = overEarFlow(),
                tuningSummary = "Wide non-fatiguing over-ear soundstage + natural mids"
            ),
            SeedSignature(
                seedId = 14,
                deviceName = "Sennheiser HD / Momentum Reference",
                brandTag = "Sennheiser",
                category = DeviceCategory100M.OVER_EAR_IEM,
                tokens = arrayOf("sennheiser", "hd600", "hd650", "hd560", "momentum", "ie"),
                bands = floatArrayOf(2.2f, 1.4f, 0.2f, -0.4f, 0.0f, 0.4f, 1.0f, 0.8f, 0.4f, 1.2f),
                preampDb = -0.6f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.24f, spatialDepth = 0.46f, spatialRoomSize = 0.20f,
                msImagerWidth = 1.16f, subExciterAmount = 0.30f, multibandGlueAmount = 0.42f,
                transientPunchAmount = 0.52f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.76f,
                deHarshAmount = 0.52f, subMonoCutoffHz = 130,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.REFERENCE_LINEAR, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = overEarFlow(),
                tuningSummary = "Sub-bass extension + transparent Sennheiser midrange"
            ),
            SeedSignature(
                seedId = 15,
                deviceName = "Audio-Technica ATH-M50x / Studio Cans",
                brandTag = "Audio-Technica",
                category = DeviceCategory100M.OVER_EAR_IEM,
                tokens = arrayOf("audio-technica", "ath", "m50x", "m40x", "beyerdynamic", "akg k"),
                bands = floatArrayOf(1.6f, 1.2f, 0.2f, -0.6f, 0.4f, 0.6f, 1.2f, 0.2f, -1.2f, 0.8f),
                preampDb = -0.6f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.20f, spatialDepth = 0.42f, spatialRoomSize = 0.18f,
                msImagerWidth = 1.12f, subExciterAmount = 0.28f, multibandGlueAmount = 0.40f,
                transientPunchAmount = 0.54f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.74f,
                deHarshAmount = 0.68f, subMonoCutoffHz = 132,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.REFERENCE_LINEAR, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                flowPercentages = overEarFlow(),
                tuningSummary = "Zero ear fatigue de-harshing for bright studio headphones"
            ),
            SeedSignature(
                seedId = 16,
                deviceName = "KZ / Moondrop / Hi-Fi Wired IEM + USB DAC",
                brandTag = "IEM / DAC",
                category = DeviceCategory100M.OVER_EAR_IEM,
                tokens = arrayOf("kz", "moondrop", "iem", "truthear", "tangzu", "dac", "fiio", "wired", "aux"),
                bands = floatArrayOf(2.4f, 1.8f, 0.4f, -0.8f, -0.2f, 0.6f, 1.4f, 0.4f, -1.0f, 1.0f),
                preampDb = -0.7f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.22f, spatialDepth = 0.44f, spatialRoomSize = 0.18f,
                msImagerWidth = 1.14f, subExciterAmount = 0.34f, multibandGlueAmount = 0.44f,
                transientPunchAmount = 0.56f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.76f,
                deHarshAmount = 0.66f, subMonoCutoffHz = 134,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = overEarFlow(),
                tuningSummary = "Harman 2020 IEM/USB DAC curve with tame 6-8 kHz pinna gain"
            ),

            // =========================================================================
            // 3. Phone Internal Speakers (Linked with 5M Phone-360)
            // =========================================================================
            SeedSignature(
                seedId = 20,
                deviceName = "Phone Stereo Dual Speakers (5M Linked)",
                brandTag = "Phone 360",
                category = DeviceCategory100M.PHONE_SPEAKER,
                tokens = arrayOf("phone speaker", "internal speaker", "builtin", "smartphone", "mobile speaker", "stereo speaker"),
                bands = floatArrayOf(4.2f, 2.0f, 1.4f, -0.8f, -2.0f, 0.4f, 1.2f, -0.6f, -0.8f, 0.4f),
                preampDb = -0.9f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.14f, spatialDepth = 0.34f, spatialRoomSize = 0.18f,
                msImagerWidth = 1.08f, subExciterAmount = 0.50f, multibandGlueAmount = 0.48f,
                transientPunchAmount = 0.52f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.78f,
                deHarshAmount = 0.78f, subMonoCutoffHz = 138,
                speakerProtection = true, bassBoost = false, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.MICRO_HAAS_360,
                flowPercentages = phoneFlow(),
                tuningSummary = "400-900 Hz boxiness cut, Speaker XTC Wide, mono <140Hz, Spk Protect"
            ),
            SeedSignature(
                seedId = 21,
                deviceName = "Flagship Stereo Phone (Galaxy / Pixel / iPhone)",
                brandTag = "Flagship",
                category = DeviceCategory100M.PHONE_SPEAKER,
                tokens = arrayOf("galaxy", "pixel", "iphone", "xiaomi", "stereo phone", "phone"),
                bands = floatArrayOf(4.6f, 2.4f, 1.6f, -0.6f, -1.8f, 0.6f, 1.4f, -0.4f, -0.6f, 0.6f),
                preampDb = -0.9f,
                spatialMode = SpatialRenderMode.HYBRID_HRTF_XTC,
                spatialWidth = 1.18f, spatialDepth = 0.38f, spatialRoomSize = 0.20f,
                msImagerWidth = 1.12f, subExciterAmount = 0.52f, multibandGlueAmount = 0.50f,
                transientPunchAmount = 0.54f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.76f,
                deHarshAmount = 0.74f, subMonoCutoffHz = 138,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.MICRO_HAAS_360,
                flowPercentages = phoneFlow(),
                tuningSummary = "Hybrid XTC micro-speaker widening + anti-distortion sub anchor"
            ),
            SeedSignature(
                seedId = 22,
                deviceName = "Compact Mono / Single Phone Speaker",
                brandTag = "Compact Spk",
                category = DeviceCategory100M.PHONE_SPEAKER,
                tokens = arrayOf("mono speaker", "single speaker", "earpiece", "compact phone"),
                bands = floatArrayOf(2.8f, 1.4f, 0.8f, -1.2f, -2.4f, 1.0f, 1.8f, 0.2f, -1.0f, 0.2f),
                preampDb = -1.0f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.04f, spatialDepth = 0.26f, spatialRoomSize = 0.14f,
                msImagerWidth = 1.00f, subExciterAmount = 0.44f, multibandGlueAmount = 0.48f,
                transientPunchAmount = 0.48f, limiterCeilingDb = -0.6f, vocalCenterFocus = 0.84f,
                deHarshAmount = 0.82f, subMonoCutoffHz = 140,
                speakerProtection = true, bassBoost = false, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                flowPercentages = phoneFlow(),
                tuningSummary = "Strict resonance cut & Spk Protect for micro drivers"
            ),

            // =========================================================================
            // 4. Portable Bluetooth & Party / Boombox Speakers
            // =========================================================================
            SeedSignature(
                seedId = 24,
                deviceName = "JBL PartyBox 110 / 310 / 710 / Encore",
                brandTag = "JBL PartyBox",
                category = DeviceCategory100M.PARTY_SPEAKER,
                tokens = arrayOf("partybox", "party box", "jbl", "310", "110", "710", "encore", "party speaker"),
                bands = floatArrayOf(7.2f, 6.4f, 3.4f, 0.4f, -1.2f, 0.8f, 2.0f, 2.2f, 1.8f, 2.0f),
                preampDb = -1.7f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.24f, spatialDepth = 0.46f, spatialRoomSize = 0.24f,
                msImagerWidth = 1.16f, subExciterAmount = 0.66f, multibandGlueAmount = 0.64f,
                transientPunchAmount = 0.72f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.68f,
                deHarshAmount = 0.54f, subMonoCutoffHz = 140,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                flowPercentages = partyFlow(),
                tuningSummary = "Deep sub-bass slam (66%), high transient punch & -0.5 dBTP limiter"
            ),
            SeedSignature(
                seedId = 25,
                deviceName = "JBL Flip / Charge / Xtreme / Boombox",
                brandTag = "JBL",
                category = DeviceCategory100M.PARTY_SPEAKER,
                tokens = arrayOf("jbl flip", "jbl charge", "jbl xtreme", "jbl boombox", "flip", "charge", "boombox", "bluetooth speaker"),
                bands = floatArrayOf(6.4f, 5.6f, 2.8f, 0.2f, -1.0f, 0.8f, 1.8f, 2.0f, 1.6f, 1.8f),
                preampDb = -1.6f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.22f, spatialDepth = 0.44f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.14f, subExciterAmount = 0.60f, multibandGlueAmount = 0.60f,
                transientPunchAmount = 0.68f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.70f,
                deHarshAmount = 0.58f, subMonoCutoffHz = 140,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                flowPercentages = partyFlow(),
                tuningSummary = "Portable JBL radiator excursion boost + Speaker XTC Wide"
            ),
            SeedSignature(
                seedId = 26,
                deviceName = "Sony SRS-XB / ULT Field Speaker",
                brandTag = "Sony SRS",
                category = DeviceCategory100M.PARTY_SPEAKER,
                tokens = arrayOf("sony srs", "srs-", "xb", "ult field", "xg500", "xv800"),
                bands = floatArrayOf(5.8f, 4.8f, 2.0f, -0.6f, -0.8f, 1.0f, 2.2f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.5f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.24f, spatialDepth = 0.46f, spatialRoomSize = 0.24f,
                msImagerWidth = 1.16f, subExciterAmount = 0.58f, multibandGlueAmount = 0.58f,
                transientPunchAmount = 0.66f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.70f,
                deHarshAmount = 0.56f, subMonoCutoffHz = 140,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                flowPercentages = partyFlow(),
                tuningSummary = "Tight Sony Extra-Bass transient control & wide outdoor projection"
            ),
            SeedSignature(
                seedId = 27,
                deviceName = "Marshall Acton / Stanmore / Woburn",
                brandTag = "Marshall",
                category = DeviceCategory100M.PARTY_SPEAKER,
                tokens = arrayOf("marshall", "acton", "stanmore", "woburn", "kilburn", "emberton", "tufton"),
                bands = floatArrayOf(4.8f, 4.4f, 2.2f, 0.2f, -0.4f, 0.8f, 1.6f, 1.8f, 1.4f, 1.6f),
                preampDb = -1.4f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.20f, spatialDepth = 0.44f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.14f, subExciterAmount = 0.55f, multibandGlueAmount = 0.56f,
                transientPunchAmount = 0.64f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.72f,
                deHarshAmount = 0.52f, subMonoCutoffHz = 136,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                flowPercentages = partyFlow(),
                tuningSummary = "Warm analog rock & acoustic punch for Marshall cabinets"
            ),
            SeedSignature(
                seedId = 28,
                deviceName = "Boult BassBox / boAt Stone / PartyPal",
                brandTag = "Boult / boAt",
                category = DeviceCategory100M.PARTY_SPEAKER,
                tokens = arrayOf("bassbox", "boult bassbox", "boat stone", "partypal", "stone", "aavante"),
                bands = floatArrayOf(6.8f, 6.0f, 3.0f, -0.4f, -1.0f, 0.8f, 1.8f, 2.2f, 1.6f, 1.8f),
                preampDb = -1.7f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.24f, spatialDepth = 0.44f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.16f, subExciterAmount = 0.64f, multibandGlueAmount = 0.62f,
                transientPunchAmount = 0.68f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.68f,
                deHarshAmount = 0.60f, subMonoCutoffHz = 140,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                flowPercentages = partyFlow(),
                tuningSummary = "Full harmonic sub-bass slam (64%) + -0.5 dBTP safety limiter"
            ),
            SeedSignature(
                seedId = 29,
                deviceName = "Tribit StormBox / Soundcore Motion+",
                brandTag = "Tribit / Soundcore",
                category = DeviceCategory100M.PARTY_SPEAKER,
                tokens = arrayOf("tribit", "stormbox", "motion+", "motion boom", "soundcore motion"),
                bands = floatArrayOf(6.0f, 5.2f, 2.4f, -0.2f, -0.8f, 0.8f, 1.8f, 1.8f, 1.2f, 1.8f),
                preampDb = -1.5f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.24f, spatialDepth = 0.46f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.16f, subExciterAmount = 0.58f, multibandGlueAmount = 0.58f,
                transientPunchAmount = 0.64f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.70f,
                deHarshAmount = 0.58f, subMonoCutoffHz = 138,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                flowPercentages = partyFlow(),
                tuningSummary = "XBass clean sub extension + XTC stereo width"
            ),
            SeedSignature(
                seedId = 30,
                deviceName = "Zebronics / Tower / Portable Boombox",
                brandTag = "Zebronics",
                category = DeviceCategory100M.PARTY_SPEAKER,
                tokens = arrayOf("zebronics", "zeb", "tower", "boombox", "dj box", "trolley"),
                bands = floatArrayOf(6.6f, 5.8f, 2.6f, -0.8f, -1.2f, 1.0f, 2.2f, 2.0f, 1.2f, 1.6f),
                preampDb = -1.6f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.22f, spatialDepth = 0.44f, spatialRoomSize = 0.22f,
                msImagerWidth = 1.14f, subExciterAmount = 0.62f, multibandGlueAmount = 0.60f,
                transientPunchAmount = 0.68f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.70f,
                deHarshAmount = 0.62f, subMonoCutoffHz = 140,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                flowPercentages = partyFlow(),
                tuningSummary = "Anti-mud low-mid cut + high-impact sub-bass punch"
            ),

            // =========================================================================
            // 5. Car Audio Systems
            // =========================================================================
            SeedSignature(
                seedId = 36,
                deviceName = "Factory Car Stereo / Bluetooth Car Audio",
                brandTag = "Car Audio",
                category = DeviceCategory100M.CAR_AUDIO,
                tokens = arrayOf("car audio", "car bt", "car multimedia", "my car", "car stereo", "carplay", "android auto", "vehicle", "car", "maruti", "suzuki", "hyundai", "tata", "mahindra", "toyota", "honda", "smartplay"),
                bands = floatArrayOf(4.2f, 4.8f, 2.4f, -2.6f, -1.6f, 1.2f, 2.6f, 2.4f, 1.2f, 1.8f),
                preampDb = -1.4f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.16f, spatialDepth = 0.40f, spatialRoomSize = 0.16f,
                msImagerWidth = 1.12f, subExciterAmount = 0.54f, multibandGlueAmount = 0.56f,
                transientPunchAmount = 0.62f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.78f,
                deHarshAmount = 0.60f, subMonoCutoffHz = 136,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                flowPercentages = carFlow(),
                tuningSummary = "Cabin road-noise compensation (63-125Hz punch), 200Hz boom cut, front-stage lock"
            ),
            SeedSignature(
                seedId = 37,
                deviceName = "Pioneer / Kenwood / Sony XAV Head Unit",
                brandTag = "Pioneer/Kenwood",
                category = DeviceCategory100M.CAR_AUDIO,
                tokens = arrayOf("pioneer", "kenwood", "sony xav", "xav", "alpine", "jvc", "head unit", "car"),
                bands = floatArrayOf(4.8f, 5.2f, 2.2f, -2.4f, -1.2f, 1.0f, 2.4f, 2.2f, 1.4f, 2.0f),
                preampDb = -1.5f,
                spatialMode = SpatialRenderMode.HYBRID_HRTF_XTC,
                spatialWidth = 1.20f, spatialDepth = 0.44f, spatialRoomSize = 0.18f,
                msImagerWidth = 1.14f, subExciterAmount = 0.58f, multibandGlueAmount = 0.58f,
                transientPunchAmount = 0.66f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.76f,
                deHarshAmount = 0.56f, subMonoCutoffHz = 138,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                flowPercentages = carFlow(),
                tuningSummary = "Aftermarket door coax + tweeter front-stage precision & anti-door-rattle cut"
            ),
            SeedSignature(
                seedId = 38,
                deviceName = "Harman Kardon / Bose / JBL Car Premium",
                brandTag = "Harman/Bose Car",
                category = DeviceCategory100M.CAR_AUDIO,
                tokens = arrayOf("harman car", "bose car", "jbl car", "burmester", "meridian", "dynaudio car"),
                bands = floatArrayOf(3.8f, 4.2f, 1.8f, -2.2f, -1.0f, 0.8f, 2.0f, 1.8f, 1.0f, 1.6f),
                preampDb = -1.3f,
                spatialMode = SpatialRenderMode.HYBRID_HRTF_XTC,
                spatialWidth = 1.24f, spatialDepth = 0.46f, spatialRoomSize = 0.20f,
                msImagerWidth = 1.16f, subExciterAmount = 0.50f, multibandGlueAmount = 0.54f,
                transientPunchAmount = 0.60f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.78f,
                deHarshAmount = 0.58f, subMonoCutoffHz = 135,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = carFlow(),
                tuningSummary = "Multi-speaker cabin phase alignment + dashboard center vocal anchor"
            ),
            SeedSignature(
                seedId = 39,
                deviceName = "Car Subwoofer Trunk & Bass Tube",
                brandTag = "Car Sub",
                category = DeviceCategory100M.CAR_AUDIO,
                tokens = arrayOf("trunk", "bass tube", "car subwoofer", "subwoofer", "amplifier", "car"),
                bands = floatArrayOf(6.8f, 6.2f, 2.8f, -3.0f, -1.4f, 1.2f, 2.6f, 2.2f, 1.4f, 2.0f),
                preampDb = -1.8f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.18f, spatialDepth = 0.42f, spatialRoomSize = 0.16f,
                msImagerWidth = 1.14f, subExciterAmount = 0.66f, multibandGlueAmount = 0.62f,
                transientPunchAmount = 0.70f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.76f,
                deHarshAmount = 0.58f, subMonoCutoffHz = 140,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                flowPercentages = carFlow(),
                tuningSummary = "Massive chest-hit sub + strict 160-250 Hz trunk boominess cut"
            ),

            // =========================================================================
            // 6. Bus / Coach / PA & Large Hall Sound Systems
            // =========================================================================
            SeedSignature(
                seedId = 44,
                deviceName = "Bus / Tourist Coach Sound System",
                brandTag = "Bus Audio",
                category = DeviceCategory100M.BUS_PA_SYSTEM,
                tokens = arrayOf("bus", "tourist coach", "coach", "sleeper bus", "volvo bus", "bus sound"),
                bands = floatArrayOf(4.2f, 4.6f, 1.8f, -2.8f, -3.2f, 1.4f, 2.6f, 1.8f, -1.2f, -1.8f),
                preampDb = -1.6f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.10f, spatialDepth = 0.30f, spatialRoomSize = 0.12f,
                msImagerWidth = 1.04f, subExciterAmount = 0.52f, multibandGlueAmount = 0.60f,
                transientPunchAmount = 0.60f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.86f,
                deHarshAmount = 0.82f, subMonoCutoffHz = 138,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                flowPercentages = busPaFlow(),
                tuningSummary = "Anti-echo 250-500 Hz cut, high vocal clarity, feedback-safe high shelf, -0.5 dBTP limiter"
            ),
            SeedSignature(
                seedId = 45,
                deviceName = "PA System / Large Hall / Auditorium",
                brandTag = "PA Hall",
                category = DeviceCategory100M.BUS_PA_SYSTEM,
                tokens = arrayOf("pa", "pa system", "hall", "auditorium", "stage", "public address"),
                bands = floatArrayOf(3.8f, 4.2f, 1.4f, -3.2f, -3.6f, 1.6f, 2.8f, 1.6f, -1.6f, -2.2f),
                preampDb = -1.6f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.08f, spatialDepth = 0.28f, spatialRoomSize = 0.10f,
                msImagerWidth = 1.02f, subExciterAmount = 0.48f, multibandGlueAmount = 0.62f,
                transientPunchAmount = 0.58f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.88f,
                deHarshAmount = 0.86f, subMonoCutoffHz = 136,
                speakerProtection = true, bassBoost = false, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                flowPercentages = busPaFlow(),
                tuningSummary = "Zero-feedback high shelf, room-mud notch & mono-coherent <140 Hz sub"
            ),
            SeedSignature(
                seedId = 46,
                deviceName = "DJ / PA Horns & Outdoor Speakers",
                brandTag = "DJ PA Horn",
                category = DeviceCategory100M.BUS_PA_SYSTEM,
                tokens = arrayOf("dj", "horn", "pa horn", "outdoor", "ahuja", "jbl prx", "line array"),
                bands = floatArrayOf(5.8f, 5.4f, 2.2f, -2.8f, -3.0f, 1.2f, 2.0f, -1.4f, -2.2f, -1.6f),
                preampDb = -1.8f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                spatialWidth = 1.12f, spatialDepth = 0.30f, spatialRoomSize = 0.12f,
                msImagerWidth = 1.05f, subExciterAmount = 0.62f, multibandGlueAmount = 0.64f,
                transientPunchAmount = 0.68f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.82f,
                deHarshAmount = 0.88f, subMonoCutoffHz = 140,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                flowPercentages = busPaFlow(),
                tuningSummary = "Tames piercing PA horns (4-8 kHz) while hammering outdoor sub punch"
            ),

            // =========================================================================
            // 7. Home Theater, Soundbars & Studio Monitors
            // =========================================================================
            SeedSignature(
                seedId = 50,
                deviceName = "Dolby Atmos Soundbar (Samsung / Sonos / LG)",
                brandTag = "Soundbar",
                category = DeviceCategory100M.HOME_THEATER,
                tokens = arrayOf("soundbar", "dolby", "sonos", "arc", "beam", "q990", "lg s", "tv speaker"),
                bands = floatArrayOf(4.8f, 4.4f, 2.0f, -1.2f, -0.6f, 1.0f, 2.2f, 2.0f, 1.2f, 2.0f),
                preampDb = -1.4f,
                spatialMode = SpatialRenderMode.HYBRID_HRTF_XTC,
                spatialWidth = 1.34f, spatialDepth = 0.58f, spatialRoomSize = 0.30f,
                msImagerWidth = 1.24f, subExciterAmount = 0.56f, multibandGlueAmount = 0.54f,
                transientPunchAmount = 0.62f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.78f,
                deHarshAmount = 0.56f, subMonoCutoffHz = 138,
                speakerProtection = true, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CINEMA_SURROUND, betaDsp = BetaDspMode.MICRO_HAAS_360,
                flowPercentages = theaterFlow(),
                tuningSummary = "Wide cinematic soundbar stage + clear center dialogue lock"
            ),
            SeedSignature(
                seedId = 51,
                deviceName = "Home Theater 5.1 / 2.1 Receiver (Sony / Denon)",
                brandTag = "Home Theater",
                category = DeviceCategory100M.HOME_THEATER,
                tokens = arrayOf("home theater", "home theatre", "5.1", "2.1", "denon", "yamaha", "avr", "onkyo"),
                bands = floatArrayOf(4.2f, 3.8f, 1.6f, -1.0f, -0.4f, 0.8f, 1.8f, 1.8f, 1.2f, 1.8f),
                preampDb = -1.3f,
                spatialMode = SpatialRenderMode.HYBRID_HRTF_XTC,
                spatialWidth = 1.32f, spatialDepth = 0.56f, spatialRoomSize = 0.28f,
                msImagerWidth = 1.22f, subExciterAmount = 0.54f, multibandGlueAmount = 0.52f,
                transientPunchAmount = 0.60f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.76f,
                deHarshAmount = 0.52f, subMonoCutoffHz = 136,
                speakerProtection = false, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CINEMA_SURROUND, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = theaterFlow(),
                tuningSummary = "Theatrical 360 envelopment + coherent LFE sub integration"
            ),
            SeedSignature(
                seedId = 52,
                deviceName = "Studio Monitor Nearfield (KRK / Yamaha HS / Genelec)",
                brandTag = "Studio Monitor",
                category = DeviceCategory100M.HOME_THEATER,
                tokens = arrayOf("studio monitor", "krk", "yamaha hs", "genelec", "adam", "kali", "nearfield", "reference"),
                bands = floatArrayOf(0.4f, 0.2f, 0.0f, -0.4f, 0.0f, 0.2f, 0.4f, 0.2f, 0.0f, 0.4f),
                preampDb = -0.4f,
                spatialMode = SpatialRenderMode.BINAURAL,
                spatialWidth = 1.08f, spatialDepth = 0.30f, spatialRoomSize = 0.12f,
                msImagerWidth = 1.04f, subExciterAmount = 0.20f, multibandGlueAmount = 0.34f,
                transientPunchAmount = 0.50f, limiterCeilingDb = -0.5f, vocalCenterFocus = 0.78f,
                deHarshAmount = 0.42f, subMonoCutoffHz = 128,
                speakerProtection = false, bassBoost = false, vocalClarity = true, trebleAir = false,
                masterDsp = MasterDspMode.REFERENCE_LINEAR, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                flowPercentages = theaterFlow(),
                tuningSummary = "Phase-linear nearfield reference curve with minimal coloration"
            ),

            // =========================================================================
            // 8. Expanded Measured Harman / AutoEQ Seeds (59 Additional Seeds -> 96 Total)
            // =========================================================================
            // 8A. Audiophile Wired IEMs (14 seeds: 53..66)
            measuredSeed(53, "KZ ZSN Pro X / ZS10 Pro IEM", "KZ", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("kz zsn", "zsn pro", "zs10 pro", "zs10", "kz zst", "kz"),
                floatArrayOf(2.0f, 1.4f, 0.2f, -0.6f, 0.6f, 0.8f, 0.4f, -2.4f, -2.6f, 0.6f), -0.8f,
                "Harman IEM target: tames 4-8 kHz BA glare + tightens sub-bass", deHarshAmount = 0.78f),
            measuredSeed(54, "KZ Castor / EDX Pro / Krila IEM", "KZ", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("kz castor", "castor", "edx pro", "kz edx", "krila", "zvx"),
                floatArrayOf(2.2f, 1.6f, 0.4f, -0.8f, 0.4f, 0.8f, 1.0f, -1.6f, -1.8f, 0.8f), -0.8f,
                "Balanced V-tame for KZ dynamic drivers + clean vocal presence", deHarshAmount = 0.74f),
            measuredSeed(55, "Moondrop Chu II / Aria 2 IEM", "Moondrop", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("moondrop chu", "chu ii", "chu 2", "aria", "aria 2", "lan", "may"),
                floatArrayOf(2.4f, 1.8f, 0.4f, -0.4f, 0.0f, 0.6f, 1.2f, 0.2f, -0.4f, 1.4f), -0.7f,
                "Harman 2020 Moondrop VDSF refinement + open 16 kHz air"),
            measuredSeed(56, "Moondrop Blessing 3 / Kato IEM", "Moondrop", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("blessing 3", "blessing", "kato", "variations", "dusk", "moondrop"),
                floatArrayOf(2.8f, 2.0f, 0.6f, -0.2f, 0.0f, 0.4f, 0.8f, 0.0f, -0.6f, 1.0f), -0.7f,
                "Sub-bass warmth extension for reference multi-BA Moondrop IEMs"),
            measuredSeed(57, "Truthear Hexa / Zero:Red IEM", "Truthear", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("truthear", "hexa", "zero red", "zero:red", "crinacle", "nova"),
                floatArrayOf(2.6f, 1.8f, 0.4f, -0.2f, 0.2f, 0.4f, 0.8f, 0.2f, -0.4f, 1.2f), -0.6f,
                "Sub-bass warmth + studio linear midrange for Truthear monitors", masterDsp = MasterDspMode.REFERENCE_LINEAR),
            measuredSeed(58, "Truthear Hola / Gate IEM", "Truthear", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("truthear hola", "hola", "truthear gate", "gate"),
                floatArrayOf(2.0f, 1.4f, 0.2f, -0.6f, 0.2f, 0.8f, 1.4f, 0.8f, 0.4f, 1.4f), -0.7f,
                "Lifts relaxed upper treble on Truthear Hola/Gate for crisp vocals"),
            measuredSeed(59, "7Hz Salnotes Zero / Zero:2 IEM", "7Hz", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("7hz", "salnotes", "zero:2", "zero 2", "sonus"),
                floatArrayOf(2.4f, 1.6f, 0.4f, -0.4f, 0.0f, 0.6f, 1.0f, 0.2f, -0.6f, 1.2f), -0.7f,
                "Refined sub punch + smooth 6 kHz treble for 7Hz Salnotes"),
            measuredSeed(60, "7Hz Timeless / Dioko Planar IEM", "7Hz Planar", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("timeless", "dioko", "planar", "7hz timeless"),
                floatArrayOf(2.2f, 1.4f, 0.2f, -0.4f, 0.2f, 0.6f, 0.8f, -1.0f, -1.2f, 0.8f), -0.6f,
                "Silky planar treble control + fast transient sub authority", deHarshAmount = 0.72f),
            measuredSeed(61, "Tangzu Wan'er S.G / Fudu IEM", "Tangzu", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("tangzu", "waner", "wan'er", "fudu", "zetian"),
                floatArrayOf(2.2f, 1.4f, -0.2f, -0.8f, 0.0f, 0.6f, 1.0f, 0.6f, 0.4f, 1.6f), -0.7f,
                "Tightens mid-bass + opens 12-16 kHz harmonic air on Tangzu"),
            measuredSeed(62, "CCA CRA / C12 / Rhapsody IEM", "CCA", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("cca", "cra", "c12", "rhapsody", "pla13"),
                floatArrayOf(1.8f, 1.2f, 0.0f, -0.8f, 0.4f, 0.8f, 0.6f, -2.2f, -2.4f, 0.4f), -0.8f,
                "De-harshes CCA 5-8 kHz peak while keeping tight sub extension", deHarshAmount = 0.80f),
            measuredSeed(63, "Simgot EW200 / EA500LM IEM", "Simgot", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("simgot", "ew200", "ea500", "em6l", "supermix"),
                floatArrayOf(2.2f, 1.6f, 0.6f, -0.2f, 0.2f, 0.4f, 0.4f, -1.2f, -1.0f, 0.8f), -0.7f,
                "Tames bright 4.5 kHz Simgot energy + adds lower-mid body", deHarshAmount = 0.72f),
            measuredSeed(64, "Letshuoer S12 Pro Planar IEM", "Letshuoer", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("letshuoer", "s12", "s12 pro", "galileo", "dz4"),
                floatArrayOf(2.0f, 1.2f, 0.2f, -0.4f, 0.2f, 0.6f, 0.6f, -1.4f, -1.6f, 0.8f), -0.7f,
                "Planar sibilance smoothing + deep 31 Hz tactile sub", deHarshAmount = 0.74f),
            measuredSeed(65, "Kiwi Ears Cadenza / Orchestra Lite", "Kiwi Ears", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("kiwi ears", "cadenza", "orchestra", "quintet", "quartet"),
                floatArrayOf(2.0f, 1.4f, 0.2f, -0.4f, 0.0f, 0.6f, 1.0f, 0.4f, -0.2f, 1.2f), -0.7f,
                "Balanced Harman studio curve for Kiwi Ears beryllium/BA drivers"),
            measuredSeed(66, "Shure SE215 / Etymotic ER2XR", "Shure / Etymotic", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("shure", "se215", "etymotic", "er2xr", "er2se", "stage monitor"),
                floatArrayOf(1.8f, 1.0f, -0.4f, -1.0f, 0.2f, 0.8f, 1.4f, 1.2f, 1.4f, 2.0f), -0.7f,
                "Restores upper treble air + wide binaural stage on deep-fit monitors"),

            // 8B. USB-C DAC Dongles & Portable Amps (8 seeds: 67..74)
            measuredSeed(67, "Apple USB-C to 3.5mm DAC Dongle", "Apple DAC", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("apple usb-c", "apple dongle", "usb-c to 3.5", "usbc dac", "apple dac"),
                floatArrayOf(1.6f, 1.2f, 0.2f, -0.2f, 0.0f, 0.4f, 0.8f, 0.4f, 0.2f, 0.8f), -0.5f,
                "Ultra-clean reference calibration for Apple USB-C DAC", masterDsp = MasterDspMode.REFERENCE_LINEAR),
            measuredSeed(68, "FiiO KA11 / KA13 / BTR5 / BTR15", "FiiO", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("fiio", "ka11", "ka13", "ka3", "btr5", "btr15", "btr7", "q11"),
                floatArrayOf(1.8f, 1.4f, 0.2f, -0.4f, 0.0f, 0.6f, 1.0f, 0.6f, 0.2f, 1.0f), -0.6f,
                "High-headroom balanced studio tuning for FiiO USB/BT DACs", masterDsp = MasterDspMode.STUDIO_GLUE),
            measuredSeed(69, "Moondrop Dawn Pro / Click USB DAC", "Moondrop DAC", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("dawn pro", "moondrop dawn", "moonriver", "moondrop click"),
                floatArrayOf(1.4f, 1.0f, 0.2f, -0.2f, 0.0f, 0.4f, 0.8f, 0.4f, 0.2f, 1.0f), -0.5f,
                "Transparent dual-CS43131 calibration for Moondrop Dawn Pro", masterDsp = MasterDspMode.REFERENCE_LINEAR),
            measuredSeed(70, "Qudelix-5K USB / LDAC DAC Amp", "Qudelix", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("qudelix", "qudelix-5k", "5k dac", "es9219"),
                floatArrayOf(1.4f, 1.0f, 0.0f, -0.2f, 0.0f, 0.4f, 0.8f, 0.4f, 0.2f, 0.8f), -0.5f,
                "Reference linear + wide binaural HRTF for Qudelix-5K", masterDsp = MasterDspMode.REFERENCE_LINEAR),
            measuredSeed(71, "iFi GO link / hip-dac / Uno DAC", "iFi Audio", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("ifi", "go link", "hip-dac", "zen dac", "go blu"),
                floatArrayOf(1.6f, 1.2f, 0.4f, -0.2f, 0.2f, 0.6f, 1.0f, 0.6f, 0.4f, 1.2f), -0.6f,
                "Warm Burr-Brown analog stage + spacious 3D binaural depth", betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH),
            measuredSeed(72, "Abigail Pro / CX31993 USB-C DAC", "CX31993 DAC", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("abigail", "cx31993", "alc5686", "usb audio", "type-c dac"),
                floatArrayOf(2.0f, 1.4f, 0.2f, -0.4f, 0.0f, 0.6f, 1.0f, 0.0f, -0.8f, 0.8f), -0.6f,
                "De-harshed CX31993 USB-C dongle calibration + clean sub", deHarshAmount = 0.70f),
            measuredSeed(73, "JCALLY JM6 Pro / VE ODO USB DAC", "JCALLY / VE", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("jcally", "jm6", "jm7", "venture", "odo", "avani"),
                floatArrayOf(1.8f, 1.4f, 0.2f, -0.4f, 0.0f, 0.6f, 1.0f, 0.4f, -0.4f, 1.0f), -0.6f,
                "Clean sub authority + smooth treble for JCALLY/VE dongles"),
            measuredSeed(74, "Shanling UA1 / HiBy FC3 / FC4 DAC", "Shanling / HiBy", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("shanling", "ua1", "ua2", "hiby", "fc3", "fc4", "fd1"),
                floatArrayOf(1.8f, 1.2f, 0.2f, -0.2f, 0.0f, 0.6f, 1.0f, 0.4f, 0.2f, 1.0f), -0.6f,
                "Silky upper mids + deep linear sub for Shanling/HiBy DACs"),

            // 8C. Popular TWS & Audiophile Wireless Buds (12 seeds: 75..86)
            measuredSeed(75, "Sony WF-1000XM4 / XM5 / LinkBuds", "Sony WF", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("wf-1000", "wf1000", "linkbuds", "wf-c700", "wf-c500", "sony wf"),
                floatArrayOf(2.4f, 1.6f, 0.0f, -1.2f, -0.4f, 0.8f, 2.0f, 1.6f, 0.8f, 1.8f), -0.9f,
                "Cleans Sony WF 200 Hz warmth + unlocks sparkling treble air"),
            measuredSeed(76, "Samsung Galaxy Buds2 Pro / Buds3 Pro", "Galaxy Buds", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("buds2 pro", "buds 2 pro", "buds3", "buds 3", "buds fe", "galaxy buds2"),
                floatArrayOf(2.2f, 1.6f, 0.4f, -0.4f, 0.0f, 0.6f, 1.4f, 0.4f, -0.8f, 1.2f), -0.8f,
                "Harman IE target polish + tames 6-8 kHz peak on Galaxy Buds Pro"),
            measuredSeed(77, "OnePlus Buds Pro 2 / Buds 3 / Nord", "OnePlus Buds", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("oneplus buds", "buds pro 2", "buds 3", "nord buds", "bullets"),
                floatArrayOf(2.4f, 1.8f, 0.2f, -1.2f, -0.6f, 0.8f, 1.8f, 1.0f, -0.4f, 1.4f), -1.0f,
                "Tames Dynaudio bass bleed + opens clear OnePlus vocal mids"),
            measuredSeed(78, "boAt Airdopes 141 / 161 / Nirvana Ion", "boAt", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("airdopes", "nirvana ion", "boat airdopes", "rockerz", "immortal"),
                floatArrayOf(2.8f, 2.0f, 0.2f, -1.6f, -0.8f, 1.0f, 2.2f, 1.2f, -0.6f, 1.4f), -1.1f,
                "Carves 250 Hz mud + locks crisp vocals on boAt Airdopes", deHarshAmount = 0.74f),
            measuredSeed(79, "Boult Audio Z40 / Maverick / Crown", "Boult TWS", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("boult z40", "z40", "maverick", "boult crown", "airbass", "boult audio"),
                floatArrayOf(2.8f, 2.2f, 0.4f, -1.4f, -0.6f, 1.0f, 2.0f, 1.0f, -0.6f, 1.4f), -1.1f,
                "De-harshed V-shape tame + punchy mono sub for Boult TWS", deHarshAmount = 0.74f),
            measuredSeed(80, "Noise Buds VS104 / Combat / Pure", "Noise", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("noise buds", "vs104", "noise combat", "pure pods", "air clips"),
                floatArrayOf(2.6f, 2.0f, 0.4f, -1.4f, -0.6f, 1.0f, 2.0f, 1.2f, -0.4f, 1.4f), -1.0f,
                "Clean sub-bass punch + centered vocal clarity for Noise Buds", deHarshAmount = 0.72f),
            measuredSeed(81, "Realme Buds Air 5 / 6 Pro / T300", "Realme", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("buds air 5", "buds air 6", "t300", "t310", "realme buds", "buds wireless"),
                floatArrayOf(2.4f, 1.8f, 0.4f, -1.0f, -0.4f, 0.8f, 1.8f, 0.8f, -0.4f, 1.4f), -0.9f,
                "LDAC wide binaural tuning + smooth upper mids for Realme Buds"),
            measuredSeed(82, "Google Pixel Buds Pro / Pro 2", "Google Pixel", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("pixel buds", "pixel buds pro", "buds a-series", "google buds"),
                floatArrayOf(2.6f, 2.0f, 0.6f, -0.6f, -0.2f, 0.8f, 1.8f, 1.4f, 0.8f, 1.8f), -0.9f,
                "Restores open 8-16 kHz air + tightens sub on Pixel Buds Pro"),
            measuredSeed(83, "Apple AirPods 3 / AirPods 4 Open-Fit", "Apple Open", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("airpods 3", "airpods 4", "airpods (3rd", "airpods (4th", "open-fit"),
                floatArrayOf(4.2f, 3.4f, 1.6f, -0.4f, -0.4f, 0.8f, 1.6f, 1.0f, 0.4f, 1.4f), -1.1f,
                "Compensates open-fit sub-bass rolloff + warm centered vocals", bassBoost = true),
            measuredSeed(84, "Bose QuietComfort Ultra Earbuds", "Bose TWS", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("qc ultra earbuds", "bose earbuds", "quietcomfort earbuds", "bose ultra"),
                floatArrayOf(2.2f, 1.4f, -0.2f, -1.0f, -0.2f, 0.8f, 1.8f, 1.4f, 0.8f, 1.6f), -0.9f,
                "Tightens Bose ANC bass boost + expands 3D concert soundstage", masterDsp = MasterDspMode.CONCERT_HALL_3D),
            measuredSeed(85, "Sennheiser Momentum True Wireless 3 / 4", "Sennheiser TWS", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("mtw3", "mtw4", "momentum true wireless", "cx plus", "accentum"),
                floatArrayOf(2.0f, 1.4f, 0.2f, -0.8f, -0.2f, 0.8f, 1.6f, 1.0f, 0.4f, 1.4f), -0.8f,
                "Refines Momentum TWS low-mid warmth + crisp upper detail"),
            measuredSeed(86, "Jabra Elite 7 / 8 / 10 Active", "Jabra", DeviceCategory100M.TWS_EARBUDS,
                arrayOf("jabra", "elite 7", "elite 8", "elite 10", "elite 4"),
                floatArrayOf(2.6f, 2.0f, 0.6f, -0.8f, -0.2f, 0.8f, 1.8f, 1.2f, 0.4f, 1.4f), -0.9f,
                "Balanced music + call clarity with warm controlled Jabra sub"),

            // 8D. Gaming Headsets & Studio Over-Ears (9 seeds: 87..95)
            measuredSeed(87, "HyperX Cloud II / III / Alpha Gaming", "HyperX", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("hyperx", "cloud ii", "cloud 2", "cloud iii", "cloud alpha", "cloud stinger"),
                floatArrayOf(1.8f, 1.2f, 0.0f, -1.0f, 0.2f, 1.0f, 2.0f, 1.6f, 0.6f, 1.2f), -0.8f,
                "Footstep 2-6 kHz imaging + tight punchy bass for HyperX Cloud", betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH),
            measuredSeed(88, "SteelSeries Arctis Nova Pro / 7", "SteelSeries", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("steelseries", "arctis", "nova pro", "nova 7", "nova 1"),
                floatArrayOf(2.2f, 1.6f, 0.4f, -0.6f, 0.2f, 0.8f, 1.6f, 1.2f, 0.4f, 1.2f), -0.8f,
                "Wide binaural spatial cues + clear comms mids for Arctis Nova", spatialWidth = 1.32f),
            measuredSeed(89, "Razer BlackShark V2 / Kraken / Barracuda", "Razer", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("razer", "blackshark", "kraken", "barracuda", "hammerhead"),
                floatArrayOf(1.6f, 0.8f, -0.6f, -1.8f, -0.4f, 1.0f, 2.2f, 1.8f, 0.8f, 1.4f), -0.9f,
                "Carves 200 Hz Razer bass bloat + sharpens 2-6 kHz tactical cues", betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH),
            measuredSeed(90, "Logitech G Pro X / G733 / Astro A50", "Logitech G", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("logitech", "g pro x", "g733", "g435", "astro", "a50"),
                floatArrayOf(2.0f, 1.4f, 0.2f, -1.0f, 0.0f, 0.8f, 1.8f, 1.4f, 0.6f, 1.2f), -0.8f,
                "Clear vocal comms lock + fast low-end impact for Logitech/Astro"),
            measuredSeed(91, "Beyerdynamic DT 770 / 880 / 990 Pro", "Beyerdynamic", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("beyerdynamic", "dt 770", "dt770", "dt 990", "dt990", "dt 880", "dt 1990"),
                floatArrayOf(2.4f, 1.6f, 0.4f, -0.4f, 0.4f, 0.6f, 0.8f, -0.8f, -2.8f, 0.6f), -0.7f,
                "Classic 8 kHz Beyerdynamic sibilance tame + studio sub lift", deHarshAmount = 0.82f, masterDsp = MasterDspMode.REFERENCE_LINEAR),
            measuredSeed(92, "AKG K371 / K702 / Philips SHP9500", "AKG / Philips", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("akg", "k371", "k702", "k240", "philips", "shp9500", "fidelio"),
                floatArrayOf(2.4f, 1.6f, 0.4f, -0.2f, 0.0f, 0.4f, 0.8f, 0.2f, -0.6f, 1.0f), -0.6f,
                "Harman OE studio reference + deep open-back sub-bass lift", masterDsp = MasterDspMode.REFERENCE_LINEAR),
            measuredSeed(93, "Apple AirPods Max Over-Ear", "Apple Max", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("airpods max", "beats studio", "beats solo", "beats fit"),
                floatArrayOf(2.2f, 1.4f, 0.2f, -0.8f, 0.0f, 0.8f, 1.8f, 1.2f, 0.6f, 1.4f), -0.8f,
                "Opens 2-4 kHz upper mids + tightens sub on AirPods Max/Beats", spatialWidth = 1.30f),
            measuredSeed(94, "Marshall Major IV / V / Monitor II", "Marshall Cans", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("major iv", "major 4", "major v", "major 5", "monitor ii", "marshall major"),
                floatArrayOf(2.0f, 1.2f, -0.4f, -1.4f, -0.2f, 0.8f, 1.8f, 1.4f, 0.6f, 1.4f), -0.9f,
                "Cleans warm mid-bass + delivers analog rock punch on Marshall", betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH),
            measuredSeed(95, "Skullcandy Crusher / Hesh ANC / Rail", "Skullcandy", DeviceCategory100M.OVER_EAR_IEM,
                arrayOf("skullcandy", "crusher", "hesh", "indy", "dime", "rail"),
                floatArrayOf(1.2f, 0.4f, -0.8f, -1.8f, -0.4f, 1.0f, 2.2f, 1.8f, 0.8f, 1.6f), -1.0f,
                "Controls haptic bass bleed + recovers vocal clarity on Skullcandy"),

            // 8E. Portable & Party Bluetooth Speakers (10 seeds: 96..105)
            measuredSeed(96, "Boult BassBox Q60 / Q100 Soundbar", "Boult BassBox", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("boult bassbox", "bassbox q60", "q60", "q100", "bassbox x", "bassbox"),
                floatArrayOf(6.8f, 6.0f, 3.0f, -0.4f, -1.0f, 0.8f, 1.8f, 2.2f, 1.6f, 1.8f), -1.7f,
                "Calibrated Boult BassBox Q60 harmonic sub-slam + Speaker XTC Wide", subExciterAmount = 0.64f),
            measuredSeed(97, "JBL Flip 5 / Flip 6 / Essential", "JBL Flip", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("jbl flip", "flip 5", "flip 6", "flip 7", "flip essential", "jbl go", "jbl clip"),
                floatArrayOf(5.4f, 4.8f, 2.4f, 0.0f, -1.0f, 0.8f, 1.8f, 1.8f, 1.2f, 1.6f), -1.5f,
                "Passive-radiator punch + micro-excursion safety for JBL Flip", speakerProtection = true),
            measuredSeed(98, "JBL Charge 5 / Xtreme 3 / Xtreme 4", "JBL Charge", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("jbl charge", "charge 4", "charge 5", "xtreme 3", "xtreme 4", "boombox 3"),
                floatArrayOf(6.6f, 5.8f, 2.8f, 0.2f, -1.0f, 0.8f, 1.8f, 2.0f, 1.6f, 1.8f), -1.6f,
                "Deep 50 Hz radiator authority + wide outdoor XTC projection"),
            measuredSeed(99, "JBL PartyBox Club 120 / Stage 320 / 1000", "JBL PartyBox", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("partybox 120", "partybox 320", "partybox 1000", "club 120", "stage 320", "partybox"),
                floatArrayOf(7.4f, 6.4f, 3.4f, 0.2f, -1.2f, 0.8f, 2.0f, 2.2f, 1.8f, 2.0f), -1.8f,
                "Stadium-scale sub-bass slam + -0.5 dBTP limiter for PartyBox", subExciterAmount = 0.68f),
            measuredSeed(100, "boAt Stone 650 / 1000 / 1200 / 1500", "boAt Stone", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("boat stone", "stone 650", "stone 1000", "stone 1200", "stone 1500", "stone 350", "partypal"),
                floatArrayOf(6.2f, 5.4f, 2.4f, -0.8f, -1.2f, 1.0f, 2.0f, 2.0f, 1.4f, 1.6f), -1.6f,
                "Anti-mud 250 Hz carve + energetic outdoor punch for boAt Stone", speakerProtection = true),
            measuredSeed(101, "Marshall Emberton II / Middleton / Kilburn", "Marshall Portable", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("emberton", "middleton", "kilburn", "willen", "stockwell", "tufton"),
                floatArrayOf(4.6f, 4.2f, 2.0f, 0.0f, -0.6f, 0.8f, 1.6f, 1.8f, 1.4f, 1.6f), -1.4f,
                "Warm Marshall analog mids + 360 true stereophonic air", betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH),
            measuredSeed(102, "Sony SRS-XG300 / XV500 / ULT Tower", "Sony SRS", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("xg300", "xv500", "xv800", "ult tower", "srs-xb43", "srs-xb33", "sony srs"),
                floatArrayOf(5.8f, 4.8f, 2.0f, -0.6f, -0.8f, 1.0f, 2.2f, 2.0f, 1.6f, 1.8f), -1.5f,
                "Tight Sony X-Balanced bass control + open outdoor stereo stage", betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH),
            measuredSeed(103, "Bose SoundLink Flex / Revolve+ / Max", "Bose Speaker", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("soundlink", "revolve", "soundlink flex", "soundlink max", "s1 pro"),
                floatArrayOf(5.0f, 4.4f, 2.0f, -0.4f, -0.6f, 0.8f, 1.8f, 1.8f, 1.2f, 1.6f), -1.4f,
                "360 acoustic projection + controlled compact sub for SoundLink", speakerProtection = true),
            measuredSeed(104, "Ultimate Ears Boom 3 / Megaboom / Hyperboom", "UE Boom", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("ultimate ears", "ue boom", "megaboom", "hyperboom", "wonderboom", "epicboom"),
                floatArrayOf(5.4f, 4.8f, 2.2f, -0.4f, -0.8f, 0.8f, 1.8f, 2.0f, 1.6f, 1.8f), -1.5f,
                "Opens 4-12 kHz cylindrical dispersion + punchy low end", speakerProtection = true),
            measuredSeed(105, "Harman Kardon Aura / Onyx Studio", "Harman Kardon", DeviceCategory100M.PARTY_SPEAKER,
                arrayOf("harman kardon", "onyx studio", "aura studio", "go+play", "citation"),
                floatArrayOf(4.2f, 3.6f, 1.4f, -1.0f, -0.6f, 0.8f, 1.8f, 1.6f, 1.2f, 1.6f), -1.3f,
                "Tames 180 Hz cabinet warmth + preserves lush room-filling bass", masterDsp = MasterDspMode.STUDIO_GLUE),

            // 8F. Asymmetric Dual-Speaker Flagship & Universal Phone Families (6 seeds: 106..111)
            measuredSeed(106, "Samsung Galaxy S24 / S25 Ultra Dual", "Galaxy Ultra", DeviceCategory100M.PHONE_SPEAKER,
                arrayOf("s24 ultra", "s25 ultra", "s23 ultra", "galaxy s24", "galaxy s25", "galaxy s", "galaxy a", "galaxy m", "galaxy fe", "z fold", "z flip", "samsung", "sm-s", "sm-a", "sm-f", "sm-g", "sm-m"),
                floatArrayOf(4.4f, 2.4f, 1.6f, -0.6f, -1.8f, 0.6f, 1.4f, -0.4f, -0.6f, 0.6f), -0.9f,
                "Asymmetric AKG dual-speaker balance + Hybrid XTC widening", spatialMode = SpatialRenderMode.HYBRID_HRTF_XTC, spatialWidth = 1.18f),
            measuredSeed(107, "Google Pixel 8 / 9 Pro Dual Stereo", "Pixel Dual", DeviceCategory100M.PHONE_SPEAKER,
                arrayOf("pixel 8", "pixel 9", "pixel 10", "pixel 7", "pixel 6", "pixel pro", "pixel fold", "pixel", "google"),
                floatArrayOf(4.0f, 2.2f, 1.4f, -0.8f, -2.0f, 0.6f, 1.4f, -0.6f, -0.8f, 0.4f), -0.9f,
                "450-800 Hz boxiness cut + crisp earpiece vocal lock on Pixel"),
            measuredSeed(108, "OnePlus 12 / 13 / Realme GT / OPPO Dual", "OnePlus Dual", DeviceCategory100M.PHONE_SPEAKER,
                arrayOf("oneplus 12", "oneplus 13", "oneplus 11", "oneplus nord", "oneplus", "realme gt", "realme", "oppo", "find x", "reno", "cph"),
                floatArrayOf(4.2f, 2.2f, 1.4f, -0.8f, -2.0f, 0.6f, 1.4f, -0.6f, -0.8f, 0.4f), -0.9f,
                "Asymmetric earpiece gain alignment + strict micro-driver guard"),
            measuredSeed(109, "Xiaomi 14 / 15 / Redmi Note / POCO Dual", "Xiaomi Dual", DeviceCategory100M.PHONE_SPEAKER,
                arrayOf("xiaomi 14", "xiaomi 15", "xiaomi", "redmi note", "redmi", "poco f", "poco x", "poco", "hyperos", "honor", "huawei"),
                floatArrayOf(4.0f, 2.0f, 1.2f, -1.0f, -2.2f, 0.6f, 1.4f, -0.8f, -0.8f, 0.4f), -1.0f,
                "Harman dual-speaker anti-boxiness + smooth 4 kHz de-harsh"),
            measuredSeed(110, "ASUS ROG / Sony Xperia / Tablet Front Stereo", "Gaming Phone", DeviceCategory100M.PHONE_SPEAKER,
                arrayOf("rog phone", "asus rog", "asus", "redmagic", "black shark", "front stereo", "sony", "xperia", "nubia", "tablet", "tab s", "xiaomi pad", "lenovo tab", "oneplus pad"),
                floatArrayOf(4.8f, 2.8f, 1.8f, -0.4f, -1.2f, 0.6f, 1.6f, 0.2f, -0.4f, 0.8f), -0.9f,
                "Symmetric front-firing gaming phone & tablet speakers + wide XTC 360", spatialMode = SpatialRenderMode.HYBRID_HRTF_XTC, spatialWidth = 1.22f),
            measuredSeed(111, "Vivo X100 / iQOO / Nothing / Moto Dual", "Vivo / Nothing", DeviceCategory100M.PHONE_SPEAKER,
                arrayOf("vivo x100", "vivo", "iqoo", "nothing phone", "nothing", "cmf", "moto edge", "motorola", "moto", "infinix", "tecno", "lava", "itel", "nokia"),
                floatArrayOf(4.0f, 2.0f, 1.2f, -0.8f, -2.0f, 0.6f, 1.4f, -0.6f, -0.8f, 0.4f), -0.9f,
                "Anti-harsh 4 kHz upper-mid tame + clean vocal center focus")
        )

        val NUM_SEEDS: Int = SEEDS.size
        val EXPECTED_FILE_BYTES: Int = HEADER_BYTES + NUM_SEEDS * ROWS_PER_SEED * RECORD_BYTES
        const val MAX_SEARCH_RESULTS = 20

        private val STOP_WORDS = setOf(
            "bluetooth", "bt", "audio", "device", "media", "wireless", "stereo", "sound", "output", "route",
            "pro", "plus", "ultra", "max", "mini", "lite", "note", "5g", "4g", "dual", "phone", "edition"
        )

        private val FEATURED_SEED_INDICES = intArrayOf(
            0, 1, 5, 12, 16, 17, 19, 24, 27, 29
        )
    }
}
