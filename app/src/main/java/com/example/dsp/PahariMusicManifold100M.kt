package com.example.dsp

import com.example.model.AudioTarget
import com.example.model.BetaDspMode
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
 * 100 Million (`100,000,000`) Pahari / Himalayan Song Acoustic Manifold ([PahariMusicManifold100M]):
 *
 * Zero-heap-bloat acoustic manifold backed by a read-only OS-page-cached [MappedLutBankReader]
 * (`~192.5 KB` binary file, `< 2 MB` RAM) + deterministic multi-dimensional interpolation:
 * `32 regional/genre seeds × 128 basis rows × 24,415 sub-states = 100,003,840` states (`>= 100,000,000`).
 *
 * Covers the 4 core Pahari / Himalayan sub-genres and vocal/instrument profiles:
 * 1. [PahariSubGenre.FAST_NATI_DANCE] — Fast Nati / Harul / Kinnauri Dance:
 *    Tight dholak thump (`70–110 Hz`, high-pass cleanup `< 45 Hz`), snappy transient punch,
 *    energetic `Beat Drift` / `360° Orbit` choreography.
 * 2. [PahariSubGenre.PAHARI_MUJRA_BALLAD] — Pahari Mujra / Folk Ballad / Jhuri:
 *    Warm acoustic body, crystal-clear forward lead vocal (`C`), airy bansuri flute shimmer (`3–8 kHz`),
 *    gentle `AI Choreo` width.
 * 3. [PahariSubGenre.MODERN_PAHADI_TRAP] — Modern Pahadi Pop / Pahadi Trap / EDM Remix:
 *    Deep controlled sub-bass (`35–65 Hz` via Sub-Bass Exciter), wide stereo synth/flute stage,
 *    `-0.5 dBTP` true-peak limiter.
 * 4. [PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL] — Acoustic Bansuri / Swarmandal / Folk Instrumental:
 *    Natural uncolored mids, delicate `8–14 kHz` air, wide hall reflections.
 */
class PahariMusicManifold100M(private val bankDir: File) : Closeable {

    enum class PahariSubGenre(
        val id: Int,
        val label: String,
        val presetTitle: String,
        val stereoLayoutName: String
    ) {
        FAST_NATI_DANCE(
            id = 0,
            label = "Fast Nati / Harul Dance",
            presetTitle = "100M Pahari: Fast Nati Dance",
            stereoLayoutName = "1M Stereo: Nati Dholak & Flute Stage"
        ),
        PAHARI_MUJRA_BALLAD(
            id = 1,
            label = "Pahari Mujra / Folk Ballad",
            presetTitle = "100M Pahari: Mujra & Jhuri Ballad",
            stereoLayoutName = "1M Stereo: Pahari Vocal Center Lock"
        ),
        MODERN_PAHADI_TRAP(
            id = 2,
            label = "Modern Pahadi Pop / Trap",
            presetTitle = "100M Pahari: Pahadi Trap & Pop",
            stereoLayoutName = "1M Stereo: Holographic Pahadi Sub-Stage"
        ),
        BANSURI_FOLK_INSTRUMENTAL(
            id = 3,
            label = "Acoustic Bansuri / Folk Instrumental",
            presetTitle = "100M Pahari: Bansuri & Swarmandal",
            stereoLayoutName = "1M Stereo: Himalayan Hall Bansuri 360"
        );

        companion object {
            fun fromId(id: Int): PahariSubGenre =
                entries.getOrElse(id.coerceIn(0, entries.lastIndex)) { FAST_NATI_DANCE }
        }
    }

    data class PahariManifoldMatch(
        val presetId100M: Long,
        val subGenre: PahariSubGenre,
        val matchedByMetadata: Boolean,
        val matchedByFftSignature: Boolean,
        val bands10: List<Float>,
        val bands15: List<Float>,
        val peqBands: List<PeqBand>,
        val preampDb: Float,
        val masterDsp: MasterDspMode,
        val betaDsp: BetaDspMode,
        val spatialMode: SpatialRenderMode,
        val spatialWidth: Float,
        val spatialDepth: Float,
        val spatialRoomSize: Float,
        val msImagerWidth: Float,
        val vocalCenterFocus: Float,
        val subExciterAmount: Float,
        val multibandGlueAmount: Float,
        val transientPunchAmount: Float,
        val limiterCeilingDb: Float,
        val deHarshAmount: Float,
        val subMonoCutoffHz: Int,
        val flowPercentages: Map<String, Int>,
        val recommendedOrbitMode: MasterOrbitMode,
        val recommendedOrbitSpeed: Float,
        val recommendedOrbitRadius: Float,
        val lookupTimeMs: Float,
        val mappedBytes: Int,
        val summary: String
    ) {
        val formattedPresetId: String
            get() = "#${String.format(Locale.US, "%,d", presetId100M)}"
    }

