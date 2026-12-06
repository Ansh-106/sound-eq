package com.example.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.dsp.Master360MotionEngine
import com.example.model.DeviceProfile
import com.example.model.MasterDspMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Ultra-low-overhead live audio FFT & 13-speaker telemetry monitor.
 *
 * Battery & Memory Guarantees:
 * - Pre-allocates all scratch arrays once (0 per-frame GC allocations).
 * - Immediately disables & releases [Visualizer] when screen is off, audio is paused/silent,
 *   or no active UI / AI consumer requires live FFT frames.
 */
class AudioTelemetryMonitor(private val context: Context) {

    private var visualizer: Visualizer? = null
    @Volatile
    var isRunning: Boolean = false
        private set

    // Pre-allocated scratch buffers (zero GC churn)
    private val fft7 = FloatArray(7)
    private val fft15 = FloatArray(15)
    private val smoothedLevels = FloatArray(SpeakerNode.entries.size)
    private val speakerDbs = FloatArray(SpeakerNode.entries.size) { -70f }
    private val defaultNodeCoords = SpeakerNode.defaultNormalizedPositions()
    private var focusX = 0.5f
    private var focusY = 0.5f
    private var lastFrameEmitMs = 0L

    @Synchronized
    fun startIfPermitted(): Boolean {
        if (isRunning) return true
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return try {
            val vis = Visualizer(0)
            val sizes = Visualizer.getCaptureSizeRange()
            val captureSize = 512.coerceIn(sizes[0], sizes[1])
            vis.captureSize = captureSize
            vis.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            // Cap callback rate to ~15 Hz (15000 mHz) to keep CPU negligible while driving 30 FPS smooth UI
            val rate = min(15_000, Visualizer.getMaxCaptureRate())
            vis.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        visualizer: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int
                    ) = Unit

                    override fun onFftDataCapture(
                        visualizer: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int
                    ) {
                        if (fft != null && fft.size >= 32) {
                            processFftBytes(fft, samplingRate)
                        }
                    }
                },
                rate,
                false,
                true
            )
            vis.enabled = true
            visualizer = vis
            isRunning = true
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Visualizer attach skipped: ${t.message}")
            stopAndRelease()
            false
        }
    }

    private val captureLock = Any()

    @Synchronized
    fun stopAndRelease() {
        isRunning = false
        runCatching {
            visualizer?.enabled = false
            visualizer?.setDataCaptureListener(null, 0, false, false)
            visualizer?.release()
        }
        visualizer = null
        synchronized(captureLock) {
            fft7.fill(0f)
            fft15.fill(0f)
            smoothedLevels.fill(0f)
            speakerDbs.fill(-70f)
            StudioAudioRuntime.instrumentDecoder.reset()
        }
    }

    private var lastDspModulationMs = 0L

    private fun processFftBytes(fft: ByteArray, samplingRate: Int = 48_000) {
        val fft7Snapshot: FloatArray
        val levelsSnapshot: FloatArray
        val dbsSnapshot: FloatArray
        val rta15Snapshot: FloatArray
        val peakDbSnapshot: Float
        val focusXSnapshot: Float
        val focusYSnapshot: Float

        synchronized(captureLock) {
            if (!isRunning) return
            val now = System.currentTimeMillis()
            // Never process faster than ~33 ms (30 FPS cap)
            if (now - lastFrameEmitMs < 33L) return
            lastFrameEmitMs = now

            val half = fft.size / 2
            if (half < 16) return

            // Bin ranges mapped cleanly across 7 perceptual bands (0 per-frame allocations)
            var overallEnergy = 0f
            val maxUpper = min(half - 1, 220)
            for (band in 0 until 7) {
                val start = FFT_BIN_RANGES[band].coerceIn(1, half - 1)
                val rawEnd = if (band == 6) maxUpper else FFT_BIN_RANGES[band + 1]
                val end = rawEnd.coerceIn(start + 1, half)
                var sum = 0f
                var count = 0
                for (k in start until end) {
                    val re = fft[2 * k].toFloat()
                    val im = fft[2 * k + 1].toFloat()
                    sum += hypot(re, im)
                    count++
                }
                val mag = if (count > 0) (sum / count) / 48f else 0f
                fft7[band] = mag.coerceIn(0f, 2.2f)
                overallEnergy += fft7[band]
            }

            // 15 ISO-spaced RTA bins (0 allocations, normalized 0f..1f for leaf EQ RTA overlay)
            val rtaMaxUpper = min(half - 1, 225)
            for (b in 0 until 15) {
                val start = FFT_BIN_RANGES_15[b].coerceIn(1, half - 1)
                val rawEnd = if (b == 14) rtaMaxUpper else FFT_BIN_RANGES_15[b + 1]
                val end = rawEnd.coerceIn(start + 1, half)
                var sum = 0f
                var count = 0
                for (k in start until end) {
                    val re = fft[2 * k].toFloat()
                    val im = fft[2 * k + 1].toFloat()
                    sum += hypot(re, im)
                    count++
                }
                val rawNorm = if (count > 0) ((sum / count) / 56f).coerceIn(0f, 1f) else 0f
                val prevRta = fft15[b]
                fft15[b] = if (rawNorm > prevRta) {
                    (prevRta * 0.35f + rawNorm * 0.65f).coerceIn(0f, 1f)
                } else {
                    (prevRta * 0.72f + rawNorm * 0.28f).coerceIn(0f, 1f)
                }
            }

            val profile = StudioAudioRuntime.activeProfileSnapshot
            val bypass = StudioAudioRuntime.activeBypass
            val audioLive = StudioAudioRuntime.isAudioActive.value && StudioAudioRuntime.isScreenInteractive.value && !bypass
            val decodeActive = audioLive && StudioAudioRuntime.aiAutoEqActive && profile.soundSeparationEnabled
            if (decodeActive) {
                val track = StudioAudioRuntime.currentTrack.value
                StudioAudioRuntime.instrumentDecoder.decodeRawFftZeroAlloc(
                    fft = fft,
                    samplingRate = samplingRate,
                    nowMs = now,
                    trackTitle = track.title,
                    trackArtist = track.artist
                )
                StudioAudioRuntime.hardwareDsp.updateDecodedInstrumentWeightsZeroAlloc(
                    decoder = StudioAudioRuntime.instrumentDecoder,
                    aiAccessEnabled = true,
                    soundSeparationEnabled = true
                )
                if (now - lastDspModulationMs >= 80L) {
                    lastDspModulationMs = now
                    StudioAudioRuntime.hardwareDsp.applyMaster360Position(
                        masterX = StudioAudioRuntime.liveMasterX,
                        masterY = StudioAudioRuntime.liveMasterY,
                        profile = profile,
                        effectiveTarget = StudioAudioRuntime.activeEffectiveTarget,
                        bypass = bypass,
                        clippingGuard = StudioAudioRuntime.activeClippingGuard
                    )
                }
            } else {
                StudioAudioRuntime.hardwareDsp.updateDecodedInstrumentWeightsZeroAlloc(
                    decoder = StudioAudioRuntime.instrumentDecoder,
                    aiAccessEnabled = false,
                    soundSeparationEnabled = false
                )
            }

            computeSpeakerTelemetry(profile, bypass, overallEnergy / 7f, decodeActive)

            peakDbSnapshot = speakerDbs[0]
            levelsSnapshot = smoothedLevels.copyOf()
            dbsSnapshot = speakerDbs.copyOf()
            fft7Snapshot = fft7.copyOf()
            rta15Snapshot = fft15.copyOf()
            focusXSnapshot = focusX
            focusYSnapshot = focusY
        }

        StudioAudioRuntime.publishTelemetry(
            peakDb = peakDbSnapshot,
            levels = levelsSnapshot,
            dbs = dbsSnapshot,
            fft7 = fft7Snapshot,
            focusX = focusXSnapshot,
            focusY = focusYSnapshot,
            rta15 = rta15Snapshot
        )
    }

    private fun computeSpeakerTelemetry(
        profile: DeviceProfile,
        bypass: Boolean,
        avgEnergy: Float,
        decodeActive: Boolean = false
    ) {
        val sub = (fft7[0] + fft7[1]) * 0.5f
        val mid = (fft7[2] + fft7[3] + fft7[4]) / 3f
        val high = (fft7[5] + fft7[6]) * 0.5f

        val bal = profile.lrBalance.coerceIn(-1f, 1f)
        val leftScale = if (bal > 0f) 1f - bal * 0.75f else 1f
        val rightScale = if (bal < 0f) 1f + bal * 0.75f else 1f
        val centerFocus = profile.stereoVocalCenterFocus.coerceIn(0.45f, 0.95f)
        val widthFactor = if (!bypass && profile.spatializerEnabled) {
            (profile.spatialWidth / 1.2f).coerceIn(0.65f, 1.38f)
        } else {
            0.55f
        }
        val surroundFactor = when {
            bypass -> 0.25f
            profile.masterDsp == MasterDspMode.CINEMA_SURROUND ||
                profile.masterDsp == MasterDspMode.CONCERT_HALL_3D -> 1.08f
            else -> 0.85f + profile.spatialRoomSize.coerceIn(0f, 0.45f) * 0.35f
        }
        val customActive = profile.customRoute.isNotEmpty()

        val liveMasterX = StudioAudioRuntime.liveMasterX
        val liveMasterY = StudioAudioRuntime.liveMasterY
        val lockedNodes = StudioAudioRuntime.activeLockedFlowNodes
        val defaults = defaultNodeCoords
        val decoder = StudioAudioRuntime.instrumentDecoder

        val nodes = SpeakerNode.entries
        for (i in nodes.indices) {
            val node = nodes[i]
            val isConnected = !customActive || profile.customRoute.contains(node.key)
            val coord = profile.speakerPositions[node.key] ?: defaults[node.key]
            val sx = coord?.x ?: 0.50f
            val sy = coord?.y ?: 0.50f
            val basePct = profile.speakerNodePercentages[node.key]
                ?: (profile.speakerNodeGains[node.key] ?: 1.0f).let { g ->
                    if (g.isFinite()) (g.coerceIn(0f, 1.4f) * 100f).toInt() else 100
                }
            val isNodeLocked = lockedNodes.contains(node.key)
            val proxPct = Master360MotionEngine.computeProximityNodePercentage(
                nodeKey = node.key,
                masterX = liveMasterX,
                masterY = liveMasterY,
                speakerX = sx,
                speakerY = sy,
                basePct = basePct,
                isRouted = isConnected,
                isLocked = isNodeLocked
            )
            val decodedPctBonus = if (decodeActive && isConnected && !isNodeLocked) {
                decoder.getNodePercentageDelta(node)
            } else {
                0
            }
            val livePct = (proxPct + decodedPctBonus).coerceIn(0, 100)
            val pctWeight = livePct / 100f
            val routedBoost = if (isConnected) 1.0f else 0.0f
            val nodeGain = pctWeight
            val instrumentBoost = if (decodeActive && isConnected && !isNodeLocked) {
                decoder.getNodeActivityBoost(node) * 0.28f
            } else {
                0f
            }

            val raw = (when (node) {
                SpeakerNode.MASTER -> avgEnergy * 1.1f
                SpeakerNode.L -> (sub * 0.40f + mid * 0.45f + high * 0.22f) * leftScale
                SpeakerNode.R -> (sub * 0.40f + mid * 0.45f + high * 0.22f) * rightScale
                SpeakerNode.C -> (mid * (0.65f + centerFocus * 0.35f) + high * 0.22f)
                SpeakerNode.SUB -> (sub * 1.18f) // Phase-coherent <140Hz LFE anchor
                SpeakerNode.FL -> (sub * 0.32f + mid * 0.48f + high * 0.30f) * leftScale * widthFactor
                SpeakerNode.FR -> (sub * 0.32f + mid * 0.48f + high * 0.30f) * rightScale * widthFactor
                SpeakerNode.SL -> (mid * 0.42f + high * 0.45f) * leftScale * widthFactor * surroundFactor
                SpeakerNode.SR -> (mid * 0.42f + high * 0.45f) * rightScale * widthFactor * surroundFactor
                SpeakerNode.LR -> (mid * 0.38f + high * 0.42f) * leftScale * widthFactor * surroundFactor
                SpeakerNode.RL -> (mid * 0.38f + high * 0.42f) * rightScale * widthFactor * surroundFactor
                SpeakerNode.BL -> (sub * 0.28f + mid * 0.36f + high * 0.32f) * leftScale * surroundFactor
                SpeakerNode.BR -> (sub * 0.28f + mid * 0.36f + high * 0.32f) * rightScale * surroundFactor
            } + instrumentBoost) * routedBoost * nodeGain

            val clamped = raw.coerceIn(0f, 1.0f)
            // Fast attack (0.55), smooth decay (0.22)
            val prev = smoothedLevels[i]
            val smooth = if (clamped > prev) prev * 0.45f + clamped * 0.55f else prev * 0.78f + clamped * 0.22f
            smoothedLevels[i] = smooth
            speakerDbs[i] = if (smooth < 0.002f) {
                -70f
            } else {
                max(-70f, min(0f, (20.0 * ln(smooth.toDouble()) / ln(10.0)).toFloat()))
            }
        }

        // Compute weighted live acoustic focal point across routed speaker plates + spectral sway (0 allocations)
        var wx = 0f
        var wy = 0f
        var weightSum = 0.001f
        for (i in nodes.indices) {
            val node = nodes[i]
            if (node == SpeakerNode.MASTER) continue
            val isRouted = !customActive || profile.customRoute.contains(node.key)
            if (!isRouted) continue
            val coord = profile.speakerPositions[node.key] ?: defaults[node.key] ?: continue
            val w = smoothedLevels[i] * 0.85f + 0.05f
            wx += coord.x * w
            wy += coord.y * w
            weightSum += w
        }
        val spectralPan = ((high - sub) * 0.04f * sin(nowMsOrTick() * 0.0018).toFloat()) + bal * 0.22f
        val spectralFrontPull = ((mid - sub) * 0.06f)
        val rawFocusX = ((wx / weightSum) + spectralPan).coerceIn(0.14f, 0.86f)
        val rawFocusY = ((wy / weightSum) - spectralFrontPull).coerceIn(0.14f, 0.86f)
        focusX = (focusX * 0.72f + rawFocusX * 0.28f).coerceIn(0.12f, 0.88f)
        focusY = (focusY * 0.72f + rawFocusY * 0.28f).coerceIn(0.12f, 0.88f)
    }

    private fun nowMsOrTick(): Double = lastFrameEmitMs.toDouble()

    companion object {
        private const val TAG = "AudioTelemetryMonitor"
        private val FFT_BIN_RANGES = intArrayOf(1, 3, 6, 12, 24, 48, 96, 220)
        private val FFT_BIN_RANGES_15 = intArrayOf(1, 2, 3, 4, 6, 8, 11, 15, 21, 29, 41, 58, 82, 116, 162, 225)
    }
}
