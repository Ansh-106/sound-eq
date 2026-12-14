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
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 100 Million (100,000,000) Multi-Genre Acoustic Manifold (`< 0.6 MB` mapped memory).
 *
 * Covers 12 global & regional music genre families across 96 acoustic seeds (12 families x 8 sub-variants)
 * x 128 hardware/mix rows x 8,139 micro-interpolated sub-states = 100,012,032 unique deterministic
 * DSP + EQ + PEQ + [FLOW] 360° + Sound Separation synthesis profiles.
 *
 * Bank generation streams directly to disk via an 8 KB [BufferedOutputStream] + 48-byte scratch row
 * (zero heap allocation spike), maps read-only via [MappedLutBankReader] off Main on `Dispatchers.IO`,
 * and closes cleanly in `releaseHardwareAndBanks()`.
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
            recommendedSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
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
            displayName = "Acoustic / Classical / Vocal",
            presetTitle = "100M Genre: Acoustic & Vocal Hall",
            stereoLayoutName = "1M Stereo: Concert Hall Holographic Stage",
            defaultBpm = 92,
            recommendedOrbitMode = MasterOrbitMode.AI_SMART,
            recommendedSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            acousticSignature = "Natural timber body (120–350 Hz), zero-compression dynamic range, holographic concert-hall depth (SL/SR/LR/RL), delicate vocal/guitar/string air"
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
        ),
        PUNJABI_BHANGRA(
            index = 6,
            displayName = "Punjabi / Bhangra / Dhol",
            presetTitle = "100M Genre: Punjabi & Dhol Punch",
            stereoLayoutName = "1M Stereo: Dhol Chest & Tumbi Wide Arc",
            defaultBpm = 104,
            recommendedOrbitMode = MasterOrbitMode.AUDIO_DRIFT,
            recommendedSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            acousticSignature = "Tight dhol skin punch (75–135 Hz), mud carve (240–320 Hz), energetic vocal core (1.5–3.2 kHz), crisp tumbi/chimta sparkle (6–12 kHz)"
        ),
        INDIAN_CLASSICAL_GHAZAL(
            index = 7,
            displayName = "Indian Classical / Ghazal",
            presetTitle = "100M Genre: Classical & Ghazal Hall",
            stereoLayoutName = "1M Stereo: Intimate Mehfil & Sitar Stage",
            defaultBpm = 84,
            recommendedOrbitMode = MasterOrbitMode.AI_SMART,
            recommendedSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            acousticSignature = "Resonant tabla dayan/bayan body (90–180 Hz), silky ghazal vocal warmth (800 Hz–2.8 kHz), sitar/sarod overtone air (6–14 kHz), zero compression"
        ),
        JAZZ_SOUL(
            index = 8,
            displayName = "Jazz / Soul / R&B",
            presetTitle = "100M Genre: Jazz Club & Neo-Soul",
            stereoLayoutName = "1M Stereo: Upright Bass & Brass Ensemble",
            defaultBpm = 96,
            recommendedOrbitMode = MasterOrbitMode.AI_SMART,
            recommendedSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            acousticSignature = "Woody upright bass warmth (60–150 Hz), velvety brass/sax midrange (700 Hz–2.4 kHz), brushed cymbal shimmer (8–14 kHz), organic stereo intimacy"
        ),
        LOFI_AMBIENT(
            index = 9,
            displayName = "Lo-Fi / Ambient / Chill",
            presetTitle = "100M Genre: Lo-Fi & Ambient Drift",
            stereoLayoutName = "1M Stereo: Warm Tape Haze & Wide Pads",
            defaultBpm = 78,
            recommendedOrbitMode = MasterOrbitMode.ORBIT_360,
            recommendedSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            acousticSignature = "Cozy rounded low end (50–140 Hz), gentle upper-mid relaxation (2.5–4.5 kHz), enveloping stereo reverb pads, fatigue-free soft treble roll-off"
        ),
        PODCAST_GAMING_SPEECH(
            index = 10,
            displayName = "Podcast / Speech / Comms",
            presetTitle = "100M Genre: Broadcast Speech Clarity",
            stereoLayoutName = "1M Stereo: Center Dialogue & De-Rumble",
            defaultBpm = 90,
            recommendedOrbitMode = MasterOrbitMode.STATIC_CENTER,
            recommendedSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            acousticSignature = "Sub-rumble clean-up (< 80 Hz), anti-boomy voice carve (180–280 Hz), crisp consonant intelligibility (1.8–4.2 kHz), locked center vocal focus"
        ),
        DEVOTIONAL_SUFI_FOLK(
            index = 11,
            displayName = "Devotional / Sufi / Qawwali",
            presetTitle = "100M Genre: Sufi & Devotional Hall",
            stereoLayoutName = "1M Stereo: Sacred Hall & Harmonium Choir",
            defaultBpm = 94,
            recommendedOrbitMode = MasterOrbitMode.AI_SMART,
            recommendedSeparationMode = SoundSeparationMode.PAHARI_FOLK,
            acousticSignature = "Warm harmonium/dholak foundation (85–220 Hz), soaring qawwali lead vocals (1.0–3.2 kHz), rhythmic clap spread (SL/SR), airy temple/hall depth"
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

    private data class SpectralGenreCentroid(
        val family: MusicGenreFamily,
        val norm7: FloatArray,
        val targetFlatness: Float,
        val targetCrestDb: Float,
        val targetBpm: Float
    )

    @Volatile
    private var reader: MappedLutBankReader? = null
    private val lock = Any()

    // Zero-alloc scratch buffer for metadata-free 7-band spectral ratio normalization
    private val normFftScratch = FloatArray(7)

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

    /**
     * Streams the compact 12-genre x 8-variant x 128-row (`589,840 bytes` / `576 KB`) manifold bank
     * directly to disk using an 8 KB [BufferedOutputStream] and a single 48-byte row scratch array
     * so JVM heap stays strictly flat during first-boot generation.
     */
    private fun generateCompactBankFile(file: File) {
        val tmpFile = File(file.parentFile, "${file.name}.tmp")
        val headerBuf = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        headerBuf.put(EXPECTED_MAGIC.toByteArray(Charsets.US_ASCII))
        headerBuf.putInt(BANK_VERSION)
        headerBuf.putInt(TOTAL_ROWS)
        headerBuf.putInt(ROW_STRIDE_BYTES)

        val families = MusicGenreFamily.entries
        val tenBandBase = Array(GENRE_COUNT) { genreIdx -> base10BandForGenre(families[genreIdx]) }
        val fifteenBandBase = Array(GENRE_COUNT) { genreIdx -> base15BandForGenre(families[genreIdx]) }
        val flowBase = Array(GENRE_COUNT) { genreIdx -> baseFlowWeightsForGenre(families[genreIdx]) }
        val rowBuf = ByteArray(ROW_STRIDE_BYTES)

        try {
            FileOutputStream(tmpFile).use { fos ->
            BufferedOutputStream(fos, 8192).use { out ->
                out.write(headerBuf.array())

                for (seedIdx in 0 until SEED_COUNT) {
                    val genreIdx = seedIdx % GENRE_COUNT
                    val subVariant = seedIdx / GENRE_COUNT // 0..7
                    val variantTilt = (subVariant - 3.5f) * 0.18f
                    val family = families[genreIdx]
                    val base10 = tenBandBase[genreIdx]
                    val base15 = fifteenBandBase[genreIdx]
                    val baseFlow = flowBase[genreIdx]
                    val masterId = resolveMasterDsp(family).id.toByte()
                    val betaId = resolveBetaDsp(family).id.toByte()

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

                        var pos = 0
                        // 10-band quantized (10 bytes)
                        for (b in 0 until 10) {
                            val raw = base10[b] +
                                (if (b <= 2 && family != MusicGenreFamily.PODCAST_GAMING_SPEECH) lowTrim + energyPunch else 0f) +
                                (if (b in 5..7) vocalBoost else 0f) +
                                (if (b >= 8) variantTilt else -variantTilt * 0.4f)
                            rowBuf[pos++] = (raw * 10f).roundToInt().coerceIn(-65, 65).toByte()
                        }

                        // 15-band quantized (15 bytes)
                        for (b in 0 until 15) {
                            val raw = base15[b] +
                                (if (b <= 3 && family != MusicGenreFamily.PODCAST_GAMING_SPEECH) lowTrim + energyPunch else 0f) +
                                (if (b in 7..10) vocalBoost else 0f) +
                                (if (b >= 12) variantTilt else 0f)
                            rowBuf[pos++] = (raw * 10f).roundToInt().coerceIn(-65, 65).toByte()
                        }

                        // 13 FLOW node percentages (13 bytes)
                        for (n in 0 until 13) {
                            val nodeShift = when (n) {
                                0 -> (vocalTier * 2) // C
                                11 -> (energyTier * 3) // SUB
                                else -> (subVariant - 3)
                            }
                            rowBuf[pos++] = (baseFlow[n] + nodeShift).coerceIn(22, 100).toByte()
                        }

                        // 10 scalar parameters (10 bytes -> total 48 bytes per row)
                        rowBuf[pos++] = (baseMsWidthForGenre(genreIdx) * 100f + subVariant * 2).roundToInt().coerceIn(85, 145).toByte()
                        rowBuf[pos++] = (baseSubDriveForGenre(genreIdx) * 100f + energyTier * 5).roundToInt().coerceIn(0, 85).toByte()
                        rowBuf[pos++] = (baseGlueForGenre(genreIdx) * 100f + energyTier * 4).roundToInt().coerceIn(0, 75).toByte()
                        rowBuf[pos++] = (basePunchForGenre(genreIdx) * 100f + energyTier * 6).roundToInt().coerceIn(0, 85).toByte()
                        rowBuf[pos++] = (baseSpatialWidthForGenre(genreIdx) * 100f + subVariant * 2).roundToInt().coerceIn(80, 165).toByte()
                        rowBuf[pos++] = (baseSpatialDepthForGenre(genreIdx) * 100f + vocalTier * 3).roundToInt().coerceIn(25, 85).toByte()
                        rowBuf[pos++] = (-8 - energyTier * 2).coerceIn(-20, 0).toByte() // -0.8 to -1.4 dB
                        rowBuf[pos++] = masterId
                        rowBuf[pos++] = betaId
                        // 4-bit genreIdx (0..11) + 3-bit deviceTier (0..7)
                        rowBuf[pos] = ((genreIdx and 0x0F) or ((deviceTier and 0x07) shl 4)).toByte()

                        out.write(rowBuf)
                    }
                }
                out.flush()
                fos.fd.sync()
            }
        }

            if (!tmpFile.renameTo(file)) {
                if (file.exists()) file.delete()
                if (!tmpFile.renameTo(file)) {
                    tmpFile.copyTo(file, overwrite = true)
                    tmpFile.delete()
                }
            }
        } finally {
            if (tmpFile.exists()) runCatching { tmpFile.delete() }
        }
    }

    /**
     * Zero-allocation anti-flicker genre stabilizer:
     * - Rolling 6-frame / 5-second majority-vote window
     * - Minimum 6000 ms hold cooldown before switching mid-song
     * - Requires candidate genre confidence to beat active genre by at least +0.12f
     * - Resets immediately when track title changes via [resetForNewTrack]
     */
    class GenreHysteresisTracker {
        private val ringFamilies = IntArray(WINDOW_FRAMES)
        private val ringConfidences = FloatArray(WINDOW_FRAMES)
        private val ringTimestampsMs = LongArray(WINDOW_FRAMES)
        private val voteCounts = IntArray(MusicGenreFamily.entries.size)
        private val confSums = FloatArray(MusicGenreFamily.entries.size)
        private var ringHead: Int = 0
        private var ringCount: Int = 0
        private var activeFamily: MusicGenreFamily? = null
        private var activeConfidence: Float = 0f
        private var lastSwitchTimeMs: Long = 0L
        private var currentTrackKey: String = ""

        @Synchronized
        fun resetForNewTrack(trackKey: String = "") {
            ringHead = 0
            ringCount = 0
            activeFamily = null
            activeConfidence = 0f
            lastSwitchTimeMs = 0L
            currentTrackKey = trackKey.trim()
        }

        @Synchronized
        fun currentActiveGenre(): MusicGenreFamily? = activeFamily

        @Synchronized
        fun observe(
            candidate: MusicGenreFamily,
            confidence: Float,
            isExplicit: Boolean,
            nowMs: Long,
            trackKey: String = ""
        ): Triple<MusicGenreFamily, Boolean, Float> {
            val cleanKey = trackKey.trim()
            if (cleanKey.isNotEmpty() && cleanKey != currentTrackKey) {
                resetForNewTrack(cleanKey)
            }
            val safeConf = if (confidence.isFinite()) confidence.coerceIn(0f, 1f) else 0.72f
            ringFamilies[ringHead] = candidate.index
            ringConfidences[ringHead] = safeConf
            ringTimestampsMs[ringHead] = nowMs
            ringHead = (ringHead + 1) % WINDOW_FRAMES
            if (ringCount < WINDOW_FRAMES) ringCount++

            val current = activeFamily
            if (current == null) {
                activeFamily = candidate
                activeConfidence = safeConf
                lastSwitchTimeMs = nowMs
                return Triple(candidate, isExplicit, safeConf)
            }

            voteCounts.fill(0)
            confSums.fill(0f)
            var validFrames = 0
            for (i in 0 until ringCount) {
                val age = nowMs - ringTimestampsMs[i]
                if (age in 0L..WINDOW_MAX_AGE_MS) {
                    val idx = ringFamilies[i].coerceIn(0, voteCounts.lastIndex)
                    voteCounts[idx]++
                    confSums[idx] += ringConfidences[i]
                    validFrames++
                }
            }
            if (validFrames == 0) {
                voteCounts[candidate.index] = 1
                confSums[candidate.index] = safeConf
                validFrames = 1
            }

            var bestIdx = current.index
            var bestVotes = voteCounts[bestIdx]
            var bestAvgConf = if (bestVotes > 0) confSums[bestIdx] / bestVotes else activeConfidence
            for (idx in voteCounts.indices) {
                val v = voteCounts[idx]
                if (v == 0) continue
                val avg = confSums[idx] / v
                if (v > bestVotes || (v == bestVotes && avg > bestAvgConf + 0.01f)) {
                    bestIdx = idx
                    bestVotes = v
                    bestAvgConf = avg
                }
            }
            val majorityGenre = MusicGenreFamily.entries[bestIdx]
            if (majorityGenre == current) {
                activeConfidence = (activeConfidence * 0.65f + bestAvgConf * 0.35f).coerceIn(0f, 1f)
                return Triple(current, isExplicit, activeConfidence)
            }

            val holdElapsed = nowMs - lastSwitchTimeMs
            val hasMajority = bestVotes >= ((validFrames / 2) + 1)
            val beatsMargin = bestAvgConf >= (activeConfidence + SWITCH_CONFIDENCE_MARGIN)
            if (holdElapsed >= MIN_HOLD_COOLDOWN_MS && hasMajority && beatsMargin) {
                activeFamily = majorityGenre
                activeConfidence = bestAvgConf
                lastSwitchTimeMs = nowMs
                return Triple(majorityGenre, isExplicit, bestAvgConf)
            }

            return Triple(current, isExplicit, activeConfidence)
        }

        companion object {
            const val WINDOW_FRAMES = 6
            const val WINDOW_MAX_AGE_MS = 5_000L
            const val MIN_HOLD_COOLDOWN_MS = 6_000L
            const val SWITCH_CONFIDENCE_MARGIN = 0.12f
        }
    }

    val genreHysteresis = GenreHysteresisTracker()

    fun resetGenreHysteresis(trackKey: String = "") {
        genreHysteresis.resetForNewTrack(trackKey)
    }

    /**
     * Classifies and resolves a deterministic 100M multi-genre acoustic manifold state in `< 5 ms`.
     */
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
        dolbyAtmosSynergyEnabled: Boolean = false,
        useHysteresis: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): AllGenreManifoldResult = synchronized(lock) {
        val startNs = System.nanoTime()
        ensureInitialized()

        val hasFullFft = fft7.size >= 7 && fft7.all { it.isFinite() }
        val subBassEnergy = if (fft7.isNotEmpty() && fft7[0].isFinite()) (fft7[0] / 1.5f).coerceIn(0f, 1f) else 0.45f
        val midVocalEnergy = if (hasFullFft) {
            (((fft7[2] * 0.25f) + (fft7[3] * 0.45f) + (fft7[4] * 0.30f)) / 1.35f).coerceIn(0f, 1f)
        } else if (fft7.size > 3 && fft7[3].isFinite()) {
            (fft7[3] / 1.4f).coerceIn(0f, 1f)
        } else {
            0.52f
        }
        val highAirEnergy = if (hasFullFft) {
            (((fft7[5] * 0.45f) + (fft7[6] * 0.55f)) / 1.35f).coerceIn(0f, 1f)
        } else if (fft7.size > 6 && fft7[6].isFinite()) {
            (fft7[6] / 1.4f).coerceIn(0f, 1f)
        } else {
            0.48f
        }
        val harmonicity = if (hasFullFft) {
            val midMean = (fft7[2] + fft7[3] + fft7[4]) / 3f
            val totalMean = ((fft7[0] + fft7[1] + fft7[2] + fft7[3] + fft7[4] + fft7[5] + fft7[6]) / 7f)
                .coerceAtLeast(0.05f)
            (midMean / (totalMean * 1.35f)).coerceIn(0f, 1f)
        } else {
            0.55f
        }
        val snareTransientFlux = if (hasFullFft) {
            (abs(fft7[4] - fft7[2]) * 0.45f + (transientCrestDb - 8.5f).coerceAtLeast(0f) * 0.14f).coerceIn(0f, 1f)
        } else {
            ((transientCrestDb - 8.5f).coerceAtLeast(0f) * 0.14f).coerceIn(0f, 1f)
        }
        val spectralFlatness = if (hasFullFft) {
            var sum7 = 0f
            var logSum = 0.0
            for (i in 0 until 7) {
                val v = max(fft7[i], 0.005f)
                sum7 += v
                logSum += ln(v.toDouble())
            }
            val arithMean = sum7 / 7f
            val geomMean = exp(logSum / 7.0).toFloat()
            (geomMean / max(arithMean, 0.005f)).coerceIn(0f, 1f)
        } else {
            0.65f
        }

        val rawClassification = classifyGenre(
            title = title,
            artist = artist,
            album = album,
            packageName = packageName,
            bpmEstimate = bpmEstimate.roundToInt(),
            subBassEnergy = subBassEnergy,
            midVocalEnergy = midVocalEnergy,
            highAirEnergy = highAirEnergy,
            transientCrestDb = transientCrestDb,
            snareTransientFlux = snareTransientFlux,
            harmonicity = harmonicity,
            fft7 = fft7,
            spectralFlatness = spectralFlatness
        )
        val trackKey = "$title|$artist".trim()
        val classification = if (useHysteresis) {
            genreHysteresis.observe(
                candidate = rawClassification.first,
                confidence = rawClassification.third,
                isExplicit = rawClassification.second,
                nowMs = nowMs,
                trackKey = trackKey
            )
        } else {
            rawClassification
        }
        val family = classification.first
        val isExplicit = classification.second
        val confidence = classification.third

        val deviceTier = mapDeviceToTier(target, deviceCategory)
        val energyTier = ((subBassEnergy * 2.2f + (transientCrestDb / 14f)) * 1.5f).roundToInt().coerceIn(0, 3)
        val vocalTier = (midVocalEnergy * 3.2f).roundToInt().coerceIn(0, 3)

        val metaHash = abs((title.lowercase(Locale.ROOT) + "|" + artist.lowercase(Locale.ROOT)).hashCode())
        val subVariant = metaHash % 8
        val seedIdx = (subVariant * GENRE_COUNT + family.index).coerceIn(0, SEED_COUNT - 1)
        val rowIdx = ((deviceTier and 0x07) or ((energyTier and 0x03) shl 3) or ((vocalTier and 0x03) shl 5))
            .coerceIn(0, ROWS_PER_SEED - 1)

        val globalRow = seedIdx * ROWS_PER_SEED + rowIdx
        val nextRow = seedIdx * ROWS_PER_SEED + ((rowIdx + 1) % ROWS_PER_SEED)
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
            val rawMsW = ((bank.getByteAt(offsetA + 38).toInt() and 0xFF) / 100f).coerceIn(0.85f, 1.42f)
            msWidth = if (dolbyAtmosSynergyEnabled) HardwareDspController.remapDolbyWidth(rawMsW) else rawMsW
            subDrive = ((bank.getByteAt(offsetA + 39).toInt() and 0xFF) / 100f).coerceIn(0f, 0.85f)
            glueDrive = ((bank.getByteAt(offsetA + 40).toInt() and 0xFF) / 100f).coerceIn(0f, 0.75f)
            punchDrive = ((bank.getByteAt(offsetA + 41).toInt() and 0xFF) / 100f).coerceIn(0f, 0.85f)
            val rawSpW = ((bank.getByteAt(offsetA + 42).toInt() and 0xFF) / 100f).coerceIn(0.80f, 1.65f)
            spatialWidth = if (dolbyAtmosSynergyEnabled) HardwareDspController.remapDolbyWidth(rawSpW) else rawSpW
            spatialDepth = ((bank.getByteAt(offsetA + 43).toInt() and 0xFF) / 100f).coerceIn(0.25f, 0.85f)
            preampDb = (bank.getByteAt(offsetA + 44).toInt() / 10f).coerceIn(-2.0f, 0.0f)
        } else {
            if (dolbyAtmosSynergyEnabled) {
                msWidth = HardwareDspController.remapDolbyWidth(msWidth)
                spatialWidth = HardwareDspController.remapDolbyWidth(spatialWidth)
            }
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
            MusicGenreFamily.PODCAST_GAMING_SPEECH -> 0.94f
            MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL,
            MusicGenreFamily.DEVOTIONAL_SUFI_FOLK -> 0.86f
            MusicGenreFamily.HIP_HOP_TRAP,
            MusicGenreFamily.POP_BOLLYWOOD_DESI,
            MusicGenreFamily.GAMING_CINEMA_PODCAST,
            MusicGenreFamily.PUNJABI_BHANGRA -> 0.82f
            MusicGenreFamily.ROCK_METAL_LIVE,
            MusicGenreFamily.JAZZ_SOUL -> 0.72f
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ -> 0.68f
            MusicGenreFamily.ELECTRONIC_EDM,
            MusicGenreFamily.LOFI_AMBIENT -> 0.64f
        }
        val deHarsh = when (family) {
            MusicGenreFamily.ROCK_METAL_LIVE -> 0.76f
            MusicGenreFamily.LOFI_AMBIENT -> 0.74f
            MusicGenreFamily.ELECTRONIC_EDM,
            MusicGenreFamily.PUNJABI_BHANGRA -> 0.68f
            else -> 0.62f
        }
        val subMonoHz = when (family) {
            MusicGenreFamily.HIP_HOP_TRAP,
            MusicGenreFamily.ELECTRONIC_EDM,
            MusicGenreFamily.PUNJABI_BHANGRA -> 142
            MusicGenreFamily.PODCAST_GAMING_SPEECH -> 160
            else -> 136
        }
        val orbitSpeed = when (family) {
            MusicGenreFamily.ELECTRONIC_EDM -> 0.76f
            MusicGenreFamily.ROCK_METAL_LIVE -> 0.68f
            MusicGenreFamily.HIP_HOP_TRAP,
            MusicGenreFamily.PUNJABI_BHANGRA -> 0.64f
            MusicGenreFamily.GAMING_CINEMA_PODCAST -> 0.56f
            MusicGenreFamily.POP_BOLLYWOOD_DESI -> 0.54f
            MusicGenreFamily.JAZZ_SOUL,
            MusicGenreFamily.DEVOTIONAL_SUFI_FOLK -> 0.42f
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ,
            MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL -> 0.36f
            MusicGenreFamily.LOFI_AMBIENT -> 0.28f
            MusicGenreFamily.PODCAST_GAMING_SPEECH -> 0.0f
        }
        val orbitRadius = when (family) {
            MusicGenreFamily.ELECTRONIC_EDM,
            MusicGenreFamily.GAMING_CINEMA_PODCAST -> 0.27f
            MusicGenreFamily.PODCAST_GAMING_SPEECH -> 0.08f
            MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ,
            MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL,
            MusicGenreFamily.LOFI_AMBIENT -> 0.20f
            else -> 0.24f
        }

        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000.0).toFloat()
        val summary = "100M All-Genre [${family.displayName}] #${String.format(Locale.US, "%,d", presetId100M)} • ${family.recommendedSeparationMode.label}"

        AllGenreManifoldResult(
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
            spatialRoomSize = (spatialDepth * 0.52f).coerceIn(0.16f, 0.42f).let {
                if (dolbyAtmosSynergyEnabled) HardwareDspController.remapDolbyRoom(it) else it
            },
            msWidthMultiplier = msWidth,
            vocalCenterFocus = vocalFocus,
            deHarshAmount = deHarsh,
            subMonoCutoffHz = subMonoHz,
            subHarmonicDrive = subDrive,
            multibandGlueDrive = glueDrive,
            transientPunchDrive = punchDrive,
            limiterCeilingDb = -0.5f,
            bassBoost = family == MusicGenreFamily.ELECTRONIC_EDM ||
                family == MusicGenreFamily.HIP_HOP_TRAP ||
                family == MusicGenreFamily.PUNJABI_BHANGRA,
            vocalClarity = family == MusicGenreFamily.POP_BOLLYWOOD_DESI ||
                family == MusicGenreFamily.HIP_HOP_TRAP ||
                family == MusicGenreFamily.GAMING_CINEMA_PODCAST ||
                family == MusicGenreFamily.PODCAST_GAMING_SPEECH ||
                family == MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL ||
                family == MusicGenreFamily.DEVOTIONAL_SUFI_FOLK,
            trebleAir = family == MusicGenreFamily.ELECTRONIC_EDM ||
                family == MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ ||
                family == MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL ||
                family == MusicGenreFamily.JAZZ_SOUL,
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
        transientCrestDb: Float = 9.0f,
        snareTransientFlux: Float = 0.35f,
        harmonicity: Float = 0.55f,
        fft7: FloatArray = FloatArray(0),
        spectralFlatness: Float = 0.65f
    ): Triple<MusicGenreFamily, Boolean, Float> {
        val text = "$title $artist $album $packageName".lowercase(Locale.ROOT)

        // 1. Explicit metadata classification across all 12 genre families
        if (PUNJABI_BHANGRA_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.PUNJABI_BHANGRA, true, 0.94f)
        }
        if (INDIAN_CLASSICAL_GHAZAL_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL, true, 0.94f)
        }
        if (DEVOTIONAL_SUFI_FOLK_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.DEVOTIONAL_SUFI_FOLK, true, 0.93f)
        }
        if (LOFI_AMBIENT_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.LOFI_AMBIENT, true, 0.93f)
        }
        if (JAZZ_SOUL_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.JAZZ_SOUL, true, 0.93f)
        }
        if (PODCAST_SPEECH_REGEX.containsMatchIn(text)) {
            return Triple(MusicGenreFamily.PODCAST_GAMING_SPEECH, true, 0.93f)
        }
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

        // 2. Metadata-free acoustic & spectral centroid classification
        val hasValidFft7 = fft7.size >= 7 && fft7.all { it.isFinite() && it >= 0f }
        if (hasValidFft7) {
            var sum7 = 0.0001f
            for (i in 0 until 7) sum7 += fft7[i]
            for (i in 0 until 7) normFftScratch[i] = fft7[i] / sum7

            val subShare = normFftScratch[0]
            val dholShare = normFftScratch[1]
            val speechMidShare = normFftScratch[2] + normFftScratch[3] + normFftScratch[4]
            val airShare = normFftScratch[5] + normFftScratch[6]

            // Pure speech / podcast centroid: negligible sub & upper air, concentrated vocal formants
            if (subShare <= 0.07f && airShare <= 0.14f && speechMidShare >= 0.68f && spectralFlatness <= 0.80f) {
                return Triple(MusicGenreFamily.PODCAST_GAMING_SPEECH, false, 0.84f)
            }
            // Lo-Fi / Ambient centroid: warm rounded lows, rolled-off highs, low transient crest, slow tempo
            if ((subShare + dholShare + normFftScratch[2]) >= 0.52f &&
                airShare <= 0.15f &&
                transientCrestDb <= 7.2f &&
                bpmEstimate <= 92
            ) {
                return Triple(MusicGenreFamily.LOFI_AMBIENT, false, 0.82f)
            }
            // Punjabi / Bhangra centroid: dominant 80-150 Hz dhol chest band over deep sub + energetic tempo
            if (dholShare >= 0.22f &&
                dholShare >= subShare * 1.25f &&
                transientCrestDb >= 10.2f &&
                bpmEstimate in 94..122
            ) {
                return Triple(MusicGenreFamily.PUNJABI_BHANGRA, false, 0.82f)
            }
        }

        // Acoustic telemetry fallback rules (preserves strong Trap, EDM, Rock, Acoustic/Classical separation)
        val subToMidRatio = subBassEnergy / midVocalEnergy.coerceAtLeast(0.12f)
        when {
            subBassEnergy >= 0.72f &&
                subToMidRatio >= 1.35f &&
                (transientCrestDb >= 10.5f || snareTransientFlux >= 0.55f) &&
                (bpmEstimate >= 135 || bpmEstimate in 65..100) ->
                return Triple(MusicGenreFamily.HIP_HOP_TRAP, false, 0.81f)
            subBassEnergy >= 0.68f &&
                subToMidRatio >= 1.15f &&
                bpmEstimate in 118..138 &&
                highAirEnergy >= 0.52f ->
                return Triple(MusicGenreFamily.ELECTRONIC_EDM, false, 0.82f)
            transientCrestDb >= 11.2f && midVocalEnergy >= 0.58f && subBassEnergy < 0.64f ->
                return Triple(MusicGenreFamily.ROCK_METAL_LIVE, false, 0.78f)
            subToMidRatio < 1.12f &&
                subBassEnergy <= 0.60f &&
                (harmonicity >= 0.52f || midVocalEnergy >= 0.45f) &&
                transientCrestDb <= 10.8f ->
                return Triple(MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ, false, 0.82f)
        }

        // Nearest spectral feature centroid match across all 12 genre families when full FFT is available
        if (hasValidFft7) {
            var bestFamily = MusicGenreFamily.POP_BOLLYWOOD_DESI
            var bestDist = Float.MAX_VALUE
            for (c in SPECTRAL_CENTROIDS) {
                var bandSq = 0f
                for (i in 0 until 7) {
                    val d = normFftScratch[i] - c.norm7[i]
                    bandSq += d * d
                }
                val flatDiff = spectralFlatness - c.targetFlatness
                val crestDiff = (transientCrestDb - c.targetCrestDb) / 14f
                val bpmDiff = (bpmEstimate.toFloat() - c.targetBpm) / 90f
                val totalDist = bandSq * 4.5f + flatDiff * flatDiff * 0.45f + crestDiff * crestDiff * 0.35f + bpmDiff * bpmDiff * 0.25f
                if (totalDist < bestDist) {
                    bestDist = totalDist
                    bestFamily = c.family
                }
            }
            val centroidConf = (0.83f - bestDist * 0.40f).coerceIn(0.68f, 0.83f)
            return Triple(bestFamily, false, centroidConf)
        }

        return Triple(MusicGenreFamily.POP_BOLLYWOOD_DESI, false, 0.72f)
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
            MusicGenreFamily.PUNJABI_BHANGRA ->
                floatArrayOf(0.76f, 1.25f, 1.45f, 1.95f, 1.45f, 1.25f, 1.30f, 1.75f, 1.35f, 0.80f)
            MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL ->
                floatArrayOf(0.88f, 1.12f, 1.20f, 1.40f, 1.25f, 1.12f, 1.18f, 1.45f, 1.20f, 0.76f)
            MusicGenreFamily.JAZZ_SOUL ->
                floatArrayOf(0.84f, 1.15f, 1.22f, 1.45f, 1.25f, 1.15f, 1.20f, 1.50f, 1.22f, 0.78f)
            MusicGenreFamily.LOFI_AMBIENT ->
                floatArrayOf(0.78f, 1.05f, 1.15f, 1.30f, 1.20f, 1.15f, 1.30f, 1.65f, 1.25f, 0.72f)
            MusicGenreFamily.PODCAST_GAMING_SPEECH ->
                floatArrayOf(0.90f, 1.25f, 1.50f, 1.95f, 1.45f, 1.20f, 1.15f, 1.45f, 1.55f, 0.85f)
            MusicGenreFamily.DEVOTIONAL_SUFI_FOLK ->
                floatArrayOf(0.82f, 1.18f, 1.28f, 1.55f, 1.30f, 1.15f, 1.20f, 1.55f, 1.25f, 0.78f)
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
        MusicGenreFamily.ELECTRONIC_EDM,
        MusicGenreFamily.HIP_HOP_TRAP,
        MusicGenreFamily.PUNJABI_BHANGRA -> MasterDspMode.CLUB_PUNCH
        MusicGenreFamily.POP_BOLLYWOOD_DESI,
        MusicGenreFamily.ROCK_METAL_LIVE,
        MusicGenreFamily.PODCAST_GAMING_SPEECH -> MasterDspMode.STUDIO_GLUE
        MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ,
        MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL,
        MusicGenreFamily.JAZZ_SOUL,
        MusicGenreFamily.LOFI_AMBIENT,
        MusicGenreFamily.DEVOTIONAL_SUFI_FOLK -> MasterDspMode.CONCERT_HALL_3D
        MusicGenreFamily.GAMING_CINEMA_PODCAST -> MasterDspMode.CINEMA_SURROUND
    }

    private fun resolveBetaDsp(family: MusicGenreFamily): BetaDspMode = when (family) {
        MusicGenreFamily.ELECTRONIC_EDM,
        MusicGenreFamily.LOFI_AMBIENT -> BetaDspMode.MICRO_HAAS_360
        MusicGenreFamily.HIP_HOP_TRAP,
        MusicGenreFamily.PUNJABI_BHANGRA -> BetaDspMode.DYNAMIC_PHASE_BASS
        MusicGenreFamily.POP_BOLLYWOOD_DESI,
        MusicGenreFamily.PODCAST_GAMING_SPEECH,
        MusicGenreFamily.DEVOTIONAL_SUFI_FOLK -> BetaDspMode.VOCAL_AIR_EXCITER
        MusicGenreFamily.ROCK_METAL_LIVE -> BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH
        MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ,
        MusicGenreFamily.GAMING_CINEMA_PODCAST,
        MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL,
        MusicGenreFamily.JAZZ_SOUL -> BetaDspMode.BINAURAL_HRTF_3D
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
            MusicGenreFamily.PUNJABI_BHANGRA ->
                floatArrayOf(2.6f, 3.9f, 3.1f, -1.9f, 0.3f, 1.7f, 2.6f, 2.0f, 2.6f, 2.4f)
            MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL ->
                floatArrayOf(0.8f, 1.6f, 1.9f, -0.4f, 0.9f, 1.9f, 2.3f, 1.4f, 2.4f, 2.7f)
            MusicGenreFamily.JAZZ_SOUL ->
                floatArrayOf(1.6f, 2.4f, 2.1f, -0.5f, 0.8f, 1.5f, 1.8f, 1.1f, 2.2f, 2.3f)
            MusicGenreFamily.LOFI_AMBIENT ->
                floatArrayOf(2.4f, 2.7f, 1.8f, 0.5f, 0.4f, 0.6f, -0.6f, -1.4f, -0.8f, 0.4f)
            MusicGenreFamily.PODCAST_GAMING_SPEECH ->
                floatArrayOf(-3.2f, -2.4f, -1.4f, -2.1f, 0.6f, 2.2f, 3.2f, 2.4f, 0.4f, -0.8f)
            MusicGenreFamily.DEVOTIONAL_SUFI_FOLK ->
                floatArrayOf(1.3f, 2.1f, 2.2f, -0.7f, 0.8f, 2.1f, 2.7f, 1.8f, 2.3f, 2.5f)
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
            MusicGenreFamily.PUNJABI_BHANGRA ->
                floatArrayOf(2.2f, 3.2f, 3.9f, 3.4f, 1.2f, -1.9f, -0.4f, 0.9f, 1.8f, 2.5f, 2.6f, 1.9f, 2.2f, 2.7f, 2.3f)
            MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL ->
                floatArrayOf(0.6f, 1.2f, 1.7f, 2.0f, 1.1f, -0.4f, 0.5f, 1.3f, 1.9f, 2.3f, 2.2f, 1.3f, 1.9f, 2.6f, 2.7f)
            MusicGenreFamily.JAZZ_SOUL ->
                floatArrayOf(1.3f, 2.0f, 2.5f, 2.3f, 1.2f, -0.5f, 0.4f, 1.1f, 1.6f, 1.8f, 1.7f, 1.0f, 1.8f, 2.3f, 2.2f)
            MusicGenreFamily.LOFI_AMBIENT ->
                floatArrayOf(2.2f, 2.6f, 2.7f, 2.1f, 1.2f, 0.5f, 0.4f, 0.5f, 0.6f, -0.2f, -0.9f, -1.5f, -1.1f, -0.4f, 0.4f)
            MusicGenreFamily.PODCAST_GAMING_SPEECH ->
                floatArrayOf(-3.5f, -3.1f, -2.3f, -1.6f, -1.4f, -2.1f, -0.4f, 1.2f, 2.2f, 3.1f, 3.2f, 2.3f, 0.8f, -0.2f, -0.9f)
            MusicGenreFamily.DEVOTIONAL_SUFI_FOLK ->
                floatArrayOf(1.0f, 1.7f, 2.2f, 2.3f, 1.2f, -0.7f, 0.4f, 1.3f, 2.1f, 2.6f, 2.6f, 1.7f, 2.0f, 2.4f, 2.5f)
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
            MusicGenreFamily.PUNJABI_BHANGRA ->
                intArrayOf(93, 90, 90, 86, 86, 88, 88, 78, 78, 92, 92, 97, 100)
            MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL ->
                intArrayOf(95, 86, 86, 84, 84, 88, 88, 90, 90, 76, 76, 74, 100)
            MusicGenreFamily.JAZZ_SOUL ->
                intArrayOf(89, 90, 90, 88, 88, 90, 90, 86, 86, 78, 78, 80, 100)
            MusicGenreFamily.LOFI_AMBIENT ->
                intArrayOf(82, 84, 84, 88, 88, 94, 94, 92, 92, 82, 82, 84, 100)
            MusicGenreFamily.PODCAST_GAMING_SPEECH ->
                intArrayOf(100, 76, 76, 68, 68, 62, 62, 58, 58, 52, 52, 46, 100)
            MusicGenreFamily.DEVOTIONAL_SUFI_FOLK ->
                intArrayOf(96, 88, 88, 84, 84, 90, 90, 92, 92, 82, 82, 82, 100)
        }
    }

    private fun baseMsWidthForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 1.32f // EDM
        1 -> 1.14f // Hip-Hop
        2 -> 1.22f // Pop / Bollywood
        3 -> 1.26f // Rock / Live
        4 -> 1.28f // Acoustic / Classical
        5 -> 1.35f // Gaming / Cinema
        6 -> 1.24f // Punjabi / Bhangra
        7 -> 1.22f // Indian Classical / Ghazal
        8 -> 1.26f // Jazz / Soul
        9 -> 1.34f // Lo-Fi / Ambient
        10 -> 0.96f // Podcast / Speech
        else -> 1.25f // Devotional / Sufi
    }

    private fun baseSubDriveForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 0.58f
        1 -> 0.68f
        2 -> 0.42f
        3 -> 0.36f
        4 -> 0.16f
        5 -> 0.50f
        6 -> 0.60f
        7 -> 0.14f
        8 -> 0.24f
        9 -> 0.34f
        10 -> 0.00f
        else -> 0.22f
    }

    private fun baseGlueForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 0.48f
        1 -> 0.46f
        2 -> 0.40f
        3 -> 0.44f
        4 -> 0.18f
        5 -> 0.35f
        6 -> 0.46f
        7 -> 0.16f
        8 -> 0.24f
        9 -> 0.28f
        10 -> 0.32f
        else -> 0.22f
    }

    private fun basePunchForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 0.60f
        1 -> 0.64f
        2 -> 0.44f
        3 -> 0.66f
        4 -> 0.22f
        5 -> 0.52f
        6 -> 0.68f
        7 -> 0.26f
        8 -> 0.34f
        9 -> 0.18f
        10 -> 0.15f
        else -> 0.36f
    }

    private fun baseSpatialWidthForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 1.38f
        1 -> 1.18f
        2 -> 1.26f
        3 -> 1.30f
        4 -> 1.34f
        5 -> 1.44f
        6 -> 1.28f
        7 -> 1.26f
        8 -> 1.32f
        9 -> 1.40f
        10 -> 0.94f
        else -> 1.30f
    }

    private fun baseSpatialDepthForGenre(genreIdx: Int): Float = when (genreIdx) {
        0 -> 0.54f
        1 -> 0.42f
        2 -> 0.50f
        3 -> 0.52f
        4 -> 0.66f
        5 -> 0.70f
        6 -> 0.48f
        7 -> 0.62f
        8 -> 0.60f
        9 -> 0.72f
        10 -> 0.28f
        else -> 0.68f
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
        const val EXPECTED_MAGIC: String = "AGM2"
        private const val BANK_FILE_NAME = "all_genre_100m_manifold_v2.bin"
        private const val BANK_VERSION = 2
        private const val HEADER_BYTES = 16
        const val GENRE_COUNT = 12
        private const val SUB_VARIANTS_PER_GENRE = 8
        private const val SEED_COUNT = GENRE_COUNT * SUB_VARIANTS_PER_GENRE // 96 seeds
        private const val ROWS_PER_SEED = 128
        private const val TOTAL_ROWS = SEED_COUNT * ROWS_PER_SEED // 12,288 rows
        private const val SUB_STATES_PER_ROW = 8_139 // 12,288 * 8,139 = 100,012,032 states
        private const val ROW_STRIDE_BYTES = 48
        const val EXPECTED_FILE_BYTES: Long = (HEADER_BYTES + TOTAL_ROWS * ROW_STRIDE_BYTES).toLong() // 589,840 bytes (576 KB)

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

        private val SPECTRAL_CENTROIDS = arrayOf(
            SpectralGenreCentroid(
                MusicGenreFamily.ELECTRONIC_EDM,
                floatArrayOf(0.22f, 0.19f, 0.11f, 0.11f, 0.12f, 0.13f, 0.12f),
                targetFlatness = 0.72f, targetCrestDb = 9.5f, targetBpm = 128f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.HIP_HOP_TRAP,
                floatArrayOf(0.27f, 0.20f, 0.11f, 0.13f, 0.12f, 0.09f, 0.08f),
                targetFlatness = 0.66f, targetCrestDb = 11.2f, targetBpm = 140f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.POP_BOLLYWOOD_DESI,
                floatArrayOf(0.15f, 0.16f, 0.14f, 0.17f, 0.15f, 0.12f, 0.11f),
                targetFlatness = 0.75f, targetCrestDb = 8.8f, targetBpm = 112f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.ROCK_METAL_LIVE,
                floatArrayOf(0.12f, 0.16f, 0.16f, 0.18f, 0.16f, 0.13f, 0.09f),
                targetFlatness = 0.78f, targetCrestDb = 11.6f, targetBpm = 132f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ,
                floatArrayOf(0.09f, 0.13f, 0.18f, 0.21f, 0.17f, 0.13f, 0.09f),
                targetFlatness = 0.62f, targetCrestDb = 8.6f, targetBpm = 94f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.GAMING_CINEMA_PODCAST,
                floatArrayOf(0.18f, 0.15f, 0.13f, 0.17f, 0.16f, 0.12f, 0.09f),
                targetFlatness = 0.70f, targetCrestDb = 10.5f, targetBpm = 100f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.PUNJABI_BHANGRA,
                floatArrayOf(0.17f, 0.25f, 0.13f, 0.15f, 0.13f, 0.10f, 0.07f),
                targetFlatness = 0.69f, targetCrestDb = 10.8f, targetBpm = 104f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL,
                floatArrayOf(0.08f, 0.15f, 0.17f, 0.23f, 0.17f, 0.12f, 0.08f),
                targetFlatness = 0.58f, targetCrestDb = 8.4f, targetBpm = 84f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.JAZZ_SOUL,
                floatArrayOf(0.13f, 0.18f, 0.17f, 0.17f, 0.14f, 0.12f, 0.09f),
                targetFlatness = 0.68f, targetCrestDb = 9.2f, targetBpm = 96f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.LOFI_AMBIENT,
                floatArrayOf(0.19f, 0.20f, 0.19f, 0.16f, 0.12f, 0.08f, 0.06f),
                targetFlatness = 0.64f, targetCrestDb = 6.6f, targetBpm = 78f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.PODCAST_GAMING_SPEECH,
                floatArrayOf(0.04f, 0.08f, 0.22f, 0.30f, 0.22f, 0.09f, 0.05f),
                targetFlatness = 0.54f, targetCrestDb = 8.2f, targetBpm = 90f
            ),
            SpectralGenreCentroid(
                MusicGenreFamily.DEVOTIONAL_SUFI_FOLK,
                floatArrayOf(0.10f, 0.16f, 0.18f, 0.22f, 0.16f, 0.11f, 0.07f),
                targetFlatness = 0.61f, targetCrestDb = 8.9f, targetBpm = 94f
            )
        )

        private val PUNJABI_BHANGRA_REGEX = Regex(
            pattern = "\\b(punjabi|bhangra|dhol|gidha|tumbi|diljit|diljit dosanjh|karan aujla|sidhu|sidhu moose wala|ap dhillon|babbu maan|shubh|guru randhawa|gippy grewal|ammy virk|satinder sartaaj|jazzy b|bohemia)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val INDIAN_CLASSICAL_GHAZAL_REGEX = Regex(
            pattern = "\\b(ghazal|raga|raag|hindustani|carnatic|sitar|tabla|sarod|santoor|shehnai|veena|jugalbandi|thumri|khayal|jagjit singh|jagjit|mehdi hassan|pankaj udhas|ghulam ali|zakir hussain|ravi shankar|hariprasad|shivkumar sharma)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val DEVOTIONAL_SUFI_FOLK_REGEX = Regex(
            pattern = "\\b(sufi|qawwali|bhajan|kirtan|aarti|arti|mantra|chalisa|devotional|stotram|shabad|gurbani|nusrat|nusrat fateh ali khan|rahat fateh|kailash kher|wadali brothers|abida parveen|coke studio)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val LOFI_AMBIENT_REGEX = Regex(
            pattern = "\\b(lofi|lo-fi|ambient|chillhop|study beats|rain beats|synth ambient|downtempo|sleep music|meditation|binaural beats|drone|chillwave|vaporwave|slowed and reverb|slowed \\+ reverb)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val JAZZ_SOUL_REGEX = Regex(
            pattern = "\\b(jazz|soul|r&b|rnb|neo soul|funk|blues|bossa nova|swing|bebop|saxophone|sax|trumpet|miles davis|coltrane|john coltrane|aretha|marvin gaye|motown|frank ocean|sza|alicia keys|stevie wonder|norah jones)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val PODCAST_SPEECH_REGEX = Regex(
            pattern = "\\b(podcast|audiobook|interview|speech|talk show|news|commentary|lecture|voiceover|episode|esports comms|discord|ted talk|monologue|standup|stand-up)\\b",
            option = RegexOption.IGNORE_CASE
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
            pattern = "\\b(classical|symphony|orchestra|philharmonic|sonata|concerto|nocturne|piano|violin|cello|acoustic|unplugged|ballad|indie|indie pop|indie folk|folk|fingerstyle|guitar|soft vocal|flute|bansuri|romantic|arijit|shreya|atif|ed sheeran|prateek kuhad|anuv jain|jubin|mozart|beethoven|bach|chopin|hans zimmer|ludovico)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val GAMING_CINEMA_REGEX = Regex(
            pattern = "\\b(soundtrack|ost|score|cinema|movie|trailer|theme from|main title|gaming|bgmi|pubg|valorant|cod|call of duty|dolby demo|spatial demo|7\\.1|surround)\\b",
            option = RegexOption.IGNORE_CASE
        )

        private val POP_BOLLYWOOD_REGEX = Regex(
            pattern = "\\b(pop|bollywood|desi|pritam|a\\.r\\. rahman|ar rahman|vishal|shekhar|weeknd|taylor swift|dua lipa|justin bieber|billie eilish|bruno mars)\\b",
            option = RegexOption.IGNORE_CASE
        )
    }
}