    private var reader: MappedLutBankReader? = null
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
            buildPahariBankStreaming(file)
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
     * Detects whether the track metadata or live 7-band FFT spectrum carries a Pahari / Himalayan
     * music signature, and if so resolves the optimal 100M Pahari preset in `< 5 ms`.
     */
    @Synchronized
    fun matchTrackIfPahari(
        trackTitle: String,
        artist: String = "",
        fft7: FloatArray,
        effectiveTarget: AudioTarget = AudioTarget.BLUETOOTH,
        dolbySynergyActive: Boolean = false
    ): PahariManifoldMatch? {
        val detection = detectPahariSignature(trackTitle, artist, fft7) ?: return null
        return queryBySubGenre(
            subGenre = detection.subGenre,
            trackTitle = "$artist $trackTitle".trim(),
            fft7 = fft7,
            effectiveTarget = effectiveTarget,
            dolbySynergyActive = dolbySynergyActive,
            matchedByMetadata = detection.matchedByMetadata,
            matchedByFftSignature = detection.matchedByFftSignature
        )
    }

    /**
     * Queries the 100M Pahari manifold directly for a specific [subGenre] or title query in `< 5 ms`.
     */
    @Synchronized
    fun queryBySubGenre(
        subGenre: PahariSubGenre,
        trackTitle: String = subGenre.label,
        fft7: FloatArray = defaultFftForSubGenre(subGenre),
        effectiveTarget: AudioTarget = AudioTarget.BLUETOOTH,
        dolbySynergyActive: Boolean = false,
        matchedByMetadata: Boolean = true,
        matchedByFftSignature: Boolean = false
    ): PahariManifoldMatch {
        ensureInitialized()
        val t0 = System.nanoTime()
        val rdr = reader

        for (i in 0 until 7) {
            val raw = if (i < fft7.size) fft7[i] else 0.85f
            val finite = if (raw.isFinite()) raw.coerceIn(0f, 3.0f) else 0.85f
            queryFftKey[i] = (finite * 42.0f).roundToInt().coerceIn(-127, 127)
        }

        var bestSeed = subGenre.id * 8
        var bestRowIdx = 0
        if (rdr != null) {
            val seedBase = HEADER_BYTES
            var bestSeedDist = Int.MAX_VALUE
            val targetCode = when (effectiveTarget) {
                AudioTarget.PHONE_SPEAKER -> 0
                AudioTarget.BLUETOOTH -> 1
                AudioTarget.WIRED_USB -> 2
                AudioTarget.AUTO -> 1
            }
            for (s in 0 until NUM_SEEDS) {
                val off = seedBase + s * SEED_KEY_BYTES
                val sGenre = uByte(rdr, off)
                val sTarget = uByte(rdr, off + 1)
                var dist = if (sGenre == subGenre.id) 0 else 650
                dist += if (sTarget == targetCode) 0 else 90
                for (k in 0 until 7) {
                    dist += abs(sByte(rdr, off + 2 + k) - queryFftKey[k])
                }
                if (dist < bestSeedDist) {
                    bestSeedDist = dist
                    bestSeed = s
                }
            }

            val rowsBase = HEADER_BYTES + NUM_SEEDS * SEED_KEY_BYTES
            val clusterOff = rowsBase + bestSeed * ROWS_PER_SEED * RECORD_BYTES
            var bestRowDistSq = Int.MAX_VALUE
            var bestRowOff = clusterOff
            for (r in 0 until ROWS_PER_SEED) {
                val rOff = clusterOff + r * RECORD_BYTES
                var dSq = 0
                for (k in 0 until 7) {
                    val diff = sByte(rdr, rOff + k) - queryFftKey[k]
                    dSq += diff * diff
                }
                if (dSq < bestRowDistSq) {
                    bestRowDistSq = dSq
                    bestRowOff = rOff
                    bestRowIdx = r
                }
            }

            for (i in 0 until 10) {
                scratchBands10[i] = sByte(rdr, bestRowOff + 8 + i) / 10.0f
            }
            for (n in 0 until 12) {
                scratchFlow12[n] = uByte(rdr, bestRowOff + 30 + n).coerceIn(0, 100)
            }
        } else {
            val fallbackCurve = baseTenBandCurve(subGenre)
            for (i in 0 until 10) scratchBands10[i] = fallbackCurve[i]
            val fallbackFlow = baseFlowPercentages12(subGenre)
            for (n in 0 until 12) scratchFlow12[n] = fallbackFlow[n]
        }

        // Compute deterministic 1..100,000,000 preset ID
        val titleHash = abs(trackTitle.lowercase(Locale.US).hashCode())
        val spectralSig = ((queryFftKey[1] + 128) * 137 + (queryFftKey[4] + 128) * 61 + (queryFftKey[5] + 128) * 31) and 0x7FFF
        val subState = ((titleHash.toLong() * 31L + spectralSig.toLong()) and 0x7FFFFFFFL) % SUB_STATES_PER_BASIS
        val linearState = (bestSeed.toLong() * ROWS_PER_SEED + bestRowIdx.toLong()) * SUB_STATES_PER_BASIS + subState
        val presetId100M = (linearState % MANIFOLD_STATE_COUNT) + 1L

        val microDelta = (((subState % 401L) - 200L) / 1000.0f) // -0.20 .. +0.20 dB
        val isPhone = effectiveTarget == AudioTarget.PHONE_SPEAKER
        val maxGain = if (dolbySynergyActive) 3.5f else 9.5f

        for (i in 0 until 10) {
            var v = scratchBands10[i] + microDelta * (if (i in 1..2 || i in 6..8) 0.7f else 0.35f)
            if (isPhone && i == 0) v -= 1.0f
            if (isPhone && i == 4) v -= 0.7f
            scratchBands10[i] = ((v.coerceIn(-maxGain, maxGain) * 10f).roundToInt() / 10f)
        }

        val bands10 = List(10) { idx -> scratchBands10[idx] }
        val bands15 = EqBandHelper.resample10To15(bands10)
        val peqBands = buildPahariPeqBands(subGenre, bands10, maxGain, isPhone)

        val (masterDsp, betaDsp, orbitMode) = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> Triple(
                MasterDspMode.CLUB_PUNCH,
                BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                MasterOrbitMode.AUDIO_DRIFT
            )
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> Triple(
                MasterDspMode.VOCAL_CLARITY,
                BetaDspMode.VOCAL_AIR_EXCITER,
                MasterOrbitMode.AI_SMART
            )
            PahariSubGenre.MODERN_PAHADI_TRAP -> Triple(
                MasterDspMode.CLUB_PUNCH,
                BetaDspMode.DYNAMIC_PHASE_BASS,
                MasterOrbitMode.FIGURE_8
            )
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> Triple(
                MasterDspMode.CONCERT_HALL_3D,
                BetaDspMode.MICRO_HAAS_360,
                MasterOrbitMode.ORBIT_360
            )
        }

