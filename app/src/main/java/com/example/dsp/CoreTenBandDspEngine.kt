package com.example.dsp

import com.example.model.BAND_FREQUENCIES
import com.example.model.DeviceProfile
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Core 10-Band Low-Latency DSP Engine backed by a read-only [java.nio.MappedByteBuffer]
 * via [MappedLutBankReader].
 *
 * Architecture & 4 GB RAM Guarantees:
 * - Precomputes a binary 10-band Peaking-EQ Biquad Coefficient Lookup Table (`EQB1`) for all
 *   10 ISO center frequencies (`31..16000 Hz`) across `-12.0..+12.0 dB` (`0.5 dB` resolution,
 *   49 gain steps × 10 bands × 5 IEEE-754 floats) and maps it with `FileChannel.MapMode.READ_ONLY`
 *   in OS page cache (zero JVM heap allocation).
 * - O(1) instant coefficient lookup directly from [MappedByteBuffer] with zero per-buffer
 *   trigonometric/pow math or GC allocations.
 * - Lock-free pre-allocated ring-staged parameter handoff (`AtomicReference<StageSnapshot>`)
 *   so [configureFromProfile] never mutates active filter coefficients mid-frame during
 *   [processStereoInterleaved], paired with per-sample ~10 ms one-pole smoothing for preamp,
 *   L/R balance, stereo width, and bypass wet/dry crossfade.
 * - Executes a zero-allocation Direct Form II Transposed 10-band stereo biquad cascade with:
 *   * Clamped zero-drop Preamp (`-2.0..0.0 dB`)
 *   * Phase-coherent mono sub-bass anchor (`< 120–150 Hz`)
 *   * 360° Speaker Map azimuth/distance spatial gain matrix
 *   * True-Peak Limiter (`-0.5 dBTP` default)
 */
