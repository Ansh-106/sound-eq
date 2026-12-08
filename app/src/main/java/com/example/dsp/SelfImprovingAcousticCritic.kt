package com.example.dsp

import com.example.data.StudioStorageRepository
import com.example.model.AudioTarget
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 100% Local Offline, Zero-Allocation Self-Improving Acoustic AI Critic.
 *
 * Continuously observes real-time 7-band audio telemetry while AI Access is ON and music/movies
 * are actively playing, computes an objective **Absolute Sound Quality Score (0..100)** across
 * 5 psychoacoustic dimensions (Mud-Freedom, De-Harshness, Vocal Clarity, Sub-Bass Foundation,
 * and Upper-Air Detail), and emits strictly bounded micro-refinements (`±0.12 dB/cycle`,
 * capped at `±1.5 dB` autonomous ceiling) that fold into the per-device learned residual.
 *
 * Memory & Safety Guarantees:
 * - Pre-allocated primitive fields & 10-float scratch array (~160 bytes total heap).
 * - Zero per-frame allocations during [observeSpectrumFrame].
 * - Strictly honors Master AI Access OFF, Bypass ON, manual band locks, and Phone Speaker
 *   micro-driver sub-bass protection (never boosts 31–62 Hz on `PHONE_SPEAKER`).
 * - Instantly resettable via [resetWindow] / Settings "Reset Learned Taste".
 */
class SelfImprovingAcousticCritic {

    data class AcousticQualitySnapshot(
        val qualityScore: Int = 92,            // 0..100 overall absolute sound quality score
        val mudIndex: Float = 0f,              // 0..1 (lower = cleaner low-mids)
        val harshnessIndex: Float = 0f,        // 0..1 (lower = smoother treble)
        val vocalClarityIndex: Float = 0.85f,  // 0..1 (higher = clearer voice/dialogue)
        val airDetailIndex: Float = 0.80f,     // 0..1 (higher = crisp open air)
        val dynamicBalanceIndex: Float = 0.85f,// 0..1 (higher = balanced spectrum)
        val selfImprovementCycles: Int = 0,
        val separationClarityIndex: Float = 0.88f,
        val trainingEpochs: Int = 0,
        val emaRewardScore: Float = 86.0f
    )

    data class TrainedAiWeights(
        val vocalWeight: Float = 1.0f,
        val subBassWeight: Float = 1.0f,
        val bassDrumWeight: Float = 1.0f,
        val melodyWeight: Float = 1.0f,
        val airPercussionWeight: Float = 1.0f,
        val mudGain: Float = 1.0f,
        val harshGain: Float = 1.0f,
        val vocalGain: Float = 1.0f,
        val airGain: Float = 1.0f,
        val subGain: Float = 1.0f,
        val trainingEpochs: Int = 0,
        val emaRewardScore: Float = 86.0f
    )

    data class SelfRefinementProposal(
        val bandMicroDeltas10: FloatArray,     // Strictly bounded ±0.12 dB per self-optimization cycle
        val spatialWidthMicroDelta: Float,     // Strictly bounded ±0.02 per cycle
        val qualitySnapshot: AcousticQualitySnapshot,
        val reason: String,
        val trainedSepWeights5: List<Float> = emptyList()
    )

    // Pre-allocated rolling window accumulators & trainable weight vectors (zero GC allocations per frame)
    private val bandSums7 = FloatArray(7)
    private val proposedDeltas10 = FloatArray(10)
    private val sepWeights5 = FloatArray(5) { 1.0f } // 0=vocal, 1=subBass, 2=bassDrum, 3=melody, 4=airPerc
    private val objGains5 = FloatArray(5) { 1.0f }   // 0=mud, 1=harsh, 2=vocal, 3=air, 4=sub
    private var frameCount: Int = 0
    private var lastRefinementMs: Long = 0L
    private var totalSelfImprovementCycles: Int = 0
    private var trainingEpochs: Int = 0
    private var emaRewardScore: Float = 86.0f

    @Volatile
    var latestSnapshot: AcousticQualitySnapshot = AcousticQualitySnapshot()
        private set

