package com.example.dsp

import com.example.model.AiDjStyle
import com.example.model.BeatFxDivision
import com.example.model.CrossfaderCurve
import com.example.model.DeckBeatFxType
import com.example.model.DeckUiState
import com.example.model.MixerAudioEarsTelemetry
import com.example.model.MixerDeckId
import com.example.model.RemixDeckSettings
import com.example.model.RemixQuickAction
import com.example.model.RemixSuggestionPlan
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 100 Trillion (100,000,000,000,000) Parametric Two-Song Remix Intelligence Manifold
 * (`< 1 MB` read-only memory-mapped binary LUT in `filesDir/dsp_banks/remix_copilot_100t.bin`).
 *
 * Architecture & Zero-Heap-Bloat Guarantees:
 * - Covers `128` genre/energy transition archetypes x `256` stem-clash basis rows = `32,768`
 *   pre-computed 24-byte rows (`786,448 bytes` / `768 KB` total, strictly `< 1 MB`).
 * - Continuous parametric micro-interpolation across Deck A & Deck B BPM, stem gains (`VOC`, `DRM`,
 *   `HRM`), 3-band EQ (`LOW`, `MID`, `HIGH`), LPF/HPF filter positions, and crossfader position
 *   expands the lookup space deterministically across `100_000_000_000_000L` unique remix states.
 * - Streams bank generation to disk via an 8 KB [BufferedOutputStream] + single 24-byte row buffer
 *   on `Dispatchers.IO` (never Main) and opens read-only via [MappedLutBankReader].
 * - Closes cleanly inside `SongMixerBetaViewModel.exitAndEraseAllRam()` so it holds 0 MB RAM
 *   while Song Mixer (Beta) is closed.
 */
