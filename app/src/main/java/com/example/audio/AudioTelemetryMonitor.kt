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
    private var attachedSessionId: Int = -1
    private var consecutiveSilentFrames: Int = 0
    private var silentFallbackSessionId: Int = -1
    private var silentFallbackTimestampMs: Long = 0L
    private var lastObservedAudioActive: Boolean = false
    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var visualizerTeardownCount: Int = 0
        private set

    @Volatile
    var btStableRebindSkipCount: Int = 0
        private set

    @androidx.annotation.VisibleForTesting
    internal fun attachedSessionIdForTest(): Int = attachedSessionId

    @androidx.annotation.VisibleForTesting
    internal fun silentFallbackSessionIdForTest(): Int = silentFallbackSessionId

    @androidx.annotation.VisibleForTesting
    internal fun simulateSilentFallbackForTest(sessionId: Int, timestampMs: Long) {
        silentFallbackSessionId = sessionId
        silentFallbackTimestampMs = timestampMs
        lastObservedAudioActive = StudioAudioRuntime.isAudioActive.value
    }

    @androidx.annotation.VisibleForTesting
    internal fun evaluateSilentFallbackRecoveryForTest(nowMs: Long): Int {
        refreshSilentFallbackState(nowMs)
        return silentFallbackSessionId
    }

    @androidx.annotation.VisibleForTesting
    internal fun simulateRunningSessionForTest(running: Boolean, sessionId: Int = 0) {
        isRunning = running
        attachedSessionId = if (running) sessionId else -1
    }

    @androidx.annotation.VisibleForTesting
    internal fun lastSpectralCentroidHzForTest(): Float = lastSpectralCentroidHz

    private fun safeUptimeMillis(): Long = try {
        android.os.SystemClock.uptimeMillis()
    } catch (_: Throwable) {
        System.nanoTime() / 1_000_000L
    }

    @Synchronized
    private fun refreshSilentFallbackState(nowMs: Long = safeUptimeMillis()) {
        val currentActive = StudioAudioRuntime.isAudioActive.value
        val transitionedToActive = !lastObservedAudioActive && currentActive
        lastObservedAudioActive = currentActive
        if (transitionedToActive && silentFallbackSessionId > 0) {
            silentFallbackSessionId = -1
            silentFallbackTimestampMs = 0L
            consecutiveSilentFrames = 0
            return
        }
        if (silentFallbackSessionId > 0 && silentFallbackTimestampMs > 0L) {
            val elapsed = nowMs - silentFallbackTimestampMs
            if (elapsed < 0L || elapsed >= SILENT_FALLBACK_RECOVERY_MS) {
                silentFallbackSessionId = -1
                silentFallbackTimestampMs = 0L
                consecutiveSilentFrames = 0
            }
        }
    }

    // Pre-allocated scratch buffers (zero GC churn)
    private val fft7 = FloatArray(7)
    private val fft15 = FloatArray(15)
    private val smoothedLevels = FloatArray(SpeakerNode.entries.size)
    private val speakerDbs = FloatArray(SpeakerNode.entries.size) { -70f }
    // Zero-alloc live acoustic telemetry features for the 236-preset AI scorer
    @Volatile
    var lastSpectralCentroidHz: Float = 1850f
        private set
    @Volatile
    var lastDynamicRangeDb: Float = 9.5f
        private set
    private var rollingPeakEnergyEma: Float = 0.9f
    private var rollingFloorEnergyEma: Float = 0.35f
    // Double-buffered publish arrays eliminate 4 per-frame .copyOf() heap allocations (~120 allocs/sec)
    private val publishFft7 = FloatArray(7)
    private val publishRta15 = FloatArray(15)
    private val publishLevels = FloatArray(SpeakerNode.entries.size)
    private val publishDbs = FloatArray(SpeakerNode.entries.size) { -70f }
    private val defaultNodeCoords = SpeakerNode.defaultNormalizedPositions()
    private var focusX = 0.5f
    private var focusY = 0.5f
    private var lastFrameEmitMs = 0L

    @Synchronized
    fun startIfPermitted(): Boolean {
        refreshSilentFallbackState()
        val rawPreferred = if (StudioAudioRuntime.isBluetoothOutputActive()) {
            0
        } else {
            StudioAudioRuntime.activeAudioSessionId.value.coerceAtLeast(0)
        }
        val preferredSessionId = if (rawPreferred > 0 && rawPreferred == silentFallbackSessionId) 0 else rawPreferred
        if (isRunning) {
            if (attachedSessionId == preferredSessionId) return true
            if (StudioAudioRuntime.isBluetoothOutputActive() && attachedSessionId == 0) {
                btStableRebindSkipCount++
                return true
            }
            stopAndRelease()
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return try {
            var resolvedSessionId = preferredSessionId
            val vis = if (preferredSessionId > 0) {
                runCatching { Visualizer(preferredSessionId) }.getOrElse { err ->
                    Log.w(TAG, "Visualizer attach on session $preferredSessionId failed, falling back to session 0: ${err.message}")
                    resolvedSessionId = 0
                    Visualizer(0)
                }
            } else {
                Visualizer(0)
            }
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
            attachedSessionId = resolvedSessionId
            consecutiveSilentFrames = 0
            isRunning = true
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Visualizer attach skipped: ${t.message}")
            stopAndRelease()
            false
        }
    }

    @Synchronized
    fun rebindSessionIfNeeded(sessionId: Int) {
        refreshSilentFallbackState()
        if (StudioAudioRuntime.isBluetoothOutputActive()) {
            // On Bluetooth output, maintain a stable global mix (session 0) Visualizer attachment
            // so short Reel/video transitions never tear down & recreate Visualizer.
            if (!isRunning) return
            if (attachedSessionId == 0) {
                btStableRebindSkipCount++
                return
            }
            stopAndRelease()
            startIfPermitted()
            return
        }
        val targetSessionId = sessionId.coerceAtLeast(0)
        if (targetSessionId != silentFallbackSessionId) {
            silentFallbackSessionId = -1
            silentFallbackTimestampMs = 0L
        }
        if (!isRunning) return
        val resolvedTarget = if (targetSessionId > 0 && targetSessionId == silentFallbackSessionId) 0 else targetSessionId
        if (attachedSessionId == resolvedTarget) return
        stopAndRelease()
        startIfPermitted()
    }

    @Synchronized
    private fun fallbackToSessionZero(failedSessionId: Int) {
        if (!isRunning || attachedSessionId != failedSessionId || failedSessionId <= 0) return
        Log.w(TAG, "Visualizer session $failedSessionId returned consecutive silent frames; falling back to global session 0")
        silentFallbackSessionId = failedSessionId
        silentFallbackTimestampMs = safeUptimeMillis()
        lastObservedAudioActive = StudioAudioRuntime.isAudioActive.value
        consecutiveSilentFrames = 0
        StudioAudioRuntime.bindAudioSession(0)
        stopAndRelease()
        startIfPermitted()
    }

    private val captureLock = Any()

    @Synchronized
    fun stopAndRelease() {
        val hadActiveAttachment = isRunning || visualizer != null || attachedSessionId >= 0
        isRunning = false
        attachedSessionId = -1
        if (hadActiveAttachment) {
            visualizerTeardownCount++
        }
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

    @androidx.annotation.VisibleForTesting
    internal fun processFftFrameForTest(
        fft: ByteArray,
        samplingRate: Int = 48_000,
        nowMs: Long = System.currentTimeMillis(),
        nowUptimeMs: Long = nowMs,
        allowZeroJitterVideoSync: Boolean = false
    ) {
        val prevRunning = isRunning
        isRunning = true
        try {
            processFftBytes(
                fft = fft,
                samplingRate = samplingRate,
                nowOverrideMs = nowMs,
                nowUptimeOverrideMs = nowUptimeMs,
                allowZeroJitterVideoSyncForTest = allowZeroJitterVideoSync
            )
        } finally {
            isRunning = prevRunning
        }
    }

    private fun processFftBytes(
        fft: ByteArray,
        samplingRate: Int = 48_000,
        nowOverrideMs: Long? = null,
        nowUptimeOverrideMs: Long? = null,
        allowZeroJitterVideoSyncForTest: Boolean = false
    ) {
        val peakDbSnapshot: Float
        val focusXSnapshot: Float
        val focusYSnapshot: Float
        var sessionToFallback = -1

        refreshSilentFallbackState(nowUptimeOverrideMs ?: safeUptimeMillis())
        synchronized(captureLock) {
            if (!isRunning) return
            val now = nowOverrideMs ?: System.currentTimeMillis()
            val uiForeground = StudioAudioRuntime.isUiForeground.value
            // 33 ms (30 FPS) when Studio EQ UI is visible; 240 ms (~4 Hz) when running in background
            // (unit tests passing nowOverrideMs bypass background throttling)
            val minIntervalMs = if (nowOverrideMs != null || uiForeground) 33L else 240L
            if (now >= lastFrameEmitMs && now - lastFrameEmitMs < minIntervalMs) return
            lastFrameEmitMs = now

            val half = fft.size / 2
            if (half < 16) return

            // Bin ranges mapped cleanly across 7 perceptual bands + zero-alloc spectral centroid & dynamic range
            var overallEnergy = 0f
            var weightedFreqSum = 0f
            var totalMagSum = 0f
            var maxBandEnergy = 0.05f
            var minBandEnergy = 2.2f
            val sampleRateHz = when {
                samplingRate > 200_000 -> samplingRate / 1000f
                samplingRate in 8_000..192_000 -> samplingRate.toFloat()
                else -> 48_000f
            }
            val hzPerBin = (sampleRateHz / fft.size.coerceAtLeast(2).toFloat()).coerceIn(10f, 500f)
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
                    val binMag = hypot(re, im)
                    sum += binMag
                    weightedFreqSum += binMag * (k * hzPerBin)
                    totalMagSum += binMag
                    count++
                }
                val mag = if (count > 0) (sum / count) / 48f else 0f
                val clampedBand = mag.coerceIn(0f, 2.2f)
                fft7[band] = clampedBand
                overallEnergy += clampedBand
                if (clampedBand > maxBandEnergy) maxBandEnergy = clampedBand
                if (clampedBand < minBandEnergy) minBandEnergy = clampedBand
            }
            if (totalMagSum > 0.01f) {
                val rawCentroid = (weightedFreqSum / totalMagSum).coerceIn(80f, 16000f)
                lastSpectralCentroidHz = (lastSpectralCentroidHz * 0.70f + rawCentroid * 0.30f).coerceIn(80f, 16000f)
                val meanBand = (overallEnergy / 7f).coerceAtLeast(0.02f)
                rollingPeakEnergyEma = if (maxBandEnergy > rollingPeakEnergyEma) {
                    rollingPeakEnergyEma * 0.65f + maxBandEnergy * 0.35f
                } else {
                    rollingPeakEnergyEma * 0.94f + maxBandEnergy * 0.06f
                }
                rollingFloorEnergyEma = if (minBandEnergy < rollingFloorEnergyEma) {
                    rollingFloorEnergyEma * 0.70f + minBandEnergy * 0.30f
                } else {
                    rollingFloorEnergyEma * 0.92f + minBandEnergy * 0.08f
                }
                val ratio = ((rollingPeakEnergyEma + maxBandEnergy * 0.5f) /
                    ((rollingFloorEnergyEma + meanBand * 0.35f).coerceAtLeast(0.06f))).coerceIn(1.1f, 25f)
                val drDb = (20.0 * ln(ratio.toDouble()) / ln(10.0)).toFloat().coerceIn(3.0f, 20.0f)
                lastDynamicRangeDb = (lastDynamicRangeDb * 0.75f + drDb * 0.25f).coerceIn(3.0f, 20.0f)
            }

            // If attached to a non-zero session that yields consecutive silent frames while music plays,
            // fall back cleanly to global session 0 so live AI adaptation & decoder never stall.
            if (attachedSessionId > 0 && StudioAudioRuntime.isAudioActive.value) {
                if (overallEnergy < SILENT_FRAME_ENERGY_THRESHOLD) {
                    consecutiveSilentFrames++
                    if (consecutiveSilentFrames >= SILENT_FALLBACK_FRAME_THRESHOLD) {
                        sessionToFallback = attachedSessionId
                    }
                } else {
                    consecutiveSilentFrames = 0
                }
            } else if (overallEnergy >= SILENT_FRAME_ENERGY_THRESHOLD) {
                consecutiveSilentFrames = 0
            }

            // 15 ISO-spaced RTA bins: only compute when UI is in foreground (or during unit test injection)
            if (uiForeground || nowOverrideMs != null) {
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
            }

            val profile = StudioAudioRuntime.activeProfileSnapshot
            val bypass = StudioAudioRuntime.activeBypass
            val hasLiveFftSignal = overallEnergy > 0.05f
            val audioLive = (StudioAudioRuntime.isAudioActive.value || hasLiveFftSignal) &&
                StudioAudioRuntime.isScreenInteractive.value &&
                !bypass
            val aiAccess = StudioEqPipeline.snapshot.value.aiAccessEnabled && StudioAudioRuntime.aiAccessEnabled
            val zeroJitterVideoSync = (nowOverrideMs == null || allowZeroJitterVideoSyncForTest) &&
                StudioAudioRuntime.shouldUseZeroJitterVideoSyncMode()
            val decodeActive = audioLive && aiAccess && profile.soundSeparationEnabled && !zeroJitterVideoSync
            if (decodeActive) {
                val track = StudioAudioRuntime.currentTrack.value
                StudioAudioRuntime.instrumentDecoder.decodeRawFftZeroAlloc(
                    fft = fft,
                    samplingRate = samplingRate,
                    nowMs = now,
                    trackTitle = track.title,
                    trackArtist = track.artist,
                    soundSeparationMode = profile.effectiveSoundSeparationMode,
                    masterX = StudioAudioRuntime.liveMasterX,
                    masterY = StudioAudioRuntime.liveMasterY,
                    trackPackageName = track.packageName
                )
            } else if (!aiAccess || bypass || !profile.soundSeparationEnabled || !audioLive || zeroJitterVideoSync) {
                StudioAudioRuntime.hardwareDsp.updateDecodedInstrumentWeightsZeroAlloc(
                    decoder = StudioAudioRuntime.instrumentDecoder,
                    aiAccessEnabled = false,
                    soundSeparationEnabled = false
                )
            }

            if (audioLive && aiAccess && !zeroJitterVideoSync &&
                (profile.soundSeparationEnabled || StudioAudioRuntime.master360OrbitEnabled)
            ) {
                val nowUptime = nowUptimeOverrideMs ?: android.os.SystemClock.uptimeMillis()
                val modIntervalMs = when {
                    nowOverrideMs != null -> 80L
                    StudioAudioRuntime.isBluetoothOutputActive() ->
                        maxOf(StudioEqPipeline.BLUETOOTH_FLOW_TICK_INTERVAL_MS, if (uiForeground) 220L else 240L)
                    uiForeground -> 80L
                    else -> 240L
                }
                // Unified cadence: skip redundant dispatch when masterOrbitRunnable is actively ticking
                val uptimeDelta = nowUptime - StudioAudioRuntime.lastFlowTickDispatchMs
                val wallDelta = now - lastDspModulationMs
                if (!StudioAudioRuntime.isOrbitLoopActive &&
                    (uptimeDelta < 0L || uptimeDelta >= modIntervalMs) &&
                    (wallDelta < 0L || wallDelta >= modIntervalMs)
                ) {
                    lastDspModulationMs = now
                    StudioAudioRuntime.lastFlowTickDispatchMs = nowUptime
                    StudioEqPipeline.dispatchSynchronizedFlowTick(
                        masterX = StudioAudioRuntime.liveMasterX,
                        masterY = StudioAudioRuntime.liveMasterY,
                        profile = profile,
                        effectiveTarget = StudioAudioRuntime.activeEffectiveTarget,
                        bypass = bypass,
                        clippingGuard = StudioAudioRuntime.activeClippingGuard,
                        nowUptimeMs = nowUptime
                    )
                }
            }

            // Battery/CPU optimization: when UI is in background (e.g., Instagram/Spotify/YouTube),
            // keep FFT + InstrumentPositionDecoder + Hardware DSP 100% live but skip 13-node UI meter ln() math.
            if (uiForeground || nowOverrideMs != null) {
                computeSpeakerTelemetry(profile, bypass, overallEnergy / 7f, decodeActive)
            }

            peakDbSnapshot = speakerDbs[0]
            System.arraycopy(smoothedLevels, 0, publishLevels, 0, smoothedLevels.size)
            System.arraycopy(speakerDbs, 0, publishDbs, 0, speakerDbs.size)
            System.arraycopy(fft7, 0, publishFft7, 0, fft7.size)
            System.arraycopy(fft15, 0, publishRta15, 0, fft15.size)
            focusXSnapshot = focusX
            focusYSnapshot = focusY
        }

        if (sessionToFallback > 0) {
            fallbackToSessionZero(sessionToFallback)
            return
        }

        StudioAudioRuntime.publishTelemetry(
            peakDb = peakDbSnapshot,
            levels = publishLevels,
            dbs = publishDbs,
            fft7 = publishFft7,
            focusX = focusXSnapshot,
            focusY = focusYSnapshot,
            rta15 = publishRta15,
            spectralCentroidHz = lastSpectralCentroidHz,
            dynamicRangeDb = lastDynamicRangeDb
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
        private const val SILENT_FRAME_ENERGY_THRESHOLD = 0.005f
        private const val SILENT_FALLBACK_FRAME_THRESHOLD = 8
        const val SILENT_FALLBACK_RECOVERY_MS = 3_000L
        private val FFT_BIN_RANGES = intArrayOf(1, 3, 6, 12, 24, 48, 96, 220)
        private val FFT_BIN_RANGES_15 = intArrayOf(1, 2, 3, 4, 6, 8, 11, 15, 21, 29, 41, 58, 82, 116, 162, 225)
    }
}