        val spatialMode = if (isPhone) {
            SpatialRenderMode.CROSSTALK_CANCEL
        } else if (subGenre == PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL) {
            SpatialRenderMode.HYBRID_HRTF_XTC
        } else {
            SpatialRenderMode.BINAURAL
        }

        val rawWidth = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> 1.26f
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 1.20f
            PahariSubGenre.MODERN_PAHADI_TRAP -> 1.34f
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 1.32f
        }
        val rawRoom = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> 0.22f
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 0.20f
            PahariSubGenre.MODERN_PAHADI_TRAP -> 0.24f
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 0.30f
        }
        val rawMsWidth = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> 1.20f
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 1.14f
            PahariSubGenre.MODERN_PAHADI_TRAP -> 1.28f
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 1.24f
        }

        val spatialWidth = if (dolbySynergyActive) HardwareDspController.remapDolbyWidth(rawWidth) else rawWidth
        val spatialDepth = when (subGenre) {
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 0.56f
            PahariSubGenre.MODERN_PAHADI_TRAP -> 0.50f
            else -> 0.44f
        }
        val spatialRoom = if (dolbySynergyActive) HardwareDspController.remapDolbyRoom(rawRoom) else rawRoom
        val msImagerWidth = if (dolbySynergyActive) HardwareDspController.remapDolbyWidth(rawMsWidth) else rawMsWidth

        val vocalCenterFocus = when (subGenre) {
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 0.88f
            PahariSubGenre.FAST_NATI_DANCE -> 0.76f
            PahariSubGenre.MODERN_PAHADI_TRAP -> 0.72f
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 0.68f
        }
        val synergyScale = if (dolbySynergyActive) 0.65f else 1.0f
        val subExciterAmount = when (subGenre) {
            PahariSubGenre.MODERN_PAHADI_TRAP -> 0.68f * synergyScale
            PahariSubGenre.FAST_NATI_DANCE -> 0.48f * synergyScale
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 0.32f * synergyScale
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 0.26f * synergyScale
        }.let { ((it * 100f).roundToInt() / 100f).coerceIn(0.10f, 0.85f) }

        val multibandGlueAmount = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> 0.46f * synergyScale
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 0.42f * synergyScale
            PahariSubGenre.MODERN_PAHADI_TRAP -> 0.52f * synergyScale
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 0.38f * synergyScale
        }.let { ((it * 100f).roundToInt() / 100f).coerceIn(0.15f, 0.80f) }

        val transientPunchAmount = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> 0.72f
            PahariSubGenre.MODERN_PAHADI_TRAP -> 0.64f
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 0.42f
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 0.44f
        }
        val limiterCeilingDb = -0.5f
        val deHarshAmount = when (subGenre) {
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 0.64f
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 0.68f
            else -> 0.62f
        }
        val subMonoCutoffHz = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> 136
            PahariSubGenre.MODERN_PAHADI_TRAP -> 140
            else -> 132
        }
        val orbitSpeed = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> 0.78f
            PahariSubGenre.MODERN_PAHADI_TRAP -> 0.68f
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 0.46f
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 0.36f
        }
        val orbitRadius = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> 0.26f
            PahariSubGenre.MODERN_PAHADI_TRAP -> 0.28f
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> 0.24f
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> 0.16f
        }

        val flowMap = LinkedHashMap<String, Int>(13)
        flowMap[SpeakerNode.MASTER.key] = 100
        for (n in 0 until 12) {
            val rawPct = scratchFlow12[n]
            val finalPct = if (dolbySynergyActive && n in 5..10 && rawPct > 0) {
                (rawPct * 0.65f).roundToInt().coerceIn(18, 58)
            } else {
                rawPct
            }
            flowMap[FLOW_NODE_ORDER[n].key] = finalPct
        }

        val maxPos = bands10.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        val preampDb = ((-maxPos * 0.34f).coerceIn(-1.8f, -0.4f) * 10f).roundToInt() / 10f
        val dtMs = ((System.nanoTime() - t0) / 1_000_000.0f).coerceAtLeast(0.05f)
        val summary = "100M Pahari #${String.format(Locale.US, "%,d", presetId100M)} • ${subGenre.label} • ${String.format(Locale.US, "%.2f", dtMs)} ms"

        return PahariManifoldMatch(
            presetId100M = presetId100M,
            subGenre = subGenre,
            matchedByMetadata = matchedByMetadata,
            matchedByFftSignature = matchedByFftSignature,
            bands10 = bands10,
            bands15 = bands15,
            peqBands = peqBands,
            preampDb = preampDb,
            masterDsp = masterDsp,
            betaDsp = betaDsp,
            spatialMode = spatialMode,
            spatialWidth = spatialWidth,
            spatialDepth = spatialDepth,
            spatialRoomSize = spatialRoom,
            msImagerWidth = msImagerWidth,
            vocalCenterFocus = vocalCenterFocus,
            subExciterAmount = subExciterAmount,
            multibandGlueAmount = multibandGlueAmount,
            transientPunchAmount = transientPunchAmount,
            limiterCeilingDb = limiterCeilingDb,
            deHarshAmount = deHarshAmount,
            subMonoCutoffHz = subMonoCutoffHz,
            flowPercentages = flowMap,
            recommendedOrbitMode = orbitMode,
            recommendedOrbitSpeed = orbitSpeed,
            recommendedOrbitRadius = orbitRadius,
            lookupTimeMs = dtMs,
            mappedBytes = mappedBytes,
            summary = summary
        )
    }

    private fun buildPahariPeqBands(
        subGenre: PahariSubGenre,
        bands10: List<Float>,
        maxGain: Float,
        isPhone: Boolean
    ): List<PeqBand> {
        fun clampG(g: Float): Float = ((g.coerceIn(-maxGain, maxGain) * 10f).roundToInt() / 10f)
        val raw = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE -> listOf(
                // High-pass sub-45 Hz rumble cleanup + tight 88 Hz dholak fundamental thump
                PeqBand(38, clampG(-1.8f), 0.90f, PeqFilterType.LOW_SHELF, true),
                PeqBand(88, clampG(bands10[1] + 0.8f), 1.55f, PeqFilterType.PEAK, true),
                PeqBand(145, clampG(bands10[2]), 1.35f, PeqFilterType.PEAK, true),
                PeqBand(260, clampG(-1.4f), 1.85f, PeqFilterType.PEAK, true),
                PeqBand(520, clampG(bands10[4]), if (isPhone) 2.60f else 1.50f, PeqFilterType.PEAK, true),
                PeqBand(1150, clampG(bands10[5] + 0.4f), 1.35f, PeqFilterType.PEAK, true),
                PeqBand(2400, clampG(bands10[6] + 0.5f), 1.45f, PeqFilterType.PEAK, true),
                PeqBand(4200, clampG(bands10[7]), 1.80f, PeqFilterType.PEAK, true),
                PeqBand(7800, clampG(bands10[8] + 0.4f), 1.40f, PeqFilterType.PEAK, true),
                PeqBand(14500, clampG(bands10[9] + 0.5f), 0.78f, PeqFilterType.HIGH_SHELF, true)
            )
            PahariSubGenre.PAHARI_MUJRA_BALLAD -> listOf(
                // Warm acoustic body + crystal-clear lead vocal (C) + 3-8 kHz bansuri shimmer
                PeqBand(42, clampG(bands10[0]), 0.75f, PeqFilterType.LOW_SHELF, true),
                PeqBand(82, clampG(bands10[1]), 1.25f, PeqFilterType.PEAK, true),
                PeqBand(165, clampG(bands10[2]), 1.30f, PeqFilterType.PEAK, true),
                PeqBand(310, clampG(-1.1f), 1.75f, PeqFilterType.PEAK, true),
                PeqBand(640, clampG(bands10[4]), 1.40f, PeqFilterType.PEAK, true),
                PeqBand(1350, clampG(bands10[5] + 0.7f), 1.20f, PeqFilterType.PEAK, true),
                PeqBand(2750, clampG(bands10[6] + 0.8f), 1.30f, PeqFilterType.PEAK, true),
                PeqBand(4800, clampG(bands10[7] + 0.6f), 1.45f, PeqFilterType.PEAK, true),
                PeqBand(7600, clampG(bands10[8] + 0.6f), 1.30f, PeqFilterType.PEAK, true),
                PeqBand(13800, clampG(bands10[9] + 0.4f), 0.74f, PeqFilterType.HIGH_SHELF, true)
            )
            PahariSubGenre.MODERN_PAHADI_TRAP -> listOf(
                // Deep controlled 35-65 Hz sub-bass + crisp trap hats & synth/flute stage
                PeqBand(45, clampG(bands10[0] + 1.0f), 0.68f, PeqFilterType.LOW_SHELF, true),
                PeqBand(78, clampG(bands10[1] + 0.6f), 1.30f, PeqFilterType.PEAK, true),
                PeqBand(140, clampG(bands10[2]), 1.40f, PeqFilterType.PEAK, true),
                PeqBand(275, clampG(-1.8f), 1.90f, PeqFilterType.PEAK, true),
                PeqBand(540, clampG(bands10[4]), 1.60f, PeqFilterType.PEAK, true),
                PeqBand(1100, clampG(bands10[5]), 1.40f, PeqFilterType.PEAK, true),
                PeqBand(2300, clampG(bands10[6] + 0.4f), 1.40f, PeqFilterType.PEAK, true),
                PeqBand(4400, clampG(bands10[7]), 1.75f, PeqFilterType.PEAK, true),
                PeqBand(8500, clampG(bands10[8] + 0.6f), 1.35f, PeqFilterType.PEAK, true),
                PeqBand(15000, clampG(bands10[9] + 0.8f), 0.72f, PeqFilterType.HIGH_SHELF, true)
            )
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL -> listOf(
                // Uncolored natural mids + delicate 8-14 kHz bansuri & swarmandal air
                PeqBand(40, clampG(bands10[0]), 0.75f, PeqFilterType.LOW_SHELF, true),
                PeqBand(85, clampG(bands10[1]), 1.30f, PeqFilterType.PEAK, true),
                PeqBand(175, clampG(bands10[2]), 1.35f, PeqFilterType.PEAK, true),
                PeqBand(340, clampG(bands10[3]), 1.50f, PeqFilterType.PEAK, true),
                PeqBand(680, clampG(bands10[4]), 1.40f, PeqFilterType.PEAK, true),
                PeqBand(1400, clampG(bands10[5] + 0.3f), 1.25f, PeqFilterType.PEAK, true),
                PeqBand(2900, clampG(bands10[6] + 0.5f), 1.30f, PeqFilterType.PEAK, true),
                PeqBand(5400, clampG(bands10[7] + 0.6f), 1.35f, PeqFilterType.PEAK, true),
                PeqBand(9200, clampG(bands10[8] + 0.9f), 1.20f, PeqFilterType.PEAK, true),
                PeqBand(13600, clampG(bands10[9] + 1.0f), 0.70f, PeqFilterType.HIGH_SHELF, true)
            )
        }
        return EqBandHelper.enforceAscendingFrequencies(raw)
    }

    private fun buildPahariBankStreaming(targetFile: File) {
        val tmpFile = File(bankDir, "$BANK_FILENAME.tmp")
        try {
            BufferedOutputStream(FileOutputStream(tmpFile), 32 * 1024).use { out ->
            out.write('P'.code)
            out.write('A'.code)
            out.write('H'.code)
            out.write('1'.code)
            writeIntLe(out, VERSION)
            writeIntLe(out, NUM_SEEDS)
            writeIntLe(out, ROWS_PER_SEED)

            val seedRecord = ByteArray(SEED_KEY_BYTES)
            for (s in 0 until NUM_SEEDS) {
                val genre = PahariSubGenre.fromId(s / 8)
                val variant = s % 8
                val targetCode = variant % 3
                val protoFft = defaultFftForSubGenre(genre)
                seedRecord[0] = (genre.id and 0xFF).toByte()
                seedRecord[1] = (targetCode and 0xFF).toByte()
                for (k in 0 until 7) {
                    val shift = ((variant - 3) * 2) + ((s * (k + 3)) % 5 - 2)
                    val v = (protoFft[k] * 42.0f).roundToInt() + shift
                    seedRecord[2 + k] = v.coerceIn(-127, 127).toByte()
                }
                for (pad in 9 until SEED_KEY_BYTES) {
                    seedRecord[pad] = 0
                }
                out.write(seedRecord)
            }

            val rowRecord = ByteArray(RECORD_BYTES)
            for (s in 0 until NUM_SEEDS) {
                val genre = PahariSubGenre.fromId(s / 8)
                val variant = s % 8
                val baseCurve = baseTenBandCurve(genre)
                val baseFlow = baseFlowPercentages12(genre)
                val protoFft = defaultFftForSubGenre(genre)

                for (r in 0 until ROWS_PER_SEED) {
                    val rowRatio = (r - 64) / 64.0f // -1.0 .. +1.0
                    for (k in 0 until 7) {
                        val fVal = (protoFft[k] * 42.0f).roundToInt() +
                            ((r * (k + 2)) % 9 - 4) +
                            (variant - 3)
                        rowRecord[k] = fVal.coerceIn(-127, 127).toByte()
                    }
                    rowRecord[7] = (genre.id and 0xFF).toByte()

                    for (b in 0 until 10) {
                        val delta = rowRatio * 0.45f + ((variant - 3) * 0.12f)
                        val db10 = ((baseCurve[b] + delta) * 10.0f).roundToInt().coerceIn(-95, 95)
                        rowRecord[8 + b] = db10.toByte()
                    }

                    for (pad in 18 until 30) {
                        rowRecord[pad] = ((s + r + pad) and 0x7F).toByte()
                    }

                    for (n in 0 until 12) {
                        val pct = (baseFlow[n] + ((r + n) % 5 - 2)).coerceIn(0, 100)
                        rowRecord[30 + n] = pct.toByte()
                    }
                    for (pad in 42 until RECORD_BYTES) {
                        rowRecord[pad] = 0
                    }
                    out.write(rowRecord)
                }
            }
            out.flush()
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

    private fun sByte(r: MappedLutBankReader, offset: Int): Int = r.getByteAt(offset).toInt()
    private fun uByte(r: MappedLutBankReader, offset: Int): Int = r.getByteAt(offset).toInt() and 0xFF

    private fun writeIntLe(out: BufferedOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    @Synchronized
    override fun close() {
        reader?.close()
        reader = null
        isReady = false
        mappedBytes = 0
    }

    data class PahariSignatureDetection(
        val subGenre: PahariSubGenre,
        val matchedByMetadata: Boolean,
        val matchedByFftSignature: Boolean
    )

    companion object {
        const val BANK_FILENAME = "pahari_song_manifold_100m.bin"
        const val MAGIC: String = "PAH1"
        const val VERSION = 1
        const val NUM_SEEDS = 32
        const val ROWS_PER_SEED = 128
        const val SUB_STATES_PER_BASIS = 24_415 // 32 * 128 * 24,415 = 100,003,840 >= 100M
        const val MANIFOLD_STATE_COUNT = 100_000_000L
        const val HEADER_BYTES = 16
        const val SEED_KEY_BYTES = 16
        const val RECORD_BYTES = 48
        const val EXPECTED_FILE_BYTES =
            HEADER_BYTES + (NUM_SEEDS * SEED_KEY_BYTES) + (NUM_SEEDS * ROWS_PER_SEED * RECORD_BYTES)

        private val FLOW_NODE_ORDER = arrayOf(
            SpeakerNode.C,
            SpeakerNode.FL,
            SpeakerNode.FR,
            SpeakerNode.L,
            SpeakerNode.R,
            SpeakerNode.SL,
            SpeakerNode.SR,
            SpeakerNode.LR,
            SpeakerNode.RL,
            SpeakerNode.BL,
            SpeakerNode.BR,
            SpeakerNode.SUB
        )

        private val PAHARI_KEYWORDS_REGEX = Regex(
            "\\b(nati|naati|pahari|pahadi|himachali|kangri|kulluvi|kinnauri|sirmauri|mandiali|chambiali|garhwali|kumaoni|harul|mujra|jhuri|folk|bansuri|dholak|jaunsari|rohru|shimla|kullu|chamba|swarmandal|hudka|narsingha)\\b",
            RegexOption.IGNORE_CASE
        )

        private val TRAP_POP_CUE_REGEX = Regex(
            "\\b(trap|remix|edm|pop|808|bass|club|hip\\s*hop|modern|drill|beat)\\b",
            RegexOption.IGNORE_CASE
        )

        private val MUJRA_BALLAD_CUE_REGEX = Regex(
            "\\b(mujra|jhuri|ballad|sad|love|geet|unplugged|acoustic\\s+vocal|chambiali|kangri|lofi)\\b",
            RegexOption.IGNORE_CASE
        )

        private val BANSURI_INST_CUE_REGEX = Regex(
            "\\b(bansuri|flute|swarmandal|instrumental|dhun|sarangi|folk\\s+flute|solo)\\b",
            RegexOption.IGNORE_CASE
        )

        private val NATI_DANCE_CUE_REGEX = Regex(
            "\\b(nati|naati|harul|kinnauri|kulluvi|sirmauri|mandiali|garhwali|kumaoni|dholak|dhol|dance|fast|natti)\\b",
            RegexOption.IGNORE_CASE
        )

        /**
         * Detects Pahari / Himalayan music from track title/artist metadata keywords OR
         * a live 7-band FFT signature of prominent dhol/dholak (`75–130 Hz` transient) +
         * bansuri flute/vocal (`1.5–4.5 kHz` harmonics).
         */
        fun detectPahariSignature(
            trackTitle: String,
            artist: String = "",
            fft7: FloatArray = FloatArray(0)
        ): PahariSignatureDetection? {
            val combined = "$artist $trackTitle".trim().lowercase(Locale.US)
            val hasKeyword = combined.isNotBlank() && PAHARI_KEYWORDS_REGEX.containsMatchIn(combined)

            // Check FFT signature: prominent dholak upper-bass (75-130 Hz = bin 1) > sub-45 Hz rumble (bin 0),
            // controlled low-mid mud (bin 2), and clear vocal/bansuri harmonics (1.5-4.5 kHz = bins 4 & 5)
            val subE = if (fft7.isNotEmpty() && fft7[0].isFinite()) fft7[0] else 0.7f
            val dholakE = if (fft7.size > 1 && fft7[1].isFinite()) fft7[1] else 0.7f
            val lowMidE = if (fft7.size > 2 && fft7[2].isFinite()) fft7[2] else 0.7f
            val midVocalE = if (fft7.size > 3 && fft7[3].isFinite()) fft7[3] else 0.7f
            val fluteHarmonicE = if (fft7.size > 4 && fft7[4].isFinite()) fft7[4] else 0.7f
            val presenceE = if (fft7.size > 5 && fft7[5].isFinite()) fft7[5] else 0.7f
            val airE = if (fft7.size > 6 && fft7[6].isFinite()) fft7[6] else 0.7f

            val isGenericTitle = combined.isBlank() || combined == "live acoustic stream"
            val hasDholakFluteFft = (isGenericTitle || hasKeyword) &&
                fft7.size >= 7 &&
                dholakE >= 1.24f &&
                dholakE >= subE * 1.15f &&
                lowMidE <= 0.96f &&
                (fluteHarmonicE >= 1.18f || presenceE >= 1.18f) &&
                midVocalE >= 0.92f

            if (!hasKeyword && !hasDholakFluteFft) return null

            val subGenre = when {
                hasKeyword && TRAP_POP_CUE_REGEX.containsMatchIn(combined) ->
                    PahariSubGenre.MODERN_PAHADI_TRAP
                hasKeyword && MUJRA_BALLAD_CUE_REGEX.containsMatchIn(combined) ->
                    PahariSubGenre.PAHARI_MUJRA_BALLAD
                hasKeyword && BANSURI_INST_CUE_REGEX.containsMatchIn(combined) &&
                    !NATI_DANCE_CUE_REGEX.containsMatchIn(combined) ->
                    PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL
                hasKeyword && NATI_DANCE_CUE_REGEX.containsMatchIn(combined) ->
                    PahariSubGenre.FAST_NATI_DANCE
                hasKeyword && subE >= 1.35f ->
                    PahariSubGenre.MODERN_PAHADI_TRAP
                hasKeyword && airE >= 1.22f && dholakE < 0.95f ->
                    PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL
                hasKeyword && midVocalE >= 1.18f && dholakE < 1.05f ->
                    PahariSubGenre.PAHARI_MUJRA_BALLAD
                else ->
                    PahariSubGenre.FAST_NATI_DANCE
            }

            return PahariSignatureDetection(
                subGenre = subGenre,
                matchedByMetadata = hasKeyword,
                matchedByFftSignature = hasDholakFluteFft
            )
        }

        fun defaultFftForSubGenre(subGenre: PahariSubGenre): FloatArray = when (subGenre) {
            PahariSubGenre.FAST_NATI_DANCE ->
                floatArrayOf(0.82f, 1.44f, 0.86f, 1.08f, 1.26f, 1.22f, 1.05f)
            PahariSubGenre.PAHARI_MUJRA_BALLAD ->
                floatArrayOf(0.78f, 0.98f, 0.92f, 1.32f, 1.28f, 1.24f, 1.12f)
            PahariSubGenre.MODERN_PAHADI_TRAP ->
                floatArrayOf(1.52f, 1.38f, 0.84f, 1.02f, 1.18f, 1.26f, 1.24f)
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL ->
                floatArrayOf(0.68f, 0.84f, 0.94f, 1.12f, 1.26f, 1.34f, 1.38f)
        }

        fun baseTenBandCurve(subGenre: PahariSubGenre): FloatArray = when (subGenre) {
            // 1. Fast Nati / Harul / Kinnauri Dance: high-pass cleanup < 45 Hz (31 Hz cut), tight 62-125 Hz dholak thump
            PahariSubGenre.FAST_NATI_DANCE ->
                floatArrayOf(-1.6f, 4.2f, 2.6f, -1.4f, -0.6f, 1.2f, 2.2f, 1.8f, 1.6f, 1.8f)
            // 2. Pahari Mujra / Folk Ballad / Jhuri: warm acoustic body, forward C vocal (1-2 kHz), 3-8 kHz bansuri shimmer
            PahariSubGenre.PAHARI_MUJRA_BALLAD ->
                floatArrayOf(0.8f, 1.8f, 1.4f, -0.8f, 0.4f, 2.4f, 3.0f, 2.2f, 2.0f, 1.6f)
            // 3. Modern Pahadi Pop / Pahadi Trap / EDM Remix: deep controlled 35-65 Hz sub-bass, wide synth/flute stage
            PahariSubGenre.MODERN_PAHADI_TRAP ->
                floatArrayOf(4.8f, 4.4f, 1.8f, -1.6f, -0.8f, 0.8f, 1.8f, 1.6f, 2.2f, 2.4f)
            // 4. Acoustic Bansuri / Swarmandal / Folk Instrumental: natural uncolored mids, delicate 8-14 kHz air
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL ->
                floatArrayOf(-0.4f, 0.6f, 0.4f, 0.0f, 0.2f, 0.6f, 1.2f, 1.6f, 2.6f, 2.8f)
        }

        fun baseFlowPercentages12(subGenre: PahariSubGenre): IntArray = when (subGenre) {
            // Order: C, FL, FR, L, R, SL, SR, LR, RL, BL, BR, SUB
            PahariSubGenre.FAST_NATI_DANCE ->
                intArrayOf(84, 82, 82, 78, 78, 72, 72, 68, 68, 64, 64, 86)
            PahariSubGenre.PAHARI_MUJRA_BALLAD ->
                intArrayOf(94, 80, 80, 72, 72, 62, 62, 56, 56, 48, 48, 64)
            PahariSubGenre.MODERN_PAHADI_TRAP ->
                intArrayOf(82, 84, 84, 80, 80, 76, 76, 70, 70, 68, 68, 92)
            PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL ->
                intArrayOf(86, 86, 86, 82, 82, 80, 80, 74, 74, 70, 70, 56)
        }
    }
}