class CoreTenBandDspEngine(
    private val bankDir: File,
    private val sampleRateHz: Int = DEFAULT_SAMPLE_RATE
) : Closeable {

    data class SpatialGeometryMetrics(
        val stageBalance: Float,     // -1.0 (Left) .. 0.0 (Center) .. +1.0 (Right)
        val azimuthSpreadDeg: Float, // Effective angular spread across routed speakers (0..360 deg)
        val averageDistance: Float,  // Mean normalized distance from listener sweet-spot (0..1)
        val activeNodeCount: Int
    )

    /** Pre-allocated immutable-to-reader staging record for lock-free UI -> audio handoff. */
    private class StageSnapshot {
        @Volatile var version: Long = 0L
        val b0 = FloatArray(BAND_COUNT) { 1f }
        val b1 = FloatArray(BAND_COUNT)
        val b2 = FloatArray(BAND_COUNT)
        val a1 = FloatArray(BAND_COUNT)
        val a2 = FloatArray(BAND_COUNT)
        val gainsDb = FloatArray(BAND_COUNT)
        var preampLinear: Float = 1.0f
        var leftGain: Float = 1.0f
        var rightGain: Float = 1.0f
        var stereoSideScale: Float = 1.0f
        var subAlpha: Float = 0.018f
        var limiterCeilingLinear: Float = 0.944f
        var limiterEnabled: Boolean = true
        var bypassEnabled: Boolean = false
        var rampTotalFrames: Int = 0
    }

    private var coeffReader: MappedLutBankReader? = null

    // Lock-free 8-slot pre-allocated staging ring (0 bytes allocated on configure or process)
    private val stageSlots = Array(STAGE_RING_SIZE) { StageSnapshot() }
    private val activeStageRef = AtomicReference(stageSlots[0])
    @Volatile private var readingStageSlot: StageSnapshot? = null
    @Volatile private var lastConsumedSlot: StageSnapshot? = null
    private var stageWriteSlotIndex: Int = 0
    private var stageWriteVersion: Long = 0L
    private var appliedStageVersion: Long = 0L

    // Audio-thread-owned active filter coefficients for 10 bands (never mutated by UI thread)
    private val b0 = FloatArray(BAND_COUNT) { 1f }
    private val b1 = FloatArray(BAND_COUNT)
    private val b2 = FloatArray(BAND_COUNT)
    private val a1 = FloatArray(BAND_COUNT)
    private val a2 = FloatArray(BAND_COUNT)

    // Audio-thread-owned smooth-ramp start & target coefficients + gain mirrors
    private val startB0 = FloatArray(BAND_COUNT) { 1f }
    private val startB1 = FloatArray(BAND_COUNT)
    private val startB2 = FloatArray(BAND_COUNT)
    private val startA1 = FloatArray(BAND_COUNT)
    private val startA2 = FloatArray(BAND_COUNT)

    private val targetB0 = FloatArray(BAND_COUNT) { 1f }
    private val targetB1 = FloatArray(BAND_COUNT)
    private val targetB2 = FloatArray(BAND_COUNT)
    private val targetA1 = FloatArray(BAND_COUNT)
    private val targetA2 = FloatArray(BAND_COUNT)

    private val startGainsDb = FloatArray(BAND_COUNT)
    private val targetGainsDb = FloatArray(BAND_COUNT)
    private val activeGainsDb = FloatArray(BAND_COUNT)

    private var audioRampTotalFrames: Int = 0
    private var audioRampFramesElapsed: Int = 0

    @Volatile
    var isGainRamping: Boolean = false
        private set

    // Direct Form II Transposed stereo delay state (L/R × 10 bands) — audio-thread owned
    private val z1L = FloatArray(BAND_COUNT)
    private val z2L = FloatArray(BAND_COUNT)
    private val z1R = FloatArray(BAND_COUNT)
    private val z2R = FloatArray(BAND_COUNT)

    // 1-pole low-pass state for < 120-150 Hz mono sub-bass phase anchor
    private var subLpL = 0f
    private var subLpR = 0f
    private var audioSubAlpha = 0.018f

    // Audio-thread-owned targets & per-sample ~10 ms one-pole smoothers
    private val paramSmoothAlpha: Float = (
        1.0 - exp(-1.0 / (PARAM_SMOOTH_TIME_SEC * sampleRateHz.coerceAtLeast(8_000).toDouble()))
    ).toFloat().coerceIn(0.0005f, 0.25f)
    private val microRampFrames: Int = ((sampleRateHz.coerceAtLeast(8_000).toLong() * MICRO_RAMP_MS) / 1000L)
        .toInt()
        .coerceAtLeast(64)

    private var audioTargetPreamp: Float = 1.0f
    private var audioTargetLeftGain: Float = 1.0f
    private var audioTargetRightGain: Float = 1.0f
    private var audioTargetSideScale: Float = 1.0f
    private var audioLimiterCeilingLinear: Float = 0.944f
    private var audioLimiterEnabled: Boolean = true
    private var audioTargetBypass: Boolean = false

    private var smoothPreamp: Float = 1.0f
    private var smoothLeftGain: Float = 1.0f
    private var smoothRightGain: Float = 1.0f
    private var smoothSideScale: Float = 1.0f
    private var smoothWetMix: Float = 1.0f
    private var hasProcessedAudio: Boolean = false

    @Volatile
    private var resetRequested: Boolean = false

    // Lock-free 360° Master live pan overrides (NaN = use staged profile balance)
    @Volatile
    private var masterOverrideLeftGain: Float = Float.NaN

    @Volatile
    private var masterOverrideRightGain: Float = Float.NaN

    @Volatile
    var isMappedReady: Boolean = false
        private set

    @Volatile
    var mappedTableBytes: Int = 0
        private set

    @Volatile
    var lastLookupLatencyUs: Float = 0f
        private set

    @Synchronized
    fun ensureInitialized() {
        if (isMappedReady && coeffReader != null) return
        if (!bankDir.exists()) bankDir.mkdirs()

        val tableFile = File(bankDir, COEFF_TABLE_FILENAME)
        if (!tableFile.exists() || tableFile.length() != EXPECTED_TABLE_BYTES.toLong()) {
            buildBiquadLutBinary(tableFile, sampleRateHz)
        }

        close()
        val reader = MappedLutBankReader.openFile(
            file = tableFile,
            allowedRootDir = bankDir,
            expectedMagic = MAGIC,
            expectedMinBytes = EXPECTED_TABLE_BYTES.toLong()
        )
        coeffReader = reader
        mappedTableBytes = reader.capacity
        isMappedReady = true
    }

    /**
     * Loads all 10 band biquad coefficients in O(1) directly from the read-only [MappedByteBuffer],
     * updates clamped preamp, mono sub-bass anchor cutoff, true-peak ceiling, and 360° speaker
     * stage balance into an inactive staging slot, then atomically publishes it for lock-free
     * audio-thread handoff with zero heap allocations.
     */
    @Synchronized
    fun configureFromProfile(
        profile: DeviceProfile,
        bypass: Boolean = false,
        masterOverride: SpeakerCoordinate? = null,
        lockedNodes: Set<String> = emptySet(),
        rampMs: Int = 0
    ) {
        ensureInitialized()
        val reader = coeffReader ?: return
        val t0 = System.nanoTime()

        val activeSlot = activeStageRef.get()
        val inFlightSlot = readingStageSlot
        val consumedSlot = lastConsumedSlot
        var candidateIndex = (stageWriteSlotIndex + 1) and STAGE_RING_MASK
        var attempts = 0
        while (attempts < STAGE_RING_SIZE) {
            val candidate = stageSlots[candidateIndex]
            if (candidate !== activeSlot && candidate !== inFlightSlot && candidate !== consumedSlot) {
                break
            }
            candidateIndex = (candidateIndex + 1) and STAGE_RING_MASK
            attempts++
        }
        stageWriteSlotIndex = candidateIndex
        val slot = stageSlots[stageWriteSlotIndex]

        slot.bypassEnabled = bypass
        val clampedPreampDb = sanitize(profile.preampDb, -1.0f).coerceIn(-2.0f, 0.0f)
        slot.preampLinear = dbToLinear(clampedPreampDb)

        val limiterDb = sanitize(profile.limiterCeilingDb, -0.5f).coerceIn(-2.0f, -0.1f)
        slot.limiterCeilingLinear = dbToLinear(limiterDb).coerceIn(0.5f, 0.99f)
        slot.limiterEnabled = profile.truePeakLimiterEnabled

        // Update 1-pole <120..150 Hz phase-coherent mono sub-bass anchor coefficient
        val subHz = profile.subMonoCutoffHz.coerceIn(120, 150).toFloat()
        val dt = 1.0f / sampleRateHz.toFloat()
        val rc = 1.0f / (2.0f * PI.toFloat() * subHz)
        slot.subAlpha = (dt / (rc + dt)).coerceIn(0.002f, 0.15f)

        // Compute 360° Speaker Map geometry + live proximity % allocations + L/R Balance contribution
        val geo = computeSpatialGeometry(
            positions = profile.speakerPositions,
            customRoute = profile.customRoute,
            nodeGains = profile.speakerNodeGains,
            nodePercentages = profile.speakerNodePercentages,
            masterOverride = masterOverride,
            lockedNodes = lockedNodes
        )
        val combinedBalance = (sanitize(profile.lrBalance, 0f) + geo.stageBalance * 0.55f)
            .coerceIn(-1.0f, 1.0f)
        slot.leftGain = if (combinedBalance > 0f) (1.0f - combinedBalance * 0.65f) else 1.0f
        slot.rightGain = if (combinedBalance < 0f) (1.0f + combinedBalance * 0.65f) else 1.0f

        slot.stereoSideScale = if (profile.spatializerEnabled || profile.msImagerEnabled) {
            if (profile.msImagerEnabled) {
                sanitize(profile.msImagerWidth, 1.0f).coerceIn(0.6f, 1.5f)
            } else {
                sanitize(profile.spatialWidth, 1.12f).coerceIn(0.6f, 1.55f)
            }
        } else {
            1.0f
        }

        // O(1) MappedByteBuffer lookup for all 10 ISO EQ bands into the inactive staging slot
        for (band in 0 until BAND_COUNT) {
            val gainDb = sanitize(profile.bands.getOrElse(band) { 0f }, 0f).coerceIn(-12.0f, 12.0f)
            val stepIndex = ((gainDb + 12.0f) * 2.0f).roundToInt().coerceIn(0, GAIN_STEPS - 1)
            val byteOffset = HEADER_BYTES + ((band * GAIN_STEPS + stepIndex) * FLOATS_PER_ENTRY * 4)

            val nb0 = sanitize(reader.getFloatAt(byteOffset), 1f)
            val nb1 = sanitize(reader.getFloatAt(byteOffset + 4), 0f)
            val nb2 = sanitize(reader.getFloatAt(byteOffset + 8), 0f)
            val na1 = sanitize(reader.getFloatAt(byteOffset + 12), 0f)
            val na2 = sanitize(reader.getFloatAt(byteOffset + 16), 0f)

            slot.b0[band] = nb0
            slot.b1[band] = nb1
            slot.b2[band] = nb2
            slot.a1[band] = na1
            slot.a2[band] = na2
            slot.gainsDb[band] = gainDb
        }

        val clampedRampMs = rampMs.coerceIn(0, 1200)
        slot.rampTotalFrames = if (clampedRampMs > 0) {
            ((sampleRateHz.toLong() * clampedRampMs.toLong()) / 1000L).toInt().coerceAtLeast(1)
        } else {
            0
        }

        masterOverrideLeftGain = Float.NaN
        masterOverrideRightGain = Float.NaN
        stageWriteVersion++
        slot.version = stageWriteVersion
        // Atomic release-publish to the audio thread (0 bytes allocated);
        // isGainRamping is mutated exclusively on the audio thread in consumeStagedParametersZeroAlloc()/processStereoInterleaved().
        activeStageRef.set(slot)

        lastLookupLatencyUs = (System.nanoTime() - t0) / 1000.0f
    }

    /**
     * Smoothly transitions the 10-band EQ to [profile] over [rampMs] milliseconds (default `350 ms`)
     * so switching presets produces zero clicks or step discontinuities.
     */
    @Synchronized
    fun transitionToProfile(
        profile: DeviceProfile,
        rampMs: Int = DEFAULT_GAIN_RAMP_MS,
        bypass: Boolean = false,
        masterOverride: SpeakerCoordinate? = null,
        lockedNodes: Set<String> = emptySet()
    ) {
        configureFromProfile(
            profile = profile,
            bypass = bypass,
            masterOverride = masterOverride,
            lockedNodes = lockedNodes,
            rampMs = rampMs.coerceIn(MIN_GAIN_RAMP_MS, MAX_GAIN_RAMP_MS)
        )
    }

    /** Returns a snapshot of the currently active/interpolated 10-band EQ gains in dB. */
    @Synchronized
    fun getActiveBandGainsDb(): FloatArray {
        val staged = activeStageRef.get()
        if (staged.version != appliedStageVersion && staged.rampTotalFrames == 0) {
            return staged.gainsDb.copyOf()
        }
        return activeGainsDb.copyOf()
    }

    private fun updateRampCoefficientsZeroAlloc(progress01: Float) {
        val t = progress01.coerceIn(0f, 1f)
        // Smoothstep easing: zero derivative at start and end for click-free biquad transitions
        val eased = t * t * (3f - 2f * t)
        for (b in 0 until BAND_COUNT) {
            b0[b] = startB0[b] + (targetB0[b] - startB0[b]) * eased
            b1[b] = startB1[b] + (targetB1[b] - startB1[b]) * eased
            b2[b] = startB2[b] + (targetB2[b] - startB2[b]) * eased
            a1[b] = startA1[b] + (targetA1[b] - startA1[b]) * eased
            a2[b] = startA2[b] + (targetA2[b] - startA2[b]) * eased
            activeGainsDb[b] = startGainsDb[b] + (targetGainsDb[b] - startGainsDb[b]) * eased
        }
    }

    /**
     * Audio-thread-only lock-free consumption of newly published [StageSnapshot].
     * Strictly 0-byte allocation; runs only at buffer boundaries so coefficients never tear mid-frame.
     */
    private fun consumeStagedParametersZeroAlloc() {
        val staged = activeStageRef.get()
        val version = staged.version
        if (version == appliedStageVersion) return
        readingStageSlot = staged

        audioTargetPreamp = sanitize(staged.preampLinear, 1.0f).coerceIn(0.1f, 2.0f)
        audioTargetLeftGain = sanitize(staged.leftGain, 1.0f).coerceIn(0.0f, 2.0f)
        audioTargetRightGain = sanitize(staged.rightGain, 1.0f).coerceIn(0.0f, 2.0f)
        audioTargetSideScale = sanitize(staged.stereoSideScale, 1.0f).coerceIn(0.4f, 2.0f)
        audioSubAlpha = sanitize(staged.subAlpha, 0.018f).coerceIn(0.002f, 0.15f)
        audioLimiterCeilingLinear = sanitize(staged.limiterCeilingLinear, 0.944f).coerceIn(0.5f, 0.99f)
        audioLimiterEnabled = staged.limiterEnabled
        audioTargetBypass = staged.bypassEnabled

        val explicitRamp = staged.rampTotalFrames
        val effectiveRamp = when {
            explicitRamp > 0 -> explicitRamp
            hasProcessedAudio -> microRampFrames
            else -> 0
        }

        if (effectiveRamp > 0) {
            var anyBandChanged = false
            for (band in 0 until BAND_COUNT) {
                val nb0 = sanitize(staged.b0[band], 1f)
                val nb1 = sanitize(staged.b1[band], 0f)
                val nb2 = sanitize(staged.b2[band], 0f)
                val na1 = sanitize(staged.a1[band], 0f)
                val na2 = sanitize(staged.a2[band], 0f)
                val nGain = sanitize(staged.gainsDb[band], 0f)
                if (!anyBandChanged && (
                        abs(nb0 - b0[band]) > 1e-6f ||
                        abs(nb1 - b1[band]) > 1e-6f ||
                        abs(nb2 - b2[band]) > 1e-6f ||
                        abs(na1 - a1[band]) > 1e-6f ||
                        abs(na2 - a2[band]) > 1e-6f
                    )
                ) {
                    anyBandChanged = true
                }
                startB0[band] = b0[band]
                startB1[band] = b1[band]
                startB2[band] = b2[band]
                startA1[band] = a1[band]
                startA2[band] = a2[band]
                startGainsDb[band] = activeGainsDb[band]

                targetB0[band] = nb0
                targetB1[band] = nb1
                targetB2[band] = nb2
                targetA1[band] = na1
                targetA2[band] = na2
                targetGainsDb[band] = nGain
            }
            if (anyBandChanged || explicitRamp > 0) {
                audioRampTotalFrames = effectiveRamp
                audioRampFramesElapsed = 0
                isGainRamping = true
            } else {
                audioRampTotalFrames = 0
                audioRampFramesElapsed = 0
                isGainRamping = false
            }
        } else {
            for (band in 0 until BAND_COUNT) {
                val nb0 = sanitize(staged.b0[band], 1f)
                val nb1 = sanitize(staged.b1[band], 0f)
                val nb2 = sanitize(staged.b2[band], 0f)
                val na1 = sanitize(staged.a1[band], 0f)
                val na2 = sanitize(staged.a2[band], 0f)
                val nGain = sanitize(staged.gainsDb[band], 0f)
                b0[band] = nb0
                b1[band] = nb1
                b2[band] = nb2
                a1[band] = na1
                a2[band] = na2
                startB0[band] = nb0
                startB1[band] = nb1
                startB2[band] = nb2
                startA1[band] = na1
                startA2[band] = na2
                targetB0[band] = nb0
                targetB1[band] = nb1
                targetB2[band] = nb2
                targetA1[band] = na1
                targetA2[band] = na2
                startGainsDb[band] = nGain
                targetGainsDb[band] = nGain
                activeGainsDb[band] = nGain
            }
            audioRampTotalFrames = 0
            audioRampFramesElapsed = 0
            isGainRamping = false
        }

        if (!hasProcessedAudio) {
            val ovL = masterOverrideLeftGain
            val ovR = masterOverrideRightGain
            smoothPreamp = audioTargetPreamp
            smoothLeftGain = if (ovL.isFinite()) ovL else audioTargetLeftGain
            smoothRightGain = if (ovR.isFinite()) ovR else audioTargetRightGain
            smoothSideScale = audioTargetSideScale
            smoothWetMix = if (audioTargetBypass) 0f else 1f
        }

        appliedStageVersion = version
        lastConsumedSlot = staged
        readingStageSlot = null
    }

    /**
     * Smoothly modulates L/R channel gains from the live moving 360° `MASTER` soundstage position
     * with zero allocations and without touching the MappedByteBuffer biquad table.
     */
    fun updateMaster360Position(
        masterX: Float,
        masterY: Float,
        baseLrBalance: Float = 0f,
        anchor: SpeakerCoordinate = SpeakerCoordinate(0.50f, 0.50f),
        flowLrDelta: Float = 0f
    ) {
        val cues = Master360MotionEngine.computeSurroundCues(masterX, masterY, anchor)
        val combinedBalance = (sanitize(baseLrBalance, 0f) + sanitize(flowLrDelta, 0f) + cues.lrPanOffset * 0.35f)
            .coerceIn(-0.85f, 0.85f)
        masterOverrideLeftGain = if (combinedBalance > 0f) (1.0f - combinedBalance * 0.62f) else 1.0f
        masterOverrideRightGain = if (combinedBalance < 0f) (1.0f + combinedBalance * 0.62f) else 1.0f
    }

    /**
     * In-place, zero-allocation stereo PCM processing (`[L0, R0, L1, R1, ...]`).
     * Safe for low-latency real-time audio buffers: consumes lock-free staged parameters at
     * buffer boundaries, executes per-sample ~10 ms smoothing (preamp, balance, width, bypass),
     * 10-band Direct Form II Transposed biquad cascade, phase-coherent `< 120–150 Hz` mono
     * sub-bass anchor, stereo imaging, and True-Peak Limiter with guaranteed finite output.
     */
    fun processStereoInterleaved(pcm: FloatArray, frameCount: Int = pcm.size / 2) {
        if (frameCount <= 0) return

        if (resetRequested) {
            z1L.fill(0f)
            z2L.fill(0f)
            z1R.fill(0f)
            z2R.fill(0f)
            subLpL = 0f
            subLpR = 0f
            hasProcessedAudio = false
            resetRequested = false
        }

        consumeStagedParametersZeroAlloc()

        val targetWetMix = if (audioTargetBypass) 0f else 1f
        if (audioTargetBypass && smoothWetMix <= 0.0005f) {
            smoothWetMix = 0f
            hasProcessedAudio = true
            return
        }

        val safeFrames = frameCount.coerceAtMost(pcm.size / 2)
        val targetPre = audioTargetPreamp
        val ovL = masterOverrideLeftGain
        val ovR = masterOverrideRightGain
        val targetL = if (ovL.isFinite()) ovL else audioTargetLeftGain
        val targetR = if (ovR.isFinite()) ovR else audioTargetRightGain
        val targetSide = audioTargetSideScale
        val alpha = audioSubAlpha
        val ceiling = audioLimiterCeilingLinear
        val applyLimiter = audioLimiterEnabled
        val sAlpha = paramSmoothAlpha

        var curPre = smoothPreamp
        var curL = smoothLeftGain
        var curR = smoothRightGain
        var curSide = smoothSideScale
        var curWet = smoothWetMix

        for (f in 0 until safeFrames) {
            if (isGainRamping) {
                val total = audioRampTotalFrames
                if (total > 0) {
                    val elapsed = audioRampFramesElapsed + 1
                    audioRampFramesElapsed = elapsed
                    // Smooth coefficient update every 16 frames (~0.33 ms @ 48 kHz) or on ramp completion
                    if (elapsed >= total) {
                        updateRampCoefficientsZeroAlloc(1.0f)
                        isGainRamping = false
                    } else if ((elapsed and 15) == 0 || elapsed == 1) {
                        updateRampCoefficientsZeroAlloc(elapsed.toFloat() / total.toFloat())
                    }
                } else {
                    isGainRamping = false
                }
            }

            // Per-sample ~10 ms one-pole smoothing for continuous click-free parameter changes
            curPre += sAlpha * (targetPre - curPre)
            curL += sAlpha * (targetL - curL)
            curR += sAlpha * (targetR - curR)
            curSide += sAlpha * (targetSide - curSide)
            curWet += sAlpha * (targetWetMix - curWet)

            val idx = f shl 1
            var dryL = pcm[idx]
            var dryR = pcm[idx + 1]
            if (!dryL.isFinite()) dryL = 0f
            if (!dryR.isFinite()) dryR = 0f

            // Clamped Preamp + L/R + 360° stage balance
            var xL = dryL * curPre * curL
            var xR = dryR * curPre * curR

            // 10-Band Peaking EQ cascade using lock-free audio-thread coefficients
            for (b in 0 until BAND_COUNT) {
                val cb0 = b0[b]
                val cb1 = b1[b]
                val cb2 = b2[b]
                val ca1 = a1[b]
                val ca2 = a2[b]

                var yL = cb0 * xL + z1L[b]
                var nz1L = cb1 * xL - ca1 * yL + z2L[b]
                var nz2L = cb2 * xL - ca2 * yL
                if (!yL.isFinite() || !nz1L.isFinite() || !nz2L.isFinite()) {
                    yL = 0f
                    nz1L = 0f
                    nz2L = 0f
                }
                z1L[b] = nz1L
                z2L[b] = nz2L
                xL = yL

                var yR = cb0 * xR + z1R[b]
                var nz1R = cb1 * xR - ca1 * yR + z2R[b]
                var nz2R = cb2 * xR - ca2 * yR
                if (!yR.isFinite() || !nz1R.isFinite() || !nz2R.isFinite()) {
                    yR = 0f
                    nz1R = 0f
                    nz2R = 0f
                }
                z1R[b] = nz1R
                z2R[b] = nz2R
                xR = yR
            }

            // Phase-coherent mono sub-bass anchor (< 120-150 Hz) + clean M/S spatial width above cutoff
            subLpL += alpha * (xL - subLpL)
            subLpR += alpha * (xR - subLpR)
            if (!subLpL.isFinite()) subLpL = 0f
            if (!subLpR.isFinite()) subLpR = 0f
            val subMono = 0.5f * (subLpL + subLpR)
            val hiL = xL - subLpL
            val hiR = xR - subLpR
            val midHi = 0.5f * (hiL + hiR)
            val sideHi = 0.5f * (hiL - hiR) * curSide

            var wetL = subMono + midHi + sideHi
            var wetR = subMono + midHi - sideHi

            // True-Peak soft-knee ceiling limiter (-0.5 dBTP)
            if (applyLimiter) {
                wetL = softLimit(wetL, ceiling)
                wetR = softLimit(wetR, ceiling)
            }

            val outL = if (curWet >= 0.9995f) wetL else dryL + (wetL - dryL) * curWet
            val outR = if (curWet >= 0.9995f) wetR else dryR + (wetR - dryR) * curWet

            pcm[idx] = if (outL.isFinite()) outL.coerceIn(-1.0f, 1.0f) else 0f
            pcm[idx + 1] = if (outR.isFinite()) outR.coerceIn(-1.0f, 1.0f) else 0f
        }

        smoothPreamp = curPre
        smoothLeftGain = curL
        smoothRightGain = curR
        smoothSideScale = curSide
        smoothWetMix = if (audioTargetBypass && curWet <= 0.0005f) 0f else if (!audioTargetBypass && curWet >= 0.9995f) 1f else curWet
        hasProcessedAudio = true
    }

    @Synchronized
    fun resetFilterStates() {
        resetRequested = true
    }

    /**
     * Reads back the currently active 5 biquad coefficients `[b0, b1, b2, a1, a2]` for a band.
     */
    @Synchronized
    fun getActiveBandCoefficients(bandIndex: Int): FloatArray {
        val b = bandIndex.coerceIn(0, BAND_COUNT - 1)
        val staged = activeStageRef.get()
        if (staged.version != appliedStageVersion && staged.rampTotalFrames == 0) {
            return floatArrayOf(staged.b0[b], staged.b1[b], staged.b2[b], staged.a1[b], staged.a2[b])
        }
        return floatArrayOf(b0[b], b1[b], b2[b], a1[b], a2[b])
    }

    internal fun stageRingSizeForTest(): Int = stageSlots.size

    internal fun stageWriteSlotIndexForTest(): Int = stageWriteSlotIndex

    internal fun activeStageSlotIndexForTest(): Int {
        val current = activeStageRef.get()
        for (i in 0 until stageSlots.size) {
            if (stageSlots[i] === current) return i
        }
        return -1
    }

    internal fun lastConsumedSlotIndexForTest(): Int {
        val consumed = lastConsumedSlot ?: return -1
        for (i in 0 until stageSlots.size) {
            if (stageSlots[i] === consumed) return i
        }
        return -1
    }

    internal fun pinReadingSlotForTest(slotIndex: Int?) {
        readingStageSlot = if (slotIndex == null) null else stageSlots[slotIndex and STAGE_RING_MASK]
    }

    @Synchronized
    override fun close() {
        runCatching { coeffReader?.close() }
        coeffReader = null
        isMappedReady = false
        mappedTableBytes = 0
    }

    private fun softLimit(sample: Float, ceiling: Float): Float {
        val a = abs(sample)
        if (a <= ceiling) return sample
        val excess = a - ceiling
        val compressed = ceiling + (excess / (1.0f + excess * 4.0f)) * (1.0f - ceiling)
        return if (sample >= 0f) compressed.coerceAtMost(ceiling) else -compressed.coerceAtMost(ceiling)
    }

    private fun dbToLinear(db: Float): Float = 10.0.pow(db / 20.0).toFloat()

    private fun sanitize(v: Float, fallback: Float): Float = if (v.isFinite()) v else fallback

    companion object {
        const val DEFAULT_SAMPLE_RATE = 48_000
        const val BAND_COUNT = 10
        const val DEFAULT_GAIN_RAMP_MS = 350
        const val MIN_GAIN_RAMP_MS = 300
        const val MAX_GAIN_RAMP_MS = 400
        const val GAIN_STEPS = 49 // -12.0 dB .. +12.0 dB in 0.5 dB steps
        const val FLOATS_PER_ENTRY = 5 // b0, b1, b2, a1, a2
        const val HEADER_BYTES = 16
        const val EXPECTED_TABLE_BYTES = HEADER_BYTES + (BAND_COUNT * GAIN_STEPS * FLOATS_PER_ENTRY * 4)
        const val MAGIC = "EQB1"
        const val COEFF_TABLE_FILENAME = "ten_band_biquad_lut_v1.bin"
        private const val PEAKING_Q = 1.4142135f
        private const val PARAM_SMOOTH_TIME_SEC = 0.010
        private const val MICRO_RAMP_MS = 10L
        private const val STAGE_RING_SIZE = 8
        private const val STAGE_RING_MASK = STAGE_RING_SIZE - 1

        /**
         * Computes live 360° acoustic geometry (stage balance, angular spread, mean distance)
         * from the user's touch-positioned [SpeakerCoordinate] map and active `[CUSTOM ROUTE]`.
         */
        fun computeSpatialGeometry(
            positions: Map<String, SpeakerCoordinate>,
            customRoute: List<String>,
            nodeGains: Map<String, Float> = emptyMap(),
            nodePercentages: Map<String, Int> = emptyMap(),
            masterOverride: SpeakerCoordinate? = null,
            lockedNodes: Set<String> = emptySet()
        ): SpatialGeometryMetrics {
            val activeKeys = if (customRoute.isEmpty()) {
                SpeakerNode.entries.map { it.key }
            } else {
                customRoute
            }
            val rawMaster = masterOverride ?: positions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.5f, 0.5f)
            val masterX = if (rawMaster.x.isFinite()) rawMaster.x.coerceIn(0f, 1f) else 0.5f
            val masterY = if (rawMaster.y.isFinite()) rawMaster.y.coerceIn(0f, 1f) else 0.5f
            var sumX = 0f
            var sumWeight = 0f
            var sumDist = 0f
            var minAz = 180f
            var maxAz = -180f
            var count = 0

            for (key in activeKeys) {
                if (key == SpeakerNode.MASTER.key) continue
                val coord = positions[key] ?: continue
                if (!coord.x.isFinite() || !coord.y.isFinite()) continue
                val safeX = coord.x.coerceIn(0f, 1f)
                val safeY = coord.y.coerceIn(0f, 1f)
                val rawBasePct = nodePercentages[key] ?: (nodeGains[key]?.let {
                    if (it.isFinite()) (it * 100f).roundToInt().coerceIn(0, 100) else 100
                } ?: 100)
                val livePct = Master360MotionEngine.computeProximityNodePercentage(
                    nodeKey = key,
                    masterX = masterX,
                    masterY = masterY,
                    speakerX = safeX,
                    speakerY = safeY,
                    basePct = rawBasePct,
                    isRouted = true,
                    isLocked = lockedNodes.contains(key)
                )
                val gainWeight = livePct / 100f
                if (gainWeight <= 0.001f) continue
                val dx = safeX - masterX
                val dy = safeY - masterY
                val dist = (hypot(dx, dy) / 0.45f).coerceIn(0f, 1.2f)
                val az = computeAzimuthDegrees(dx, dy)
                sumX += ((safeX - 0.50f) / 0.42f).coerceIn(-1f, 1f) * gainWeight
                sumWeight += gainWeight
                sumDist += dist
                if (az < minAz) minAz = az
                if (az > maxAz) maxAz = az
                count++
            }
            if (count == 0 || sumWeight <= 0f) {
                return SpatialGeometryMetrics(0f, 0f, 0f, 0)
            }
            val balance = (sumX / sumWeight).let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
            val spread = (maxAz - minAz).let { if (it.isFinite()) it.coerceIn(0f, 360f) else 0f }
            val meanDist = (sumDist / count).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
            return SpatialGeometryMetrics(
                stageBalance = balance,
                azimuthSpreadDeg = spread,
                averageDistance = meanDist,
                activeNodeCount = count
            )
        }

        /**
         * Computes standard audio azimuth in degrees where `0°` = Front (top of stage),
         * `+90°` = Right, `-90°` = Left, `±180°` = Rear.
         */
        fun computeAzimuthDegrees(dx: Float, dy: Float): Float {
            // Canvas Y increases downward, so Front is -dy
            val rad = atan2(dx.toDouble(), (-dy).toDouble())
            return Math.toDegrees(rad).toFloat()
        }

        /**
         * Computes smooth inverse-distance acoustic gain readout (`dB`) for a speaker plate
         * relative to the nominal reference ring radius (`0.40`).
         */
        fun computeDistanceGainDb(normalizedDistFromCenter: Float): Float {
            val finiteDist = if (normalizedDistFromCenter.isFinite()) normalizedDistFromCenter else 0.40f
            val safeDist = finiteDist.coerceIn(0.08f, 1.2f)
            val delta = (0.40f - safeDist) * 7.5f
            return ((delta.coerceIn(-4.5f, 3.0f)) * 10f).roundToInt() / 10f
        }

        /**
         * Streams the precomputed 10-band RBJ Peaking EQ biquad table directly to disk
         * for zero-heap `MappedByteBuffer` read-only mapping.
         */
        internal fun buildBiquadLutBinary(file: File, sampleRate: Int) {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
                put(MAGIC.toByteArray(Charsets.US_ASCII))
                putInt(sampleRate)
                putInt(BAND_COUNT)
                putInt(GAIN_STEPS)
            }
            val entryBuf = ByteBuffer.allocate(FLOATS_PER_ENTRY * 4).order(ByteOrder.LITTLE_ENDIAN)

            try {
                FileOutputStream(tmp).use { out ->
                    out.write(header.array())
                    for (band in 0 until BAND_COUNT) {
                        val freq = BAND_FREQUENCIES[band].toDouble().coerceAtMost(sampleRate * 0.45)
                        val w0 = 2.0 * PI * freq / sampleRate.toDouble()
                        val cosW0 = cos(w0)
                        val sinW0 = sin(w0)
                        val alpha = sinW0 / (2.0 * PEAKING_Q.toDouble())

                        for (step in 0 until GAIN_STEPS) {
                            val gainDb = -12.0 + step * 0.5
                            val aAmp = 10.0.pow(gainDb / 40.0)
                            val rawB0 = 1.0 + alpha * aAmp
                            val rawB1 = -2.0 * cosW0
                            val rawB2 = 1.0 - alpha * aAmp
                            val rawA0 = 1.0 + alpha / aAmp
                            val rawA1 = -2.0 * cosW0
                            val rawA2 = 1.0 - alpha / aAmp

                            val invA0 = 1.0 / rawA0
                            entryBuf.clear()
                            entryBuf.putFloat((rawB0 * invA0).toFloat())
                            entryBuf.putFloat((rawB1 * invA0).toFloat())
                            entryBuf.putFloat((rawB2 * invA0).toFloat())
                            entryBuf.putFloat((rawA1 * invA0).toFloat())
                            entryBuf.putFloat((rawA2 * invA0).toFloat())
                            out.write(entryBuf.array())
                        }
                    }
                    out.flush()
                }
                if (!tmp.renameTo(file)) {
                    if (file.exists()) file.delete()
                    if (!tmp.renameTo(file)) {
                        tmp.copyTo(file, overwrite = true)
                    }
                }
            } finally {
                if (tmp.exists()) runCatching { tmp.delete() }
            }
        }

        /**
         * Measures RMS amplitude of an interleaved stereo PCM buffer for verification/telemetry.
         */
        fun measureRms(pcm: FloatArray): Float {
            if (pcm.isEmpty()) return 0f
            var sumSq = 0.0
            for (v in pcm) {
                if (v.isFinite()) sumSq += (v * v).toDouble()
            }
            return sqrt(sumSq / pcm.size).toFloat()
        }
    }
}
