package com.example.dsp

import com.example.data.StudioStorageRepository
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.MasterDspMode
import com.example.model.SpatialRenderMode
import com.example.model.StudioPreset
import kotlin.math.abs
import kotlin.math.log10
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

    /**
     * Live audio telemetry snapshot consumed by [evaluateAll236Presets].
     * Captures sub-bass, bass, low-mid, mid, vocal presence, treble, air energy,
     * spectral centroid, and dynamic range from [com.example.audio.AudioTelemetryMonitor].
     */
    data class LiveAcousticTelemetry(
        val subBass: Float = 0.85f,
        val bass: Float = 0.90f,
        val lowMid: Float = 0.82f,
        val mid: Float = 0.92f,
        val vocalPresence: Float = 0.95f,
        val treble: Float = 0.90f,
        val air: Float = 0.85f,
        val spectralCentroidHz: Float = 1850f,
        val normalizedCentroid: Float = 0.48f,
        val dynamicRangeDb: Float = 9.5f,
        val meanEnergy: Float = 0.88f,
        val crestFactor: Float = 1.24f
    ) {
        fun toFft7(): FloatArray = floatArrayOf(
            subBass, bass, lowMid, mid, vocalPresence, treble, air
        )

        companion object {
            private val BAND_CENTER_HZ = floatArrayOf(48f, 110f, 260f, 950f, 2600f, 6500f, 13000f)

            fun fromFft7(
                fft7: FloatArray,
                spectralCentroidHz: Float? = null,
                dynamicRangeDb: Float? = null
            ): LiveAcousticTelemetry {
                val s = safeVal(fft7, 0, 0.85f)
                val b = safeVal(fft7, 1, 0.90f)
                val lm = safeVal(fft7, 2, 0.82f)
                val m = safeVal(fft7, 3, 0.92f)
                val vp = safeVal(fft7, 4, 0.95f)
                val tr = safeVal(fft7, 5, 0.90f)
                val ar = safeVal(fft7, 6, 0.85f)
                val vals = floatArrayOf(s, b, lm, m, vp, tr, ar)
                var sum = 0f
                var maxV = 0.05f
                var minV = 3.0f
                var weightedHz = 0f
                for (i in 0 until 7) {
                    val v = vals[i]
                    sum += v
                    if (v > maxV) maxV = v
                    if (v < minV) minV = v
                    weightedHz += v * BAND_CENTER_HZ[i]
                }
                val mean = (sum / 7f).coerceAtLeast(0.05f)
                val computedCentroidHz = (weightedHz / sum.coerceAtLeast(0.05f)).coerceIn(80f, 14000f)
                val finalCentroidHz = spectralCentroidHz?.takeIf { it.isFinite() && it > 20f }
                    ?.coerceIn(80f, 16000f) ?: computedCentroidHz
                val normCentroid = ((log10(finalCentroidHz.toDouble()) - 1.9) / 2.25)
                    .toFloat()
                    .coerceIn(0.05f, 0.98f)
                val crest = (maxV / mean).coerceIn(1.0f, 2.8f)
                val computedDynamicRange = (20.0 * log10((maxV / minV.coerceAtLeast(0.08f)).toDouble()))
                    .toFloat()
                    .coerceIn(3.0f, 18.0f)
                val finalDynamicRange = dynamicRangeDb?.takeIf { it.isFinite() }
                    ?.coerceIn(2.0f, 22.0f) ?: computedDynamicRange

                return LiveAcousticTelemetry(
                    subBass = s,
                    bass = b,
                    lowMid = lm,
                    mid = m,
                    vocalPresence = vp,
                    treble = tr,
                    air = ar,
                    spectralCentroidHz = finalCentroidHz,
                    normalizedCentroid = normCentroid,
                    dynamicRangeDb = finalDynamicRange,
                    meanEnergy = mean,
                    crestFactor = crest
                )
            }

            private fun safeVal(arr: FloatArray, idx: Int, fallback: Float): Float {
                if (idx >= arr.size) return fallback
                val v = arr[idx]
                return if (v.isFinite()) v.coerceIn(0f, 3.0f) else fallback
            }
        }
    }

    data class Preset236CandidateScore(
        val preset: StudioPreset,
        val totalScore: Float,
        val telemetryScore: Float,
        val metadataScore: Float,
        val clippingPenalty: Float,
        val muddinessPenalty: Float
    )

    data class Full236PresetEvaluation(
        val topPreset: StudioPreset,
        val topScore: Float,
        val runnerUpPreset: StudioPreset?,
        val runnerUpScore: Float,
        val scoreMargin: Float,
        val confidence: Float,
        val reason: String,
        val evaluatedCount: Int,
        val clippingPenaltyApplied: Float,
        val muddinessPenaltyApplied: Float,
        val scoresByPresetId: Map<String, Float>,
        val topCandidates: List<Preset236CandidateScore>
    ) {
        fun scoreForPreset(presetId: String?): Float? = presetId?.let { scoresByPresetId[it] }
    }

    /** Instance convenience wrapper around [evaluateAll236Presets]. */
    fun scoreAll236Presets(
        telemetry: LiveAcousticTelemetry,
        trackTitle: String = "",
        trackArtist: String = "",
        trackGenreHint: String = "",
        trackPackageName: String = "",
        effectiveTarget: AudioTarget = AudioTarget.WIRED_USB,
        outputKind: ConnectedOutputKind = ConnectedOutputKind.WIRED_HEADPHONES,
        currentPresetId: String? = null,
        hiddenPresetIds: Set<String> = emptySet(),
        estimatedBpm: Float = 104f,
        onsetFlux: Float = 0.24f
    ): Full236PresetEvaluation = evaluateAll236Presets(
        telemetry = telemetry,
        trackTitle = trackTitle,
        trackArtist = trackArtist,
        trackGenreHint = trackGenreHint,
        trackPackageName = trackPackageName,
        effectiveTarget = effectiveTarget,
        outputKind = outputKind,
        currentPresetId = currentPresetId,
        hiddenPresetIds = hiddenPresetIds,
        estimatedBpm = estimatedBpm,
        onsetFlux = onsetFlux
    )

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
         * Evaluates and scores **every single one of all 236 selectable built-in presets**
         * against both live audio telemetry and track metadata, penalizing presets that would
         * cause clipping or muddiness on bass-heavy, loud, or congested tracks.
         */
        fun evaluateAll236Presets(
            telemetry: LiveAcousticTelemetry,
            trackTitle: String = "",
            trackArtist: String = "",
            trackGenreHint: String = "",
            trackPackageName: String = "",
            effectiveTarget: AudioTarget = AudioTarget.WIRED_USB,
            outputKind: ConnectedOutputKind = ConnectedOutputKind.WIRED_HEADPHONES,
            currentPresetId: String? = null,
            hiddenPresetIds: Set<String> = emptySet(),
            estimatedBpm: Float = 104f,
            onsetFlux: Float = 0.24f
        ): Full236PresetEvaluation {
            val catalog = CentroidBankEngine.getIndexed236Presets()
            val fft7 = telemetry.toFft7()
            val combinedMetaRaw = listOf(trackTitle, trackArtist, trackGenreHint)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .trim()
            val cleanMetaLower = combinedMetaRaw.lowercase()
            val metaWordSet = extractMetaWordSet(cleanMetaLower)
            val hasMeaningfulMetadata = cleanMetaLower.isNotBlank() && cleanMetaLower != "live acoustic stream"

            val songClassification = PresetLibraryAiIntelligence.classifySongAndSection(
                fft7 = fft7,
                cleanTitle = cleanMetaLower,
                packageName = trackPackageName,
                estimatedBpm = estimatedBpm,
                onsetFlux = onsetFlux,
                meanEnergy = telemetry.meanEnergy,
                crestRatio = telemetry.crestFactor
            )

            // Precompute live track overload / muddiness diagnostics
            val bassEnergy = telemetry.subBass * 0.55f + telemetry.bass * 0.45f
            val bassHeavyTrack = bassEnergy >= 1.16f || telemetry.subBass >= 1.28f || telemetry.bass >= 1.24f
            val loudCompressedTrack = telemetry.meanEnergy >= 1.02f || telemetry.dynamicRangeDb <= 6.8f
            val mudExcess = (telemetry.lowMid - telemetry.vocalPresence * 0.72f).coerceAtLeast(0f)
            val muddyTrack = telemetry.lowMid >= 1.06f || mudExcess >= 0.24f
            val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER ||
                outputKind == ConnectedOutputKind.PHONE_SPEAKER

            val scoresById = HashMap<String, Float>(catalog.size * 2)
            var bestCandidate: Preset236CandidateScore? = null
            var runnerUpCandidate: Preset236CandidateScore? = null
            var bestEntry: CentroidBankEngine.Preset236IndexEntry? = null
            var evaluatedCount = 0

            val topFive = ArrayList<Preset236CandidateScore>(6)

            for (entry in catalog) {
                evaluatedCount++
                val isHidden = entry.id in hiddenPresetIds

                // 1. Live Audio Telemetry Fit (7-band signature + spectral centroid + dynamic range)
                var diff7 = 0f
                val sig7 = entry.acousticSignature7
                diff7 += abs(telemetry.subBass - sig7[0]) * 1.25f
                diff7 += abs(telemetry.bass - sig7[1]) * 1.15f
                diff7 += abs(telemetry.lowMid - sig7[2]) * 1.00f
                diff7 += abs(telemetry.mid - sig7[3]) * 1.15f
                diff7 += abs(telemetry.vocalPresence - sig7[4]) * 1.20f
                diff7 += abs(telemetry.treble - sig7[5]) * 1.05f
                diff7 += abs(telemetry.air - sig7[6]) * 0.90f
                val weightedMae7 = diff7 / 7.70f
                val spectrumFit = (12.5f - weightedMae7 * 17.5f).coerceIn(-6.0f, 12.5f)

                val centroidDiff = abs(telemetry.normalizedCentroid - entry.spectralCentroidNorm)
                val centroidScore = ((1f - centroidDiff * 2.1f) * 4.2f).coerceIn(-2.2f, 4.2f)

                val drDiff = abs(telemetry.dynamicRangeDb - entry.preferredDynamicRangeDb)
                val dynamicRangeScore = ((1f - (drDiff / 9.0f)) * 4.0f).coerceIn(-2.5f, 4.0f)

                val songTypeBonus = if (entry.songType == songClassification.songType) 5.5f else 0f

                // Psychoacoustic contour synergy
                var contourSynergy = 0f
                if (telemetry.vocalPresence >= 1.05f && entry.vocalPresenceBoostDb in 0.4f..3.6f && entry.bassBoostEnergyDb <= 2.4f) {
                    contourSynergy += 1.6f
                }
                if (telemetry.dynamicRangeDb >= 11.5f && entry.loudnessLoad <= 0.45f) {
                    contourSynergy += 1.8f
                }
                if (telemetry.subBass >= 1.20f && entry.preset.masterDsp == MasterDspMode.VOCAL_CLARITY) {
                    contourSynergy -= 3.2f
                }

                // Output hardware fit
                var targetBonus = 0f
                if (isPhoneSpeaker && entry.preset.spatialMode == SpatialRenderMode.CROSSTALK_CANCEL) {
                    targetBonus += 1.8f
                } else if (outputKind == ConnectedOutputKind.USB_DAC && entry.preset.masterDsp == MasterDspMode.REFERENCE_LINEAR) {
                    targetBonus += 1.6f
                } else if (outputKind == ConnectedOutputKind.BLUETOOTH_SPEAKER && entry.bassBoostEnergyDb in 1.0f..3.5f) {
                    targetBonus += 1.1f
                }

                val telemetryScore = spectrumFit + centroidScore + dynamicRangeScore + songTypeBonus + contourSynergy + targetBonus

                // 2. Track Metadata Matching (title, artist, genre/mood keywords)
                var metadataScore = 0f
                if (hasMeaningfulMetadata) {
                    val titleLower = entry.title.lowercase()
                    var exactBonus = 0f
                    if (containsWholePhrase(cleanMetaLower, titleLower)) {
                        exactBonus = 28.0f + (titleLower.length.coerceAtMost(22) * 0.25f)
                    } else {
                        for (phrase in entry.exactPhrases) {
                            if (containsWholePhrase(cleanMetaLower, phrase)) {
                                exactBonus = max(exactBonus, 23.0f + (phrase.length.coerceAtMost(18) * 0.22f))
                            }
                        }
                    }
                    var specificHits = 0
                    for (tok in entry.specificTokens) {
                        if (tok in metaWordSet) {
                            specificHits++
                            if (specificHits >= 4) break
                        }
                    }
                    var tagHits = 0
                    for (tag in entry.genreMoodTags) {
                        if (tag in metaWordSet) {
                            tagHits++
                            if (tagHits >= 5) break
                        }
                    }
                    metadataScore = when {
                        exactBonus > 0f -> exactBonus + (specificHits * 1.8f).coerceAtMost(5.0f)
                        specificHits > 0 -> (16.0f + (specificHits - 1) * 4.2f + tagHits * 0.6f).coerceAtMost(25.0f)
                        tagHits > 0 -> (tagHits * 2.8f).coerceAtMost(11.5f)
                        else -> 0f
                    }
                }

                // 3. Clipping & Muddiness Protection Penalties
                var clippingPenalty = 0f
                if (bassHeavyTrack || loudCompressedTrack) {
                    val bassSeverity = ((bassEnergy - 1.05f) / 0.65f).coerceIn(0f, 1.4f)
                    val loudSeverity = (
                        ((telemetry.meanEnergy - 0.95f) / 0.55f).coerceIn(0f, 1.2f) +
                            ((7.5f - telemetry.dynamicRangeDb) / 4.5f).coerceIn(0f, 1.2f)
                        ).coerceIn(0f, 1.5f)
                    val overloadSeverity = max(bassSeverity, loudSeverity)

                    if (entry.bassBoostEnergyDb > 1.8f) {
                        clippingPenalty += (entry.bassBoostEnergyDb - 1.8f) * (1.55f + overloadSeverity * 1.45f)
                    }
                    if (entry.maxPositiveBoostDb > 3.2f) {
                        clippingPenalty += (entry.maxPositiveBoostDb - 3.2f) * (1.15f + overloadSeverity * 1.10f)
                    }
                    if (entry.preset.bassBoost && bassHeavyTrack) {
                        clippingPenalty += 2.6f * bassSeverity.coerceAtLeast(0.5f)
                    }
                    if (entry.preset.subExciterAmount >= 0.55f && bassHeavyTrack) {
                        clippingPenalty += 1.9f * bassSeverity.coerceAtLeast(0.5f)
                    }
                    if (entry.headroomPreampDb > -0.6f && loudCompressedTrack) {
                        clippingPenalty += (entry.headroomPreampDb + 0.6f) * 2.4f
                    }
                    if (entry.loudnessLoad > 0.68f && loudCompressedTrack) {
                        clippingPenalty += (entry.loudnessLoad - 0.68f) * 8.5f
                    }
                }
                if (isPhoneSpeaker && entry.bassBoostEnergyDb > 2.2f) {
                    clippingPenalty += (entry.bassBoostEnergyDb - 2.2f) * 2.1f
                }
                clippingPenalty = clippingPenalty.coerceIn(0f, 18.0f)

                var muddinessPenalty = 0f
                if (muddyTrack || bassHeavyTrack) {
                    val mudSeverity = max(
                        ((telemetry.lowMid - 0.95f) / 0.55f).coerceIn(0f, 1.4f),
                        (mudExcess / 0.35f).coerceIn(0f, 1.4f)
                    )
                    if (entry.lowMidBoostDb > 0.35f) {
                        muddinessPenalty += (entry.lowMidBoostDb - 0.35f) * (2.2f + mudSeverity * 1.8f)
                    }
                    if (entry.bassBoostEnergyDb > 2.5f && entry.vocalPresenceBoostDb < 0f && muddyTrack) {
                        muddinessPenalty += 2.2f * mudSeverity.coerceAtLeast(0.5f)
                    }
                }
                muddinessPenalty = muddinessPenalty.coerceIn(0f, 12.0f)
                val cleanMudBonus = if (muddyTrack && entry.lowMidBoostDb <= -0.5f && entry.vocalPresenceBoostDb >= 0.4f) {
                    2.2f
                } else {
                    0f
                }

                val tinyTieBreak = if (currentPresetId != null && entry.id == currentPresetId) 0.15f else 0f
                val hiddenPenalty = if (isHidden) -1000f else 0f

                val rawTotal = telemetryScore + metadataScore + cleanMudBonus + tinyTieBreak - clippingPenalty - muddinessPenalty + hiddenPenalty
                val safeTotal = if (rawTotal.isFinite()) rawTotal else -999f
                scoresById[entry.id] = safeTotal

                val candidate = Preset236CandidateScore(
                    preset = entry.preset,
                    totalScore = safeTotal,
                    telemetryScore = telemetryScore,
                    metadataScore = metadataScore,
                    clippingPenalty = clippingPenalty,
                    muddinessPenalty = muddinessPenalty
                )

                if (bestCandidate == null || safeTotal > bestCandidate.totalScore) {
                    runnerUpCandidate = bestCandidate
                    bestCandidate = candidate
                    bestEntry = entry
                } else if (runnerUpCandidate == null || safeTotal > runnerUpCandidate.totalScore) {
                    runnerUpCandidate = candidate
                }

                if (topFive.size < 5 || safeTotal > topFive.last().totalScore) {
                    topFive.add(candidate)
                    topFive.sortByDescending { it.totalScore }
                    if (topFive.size > 5) topFive.removeAt(topFive.lastIndex)
                }
            }

            val winner = bestCandidate ?: Preset236CandidateScore(
                preset = catalog.first().preset,
                totalScore = 0f,
                telemetryScore = 0f,
                metadataScore = 0f,
                clippingPenalty = 0f,
                muddinessPenalty = 0f
            )
            val winnerEntry = bestEntry ?: catalog.first()
            val runnerScore = runnerUpCandidate?.totalScore ?: (winner.totalScore - 1f)
            val margin = (winner.totalScore - runnerScore).coerceAtLeast(0f)

            val rawConfidence = (
                0.42f +
                    (winner.telemetryScore.coerceIn(0f, 22f) / 22f) * 0.24f +
                    (winner.metadataScore.coerceIn(0f, 28f) / 28f) * 0.22f +
                    (margin.coerceIn(0f, 8f) / 8f) * 0.14f -
                    ((winner.clippingPenalty + winner.muddinessPenalty) * 0.02f)
                ).coerceIn(0.30f, 0.99f)
            val safeConfidence = if (rawConfidence.isFinite()) rawConfidence else 0.72f

            val reason = buildMatchReason(
                winner = winner,
                entry = winnerEntry,
                telemetry = telemetry,
                songType = songClassification.songType,
                bassHeavyTrack = bassHeavyTrack,
                loudCompressedTrack = loudCompressedTrack,
                muddyTrack = muddyTrack
            )

            return Full236PresetEvaluation(
                topPreset = winner.preset,
                topScore = winner.totalScore,
                runnerUpPreset = runnerUpCandidate?.preset,
                runnerUpScore = runnerScore,
                scoreMargin = margin,
                confidence = safeConfidence,
                reason = reason,
                evaluatedCount = evaluatedCount,
                clippingPenaltyApplied = winner.clippingPenalty,
                muddinessPenaltyApplied = winner.muddinessPenalty,
                scoresByPresetId = scoresById,
                topCandidates = topFive
            )
        }

        private fun buildMatchReason(
            winner: Preset236CandidateScore,
            entry: CentroidBankEngine.Preset236IndexEntry,
            telemetry: LiveAcousticTelemetry,
            songType: PresetLibraryAiIntelligence.SongType,
            bassHeavyTrack: Boolean,
            loudCompressedTrack: Boolean,
            muddyTrack: Boolean
        ): String {
            return when {
                muddyTrack && entry.lowMidBoostDb <= -0.4f ->
                    "Cleaned muddy low-mids + vocal clarity"
                (bassHeavyTrack || loudCompressedTrack) && entry.bassBoostEnergyDb <= 2.2f && entry.headroomPreampDb <= -0.6f ->
                    "Controlled heavy bass + safe headroom"
                songType == PresetLibraryAiIntelligence.SongType.INDIAN_FOLK_PAHARI ->
                    "Matched Pahari folk rhythm + bright acoustics"
                songType == PresetLibraryAiIntelligence.SongType.CLASSICAL_ORCHESTRAL || telemetry.dynamicRangeDb >= 12.5f ->
                    "Matched wide orchestral dynamic range"
                songType == PresetLibraryAiIntelligence.SongType.ELECTRONIC_EDM_CLUB ->
                    "Matched tight sub-bass + crisp synth air"
                songType == PresetLibraryAiIntelligence.SongType.HIPHOP_TRAP_RNB ->
                    "Matched deep 808 punch + clean vocals"
                songType == PresetLibraryAiIntelligence.SongType.ROCK_METAL_PUNK ->
                    "Matched driving guitars + punchy mids"
                songType == PresetLibraryAiIntelligence.SongType.JAZZ_BLUES_SOUL ->
                    "Matched warm lounge mids + smooth brass"
                songType == PresetLibraryAiIntelligence.SongType.ACOUSTIC_BALLAD_CHILL ->
                    "Matched warm vocals + acoustic mids"
                songType == PresetLibraryAiIntelligence.SongType.SPEECH_PODCAST ->
                    "Matched crisp vocal presence + low-rumble cut"
                winner.metadataScore >= 16f && telemetry.vocalPresence >= 1.0f ->
                    "Matched track genre + clear vocal presence"
                telemetry.vocalPresence >= 1.05f && telemetry.treble >= 0.95f ->
                    "Matched warm vocals + airy treble detail"
                telemetry.subBass >= 1.15f ->
                    "Matched deep low-end + balanced highs"
                else ->
                    "Matched spectral balance across 236 presets"
            }
        }

        private fun extractMetaWordSet(cleanLower: String): Set<String> {
            if (cleanLower.isBlank()) return emptySet()
            val out = HashSet<String>(16)
            var start = -1
            for (i in cleanLower.indices) {
                val c = cleanLower[i]
                val isWord = (c in 'a'..'z') || (c in '0'..'9')
                if (isWord) {
                    if (start < 0) start = i
                } else if (start >= 0) {
                    if (i - start >= 2) out.add(cleanLower.substring(start, i))
                    start = -1
                }
            }
            if (start >= 0 && cleanLower.length - start >= 2) {
                out.add(cleanLower.substring(start))
            }
            return out
        }

        private fun containsWholePhrase(haystack: String, phrase: String): Boolean {
            if (phrase.isBlank() || haystack.length < phrase.length) return false
            var idx = haystack.indexOf(phrase)
            while (idx >= 0) {
                val beforeOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
                val afterIdx = idx + phrase.length
                val afterOk = afterIdx >= haystack.length || !haystack[afterIdx].isLetterOrDigit()
                if (beforeOk && afterOk) return true
                idx = haystack.indexOf(phrase, idx + 1)
            }
            return false
        }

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
