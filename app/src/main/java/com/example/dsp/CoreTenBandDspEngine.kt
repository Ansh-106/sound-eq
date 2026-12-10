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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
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

    private var coeffReader: MappedLutBankReader? = null

    // Pre-allocated active filter coefficients for 10 bands (zero audio-thread allocations)
    private val b0 = FloatArray(BAND_COUNT) { 1f }
    private val b1 = FloatArray(BAND_COUNT)
    private val b2 = FloatArray(BAND_COUNT)
    private val a1 = FloatArray(BAND_COUNT)
    private val a2 = FloatArray(BAND_COUNT)

    // Pre-allocated smooth-ramp start & target coefficients + gain mirrors (300-400 ms click-free preset transitions)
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

    @Volatile
    private var rampTotalFrames: Int = 0

    @Volatile
    private var rampFramesElapsed: Int = 0

    @Volatile
    var isGainRamping: Boolean = false
        private set

    // Direct Form II Transposed stereo delay state (L/R × 10 bands)
    private val z1L = FloatArray(BAND_COUNT)
    private val z2L = FloatArray(BAND_COUNT)
    private val z1R = FloatArray(BAND_COUNT)
    private val z2R = FloatArray(BAND_COUNT)

    // 1-pole low-pass state for < 120-150 Hz mono sub-bass phase anchor
    private var subLpL = 0f
    private var subLpR = 0f
    private var subAlpha = 0.018f

    @Volatile
    private var preampLinear: Float = 1.0f

    @Volatile
    private var leftGain: Float = 1.0f

    @Volatile
    private var rightGain: Float = 1.0f

    @Volatile
    private var stereoSideScale: Float = 1.0f

    @Volatile
    private var limiterCeilingLinear: Float = 0.944f // -0.5 dBTP

    @Volatile
    private var limiterEnabled: Boolean = true

    @Volatile
    private var bypassEnabled: Boolean = false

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
     * stage balance with zero heap allocations.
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

        bypassEnabled = bypass
        val clampedPreampDb = sanitize(profile.preampDb, -1.0f).coerceIn(-2.0f, 0.0f)
        preampLinear = dbToLinear(clampedPreampDb)

        val limiterDb = sanitize(profile.limiterCeilingDb, -0.5f).coerceIn(-2.0f, -0.1f)
        limiterCeilingLinear = dbToLinear(limiterDb).coerceIn(0.5f, 0.99f)
        limiterEnabled = profile.truePeakLimiterEnabled

        // Update 1-pole <120..150 Hz phase-coherent mono sub-bass anchor coefficient
        val subHz = profile.subMonoCutoffHz.coerceIn(120, 150).toFloat()
        val dt = 1.0f / sampleRateHz.toFloat()
        val rc = 1.0f / (2.0f * PI.toFloat() * subHz)
        subAlpha = (dt / (rc + dt)).coerceIn(0.002f, 0.15f)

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
        leftGain = if (combinedBalance > 0f) (1.0f - combinedBalance * 0.65f) else 1.0f
        rightGain = if (combinedBalance < 0f) (1.0f + combinedBalance * 0.65f) else 1.0f

        stereoSideScale = if (profile.spatializerEnabled || profile.msImagerEnabled) {
            val w = if (profile.msImagerEnabled) {
                sanitize(profile.msImagerWidth, 1.0f).coerceIn(0.6f, 1.5f)
            } else {
                sanitize(profile.spatialWidth, 1.12f).coerceIn(0.6f, 1.55f)
            }
            w
        } else {
            1.0f
        }

        val clampedRampMs = rampMs.coerceIn(0, 1200)
        // O(1) MappedByteBuffer lookup for all 10 ISO EQ bands
        for (band in 0 until BAND_COUNT) {
            val gainDb = sanitize(profile.bands.getOrElse(band) { 0f }, 0f).coerceIn(-12.0f, 12.0f)
            val stepIndex = ((gainDb + 12.0f) * 2.0f).roundToInt().coerceIn(0, GAIN_STEPS - 1)
            val byteOffset = HEADER_BYTES + ((band * GAIN_STEPS + stepIndex) * FLOATS_PER_ENTRY * 4)

            val nb0 = reader.getFloatAt(byteOffset)
            val nb1 = reader.getFloatAt(byteOffset + 4)
            val nb2 = reader.getFloatAt(byteOffset + 8)
            val na1 = reader.getFloatAt(byteOffset + 12)
            val na2 = reader.getFloatAt(byteOffset + 16)

            if (clampedRampMs > 0) {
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
                targetGainsDb[band] = gainDb
            } else {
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
                startGainsDb[band] = gainDb
                targetGainsDb[band] = gainDb
                activeGainsDb[band] = gainDb
            }
        }

        if (clampedRampMs > 0) {
            rampTotalFrames = ((sampleRateHz.toLong() * clampedRampMs.toLong()) / 1000L).toInt().coerceAtLeast(1)
            rampFramesElapsed = 0
            isGainRamping = true
        } else {
            rampTotalFrames = 0
            rampFramesElapsed = 0
            isGainRamping = false
        }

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

    /** Returns a snapshot of the currently interpolated 10-band EQ gains in dB. */
    @Synchronized
    fun getActiveBandGainsDb(): FloatArray = activeGainsDb.copyOf()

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
        leftGain = if (combinedBalance > 0f) (1.0f - combinedBalance * 0.62f) else 1.0f
        rightGain = if (combinedBalance < 0f) (1.0f + combinedBalance * 0.62f) else 1.0f
    }

    /**
     * In-place, zero-allocation stereo PCM processing (`[L0, R0, L1, R1, ...]`).
     * Safe for low-latency real-time audio buffers: executes 10-band Direct Form II Transposed
     * biquad cascade, phase-coherent `< 120–150 Hz` mono sub-bass anchor, stereo imaging,
     * and True-Peak Limiter with guaranteed finite output.
     */
    fun processStereoInterleaved(pcm: FloatArray, frameCount: Int = pcm.size / 2) {
        if (bypassEnabled || frameCount <= 0) return
        val safeFrames = frameCount.coerceAtMost(pcm.size / 2)
        val pre = preampLinear
        val lGain = leftGain
        val rGain = rightGain
        val sideScale = stereoSideScale
        val alpha = subAlpha
        val ceiling = limiterCeilingLinear
        val applyLimiter = limiterEnabled

        for (f in 0 until safeFrames) {
            if (isGainRamping) {
                val total = rampTotalFrames
                if (total > 0) {
                    val elapsed = rampFramesElapsed + 1
                    rampFramesElapsed = elapsed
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
            val idx = f shl 1
            var xL = pcm[idx]
            var xR = pcm[idx + 1]
            if (!xL.isFinite()) xL = 0f
            if (!xR.isFinite()) xR = 0f

            // Clamped Preamp + L/R + 360° stage balance
            xL *= pre * lGain
            xR *= pre * rGain

            // 10-Band Peaking EQ cascade using MappedByteBuffer-loaded coefficients
            for (b in 0 until BAND_COUNT) {
                val cb0 = b0[b]
                val cb1 = b1[b]
                val cb2 = b2[b]
                val ca1 = a1[b]
                val ca2 = a2[b]

                val yL = cb0 * xL + z1L[b]
                z1L[b] = cb1 * xL - ca1 * yL + z2L[b]
                z2L[b] = cb2 * xL - ca2 * yL
                xL = yL

                val yR = cb0 * xR + z1R[b]
                z1R[b] = cb1 * xR - ca1 * yR + z2R[b]
                z2R[b] = cb2 * xR - ca2 * yR
                xR = yR
            }

            // Phase-coherent mono sub-bass anchor (< 120-150 Hz) + clean M/S spatial width above cutoff
            subLpL += alpha * (xL - subLpL)
            subLpR += alpha * (xR - subLpR)
            val subMono = 0.5f * (subLpL + subLpR)
            val hiL = xL - subLpL
            val hiR = xR - subLpR
            val midHi = 0.5f * (hiL + hiR)
            val sideHi = 0.5f * (hiL - hiR) * sideScale

            var outL = subMono + midHi + sideHi
            var outR = subMono + midHi - sideHi

            // True-Peak soft-knee ceiling limiter (-0.5 dBTP)
            if (applyLimiter) {
                outL = softLimit(outL, ceiling)
                outR = softLimit(outR, ceiling)
            }

            pcm[idx] = if (outL.isFinite()) outL.coerceIn(-1.0f, 1.0f) else 0f
            pcm[idx + 1] = if (outR.isFinite()) outR.coerceIn(-1.0f, 1.0f) else 0f
        }
    }

    @Synchronized
    fun resetFilterStates() {
        z1L.fill(0f)
        z2L.fill(0f)
        z1R.fill(0f)
        z2R.fill(0f)
        subLpL = 0f
        subLpR = 0f
    }

    /**
     * Reads back the currently active 5 biquad coefficients `[b0, b1, b2, a1, a2]` for a band.
     */
    @Synchronized
    fun getActiveBandCoefficients(bandIndex: Int): FloatArray {
        val b = bandIndex.coerceIn(0, BAND_COUNT - 1)
        return floatArrayOf(b0[b], b1[b], b2[b], a1[b], a2[b])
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
            val master = masterOverride ?: positions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.5f, 0.5f)
            var sumX = 0f
            var sumWeight = 0f
            var sumDist = 0f
            var minAz = 180f
            var maxAz = -180f
            var count = 0

            for (key in activeKeys) {
                if (key == SpeakerNode.MASTER.key) continue
                val coord = positions[key] ?: continue
                val rawBasePct = nodePercentages[key] ?: (nodeGains[key]?.let {
                    if (it.isFinite()) (it * 100f).roundToInt().coerceIn(0, 100) else 100
                } ?: 100)
                val livePct = Master360MotionEngine.computeProximityNodePercentage(
                    nodeKey = key,
                    masterX = master.x,
                    masterY = master.y,
                    speakerX = coord.x,
                    speakerY = coord.y,
                    basePct = rawBasePct,
                    isRouted = true,
                    isLocked = lockedNodes.contains(key)
                )
                val gainWeight = livePct / 100f
                if (gainWeight <= 0.001f) continue
                val dx = coord.x - master.x
                val dy = coord.y - master.y
                val dist = (hypot(dx, dy) / 0.45f).coerceIn(0f, 1.2f)
                val az = computeAzimuthDegrees(dx, dy)
                sumX += ((coord.x - 0.50f) / 0.42f).coerceIn(-1f, 1f) * gainWeight
                sumWeight += gainWeight
                sumDist += dist
                if (az < minAz) minAz = az
                if (az > maxAz) maxAz = az
                count++
            }
            if (count == 0 || sumWeight <= 0f) {
                return SpatialGeometryMetrics(0f, 0f, 0f, 0)
            }
            val balance = (sumX / sumWeight).coerceIn(-1f, 1f)
            val spread = (maxAz - minAz).coerceIn(0f, 360f)
            val meanDist = (sumDist / count).coerceIn(0f, 1f)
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
            val safeDist = normalizedDistFromCenter.coerceIn(0.08f, 1.2f)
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
            if (file.exists()) file.delete()
            tmp.renameTo(file)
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