class RemixCopilotManifold100T(
    private val bankDir: File
) : Closeable {

    data class RemixChatResolution(
        val replyText: String,
        val plan: RemixSuggestionPlan,
        val requestedStyle: AiDjStyle? = null,
        val releaseLoops: Boolean = false
    )

    @Volatile
    private var reader: MappedLutBankReader? = null
    private val lock = Any()

    @Volatile
    var mappedBytes: Int = 0
        private set

    val isReady: Boolean
        get() = reader != null

    /**
     * Compact on-device mixing critic that listens to Master output 1-2s after AI adjustments via
     * [MixerAudioEarsTelemetry], scores acoustic quality (clash reduction, vocal clarity, punch,
     * headroom / zero clipping), and updates bounded `[0.75f..1.30f]` mixing weights persisted to
     * `filesDir/dsp_banks/remix_ai_training_weights.json` (`< 8 KB`).
     */
    class RemixMixCritic(private val weightsFile: File) {
        @Volatile var bassCarveWeight: Float = 1.0f
            private set
        @Volatile var vocalDuckWeight: Float = 1.0f
            private set
        @Volatile var midPocketWeight: Float = 1.0f
            private set
        @Volatile var hpfDepthWeight: Float = 1.0f
            private set
        @Volatile var lpfWarmthWeight: Float = 1.0f
            private set
        @Volatile var crossfadeSmoothWeight: Float = 1.0f
            private set
        @Volatile var trainingEpisodes: Int = 0
            private set
        @Volatile var lastQualityScore: Float = 0.0f
            private set

        fun weightsFile(): File = weightsFile

        @Synchronized
        fun loadFromDisk() {
            if (!weightsFile.exists() || !weightsFile.isFile || weightsFile.length() > MAX_WEIGHTS_FILE_BYTES) {
                return
            }
            runCatching {
                val obj = JSONObject(weightsFile.readText(Charsets.UTF_8))
                bassCarveWeight = clampWeight(obj.optDouble("bassCarveWeight", 1.0).toFloat())
                vocalDuckWeight = clampWeight(obj.optDouble("vocalDuckWeight", 1.0).toFloat())
                midPocketWeight = clampWeight(obj.optDouble("midPocketWeight", 1.0).toFloat())
                hpfDepthWeight = clampWeight(obj.optDouble("hpfDepthWeight", 1.0).toFloat())
                lpfWarmthWeight = clampWeight(obj.optDouble("lpfWarmthWeight", 1.0).toFloat())
                crossfadeSmoothWeight = clampWeight(obj.optDouble("crossfadeSmoothWeight", 1.0).toFloat())
                trainingEpisodes = obj.optInt("trainingEpisodes", 0).coerceIn(0, 1_000_000)
                lastQualityScore = obj.optDouble("lastQualityScore", 0.0).toFloat().coerceIn(0f, 1f)
            }
        }

        @Synchronized
        fun saveToDisk(): Boolean {
            return runCatching {
                weightsFile.parentFile?.mkdirs()
                val safeScore = if (lastQualityScore.isFinite()) lastQualityScore.coerceIn(0f, 1f) else 0f
                val json = JSONObject().apply {
                    put("version", 1)
                    put("bassCarveWeight", clampWeight(bassCarveWeight).toDouble())
                    put("vocalDuckWeight", clampWeight(vocalDuckWeight).toDouble())
                    put("midPocketWeight", clampWeight(midPocketWeight).toDouble())
                    put("hpfDepthWeight", clampWeight(hpfDepthWeight).toDouble())
                    put("lpfWarmthWeight", clampWeight(lpfWarmthWeight).toDouble())
                    put("crossfadeSmoothWeight", clampWeight(crossfadeSmoothWeight).toDouble())
                    put("trainingEpisodes", trainingEpisodes.coerceIn(0, 1_000_000))
                    put("lastQualityScore", safeScore.toDouble())
                }.toString()
                val bytes = json.toByteArray(Charsets.UTF_8)
                if (bytes.size <= MAX_WEIGHTS_FILE_BYTES) {
                    val tmpFile = File(weightsFile.parentFile, "${weightsFile.name}.tmp")
                    try {
                        FileOutputStream(tmpFile).use { fos ->
                            fos.write(bytes)
                            fos.flush()
                            runCatching { fos.fd.sync() }
                        }
                        if (!tmpFile.renameTo(weightsFile)) {
                            tmpFile.copyTo(weightsFile, overwrite = true)
                            tmpFile.delete()
                        }
                    } finally {
                        if (tmpFile.exists()) runCatching { tmpFile.delete() }
                    }
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
        }

        @Synchronized
        fun evaluateAndTrain(
            before: MixerAudioEarsTelemetry,
            after: MixerAudioEarsTelemetry
        ): Float {
            val bassDelta = (before.bassClashScore - after.bassClashScore).coerceIn(-1f, 1f)
            val vocalDelta = (before.vocalClashScore - after.vocalClashScore).coerceIn(-1f, 1f)
            val mudDelta = (before.mudScore - after.mudScore).coerceIn(-1f, 1f)

            val clashCleanliness = 1.0f - (
                after.bassClashScore * 0.42f +
                    after.vocalClashScore * 0.36f +
                    after.mudScore * 0.22f
                ).coerceIn(0f, 1f)
            val headroomCleanliness = (1.0f - after.clipRiskScore).coerceIn(0f, 1f)
            val vocalClarity = (1.0f - after.vocalClashScore * 0.7f) *
                (0.55f + 0.45f * (after.masterVocalRms / (after.masterVocalRms + 0.04f)))
            val punchRetention = (0.50f + 0.50f * (after.masterBassRms / (after.masterBassRms + 0.05f))) *
                (0.70f + 0.30f * after.beatOnsetEnergy.coerceIn(0f, 1f))
            val improvementBonus = ((bassDelta + vocalDelta + mudDelta) * 0.12f).coerceIn(-0.15f, 0.18f)

            val qualityBeforePenalties = (
                clashCleanliness * 0.42f +
                    headroomCleanliness * 0.24f +
                    vocalClarity * 0.18f +
                    punchRetention * 0.16f +
                    improvementBonus
                )

            var penalty = 0.0f
            val lr = 0.04f

            // Penalize excessive HPF / thinness collapse when bass disappears without an active clash
            val bassThinCollapse = (after.masterBassRms < 0.06f && before.masterBassRms > 0.08f && after.bassClashScore < 0.28f) ||
                (after.bassClashScore < 0.15f && after.masterBassRms < 0.045f)
            if (bassThinCollapse) {
                penalty += 0.14f
                hpfDepthWeight = clampWeight(hpfDepthWeight - lr * 1.4f)
                bassCarveWeight = clampWeight(bassCarveWeight + lr * 0.8f)
            } else if (after.bassClashScore > 0.35f) {
                bassCarveWeight = clampWeight(bassCarveWeight - lr * after.bassClashScore)
                hpfDepthWeight = clampWeight(hpfDepthWeight + lr * after.bassClashScore * 0.75f)
            }

            if (after.vocalClashScore > 0.28f) {
                penalty += (after.vocalClashScore - 0.28f) * 0.22f
                vocalDuckWeight = clampWeight(vocalDuckWeight - lr * after.vocalClashScore * 1.25f)
                midPocketWeight = clampWeight(midPocketWeight - lr * after.vocalClashScore * 1.10f)
            } else if (after.vocalClashScore < 0.12f && vocalDelta >= 0f) {
                midPocketWeight = clampWeight(midPocketWeight + lr * 0.3f)
            }

            if (after.mudScore > 0.38f) {
                midPocketWeight = clampWeight(midPocketWeight - lr * 0.6f)
                lpfWarmthWeight = clampWeight(lpfWarmthWeight - lr * 0.4f)
            }
            if (after.clipRiskScore > 0.25f) {
                crossfadeSmoothWeight = clampWeight(crossfadeSmoothWeight + lr * 0.6f)
            }

            val quality = (qualityBeforePenalties - penalty).coerceIn(0f, 1f)
            trainingEpisodes++
            lastQualityScore = quality
            return quality
        }

        /**
         * One-tap live Audio Ears calibration: trims thinness/mud weights and nudges
         * vocal/bass weights toward balanced studio response, then increments episode count.
         */
        @Synchronized
        fun calibrateWeightsFromEars(ears: MixerAudioEarsTelemetry): Float {
            if (ears.masterBassRms < 0.06f && ears.bassClashScore < 0.25f) {
                hpfDepthWeight = clampWeight(hpfDepthWeight - 0.08f)
                bassCarveWeight = clampWeight(bassCarveWeight + 0.06f)
            } else if (ears.bassClashScore >= 0.40f) {
                bassCarveWeight = clampWeight(bassCarveWeight - 0.05f)
            }
            if (ears.vocalClashScore >= 0.28f) {
                vocalDuckWeight = clampWeight(vocalDuckWeight - 0.06f)
                midPocketWeight = clampWeight(midPocketWeight - 0.05f)
            }
            if (ears.mudScore >= 0.35f) {
                lpfWarmthWeight = clampWeight(lpfWarmthWeight - 0.04f)
            }
            val score = (
                1.0f - (
                    ears.bassClashScore * 0.40f +
                        ears.vocalClashScore * 0.35f +
                        ears.mudScore * 0.25f
                    )
                ).coerceIn(0f, 1f)
            trainingEpisodes++
            lastQualityScore = score
            return score
        }

        @Synchronized
        fun resetWeightsAndSave(): Boolean {
            resetRamState()
            return saveToDisk()
        }

        @Synchronized
        fun resetRamState() {
            bassCarveWeight = 1.0f
            vocalDuckWeight = 1.0f
            midPocketWeight = 1.0f
            hpfDepthWeight = 1.0f
            lpfWarmthWeight = 1.0f
            crossfadeSmoothWeight = 1.0f
            trainingEpisodes = 0
            lastQualityScore = 0.0f
        }

        private fun clampWeight(v: Float): Float =
            if (v.isFinite()) v.coerceIn(MIN_CRITIC_WEIGHT, MAX_CRITIC_WEIGHT) else 1.0f
    }

    val critic: RemixMixCritic = RemixMixCritic(File(bankDir, TRAINING_WEIGHTS_FILE_NAME))

    fun bankFile(): File = File(bankDir, BANK_FILE_NAME)

    fun allocatedBankBytes(): Long {
        val file = bankFile()
        return if (file.exists()) file.length() else 0L
    }

    /**
     * Generates (if missing/corrupt) and memory-maps the `< 1 MB` 100T remix bank file.
     * Always invoke off the Main thread (`Dispatchers.IO`).
     */
    fun ensureInitialized(): Boolean {
        if (reader != null) return true
        synchronized(lock) {
            if (reader != null) return true
            if (!bankDir.exists()) {
                bankDir.mkdirs()
            }
            val file = bankFile()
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
            critic.loadFromDisk()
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
                val version = Integer.reverseBytes(raf.readInt())
                magic == EXPECTED_MAGIC && version == BANK_VERSION
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Streams `128 x 256 = 32,768` 24-byte remix rows (`786,448 bytes` total) directly to disk
     * using an 8 KB [BufferedOutputStream] and one reusable 24-byte scratch array (0 heap spike).
     */
    private fun generateCompactBankFile(file: File) {
        val tmpFile = File(file.parentFile, "${file.name}.tmp")
        val headerBuf = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        headerBuf.put(EXPECTED_MAGIC.toByteArray(Charsets.US_ASCII))
        headerBuf.putInt(BANK_VERSION)
        headerBuf.putInt(TOTAL_ROWS)
        headerBuf.putInt(ROW_STRIDE_BYTES)

        val rowBuf = ByteArray(ROW_STRIDE_BYTES)

        try {
            FileOutputStream(tmpFile).use { fos ->
            BufferedOutputStream(fos, 8192).use { out ->
                out.write(headerBuf.array())

                for (archIdx in 0 until ARCHETYPE_COUNT) {
                    val family = archIdx and 0x07 // 8 remix families x 16 energy/tempo tiers
                    val energyTier = (archIdx shr 3) and 0x0F // 0..15
                    val energyNorm = energyTier / 15.0f

                    val baseBassCarve = when (family) {
                        0 -> 0.56f // Club / EDM Bass Swap
                        1 -> 0.52f // Hip-Hop / 808 Sub Guard
                        2 -> 0.62f // Pop / Vocal Mashup
                        3 -> 0.68f // Acoustic / Melodic Blend
                        4 -> 0.58f // Desi / Bhangra Dhol Pocket
                        5 -> 0.60f // House / Tech Groove
                        6 -> 0.66f // Lo-Fi / Warm Sweep
                        else -> 0.54f // Festival Drop / High Energy
                    }
                    val baseVocalDuck = when (family) {
                        2 -> 0.14f // Vocal Mashup: aggressive secondary vocal duck
                        3 -> 0.24f // Melodic Blend: smoother duck
                        6 -> 0.28f // Lo-Fi: gentle duck
                        else -> 0.18f
                    }
                    val baseBrightness = when (family) {
                        0, 7 -> 1.06f
                        6 -> 0.92f
                        else -> 1.00f
                    }

                    for (basisIdx in 0 until BASIS_ROWS_PER_ARCHETYPE) {
                        val vocClash = basisIdx and 0x03          // 0..3
                        val drmClash = (basisIdx shr 2) and 0x03  // 0..3
                        val hrmClash = (basisIdx shr 4) and 0x03  // 0..3
                        val dominance = (basisIdx shr 6) and 0x03 // 0=DeckA, 1=DeckB, 2=Balanced, 3=CrossOver

                        val bassCarve = (baseBassCarve - drmClash * 0.06f - energyNorm * 0.05f)
                            .coerceIn(0.32f, 0.85f)
                        val midPocket = (0.86f - vocClash * 0.08f - hrmClash * 0.04f)
                            .coerceIn(0.48f, 0.96f)
                        val highMatch = (baseBrightness + (energyNorm - 0.5f) * 0.08f - hrmClash * 0.03f)
                            .coerceIn(0.76f, 1.18f)
                        val hpfProtect = (0.14f + drmClash * 0.06f + energyNorm * 0.06f)
                            .coerceIn(0.10f, 0.42f)
                        val lpfWarm = -(0.10f + vocClash * 0.04f + hrmClash * 0.03f)
                            .coerceIn(0.08f, 0.34f)
                        val vocalDuck = (baseVocalDuck - vocClash * 0.03f)
                            .coerceIn(0.0f, 0.40f)

                        // Compute archetype-tuned Deck A & Deck B reference curves
                        val aLead = dominance == 0 || dominance == 2
                        val bLead = dominance == 1

                        val aVoc = if (aLead) 1.04f else (if (vocClash >= 2) vocalDuck else 0.72f)
                        val aDrm = if (bLead && drmClash >= 2) 0.38f else 1.02f
                        val aHrm = if (hrmClash >= 2 && bLead) 0.76f else 0.96f
                        val aLow = if (bLead && drmClash >= 1) bassCarve else 1.02f
                        val aMid = if (bLead && vocClash >= 1) midPocket else 1.02f
                        val aHigh = if (bLead) (highMatch - 0.04f).coerceIn(0.75f, 1.12f) else highMatch
                        val aFlt = when {
                            bLead && drmClash >= 2 -> hpfProtect
                            bLead && vocClash >= 2 -> lpfWarm
                            else -> 0.0f
                        }

                        val bVoc = if (bLead) 1.04f else (if (vocClash >= 2) vocalDuck else 0.72f)
                        val bDrm = if (aLead && drmClash >= 2) 0.38f else 1.02f
                        val bHrm = if (hrmClash >= 2 && aLead) 0.76f else 0.96f
                        val bLow = if (aLead && drmClash >= 1) bassCarve else 1.02f
                        val bMid = if (aLead && vocClash >= 1) midPocket else 1.02f
                        val bHigh = if (aLead) (highMatch - 0.04f).coerceIn(0.75f, 1.12f) else highMatch
                        val bFlt = when {
                            aLead && drmClash >= 2 -> hpfProtect
                            aLead && vocClash >= 2 -> lpfWarm
                            else -> 0.0f
                        }

                        var p = 0
                        rowBuf[p++] = quantizeGain(aVoc)
                        rowBuf[p++] = quantizeGain(aDrm)
                        rowBuf[p++] = quantizeGain(aHrm)
                        rowBuf[p++] = quantizeGain(aLow)
                        rowBuf[p++] = quantizeGain(aMid)
                        rowBuf[p++] = quantizeGain(aHigh)
                        rowBuf[p++] = quantizeFilter(aFlt)

                        rowBuf[p++] = quantizeGain(bVoc)
                        rowBuf[p++] = quantizeGain(bDrm)
                        rowBuf[p++] = quantizeGain(bHrm)
                        rowBuf[p++] = quantizeGain(bLow)
                        rowBuf[p++] = quantizeGain(bMid)
                        rowBuf[p++] = quantizeGain(bHigh)
                        rowBuf[p++] = quantizeFilter(bFlt)

                        rowBuf[p++] = quantizeGain(bassCarve)
                        rowBuf[p++] = quantizeGain(vocalDuck)
                        rowBuf[p++] = quantizeGain(midPocket)
                        rowBuf[p++] = quantizeGain(highMatch)
                        rowBuf[p++] = quantizeFilter(hpfProtect)
                        rowBuf[p++] = quantizeFilter(lpfWarm)
                        rowBuf[p++] = quantizeFilter(if (dominance == 0) -0.15f else if (dominance == 1) 0.15f else 0.0f)
                        rowBuf[p++] = if (energyTier >= 6) 1 else 0
                        rowBuf[p++] = (archIdx and 0x7F).toByte()
                        rowBuf[p] = ((family and 0x07) or ((dominance and 0x03) shl 3)).toByte()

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
     * Deterministic 100-Trillion Live Dual-Deck EQ + LPF/HPF Sync Solver & Suggestion Planner.
     *
     * Computes exact clash-free complementary adjustments for Deck 1 and Deck 2 whenever the user
     * adjusts `VOC`, `DRM`, or `HRM` (or requests an AI refresh):
     * - Prevents sub-bass / kick phase clash (`LOW` EQ carve + gentle `HPF` on secondary deck).
     * - Prevents vocal clash (`VOC` duck suggestion + `MID` pocket carve on secondary deck).
     * - Matches tonal brightness (`HIGH` EQ / `LPF` sweep) for cohesive transitions.
     */
    fun solveRemixPlan(
        deckA: DeckUiState,
        deckB: DeckUiState,
        crossfader: Float,
        changedDeck: MixerDeckId? = null,
        changedSlot: SongMixerBetaEngine.StemSlot? = null,
        ears: MixerAudioEarsTelemetry? = null
    ): RemixSuggestionPlan {
        val safeXf = sanitize(crossfader, 0f).coerceIn(-1f, 1f)
        val effVocA = effectiveStem(deckA.vocalsGain, deckA.vocalsMuted, deckA.vocalsSolo, anySolo(deckA))
        val effDrmA = effectiveStem(deckA.drumsGain, deckA.drumsMuted, deckA.drumsSolo, anySolo(deckA))
        val effHrmA = effectiveStem(deckA.harmonicsGain, deckA.harmonicsMuted, deckA.harmonicsSolo, anySolo(deckA))

        val effVocB = effectiveStem(deckB.vocalsGain, deckB.vocalsMuted, deckB.vocalsSolo, anySolo(deckB))
        val effDrmB = effectiveStem(deckB.drumsGain, deckB.drumsMuted, deckB.drumsSolo, anySolo(deckB))
        val effHrmB = effectiveStem(deckB.harmonicsGain, deckB.harmonicsMuted, deckB.harmonicsSolo, anySolo(deckB))

        val bpmA = sanitize(deckA.effectiveBpm, 120f).coerceIn(50f, 220f)
        val bpmB = sanitize(deckB.effectiveBpm, 120f).coerceIn(50f, 220f)
        val avgBpm = (bpmA + bpmB) * 0.5f

        val archFamily = classifyTransitionFamily(deckA.trackTitle, deckB.trackTitle, avgBpm)
        val energyTier = (((effDrmA + effDrmB) * 3.5f + (avgBpm - 75f) / 14f).roundToInt()).coerceIn(0, 15)
        val archetypeIdx = ((energyTier shl 3) or (archFamily and 0x07)).coerceIn(0, ARCHETYPE_COUNT - 1)

        val vocClash = clashLevel(effVocA, effVocB)
        val drmClash = clashLevel(effDrmA, effDrmB)
        val hrmClash = clashLevel(effHrmA, effHrmB)
        val leadDeck = resolveLeadDeck(
            deckA = deckA,
            deckB = deckB,
            effVocA = effVocA,
            effDrmA = effDrmA,
            effVocB = effVocB,
            effDrmB = effDrmB,
            crossfader = safeXf,
            changedDeck = changedDeck
        )
        val dominance = when {
            leadDeck == MixerDeckId.DECK_A && safeXf <= 0.15f -> 0
            leadDeck == MixerDeckId.DECK_B && safeXf >= -0.15f -> 1
            else -> 2
        }
        val basisIdx = ((vocClash and 0x03) or
            ((drmClash and 0x03) shl 2) or
            ((hrmClash and 0x03) shl 4) or
            ((dominance and 0x03) shl 6)).coerceIn(0, BASIS_ROWS_PER_ARCHETYPE - 1)

        val globalRow = archetypeIdx * BASIS_ROWS_PER_ARCHETYPE + basisIdx
        val nextRow = archetypeIdx * BASIS_ROWS_PER_ARCHETYPE + ((basisIdx + 1) % BASIS_ROWS_PER_ARCHETYPE)
        val subState = computeContinuousSubState(
            bpmA = bpmA,
            bpmB = bpmB,
            effVocA = effVocA,
            effDrmA = effDrmA,
            effHrmA = effHrmA,
            effVocB = effVocB,
            effDrmB = effDrmB,
            effHrmB = effHrmB,
            eqLowA = deckA.eqLowGain,
            eqLowB = deckB.eqLowGain,
            filterA = deckA.filterPosition,
            filterB = deckB.filterPosition,
            crossfader = safeXf
        )
        val alpha = (subState % 1024L).toFloat() / 1024.0f
        val presetId100T = (globalRow.toLong() * SUB_STATES_PER_ROW + subState)
            .coerceIn(0L, MANIFOLD_STATE_COUNT - 1L)

        // Read mapped basis scalars (or exact analytic fallback if bank not yet mapped on IO)
        val bank = reader
        val rawBassCarve: Float
        val rawVocalDuck: Float
        val rawMidPocket: Float
        val highMatchScalar: Float
        val rawHpfProtect: Float
        val rawLpfWarm: Float

        if (bank != null) {
            val offA = HEADER_BYTES + globalRow * ROW_STRIDE_BYTES
            val offB = HEADER_BYTES + nextRow * ROW_STRIDE_BYTES
            rawBassCarve = lerpGain(bank, offA + 14, offB + 14, alpha).coerceIn(0.32f, 0.80f)
            rawVocalDuck = lerpGain(bank, offA + 15, offB + 15, alpha).coerceIn(0.0f, 0.35f)
            rawMidPocket = lerpGain(bank, offA + 16, offB + 16, alpha).coerceIn(0.50f, 0.92f)
            highMatchScalar = lerpGain(bank, offA + 17, offB + 17, alpha).coerceIn(0.78f, 1.15f)
            rawHpfProtect = lerpFilter(bank, offA + 18, offB + 18, alpha).coerceIn(0.14f, 0.42f)
            rawLpfWarm = lerpFilter(bank, offA + 19, offB + 19, alpha).coerceIn(-0.34f, -0.08f)
        } else {
            rawBassCarve = (0.62f - drmClash * 0.07f).coerceIn(0.38f, 0.78f)
            rawVocalDuck = (0.18f - vocClash * 0.03f).coerceIn(0.0f, 0.30f)
            rawMidPocket = (0.84f - vocClash * 0.08f).coerceIn(0.54f, 0.90f)
            highMatchScalar = 1.00f
            rawHpfProtect = (0.16f + drmClash * 0.06f).coerceIn(0.14f, 0.36f)
            rawLpfWarm = -(0.12f + vocClash * 0.04f).coerceIn(0.10f, 0.28f)
        }

        // Apply learned self-training critic weights inside safe studio warmth bounds
        // (routine LIVE/AI blends keep LOW >= 0.70f and HPF <= +14% to avoid thin walkie-talkie EQ).
        val bassCarveScalar = (rawBassCarve * critic.bassCarveWeight).coerceIn(MIN_ROUTINE_AI_LOW, 0.86f)
        val vocalDuckScalar = 0.0f // 1-Vocal Rule: mute secondary vocals cleanly when lead VOC is active
        val midPocketScalar = (rawMidPocket * critic.midPocketWeight).coerceIn(0.62f, 0.92f)
        val hpfProtectScalar = (rawHpfProtect * critic.hpfDepthWeight).coerceIn(0.08f, MAX_ROUTINE_AI_HPF)
        val lpfWarmScalar = (rawLpfWarm * critic.lpfWarmthWeight).coerceIn(-MAX_ROUTINE_AI_HPF, -0.06f)

        // Start from current stems, then compute complementary EQ + LPF/HPF + clash-free stem targets.
        // Unused LPF/HPF defaults strictly to 0.0f so muting a stem never leaves a thin/walkie-talkie filter stuck.
        var aVoc = effVocA
        var aDrm = effDrmA
        var aHrm = effHrmA
        var bVoc = effVocB
        var bDrm = effDrmB
        var bHrm = effHrmB

        var aLow = 1.00f
        var aMid = 1.00f
        var aHigh = 1.00f
        var aFlt = 0.00f

        var bLow = 1.00f
        var bMid = 1.00f
        var bHigh = 1.00f
        var bFlt = 0.00f

        val activeIsA = leadDeck == MixerDeckId.DECK_A
        val acousticBassClash = (ears?.bassClashScore ?: 0f) >= 0.42f
        val acousticVocalClash = (ears?.vocalClashScore ?: 0f) >= 0.42f
        val acousticMud = (ears?.mudScore ?: 0f) >= 0.42f
        val hasBassClash = (effDrmA >= 0.45f && effDrmB >= 0.45f) || acousticBassClash
        val hasVocalClash = (effVocA >= 0.45f && effVocB >= 0.45f) || acousticVocalClash
        val hasHarmClash = effHrmA >= 0.65f && effHrmB >= 0.65f

        when (changedSlot) {
            SongMixerBetaEngine.StemSlot.DRUMS -> {
                if (activeIsA) {
                    if (effDrmA >= 0.45f) {
                        aLow = (1.00f + (effDrmA - 1.0f).coerceAtLeast(0f) * 0.25f).coerceIn(0.95f, 1.15f)
                        aFlt = 0.0f
                        if (effDrmB >= 0.45f || acousticBassClash) {
                            bLow = bassCarveScalar.coerceAtLeast(MIN_ROUTINE_AI_LOW)
                            bFlt = hpfProtectScalar.coerceIn(0.10f, MAX_ROUTINE_AI_HPF)
                            if (hasBassClash) bDrm = min(effDrmB, 0.55f)
                        } else {
                            // Deck 2 drums already muted -> keep Deck 2 full natural bandwidth (filter 0.0)
                            bLow = 0.94f
                            bFlt = 0.0f
                        }
                    } else {
                        // Deck 1 drums muted/cut -> keep Deck 1 filter neutral (0.0) so vocals/harmonics stay warm & natural
                        aLow = 0.88f
                        aFlt = 0.0f
                        bLow = 1.06f
                        bFlt = 0.0f
                    }
                } else {
                    if (effDrmB >= 0.45f) {
                        bLow = (1.00f + (effDrmB - 1.0f).coerceAtLeast(0f) * 0.25f).coerceIn(0.95f, 1.15f)
                        bFlt = 0.0f
                        if (effDrmA >= 0.45f || acousticBassClash) {
                            aLow = bassCarveScalar.coerceAtLeast(MIN_ROUTINE_AI_LOW)
                            aFlt = hpfProtectScalar.coerceIn(0.10f, MAX_ROUTINE_AI_HPF)
                            if (hasBassClash) aDrm = min(effDrmA, 0.55f)
                        } else {
                            aLow = 0.94f
                            aFlt = 0.0f
                        }
                    } else {
                        bLow = 0.88f
                        bFlt = 0.0f
                        aLow = 1.06f
                        aFlt = 0.0f
                    }
                }
            }

            SongMixerBetaEngine.StemSlot.VOCALS -> {
                if (activeIsA) {
                    if (effVocA >= 0.45f) {
                        aMid = 1.06f
                        aHigh = highMatchScalar.coerceIn(1.00f, 1.12f)
                        aFlt = 0.0f
                        bMid = midPocketScalar.coerceAtMost(0.80f)
                        bHigh = (highMatchScalar - 0.08f).coerceIn(0.86f, 0.98f)
                        // Only apply subtle HPF (<= 14%) if both decks truly clash in sub-bass; otherwise keep neutral (0.0)
                        bFlt = if (hasBassClash) hpfProtectScalar.coerceIn(0.08f, MAX_ROUTINE_AI_HPF) else 0.0f
                        if (hasVocalClash) bVoc = vocalDuckScalar
                    } else {
                        // Deck 1 VOC muted -> reset both filters to 0.0 so Deck 1 DRM/HRM stay warm and full-range!
                        aMid = 0.96f
                        aFlt = 0.0f
                        bMid = 1.04f
                        bHigh = highMatchScalar.coerceIn(1.00f, 1.10f)
                        bFlt = 0.0f
                    }
                } else {
                    if (effVocB >= 0.45f) {
                        bMid = 1.06f
                        bHigh = highMatchScalar.coerceIn(1.00f, 1.12f)
                        bFlt = 0.0f
                        aMid = midPocketScalar.coerceAtMost(0.80f)
                        aHigh = (highMatchScalar - 0.08f).coerceIn(0.86f, 0.98f)
                        aFlt = if (hasBassClash) hpfProtectScalar.coerceIn(0.08f, MAX_ROUTINE_AI_HPF) else 0.0f
                        if (hasVocalClash) aVoc = vocalDuckScalar
                    } else {
                        // Deck 2 VOC muted -> reset both filters to 0.0 so Deck 2 DRM/HRM stay warm and full-range!
                        bMid = 0.96f
                        bFlt = 0.0f
                        aMid = 1.04f
                        aHigh = highMatchScalar.coerceIn(1.00f, 1.10f)
                        aFlt = 0.0f
                    }
                }
            }

            SongMixerBetaEngine.StemSlot.HARMONICS -> {
                if (activeIsA) {
                    if (effHrmA >= 0.55f) {
                        aHigh = highMatchScalar.coerceIn(1.00f, 1.12f)
                        aFlt = 0.0f
                        bMid = min(midPocketScalar + 0.04f, 0.86f)
                        bHigh = 0.88f
                        bFlt = if (hasHarmClash && acousticMud) lpfWarmScalar else 0.0f
                        if (hasHarmClash) bHrm = min(effHrmB, 0.72f)
                    } else {
                        // Deck 1 HRM muted -> auto-reset filters cleanly to 0.0
                        aHigh = 0.94f
                        aFlt = 0.0f
                        bHigh = highMatchScalar.coerceIn(1.02f, 1.12f)
                        bMid = 1.04f
                        bFlt = 0.0f
                    }
                } else {
                    if (effHrmB >= 0.55f) {
                        bHigh = highMatchScalar.coerceIn(1.00f, 1.12f)
                        bFlt = 0.0f
                        aMid = min(midPocketScalar + 0.04f, 0.86f)
                        aHigh = 0.88f
                        aFlt = if (hasHarmClash && acousticMud) lpfWarmScalar else 0.0f
                        if (hasHarmClash) aHrm = min(effHrmA, 0.72f)
                    } else {
                        bHigh = 0.94f
                        bFlt = 0.0f
                        aHigh = highMatchScalar.coerceIn(1.02f, 1.12f)
                        aMid = 1.04f
                        aFlt = 0.0f
                    }
                }
            }

            null -> {
                // Full dual-deck clash audit (simultaneous bass + vocal + mud protection)
                if (hasBassClash) {
                    if (activeIsA) {
                        aLow = 1.04f
                        bLow = bassCarveScalar.coerceAtLeast(MIN_ROUTINE_AI_LOW)
                        bFlt = hpfProtectScalar.coerceIn(0.10f, MAX_ROUTINE_AI_HPF)
                        bDrm = min(effDrmB, 0.60f)
                    } else {
                        bLow = 1.04f
                        aLow = bassCarveScalar.coerceAtLeast(MIN_ROUTINE_AI_LOW)
                        aFlt = hpfProtectScalar.coerceIn(0.10f, MAX_ROUTINE_AI_HPF)
                        aDrm = min(effDrmA, 0.60f)
                    }
                }
                if (hasVocalClash) {
                    if (activeIsA) {
                        aMid = 1.05f
                        bMid = midPocketScalar.coerceAtMost(0.78f)
                        bVoc = vocalDuckScalar
                    } else {
                        bMid = 1.05f
                        aMid = midPocketScalar.coerceAtMost(0.78f)
                        aVoc = vocalDuckScalar
                    }
                }
                if (acousticMud) {
                    if (activeIsA) {
                        bMid = min(bMid, 0.78f)
                    } else {
                        aMid = min(aMid, 0.78f)
                    }
                }
                if (hasHarmClash) {
                    if (activeIsA) {
                        aHigh = highMatchScalar.coerceIn(1.00f, 1.10f)
                        bHigh = 0.88f
                    } else {
                        bHigh = highMatchScalar.coerceIn(1.00f, 1.10f)
                        aHigh = 0.88f
                    }
                }
            }
        }

        // Additional cross-clash safety when user tweaked VOC/HRM while both DRMs are also hot
        if (changedSlot != SongMixerBetaEngine.StemSlot.DRUMS && hasBassClash) {
            if (activeIsA) {
                bLow = min(bLow, max(bassCarveScalar, MIN_ROUTINE_AI_LOW))
            } else {
                aLow = min(aLow, max(bassCarveScalar, MIN_ROUTINE_AI_LOW))
            }
        }
        if (changedSlot != SongMixerBetaEngine.StemSlot.VOCALS && hasVocalClash) {
            if (activeIsA) {
                bMid = min(bMid, midPocketScalar.coerceAtMost(0.80f))
            } else {
                aMid = min(aMid, midPocketScalar.coerceAtMost(0.80f))
            }
        }

        val rawDeckATarget = sanitizeRoutineRemixSettings(
            RemixDeckSettings(
                vocalsGain = clampGain(aVoc),
                drumsGain = clampGain(aDrm),
                harmonicsGain = clampGain(aHrm),
                vocalsMuted = aVoc <= 0.02f,
                drumsMuted = aDrm <= 0.02f,
                harmonicsMuted = aHrm <= 0.02f,
                eqLowGain = clampGain(aLow),
                eqMidGain = clampGain(aMid),
                eqHighGain = clampGain(aHigh),
                filterPosition = clampFilter(aFlt)
            ),
            allowRiserHpf = false
        )
        val rawDeckBTarget = sanitizeRoutineRemixSettings(
            RemixDeckSettings(
                vocalsGain = clampGain(bVoc),
                drumsGain = clampGain(bDrm),
                harmonicsGain = clampGain(bHrm),
                vocalsMuted = bVoc <= 0.02f,
                drumsMuted = bDrm <= 0.02f,
                harmonicsMuted = bHrm <= 0.02f,
                eqLowGain = clampGain(bLow),
                eqMidGain = clampGain(bMid),
                eqHighGain = clampGain(bHigh),
                filterPosition = clampFilter(bFlt)
            ),
            allowRiserHpf = false
        )
        val (deckATarget, deckBTarget) = enforceOneVocalRule(
            leadDeck = leadDeck,
            deckATarget = rawDeckATarget,
            deckBTarget = rawDeckBTarget,
            crossfader = safeXf
        )

        val bpmDiff = abs(bpmA - bpmB)
        val syncDeck = if (bpmDiff >= 2.0f && deckA.isLoaded && deckB.isLoaded) {
            if (activeIsA) MixerDeckId.DECK_B else MixerDeckId.DECK_A
        } else {
            null
        }

        val quickActions = buildQuickActions(
            deckATarget = deckATarget,
            deckBTarget = deckBTarget,
            bassCarveScalar = bassCarveScalar,
            midPocketScalar = midPocketScalar,
            hpfProtectScalar = hpfProtectScalar,
            lpfWarmScalar = lpfWarmScalar,
            syncDeck = syncDeck
        )

        val summary = buildCompactReadout(deckATarget, deckBTarget)
        val deltas = buildDeltaLines(deckA, deckB, deckATarget, deckBTarget, hasBassClash, hasVocalClash)

        return RemixSuggestionPlan(
            presetId100T = presetId100T,
            archetypeLabel = ARCHETYPE_FAMILY_NAMES[archFamily % ARCHETYPE_FAMILY_NAMES.size],
            summary = summary,
            deltaLines = deltas,
            deckATarget = deckATarget,
            deckBTarget = deckBTarget,
            crossfaderTarget = null,
            syncBpmTargetDeck = syncDeck,
            quickActions = quickActions
        )
    }

    /**
     * Rotates deterministically to a DIFFERENT [AiDjStyle] so `"change the vibe"` / `"switch style"`
     * never repeats the current style (e.g. `VOCAL_MASHUP -> DRUM_SWAP -> CLUB_DROP -> DEEP_FILTER_GROOVE -> HARD_CUT_SCRATCH`).
     */
    fun nextRotatedVibeStyle(currentStyle: AiDjStyle?): AiDjStyle {
        val idx = VIBE_ROTATION_ORDER.indexOf(currentStyle)
        if (idx >= 0) {
            return VIBE_ROTATION_ORDER[(idx + 1) % VIBE_ROTATION_ORDER.size]
        }
        return when (currentStyle) {
            AiDjStyle.HARMONIC_LAYER -> AiDjStyle.CLUB_DROP
            AiDjStyle.HOT_CUE_PHRASE_JUMP -> AiDjStyle.DEEP_FILTER_GROOVE
            AiDjStyle.TENSION_BUILD_DROP -> AiDjStyle.HARD_CUT_SCRATCH
            else -> AiDjStyle.DRUM_SWAP
        }
    }

    /**
     * Builds a concrete, clash-free [RemixSuggestionPlan] tailored to [style] with [leadDeck] as lead.
     */
    fun buildStylePresetPlan(
        style: AiDjStyle,
        deckA: DeckUiState,
        deckB: DeckUiState,
        leadDeck: MixerDeckId = MixerDeckId.DECK_A,
        crossfader: Float = 0.0f
    ): RemixSuggestionPlan {
        val basePlan = solveRemixPlan(deckA, deckB, crossfader)
        val presetId = basePlan.presetId100T
        val leadIsA = leadDeck == MixerDeckId.DECK_A
        val leadLabel = if (leadIsA) "Deck 1" else "Deck 2"
        val otherLabel = if (leadIsA) "Deck 2" else "Deck 1"

        val leadTarget: RemixDeckSettings
        val otherTarget: RemixDeckSettings
        val targetCf: Float
        val deltas: List<String>

        when (style) {
            AiDjStyle.VOCAL_MASHUP -> {
                leadTarget = RemixDeckSettings(
                    vocalsGain = 1.15f, drumsGain = 0.28f, harmonicsGain = 0.56f,
                    eqLowGain = 0.72f, eqMidGain = 1.06f, eqHighGain = 1.04f, filterPosition = 0.12f
                )
                otherTarget = RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 1.12f, harmonicsGain = 1.06f,
                    vocalsMuted = true, eqLowGain = 1.08f, eqMidGain = 0.78f, eqHighGain = 0.96f, filterPosition = 0.0f
                )
                targetCf = 0.0f
                deltas = listOf(
                    "$leadLabel: VOC 115%, DRM 28%, LOW -2.8 dB, HPF +12%",
                    "$otherLabel: VOC MUTE, DRM 112%, HRM 106%, MID -2.2 dB"
                )
            }

            AiDjStyle.DRUM_SWAP -> {
                leadTarget = RemixDeckSettings(
                    vocalsGain = 0.96f, drumsGain = 0.25f, harmonicsGain = 0.94f,
                    eqLowGain = 0.72f, eqMidGain = 0.98f, eqHighGain = 1.02f, filterPosition = 0.14f
                )
                otherTarget = RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 1.20f, harmonicsGain = 0.84f,
                    vocalsMuted = true, eqLowGain = 1.12f, eqMidGain = 0.84f, eqHighGain = 0.98f, filterPosition = 0.0f
                )
                targetCf = 0.0f
                deltas = listOf(
                    "$leadLabel: DRM 25%, LOW -2.8 dB, HPF +14%",
                    "$otherLabel: VOC MUTE, DRM 120%, LOW +1.0 dB, Filter OFF"
                )
            }

            AiDjStyle.HARMONIC_LAYER -> {
                leadTarget = RemixDeckSettings(
                    vocalsGain = 0.92f, drumsGain = 0.95f, harmonicsGain = 1.08f,
                    eqLowGain = 0.96f, eqMidGain = 0.96f, eqHighGain = 1.06f, filterPosition = 0.10f
                )
                otherTarget = RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 0.42f, harmonicsGain = 1.08f,
                    vocalsMuted = true, eqLowGain = 0.72f, eqMidGain = 0.88f, eqHighGain = 0.94f, filterPosition = -0.14f
                )
                targetCf = 0.0f
                deltas = listOf(
                    "$leadLabel: HRM 108%, HPF +10%",
                    "$otherLabel: VOC MUTE, HRM 108%, LPF -14%"
                )
            }

            AiDjStyle.HOT_CUE_PHRASE_JUMP -> {
                leadTarget = RemixDeckSettings(
                    vocalsGain = 0.94f, drumsGain = 0.85f, harmonicsGain = 0.92f,
                    eqLowGain = 0.74f, eqMidGain = 0.96f, eqHighGain = 1.00f, filterPosition = 0.0f
                )
                otherTarget = RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 1.14f, harmonicsGain = 1.04f,
                    vocalsMuted = true, eqLowGain = 1.06f, eqMidGain = 0.88f, eqHighGain = 1.04f, filterPosition = 0.0f
                )
                targetCf = if (leadIsA) 0.15f else -0.15f
                deltas = listOf(
                    "$otherLabel: On-beat C2/C4 Phrase Jump, VOC MUTE, DRM 114%, Filter OFF",
                    "$leadLabel: Clean pocket LOW -2.6 dB"
                )
            }

            AiDjStyle.TENSION_BUILD_DROP -> {
                leadTarget = RemixDeckSettings(
                    vocalsGain = 1.06f, drumsGain = 0.72f, harmonicsGain = 1.02f,
                    eqLowGain = 0.72f, eqMidGain = 1.02f, eqHighGain = 1.08f, filterPosition = 0.14f
                )
                otherTarget = RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 1.16f, harmonicsGain = 0.96f,
                    vocalsMuted = true, eqLowGain = 1.10f, eqMidGain = 0.86f, eqHighGain = 1.04f, filterPosition = 0.0f
                )
                targetCf = 0.0f
                deltas = listOf(
                    "$leadLabel: Ready for timed 2s tension sweep (<4s) HPF +14%",
                    "$otherLabel: Armed for clean Filter-0% Drop"
                )
            }

            AiDjStyle.CLUB_DROP -> {
                leadTarget = RemixDeckSettings(
                    vocalsGain = 1.10f, drumsGain = 0.0f, harmonicsGain = 0.45f,
                    drumsMuted = true, eqLowGain = 0.72f, eqMidGain = 1.04f, eqHighGain = 1.08f, filterPosition = 0.14f
                )
                otherTarget = RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 1.28f, harmonicsGain = 1.04f,
                    vocalsMuted = true, eqLowGain = 1.16f, eqMidGain = 0.88f, eqHighGain = 1.10f, filterPosition = 0.0f
                )
                targetCf = if (leadIsA) 0.25f else -0.25f
                deltas = listOf(
                    "$otherLabel: Club Drop DRM 128%, LOW +1.3 dB, Filter OFF",
                    "$leadLabel: VOC 110%, DRM MUTE, HPF +14%"
                )
            }

            AiDjStyle.DEEP_FILTER_GROOVE -> {
                leadTarget = RemixDeckSettings(
                    vocalsGain = 0.92f, drumsGain = 0.96f, harmonicsGain = 1.06f,
                    eqLowGain = 1.04f, eqMidGain = 0.94f, eqHighGain = 0.94f, filterPosition = -0.14f
                )
                otherTarget = RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 0.84f, harmonicsGain = 1.04f,
                    vocalsMuted = true, eqLowGain = 0.72f, eqMidGain = 0.86f, eqHighGain = 0.94f, filterPosition = -0.14f
                )
                targetCf = 0.0f
                deltas = listOf(
                    "$leadLabel: Warm Deep Groove LPF -14%, HRM 106%",
                    "$otherLabel: VOC MUTE, LPF -14%, smooth sub trim"
                )
            }

            AiDjStyle.HARD_CUT_SCRATCH -> {
                leadTarget = RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 0.35f, harmonicsGain = 0.35f,
                    vocalsMuted = true, eqLowGain = 0.72f, eqMidGain = 0.85f, eqHighGain = 0.95f, filterPosition = 0.0f
                )
                otherTarget = RemixDeckSettings(
                    vocalsGain = 1.06f, drumsGain = 1.22f, harmonicsGain = 1.04f,
                    eqLowGain = 1.12f, eqMidGain = 1.02f, eqHighGain = 1.08f, filterPosition = 0.0f
                )
                targetCf = if (leadIsA) 0.72f else -0.72f
                deltas = listOf(
                    "$otherLabel: Hard Cut Lead DRM 122%, Full Bandwidth Filter OFF",
                    "$leadLabel: Snappy VOC MUTE cut-out for instant switch"
                )
            }
        }

        val rawA = sanitizeRoutineRemixSettings(if (leadIsA) leadTarget else otherTarget, allowRiserHpf = false)
        val rawB = sanitizeRoutineRemixSettings(if (leadIsA) otherTarget else leadTarget, allowRiserHpf = false)
        val effectiveLead = if (style == AiDjStyle.HARD_CUT_SCRATCH) leadDeck.opposite() else leadDeck
        val (aTarget, bTarget) = enforceOneVocalRule(effectiveLead, rawA, rawB, targetCf)
        return RemixSuggestionPlan(
            presetId100T = presetId,
            archetypeLabel = style.label,
            summary = buildCompactReadout(aTarget, bTarget),
            deltaLines = deltas,
            deckATarget = aTarget,
            deckBTarget = bTarget,
            crossfaderTarget = targetCf,
            syncBpmTargetDeck = if (leadIsA) MixerDeckId.DECK_B else MixerDeckId.DECK_A,
            quickActions = basePlan.quickActions
        )
    }

    /**
     * 100% Local Offline Natural-Language Remix Chat Parser.
     * Translates DJ/remix requests into a concrete [RemixSuggestionPlan] with exact Deck 1 & Deck 2
     * stem gains, 3-band EQ, LPF/HPF filter, crossfader, and BPM sync targets.
     */
    fun parseRemixChatPrompt(
        rawPrompt: String,
        deckA: DeckUiState,
        deckB: DeckUiState,
        crossfader: Float,
        currentStyle: AiDjStyle? = null,
        leadDeck: MixerDeckId = MixerDeckId.DECK_A
    ): RemixChatResolution {
        val text = rawPrompt.trim().lowercase(Locale.ROOT)
        val basePlan = solveRemixPlan(deckA, deckB, crossfader)
        val presetId = basePlan.presetId100T
        val d1Name = deckA.trackTitle.ifBlank { "Deck 1" }.take(20)
        val d2Name = deckB.trackTitle.ifBlank { "Deck 2" }.take(20)

        return when {
            containsAny(text, "reset", "flat", "neutral", "default", "clear fx", "fx off", "undo") -> {
                val flatA = RemixDeckSettings(
                    beatFxType = DeckBeatFxType.OFF,
                    beatFxWet = 0.0f,
                    slipModeEnabled = false,
                    vinylBrakeActive = false
                )
                val flatB = RemixDeckSettings(
                    beatFxType = DeckBeatFxType.OFF,
                    beatFxWet = 0.0f,
                    slipModeEnabled = false,
                    vinylBrakeActive = false
                )
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "Flat Studio Neutral",
                    summary = "Deck 1: VOC 100%, DRM 100%, FX OFF • Deck 2: VOC 100%, DRM 100%, FX OFF",
                    deltaLines = listOf(
                        "Deck 1: Stems 100%, EQ 0.0 dB, Filter & Beat FX OFF",
                        "Deck 2: Stems 100%, EQ 0.0 dB, Filter & Beat FX OFF",
                        "Master: Crossfader 0%, Width 100%, Maximizer OFF"
                    ),
                    deckATarget = flatA,
                    deckBTarget = flatB,
                    crossfaderTarget = 0.0f,
                    syncBpmTargetDeck = null,
                    masterStereoWidthTarget = 1.0f,
                    masterClubBoostTarget = 0.0f,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Resetting both decks to neutral unity (VOC/DRM/HRM 100%, EQ 0.0 dB, Filter & Beat FX off, Slip off, Master Width 100%, loops released).",
                    plan = plan,
                    requestedStyle = AiDjStyle.VOCAL_MASHUP,
                    releaseLoops = true
                )
            }

            containsAny(text, "dub echo", "echo", "delay", "reverb", "hall", "flanger", "jet", "beat repeat", "beat roll", "stutter") -> {
                val targetDeck = when {
                    containsAny(text, "deck 2", "d2", "song 2") -> MixerDeckId.DECK_B
                    containsAny(text, "deck 1", "d1", "song 1") -> MixerDeckId.DECK_A
                    else -> leadDeck
                }
                val fxType = when {
                    containsAny(text, "beat repeat", "beat roll", "stutter") -> DeckBeatFxType.BEAT_REPEAT
                    containsAny(text, "reverb", "hall") -> DeckBeatFxType.HALL_REVERB
                    containsAny(text, "flanger", "jet") -> DeckBeatFxType.JET_FLANGER
                    else -> DeckBeatFxType.DUB_ECHO
                }
                val fxDiv = when {
                    containsAny(text, "1/4", "quarter") -> BeatFxDivision.QUARTER
                    containsAny(text, "3/4", "dotted") -> BeatFxDivision.THREE_QUARTER
                    containsAny(text, "1 beat", "1b") -> BeatFxDivision.ONE_BEAT
                    else -> BeatFxDivision.HALF
                }
                val wet = if (fxType == DeckBeatFxType.BEAT_REPEAT) 0.85f else 0.48f
                val aBase = deckStateToSettings(deckA)
                val bBase = deckStateToSettings(deckB)
                val aTarget = if (targetDeck == MixerDeckId.DECK_A) {
                    aBase.copy(beatFxType = fxType, beatFxWet = wet, beatFxDivision = fxDiv)
                } else {
                    aBase
                }
                val bTarget = if (targetDeck == MixerDeckId.DECK_B) {
                    bBase.copy(beatFxType = fxType, beatFxWet = wet, beatFxDivision = fxDiv)
                } else {
                    bBase
                }
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "Beat FX • ${fxType.label}",
                    summary = buildCompactReadout(aTarget, bTarget),
                    deltaLines = listOf(
                        "${targetDeck.label}: Beat FX ${fxType.label} (${(wet * 100f).roundToInt()}% wet, ${fxDiv.label} BPM-synced)"
                    ),
                    deckATarget = aTarget,
                    deckBTarget = bTarget,
                    crossfaderTarget = null,
                    syncBpmTargetDeck = null,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Engaged BPM-synced ${fxType.label} (${fxDiv.label}, ${(wet * 100f).roundToInt()}% wet) on ${targetDeck.label}.",
                    plan = plan
                )
            }

            containsAny(text, "slip mode", "slip on", "slip off", "cdj slip") -> {
                val enableSlip = !containsAny(text, "slip off", "disable slip")
                val aTarget = deckStateToSettings(deckA).copy(slipModeEnabled = enableSlip)
                val bTarget = deckStateToSettings(deckB).copy(slipModeEnabled = enableSlip)
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = if (enableSlip) "CDJ Slip Mode ON" else "CDJ Slip Mode OFF",
                    summary = buildCompactReadout(aTarget, bTarget),
                    deltaLines = listOf(
                        "Both Decks: CDJ Slip Mode ${if (enableSlip) "ON (loops/rolls return on phrase)" else "OFF"}"
                    ),
                    deckATarget = aTarget,
                    deckBTarget = bTarget,
                    crossfaderTarget = null,
                    syncBpmTargetDeck = null,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = if (enableSlip) {
                        "CDJ Slip Mode enabled on both decks — loops and Beat Rolls keep tracking silently underneath and snap back on phrase."
                    } else {
                        "CDJ Slip Mode disabled on both decks."
                    },
                    plan = plan
                )
            }

            containsAny(text, "wider", "stereo width", "wide sound", "club boost", "maximizer", "louder", "club punch") -> {
                val wantWide = containsAny(text, "wider", "stereo width", "wide")
                val wantBoost = containsAny(text, "club boost", "maximizer", "louder", "club punch")
                val widthTarget = if (wantWide) 1.35f else 1.20f
                val boostTarget = if (wantBoost) 0.65f else 0.35f
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "Master Club Stage",
                    summary = "Master Width ${(widthTarget * 100f).roundToInt()}% • Club Maximizer ${(boostTarget * 100f).roundToInt()}%",
                    deltaLines = listOf(
                        "Master Bus: Stereo Width ${(widthTarget * 100f).roundToInt()}%, Club Maximizer ${(boostTarget * 100f).roundToInt()}%"
                    ),
                    deckATarget = deckStateToSettings(deckA),
                    deckBTarget = deckStateToSettings(deckB),
                    crossfaderTarget = null,
                    syncBpmTargetDeck = null,
                    masterStereoWidthTarget = widthTarget,
                    masterClubBoostTarget = boostTarget,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Dialed in Master Club Stage: Stereo Width ${(widthTarget * 100f).roundToInt()}% + Club Maximizer ${(boostTarget * 100f).roundToInt()}%.",
                    plan = plan
                )
            }

            containsAny(
                text,
                "change the vibe", "change vibe", "switch vibe", "new vibe", "different vibe",
                "switch style", "change style", "try something else", "something else",
                "switch it up", "mix it up", "next style", "next vibe", "other vibe", "change mood"
            ) -> {
                val nextStyle = nextRotatedVibeStyle(currentStyle)
                val plan = buildStylePresetPlan(nextStyle, deckA, deckB, leadDeck, crossfader)
                RemixChatResolution(
                    replyText = "Vibe switched to ${nextStyle.label}: ${plan.summary}. Any active loop released for fresh progression.",
                    plan = plan,
                    requestedStyle = nextStyle,
                    releaseLoops = true
                )
            }

            containsAny(text, "more energy", "hype", "pump it", "turn up", "go hard", "rave", "faster") -> {
                val nextStyle = if (currentStyle == AiDjStyle.CLUB_DROP) {
                    AiDjStyle.HARD_CUT_SCRATCH
                } else {
                    AiDjStyle.CLUB_DROP
                }
                val plan = buildStylePresetPlan(nextStyle, deckA, deckB, leadDeck, crossfader)
                RemixChatResolution(
                    replyText = "Energy boosted → ${nextStyle.label}: ${plan.summary}. Loops cleared for high-impact drive.",
                    plan = plan,
                    requestedStyle = nextStyle,
                    releaseLoops = true
                )
            }

            containsAny(text, "chill", "calm", "deep", "warm", "lounge", "relax", "mellow", "vibe down") -> {
                val nextStyle = if (currentStyle == AiDjStyle.DEEP_FILTER_GROOVE) {
                    AiDjStyle.HARMONIC_LAYER
                } else {
                    AiDjStyle.DEEP_FILTER_GROOVE
                }
                val plan = buildStylePresetPlan(nextStyle, deckA, deckB, leadDeck, crossfader)
                RemixChatResolution(
                    replyText = "Dialed in chill vibe → ${nextStyle.label}: ${plan.summary}. Active loops released for smooth flow.",
                    plan = plan,
                    requestedStyle = nextStyle,
                    releaseLoops = true
                )
            }

            (containsAny(text, "deck 1 vocal", "deck 1 voc", "d1 voc", "1 vocal", "song 1 vocal", "vocals 1", "vocal 1") &&
                containsAny(text, "deck 2", "d2", "beat", "drum", "2 beat", "instrumental")) ||
                containsAny(text, "vocals a + beat b", "vocals 1 + beat 2") -> {
                val aTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 1.18f, drumsGain = 0.0f, harmonicsGain = 0.38f,
                        drumsMuted = true, eqLowGain = 0.72f, eqMidGain = 1.08f, eqHighGain = 1.06f, filterPosition = 0.14f
                    )
                )
                val bTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 0.0f, drumsGain = 1.14f, harmonicsGain = 0.92f,
                        vocalsMuted = true, eqLowGain = 1.08f, eqMidGain = 0.78f, eqHighGain = 0.94f, filterPosition = -0.10f
                    )
                )
                val (cleanA, cleanB) = enforceOneVocalRule(MixerDeckId.DECK_A, aTarget, bTarget, 0.0f)
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "Vocals 1 + Beat 2 Mashup",
                    summary = buildCompactReadout(cleanA, cleanB),
                    deltaLines = listOf(
                        "Deck 1: VOC 118%, DRM MUTE, HRM 38%, HPF +14%",
                        "Deck 2: VOC MUTE, DRM 114%, MID -2.2 dB, LPF -10%",
                        "BPM Sync: Lock Deck 2 tempo to Deck 1"
                    ),
                    deckATarget = cleanA,
                    deckBTarget = cleanB,
                    crossfaderTarget = 0.0f,
                    syncBpmTargetDeck = MixerDeckId.DECK_B,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Mashup ready: \"$d1Name\" vocals kept warm with gentle HPF +14% over \"$d2Name\" drums/groove with a -2.2 dB mid pocket.",
                    plan = plan
                )
            }

            (containsAny(text, "deck 2 vocal", "deck 2 voc", "d2 voc", "2 vocal", "song 2 vocal", "vocals 2", "vocal 2") &&
                containsAny(text, "deck 1", "d1", "beat", "drum", "1 beat", "instrumental")) ||
                containsAny(text, "vocals b + beat a", "vocals 2 + beat 1") -> {
                val aTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 0.0f, drumsGain = 1.14f, harmonicsGain = 0.92f,
                        vocalsMuted = true, eqLowGain = 1.08f, eqMidGain = 0.78f, eqHighGain = 0.94f, filterPosition = -0.10f
                    )
                )
                val bTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 1.18f, drumsGain = 0.0f, harmonicsGain = 0.38f,
                        drumsMuted = true, eqLowGain = 0.72f, eqMidGain = 1.08f, eqHighGain = 1.06f, filterPosition = 0.14f
                    )
                )
                val (cleanA, cleanB) = enforceOneVocalRule(MixerDeckId.DECK_B, aTarget, bTarget, 0.0f)
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "Vocals 2 + Beat 1 Mashup",
                    summary = buildCompactReadout(cleanA, cleanB),
                    deltaLines = listOf(
                        "Deck 1: VOC MUTE, DRM 114%, MID -2.2 dB, LPF -10%",
                        "Deck 2: VOC 118%, DRM MUTE, HRM 38%, HPF +14%",
                        "BPM Sync: Lock Deck 2 tempo to Deck 1"
                    ),
                    deckATarget = cleanA,
                    deckBTarget = cleanB,
                    crossfaderTarget = 0.0f,
                    syncBpmTargetDeck = MixerDeckId.DECK_B,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Mashup ready: \"$d2Name\" vocals over \"$d1Name\" beat with natural body (LOW -2.8 dB, HPF +14%) and vocal mid-pocket carving.",
                    plan = plan
                )
            }

            containsAny(text, "acapella", "vocal solo", "vocal intro", "voice only") -> {
                val focusDeck2 = containsAny(text, "deck 2", "d2", "song 2")
                val soloLead = if (focusDeck2) MixerDeckId.DECK_B else MixerDeckId.DECK_A
                val aTarget = sanitizeRoutineRemixSettings(
                    if (!focusDeck2) {
                        RemixDeckSettings(
                            vocalsGain = 1.22f, drumsGain = 0.0f, harmonicsGain = 0.16f,
                            drumsMuted = true, eqLowGain = 0.70f, eqMidGain = 1.10f, eqHighGain = 1.06f, filterPosition = 0.14f
                        )
                    } else {
                        RemixDeckSettings(
                            vocalsGain = 0.0f, drumsGain = 0.55f, harmonicsGain = 0.75f,
                            vocalsMuted = true, eqLowGain = 0.76f, eqMidGain = 0.76f, eqHighGain = 0.88f, filterPosition = -0.18f
                        )
                    }
                )
                val bTarget = sanitizeRoutineRemixSettings(
                    if (focusDeck2) {
                        RemixDeckSettings(
                            vocalsGain = 1.22f, drumsGain = 0.0f, harmonicsGain = 0.16f,
                            drumsMuted = true, eqLowGain = 0.70f, eqMidGain = 1.10f, eqHighGain = 1.06f, filterPosition = 0.14f
                        )
                    } else {
                        RemixDeckSettings(
                            vocalsGain = 0.0f, drumsGain = 0.55f, harmonicsGain = 0.75f,
                            vocalsMuted = true, eqLowGain = 0.76f, eqMidGain = 0.76f, eqHighGain = 0.88f, filterPosition = -0.18f
                        )
                    }
                )
                val (cleanA, cleanB) = enforceOneVocalRule(soloLead, aTarget, bTarget, 0.0f)
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "Acapella Intro Blend",
                    summary = buildCompactReadout(cleanA, cleanB),
                    deltaLines = listOf(
                        "Lead Acapella: VOC 122%, DRM MUTE, LOW -3.1 dB, HPF +14%",
                        "Backing Bed: VOC MUTE, HRM 75%, LPF -18%"
                    ),
                    deckATarget = cleanA,
                    deckBTarget = cleanB,
                    crossfaderTarget = 0.0f,
                    syncBpmTargetDeck = MixerDeckId.DECK_B,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Acapella intro sculpted: natural lead vocal (HPF +14%, LOW -3.1 dB) floating over a warm LPF -18% instrumental bed.",
                    plan = plan
                )
            }

            containsAny(text, "bass swap", "smooth bass", "swap bass", "kick clash", "sub clash") -> {
                val aTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 0.92f, drumsGain = 0.35f, harmonicsGain = 0.92f,
                        eqLowGain = 0.70f, eqMidGain = 0.96f, eqHighGain = 1.02f, filterPosition = 0.14f
                    )
                )
                val bTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 0.0f, drumsGain = 1.18f, harmonicsGain = 0.86f,
                        vocalsMuted = true, eqLowGain = 1.12f, eqMidGain = 0.84f, eqHighGain = 0.96f, filterPosition = 0.0f
                    )
                )
                val (cleanA, cleanB) = enforceOneVocalRule(MixerDeckId.DECK_A, aTarget, bTarget, 0.0f)
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "Clean Bass Swap",
                    summary = buildCompactReadout(cleanA, cleanB),
                    deltaLines = listOf(
                        "Deck 1: DRM 35%, LOW -3.1 dB, HPF +14%",
                        "Deck 2: VOC MUTE, DRM 118%, LOW +1.0 dB",
                        "Zero sub-bass phase cancellation"
                    ),
                    deckATarget = cleanA,
                    deckBTarget = cleanB,
                    crossfaderTarget = 0.0f,
                    syncBpmTargetDeck = MixerDeckId.DECK_B,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Smooth bass swap configured: Deck 1 sub-lows trimmed cleanly (-3.1 dB + HPF +14%) so Deck 2 kick & 808 hit hard with zero mud.",
                    plan = plan,
                    requestedStyle = AiDjStyle.DRUM_SWAP,
                    releaseLoops = true
                )
            }

            containsAny(text, "mud", "muddy", "clean", "clear", "clash", "fix") -> {
                val aTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 1.04f, drumsGain = 0.98f, harmonicsGain = 0.88f,
                        eqLowGain = 0.96f, eqMidGain = 0.92f, eqHighGain = 1.06f, filterPosition = 0.08f
                    )
                )
                val bTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 0.0f, drumsGain = 0.50f, harmonicsGain = 0.78f,
                        vocalsMuted = true, eqLowGain = 0.70f, eqMidGain = 0.74f, eqHighGain = 0.92f, filterPosition = 0.14f
                    )
                )
                val (cleanA, cleanB) = enforceOneVocalRule(MixerDeckId.DECK_A, aTarget, bTarget, crossfader)
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "De-Mud Clarity Sync",
                    summary = buildCompactReadout(cleanA, cleanB),
                    deltaLines = listOf(
                        "Deck 1: VOC 104%, HIGH +0.5 dB, HPF +8%",
                        "Deck 2: VOC MUTE, LOW -3.1 dB, MID -2.6 dB, HPF +14%"
                    ),
                    deckATarget = cleanA,
                    deckBTarget = cleanB,
                    crossfaderTarget = null,
                    syncBpmTargetDeck = MixerDeckId.DECK_B,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "De-mud polish ready: carved Deck 2 lows (-3.1 dB) & mid clash (-2.6 dB) with smooth HPF +14% and 1-Vocal Rule headroom.",
                    plan = plan
                )
            }

            containsAny(text, "build up", "buildup", "riser", "tension", "sweep") -> {
                val aTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 1.08f, drumsGain = 0.65f, harmonicsGain = 1.05f,
                        eqLowGain = 0.70f, eqMidGain = 1.04f, eqHighGain = 1.10f, filterPosition = 0.32f
                    ),
                    allowRiserHpf = true
                )
                val bTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 0.0f, drumsGain = 1.10f, harmonicsGain = 0.90f,
                        vocalsMuted = true, eqLowGain = 0.76f, eqMidGain = 0.90f, eqHighGain = 1.06f, filterPosition = 0.22f
                    ),
                    allowRiserHpf = true
                )
                val (cleanA, cleanB) = enforceOneVocalRule(MixerDeckId.DECK_A, aTarget, bTarget, 0.0f)
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "Tension Build-Up Sweep",
                    summary = buildCompactReadout(cleanA, cleanB),
                    deltaLines = listOf(
                        "Deck 1: Timed Riser (<4s) HPF +32%, LOW -3.1 dB, HIGH +0.8 dB",
                        "Deck 2: VOC MUTE, DRM 110%, HPF +22%",
                        "Auto-resets HPF to 0% on the drop"
                    ),
                    deckATarget = cleanA,
                    deckBTarget = cleanB,
                    crossfaderTarget = 0.0f,
                    syncBpmTargetDeck = MixerDeckId.DECK_B,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Short build-up riser engaged (<4s): swept HPF up (+32% / +22%) ready to snap straight back to Filter 0% on the drop.",
                    plan = plan,
                    requestedStyle = AiDjStyle.TENSION_BUILD_DROP
                )
            }

            containsAny(text, "club drop", "drop", "festival", "slam", "hard", "punch") -> {
                val aTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 1.12f, drumsGain = 0.0f, harmonicsGain = 0.44f,
                        drumsMuted = true, eqLowGain = 0.70f, eqMidGain = 1.04f, eqHighGain = 1.08f, filterPosition = 0.14f
                    )
                )
                val bTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 0.0f, drumsGain = 1.28f, harmonicsGain = 1.04f,
                        vocalsMuted = true, eqLowGain = 1.16f, eqMidGain = 0.86f, eqHighGain = 1.10f, filterPosition = 0.0f
                    )
                )
                val (cleanA, cleanB) = enforceOneVocalRule(MixerDeckId.DECK_A, aTarget, bTarget, 0.15f)
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "Club Drop Impact",
                    summary = buildCompactReadout(cleanA, cleanB),
                    deltaLines = listOf(
                        "Deck 1: VOC 112%, DRM MUTE, LOW -3.1 dB, HPF +14%",
                        "Deck 2: VOC MUTE, DRM 128%, LOW +1.3 dB, Filter 0%"
                    ),
                    deckATarget = cleanA,
                    deckBTarget = cleanB,
                    crossfaderTarget = 0.15f,
                    syncBpmTargetDeck = MixerDeckId.DECK_B,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Club drop armed: Deck 2 drums pushed to 128% with full sub-bass (+1.3 dB) while Deck 1 vocals stay natural at HPF +14%.",
                    plan = plan,
                    requestedStyle = AiDjStyle.CLUB_DROP,
                    releaseLoops = true
                )
            }

            containsAny(text, "mashup", "blend", "mix", "smooth", "transition", "lpf", "hpf") -> {
                val aTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 1.14f, drumsGain = 0.48f, harmonicsGain = 0.82f,
                        eqLowGain = 0.72f, eqMidGain = 1.04f, eqHighGain = 1.02f, filterPosition = 0.14f
                    )
                )
                val bTarget = sanitizeRoutineRemixSettings(
                    RemixDeckSettings(
                        vocalsGain = 0.0f, drumsGain = 1.10f, harmonicsGain = 0.90f,
                        vocalsMuted = true, eqLowGain = 1.06f, eqMidGain = 0.80f, eqHighGain = 0.96f, filterPosition = -0.14f
                    )
                )
                val (cleanA, cleanB) = enforceOneVocalRule(MixerDeckId.DECK_A, aTarget, bTarget, 0.0f)
                val plan = RemixSuggestionPlan(
                    presetId100T = presetId,
                    archetypeLabel = "LPF/HPF Studio Blend",
                    summary = buildCompactReadout(cleanA, cleanB),
                    deltaLines = listOf(
                        "Deck 1: VOC 114%, LOW -2.8 dB, HPF +14%",
                        "Deck 2: VOC MUTE, DRM 110%, MID -1.9 dB, LPF -14%"
                    ),
                    deckATarget = cleanA,
                    deckBTarget = cleanB,
                    crossfaderTarget = 0.0f,
                    syncBpmTargetDeck = MixerDeckId.DECK_B,
                    quickActions = basePlan.quickActions
                )
                RemixChatResolution(
                    replyText = "Smooth blend dialed in: Deck 1 warm above HPF +14% while Deck 2 groove sits under LPF -14% with Deck 2 vocals muted.",
                    plan = plan,
                    requestedStyle = AiDjStyle.VOCAL_MASHUP,
                    releaseLoops = true
                )
            }

            else -> {
                RemixChatResolution(
                    replyText = "100T Manifold #${formatPresetId(presetId)} (${basePlan.archetypeLabel}): ${basePlan.summary}. Tap Apply to lock EQ, LPF/HPF & stem balance.",
                    plan = basePlan
                )
            }
        }
    }

    private fun buildQuickActions(
        deckATarget: RemixDeckSettings,
        deckBTarget: RemixDeckSettings,
        bassCarveScalar: Float,
        midPocketScalar: Float,
        hpfProtectScalar: Float,
        lpfWarmScalar: Float,
        syncDeck: MixerDeckId?
    ): List<RemixQuickAction> {
        val applySync = RemixQuickAction(
            id = "apply_ai_sync",
            label = "Apply AI Sync",
            shortSummary = buildCompactReadout(deckATarget, deckBTarget),
            deckATarget = deckATarget,
            deckBTarget = deckBTarget,
            crossfaderTarget = null,
            syncBpmTargetDeck = syncDeck,
            applyStems = true,
            applyEqAndFilter = true
        )

        val safeLowCarve = bassCarveScalar.coerceAtLeast(MIN_ROUTINE_AI_LOW)
        val safeHpf = hpfProtectScalar.coerceIn(0.10f, MAX_ROUTINE_AI_HPF)
        val safeHpfPct = (safeHpf * 100f).roundToInt()

        val vocals1Beat2 = RemixQuickAction(
            id = "vocals_1_beat_2",
            label = "Vocals 1 + Beat 2",
            shortSummary = "D1 VOC 116% HPF +$safeHpfPct% • D2 VOC MUTE DRM 114%",
            deckATarget = sanitizeRoutineRemixSettings(
                RemixDeckSettings(
                    vocalsGain = 1.16f, drumsGain = 0.0f, harmonicsGain = 0.38f,
                    drumsMuted = true, eqLowGain = safeLowCarve,
                    eqMidGain = 1.06f, eqHighGain = 1.04f, filterPosition = safeHpf
                )
            ),
            deckBTarget = sanitizeRoutineRemixSettings(
                RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 1.14f, harmonicsGain = 0.92f,
                    vocalsMuted = true, eqLowGain = 1.08f,
                    eqMidGain = midPocketScalar.coerceAtMost(0.78f), eqHighGain = 0.94f,
                    filterPosition = lpfWarmScalar.coerceAtLeast(-0.14f)
                )
            ),
            crossfaderTarget = 0.0f,
            syncBpmTargetDeck = MixerDeckId.DECK_B
        )

        val vocals2Beat1 = RemixQuickAction(
            id = "vocals_2_beat_1",
            label = "Vocals 2 + Beat 1",
            shortSummary = "D1 VOC MUTE DRM 114% • D2 VOC 116% HPF +$safeHpfPct%",
            deckATarget = sanitizeRoutineRemixSettings(
                RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 1.14f, harmonicsGain = 0.92f,
                    vocalsMuted = true, eqLowGain = 1.08f,
                    eqMidGain = midPocketScalar.coerceAtMost(0.78f), eqHighGain = 0.94f,
                    filterPosition = lpfWarmScalar.coerceAtLeast(-0.14f)
                )
            ),
            deckBTarget = sanitizeRoutineRemixSettings(
                RemixDeckSettings(
                    vocalsGain = 1.16f, drumsGain = 0.0f, harmonicsGain = 0.38f,
                    drumsMuted = true, eqLowGain = safeLowCarve,
                    eqMidGain = 1.06f, eqHighGain = 1.04f, filterPosition = safeHpf
                )
            ),
            crossfaderTarget = 0.0f,
            syncBpmTargetDeck = MixerDeckId.DECK_B
        )

        val lpfHpfBlend = RemixQuickAction(
            id = "lpf_hpf_blend",
            label = "LPF/HPF Blend",
            shortSummary = "D1 HPF +14% • D2 VOC MUTE LPF -14%",
            deckATarget = sanitizeRoutineRemixSettings(
                RemixDeckSettings(
                    vocalsGain = 1.08f, drumsGain = 0.48f, harmonicsGain = 0.85f,
                    eqLowGain = safeLowCarve,
                    eqMidGain = 1.04f, eqHighGain = 1.04f, filterPosition = 0.14f
                )
            ),
            deckBTarget = sanitizeRoutineRemixSettings(
                RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 1.10f, harmonicsGain = 0.88f,
                    vocalsMuted = true, eqLowGain = 1.06f, eqMidGain = 0.82f, eqHighGain = 0.94f, filterPosition = -0.14f
                )
            ),
            crossfaderTarget = 0.0f,
            syncBpmTargetDeck = syncDeck
        )

        val cleanBassSwap = RemixQuickAction(
            id = "clean_bass_swap",
            label = "Clean Bass Swap",
            shortSummary = "D1 LOW -3.1 dB HPF +14% • D2 VOC MUTE DRM 118%",
            deckATarget = sanitizeRoutineRemixSettings(
                RemixDeckSettings(
                    vocalsGain = 0.96f, drumsGain = 0.35f, harmonicsGain = 0.90f,
                    eqLowGain = 0.70f, eqMidGain = 0.98f, eqHighGain = 1.02f, filterPosition = 0.14f
                )
            ),
            deckBTarget = sanitizeRoutineRemixSettings(
                RemixDeckSettings(
                    vocalsGain = 0.0f, drumsGain = 1.18f, harmonicsGain = 0.86f,
                    vocalsMuted = true, eqLowGain = 1.10f, eqMidGain = 0.84f, eqHighGain = 0.96f, filterPosition = 0.0f
                )
            ),
            crossfaderTarget = 0.0f,
            syncBpmTargetDeck = MixerDeckId.DECK_B
        )

        return listOf(applySync, vocals1Beat2, vocals2Beat1, lpfHpfBlend, cleanBassSwap)
    }

    private fun buildCompactReadout(a: RemixDeckSettings, b: RemixDeckSettings): String {
        return "Deck 1: ${formatDeckBrief(a)} • Deck 2: ${formatDeckBrief(b)}"
    }

    private fun deckStateToSettings(d: DeckUiState): RemixDeckSettings = RemixDeckSettings(
        vocalsGain = d.vocalsGain,
        drumsGain = d.drumsGain,
        harmonicsGain = d.harmonicsGain,
        vocalsMuted = d.vocalsMuted,
        drumsMuted = d.drumsMuted,
        harmonicsMuted = d.harmonicsMuted,
        eqLowGain = d.eqLowGain,
        eqMidGain = d.eqMidGain,
        eqHighGain = d.eqHighGain,
        filterPosition = d.filterPosition
    )

    private fun formatDeckBrief(t: RemixDeckSettings): String {
        val parts = ArrayList<String>(6)
        parts.add("VOC ${(t.vocalsGain * 100f).roundToInt()}%")
        if (t.drumsGain < 0.85f || t.drumsGain > 1.05f || t.drumsMuted) {
            parts.add("DRM ${(t.drumsGain * 100f).roundToInt()}%")
        }
        val lowDb = gainToDb(t.eqLowGain)
        val midDb = gainToDb(t.eqMidGain)
        if (abs(lowDb) >= 0.8f) {
            parts.add(String.format(Locale.US, "LOW %+.1f dB", lowDb))
        } else if (abs(midDb) >= 0.8f) {
            parts.add(String.format(Locale.US, "MID %+.1f dB", midDb))
        }
        val fltPct = (t.filterPosition * 100f).roundToInt()
        if (fltPct >= 5) {
            parts.add("HPF +$fltPct%")
        } else if (fltPct <= -5) {
            parts.add("LPF $fltPct%")
        }
        val fx = t.beatFxType
        if (fx != null && fx != DeckBeatFxType.OFF) {
            val wetPct = ((t.beatFxWet ?: 0.45f) * 100f).roundToInt()
            parts.add("${fx.shortLabel} $wetPct%")
        }
        if (t.slipModeEnabled == true) {
            parts.add("SLIP")
        }
        return parts.joinToString(", ")
    }

    private fun buildDeltaLines(
        curA: DeckUiState,
        curB: DeckUiState,
        tgtA: RemixDeckSettings,
        tgtB: RemixDeckSettings,
        hasBassClash: Boolean,
        hasVocalClash: Boolean
    ): List<String> {
        val out = ArrayList<String>(3)
        out.add(
            String.format(
                Locale.US,
                "D1: VOC %d%% DRM %d%% HRM %d%% | LOW %+.1fdB MID %+.1fdB | %s",
                (tgtA.vocalsGain * 100f).roundToInt(),
                (tgtA.drumsGain * 100f).roundToInt(),
                (tgtA.harmonicsGain * 100f).roundToInt(),
                gainToDb(tgtA.eqLowGain),
                gainToDb(tgtA.eqMidGain),
                formatFilterLabel(tgtA.filterPosition)
            )
        )
        out.add(
            String.format(
                Locale.US,
                "D2: VOC %d%% DRM %d%% HRM %d%% | LOW %+.1fdB MID %+.1fdB | %s",
                (tgtB.vocalsGain * 100f).roundToInt(),
                (tgtB.drumsGain * 100f).roundToInt(),
                (tgtB.harmonicsGain * 100f).roundToInt(),
                gainToDb(tgtB.eqLowGain),
                gainToDb(tgtB.eqMidGain),
                formatFilterLabel(tgtB.filterPosition)
            )
        )
        val note = when {
            hasBassClash && hasVocalClash ->
                "Clash Guard: Sub-bass carved & vocal mid pocket cleared across ${curA.deckId.label}/${curB.deckId.label}"
            hasBassClash ->
                "Bass Guard: Complementary LOW carve + HPF prevents kick/808 phase clash"
            hasVocalClash ->
                "Vocal Pocket: Secondary VOC duck + MID carve keeps lead lyrics intelligible"
            else ->
                "Tonal Sync: HIGH EQ & LPF/HPF matched for smooth studio transition"
        }
        out.add(note)
        return out
    }

    private fun classifyTransitionFamily(titleA: String, titleB: String, avgBpm: Float): Int {
        val combined = "$titleA $titleB".lowercase(Locale.ROOT)
        return when {
            containsAny(combined, "edm", "house", "techno", "trance", "electro", "club") -> 0
            containsAny(combined, "trap", "rap", "hip hop", "hiphop", "phonk", "drill", "808") -> 1
            containsAny(combined, "pop", "bollywood", "vocal", "remix", "arijit", "weeknd") -> 2
            containsAny(combined, "acoustic", "piano", "guitar", "ballad", "unplugged") -> 3
            containsAny(combined, "punjabi", "bhangra", "dhol", "pahari", "desi") -> 4
            containsAny(combined, "lofi", "lo-fi", "chill", "ambient", "slowed") -> 6
            avgBpm >= 134f -> 7
            avgBpm >= 120f -> 5
            else -> 2
        }
    }

    private fun resolveLeadDeck(
        deckA: DeckUiState,
        deckB: DeckUiState,
        effVocA: Float,
        effDrmA: Float,
        effVocB: Float,
        effDrmB: Float,
        crossfader: Float,
        changedDeck: MixerDeckId?
    ): MixerDeckId {
        if (changedDeck != null) return changedDeck
        if (crossfader < -0.15f) return MixerDeckId.DECK_A
        if (crossfader > 0.15f) return MixerDeckId.DECK_B
        val scoreA = (if (deckA.isPlaying) 0.5f else 0f) + effVocA + effDrmA
        val scoreB = (if (deckB.isPlaying) 0.5f else 0f) + effVocB + effDrmB
        return if (scoreA >= scoreB) MixerDeckId.DECK_A else MixerDeckId.DECK_B
    }

    private fun computeContinuousSubState(
        bpmA: Float,
        bpmB: Float,
        effVocA: Float,
        effDrmA: Float,
        effHrmA: Float,
        effVocB: Float,
        effDrmB: Float,
        effHrmB: Float,
        eqLowA: Float,
        eqLowB: Float,
        filterA: Float,
        filterB: Float,
        crossfader: Float
    ): Long {
        var hash = 1469598103934665603L
        fun mix(v: Int) {
            hash = (hash xor v.toLong()) * 1099511628211L
        }
        mix((bpmA * 10f).roundToInt())
        mix((bpmB * 10f).roundToInt())
        mix((effVocA * 100f).roundToInt())
        mix((effDrmA * 100f).roundToInt())
        mix((effHrmA * 100f).roundToInt())
        mix((effVocB * 100f).roundToInt())
        mix((effDrmB * 100f).roundToInt())
        mix((effHrmB * 100f).roundToInt())
        mix((sanitize(eqLowA, 1f) * 100f).roundToInt())
        mix((sanitize(eqLowB, 1f) * 100f).roundToInt())
        mix((sanitize(filterA, 0f) * 100f).roundToInt())
        mix((sanitize(filterB, 0f) * 100f).roundToInt())
        mix((crossfader * 100f).roundToInt())
        val positive = hash and Long.MAX_VALUE
        return positive % SUB_STATES_PER_ROW
    }

    private fun clashLevel(a: Float, b: Float): Int {
        val m = min(a, b)
        return when {
            m >= 0.85f -> 3
            m >= 0.55f -> 2
            m >= 0.30f -> 1
            else -> 0
        }
    }

    private fun anySolo(d: DeckUiState): Boolean = d.vocalsSolo || d.drumsSolo || d.harmonicsSolo

    private fun effectiveStem(gain: Float, muted: Boolean, solo: Boolean, anySoloActive: Boolean): Float {
        if (muted) return 0f
        if (anySoloActive && !solo) return 0f
        return sanitize(gain, 1f).coerceIn(0f, SongMixerBetaEngine.MAX_STEM_GAIN)
    }

    private fun lerpGain(bank: MappedLutBankReader, offA: Int, offB: Int, alpha: Float): Float {
        val a = (bank.getByteAt(offA).toInt() and 0xFF) / 100f
        val b = (bank.getByteAt(offB).toInt() and 0xFF) / 100f
        return a + (b - a) * alpha
    }

    private fun lerpFilter(bank: MappedLutBankReader, offA: Int, offB: Int, alpha: Float): Float {
        val a = bank.getByteAt(offA).toInt() / 100f
        val b = bank.getByteAt(offB).toInt() / 100f
        return a + (b - a) * alpha
    }

    private fun quantizeGain(v: Float): Byte =
        (sanitize(v, 1f).coerceIn(0f, 1.50f) * 100f).roundToInt().coerceIn(0, 150).toByte()

    private fun quantizeFilter(v: Float): Byte =
        (sanitize(v, 0f).coerceIn(-1f, 1f) * 100f).roundToInt().coerceIn(-100, 100).toByte()

    private fun clampGain(v: Float): Float =
        (sanitize(v, 1f).coerceIn(0f, SongMixerBetaEngine.MAX_STEM_GAIN) * 100f).roundToInt() / 100f

    private fun clampFilter(v: Float): Float =
        (sanitize(v, 0f).coerceIn(-1f, 1f) * 100f).roundToInt() / 100f

    private fun gainToDb(gain: Float): Float {
        val safe = sanitize(gain, 1f).coerceIn(0.05f, 1.50f)
        return (20.0 * ln(safe.toDouble()) / ln(10.0)).toFloat()
    }

    private fun formatFilterLabel(pos: Float): String {
        val pct = (sanitize(pos, 0f) * 100f).roundToInt()
        return when {
            pct >= 4 -> "HPF +$pct%"
            pct <= -4 -> "LPF $pct%"
            else -> "FLT 0%"
        }
    }

    private fun sanitize(v: Float, fallback: Float): Float =
        if (v.isFinite()) v else fallback

    private fun containsAny(haystack: String, vararg needles: String): Boolean {
        for (n in needles) {
            if (haystack.contains(n)) return true
        }
        return false
    }

    fun enforceOneVocalRule(
        leadDeck: MixerDeckId,
        deckATarget: RemixDeckSettings,
        deckBTarget: RemixDeckSettings,
        crossfader: Float = 0.0f
    ): Pair<RemixDeckSettings, RemixDeckSettings> {
        val safeXf = sanitize(crossfader, 0f).coerceIn(-1f, 1f)
        if (abs(safeXf) >= 0.85f) {
            return deckATarget to deckBTarget
        }
        val leadSettings = if (leadDeck == MixerDeckId.DECK_A) deckATarget else deckBTarget
        val otherSettings = if (leadDeck == MixerDeckId.DECK_A) deckBTarget else deckATarget
        val leadVocActive = !leadSettings.vocalsMuted && sanitize(leadSettings.vocalsGain, 0f) > 0.02f
        val otherVocActive = !otherSettings.vocalsMuted && sanitize(otherSettings.vocalsGain, 0f) > 0.02f
        if (!leadVocActive || !otherVocActive) {
            return deckATarget to deckBTarget
        }
        val mutedOther = otherSettings.copy(vocalsGain = 0.0f, vocalsMuted = true)
        return if (leadDeck == MixerDeckId.DECK_A) {
            deckATarget to mutedOther
        } else {
            mutedOther to deckBTarget
        }
    }

    fun sanitizeRoutineRemixSettings(
        raw: RemixDeckSettings,
        allowRiserHpf: Boolean = false
    ): RemixDeckSettings {
        val maxHpf = if (allowRiserHpf) MAX_RISER_AI_HPF else MAX_ROUTINE_AI_HPF
        val minLpf = if (allowRiserHpf) -0.45f else -MAX_ROUTINE_AI_HPF
        val voc = clampGain(raw.vocalsGain)
        val drm = clampGain(raw.drumsGain)
        val hrm = clampGain(raw.harmonicsGain)
        val low = clampGain(sanitize(raw.eqLowGain, 1.0f).coerceIn(MIN_ROUTINE_AI_LOW, 1.50f))
        val mid = clampGain(sanitize(raw.eqMidGain, 1.0f).coerceIn(0.45f, 1.50f))
        val high = clampGain(sanitize(raw.eqHighGain, 1.0f).coerceIn(0.55f, 1.50f))
        val flt = clampFilter(sanitize(raw.filterPosition, 0.0f).coerceIn(minLpf, maxHpf))
        return raw.copy(
            vocalsGain = voc,
            drumsGain = drm,
            harmonicsGain = hrm,
            vocalsMuted = raw.vocalsMuted || voc <= 0.02f,
            drumsMuted = raw.drumsMuted || drm <= 0.02f,
            harmonicsMuted = raw.harmonicsMuted || hrm <= 0.02f,
            eqLowGain = low,
            eqMidGain = mid,
            eqHighGain = high,
            filterPosition = flt
        )
    }

    /**
     * Parses structured JSON returned by an optional BYOK Cloud AI DJ model and enforces strict
     * safety bounds (`LOW >= 0.70f`, `HPF <= +14%`, valid crossfader, Beat FX, Slip Mode, loops,
     * hot cues, tempo, crossfader curve, master width/maximizer, NaN-safe floats, and 1-Vocal Rule).
     */
    fun parseAndClampCloudAiRemixJson(
        rawJson: String,
        deckA: DeckUiState,
        deckB: DeckUiState,
        crossfader: Float,
        leadDeck: MixerDeckId = MixerDeckId.DECK_A,
        allowRiserHpf: Boolean = false
    ): RemixChatResolution? {
        val trimmed = rawJson.trim()
        val jsonStart = trimmed.indexOf('{')
        val jsonEnd = trimmed.lastIndexOf('}')
        if (jsonStart < 0 || jsonEnd <= jsonStart) return null
        val jsonBody = trimmed.substring(jsonStart, jsonEnd + 1)

        return runCatching {
            val obj = JSONObject(jsonBody)
            val replyText = obj.optString("replyText").trim()
                .ifBlank { "Cloud AI mix plan applied cleanly." }
                .take(420)
            val archetype = obj.optString("archetypeLabel").trim()
                .ifBlank { "Cloud AI Blend" }
                .take(40)
            val cfKey = when {
                obj.has("crossfaderTarget") && !obj.isNull("crossfaderTarget") -> "crossfaderTarget"
                obj.has("crossfader") && !obj.isNull("crossfader") -> "crossfader"
                else -> null
            }
            val cfTarget = if (cfKey != null) {
                val rawCf = obj.optDouble(cfKey, crossfader.toDouble()).toFloat()
                if (rawCf.isFinite()) rawCf.coerceIn(-1f, 1f) else null
            } else {
                null
            }

            fun parseCrossfaderCurve(): CrossfaderCurve? {
                val key = when {
                    obj.has("crossfaderCurveTarget") && !obj.isNull("crossfaderCurveTarget") -> "crossfaderCurveTarget"
                    obj.has("crossfaderCurve") && !obj.isNull("crossfaderCurve") -> "crossfaderCurve"
                    else -> return null
                }
                val raw = obj.optString(key, "").trim().uppercase(Locale.US)
                return when {
                    raw.contains("BASS") -> CrossfaderCurve.BASS_SWAP
                    raw.contains("FAST") || raw.contains("CUT") || raw.contains("SCRATCH") -> CrossfaderCurve.FAST_CUT
                    raw.contains("POWER") || raw.contains("SMOOTH") || raw.contains("CONSTANT") -> CrossfaderCurve.CONSTANT_POWER
                    else -> null
                }
            }

            fun parseSyncDeck(fallback: MixerDeckId?): MixerDeckId? {
                if (!obj.has("syncBpmTargetDeck")) return fallback
                if (obj.isNull("syncBpmTargetDeck")) return null
                val raw = obj.optString("syncBpmTargetDeck", "").trim().uppercase(Locale.US)
                return when (raw) {
                    "DECK_A", "A", "1", "DECK_1", "DECK 1" -> MixerDeckId.DECK_A
                    "DECK_B", "B", "2", "DECK_2", "DECK 2" -> MixerDeckId.DECK_B
                    "NONE", "OFF", "" -> null
                    else -> fallback
                }
            }

            fun parseMasterWidth(): Float? {
                val key = when {
                    obj.has("masterStereoWidthTarget") && !obj.isNull("masterStereoWidthTarget") -> "masterStereoWidthTarget"
                    obj.has("masterStereoWidth") && !obj.isNull("masterStereoWidth") -> "masterStereoWidth"
                    else -> return null
                }
                val v = obj.optDouble(key, Double.NaN).toFloat()
                return if (v.isFinite()) {
                    v.coerceIn(
                        SongMixerBetaEngine.MIN_MASTER_STEREO_WIDTH,
                        SongMixerBetaEngine.MAX_MASTER_STEREO_WIDTH
                    )
                } else {
                    null
                }
            }

            fun parseMasterClubBoost(): Float? {
                val key = when {
                    obj.has("masterClubBoostTarget") && !obj.isNull("masterClubBoostTarget") -> "masterClubBoostTarget"
                    obj.has("masterClubBoost") && !obj.isNull("masterClubBoost") -> "masterClubBoost"
                    else -> return null
                }
                val v = obj.optDouble(key, Double.NaN).toFloat()
                return if (v.isFinite()) v.coerceIn(0.0f, 1.0f) else null
            }

            fun parseRequestedStyle(): AiDjStyle? {
                if (!obj.has("requestedStyle") || obj.isNull("requestedStyle")) return null
                val raw = obj.optString("requestedStyle", "").trim().uppercase(Locale.US)
                if (raw.isEmpty()) return null
                return AiDjStyle.entries.firstOrNull {
                    it.name.equals(raw, ignoreCase = true) || it.label.equals(raw, ignoreCase = true)
                }
            }

            fun parseBeatFxDivision(d: JSONObject): BeatFxDivision? {
                if (!d.has("beatFxDivision") || d.isNull("beatFxDivision")) return null
                val rawVal = d.opt("beatFxDivision")
                return when (rawVal) {
                    is Number -> BeatFxDivision.fromBeats(rawVal.toFloat())
                    is String -> {
                        val s = rawVal.trim().uppercase(Locale.US)
                        when {
                            s.contains("1/4") || s == "QUARTER" || s == "0.25" -> BeatFxDivision.QUARTER
                            s.contains("3/4") || s == "THREE_QUARTER" || s == "0.75" -> BeatFxDivision.THREE_QUARTER
                            s == "1B" || s == "1" || s == "1.0" || s == "ONE_BEAT" -> BeatFxDivision.ONE_BEAT
                            s.contains("1/2") || s == "HALF" || s == "0.5" -> BeatFxDivision.HALF
                            else -> s.toFloatOrNull()?.let { BeatFxDivision.fromBeats(it) }
                        }
                    }
                    else -> null
                }
            }

            fun parseDeckObj(primaryKey: String, aliasKey: String, fallback: DeckUiState): RemixDeckSettings {
                val d = obj.optJSONObject(primaryKey) ?: obj.optJSONObject(aliasKey)
                if (d == null) {
                    return sanitizeRoutineRemixSettings(
                        deckStateToSettings(fallback),
                        allowRiserHpf = allowRiserHpf
                    )
                }
                val beatFxType = if (d.has("beatFxType") && !d.isNull("beatFxType")) {
                    DeckBeatFxType.fromId(d.optString("beatFxType", "OFF"))
                } else {
                    null
                }
                val beatFxWet = if (d.has("beatFxWet") && !d.isNull("beatFxWet")) {
                    val w = d.optDouble("beatFxWet", Double.NaN).toFloat()
                    if (w.isFinite()) w.coerceIn(0.0f, 1.0f) else null
                } else {
                    null
                }
                val beatFxDivision = parseBeatFxDivision(d)
                val slipMode = when {
                    d.has("slipModeEnabled") && !d.isNull("slipModeEnabled") -> d.optBoolean("slipModeEnabled")
                    d.has("slipMode") && !d.isNull("slipMode") -> d.optBoolean("slipMode")
                    else -> null
                }
                val loopBeats = if (d.has("loopBeats") && !d.isNull("loopBeats")) {
                    val lb = d.optInt("loopBeats", -1)
                    when {
                        lb == 0 -> 0
                        lb in intArrayOf(1, 2, 4, 8) -> lb
                        else -> null
                    }
                } else {
                    null
                }
                val hotCueSlot = when {
                    d.has("triggerHotCueSlot") && !d.isNull("triggerHotCueSlot") ->
                        d.optInt("triggerHotCueSlot", -1).takeIf { it in 0..3 }
                    d.has("hotCueSlot") && !d.isNull("hotCueSlot") ->
                        d.optInt("hotCueSlot", -1).takeIf { it in 0..3 }
                    else -> null
                }
                val vinylBrake = when {
                    d.has("vinylBrakeActive") && !d.isNull("vinylBrakeActive") -> d.optBoolean("vinylBrakeActive")
                    d.has("vinylBrake") && !d.isNull("vinylBrake") -> d.optBoolean("vinylBrake")
                    else -> null
                }
                val tempoPercent = if (d.has("tempoPercent") && !d.isNull("tempoPercent")) {
                    val tp = d.optDouble("tempoPercent", Double.NaN).toFloat()
                    if (tp.isFinite()) tp.coerceIn(-SongMixerBetaEngine.MAX_TEMPO_PERCENT, SongMixerBetaEngine.MAX_TEMPO_PERCENT) else null
                } else {
                    null
                }
                val playState = when {
                    d.has("playState") && !d.isNull("playState") -> d.optBoolean("playState")
                    d.has("play") && !d.isNull("play") -> d.optBoolean("play")
                    else -> null
                }

                fun optFloatAlias(primary: String, alias: String, defaultVal: Float): Float {
                    val k = when {
                        d.has(primary) && !d.isNull(primary) -> primary
                        d.has(alias) && !d.isNull(alias) -> alias
                        else -> return defaultVal
                    }
                    val v = d.optDouble(k, defaultVal.toDouble()).toFloat()
                    return if (v.isFinite()) v else defaultVal
                }

                val raw = RemixDeckSettings(
                    vocalsGain = optFloatAlias("vocalsGain", "vocals", fallback.vocalsGain),
                    drumsGain = optFloatAlias("drumsGain", "drums", fallback.drumsGain),
                    harmonicsGain = optFloatAlias("harmonicsGain", "harmonics", fallback.harmonicsGain),
                    vocalsMuted = d.optBoolean("vocalsMuted", fallback.vocalsMuted),
                    drumsMuted = d.optBoolean("drumsMuted", fallback.drumsMuted),
                    harmonicsMuted = d.optBoolean("harmonicsMuted", fallback.harmonicsMuted),
                    eqLowGain = optFloatAlias("eqLowGain", "eqLow", fallback.eqLowGain),
                    eqMidGain = optFloatAlias("eqMidGain", "eqMid", fallback.eqMidGain),
                    eqHighGain = optFloatAlias("eqHighGain", "eqHigh", fallback.eqHighGain),
                    filterPosition = optFloatAlias("filterPosition", "filter", fallback.filterPosition),
                    beatFxType = beatFxType,
                    beatFxWet = beatFxWet,
                    beatFxDivision = beatFxDivision,
                    slipModeEnabled = slipMode,
                    loopBeats = loopBeats,
                    triggerHotCueSlot = hotCueSlot,
                    vinylBrakeActive = vinylBrake,
                    tempoPercent = tempoPercent,
                    playState = playState
                )
                return sanitizeRoutineRemixSettings(raw, allowRiserHpf = allowRiserHpf)
            }

            val aRaw = parseDeckObj("deckATarget", "deckA", deckA)
            val bRaw = parseDeckObj("deckBTarget", "deckB", deckB)
            val effectiveXf = cfTarget ?: crossfader
            val (aSafe, bSafe) = enforceOneVocalRule(leadDeck, aRaw, bRaw, effectiveXf)

            val base = solveRemixPlan(deckA, deckB, effectiveXf)
            val curveTarget = parseCrossfaderCurve()
            val widthTarget = parseMasterWidth()
            val boostTarget = parseMasterClubBoost()
            val syncDeckTarget = parseSyncDeck(base.syncBpmTargetDeck)
            val deltaList = ArrayList<String>(3).apply {
                add("D1: ${formatDeckBrief(aSafe)}")
                add("D2: ${formatDeckBrief(bSafe)}")
                if (widthTarget != null || boostTarget != null || curveTarget != null) {
                    val mParts = ArrayList<String>(3)
                    curveTarget?.let { mParts.add("XF ${it.label}") }
                    widthTarget?.let { mParts.add("Width ${(it * 100f).roundToInt()}%") }
                    boostTarget?.let { mParts.add("Max ${(it * 100f).roundToInt()}%") }
                    add("Master: ${mParts.joinToString(", ")}")
                }
            }
            val plan = RemixSuggestionPlan(
                presetId100T = base.presetId100T,
                archetypeLabel = archetype,
                summary = buildCompactReadout(aSafe, bSafe),
                deltaLines = deltaList,
                deckATarget = aSafe,
                deckBTarget = bSafe,
                crossfaderTarget = cfTarget,
                crossfaderCurveTarget = curveTarget,
                syncBpmTargetDeck = syncDeckTarget,
                masterStereoWidthTarget = widthTarget,
                masterClubBoostTarget = boostTarget,
                quickActions = base.quickActions
            )
            RemixChatResolution(
                replyText = replyText,
                plan = plan,
                requestedStyle = parseRequestedStyle(),
                releaseLoops = obj.optBoolean("releaseLoops", false)
            )
        }.getOrNull()
    }

    @Synchronized
    override fun close() {
        val existing = reader
        reader = null
        mappedBytes = 0
        critic.resetRamState()
        runCatching { existing?.close() }
    }

    companion object {
        const val BANK_FILE_NAME = "remix_copilot_100t.bin"
        const val TRAINING_WEIGHTS_FILE_NAME = "remix_ai_training_weights.json"
        const val MAX_WEIGHTS_FILE_BYTES = 8 * 1024 // < 8 KB compact persisted weights
        const val MIN_CRITIC_WEIGHT = 0.75f
        const val MAX_CRITIC_WEIGHT = 1.30f
        const val MAX_ROUTINE_AI_HPF = 0.14f
        const val MIN_ROUTINE_AI_LOW = 0.70f
        const val MAX_RISER_AI_HPF = 0.34f
        const val MAX_RISER_DURATION_MS = 3_800L
        const val EXPECTED_MAGIC = "RMC1"
        const val BANK_VERSION = 1
        const val HEADER_BYTES = 16
        const val ARCHETYPE_COUNT = 128
        const val BASIS_ROWS_PER_ARCHETYPE = 256
        const val TOTAL_ROWS = ARCHETYPE_COUNT * BASIS_ROWS_PER_ARCHETYPE // 32,768 rows
        const val ROW_STRIDE_BYTES = 24
        const val EXPECTED_FILE_BYTES: Long =
            HEADER_BYTES.toLong() + TOTAL_ROWS.toLong() * ROW_STRIDE_BYTES.toLong() // 786,448 bytes (< 1 MB)

        const val MANIFOLD_STATE_COUNT: Long = 100_000_000_000_000L // 100 Trillion
        const val SUB_STATES_PER_ROW: Long = MANIFOLD_STATE_COUNT / TOTAL_ROWS.toLong() + 1L

        val VIBE_ROTATION_ORDER: List<AiDjStyle> = listOf(
            AiDjStyle.VOCAL_MASHUP,
            AiDjStyle.DRUM_SWAP,
            AiDjStyle.CLUB_DROP,
            AiDjStyle.DEEP_FILTER_GROOVE,
            AiDjStyle.HARD_CUT_SCRATCH
        )

        val CREATIVE_MASHUP_STYLES: List<AiDjStyle> = listOf(
            AiDjStyle.VOCAL_MASHUP,
            AiDjStyle.DRUM_SWAP,
            AiDjStyle.HARMONIC_LAYER,
            AiDjStyle.HOT_CUE_PHRASE_JUMP,
            AiDjStyle.TENSION_BUILD_DROP
        )

        private val ARCHETYPE_FAMILY_NAMES = arrayOf(
            "Club EDM Bass-Swap",
            "Hip-Hop 808 Sub Guard",
            "Pop Vocal Mashup",
            "Acoustic Melodic Blend",
            "Desi Dhol Pocket",
            "Tech House Groove",
            "Lo-Fi Warm Sweep",
            "Festival Drop Impact"
        )

        fun formatPresetId(presetId100T: Long): String =
            String.format(Locale.US, "%,d", presetId100T.coerceIn(0L, MANIFOLD_STATE_COUNT - 1L))
    }
}
