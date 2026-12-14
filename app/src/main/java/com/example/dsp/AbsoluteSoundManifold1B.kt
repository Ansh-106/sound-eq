package com.example.dsp

import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.EqBandHelper
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerNode
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1 Billion (`1,000,000,000`) Unified Absolute Sound Manifold (`AbsoluteSoundManifold1B`):
 *
 * Lightweight, zero-heap-bloat acoustic manifold backed by a read-only OS-page-cached
 * [MappedLutBankReader] (`~1.57 MB` binary file `< 4 MB` RAM) + deterministic parametric
 * multi-dimensional interpolation (`128 centroids × 256 basis rows × 30,518 sub-states =
 * 1,000,013,824` states >= `1,000,000,000`).
 *
 * Unifies **every** Studio EQ parameter in a single `< 5 ms` query across:
 * - Output Device Class ([DeviceCategory100M])
 * - Active App Acoustic Category ([AppAcousticCategory]: Music, Video/YouTube, Podcast/Speech, Gaming)
 * - Live 7-Band FFT Spectrum + Beat/Tempo Pacing (`BPM`, `onsetFlux`, `rmsEnergy`)
 * - Dolby Atmos Synergy caps & Pin-ON ("Build Around It") rules
 */
class AbsoluteSoundManifold1B(
    private val bankDir: File,
    val pahariManifold: PahariMusicManifold100M = PahariMusicManifold100M(bankDir),
    val allGenreManifold: AllGenreMusicManifold100M = AllGenreMusicManifold100M(bankDir)
) : Closeable {

    enum class AppAcousticCategory(val id: Int, val label: String) {
        MUSIC(0, "Music"),
        VIDEO_YOUTUBE(1, "Video / Cinema"),
        PODCAST_SPEECH(2, "Podcast / Speech"),
        GAMING(3, "Gaming / Esports");

        companion object {
            fun fromId(id: Int): AppAcousticCategory =
                entries.getOrElse(id.coerceIn(0, entries.lastIndex)) { MUSIC }
        }
    }

    data class AbsoluteSoundVector1B(
        val presetId1B: Long,
        val deviceCategory: DeviceCategory100M,
        val appCategory: AppAcousticCategory,
        val bands10: List<Float>,
        val bands15: List<Float>,
        val peqBands: List<PeqBand>,
        val preampDb: Float,
        val masterDsp: MasterDspMode,
        val betaDsp: BetaDspMode,
        val msImagerWidth: Float,
        val vocalCenterFocus: Float,
        val subExciterAmount: Float,
        val multibandGlueAmount: Float,
        val transientPunchAmount: Float,
        val limiterCeilingDb: Float,
        val spatialMode: SpatialRenderMode,
        val spatialWidth: Float,
        val spatialDepth: Float,
        val spatialRoomSize: Float,
        val deHarshAmount: Float,
        val subMonoCutoffHz: Int,
        val flowPercentages: Map<String, Int>,
        val recommendedOrbitMode: MasterOrbitMode,
        val recommendedRampMs: Int,
        val loudnessCompensationDb: Float,
        val bassBoost: Boolean,
        val vocalClarity: Boolean,
        val trebleAir: Boolean,
        val speakerProtection: Boolean,
        val dolbySynergyApplied: Boolean,
        val lookupTimeMs: Float,
        val mappedBytes: Int,
        val pahariSubGenre: PahariMusicManifold100M.PahariSubGenre? = null,
        val pahariPresetId100M: Long = 0L,
        val allGenreFamily: AllGenreMusicManifold100M.MusicGenreFamily? = null,
        val allGenrePresetId100M: Long = 0L,
        val recommendedSeparationMode: com.example.model.SoundSeparationMode = com.example.model.SoundSeparationMode.PAHARI_FOLK
    ) {
        val formattedPresetId1B: String
            get() = "#${String.format(Locale.US, "%,d", presetId1B)}"
    }

    private var reader: MappedLutBankReader? = null

    // Pre-allocated scratch buffers (zero heap churn during live queries)
    private val queryFftKey = IntArray(7)
    private val scratchBands10 = FloatArray(10)
    private val scratchFlow12 = IntArray(12)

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
            buildUnifiedBankStreaming(file)
        }

        reader?.close()
        reader = null
        isReady = false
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
     * Queries the 1 Billion (`1,000,000,000`) Unified Absolute Sound Manifold in `< 5 ms`
     * with zero bulk heap allocations, resolving a complete cohesive tuning vector covering
     * 10-Band, 15-Band, PEQ (`Low Shelf` / `Peak` / `High Shelf`), Master/Beta DSP, Industry Rack,
     * 3D Spatial, `[FLOW]` 13-node percentages, Beat-Synced ramp speed, Dolby Synergy, Pin-ON,
     * and 100M Pahari Song Manifold sub-genre matching.
     */
    @Synchronized
    fun queryUnified(
        fft7: FloatArray,
        deviceCategory: DeviceCategory100M,
        appCategory: AppAcousticCategory = AppAcousticCategory.MUSIC,
        bpm: Float = 104f,
        onsetFlux: Float = 0.1f,
        rmsEnergy: Float = 0.65f,
        dolbySynergyActive: Boolean = false,
        userPinnedBassBoost: Boolean = false,
        userPinnedVocalClarity: Boolean = false,
        userPinnedTrebleAir: Boolean = false,
        userPinnedSpeakerProtection: Boolean = false,
        currentBands10: List<Float>? = null,
        currentPreampDb: Float = -1.0f,
        trackTitle: String = "",
        trackArtist: String = "",
        musicVolumeRatio: Float = 0.60f,
        precomputedPahariMatch: PahariMusicManifold100M.PahariManifoldMatch? = null,
        precomputedAllGenreMatch: AllGenreMusicManifold100M.AllGenreManifoldResult? = null,
        hasPrecomputedGenreMatches: Boolean = false
    ): AbsoluteSoundVector1B {
        ensureInitialized()
        val rdr = reader ?: return fallbackVector(
            deviceCategory = deviceCategory,
            appCategory = appCategory,
            dolbySynergyActive = dolbySynergyActive
        )
        val t0 = System.nanoTime()

        for (i in 0 until 7) {
            val raw = if (i < fft7.size) fft7[i] else 0.7f
            val finite = if (raw.isFinite()) raw.coerceIn(0f, 3.0f) else 0.7f
            queryFftKey[i] = (finite * 42.0f).roundToInt().coerceIn(-127, 127)
        }
        val safeBpm = if (bpm.isFinite()) bpm.coerceIn(55f, 190f) else 104f
        val safeFlux = if (onsetFlux.isFinite()) onsetFlux.coerceIn(0f, 2.5f) else 0.1f
        val safeRms = if (rmsEnergy.isFinite()) rmsEnergy.coerceIn(0f, 2.5f) else 0.65f
        val bpmTier = ((safeBpm - 60f) / 35f).roundToInt().coerceIn(0, 3)
        val fluxByte = (safeFlux * 80f).roundToInt().coerceIn(0, 127)
        val dolbyByte = if (dolbySynergyActive) 1 else 0

        // Stage 1: Score 128 centroids across Device Class, App Category, FFT-7 & Beat Tier
        val centroidBase = HEADER_BYTES
        var bestCentroid = 0
        var bestCentroidScore = Int.MAX_VALUE
        for (c in 0 until NUM_CENTROIDS) {
            val off = centroidBase + c * CENTROID_KEY_BYTES
            val cDev = uByte(rdr, off)
            val cApp = uByte(rdr, off + 1)
            var dist = if (cDev == deviceCategory.id) 0 else 480
            dist += if (cApp == appCategory.id) 0 else 360
            for (k in 0 until 7) {
                dist += abs(sByte(rdr, off + 2 + k) - queryFftKey[k])
            }
            dist += abs(uByte(rdr, off + 9) - bpmTier) * 18
            dist += abs(uByte(rdr, off + 10) - fluxByte) / 2
            dist += abs(uByte(rdr, off + 11) - dolbyByte) * 14
            if (dist < bestCentroidScore) {
                bestCentroidScore = dist
                bestCentroid = c
            }
        }

        // Stage 2: Scan winning centroid's 256 basis rows using L2 acoustic distance
        val rowsBase = HEADER_BYTES + NUM_CENTROIDS * CENTROID_KEY_BYTES
        val clusterByteOffset = rowsBase + bestCentroid * BASES_PER_CENTROID * RECORD_BYTES
        var bestRowIdx = 0
        var bestRowOff = clusterByteOffset
        var bestRowDistSq = Int.MAX_VALUE

        for (r in 0 until BASES_PER_CENTROID) {
            val rOff = clusterByteOffset + r * RECORD_BYTES
            var dSq = 0
            for (j in 0 until 7) {
                val diff = sByte(rdr, rOff + j) - queryFftKey[j]
                dSq += diff * diff
            }
            val rowDev = uByte(rdr, rOff + 7)
            val rowApp = uByte(rdr, rOff + 8)
            if (rowDev != deviceCategory.id) dSq += 4000
            if (rowApp != appCategory.id) dSq += 3000
            if (dSq < bestRowDistSq) {
                bestRowDistSq = dSq
                bestRowOff = rOff
                bestRowIdx = r
            }
        }

        // Stage 3: Compute deterministic 30,518 parametric sub-state index -> 1..1,000,000,000 ID
        val pinMask = (if (userPinnedBassBoost) 1 else 0) or
            (if (userPinnedVocalClarity) 2 else 0) or
            (if (userPinnedTrebleAir) 4 else 0) or
            (if (userPinnedSpeakerProtection) 8 else 0)
        val spectralSig = ((queryFftKey[0] + 128) * 131 + (queryFftKey[3] + 128) * 53 + (queryFftKey[6] + 128) * 29) and 0x7FFF
        val bpmSig = (safeBpm.roundToInt() * 37 + (safeFlux * 100f).roundToInt() * 11 + pinMask * 17 + dolbyByte * 7)
        val subState = abs(spectralSig + bpmSig).toLong() % SUB_STATES_PER_BASIS
        val linearState = (bestCentroid.toLong() * BASES_PER_CENTROID + bestRowIdx.toLong()) * SUB_STATES_PER_BASIS + subState
        val presetId1B = (linearState % MANIFOLD_STATE_COUNT) + 1L

        // Parametric continuous micro-delta derived from subState (-0.35 .. +0.35 dB)
        val microRatio = ((subState % 701L) - 350L) / 1000.0f // -0.35..+0.35

        for (i in 0 until 10) {
            val rawDb = sByte(rdr, bestRowOff + 9 + i) / 10.0f + microRatio * (if (i <= 2) 0.6f else 0.45f)
            scratchBands10[i] = rawDb.coerceIn(-9.0f, 9.0f)
        }

        var preamp = -(uByte(rdr, bestRowOff + 19) / 50.0f).coerceIn(0.0f, 2.0f)
        val modesPacked = uByte(rdr, bestRowOff + 20)
        var masterDsp = MasterDspMode.fromId(modesPacked and 0x0F)
        var betaDsp = BetaDspMode.fromId((modesPacked ushr 4) and 0x0F)

        val spatialOrbitPacked = uByte(rdr, bestRowOff + 21)
        var spatialMode = when (spatialOrbitPacked and 0x03) {
            0 -> SpatialRenderMode.BINAURAL
            1 -> SpatialRenderMode.CROSSTALK_CANCEL
            else -> SpatialRenderMode.HYBRID_HRTF_XTC
        }
        var orbitMode = MasterOrbitMode.entries.getOrElse((spatialOrbitPacked ushr 2) and 0x07) {
            MasterOrbitMode.AUDIO_DRIFT
        }
        var bassBoost = (spatialOrbitPacked and 0x20) != 0
        var vocalClarity = (spatialOrbitPacked and 0x40) != 0
        var trebleAir = (spatialOrbitPacked and 0x80) != 0
        var speakerProtect = deviceCategory == DeviceCategory100M.PHONE_SPEAKER ||
            deviceCategory == DeviceCategory100M.PARTY_SPEAKER ||
            deviceCategory == DeviceCategory100M.BUS_PA_SYSTEM

        var spatialWidth = (uByte(rdr, bestRowOff + 22) + 50) / 100.0f
        val spatialDepth = (uByte(rdr, bestRowOff + 23) / 100.0f).coerceIn(0.15f, 0.85f)
        var spatialRoom = (uByte(rdr, bestRowOff + 24) / 100.0f).coerceIn(0.04f, 0.42f)
        var msWidth = ((uByte(rdr, bestRowOff + 25) / 100.0f) + 0.60f).coerceIn(0.60f, 1.50f)
        var vocalFocus = (uByte(rdr, bestRowOff + 26) / 100.0f).coerceIn(0.45f, 0.95f)
        var subExciter = (uByte(rdr, bestRowOff + 27) / 100.0f).coerceIn(0.10f, 0.85f)
        var multibandGlue = (uByte(rdr, bestRowOff + 28) / 100.0f).coerceIn(0.15f, 0.80f)
        var transientPunch = (uByte(rdr, bestRowOff + 29) / 100.0f).coerceIn(0.15f, 0.85f)
        var deHarsh = (uByte(rdr, bestRowOff + 30) / 100.0f).coerceIn(0.35f, 0.94f)
        var subMonoCutoff = uByte(rdr, bestRowOff + 31).coerceIn(120, 150)
        var limiterCeiling = -(uByte(rdr, bestRowOff + 32) / 50.0f).coerceIn(0.25f, 2.0f)

        val lowShelfShift = sByte(rdr, bestRowOff + 33)
        val midPeakShift = sByte(rdr, bestRowOff + 34)
        val highShelfShift = sByte(rdr, bestRowOff + 35)

        for (n in 0 until 12) {
            scratchFlow12[n] = uByte(rdr, bestRowOff + 36 + n).coerceIn(0, 100)
        }

        val pahariTarget = when (deviceCategory) {
            DeviceCategory100M.PHONE_SPEAKER -> com.example.model.AudioTarget.PHONE_SPEAKER
            DeviceCategory100M.PARTY_SPEAKER,
            DeviceCategory100M.BUS_PA_SYSTEM,
            DeviceCategory100M.CAR_AUDIO,
            DeviceCategory100M.HOME_THEATER,
            DeviceCategory100M.TWS_EARBUDS -> com.example.model.AudioTarget.BLUETOOTH
            DeviceCategory100M.OVER_EAR_IEM -> com.example.model.AudioTarget.WIRED_USB
        }
        val pahariMatch = if (hasPrecomputedGenreMatches) {
            if (appCategory == AppAcousticCategory.MUSIC) precomputedPahariMatch else null
        } else if (appCategory == AppAcousticCategory.MUSIC) {
            pahariManifold.matchTrackIfPahari(
                trackTitle = trackTitle,
                artist = trackArtist,
                fft7 = fft7,
                effectiveTarget = pahariTarget,
                dolbySynergyActive = dolbySynergyActive
            )
        } else {
            null
        }
        val allGenreMatch = if (hasPrecomputedGenreMatches) {
            if (pahariMatch == null) precomputedAllGenreMatch else null
        } else if (pahariMatch == null) {
            allGenreManifold.resolveGenreManifold(
                title = trackTitle,
                artist = trackArtist,
                bpmEstimate = safeBpm,
                target = pahariTarget,
                deviceCategory = deviceCategory,
                fft7 = fft7,
                dolbyAtmosSynergyEnabled = dolbySynergyActive
            )
        } else {
            null
        }

        // Apply App Category Acoustic Sculpting (Podcast/Gaming/Video/Music) cleanly
        when (appCategory) {
            AppAcousticCategory.PODCAST_SPEECH -> {
                masterDsp = MasterDspMode.VOCAL_CLARITY
                betaDsp = BetaDspMode.VOCAL_AIR_EXCITER
                orbitMode = MasterOrbitMode.STATIC_CENTER
                spatialMode = if (deviceCategory == DeviceCategory100M.PHONE_SPEAKER || deviceCategory == DeviceCategory100M.PARTY_SPEAKER) {
                    SpatialRenderMode.CROSSTALK_CANCEL
                } else {
                    SpatialRenderMode.BINAURAL
                }
                spatialWidth = spatialWidth.coerceIn(0.85f, 1.06f)
                spatialRoom = spatialRoom.coerceAtMost(0.14f)
                msWidth = msWidth.coerceIn(0.75f, 0.96f)
                vocalFocus = max(vocalFocus, 0.86f)
                subExciter = min(subExciter, 0.24f)
                transientPunch = min(transientPunch, 0.34f)
                vocalClarity = true
                // Attenuate unnecessary rear/side/LFE nodes gently for crisp centered speech
                scratchFlow12[0] = max(scratchFlow12[0], 92) // C
                scratchFlow12[5] = 0; scratchFlow12[6] = 0  // SL/SR
                scratchFlow12[7] = 0; scratchFlow12[8] = 0  // LR/RL
                scratchFlow12[9] = 0; scratchFlow12[10] = 0 // BL/BR
                scratchFlow12[11] = 0 // SUB
            }
            AppAcousticCategory.GAMING -> {
                masterDsp = MasterDspMode.CONCERT_HALL_3D
                betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH
                orbitMode = MasterOrbitMode.STATIC_CENTER
                spatialMode = SpatialRenderMode.BINAURAL
                spatialWidth = spatialWidth.coerceIn(1.16f, 1.38f)
                spatialRoom = spatialRoom.coerceIn(0.10f, 0.22f)
                transientPunch = max(transientPunch, 0.64f)
                subExciter = min(subExciter, 0.42f)
                scratchFlow12[5] = max(scratchFlow12[5], 80) // SL
                scratchFlow12[6] = max(scratchFlow12[6], 80) // SR
                scratchFlow12[9] = max(scratchFlow12[9], 78) // BL
                scratchFlow12[10] = max(scratchFlow12[10], 78) // BR
            }
            AppAcousticCategory.VIDEO_YOUTUBE -> {
                if (masterDsp == MasterDspMode.REFERENCE_LINEAR) masterDsp = MasterDspMode.CINEMA_SURROUND
                vocalFocus = max(vocalFocus, 0.74f)
                spatialRoom = spatialRoom.coerceIn(0.16f, 0.30f)
                orbitMode = if (safeBpm > 118f) MasterOrbitMode.AUDIO_DRIFT else MasterOrbitMode.ORBIT_360
            }
            AppAcousticCategory.MUSIC -> {
                if (pahariMatch != null) {
                    for (i in 0 until 10) {
                        val pahariDb = pahariMatch.bands10.getOrElse(i) { 0f }
                        scratchBands10[i] = (pahariDb * 0.75f + scratchBands10[i] * 0.25f).coerceIn(-9.0f, 9.0f)
                    }
                    masterDsp = pahariMatch.masterDsp
                    betaDsp = pahariMatch.betaDsp
                    orbitMode = pahariMatch.recommendedOrbitMode
                    spatialMode = pahariMatch.spatialMode
                    spatialWidth = pahariMatch.spatialWidth
                    spatialRoom = pahariMatch.spatialRoomSize
                    msWidth = pahariMatch.msImagerWidth
                    vocalFocus = pahariMatch.vocalCenterFocus
                    subExciter = pahariMatch.subExciterAmount
                    multibandGlue = pahariMatch.multibandGlueAmount
                    transientPunch = pahariMatch.transientPunchAmount
                    limiterCeiling = pahariMatch.limiterCeilingDb
                    deHarsh = pahariMatch.deHarshAmount
                    subMonoCutoff = pahariMatch.subMonoCutoffHz
                    for (n in 0 until 12) {
                        val key = FLOW_NODE_ORDER[n].key
                        scratchFlow12[n] = pahariMatch.flowPercentages[key] ?: scratchFlow12[n]
                    }
                } else if (allGenreMatch != null && (allGenreMatch.isExplicitGenreMatch || allGenreMatch.matchConfidence >= 0.78f)) {
                    val genreWeight = if (allGenreMatch.isExplicitGenreMatch) 0.70f else 0.58f
                    val baseWeight = 1.0f - genreWeight
                    for (i in 0 until 10) {
                        val genreDb = allGenreMatch.band10GainsDb.getOrElse(i) { 0f }
                        scratchBands10[i] = (genreDb * genreWeight + scratchBands10[i] * baseWeight).coerceIn(-9.0f, 9.0f)
                    }
                    val bassSum = ((fft7.getOrElse(0) { 0.8f } + fft7.getOrElse(1) { 0.8f }) * 0.5f)
                    val isHeavyBeatDrop = !allGenreMatch.isExplicitGenreMatch && (bassSum >= 1.25f && safeFlux >= 0.30f)
                    masterDsp = if (isHeavyBeatDrop) MasterDspMode.CLUB_PUNCH else allGenreMatch.masterDsp
                    betaDsp = if (isHeavyBeatDrop) BetaDspMode.DYNAMIC_PHASE_BASS else allGenreMatch.betaDsp
                    orbitMode = allGenreMatch.recommendedOrbitMode
                    spatialMode = allGenreMatch.spatialMode
                    spatialWidth = allGenreMatch.spatialWidth
                    spatialRoom = allGenreMatch.spatialRoomSize
                    msWidth = allGenreMatch.msWidthMultiplier
                    vocalFocus = allGenreMatch.vocalCenterFocus
                    subExciter = allGenreMatch.subHarmonicDrive
                    multibandGlue = allGenreMatch.multibandGlueDrive
                    transientPunch = allGenreMatch.transientPunchDrive
                    limiterCeiling = allGenreMatch.limiterCeilingDb
                    deHarsh = allGenreMatch.deHarshAmount
                    subMonoCutoff = allGenreMatch.subMonoCutoffHz
                    for (n in 0 until 12) {
                        val key = FLOW_NODE_ORDER[n].key
                        val genrePct = allGenreMatch.flowNodePercentages[key]
                        if (genrePct != null) {
                            scratchFlow12[n] = if (allGenreMatch.isExplicitGenreMatch) {
                                genrePct
                            } else {
                                (genrePct * genreWeight + scratchFlow12[n] * baseWeight).roundToInt().coerceIn(0, 100)
                            }
                        }
                    }
                } else {
                    val bassSum = ((fft7.getOrElse(0) { 0.8f } + fft7.getOrElse(1) { 0.8f }) * 0.5f)
                    val airSum = ((fft7.getOrElse(5) { 0.8f } + fft7.getOrElse(6) { 0.8f }) * 0.5f)
                    if (bassSum >= 1.20f || safeFlux >= 0.25f) {
                        masterDsp = MasterDspMode.CLUB_PUNCH
                        betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS
                        orbitMode = if (safeBpm >= 120f) MasterOrbitMode.FIGURE_8 else MasterOrbitMode.AUDIO_DRIFT
                    } else if (airSum >= 1.15f) {
                        orbitMode = MasterOrbitMode.ORBIT_360
                    }
                }
            }
        }

        // Apply Pin-ON ("Build Around It") Guarantees & Compensation
        if (userPinnedBassBoost) {
            bassBoost = true
            preamp = min(preamp, -0.8f)
            if (scratchBands10[0] > 2.2f) scratchBands10[0] -= 1.2f
            if (scratchBands10[1] > 2.2f) scratchBands10[1] -= 1.2f
            subExciter = subExciter.coerceAtMost(0.54f)
        }
        if (userPinnedVocalClarity) {
            vocalClarity = true
            vocalFocus = max(vocalFocus, 0.78f)
            deHarsh = max(deHarsh, 0.66f)
            if (scratchBands10[6] > 1.5f) scratchBands10[6] -= 1.0f
            if (scratchBands10[7] > 1.5f) scratchBands10[7] -= 1.0f
        }
        if (userPinnedTrebleAir) {
            trebleAir = true
            deHarsh = max(deHarsh, 0.66f)
            if (scratchBands10[8] > 1.6f) scratchBands10[8] -= 1.0f
            if (scratchBands10[9] > 1.6f) scratchBands10[9] -= 1.0f
        }
        if (userPinnedSpeakerProtection) {
            speakerProtect = true
            if (scratchBands10[0] > 0.5f) scratchBands10[0] = 0.5f
            if (scratchBands10[1] > 3.0f) scratchBands10[1] = 3.0f
            limiterCeiling = min(limiterCeiling, -0.5f)
        }

        // Enforce Dolby Atmos Synergy Cooperative Caps (±3.5 dB EQ, proportional 3D width/room & scaled exciter)
        val bandMaxMag = if (dolbySynergyActive) 3.5f else 9.0f
        if (dolbySynergyActive) {
            spatialWidth = HardwareDspController.remapDolbyWidth(spatialWidth)
            spatialRoom = HardwareDspController.remapDolbyRoom(spatialRoom)
            msWidth = HardwareDspController.remapDolbyWidth(msWidth)
            subExciter = ((subExciter * 0.65f * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
            multibandGlue = ((multibandGlue * 0.65f * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
            subMonoCutoff = subMonoCutoff.coerceIn(120, 140)
            for (n in 5..10) {
                if (scratchFlow12[n] > 0) {
                    scratchFlow12[n] = (scratchFlow12[n] * 0.65f).roundToInt().coerceIn(18, 58)
                }
            }
        }

        // Zero-volume-dip loudness balance: protect vocal/mid bands (500 Hz..4 kHz, idx 4..7) from dipping below -0.5 dB
        var meanDb = 0f
        for (i in 0 until 10) meanDb += scratchBands10[i]
        meanDb /= 10f
        var safeMeanShift = meanDb
        if (safeMeanShift > 0f) {
            for (i in 4..7) {
                val allowed = (scratchBands10[i] - (-0.5f)).coerceAtLeast(0f)
                if (safeMeanShift > allowed) safeMeanShift = allowed
            }
        }
        for (i in 0 until 10) {
            scratchBands10[i] = (((scratchBands10[i] - safeMeanShift) * 10f).roundToInt() / 10f)
                .coerceIn(-bandMaxMag, bandMaxMag)
        }

        // Volume-Aware Fletcher-Munson Loudness Contour Layer (0 KB bank overhead):
        // - Low volume (< 35%): gently boost sub-bass (31-80 Hz, up to +2.2 dB) & upper air (10-16 kHz, up to +1.4 dB)
        // - Mid volume (35%-80%): neutral reference (0.0 dB offset)
        // - High volume (> 85%): auto-tighten micro-driver protection (Phone Speaker / BT Earbuds),
        //   pull back sub-bass excursion (< 75 Hz), and preserve headroom to prevent distortion.
        val safeVolume = if (musicVolumeRatio.isFinite()) musicVolumeRatio.coerceIn(0f, 1f) else 0.60f
        val isMicroDriver = deviceCategory == DeviceCategory100M.PHONE_SPEAKER ||
            deviceCategory == DeviceCategory100M.TWS_EARBUDS
        if (safeVolume < 0.35f) {
            val lowFactor = ((0.35f - safeVolume) / 0.35f).coerceIn(0f, 1f)
            scratchBands10[0] = (((scratchBands10[0] + 2.2f * lowFactor) * 10f).roundToInt() / 10f).coerceIn(-bandMaxMag, bandMaxMag)
            scratchBands10[1] = (((scratchBands10[1] + 1.6f * lowFactor) * 10f).roundToInt() / 10f).coerceIn(-bandMaxMag, bandMaxMag)
            scratchBands10[8] = (((scratchBands10[8] + 0.8f * lowFactor) * 10f).roundToInt() / 10f).coerceIn(-bandMaxMag, bandMaxMag)
            scratchBands10[9] = (((scratchBands10[9] + 1.4f * lowFactor) * 10f).roundToInt() / 10f).coerceIn(-bandMaxMag, bandMaxMag)
        } else if (safeVolume > 0.85f) {
            val highFactor = ((safeVolume - 0.85f) / 0.15f).coerceIn(0f, 1f)
            if (isMicroDriver) {
                speakerProtect = true
                scratchBands10[0] = (((scratchBands10[0] - 2.8f * highFactor) * 10f).roundToInt() / 10f).coerceIn(-bandMaxMag, bandMaxMag)
                scratchBands10[1] = (((scratchBands10[1] - 1.4f * highFactor) * 10f).roundToInt() / 10f).coerceIn(-bandMaxMag, bandMaxMag)
                subExciter = (subExciter * (1.0f - 0.40f * highFactor)).coerceIn(0.05f, 0.85f)
            } else {
                scratchBands10[0] = (((scratchBands10[0] - 1.2f * highFactor) * 10f).roundToInt() / 10f).coerceIn(-bandMaxMag, bandMaxMag)
                scratchBands10[1] = (((scratchBands10[1] - 0.5f * highFactor) * 10f).roundToInt() / 10f).coerceIn(-bandMaxMag, bandMaxMag)
            }
            limiterCeiling = min(limiterCeiling, -0.5f - 0.5f * highFactor)
        }

        // Strict positive-peak-only preamp calculation: -(maxPositiveBoost * 0.25f).coerceIn(-1.2f, 0.0f)
        var maxPositiveBoost = 0f
        for (i in 0 until 10) {
            if (scratchBands10[i] > maxPositiveBoost) maxPositiveBoost = scratchBands10[i]
        }
        var rawFinalPreamp = (((-(maxPositiveBoost * 0.25f)).coerceIn(-1.2f, 0.0f)) * 10f).roundToInt() / 10f
        if (userPinnedBassBoost) {
            rawFinalPreamp = min(rawFinalPreamp, -0.8f)
        }
        val safePreamp = rawFinalPreamp.coerceIn(-2.0f, 0.0f)
        val curLoudness = if (currentBands10 != null && currentBands10.size >= 10) {
            computeMidPresenceLoudness(currentBands10, currentPreampDb.coerceIn(-2.0f, 0.0f))
        } else {
            computeMidPresenceLoudness(scratchBands10, safePreamp)
        }
        val tgtLoudness = computeMidPresenceLoudness(scratchBands10, safePreamp)
        val loudnessDelta = tgtLoudness - curLoudness
        val finalPreamp = if (safeVolume > 0.85f) {
            val highFactor = ((safeVolume - 0.85f) / 0.15f).coerceIn(0f, 1f)
            min(rawFinalPreamp, (((-1.0f - 0.5f * highFactor) * 10f).roundToInt() / 10f)).coerceIn(-2.0f, 0.0f)
        } else {
            rawFinalPreamp.coerceIn(-1.2f, 0.0f)
        }
        val loudnessComp = ((-loudnessDelta).coerceIn(-1.5f, 1.5f) * 10f).roundToInt() / 10f

        val bands10List = List(10) { idx -> scratchBands10[idx] }
        val bands15List = EqBandHelper.resample10To15(bands10List)
        val peqBands = if (pahariMatch != null && pahariMatch.peqBands.size >= 10) {
            pahariMatch.peqBands.mapIndexed { _, band ->
                val fmOffset = HardwareDspController.computeFletcherMunsonOffsetDb(
                    freqHz = band.centerHz.toFloat(),
                    volumeRatio = safeVolume,
                    isMicroDriver = isMicroDriver
                )
                val clampedGain = (band.gainDb + fmOffset).coerceIn(-bandMaxMag, bandMaxMag)
                band.copy(gainDb = ((clampedGain * 10f).roundToInt() / 10f))
            }
        } else if (allGenreMatch != null && (allGenreMatch.isExplicitGenreMatch || allGenreMatch.matchConfidence >= 0.78f) && allGenreMatch.peqBands.size >= 10) {
            allGenreMatch.peqBands.mapIndexed { _, band ->
                val fmOffset = HardwareDspController.computeFletcherMunsonOffsetDb(
                    freqHz = band.centerHz.toFloat(),
                    volumeRatio = safeVolume,
                    isMicroDriver = isMicroDriver
                )
                val clampedGain = (band.gainDb + fmOffset).coerceIn(-bandMaxMag, bandMaxMag)
                band.copy(gainDb = ((clampedGain * 10f).roundToInt() / 10f))
            }
        } else {
            buildCalibratedPeqBands(
                bands10 = bands10List,
                fft7 = fft7,
                deviceCategory = deviceCategory,
                appCategory = appCategory,
                lowShelfShift = lowShelfShift,
                midPeakShift = midPeakShift,
                highShelfShift = highShelfShift,
                bandMaxMag = bandMaxMag
            )
        }

        val recommendedRampMs = when {
            appCategory == AppAcousticCategory.GAMING -> 190
            appCategory == AppAcousticCategory.PODCAST_SPEECH -> 680
            (safeBpm > 120f && safeRms >= 0.28f) || safeFlux >= 0.45f -> 200
            safeBpm < 85f || safeRms < 0.28f -> 760
            else -> 360
        }.coerceIn(150, 1200)

        val flowMap = LinkedHashMap<String, Int>(13)
        flowMap[SpeakerNode.MASTER.key] = 100
        for (n in 0 until 12) {
            flowMap[FLOW_NODE_ORDER[n].key] = scratchFlow12[n]
        }

        val recommendedSepMode = when {
            pahariMatch != null -> com.example.model.SoundSeparationMode.PAHARI_FOLK
            appCategory == AppAcousticCategory.PODCAST_SPEECH ||
                appCategory == AppAcousticCategory.VIDEO_YOUTUBE ||
                appCategory == AppAcousticCategory.GAMING -> com.example.model.SoundSeparationMode.CINEMA_SPATIAL
            allGenreMatch != null -> allGenreMatch.recommendedSeparationMode
            else -> com.example.model.SoundSeparationMode.HIP_HOP_POP
        }

        val dtMs = ((System.nanoTime() - t0) / 1_000_000.0f).coerceAtLeast(0.05f)
        return AbsoluteSoundVector1B(
            presetId1B = presetId1B,
            deviceCategory = deviceCategory,
            appCategory = appCategory,
            bands10 = bands10List,
            bands15 = bands15List,
            peqBands = peqBands,
            preampDb = finalPreamp,
            masterDsp = masterDsp,
            betaDsp = betaDsp,
            msImagerWidth = ((msWidth * 100f).roundToInt() / 100f),
            vocalCenterFocus = ((vocalFocus * 100f).roundToInt() / 100f),
            subExciterAmount = ((subExciter * 100f).roundToInt() / 100f),
            multibandGlueAmount = ((multibandGlue * 100f).roundToInt() / 100f),
            transientPunchAmount = ((transientPunch * 100f).roundToInt() / 100f),
            limiterCeilingDb = ((limiterCeiling * 10f).roundToInt() / 10f).coerceIn(-2.0f, -0.2f),
            spatialMode = spatialMode,
            spatialWidth = ((spatialWidth * 100f).roundToInt() / 100f),
            spatialDepth = ((spatialDepth * 100f).roundToInt() / 100f),
            spatialRoomSize = ((spatialRoom * 100f).roundToInt() / 100f),
            deHarshAmount = ((deHarsh * 100f).roundToInt() / 100f),
            subMonoCutoffHz = subMonoCutoff,
            flowPercentages = flowMap,
            recommendedOrbitMode = orbitMode,
            recommendedRampMs = recommendedRampMs,
            loudnessCompensationDb = loudnessComp,
            bassBoost = bassBoost,
            vocalClarity = vocalClarity,
            trebleAir = trebleAir,
            speakerProtection = speakerProtect,
            dolbySynergyApplied = dolbySynergyActive,
            lookupTimeMs = dtMs,
            mappedBytes = mappedBytes,
            pahariSubGenre = pahariMatch?.subGenre,
            pahariPresetId100M = pahariMatch?.presetId100M ?: 0L,
            allGenreFamily = allGenreMatch?.genreFamily,
            allGenrePresetId100M = allGenreMatch?.presetId100M ?: 0L,
            recommendedSeparationMode = recommendedSepMode
        )
    }

    @Synchronized
    override fun close() {
        reader?.close()
        reader = null
        isReady = false
        pahariManifold.close()
        allGenreManifold.close()
    }

    private fun uByte(rdr: MappedLutBankReader, offset: Int): Int =
        rdr.getByteAt(offset).toInt() and 0xFF

    private fun sByte(rdr: MappedLutBankReader, offset: Int): Int =
        rdr.getByteAt(offset).toInt()

    private fun computeMidPresenceLoudness(bands10: List<Float>, preamp: Float): Float {
        var sum = 0f
        for (i in 3..7) sum += bands10.getOrElse(i) { 0f }
        return preamp + (sum / 5f)
    }

    private fun computeMidPresenceLoudness(bands10: FloatArray, preamp: Float): Float {
        var sum = 0f
        for (i in 3..7) sum += bands10[i]
        return preamp + (sum / 5f)
    }

    private fun buildCalibratedPeqBands(
        bands10: List<Float>,
        fft7: FloatArray,
        deviceCategory: DeviceCategory100M,
        appCategory: AppAcousticCategory,
        lowShelfShift: Int,
        midPeakShift: Int,
        highShelfShift: Int,
        bandMaxMag: Float
    ): List<PeqBand> {
        val subE = fft7.getOrElse(0) { 0.8f }.coerceIn(0f, 2.5f)
        val bassE = fft7.getOrElse(1) { 0.8f }.coerceIn(0f, 2.5f)
        val lmidE = fft7.getOrElse(2) { 0.8f }.coerceIn(0f, 2.5f)
        val midE = fft7.getOrElse(3) { 0.8f }.coerceIn(0f, 2.5f)
        val hmidE = fft7.getOrElse(4) { 0.8f }.coerceIn(0f, 2.5f)
        val presE = fft7.getOrElse(5) { 0.8f }.coerceIn(0f, 2.5f)
        val airE = fft7.getOrElse(6) { 0.8f }.coerceIn(0f, 2.5f)

        val fftLowBiasHz = ((subE - bassE) * -10f).roundToInt().coerceIn(-8, 10)
        val fftMidBiasHz = ((hmidE - midE) * 260f).roundToInt().coerceIn(-220, 260)
        val fftAirBiasHz = ((airE - presE) * 900f).roundToInt().coerceIn(-800, 1000)

        val b1Hz = (when (deviceCategory) {
            DeviceCategory100M.PHONE_SPEAKER -> 56
            DeviceCategory100M.PARTY_SPEAKER, DeviceCategory100M.BUS_PA_SYSTEM -> 48
            DeviceCategory100M.CAR_AUDIO, DeviceCategory100M.HOME_THEATER -> 38
            DeviceCategory100M.TWS_EARBUDS, DeviceCategory100M.OVER_EAR_IEM -> 42
        } + (lowShelfShift / 6).coerceIn(-6, 8) + fftLowBiasHz).coerceIn(28, 64)

        val b2Hz = (when (deviceCategory) {
            DeviceCategory100M.PHONE_SPEAKER -> 96
            DeviceCategory100M.CAR_AUDIO -> 78
            else -> 86
        } + ((bassE - 0.8f) * 14f).roundToInt().coerceIn(-10, 16)).coerceIn(b1Hz + 16, 122)

        val b3Hz = (160 + ((lmidE - 0.8f) * 24f).roundToInt().coerceIn(-20, 28)).coerceIn(b2Hz + 24, 220)
        val b4Hz = (310 + ((lmidE - midE) * 45f).roundToInt().coerceIn(-40, 50)).coerceIn(b3Hz + 40, 440)
        val b5Hz = (if (deviceCategory == DeviceCategory100M.PHONE_SPEAKER) 660 else 560)
            .plus(((midE - 0.8f) * 60f).roundToInt().coerceIn(-55, 65))
            .coerceIn(b4Hz + 80, 820)
        val b6Hz = (1120 + ((midE - lmidE) * 140f).roundToInt().coerceIn(-120, 160)).coerceIn(b5Hz + 150, 1480)
        val b7Hz = (when (appCategory) {
            AppAcousticCategory.PODCAST_SPEECH -> 2150
            AppAcousticCategory.GAMING -> 2650
            AppAcousticCategory.VIDEO_YOUTUBE -> 2350
            AppAcousticCategory.MUSIC -> 1950
        } + (midPeakShift * 5).coerceIn(-280, 320) + fftMidBiasHz).coerceIn(b6Hz + 220, 3150)

        val b8Hz = (when (appCategory) {
            AppAcousticCategory.GAMING -> 4600
            else -> 4100
        } + ((presE - 0.85f) * 480f).roundToInt().coerceIn(-420, 550)).coerceIn(b7Hz + 450, 5800)

        val b9Hz = (7600 + ((presE - airE) * 650f).roundToInt().coerceIn(-650, 750)).coerceIn(b8Hz + 900, 9400)

        val b10Hz = (when (deviceCategory) {
            DeviceCategory100M.PHONE_SPEAKER -> 10800
            DeviceCategory100M.OVER_EAR_IEM -> 12800
            else -> 11600
        } + (highShelfShift * 16).coerceIn(-800, 1200) + fftAirBiasHz).coerceIn(b9Hz + 900, 16000)

        val centerHzList = intArrayOf(b1Hz, b2Hz, b3Hz, b4Hz, b5Hz, b6Hz, b7Hz, b8Hz, b9Hz, b10Hz)

        val harshnessQ = if (presE >= 1.12f || hmidE >= 1.15f) 2.85f else 1.55f
        val phoneBoxyQ = if (deviceCategory == DeviceCategory100M.PHONE_SPEAKER) 2.75f else 1.45f
        val bassShelfQ = if (subE >= 1.15f) 0.68f else 0.78f
        val airShelfQ = if (airE >= 1.05f) 0.72f else 0.82f

        val qList = floatArrayOf(
            bassShelfQ,
            if (deviceCategory == DeviceCategory100M.CAR_AUDIO) 1.85f else 1.25f,
            1.35f,
            if (deviceCategory == DeviceCategory100M.BUS_PA_SYSTEM) 1.85f else 1.40f,
            phoneBoxyQ,
            if (appCategory == AppAcousticCategory.PODCAST_SPEECH) 1.75f else 1.42f,
            if (appCategory == AppAcousticCategory.PODCAST_SPEECH) 1.80f else 1.45f,
            if (appCategory == AppAcousticCategory.GAMING) 2.35f else harshnessQ,
            if (presE >= 1.10f) 2.10f else 1.45f,
            airShelfQ
        )

        val rawBands = List(10) { idx ->
            val type = when (idx) {
                0 -> PeqFilterType.LOW_SHELF
                9 -> PeqFilterType.HIGH_SHELF
                else -> PeqFilterType.PEAK
            }
            val gain = ((bands10.getOrElse(idx) { 0f }.coerceIn(-bandMaxMag, bandMaxMag)) * 10f).roundToInt() / 10f
            val disableSubOnSpeechPhone = idx == 0 &&
                appCategory == AppAcousticCategory.PODCAST_SPEECH &&
                deviceCategory == DeviceCategory100M.PHONE_SPEAKER &&
                subE < 0.55f
            val enabled = when {
                disableSubOnSpeechPhone -> false
                idx in 1..8 && abs(gain) < 0.15f -> false
                else -> true
            }
            PeqBand(
                centerHz = centerHzList[idx],
                gainDb = if (enabled) gain else 0.0f,
                q = ((qList[idx].coerceIn(0.30f, 8.0f)) * 100f).roundToInt() / 100f,
                filterType = type,
                enabled = enabled
            )
        }
        return EqBandHelper.enforceAscendingFrequencies(rawBands)
    }

    private fun buildUnifiedBankStreaming(file: File) {
        val tmpFile = File(file.parentFile, "${file.name}.tmp")
        val rowBuf = ByteArray(RECORD_BYTES)
        val keyBuf = ByteArray(CENTROID_KEY_BYTES)
        try {
            BufferedOutputStream(FileOutputStream(tmpFile), 16 * 1024).use { out ->
            // 32-byte header ("AS1B", version=1, centroids=128, bases=256, subStates=30518, recBytes=48)
            val hdr = ByteArray(HEADER_BYTES)
            hdr[0] = 'A'.code.toByte(); hdr[1] = 'S'.code.toByte()
            hdr[2] = '1'.code.toByte(); hdr[3] = 'B'.code.toByte()
            writeIntLe(hdr, 4, 1)
            writeIntLe(hdr, 8, NUM_CENTROIDS)
            writeIntLe(hdr, 12, BASES_PER_CENTROID)
            writeIntLe(hdr, 16, SUB_STATES_PER_BASIS.toInt())
            writeIntLe(hdr, 20, RECORD_BYTES)
            out.write(hdr)

            // 128 Centroid Lookup Keys (12 bytes each)
            for (c in 0 until NUM_CENTROIDS) {
                val devCat = DeviceCategory100M.fromId(c % 7)
                val appCat = AppAcousticCategory.fromId((c / 7) % 4)
                val energyTier = (c / 28) % 4
                val dolbyFlag = if (c >= 112 && (c % 2 == 1)) 1 else 0
                keyBuf[0] = devCat.id.toByte()
                keyBuf[1] = appCat.id.toByte()
                for (k in 0 until 7) {
                    val baseEnergy = when (energyTier) {
                        0 -> 22 + k * 2
                        1 -> 34 + (if (k in 3..4) 14 else 0)
                        2 -> 42 + (if (k <= 1) 24 else 4)
                        else -> 40 + (if (k >= 5) 22 else 6)
                    }
                    keyBuf[2 + k] = baseEnergy.coerceIn(-127, 127).toByte()
                }
                keyBuf[9] = energyTier.toByte() // bpmTier 0..3
                keyBuf[10] = (energyTier * 24).coerceIn(0, 127).toByte() // fluxByte
                keyBuf[11] = dolbyFlag.toByte()
                out.write(keyBuf)
            }

            // 32,768 Basis Records (48 bytes each = 1,572,864 bytes)
            for (c in 0 until NUM_CENTROIDS) {
                val devCat = DeviceCategory100M.fromId(c % 7)
                val appCat = AppAcousticCategory.fromId((c / 7) % 4)
                val energyTier = (c / 28) % 4
                val baseBands = seedCurveFor(devCat, appCat, energyTier)

                for (r in 0 until BASES_PER_CENTROID) {
                    val fftBias = (r % 16) - 8
                    val grooveVariant = (r / 16) % 16 // 0..15
                    for (k in 0 until 7) {
                        val energyVal = when (energyTier) {
                            0 -> 20 + k * 2 + fftBias
                            1 -> 34 + (if (k in 3..4) 14 else 0) + fftBias
                            2 -> 42 + (if (k <= 1) 24 else 4) + fftBias
                            else -> 40 + (if (k >= 5) 22 else 6) + fftBias
                        }
                        rowBuf[k] = energyVal.coerceIn(-127, 127).toByte()
                    }
                    rowBuf[7] = devCat.id.toByte()
                    rowBuf[8] = appCat.id.toByte()

                    // 10-band EQ offsets (dB * 10)
                    for (b in 0 until 10) {
                        val delta = ((grooveVariant - 7) * (if (b <= 1 || b >= 8) 0.14f else 0.08f))
                        val valTenths = ((baseBands[b] + delta) * 10f).roundToInt().coerceIn(-90, 90)
                        rowBuf[9 + b] = valTenths.toByte()
                    }

                    // Preamp (-preamp * 50) -> 0.5..1.7 dB stored cleanly in -2.0..0.0 range
                    val preampUnits = when (devCat) {
                        DeviceCategory100M.PHONE_SPEAKER -> 45 // -0.9 dB
                        DeviceCategory100M.PARTY_SPEAKER, DeviceCategory100M.CAR_AUDIO -> 68 // -1.36 dB
                        else -> 55 // -1.1 dB
                    } + (grooveVariant % 8)
                    rowBuf[19] = preampUnits.coerceIn(10, 100).toByte()

                    // Master + Beta DSP packed byte
                    val masterId = when {
                        appCat == AppAcousticCategory.PODCAST_SPEECH -> MasterDspMode.VOCAL_CLARITY.id
                        appCat == AppAcousticCategory.GAMING -> MasterDspMode.CONCERT_HALL_3D.id
                        appCat == AppAcousticCategory.VIDEO_YOUTUBE -> MasterDspMode.CINEMA_SURROUND.id
                        energyTier == 2 -> MasterDspMode.CLUB_PUNCH.id
                        energyTier == 0 -> MasterDspMode.LATE_NIGHT_LOUDNESS.id
                        devCat == DeviceCategory100M.OVER_EAR_IEM -> MasterDspMode.STUDIO_GLUE.id
                        else -> (c + grooveVariant) % MasterDspMode.entries.size
                    }
                    val betaId = when {
                        appCat == AppAcousticCategory.PODCAST_SPEECH -> BetaDspMode.VOCAL_AIR_EXCITER.id
                        appCat == AppAcousticCategory.GAMING -> BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH.id
                        energyTier == 2 -> BetaDspMode.DYNAMIC_PHASE_BASS.id
                        energyTier == 3 -> BetaDspMode.MICRO_HAAS_360.id
                        else -> BetaDspMode.BINAURAL_HRTF_3D.id
                    }
                    rowBuf[20] = ((betaId shl 4) or (masterId and 0x0F)).toByte()

                    // Spatial + Orbit + Enhancer bitmask
                    val spModeIdx = when (devCat) {
                        DeviceCategory100M.PHONE_SPEAKER,
                        DeviceCategory100M.PARTY_SPEAKER,
                        DeviceCategory100M.BUS_PA_SYSTEM,
                        DeviceCategory100M.CAR_AUDIO -> 1 // CROSSTALK_CANCEL
                        DeviceCategory100M.HOME_THEATER -> 2 // HYBRID
                        else -> if (energyTier == 3) 2 else 0 // BINAURAL / HYBRID
                    }
                    val orbitIdx = when {
                        appCat == AppAcousticCategory.PODCAST_SPEECH || appCat == AppAcousticCategory.GAMING ->
                            MasterOrbitMode.STATIC_CENTER.ordinal
                        energyTier == 2 -> MasterOrbitMode.AUDIO_DRIFT.ordinal
                        energyTier == 3 -> MasterOrbitMode.FIGURE_8.ordinal
                        else -> MasterOrbitMode.ORBIT_360.ordinal
                    }
                    val enhMask = (if (energyTier == 2) 0x20 else 0) or
                        (if (appCat == AppAcousticCategory.PODCAST_SPEECH || energyTier == 1) 0x40 else 0) or
                        (if (energyTier == 3) 0x80 else 0)
                    rowBuf[21] = (enhMask or ((orbitIdx and 0x07) shl 2) or (spModeIdx and 0x03)).toByte()

                    // Spatial Width / Depth / Room / M/S / Focus / Rack / De-harsh / Cutoff / Limiter
                    val spWidth = when (devCat) {
                        DeviceCategory100M.PHONE_SPEAKER -> 114
                        DeviceCategory100M.OVER_EAR_IEM -> 124
                        DeviceCategory100M.PARTY_SPEAKER, DeviceCategory100M.HOME_THEATER -> 128
                        else -> 120
                    } + (grooveVariant % 7) - 3
                    rowBuf[22] = (spWidth - 50).coerceIn(20, 140).toByte()
                    rowBuf[23] = (42 + (grooveVariant % 15)).coerceIn(20, 75).toByte() // depth
                    rowBuf[24] = (if (devCat == DeviceCategory100M.OVER_EAR_IEM) 16 else 22)
                        .plus(grooveVariant % 8).coerceIn(8, 38).toByte() // room
                    rowBuf[25] = (52 + (energyTier * 6) + (grooveVariant % 10)).coerceIn(10, 90).toByte() // msWidth (1.12..1.35)
                    rowBuf[26] = (if (appCat == AppAcousticCategory.PODCAST_SPEECH) 86 else 70 + (grooveVariant % 10))
                        .coerceIn(45, 95).toByte() // vocal focus
                    rowBuf[27] = (if (energyTier == 2) 56 else 42 + (grooveVariant % 14)).coerceIn(15, 72).toByte() // exciter
                    rowBuf[28] = (44 + (grooveVariant % 14)).coerceIn(20, 65).toByte() // glue
                    rowBuf[29] = (48 + (energyTier * 5) + (grooveVariant % 10)).coerceIn(22, 74).toByte() // punch
                    rowBuf[30] = (if (devCat == DeviceCategory100M.PHONE_SPEAKER) 76 else 58 + (grooveVariant % 14))
                        .coerceIn(35, 92).toByte() // de-harsh
                    rowBuf[31] = (when (devCat) {
                        DeviceCategory100M.PHONE_SPEAKER -> 138
                        DeviceCategory100M.PARTY_SPEAKER, DeviceCategory100M.BUS_PA_SYSTEM -> 140
                        else -> 132
                    } + (grooveVariant % 4)).coerceIn(120, 148).toByte() // mono sub cutoff
                    rowBuf[32] = (25 + (energyTier * 2)).coerceIn(15, 50).toByte() // -0.5 dBTP limiter

                    // PEQ center frequency micro shifts
                    rowBuf[33] = ((grooveVariant - 8) * 3).toByte()
                    rowBuf[34] = ((fftBias) * 4).toByte()
                    rowBuf[35] = ((grooveVariant - 8) * 5).toByte()

                    // 12 [FLOW] node target percentages (C, L, R, FL, FR, SL, SR, LR, RL, BL, BR, SUB)
                    val baseSide = if (devCat == DeviceCategory100M.PHONE_SPEAKER) 66 else 74
                    val baseRear = if (devCat == DeviceCategory100M.PHONE_SPEAKER) 60 else 70
                    val subNode = if (devCat == DeviceCategory100M.PHONE_SPEAKER) 68 else 82
                    rowBuf[36] = (82 + (grooveVariant % 8)).coerceIn(60, 98).toByte() // C
                    rowBuf[37] = (86 + (grooveVariant % 6)).coerceIn(65, 98).toByte() // L
                    rowBuf[38] = (86 + (grooveVariant % 6)).coerceIn(65, 98).toByte() // R
                    rowBuf[39] = (80 + (grooveVariant % 8)).coerceIn(60, 96).toByte() // FL
                    rowBuf[40] = (80 + (grooveVariant % 8)).coerceIn(60, 96).toByte() // FR
                    rowBuf[41] = (baseSide + (energyTier * 3) + (grooveVariant % 6)).coerceIn(45, 94).toByte() // SL
                    rowBuf[42] = (baseSide + (energyTier * 3) + (grooveVariant % 6)).coerceIn(45, 94).toByte() // SR
                    rowBuf[43] = (baseSide - 6 + (grooveVariant % 6)).coerceIn(42, 88).toByte() // LR
                    rowBuf[44] = (baseSide - 6 + (grooveVariant % 6)).coerceIn(42, 88).toByte() // RL
                    rowBuf[45] = (baseRear + (energyTier * 3) + (grooveVariant % 6)).coerceIn(40, 92).toByte() // BL
                    rowBuf[46] = (baseRear + (energyTier * 3) + (grooveVariant % 6)).coerceIn(40, 92).toByte() // BR
                    rowBuf[47] = (subNode + (if (energyTier == 2) 10 else 0)).coerceIn(48, 98).toByte() // SUB

                    out.write(rowBuf)
                }
            }
            out.flush()
        }
            if (!tmpFile.renameTo(file)) {
                if (file.exists()) file.delete()
                if (!tmpFile.renameTo(file)) {
                    tmpFile.copyTo(file, overwrite = true)
                    tmpFile.delete()
                }
            }
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun seedCurveFor(
        devCat: DeviceCategory100M,
        appCat: AppAcousticCategory,
        energyTier: Int
    ): FloatArray {
        val devCurve = when (devCat) {
            DeviceCategory100M.TWS_EARBUDS -> floatArrayOf(2.4f, 2.2f, 1.0f, -0.5f, -0.4f, 0.8f, 1.8f, 1.2f, 0.4f, 1.4f)
            DeviceCategory100M.OVER_EAR_IEM -> floatArrayOf(1.6f, 1.4f, 0.6f, -0.2f, 0.0f, 0.9f, 1.5f, 1.0f, 0.2f, 1.2f)
            DeviceCategory100M.PHONE_SPEAKER -> floatArrayOf(2.8f, 1.5f, 0.9f, -0.4f, -1.6f, 0.4f, 1.0f, -0.8f, -0.9f, -0.4f)
            DeviceCategory100M.PARTY_SPEAKER -> floatArrayOf(3.8f, 3.2f, 1.6f, -0.6f, -0.5f, 0.6f, 1.4f, 1.6f, 1.2f, 1.4f)
            DeviceCategory100M.CAR_AUDIO -> floatArrayOf(3.0f, 2.5f, 0.8f, -1.2f, -1.0f, 0.8f, 1.6f, 1.4f, 0.6f, 1.2f)
            DeviceCategory100M.BUS_PA_SYSTEM -> floatArrayOf(2.2f, 2.0f, 0.5f, -1.5f, -1.4f, 1.0f, 1.8f, 0.4f, -0.4f, 0.4f)
            DeviceCategory100M.HOME_THEATER -> floatArrayOf(2.6f, 2.1f, 0.9f, -0.4f, -0.2f, 0.7f, 1.4f, 1.1f, 0.6f, 1.3f)
        }
        when (appCat) {
            AppAcousticCategory.PODCAST_SPEECH -> {
                devCurve[0] -= 1.8f; devCurve[1] -= 1.4f
                devCurve[5] += 1.2f; devCurve[6] += 1.6f; devCurve[7] += 1.0f
            }
            AppAcousticCategory.GAMING -> {
                devCurve[0] -= 0.8f; devCurve[6] += 1.0f; devCurve[7] += 1.5f; devCurve[8] += 1.2f
            }
            AppAcousticCategory.VIDEO_YOUTUBE -> {
                devCurve[0] += 0.6f; devCurve[5] += 0.8f; devCurve[6] += 0.9f
            }
            AppAcousticCategory.MUSIC -> {
                if (energyTier == 2) {
                    devCurve[0] += 1.2f; devCurve[1] += 1.0f; devCurve[9] += 0.6f
                } else if (energyTier == 3) {
                    devCurve[8] += 1.0f; devCurve[9] += 1.2f
                }
            }
        }
        return devCurve
    }

    private fun fallbackVector(
        deviceCategory: DeviceCategory100M,
        appCategory: AppAcousticCategory,
        dolbySynergyActive: Boolean
    ): AbsoluteSoundVector1B {
        val rawBands = seedCurveFor(deviceCategory, appCategory, 1)
        val cap = if (dolbySynergyActive) 3.5f else 9.0f
        val bands10 = List(10) { i -> ((rawBands[i] * 10f).roundToInt() / 10f).coerceIn(-cap, cap) }
        return AbsoluteSoundVector1B(
            presetId1B = 1L,
            deviceCategory = deviceCategory,
            appCategory = appCategory,
            bands10 = bands10,
            bands15 = EqBandHelper.resample10To15(bands10),
            peqBands = buildCalibratedPeqBands(bands10, FloatArray(7) { 1.0f }, deviceCategory, appCategory, 0, 0, 0, cap),
            preampDb = -1.0f,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            msImagerWidth = if (dolbySynergyActive) 1.06f else 1.14f,
            vocalCenterFocus = 0.72f,
            subExciterAmount = if (dolbySynergyActive) 0.28f else 0.44f,
            multibandGlueAmount = if (dolbySynergyActive) 0.30f else 0.46f,
            transientPunchAmount = 0.48f,
            limiterCeilingDb = -0.5f,
            spatialMode = if (deviceCategory == DeviceCategory100M.PHONE_SPEAKER || deviceCategory == DeviceCategory100M.PARTY_SPEAKER) {
                SpatialRenderMode.CROSSTALK_CANCEL
            } else {
                SpatialRenderMode.BINAURAL
            },
            spatialWidth = if (dolbySynergyActive) 1.08f else 1.18f,
            spatialDepth = 0.42f,
            spatialRoomSize = if (dolbySynergyActive) 0.12f else 0.22f,
            deHarshAmount = 0.64f,
            subMonoCutoffHz = 136,
            flowPercentages = SpeakerNode.defaultNodePercentages(),
            recommendedOrbitMode = MasterOrbitMode.AUDIO_DRIFT,
            recommendedRampMs = 350,
            loudnessCompensationDb = 0.0f,
            bassBoost = false,
            vocalClarity = appCategory == AppAcousticCategory.PODCAST_SPEECH,
            trebleAir = false,
            speakerProtection = deviceCategory == DeviceCategory100M.PHONE_SPEAKER,
            dolbySynergyApplied = dolbySynergyActive,
            lookupTimeMs = 0.2f,
            mappedBytes = mappedBytes
        )
    }

    private fun writeIntLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    companion object {
        const val MANIFOLD_STATE_COUNT: Long = 1_000_000_000L
        const val MAGIC: String = "AS1B"
        const val BANK_FILENAME: String = "studio_eq_1b_manifold.bin"
        const val HEADER_BYTES: Int = 32
        const val NUM_CENTROIDS: Int = 128
        const val CENTROID_KEY_BYTES: Int = 12
        const val BASES_PER_CENTROID: Int = 256
        const val TOTAL_BASIS_RECORDS: Int = NUM_CENTROIDS * BASES_PER_CENTROID // 32,768
        const val SUB_STATES_PER_BASIS: Long = 30_518L // 32,768 * 30,518 = 1,000,013,824 >= 1B
        const val RECORD_BYTES: Int = 48
        const val EXPECTED_FILE_BYTES: Int =
            HEADER_BYTES + NUM_CENTROIDS * CENTROID_KEY_BYTES + TOTAL_BASIS_RECORDS * RECORD_BYTES // 1,574,432 bytes (~1.5 MB)

        private val FLOW_NODE_ORDER: Array<SpeakerNode> = arrayOf(
            SpeakerNode.C,
            SpeakerNode.L,
            SpeakerNode.R,
            SpeakerNode.FL,
            SpeakerNode.FR,
            SpeakerNode.SL,
            SpeakerNode.SR,
            SpeakerNode.LR,
            SpeakerNode.RL,
            SpeakerNode.BL,
            SpeakerNode.BR,
            SpeakerNode.SUB
        )

        private val PODCAST_SPEECH_REGEX = Regex(
            "podcast|speech|audiobook|interview|dialogue|lecture|news|monologue|asmr|narration"
        )
        private val GAMING_REGEX = Regex(
            "pubg|bgmi|valorant|free fire|call of duty|codm|esports|footsteps|apex|csgo|warzone|fortnite|gaming"
        )
        private val VIDEO_CINEMA_REGEX = Regex(
            "youtube|netflix|prime video|hotstar|disney|cinema|movie|trailer|episode|atmos|film|documentary"
        )

        fun classifyAppCategory(packageName: String, trackTitle: String = ""): AppAcousticCategory {
            val pkg = packageName.trim().lowercase()
            if (pkg.isNotEmpty()) {
                when {
                    pkg.contains("pubg") || pkg.contains("freefire") || pkg.contains("callofduty") ||
                        pkg.contains("bgmi") || pkg.contains("riotgames") || pkg.contains("genshin") ->
                        return AppAcousticCategory.GAMING
                    pkg.contains("pocketcasts") || pkg.contains("audible") || pkg.contains("podcast") ||
                        pkg.contains("spotify.podcasts") || pkg.contains("castbox") ->
                        return AppAcousticCategory.PODCAST_SPEECH
                    (pkg.contains("youtube") && !pkg.contains("youtube.music")) ||
                        pkg.contains("netflix") || pkg.contains("avod") || pkg.contains("mxtech") ||
                        pkg.contains("hotstar") || pkg.contains("disney") || pkg.contains("vlc") ||
                        pkg.contains("twitch") ->
                        return AppAcousticCategory.VIDEO_YOUTUBE
                    pkg.contains("spotify") || pkg.contains("youtube.music") || pkg.contains("apple.android.music") ||
                        pkg.contains("jio") || pkg.contains("sec.android.app.music") || pkg.contains("tidal") ||
                        pkg.contains("deezer") || pkg.contains("soundcloud") || pkg.contains("wynk") ||
                        pkg.contains("poweramp") || pkg.contains("foobar") ->
                        return AppAcousticCategory.MUSIC
                }
            }
            val title = trackTitle.trim().lowercase()
            return when {
                PODCAST_SPEECH_REGEX.containsMatchIn(title) -> AppAcousticCategory.PODCAST_SPEECH
                GAMING_REGEX.containsMatchIn(title) -> AppAcousticCategory.GAMING
                VIDEO_CINEMA_REGEX.containsMatchIn(title) -> AppAcousticCategory.VIDEO_YOUTUBE
                else -> AppAcousticCategory.MUSIC
            }
        }

        fun inferDeviceCategory(
            outputKind: ConnectedOutputKind,
            effectiveTarget: com.example.model.AudioTarget
        ): DeviceCategory100M = when (outputKind) {
            ConnectedOutputKind.PHONE_SPEAKER -> DeviceCategory100M.PHONE_SPEAKER
            ConnectedOutputKind.BLUETOOTH_SPEAKER -> DeviceCategory100M.PARTY_SPEAKER
            ConnectedOutputKind.USB_DAC,
            ConnectedOutputKind.WIRED_HEADPHONES -> DeviceCategory100M.OVER_EAR_IEM
            ConnectedOutputKind.BLUETOOTH_HEADPHONES -> if (effectiveTarget == com.example.model.AudioTarget.PHONE_SPEAKER) {
                DeviceCategory100M.PHONE_SPEAKER
            } else {
                DeviceCategory100M.TWS_EARBUDS
            }
        }
    }
}
