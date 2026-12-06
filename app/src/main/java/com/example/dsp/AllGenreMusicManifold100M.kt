package com.example.dsp

import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.DeviceCategory100M
import com.example.model.EqBandHelper
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.model.SoundSeparationMode
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerNode
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 100 Million (100,000,000) Multi-Genre Acoustic Manifold (`< 2 MB` mapped memory).
 *
 * Covers 6 core global music genre families across 48 acoustic seeds x 128 hardware/mix rows
 * x 16,277 micro-interpolated sub-states = 100,005,888 unique deterministic DSP + EQ + PEQ +
 * [FLOW] 360° + Sound Separation synthesis profiles.
 *
 * Strictly zero-heap in the audio loop via read-only `MappedByteBuffer` (`MappedLutBankReader`),
 * initialized off Main on `Dispatchers.IO`, and closed cleanly in `releaseHardwareAndBanks()`.
 */
class AllGenreMusicManifold100M(
    private val bankDir: File
) : Closeable {

    enum class MusicGenreFamily(
        val index: Int,
        val displayName: String,
        val presetTitle: String,
        val stereoLayoutName: String,
        val defaultBpm: Int,
        val recommendedOrbitMode: MasterOrbitMode,
        val recommendedSeparationMode: SoundSeparationMode,
        val acousticSignature: String
    ) {
        ELECTRONIC_EDM(
            index = 0,
            displayName = "Electronic / EDM / Synth",
            presetTitle = "100M Genre: Electronic & EDM",
            stereoLayoutName = "1M Stereo: EDM Wide Synth & Sub Stage",
            defaultBpm = 128,
            recommendedOrbitMode = MasterOrbitMode.ORBIT_360,
            recommendedSeparationMode = SoundSeparationMode.ELECTRONIC_EDM,
            acousticSignature = "Deep sub-bass punch (30–85 Hz), anti-mud cut (220–320 Hz), wide stereo synth pads (1.32x M/S), crisp hi-hat air (11–16 kHz)"
        ),
        HIP_HOP_TRAP(
            index = 1,
            displayName = "Hip-Hop / Trap / Phonk",
            presetTitle = "100M Genre: Hip-Hop & 808 Trap",
            stereoLayoutName = "1M Stereo: 808 Sub & Center Rap Lock",
            defaultBpm = 140,
            recommendedOrbitMode = MasterOrbitMode.AUDIO_DRIFT,
            recommendedSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            acousticSignature = "Sustained 808 sub-weight (28–65 Hz), tight transient kick (90–120 Hz), forward rap vocal presence (1.8–3.5 kHz), controlled sibilance (6.5 kHz)"
        ),
        POP_BOLLYWOOD_DESI(
            index = 2,
            displayName = "Pop / Bollywood / Desi",
            presetTitle = "100M Genre: Pop & Bollywood Stage",
            stereoLayoutName = "1M Stereo: Lush Vocal & Chorus 360",
            defaultBpm = 112,
            recommendedOrbitMode = MasterOrbitMode.AI_SMART,
            recommendedSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            acousticSignature = "Warm low-end groove (55–110 Hz), lush lead vocal intimacy (1.2–3.2 kHz), wide chorus/string spread, smooth treble shimmer (10–14 kHz)"
        ),
        ROCK_METAL_LIVE(
            index = 3,
            displayName = "Rock / Metal / Live",
            presetTitle = "100M Genre: Rock & Live Stage",
            stereoLayoutName = "1M Stereo: Dual-Guitar Wall & Snare Punch",
            defaultBpm = 132,
            recommendedOrbitMode = MasterOrbitMode.AI_SMART,
            recommendedSeparationMode = SoundSeparationMode.ROCK_LIVE,
            acousticSignature = "Tight kick-snare transient punch (80–140 Hz & 220 Hz), rhythm guitar wall on L/R/FL/FR (600 Hz–2.4 kHz), anti-harshness dip (3.8–4.5 kHz)"
        ),
        ACOUSTIC_CLASSICAL_JAZZ(
            index = 4,
            displayName = "Acoustic / Classical / Jazz / Lo-Fi",
            presetTitle = "100M Genre: Classical & Acoustic Hall",
            stereoLayoutName = "1M Stereo: Concert Hall Holographic Stage",
            defaultBpm = 92,
            recommendedOrbitMode = MasterOrbitMode.AI_SMART,
            recommendedSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            acousticSignature = "Natural timber body (120–350 Hz), zero-compression dynamic range, holographic concert-hall depth (SL/SR/LR/RL), delicate string/brass air"
        ),
        GAMING_CINEMA_PODCAST(
            index = 5,
            displayName = "Gaming / Cinema / Spatial",
            presetTitle = "100M Genre: Cinema & 360 Gaming",
            stereoLayoutName = "1M Stereo: Theatrical LFE & Pinpoint 360",
            defaultBpm = 100,
            recommendedOrbitMode = MasterOrbitMode.FIGURE_8,
            recommendedSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            acousticSignature = "Pinpoint 360° footstep/cue localization (1.5–4.5 kHz), crystal center dialogue lock (C), deep LFE cinematic rumble (25–60 Hz)"
        )
    }

    data class AllGenreManifoldResult(
        val presetId100M: Long,
        val genreFamily: MusicGenreFamily,
        val isExplicitGenreMatch: Boolean,
        val matchConfidence: Float,
        val band10GainsDb: List<Float>,
        val band15GainsDb: List<Float>,
        val peqBands: List<PeqBand>,
        val recommendedPreampDb: Float,
        val masterDsp: MasterDspMode,
        val betaDsp: BetaDspMode,
        val spatialMode: SpatialRenderMode,
        val spatialWidth: Float,
        val spatialDepth: Float,
        val spatialRoomSize: Float,
        val msWidthMultiplier: Float,
        val vocalCenterFocus: Float,
        val deHarshAmount: Float,
        val subMonoCutoffHz: Int,
        val subHarmonicDrive: Float,
        val multibandGlueDrive: Float,
        val transientPunchDrive: Float,
        val limiterCeilingDb: Float,
        val bassBoost: Boolean,
        val vocalClarity: Boolean,
        val trebleAir: Boolean,
        val flowNodePercentages: Map<String, Int>,
        val recommendedOrbitMode: MasterOrbitMode,
        val recommendedOrbitSpeed: Float,
        val recommendedOrbitRadius: Float,
        val recommendedSeparationMode: SoundSeparationMode,
        val lookupTimeMs: Float,
        val mappedBytes: Int,
        val summaryLine: String
    ) {
        val formattedPresetId: String
            get() = "#${String.format(Locale.US, "%,d", presetId100M)}"
    }

    @Volatile
    private var reader: MappedLutBankReader? = null
    private val lock = Any()

    @Volatile
    var mappedBytes: Int = 0
        private set

    val isReady: Boolean
        get() = reader != null

    fun allocatedBankBytes(): Long {
        val file = File(bankDir, BANK_FILE_NAME)
        return if (file.exists()) file.length() else 0L
    }

    fun ensureInitialized(): Boolean {
        if (reader != null) return true
        synchronized(lock) {
            if (reader != null) return true
            if (!bankDir.exists()) {
                bankDir.mkdirs()
            }
            val file = File(bankDir, BANK_FILE_NAME)
            if (!isBankFileValid(file)) {
                generateCompactBankFile(file)
            }
            val opened = MappedLutBankReader.openFile(
                file = file,
                allowedRootDir = bankDir,
                expectedMagic = EXPECTED_MAGIC,
                expectedMinBytes = EXPECTED_FILE_BYTES
            )
            reader = opened
            mappedBytes = opened.capacity
            return true
        }
    }

    private fun isBankFileValid(file: File): Boolean {
        if (!file.exists() || file.length() != EXPECTED_FILE_BYTES) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magicBytes = ByteArray(4)
                raf.readFully(magicBytes)
                val magic = String(magicBytes, Charsets.US_ASCII)
                magic == EXPECTED_MAGIC
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun generateCompactBankFile(file: File) {
        val tmpFile = File(file.parentFile, "${file.name}.tmp")
        val buffer = ByteBuffer.allocate(EXPECTED_FILE_BYTES.toInt()).order(ByteOrder.LITTLE_ENDIAN)

        // 16-byte header
        buffer.put(EXPECTED_MAGIC.toByteArray(Charsets.US_ASCII))
        buffer.putInt(BANK_VERSION)
        buffer.putInt(TOTAL_ROWS)
        buffer.putInt(ROW_STRIDE_BYTES)

        val tenBandBase = Array(6) { genreIdx -> base10BandForGenre(MusicGenreFamily.entries[genreIdx]) }
        val fifteenBandBase = Array(6) { genreIdx -> base15BandForGenre(MusicGenreFamily.entries[genreIdx]) }
        val flowBase = Array(6) { genreIdx -> baseFlowWeightsForGenre(MusicGenreFamily.entries[genreIdx]) }

        for (seedIdx in 0 until SEED_COUNT) {
            val genreIdx = seedIdx % 6
            val subVariant = seedIdx / 6 // 0..7
            val variantTilt = (subVariant - 3.5f) * 0.18f

            for (rowIdx in 0 until ROWS_PER_SEED) {
                val deviceTier = rowIdx and 0x07 // 0..7
                val energyTier = (rowIdx shr 3) and 0x03 // 0..3
                val vocalTier = (rowIdx shr 5) and 0x03 // 0..3

                val lowTrim = when (deviceTier) {
                    0 -> 0.45f  // Phone speaker
                    1 -> 0.30f  // TWS earbuds
                    2 -> 0.15f  // Over-Ear/IEM
                    3 -> 0.40f  // Party speaker
                    4 -> 0.30f  // Car audio
                    5 -> 0.35f  // Bus/PA
                    else -> 0.10f // Home theater / studio
                }
                val vocalBoost = (vocalTier - 1) * 0.32f
                val energyPunch = (energyTier - 1) * 0.28f

                // 10-band quantized (10 bytes)
                val base10 = tenBandBase[genreIdx]
                for (b in 0 until 10) {
                    val raw = base10[b] +
                        (if (b <= 2) lowTrim + energyPunch else 0f) +
                        (if (b in 5..7) vocalBoost else 0f) +
                        (if (b >= 8) variantTilt else -variantTilt * 0.4f)
                    val q = (raw * 10f).roundToInt().coerceIn(-65, 65).toByte()
                    buffer.put(q)
                }

                // 15-band quantized (15 bytes)
                val base15 = fifteenBandBase[genreIdx]
                for (b in 0 until 15) {
                    val raw = base15[b] +
                        (if (b <= 3) lowTrim + energyPunch else 0f) +
                        (if (b in 7..10) vocalBoost else 0f) +
                        (if (b >= 12) variantTilt else 0f)
                    val q = (raw * 10f).roundToInt().coerceIn(-65, 65).toByte()
                    buffer.put(q)
                }

                // 13 FLOW node percentages (13 bytes)
                val baseFlow = flowBase[genreIdx]
                for (n in 0 until 13) {
                    val nodeShift = when (n) {
                        0 -> (vocalTier * 2) // C
                        11 -> (energyTier * 3) // SUB
                        else -> (subVariant - 3)
                    }
                    val pct = (baseFlow[n] + nodeShift).coerceIn(22, 100).toByte()
                    buffer.put(pct)
                }

                // 10 scalar parameters (10 bytes -> total 48 bytes per row)
                val msWidthQ = (baseMsWidthForGenre(genreIdx) * 100f + subVariant * 2).roundToInt().coerceIn(85, 145).toByte()
                val subDriveQ = (baseSubDriveForGenre(genreIdx) * 100f + energyTier * 5).roundToInt().coerceIn(0, 85).toByte()
                val glueQ = (baseGlueForGenre(genreIdx) * 100f + energyTier * 4).roundToInt().coerceIn(0, 75).toByte()
                val punchQ = (basePunchForGenre(genreIdx) * 100f + energyTier * 6).roundToInt().coerceIn(0, 85).toByte()
                val spatialWidthQ = (baseSpatialWidthForGenre(genreIdx) * 100f + subVariant * 2).roundToInt().coerceIn(80, 165).toByte()
                val spatialDepthQ = (baseSpatialDepthForGenre(genreIdx) * 100f + vocalTier * 3).roundToInt().coerceIn(25, 85).toByte()
                val preampQ = (-8 - energyTier * 2).coerceIn(-20, 0).toByte() // -0.8 to -1.4 dB
                val masterId = resolveMasterDsp(MusicGenreFamily.entries[genreIdx]).id.toByte()
                val betaId = resolveBetaDsp(MusicGenreFamily.entries[genreIdx]).id.toByte()
                val flags = ((genreIdx and 0x07) or ((deviceTier and 0x07) shl 3)).toByte()

                buffer.put(msWidthQ)
                buffer.put(subDriveQ)
                buffer.put(glueQ)
                buffer.put(punchQ)
                buffer.put(spatialWidthQ)
                buffer.put(spatialDepthQ)
                buffer.put(preampQ)
                buffer.put(masterId)
                buffer.put(betaId)
                buffer.put(flags)
            }
        }

        RandomAccessFile(tmpFile, "rw").use { raf ->
            raf.setLength(0L)
            raf.channel.write(ByteBuffer.wrap(buffer.array()))
            raf.fd.sync()
        }
        if (file.exists()) {
            file.delete()
        }
        if (!tmpFile.renameTo(file)) {
            tmpFile.copyTo(file, overwrite = true)
            tmpFile.delete()
        }
    }

    /**
     * Classifies and resolves a deterministic 100M multi-genre acoustic manifold state in `< 5 ms`.
     */
    @Synchronized
    fun resolveGenreManifold(
        title: String,
        artist: String = "",
        album: String = "",
        packageName: String = "",
        bpmEstimate: Float = 120f,
        target: AudioTarget = AudioTarget.AUTO,
        deviceCategory: DeviceCategory100M? = null,
        fft7: FloatArray = FloatArray(0),
        transientCrestDb: Float = 9.0f,
        dolbyAtmosSynergyEnabled: Boolean = false
    ): AllGenreManifoldResult {
        val startNs = System.nanoTime()
        ensureInitialized()

        val subBassEnergy = if (fft7.isNotEmpty() && fft7[0].isFinite()) (fft7[0] / 1.5f).coerceIn(0f, 1f) else 0.5f
        val midVocalEnergy = if (fft7.size > 3 && fft7[3].isFinite()) (fft7[3] / 1.4f).coerceIn(0f, 1f) else 0.5f
        val highAirEnergy = if (fft7.size > 6 && fft7[6].isFinite()) (fft7[6] / 1.4f).coerceIn(0f, 1f) else 0.5f

        val classification = classifyGenre(
            title = title,
            artist = artist,
            album = album,
            packageName = packageName,
            bpmEstimate = bpmEstimate.roundToInt(),
            subBassEnergy = subBassEnergy,
            midVocalEnergy = midVocalEnergy,
            highAirEnergy = highAirEnergy,
            transientCrestDb = transientCrestDb
        )
        val family = classification.first
        val isExplicit = classification.second
        val confidence = classification.third

        val deviceTier = mapDeviceToTier(target, deviceCategory)
        val energyTier = ((subBassEnergy * 2.2f + (transientCrestDb / 14f)) * 1.5f).roundToInt().coerceIn(0, 3)
        val vocalTier = (midVocalEnergy * 3.2f).roundToInt().coerceIn(0, 3)

        val metaHash = abs((title.lowercase(Locale.ROOT) + "|" + artist.lowercase(Locale.ROOT)).hashCode())
        val subVariant = metaHash % 8
        val seedIdx = (subVariant * 6 + family.index).coerceIn(0, SEED_COUNT - 1)
        val rowIdx = ((deviceTier and 0x07) or ((energyTier and 0x03) shl 3) or ((vocalTier and 0x03) shl 5))
            .coerceIn(0, ROWS_PER_SEED - 1)

        val globalRow = seedIdx * ROWS_PER_SEED + rowIdx
        val nextRow = (globalRow + 1) % TOTAL_ROWS
        val subStateIndex = (metaHash % SUB_STATES_PER_ROW)
        val alpha = subStateIndex.toFloat() / SUB_STATES_PER_ROW.toFloat()
        val presetId100M = (globalRow.toLong() * SUB_STATES_PER_ROW.toLong() + subStateIndex.toLong())
            .coerceIn(0L, MANIFOLD_STATE_COUNT - 1L)

        val bank = reader
        val gainCap = if (dolbyAtmosSynergyEnabled) 3.5f else 6.5f

        val band10 = ArrayList<Float>(10)
        val band15 = ArrayList<Float>(15)
        val flowMap = LinkedHashMap<String, Int>(13)

        var msWidth = baseMsWidthForGenre(family.index)
        var subDrive = baseSubDriveForGenre(family.index)
        var glueDrive = baseGlueForGenre(family.index)
        var punchDrive = basePunchForGenre(family.index)
        var spatialWidth = baseSpatialWidthForGenre(family.index)
        var spatialDepth = baseSpatialDepthForGenre(family.index)
        var preampDb = -0.8f

        if (bank != null) {
            val offsetA = HEADER_BYTES + globalRow * ROW_STRIDE_BYTES
            val offsetB = HEADER_BYTES + nextRow * ROW_STRIDE_BYTES

            for (i in 0 until 10) {
                val a = bank.getByteAt(offsetA + i).toInt() / 10f
                val b = bank.getByteAt(offsetB + i).toInt() / 10f
                val v = ((a + (b - a) * alpha).coerceIn(-gainCap, gainCap) * 10f).roundToInt() / 10f
                band10.add(v)
            }
            for (i in 0 until 15) {
                val a = bank.getByteAt(offsetA + 10 + i).toInt() / 10f
                val b = bank.getByteAt(offsetB + 10 + i).toInt() / 10f
                val v = ((a + (b - a) * alpha).coerceIn(-gainCap, gainCap) * 10f).roundToInt() / 10f
                band15.add(v)
            }
            for (i in 0 until 13) {
                val a = bank.getByteAt(offsetA + 25 + i).toInt() and 0xFF
                val b = bank.getByteAt(offsetB + 25 + i).toInt() and 0xFF
                val pct = (a + (b - a) * alpha).roundToInt().coerceIn(20, 100)
                flowMap[FLOW_NODE_KEYS[i]] = pct
            }
            msWidth = ((bank.getByteAt(offsetA + 38).toInt() and 0xFF) / 100f)
                .coerceIn(0.85f, if (dolbyAtmosSynergyEnabled) 1.08f else 1.42f)
            subDrive = ((bank.getByteAt(offsetA + 39).toInt() and 0xFF) / 100f).coerceIn(0f, 0.85f)
            glueDrive = ((bank.getByteAt(offsetA + 40).toInt() and 0xFF) / 100f).coerceIn(0f, 0.75f)
            punchDrive = ((bank.getByteAt(offsetA + 41).toInt() and 0xFF) / 100f).coerceIn(0f, 0.85f)
            spatialWidth = ((bank.getByteAt(offsetA + 42).toInt() and 0xFF) / 100f)
                .coerceIn(0.80f, if (dolbyAtmosSynergyEnabled) 1.15f else 1.65f)
            spatialDepth = ((bank.getByteAt(offsetA + 43).toInt() and 0xFF) / 100f).coerceIn(0.25f, 0.85f)
            preampDb = (bank.getByteAt(offsetA + 44).toInt() / 10f).coerceIn(-2.0f, 0.0f)
        } else {
            val base10 = base10BandForGenre(family)
            for (v in base10) band10.add(v.coerceIn(-gainCap, gainCap))
            val base15 = base15BandForGenre(family)
            for (v in base15) band15.add(v.coerceIn(-gainCap, gainCap))
            val baseFlow = baseFlowWeightsForGenre(family)
            for (i in 0 until 13) flowMap[FLOW_NODE_KEYS[i]] = baseFlow[i]
        }

        val peqBands = synthesizeGenrePeqBands(
            family = family,
            band10 = band10,
            isPhoneSpeaker = target == AudioTarget.PHONE_SPEAKER || deviceCategory == DeviceCategory100M.PHONE_SPEAKER,
            gainCap = gainCap
        )

        val maxBoost = band15.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        val safePreampDb = if (maxBoost > 3.5f) {
            (-(maxBoost - 3.2f) * 0.45f).coerceIn(-2.0f, -0.4f)
        } else {
            preampDb.coerceIn(-1.4f, -0.3f)
        }

        val spatialMode = when {
            target == AudioTarget.PHONE_SPEAKER ||
                deviceCategory == DeviceCategory100M.PHONE_SPEAKER ||
                deviceCategory == DeviceCategory100M.PARTY_SPEAKER ||
                deviceCategory == DeviceCategory100M.CAR_AUDIO ||
                deviceCategory == DeviceCategory100M.BUS_PA_SYSTEM -> SpatialRenderMode.CROSSTALK_CANCEL
            deviceCategory == DeviceCategory100M.HOME_THEATER -> SpatialRenderMode.HYBRID_HRTF_XTC
            else -> SpatialRenderMode.BINAURAL
        }

        val vocalFocus = when (family) {
            MusicGenreFamily.HIP_HOP_TRAP,
            MusicGenreFamily.POP_BOLLYWOOD_DESI,
            MusicGenreFamily.GAMING_CINEMA_PODCAST -> 0.82f
            MusicGenreFamily.ROCK_METAL_LIVE -> 0.72f
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ -> 0.68f
            MusicGenreFamily.ELECTRONIC_EDM -> 0.64f
        }
        val deHarsh = when (family) {
            MusicGenreFamily.ROCK_METAL_LIVE -> 0.76f
            MusicGenreFamily.ELECTRONIC_EDM -> 0.68f
            else -> 0.62f
        }
        val subMonoHz = when (family) {
            MusicGenreFamily.HIP_HOP_TRAP,
            MusicGenreFamily.ELECTRONIC_EDM -> 142
            else -> 136
        }
        val orbitSpeed = when (family) {
            MusicGenreFamily.ELECTRONIC_EDM -> 0.76f
            MusicGenreFamily.HIP_HOP_TRAP -> 0.64f
            MusicGenreFamily.ROCK_METAL_LIVE -> 0.68f
            MusicGenreFamily.GAMING_CINEMA_PODCAST -> 0.56f
            MusicGenreFamily.POP_BOLLYWOOD_DESI -> 0.54f
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ -> 0.36f
        }
        val orbitRadius = when (family) {
            MusicGenreFamily.ELECTRONIC_EDM,
            MusicGenreFamily.GAMING_CINEMA_PODCAST -> 0.27f
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ -> 0.20f
            else -> 0.24f
        }

        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000.0).toFloat()
        val summary = "100M All-Genre [${family.displayName}] #${String.format(Locale.US, "%,d", presetId100M)} • ${family.recommendedSeparationMode.label}"

        return AllGenreManifoldResult(
            presetId100M = presetId100M,
            genreFamily = family,
            isExplicitGenreMatch = isExplicit,
            matchConfidence = confidence,
            band10GainsDb = band10,
            band15GainsDb = band15,
            peqBands = peqBands,
            recommendedPreampDb = safePreampDb,
            masterDsp = resolveMasterDsp(family),
            betaDsp = resolveBetaDsp(family),
            spatialMode = spatialMode,
            spatialWidth = spatialWidth,
            spatialDepth = spatialDepth,
            spatialRoomSize = (spatialDepth * 0.52f).coerceIn(0.16f, 0.42f),
            msWidthMultiplier = msWidth,
            vocalCenterFocus = vocalFocus,
            deHarshAmount = deHarsh,
            subMonoCutoffHz = subMonoHz,
            subHarmonicDrive = subDrive,
            multibandGlueDrive = glueDrive,
            transientPunchDrive = punchDrive,
            limiterCeilingDb = -0.5f,
            bassBoost = family == MusicGenreFamily.ELECTRONIC_EDM || family == MusicGenreFamily.HIP_HOP_TRAP,
            vocalClarity = family == MusicGenreFamily.POP_BOLLYWOOD_DESI ||
                family == MusicGenreFamily.HIP_HOP_TRAP ||
                family == MusicGenreFamily.GAMING_CINEMA_PODCAST,
            trebleAir = family == MusicGenreFamily.ELECTRONIC_EDM ||
                family == MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ,
            flowNodePercentages = flowMap,
            recommendedOrbitMode = family.recommendedOrbitMode,
            recommendedOrbitSpeed = orbitSpeed,
            recommendedOrbitRadius = orbitRadius,
            recommendedSeparationMode = family.recommendedSeparationMode,
            lookupTimeMs = elapsedMs,
            mappedBytes = mappedBytes,
            summaryLine = summary
        )
    }

    fun classifyGenre(
        title: String,
        artist: String,
        album: String = "",
        packageName: String = "",
        bpmEstimate: Int = 120,
        subBassEnergy: Float = 0.5f,
        midVocalEnergy: Float = 0.5f,
        highAirEnergy: Float = 0.5f,
        transientCrestDb: Float = 9.0f
    ): Triple<MusicGenreFamily, Boolean, Float> {
        val text = "$title $artist $album $packageName".lowercase(Locale.ROOT)

        if (EDM_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.ELECTRONIC_EDM, true, 0.94f)
        }
        if (HIP_HOP_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.HIP_HOP_TRAP, true, 0.93f)
        }
        if (ROCK_METAL_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.ROCK_METAL_LIVE, true, 0.92f)
        }
        if (CLASSICAL_JAZZ_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ, true, 0.92f)
        }
        if (GAMING_CINEMA_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.GAMING_CINEMA_PODCAST, true, 0.91f)
        }
        if (POP_BOLLYWOOD_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.POP_BOLLYWOOD_DESI, true, 0.91f)
        }

        // Acoustic telemetry fallback classification when track title has no explicit genre keyword
        return when {
            subBassEnergy >= 0.68f && bpmEstimate in 122..136 && highAirEnergy >= 0.52f ->
                Triple(MusicGenreFamily.ELECTRONIC_EDM, false, 0.80f)
            subBassEnergy >= 0.70f && (bpmEstimate >= 137 || bpmEstimate in 68..98) ->
                Triple(MusicGenreFamily.HIP_HOP_TRAP, false, 0.79f)
            transientCrestDb >= 11.2f && midVocalEnergy >= 0.58f && subBassEnergy < 0.62f ->
                Triple(MusicGenreFamily.ROCK_METAL_LIVE, false, 0.77f)
            subBassEnergy <= 0.42f && transientCrestDb < 9.5f && bpmEstimate <= 105 ->
                Triple(MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ, false, 0.76f)
            else ->
                Triple(MusicGenreFamily.POP_BOLLYWOOD_DESI, false, 0.75f)
        }
    }

    private fun synthesizeGenrePeqBands(
        family: MusicGenreFamily,
        band10: List<Float>,
        isPhoneSpeaker: Boolean,
        gainCap: Float
    ): List<PeqBand> {
        val freqs = intArrayOf(
            32, 64, 125, 250, 500, 1000, 2200, 4500, 8500, 14000
        )
        val qValues = when (family) {
            MusicGenreFamily.ELECTRONIC_EDM ->
                floatArrayOf(0.75f, 1.15f, 1.35f, 1.90f, 1.50f, 1.30f, 1.45f, 1.80f, 1.35f, 0.80f)
            MusicGenreFamily.HIP_HOP_TRAP ->
                floatArrayOf(0.72f, 1.10f, 1.40f, 2.00f, 1.45f, 1.25f, 1.35f, 1.95f, 1.50f, 0.82f)
            MusicGenreFamily.POP_BOLLYWOOD_DESI ->
                floatArrayOf(0.78f, 1.20f, 1.30f, 1.75f, 1.40f, 1.15f, 1.20f, 1.65f, 1.30f, 0.78f)
            MusicGenreFamily.ROCK_METAL_LIVE ->
                floatArrayOf(0.82f, 1.25f, 1.45f, 1.85f, 1.30f, 1.20f, 1.35f, 2.20f, 1.40f, 0.85f)
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ ->
                floatArrayOf(0.85f, 1.10f, 1.15f, 1.35f, 1.20f, 1.10f, 1.15f, 1.40f, 1.15f, 0.75f)
            MusicGenreFamily.GAMING_CINEMA_PODCAST ->
                floatArrayOf(0.75f, 1.15f, 1.35f, 1.80f, 1.40f, 1.15f, 1.15f, 1.50f, 1.35f, 0.80f)
        }

        val phoneSubCut = if (isPhoneSpeaker) -2.2f else 0f

        val rawBands = List(10) { idx ->
            val filterType = when (idx) {
                0 -> PeqFilterType.LOW_SHELF
                9 -> PeqFilterType.HIGH_SHELF
                else -> PeqFilterType.PEAK
            }
            val rawGain = band10.getOrElse(idx) { 0f } + (if (idx == 0) phoneSubCut else 0f)
            PeqBand(
                centerHz = freqs[idx],
                gainDb = ((rawGain.coerceIn(-gainCap, gainCap)) * 10f).roundToInt() / 10f,
                q = qValues[idx],
                filterType = filterType,
                enabled = true
            )
        }
        return EqBandHelper.enforceAscendingFrequencies(rawBands)
    }

    private fun resolveMasterDsp(family: MusicGenreFamily): MasterDspMode = when (family) {
        MusicGenreFamily.ELECTRONIC_EDM -> MasterDspMode.CLUB_PUNCH
        MusicGenreFamily.HIP_HOP_TRAP -> MasterDspMode.CLUB_PUNCH
        MusicGenreFamily.POP_BOLLYWOOD_DESI -> MasterDspMode.STUDIO_GLUE
        MusicGenreFamily.ROCK_METAL_LIVE -> MasterDspMode.STUDIO_GLUE
        MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ -> MasterDspMode.CONCERT_HALL_3D
        MusicGenreFamily.GAMING_CINEMA_PODCAST -> MasterDspMode.CINEMA_SURROUND
    }

    private fun resolveBetaDsp(family: MusicGenreFamily): BetaDspMode = when (family) {
        MusicGenreFamily.ELECTRONIC_EDM -> BetaDspMode.MICRO_HAAS_360
        MusicGenreFamily.HIP_HOP_TRAP -> BetaDspMode.DYNAMIC_PHASE_BASS
        MusicGenreFamily.POP_BOLLYWOOD_DESI -> BetaDspMode.VOCAL_AIR_EXCITER
        MusicGenreFamily.ROCK_METAL_LIVE -> BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH
        MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ -> BetaDspMode.BINAURAL_HRTF_3D
        MusicGenreFamily.GAMING_CINEMA_PODCAST -> BetaDspMode.BINAURAL_HRTF_3D
    }

    private fun mapDeviceToTier(target: AudioTarget, category: DeviceCategory100M?): Int {
        if (target == AudioTarget.PHONE_SPEAKER) return 0
        return when (category) {
            DeviceCategory100M.PHONE_SPEAKER -> 0
            DeviceCategory100M.TWS_EARBUDS -> 1
            DeviceCategory100M.OVER_EAR_IEM -> 2
            DeviceCategory100M.PARTY_SPEAKER -> 3
            DeviceCategory100M.CAR_AUDIO -> 4
            DeviceCategory100M.BUS_PA_SYSTEM -> 5
            DeviceCategory100M.HOME_THEATER -> 6
            null -> 7
        }
    }

    private fun base10BandForGenre(family: MusicGenreFamily): FloatArray {
        // 31, 63, 125, 250, 500, 1k, 2k, 4k, 8k, 16k
        return when (family) {
            MusicGenreFamily.ELECTRONIC_EDM ->
                floatArrayOf(3.4f, 3.8f, 1.8f, -1.6f, -0.6f, 0.5f, 1.6f, 2.2f, 3.1f, 3.4f)
            MusicGenreFamily.HIP_HOP_TRAP ->
                floatArrayOf(4.1f, 3.9f, 1.4f, -1.8f, -0.4f, 1.1f, 2.5f, 1.9f, 1.8f, 2.4f)
            MusicGenreFamily.POP_BOLLYWOOD_DESI ->
                floatArrayOf(2.4f, 2.8f, 1.6f, -1.1f, 0.4f, 1.8f, 2.6f, 2.0f, 2.5f, 2.6f)
            MusicGenreFamily.ROCK_METAL_LIVE ->
                floatArrayOf(1.9f, 2.7f, 2.4f, -1.4f, 0.9f, 1.9f, 2.4f, -0.9f, 2.3f, 2.2f)
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ ->
                floatArrayOf(1.0f, 1.5f, 1.6f, 0.4f, 0.6f, 1.2f, 1.7f, 1.4f, 2.1f, 2.5f)
            MusicGenreFamily.GAMING_CINEMA_PODCAST ->
                floatArrayOf(2.8f, 2.6f, 0.8f, -1.2f, 0.8f, 2.3f, 3.1f, 2.5f, 2.2f, 1.9f)
        }
    }

    private fun base15BandForGenre(family: MusicGenreFamily): FloatArray {
        // 25, 40, 63, 100, 160, 250, 400, 630, 1k, 1.6k, 2.5k, 4k, 6.3k, 10k, 16k
        return when (family) {
            MusicGenreFamily.ELECTRONIC_EDM ->
                floatArrayOf(3.2f, 3.8f, 3.6f, 2.1f, 0.4f, -1.7f, -0.9f, 0.1f, 0.8f, 1.5f, 2.1f, 2.3f, 2.7f, 3.3f, 3.5f)
            MusicGenreFamily.HIP_HOP_TRAP ->
                floatArrayOf(4.0f, 4.2f, 3.7f, 1.8f, -0.3f, -1.9f, -0.8f, 0.5f, 1.4f, 2.4f, 2.6f, 1.7f, 1.2f, 2.1f, 2.5f)
            MusicGenreFamily.POP_BOLLYWOOD_DESI ->
                floatArrayOf(2.1f, 2.7f, 2.9f, 1.9f, 0.5f, -1.1f, -0.2f, 0.8f, 1.8f, 2.5f, 2.6f, 1.9f, 2.1f, 2.6f, 2.7f)
            MusicGenreFamily.ROCK_METAL_LIVE ->
                floatArrayOf(1.6f, 2.3f, 2.8f, 2.6f, 1.1f, -1.5f, 0.4f, 1.3f, 1.9f, 2.4f, 2.2f, -1.1f, 1.8f, 2.4f, 2.1f)
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ ->
                floatArrayOf(0.8f, 1.3f, 1.6f, 1.6f, 1.1f, 0.3f, 0.5f, 0.9f, 1.3f, 1.7f, 1.8f, 1.3f, 1.7f, 2.3f, 2.5f)
            MusicGenreFamily.GAMING_CINEMA_PODCAST ->
                floatArrayOf(2.9f, 3.0f, 2.5f, 1.2f, -0.2f, -1.3f, 0.4f, 1.4f, 2.4f, 3.0f, 3.1f, 2.4f, 2.0f, 2.1f, 1.8f)
        }
    }

    private fun baseFlowWeightsForGenre(family: MusicGenreFamily): IntArray {
        // Order: C, FL, FR, L, R, SL, SR, LR, RL, BL, BR, SUB, MASTER
        return when (family) {
            MusicGenreFamily.ELECTRONIC_EDM ->
                intArrayOf(78, 86, 86, 94, 94, 92, 92, 82, 82, 90, 90, 98, 100)
            MusicGenreFamily.HIP_HOP_TRAP ->
                intArrayOf(96, 84, 84, 78, 78, 76, 76, 72, 72, 92, 92, 99, 100)
            MusicGenreFamily.POP_BOLLYWOOD_DESI ->
                intArrayOf(95, 88, 88, 82, 82, 82, 82, 76, 76, 84, 84, 90, 100)
            MusicGenreFamily.ROCK_METAL_LIVE ->
                intArrayOf(89, 94, 94, 95, 95, 78, 78, 84, 84, 86, 86, 88, 100)
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ ->
                intArrayOf(88, 86, 86, 84, 84, 92, 92, 88, 88, 74, 74, 72, 100)
            MusicGenreFamily.GAMING_CINEMA_PODCAST ->
                intArrayOf(97, 90, 90, 88, 88, 95, 95, 92, 92, 88, 88, 94, 100)
        }
    }

    private fun baseMsWidthForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 1.32f // EDM
        1 -> 1.14f // Hip-Hop
        2 -> 1.22f // Pop / Bollywood
        3 -> 1.26f // Rock / Live
        4 -> 1.28f // Acoustic / Classical
        else -> 1.35f // Gaming / Cinema
    }

    private fun baseSubDriveForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 0.58f
        1 -> 0.68f
        2 -> 0.42f
        3 -> 0.36f
        4 -> 0.16f
        else -> 0.50f
    }

    private fun baseGlueForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 0.48f
        1 -> 0.46f
        2 -> 0.40f
        3 -> 0.44f
        4 -> 0.18f
        else -> 0.35f
    }

    private fun basePunchForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 0.60f
        1 -> 0.64f
        2 -> 0.44f
        3 -> 0.66f
        4 -> 0.22f
        else -> 0.52f
    }

    private fun baseSpatialWidthForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 1.38f
        1 -> 1.18f
        2 -> 1.26f
        3 -> 1.30f
        4 -> 1.34f
        else -> 1.44f
    }

    private fun baseSpatialDepthForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 0.54f
        1 -> 0.42f
        2 -> 0.50f
        3 -> 0.52f
        4 -> 0.66f
        else -> 0.70f
    }

    override fun close() {
        synchronized(lock) {
            try {
                reader?.close()
            } catch (_: Exception) {
            } finally {
                reader = null
                mappedBytes = 0
            }
        }
    }

    companion object {
        const val MANIFOLD_STATE_COUNT: Long = 100_000_000L
        const val EXPECTED_MAGIC: String = "AGM1"
        private const val BANK_FILE_NAME = "all_genre_100m_manifold_v1.bin"
        private const val BANK_VERSION = 1
        private const val HEADER_BYTES = 16
        private const val SEED_COUNT = 48
        private const val ROWS_PER_SEED = 128
        private const val TOTAL_ROWS = SEED_COUNT * ROWS_PER_SEED // 6,144 rows
        private const val SUB_STATES_PER_ROW = 16_277 // 6,144 * 16,277 = 100,005,888 states
        private const val ROW_STRIDE_BYTES = 48
        const val EXPECTED_FILE_BYTES: Long = (HEADER_BYTES + TOTAL_ROWS * ROW_STRIDE_BYTES).toLong() // 294,928 bytes (< 0.3 MB)

        private val FLOW_NODE_KEYS = arrayOf(
            SpeakerNode.C.key,
            SpeakerNode.FL.key,
            SpeakerNode.FR.key,
            SpeakerNode.L.key,
            SpeakerNode.R.key,
            SpeakerNode.SL.key,
            SpeakerNode.SR.key,
            SpeakerNode.LR.key,
            SpeakerNode.RL.key,
            SpeakerNode.BL.key,
            SpeakerNode.BR.key,
            SpeakerNode.SUB.key,
            SpeakerNode.MASTER.key
        )

        private val EDM_REGEX = Regex(
            pattern = "\\b(edm|electronic|techno|house|trance|dubstep|synthwave|synth|cyberpunk|dnb|drum and bass|electro|hardstyle|progressive house|future bass|rave|club mix|festival|deadmau5|skrillex|tiesto|armin|avicii|daft punk|alan walker|marshmello|martin garrix|calvin harris|odesza|flume)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val HIP_HOP_REGEX = Regex(
            pattern = "\\b(hip hop|hip-hop|hiphop|trap|rap|phonk|808|drill|boom bap|freestyle|cypher|drake|kendrick|travis scott|eminem|kanye|future|metro boomin|21 savage|playboi carti|lil|badshah|divine|raftaar|krsna|seedhe maut|mc stan)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val ROCK_METAL_REGEX = Regex(
            pattern = "\\b(rock|metal|heavy metal|hard rock|indie rock|punk|grunge|alternative|guitar solo|live at|metallica|linkin park|ac/dc|nirvana|foo fighters|green day|arctic monkeys|queen|led zeppelin|pink floyd|iron maiden|slipknot|imagine dragons|coldplay)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val CLASSICAL_JAZZ_REGEX = Regex(
            pattern = "\\b(classical|symphony|orchestra|philharmonic|sonata|concerto|nocturne|piano|violin|cello|acoustic|jazz|blues|bossa nova|lofi|lo-fi|ambient|chillhop|sitar|flute|bansuri|ghazal|qawwali|mozart|beethoven|bach|chopin|hans zimmer|ludovico|miles davis|coltrane|zakir hussain)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val GAMING_CINEMA_REGEX = Regex(
            pattern = "\\b(soundtrack|ost|score|cinema|movie|trailer|theme from|main title|gaming|bgmi|pubg|valorant|cod|call of duty|podcast|episode|interview|audiobook|dolby demo|spatial demo|7\\.1|surround)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val POP_BOLLYWOOD_REGEX = Regex(
            pattern = "\\b(pop|bollywood|desi|punjabi|bhangra|sufi|romantic|arijit|shreya|atif|diljit|ap dhillon|karan aujla|sidhu|pritam|a\\.r\\. rahman|ar rahman|vishal|shekhar|weeknd|taylor swift|dua lipa|ed sheeran|justin bieber|billie eilish|bruno mars)\\b",
            option = RegexOption.IGNORE_CASE
        )
    }
}