    @Synchronized
    fun currentTrainedWeights(): TrainedAiWeights = TrainedAiWeights(
        vocalWeight = sepWeights5[0],
        subBassWeight = sepWeights5[1],
        bassDrumWeight = sepWeights5[2],
        melodyWeight = sepWeights5[3],
        airPercussionWeight = sepWeights5[4],
        mudGain = objGains5[0],
        harshGain = objGains5[1],
        vocalGain = objGains5[2],
        airGain = objGains5[3],
        subGain = objGains5[4],
        trainingEpochs = trainingEpochs,
        emaRewardScore = emaRewardScore
    )

    @Synchronized
    fun loadTrainedSeparationWeights(weights5: List<Float>) {
        if (weights5.size < 5) return
        for (i in 0 until 5) {
            val v = weights5[i]
            sepWeights5[i] = if (v.isFinite()) v.coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX) else 1.0f
        }
    }

    @Synchronized
    fun exportTrainedSeparationWeights5(): List<Float> = List(5) { i ->
        ((sepWeights5[i] * 100f).roundToInt() / 100f).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
    }

    /**
     * Resets the current observation window (e.g. on output device change, track reset, or taste reset).
     */
    @Synchronized
    fun resetWindow() {
        bandSums7.fill(0f)
        proposedDeltas10.fill(0f)
        frameCount = 0
    }

    /**
     * Resets both observation window AND learned AI neural/separation weights back to neutral `1.0f`.
     */
    @Synchronized
    fun resetTrainedWeights() {
        resetWindow()
        sepWeights5.fill(1.0f)
        objGains5.fill(1.0f)
        trainingEpochs = 0
        emaRewardScore = 86.0f
        latestSnapshot = AcousticQualitySnapshot()
    }

    /**
     * Zero-allocation per-frame live observation. Returns a [SelfRefinementProposal] only when
     * enough active audio frames (`>= MIN_FRAMES_PER_WINDOW`) AND cooldown (`>= REFINEMENT_COOLDOWN_MS`)
     * have elapsed so the AI improves smoothly without hunting or oscillating.
     */
    @Synchronized
    fun observeSpectrumFrame(
        fft7: FloatArray,
        effectiveTarget: AudioTarget,
        currentProfileBands10: List<Float>,
        existingResidual: StudioStorageRepository.DeviceTasteResidual?,
        lockedBands10: Set<Int>,
        nowMs: Long = System.currentTimeMillis()
    ): SelfRefinementProposal? {
        if (fft7.size < 7) return null

        var energy = 0f
        for (i in 0 until 7) {
            val v = fft7[i]
            if (v.isFinite()) energy += v.coerceIn(0f, 3f)
        }
        // Ignore silence or near-silent pauses so noise floors never corrupt self-calibration
        if (energy / 7f < MIN_ACTIVE_FRAME_ENERGY) return null

        for (i in 0 until 7) {
            val v = fft7[i]
            bandSums7[i] += if (v.isFinite()) v.coerceIn(0f, 3f) else 0f
        }
        frameCount++

        if (frameCount < MIN_FRAMES_PER_WINDOW) return null
        if (lastRefinementMs > 0L && nowMs >= lastRefinementMs && (nowMs - lastRefinementMs) < REFINEMENT_COOLDOWN_MS) {
            // Keep rolling averages fresh without overflowing
            if (frameCount >= MAX_WINDOW_FRAMES) {
                for (i in 0 until 7) bandSums7[i] *= 0.5f
                frameCount /= 2
            }
            return null
        }

        val inv = 1.0f / frameCount.toFloat()
        val sub = bandSums7[0] * inv        // ~31-80 Hz
        val bass = bandSums7[1] * inv       // ~80-180 Hz
        val lowMid = bandSums7[2] * inv     // ~180-500 Hz (mud zone)
        val vocal = bandSums7[3] * inv      // ~500-1600 Hz (vocal core)
        val upperMid = bandSums7[4] * inv   // ~1.6-4.5 kHz (presence / harshness)
        val treble = bandSums7[5] * inv     // ~4.5-9.5 kHz (sibilance / detail)
        val air = bandSums7[6] * inv        // ~9.5-18 kHz (openness / sparkle)
        val mean = ((sub + bass + lowMid + vocal + upperMid + treble + air) / 7f).coerceAtLeast(0.05f)

        // Reset accumulators for next window immediately
        bandSums7.fill(0f)
        frameCount = 0
        lastRefinementMs = nowMs

        // 1) Compute 5 psychoacoustic indices
        val mudRatio = (lowMid / max((bass + vocal) * 0.5f, 0.08f))
        val mudIndex = ((mudRatio - 1.08f) / 0.65f).coerceIn(0f, 1f)

        val harshRef = max(bass * 0.25f + lowMid * 0.25f + vocal * 0.50f, mean * 0.68f).coerceAtLeast(0.08f)
        val harshRatio = ((upperMid * 0.62f + treble * 0.38f) / harshRef)
        val harshnessIndex = ((harshRatio - 1.25f) / 0.75f).coerceIn(0f, 1f)

        val vocalRatio = (vocal / max((bass + treble) * 0.5f, 0.08f))
        val vocalClarityIndex = ((vocalRatio - 0.50f) / 0.75f).coerceIn(0f, 1f)

        val airRatio = (air / mean)
        val airDetailIndex = ((airRatio - 0.35f) / 0.75f).coerceIn(0f, 1f)

        val maxBand = max(max(max(sub, bass), max(lowMid, vocal)), max(max(upperMid, treble), air))
        val minBand = min(min(min(sub, bass), min(lowMid, vocal)), min(min(upperMid, treble), air))
        val spreadRatio = (maxBand - minBand) / mean
        val dynamicBalanceIndex = (1.0f - ((spreadRatio - 0.85f) / 1.8f)).coerceIn(0.15f, 1f)

        val rawScore = (
            (1.0f - mudIndex) * 24f +
                (1.0f - harshnessIndex) * 24f +
                vocalClarityIndex * 22f +
                airDetailIndex * 14f +
                dynamicBalanceIndex * 16f
            ).roundToInt().coerceIn(35, 100)

        val bassToMudContrast = ((bass / max(lowMid, 0.08f) - 0.65f) / 0.80f).coerceIn(0f, 1f)
        val separationClarityIndex = (
            (1.0f - mudIndex) * 0.34f +
                vocalClarityIndex * 0.28f +
                bassToMudContrast * 0.18f +
                airDetailIndex * 0.20f
            ).coerceIn(0f, 1f)

        // 1B) Online Reward-Gradient AI Self-Training: adapts both psychoacoustic responsiveness
        //     gains (`objGains5`) and 7-stem hardware separation weights (`sepWeights5`) zero-alloc.
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER
        val subRatio = ((sub + bass) * 0.5f) / mean
        val rewardScore = (rawScore * 0.75f + separationClarityIndex * 25f).coerceIn(30f, 100f)
        val lr = if (rewardScore >= emaRewardScore) 0.035f else 0.055f

        if (mudIndex > 0.22f) {
            objGains5[0] = (objGains5[0] + lr * mudIndex).coerceIn(OBJ_GAIN_MIN, OBJ_GAIN_MAX)
            sepWeights5[0] = (sepWeights5[0] + lr * 0.45f * mudIndex).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
            sepWeights5[3] = (sepWeights5[3] + lr * 0.55f * mudIndex).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
        } else {
            objGains5[0] = (objGains5[0] * 0.985f + 1.0f * 0.015f).coerceIn(OBJ_GAIN_MIN, OBJ_GAIN_MAX)
        }
        if (harshnessIndex > 0.24f) {
            objGains5[1] = (objGains5[1] + lr * harshnessIndex).coerceIn(OBJ_GAIN_MIN, OBJ_GAIN_MAX)
            sepWeights5[4] = (sepWeights5[4] - lr * 0.40f * harshnessIndex).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
        } else if (airDetailIndex < 0.55f) {
            objGains5[3] = (objGains5[3] + lr * (0.60f - airDetailIndex)).coerceIn(OBJ_GAIN_MIN, OBJ_GAIN_MAX)
            sepWeights5[4] = (sepWeights5[4] + lr * 0.65f * (0.60f - airDetailIndex)).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
        }
        if (vocalClarityIndex < 0.62f) {
            val gap = (0.66f - vocalClarityIndex).coerceIn(0f, 0.66f)
            objGains5[2] = (objGains5[2] + lr * gap).coerceIn(OBJ_GAIN_MIN, OBJ_GAIN_MAX)
            sepWeights5[0] = (sepWeights5[0] + lr * 0.75f * gap).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
        }
        if (!isPhoneSpeaker && subRatio < 0.76f) {
            val gap = (0.80f - subRatio).coerceIn(0f, 0.80f)
            objGains5[4] = (objGains5[4] + lr * gap).coerceIn(OBJ_GAIN_MIN, OBJ_GAIN_MAX)
            sepWeights5[1] = (sepWeights5[1] + lr * 0.70f * gap).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
            sepWeights5[2] = (sepWeights5[2] + lr * 0.55f * gap).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
        } else if (subRatio > 1.50f) {
            sepWeights5[1] = (sepWeights5[1] - lr * 0.55f).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
            sepWeights5[2] = (sepWeights5[2] + lr * 0.25f).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
        }
        if (bassToMudContrast < 0.55f) {
            sepWeights5[2] = (sepWeights5[2] + lr * 0.45f * (0.60f - bassToMudContrast)).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
            sepWeights5[3] = (sepWeights5[3] + lr * 0.35f * (0.60f - bassToMudContrast)).coerceIn(SEP_WEIGHT_MIN, SEP_WEIGHT_MAX)
        }
        emaRewardScore = (emaRewardScore * 0.78f + rewardScore * 0.22f).coerceIn(30f, 100f)
        trainingEpochs++

        // 2) Synthesize strictly bounded micro-refinements (±0.12 dB per step, never exceeding ±1.5 dB total)
        proposedDeltas10.fill(0f)
        var primaryReason = "Acoustic balance optimal ($rawScore/100)"
        var maxChange = 0f

        // A. Mud-freedom refinement (Band 3 = 250 Hz, slight Band 2 = 125 Hz)
        if (mudIndex > 0.22f) {
            val cut = -(mudIndex * MAX_STEP_DB * objGains5[0]).coerceIn(0.03f, MAX_STEP_DB)
            proposedDeltas10[3] += cut
            proposedDeltas10[2] += cut * 0.45f
            if (abs(cut) > maxChange) {
                maxChange = abs(cut)
                primaryReason = "Self-tuned 250Hz mud clarity"
            }
        }

        // B. De-harshness / fatigue control (Band 7 = 4 kHz, Band 8 = 8 kHz)
        if (harshnessIndex > 0.24f) {
            val trim = -(harshnessIndex * MAX_STEP_DB * objGains5[1]).coerceIn(0.03f, MAX_STEP_DB)
            proposedDeltas10[7] += trim
            proposedDeltas10[8] += trim * 0.65f
            if (abs(trim) > maxChange) {
                maxChange = abs(trim)
                primaryReason = "Self-smoothed 4-8kHz harshness"
            }
        }

        // C. Vocal intelligibility restoration (Band 5 = 1 kHz, Band 6 = 2 kHz)
        if (vocalClarityIndex < 0.58f) {
            val lift = ((0.62f - vocalClarityIndex) * 0.20f * objGains5[2]).coerceIn(0.02f, MAX_STEP_DB * 0.85f)
            proposedDeltas10[5] += lift
            proposedDeltas10[6] += lift * 0.70f
            if (abs(lift) > maxChange) {
                maxChange = abs(lift)
                primaryReason = "Self-enhanced vocal center clarity"
            }
        }

        // D. Upper-air detail & openness (Band 9 = 16 kHz) when treble is dark and NOT harsh
        if (airDetailIndex < 0.52f && harshnessIndex < 0.20f) {
            val sparkle = ((0.56f - airDetailIndex) * 0.20f * objGains5[3]).coerceIn(0.02f, MAX_STEP_DB * 0.80f)
            proposedDeltas10[9] += sparkle
            if (abs(sparkle) > maxChange) {
                maxChange = abs(sparkle)
                primaryReason = "Self-opened 16kHz studio air"
            }
        }

        // E. Sub-bass foundation (Bands 0–1 = 31–62 Hz) — strictly skipped on PHONE_SPEAKER micro-drivers!
        if (!isPhoneSpeaker && subRatio < 0.72f) {
            val warm = ((0.76f - subRatio) * 0.22f * objGains5[4]).coerceIn(0.02f, MAX_STEP_DB * 0.80f)
            proposedDeltas10[0] += warm * 0.75f
            proposedDeltas10[1] += warm
            if (abs(warm) > maxChange) {
                maxChange = abs(warm)
                primaryReason = "Self-deepened sub-bass foundation"
            }
        } else if (subRatio > 1.55f) {
            // Tighten boomy bass overhang across all targets (extra protection on PHONE_SPEAKER)
            val tighten = -((subRatio - 1.50f) * 0.16f).coerceIn(0.02f, MAX_STEP_DB)
            proposedDeltas10[0] += tighten
            proposedDeltas10[1] += tighten * (if (isPhoneSpeaker) 0.90f else 0.65f)
            if (abs(tighten) > maxChange) {
                maxChange = abs(tighten)
                primaryReason = "Self-tightened bass overhang"
            }
        }

        // Enforce locked bands and autonomous ceiling (±1.5 dB total residual cap)
        var anyEffectiveChange = false
        for (i in 0 until 10) {
            if (i in lockedBands10) {
                proposedDeltas10[i] = 0f
                continue
            }
            val currentLearned = existingResidual?.bandDeltas?.getOrElse(i) { 0f } ?: 0f
            val curBand = currentProfileBands10.getOrElse(i) { 0f }
            val step = proposedDeltas10[i].coerceIn(-MAX_STEP_DB, MAX_STEP_DB)
            // Keep autonomous residual strictly inside ±AUTONOMOUS_CEILING_DB and profile inside ±8.5 dB
            val targetLearned = (currentLearned + step).coerceIn(-AUTONOMOUS_CEILING_DB, AUTONOMOUS_CEILING_DB)
            val clampedStep = if (abs(curBand + (targetLearned - currentLearned)) <= 8.5f) {
                targetLearned - currentLearned
            } else {
                0f
            }
            proposedDeltas10[i] = clampedStep
            if (abs(clampedStep) >= 0.015f) anyEffectiveChange = true
        }

        val widthMicroDelta = when {
            harshnessIndex > 0.45f -> -0.015f
            airDetailIndex < 0.45f && vocalClarityIndex >= 0.65f && !isPhoneSpeaker -> 0.015f
            else -> 0f
        }

        if (anyEffectiveChange || abs(widthMicroDelta) >= 0.01f) {
            totalSelfImprovementCycles++
        }

        val snap = AcousticQualitySnapshot(
            qualityScore = rawScore,
            mudIndex = mudIndex,
            harshnessIndex = harshnessIndex,
            vocalClarityIndex = vocalClarityIndex,
            airDetailIndex = airDetailIndex,
            dynamicBalanceIndex = dynamicBalanceIndex,
            selfImprovementCycles = totalSelfImprovementCycles,
            separationClarityIndex = separationClarityIndex,
            trainingEpochs = trainingEpochs,
            emaRewardScore = emaRewardScore
        )
        latestSnapshot = snap

        if (!anyEffectiveChange && abs(widthMicroDelta) < 0.01f) {
            return null
        }

        return SelfRefinementProposal(
            bandMicroDeltas10 = proposedDeltas10.copyOf(),
            spatialWidthMicroDelta = widthMicroDelta,
            qualitySnapshot = snap,
            reason = primaryReason,
            trainedSepWeights5 = exportTrainedSeparationWeights5()
        )
    }

    /**
     * Runs a deterministic offline self-training epoch across a list of acoustic spectra so the AI
     * refines its per-device residual and separation weights iteratively without cloud calls.
     */
    @Synchronized
    fun runSelfTrainingEpoch(
        trainingSpectra7: List<FloatArray>,
        effectiveTarget: AudioTarget,
        initialProfileBands10: List<Float>,
        initialResidual: StudioStorageRepository.DeviceTasteResidual? = null,
        lockedBands10: Set<Int> = emptySet(),
        startTimeMs: Long = 10_000L
    ): Pair<StudioStorageRepository.DeviceTasteResidual, TrainedAiWeights> {
        var residual = initialResidual ?: StudioStorageRepository.DeviceTasteResidual()
        val workingBands = initialProfileBands10.takeIf { it.size == 10 }?.toMutableList() ?: MutableList(10) { 0f }
        var now = startTimeMs
        for (spectrum in trainingSpectra7) {
            if (spectrum.size < 7) continue
            resetWindow()
            var proposal: SelfRefinementProposal? = null
            for (f in 0 until MIN_FRAMES_PER_WINDOW) {
                proposal = observeSpectrumFrame(
                    fft7 = spectrum,
                    effectiveTarget = effectiveTarget,
                    currentProfileBands10 = workingBands,
                    existingResidual = residual,
                    lockedBands10 = lockedBands10,
                    nowMs = now
                )
                now += 40L
            }
            if (proposal != null) {
                residual = foldSelfRefinement(residual, proposal)
                for (i in 0 until 10) {
                    if (i !in lockedBands10) {
                        workingBands[i] = (workingBands[i] + proposal.bandMicroDeltas10[i]).coerceIn(-8.5f, 8.5f)
                    }
                }
            }
            now += REFINEMENT_COOLDOWN_MS + 100L
        }
        return residual to currentTrainedWeights()
    }

    companion object {
        const val MIN_FRAMES_PER_WINDOW: Int = 16
        const val MAX_WINDOW_FRAMES: Int = 64
        const val REFINEMENT_COOLDOWN_MS: Long = 8_000L
        const val MIN_ACTIVE_FRAME_ENERGY: Float = 0.14f
        const val MAX_STEP_DB: Float = 0.12f
        const val AUTONOMOUS_CEILING_DB: Float = 1.50f
        const val SEP_WEIGHT_MIN: Float = 0.85f
        const val SEP_WEIGHT_MAX: Float = 1.25f
        const val OBJ_GAIN_MIN: Float = 0.80f
        const val OBJ_GAIN_MAX: Float = 1.30f

        /**
         * Folds an autonomous acoustic self-refinement gently into an existing per-device
         * [StudioStorageRepository.DeviceTasteResidual] without overwriting explicit user taste.
         */
        fun foldSelfRefinement(
            existing: StudioStorageRepository.DeviceTasteResidual?,
            proposal: SelfRefinementProposal
        ): StudioStorageRepository.DeviceTasteResidual {
            val prevBands = existing?.bandDeltas?.takeIf { it.size == 10 } ?: List(10) { 0f }
            val nextBands = List(10) { i ->
                val raw = prevBands[i] + proposal.bandMicroDeltas10.getOrElse(i) { 0f }
                if (raw.isFinite()) raw.coerceIn(-StudioStorageRepository.TASTE_BAND_DELTA_MAX_DB, StudioStorageRepository.TASTE_BAND_DELTA_MAX_DB) else prevBands[i]
            }
            val prevWidth = existing?.spatialWidthDelta ?: 0f
            val nextWidth = (prevWidth + proposal.spatialWidthMicroDelta)
                .let { if (it.isFinite()) it.coerceIn(-StudioStorageRepository.TASTE_WIDTH_DELTA_MAX, StudioStorageRepository.TASTE_WIDTH_DELTA_MAX) else prevWidth }
            val nextCount = ((existing?.sampleCount ?: 0) + 1).coerceAtMost(999)
            val nextWeights = if (proposal.trainedSepWeights5.size == 5) {
                proposal.trainedSepWeights5
            } else {
                existing?.trainedSepWeights ?: emptyList()
            }
            return StudioStorageRepository.DeviceTasteResidual(
                bandDeltas = nextBands,
                spatialWidthDelta = nextWidth,
                sampleCount = nextCount,
                trainedSepWeights = nextWeights
            )
        }
    }
}
