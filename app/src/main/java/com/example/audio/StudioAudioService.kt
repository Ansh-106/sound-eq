package com.example.audio

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.Spatializer
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.dsp.Master360MotionEngine
import com.example.model.AudioTarget
import com.example.model.MasterOrbitMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Universal Multi-Brand Core Audio Foreground Service (API 23 -> 37+).
 *
 * Bridges [HardwareDspController] cleanly to system audio via:
 * - [AudioManager.registerAudioDeviceCallback] (Bluetooth / Wired / USB / Phone Speaker)
 * - [AudioManager.registerAudioPlaybackCallback] on API 26+ (reactive playback start/stop)
 *   with lightweight screen-on `isMusicActive` fallback on Android 6.0–7.1 (API 23–25)
 * - [AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION] /
 *   [AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION] (per-app audio session binding
 *   for Xiaomi/Oppo/Vivo ROMs + automatic global session 0 fallback)
 *
 * Battery & Version Guarantees:
 * - ZERO partial wake locks.
 * - Strictly version-gated `startForeground`: API 34+ (`mediaPlayback` + `onTimeout`),
 *   API 29-33 (`mediaPlayback`), API 23-28 (standard foreground service).
 * - Immediately suspends ALL Visualizer/FFT polling on screen-off (`!PowerManager.isInteractive`)
 *   or silence (`!AudioManager.isMusicActive`), keeping hardware DSP active at ~0% CPU.
 */
class StudioAudioService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var audioManager: AudioManager? = null
    private var powerManager: PowerManager? = null
    private var telemetryMonitor: AudioTelemetryMonitor? = null
    private var isScreenInteractive: Boolean = true
    private var isScreenReceiverRegistered: Boolean = false
    private var isSessionReceiverRegistered: Boolean = false
    @Volatile
    private var boundSessionOwnerPackage: String? = null
    @Volatile
    private var boundSessionId: Int = 0
    @Volatile
    private var boundSessionOpenedAtMs: Long = 0L
    private var orbitPhaseRad: Float = 0f
    private var lastOrbitTickMs: Long = 0L
    private var isOrbitLoopRunning: Boolean = false

    private var isDeviceCallbackRegistered: Boolean = false
    private var isDolbyObserverRegistered: Boolean = false
    private var spatializerStateListener: Any? = null
    private var audioPlaybackCallback: Any? = null

    private val isTornDown = AtomicBoolean(false)
    private val dolbyExecutorLock = Any()
    private var dolbyRefreshExecutor: ExecutorService? = null

    private fun dispatchDolbyAtmosRefreshAsync() {
        val executor = synchronized(dolbyExecutorLock) {
            val existing = dolbyRefreshExecutor
            if (existing != null && !existing.isShutdown) {
                existing
            } else {
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "StudioEqDolbyRefresh").apply { isDaemon = true }
                }.also { dolbyRefreshExecutor = it }
            }
        }
        runCatching {
            executor.execute {
                runCatching { StudioAudioRuntime.refreshDolbyAtmosState(applicationContext) }
            }
        }
    }

    private val dolbySettingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            dispatchDolbyAtmosRefreshAsync()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenStateChanged(false)
                Intent.ACTION_SCREEN_ON -> onScreenStateChanged(true)
            }
        }
    }

    /**
     * Bridges third-party player AudioEffect sessions (Spotify, YouTube Music, Samsung Music, etc.)
     * so phones that block global session 0 (e.g., Xiaomi/MIUI/HyperOS, Vivo/FuntouchOS, Oppo/ColorOS)
     * seamlessly receive hardware DSP on the active media app's sessionId.
     *
     * Security hardening: validates `sourcePackage` against the active track package (when non-empty)
     * or active media playback configurations (API 26+) before rebinding away from session 0.
     */
    private val audioEffectSessionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val sourcePackage = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)?.trim().orEmpty()
            if (sourcePackage.isEmpty() || sourcePackage == applicationContext.packageName) return
            val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
            if (sessionId <= 0) return

            when (action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                    if (!isInstalledPackage(sourcePackage)) {
                        Log.w(TAG, "Rejected AudioEffect session open from non-installed package: $sourcePackage")
                        return
                    }
                    if (StudioAudioRuntime.isBluetoothOutputActive()) {
                        // Keep stable global mix session 0 on Bluetooth so Reel/video switches never tear down DSP/Visualizer
                        boundSessionOwnerPackage = null
                        boundSessionId = 0
                        boundSessionOpenedAtMs = 0L
                        StudioAudioRuntime.bindAudioSession(0)
                        telemetryMonitor?.rebindSessionIfNeeded(0)
                    } else {
                        val hasActiveMediaPlayback = hasConfirmedActiveMediaPlayback(audioManager)
                        val currentTrack = StudioAudioRuntime.currentTrack.value
                        val currentActiveSession = StudioAudioRuntime.activeAudioSessionId.value.takeIf { it > 0 } ?: boundSessionId
                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        val previousOwnerStillPlaying = currentTrack.isPlaying &&
                            currentTrack.packageName.isNotBlank() &&
                            currentTrack.packageName.equals(boundSessionOwnerPackage, ignoreCase = true)
                        val allowRebind = shouldAcceptAudioEffectSessionOpen(
                            sourcePackage = sourcePackage,
                            currentTrackPackage = currentTrack.packageName,
                            currentTrackPlaying = currentTrack.isPlaying,
                            hasActiveMediaPlayback = hasActiveMediaPlayback,
                            activeSessionId = currentActiveSession,
                            boundSessionOwnerPackage = boundSessionOwnerPackage,
                            sessionId = sessionId,
                            boundSessionOpenedAtMs = boundSessionOpenedAtMs,
                            nowMs = nowMs,
                            previousOwnerStillPlaying = previousOwnerStillPlaying
                        )
                        if (!allowRebind) {
                            Log.w(TAG, "Ignored unverified AudioEffect session open from $sourcePackage (session=$sessionId)")
                            return
                        }
                        boundSessionOwnerPackage = sourcePackage
                        boundSessionId = sessionId
                        boundSessionOpenedAtMs = nowMs
                        StudioAudioRuntime.bindAudioSession(sessionId)
                        telemetryMonitor?.rebindSessionIfNeeded(sessionId)
                    }
                    updateNotification(isSleeping = !isScreenInteractive)
                }
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                    val currentActiveSession = StudioAudioRuntime.activeAudioSessionId.value.takeIf { it > 0 } ?: boundSessionId
                    val allowClose = shouldAcceptAudioEffectSessionClose(
                        sourcePackage = sourcePackage,
                        sessionId = sessionId,
                        activeSessionId = currentActiveSession,
                        boundSessionOwnerPackage = boundSessionOwnerPackage
                    )
                    if (!allowClose) {
                        Log.w(
                            TAG,
                            "Rejected spoofed AudioEffect session close from $sourcePackage " +
                                "(session=$sessionId, owner=$boundSessionOwnerPackage)"
                        )
                        return
                    }
                    // Fall back cleanly to global mix session 0 and clear ownership
                    boundSessionOwnerPackage = null
                    boundSessionId = 0
                    boundSessionOpenedAtMs = 0L
                    StudioAudioRuntime.bindAudioSession(0)
                    telemetryMonitor?.rebindSessionIfNeeded(0)
                    updateNotification(isSleeping = !isScreenInteractive)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun isInstalledPackage(packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        return runCatching {
            packageManager.getApplicationInfo(pkg, 0)
            true
        }.getOrDefault(false)
    }

    internal fun getAudioEffectSessionReceiverForTest(): BroadcastReceiver = audioEffectSessionReceiver

    internal fun getBoundSessionOwnerPackageForTest(): String? = boundSessionOwnerPackage

    internal fun getBoundSessionOpenedAtMsForTest(): Long = boundSessionOpenedAtMs

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshDetectedAudioOutput()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshDetectedAudioOutput()
        }
    }

    private fun onPlaybackConfigurationsChanged(hasActiveConfig: Boolean) {
        val hasActivePlayback = hasActiveConfig || (audioManager?.isMusicActive == true)
        val heldActive = StudioAudioRuntime.evaluateQuietPassageHold(hasActivePlayback)
        evaluateTelemetryState(heldActive)
        if (isScreenInteractive && heldActive) {
            mainHandler.removeCallbacks(activityPollRunnable)
            mainHandler.postDelayed(activityPollRunnable, ACTIVE_POLL_INTERVAL_MS)
        } else if (!heldActive) {
            mainHandler.removeCallbacks(activityPollRunnable)
        }
    }

    // Runs while screen is ON and playback (or 4s quiet-passage hold) is active;
    // on API 26+ stops rescheduling on genuine silence so AudioPlaybackCallback wakes it at 0% idle cost.
    // On Android 6.0–7.1 (API 23–25), falls back to a light 2.5s screen-on check when idle.
    private val activityPollRunnable = object : Runnable {
        override fun run() {
            if (!isScreenInteractive) return
            val musicActive = audioManager?.isMusicActive == true
            val heldActive = StudioAudioRuntime.evaluateQuietPassageHold(musicActive)
            evaluateTelemetryState(heldActive)
            if (heldActive) {
                mainHandler.postDelayed(this, ACTIVE_POLL_INTERVAL_MS)
            } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                mainHandler.postDelayed(this, LEGACY_IDLE_POLL_INTERVAL_MS)
            }
        }
    }

    // Battery-safe 360° Master surround motion loop (~12.5 Hz in foreground, 5 Hz in background, paused during background video apps)
    private val masterOrbitRunnable = object : Runnable {
        override fun run() {
            if (!isScreenInteractive || StudioAudioRuntime.shouldUseZeroJitterVideoSyncMode()) {
                isOrbitLoopRunning = false
                StudioAudioRuntime.isOrbitLoopActive = false
                lastOrbitTickMs = 0L
                StudioAudioRuntime.recenterHardwareMasterToAnchor()
                return
            }
            val musicPlaying = StudioAudioRuntime.isAudioActive.value
            val motion = StudioAudioRuntime.resolveActiveMotionParameters(musicPlaying = musicPlaying)
            if (!motion.shouldMove) {
                isOrbitLoopRunning = false
                StudioAudioRuntime.isOrbitLoopActive = false
                lastOrbitTickMs = 0L
                StudioAudioRuntime.recenterHardwareMasterToAnchor()
                return
            }
            StudioAudioRuntime.isOrbitLoopActive = true
            val tickIntervalMs = when {
                StudioAudioRuntime.isBluetoothOutputActive() -> StudioAudioRuntime.BLUETOOTH_ORBIT_TICK_INTERVAL_MS
                StudioAudioRuntime.isUiForeground.value -> ORBIT_TICK_INTERVAL_MS
                else -> BACKGROUND_ORBIT_TICK_INTERVAL_MS
            }
            val now = android.os.SystemClock.uptimeMillis()
            if (StudioAudioRuntime.isTeleportGlideActive) {
                StudioAudioRuntime.stepTeleportGlideZeroAlloc(now)
                lastOrbitTickMs = now
                mainHandler.postDelayed(this, StudioAudioRuntime.TELEPORT_GLIDE_TICK_MS)
                return
            }
            if (now < StudioAudioRuntime.aiTeleportHoldUntilMs) {
                // Hold crisply at the AI teleport landing vantage point so the jump is clearly heard
                lastOrbitTickMs = now
                mainHandler.postDelayed(this, tickIntervalMs)
                return
            }
            val dt = if (lastOrbitTickMs == 0L) tickIntervalMs else (now - lastOrbitTickMs).coerceIn(16L, 300L)
            lastOrbitTickMs = now
            orbitPhaseRad = Master360MotionEngine.advancePhase(
                currentPhaseRad = orbitPhaseRad,
                deltaMs = dt,
                speed = motion.speed
            )
            val anchor = StudioAudioRuntime.activeProfileSnapshot.speakerPositions[SpeakerNode.MASTER.key]
            val anchorX = anchor?.x ?: 0.50f
            val anchorY = anchor?.y ?: 0.50f
            val focus = StudioAudioRuntime.acousticFocusPoint.value
            val nextX = Master360MotionEngine.computePositionX(
                phaseRad = orbitPhaseRad,
                mode = motion.pattern,
                orbitRadius = motion.radius,
                anchorX = anchorX,
                audioFocusX = focus.x,
                aiResolvedPattern = motion.pattern
            )
            val nextY = Master360MotionEngine.computePositionY(
                phaseRad = orbitPhaseRad,
                mode = motion.pattern,
                orbitRadius = motion.radius,
                anchorY = anchorY,
                audioFocusY = focus.y,
                aiResolvedPattern = motion.pattern
            )
            StudioAudioRuntime.updateLiveMasterPosition(nextX, nextY, applyHardwareDsp = true)
            mainHandler.postDelayed(this, tickIntervalMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isTornDown.set(false)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        telemetryMonitor = AudioTelemetryMonitor(applicationContext)
        isScreenInteractive = powerManager?.isInteractive ?: true
        StudioAudioRuntime.updateScreenInteractive(isScreenInteractive)

        createNotificationChannel()
        StudioAudioRuntime.registerRealTimeDeviceMonitor(applicationContext, refreshNow = false)
        registerSystemCallbacks()
        refreshDetectedAudioOutput()
        StudioAudioRuntime.hydrateFromStorageIfNeeded(applicationContext, StudioAudioRuntime.liveOutputDevice.value)
        StudioAudioRuntime.refreshMusicVolumeRatio(applicationContext)
        dispatchDolbyAtmosRefreshAsync()

        StudioEqPipeline.setAiAccessEnabled(StudioAudioRuntime.aiAccessEnabled)
        StudioAudioRuntime.applyHardwareProfile(
            profile = StudioAudioRuntime.activeProfileSnapshot,
            effectiveTarget = StudioAudioRuntime.activeEffectiveTarget,
            bypass = StudioAudioRuntime.activeBypass,
            clippingGuard = StudioAudioRuntime.activeClippingGuard
        )
        StudioAudioRuntime.onTeleportPhaseSyncCallback = { landingPhase ->
            orbitPhaseRad = landingPhase
        }
        StudioAudioRuntime.onMixerNotificationRefreshCallback = {
            mainHandler.post {
                if (StudioAudioRuntime.isServiceRunning.value) {
                    updateNotification(isSleeping = !isScreenInteractive)
                }
            }
        }
        StudioAudioRuntime.updateServiceRunning(true)
        StudioEqTileHelper.requestTileUpdate(applicationContext)
        scheduleOrSuspendPolling()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        val notification = buildNotification(isSleeping = !isScreenInteractive)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                // Android 6.0-9 (API 23-28) standard Foreground Service
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        StudioAudioRuntime.updateServiceRunning(true)
        StudioEqTileHelper.requestTileUpdate(applicationContext)
        refreshDetectedAudioOutput()
        scheduleOrSuspendPolling()
        return START_STICKY
    }

    /**
     * Android 15/16/17+ (API 35+) mandatory FGS timeout handler.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelfCleanly()
    }

    override fun onDestroy() {
        performCleanTeardown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun performCleanTeardown() {
        if (!isTornDown.compareAndSet(false, true)) return
        mainHandler.removeCallbacks(activityPollRunnable)
        mainHandler.removeCallbacks(masterOrbitRunnable)
        isOrbitLoopRunning = false
        StudioAudioRuntime.isOrbitLoopActive = false
        lastOrbitTickMs = 0L
        StudioAudioRuntime.onTeleportPhaseSyncCallback = null
        StudioAudioRuntime.onMixerNotificationRefreshCallback = null
        // Android 17 bg-audio hardening: ensure Dual-Deck mixer pauses & abandons audio focus when FGS stops
        StudioAudioRuntime.onServiceStopRequestedCallback?.invoke()
        telemetryMonitor?.stopAndRelease()
        telemetryMonitor = null
        boundSessionOwnerPackage = null
        boundSessionId = 0
        boundSessionOpenedAtMs = 0L
        unregisterSystemCallbacks()
        synchronized(dolbyExecutorLock) {
            runCatching { dolbyRefreshExecutor?.shutdownNow() }
            dolbyRefreshExecutor = null
        }
        StudioAudioRuntime.updateServiceRunning(false)
        StudioAudioRuntime.clearLiveMeters()
        if (!StudioAudioRuntime.isUiForeground.value) {
            StudioAudioRuntime.releaseHardwareAndBanks()
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        StudioEqTileHelper.requestTileUpdate(applicationContext)
    }

    private fun stopSelfCleanly() {
        performCleanTeardown()
        stopSelf()
    }

    private fun onScreenStateChanged(interactive: Boolean) {
        isScreenInteractive = interactive
        StudioAudioRuntime.updateScreenInteractive(interactive)
        if (!interactive) {
            mainHandler.removeCallbacks(masterOrbitRunnable)
            isOrbitLoopRunning = false
            StudioAudioRuntime.isOrbitLoopActive = false
            lastOrbitTickMs = 0L
            StudioAudioRuntime.recenterHardwareMasterToAnchor()
        }
        scheduleOrSuspendPolling()
        updateNotification(isSleeping = !interactive)
    }

    private fun evaluateTelemetryState(musicActive: Boolean) {
        val aiTelemetryNeeded = StudioAudioRuntime.aiAccessEnabled &&
            (StudioAudioRuntime.aiAutoEqActive || StudioAudioRuntime.activeProfileSnapshot.soundSeparationEnabled)
        val needTelemetry = isScreenInteractive && musicActive &&
            (StudioAudioRuntime.isUiForeground.value || aiTelemetryNeeded)

        if (needTelemetry) {
            val started = telemetryMonitor?.startIfPermitted() ?: false
            if (!started && StudioAudioRuntime.activeProfileSnapshot.soundSeparationEnabled && !StudioAudioRuntime.activeBypass) {
                StudioAudioRuntime.instrumentDecoder.applyGenreFallbackWhenSilentZeroAlloc(
                    soundSeparationMode = StudioAudioRuntime.activeProfileSnapshot.effectiveSoundSeparationMode,
                    masterX = StudioAudioRuntime.liveMasterX,
                    masterY = StudioAudioRuntime.liveMasterY
                )
                StudioEqPipeline.dispatchSynchronizedFlowTick(
                    masterX = StudioAudioRuntime.liveMasterX,
                    masterY = StudioAudioRuntime.liveMasterY
                )
            }
        } else {
            telemetryMonitor?.stopAndRelease()
        }

        val shouldRunOrbit = isScreenInteractive &&
            !StudioAudioRuntime.shouldUseZeroJitterVideoSyncMode() &&
            StudioAudioRuntime.resolveActiveMotionParameters(musicPlaying = musicActive).shouldMove
        if (shouldRunOrbit && !isOrbitLoopRunning) {
            isOrbitLoopRunning = true
            StudioAudioRuntime.isOrbitLoopActive = true
            lastOrbitTickMs = 0L
            mainHandler.removeCallbacks(masterOrbitRunnable)
            mainHandler.post(masterOrbitRunnable)
        } else if (!shouldRunOrbit && isOrbitLoopRunning) {
            isOrbitLoopRunning = false
            StudioAudioRuntime.isOrbitLoopActive = false
            lastOrbitTickMs = 0L
            mainHandler.removeCallbacks(masterOrbitRunnable)
            StudioAudioRuntime.recenterHardwareMasterToAnchor()
        }
    }

    private fun scheduleOrSuspendPolling() {
        mainHandler.removeCallbacks(activityPollRunnable)
        if (!isScreenInteractive) {
            mainHandler.removeCallbacks(masterOrbitRunnable)
            isOrbitLoopRunning = false
            StudioAudioRuntime.isOrbitLoopActive = false
            lastOrbitTickMs = 0L
            telemetryMonitor?.stopAndRelease()
            return
        }
        val musicActive = audioManager?.isMusicActive == true
        val heldActive = StudioAudioRuntime.evaluateQuietPassageHold(musicActive)
        evaluateTelemetryState(heldActive)
        if (heldActive) {
            mainHandler.postDelayed(activityPollRunnable, ACTIVE_POLL_INTERVAL_MS)
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            mainHandler.postDelayed(activityPollRunnable, LEGACY_IDLE_POLL_INTERVAL_MS)
        }
    }

    private fun registerSystemCallbacks() {
        if (!isScreenReceiverRegistered) {
            val screenFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(
                this,
                screenReceiver,
                screenFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isScreenReceiverRegistered = true
        }

        if (!isSessionReceiverRegistered) {
            val sessionFilter = IntentFilter().apply {
                addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
                addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
            }
            // Third-party media players broadcast open/close audio effect sessions across processes
            ContextCompat.registerReceiver(
                this,
                audioEffectSessionReceiver,
                sessionFilter,
                ContextCompat.RECEIVER_EXPORTED
            )
            isSessionReceiverRegistered = true
        }

        if (!StudioAudioRuntime.isDeviceMonitorActive()) {
            audioManager?.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            isDeviceCallbackRegistered = true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioPlaybackCallback == null) {
            audioManager?.let { am ->
                audioPlaybackCallback = Api26PlaybackCallbackHelper.register(am, mainHandler) { hasActive ->
                    onPlaybackConfigurationsChanged(hasActive)
                }
            }
        }
        registerLiveDolbyAtmosObservers()
    }

    private fun registerLiveDolbyAtmosObservers() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && spatializerStateListener == null) {
            runCatching {
                val sp = audioManager?.spatializer
                if (sp != null) {
                    val listener = object : Spatializer.OnSpatializerStateChangedListener {
                        override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) {
                            dispatchDolbyAtmosRefreshAsync()
                        }

                        override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) {
                            dispatchDolbyAtmosRefreshAsync()
                        }
                    }
                    sp.addOnSpatializerStateChangedListener({ r -> mainHandler.post(r) }, listener)
                    spatializerStateListener = listener
                }
            }
        }
        if (!isDolbyObserverRegistered) {
            val resolver = runCatching { contentResolver }.getOrNull()
            if (resolver != null) {
                for (key in com.example.dsp.HardwareDspController.DOLBY_SYSTEM_SETTING_KEYS) {
                    runCatching {
                        resolver.registerContentObserver(
                            Settings.System.getUriFor(key),
                            false,
                            dolbySettingsObserver
                        )
                    }
                }
                for (key in com.example.dsp.HardwareDspController.DOLBY_GLOBAL_SETTING_KEYS) {
                    runCatching {
                        resolver.registerContentObserver(
                            Settings.Global.getUriFor(key),
                            false,
                            dolbySettingsObserver
                        )
                    }
                }
                isDolbyObserverRegistered = true
            }
        }
    }

    private fun unregisterSystemCallbacks() {
        if (isScreenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            isScreenReceiverRegistered = false
        }
        if (isSessionReceiverRegistered) {
            runCatching { unregisterReceiver(audioEffectSessionReceiver) }
            isSessionReceiverRegistered = false
        }
        if (isDeviceCallbackRegistered) {
            runCatching { audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback) }
            isDeviceCallbackRegistered = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val listener = spatializerStateListener as? Spatializer.OnSpatializerStateChangedListener
            if (listener != null) {
                runCatching { audioManager?.spatializer?.removeOnSpatializerStateChangedListener(listener) }
            }
            spatializerStateListener = null
        }
        if (isDolbyObserverRegistered) {
            runCatching { contentResolver.unregisterContentObserver(dolbySettingsObserver) }
            isDolbyObserverRegistered = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val cb = audioPlaybackCallback
            if (cb != null) {
                runCatching { audioManager?.let { Api26PlaybackCallbackHelper.unregister(it, cb) } }
                audioPlaybackCallback = null
            }
        }
    }

    private fun refreshDetectedAudioOutput() {
        val am = audioManager ?: return
        val outputs = StudioAudioRuntime.queryActiveMediaOutputDevices(am)
        val detected = StudioAudioRuntime.detectPrimaryOutputDetails(outputs, applicationContext)
        StudioAudioRuntime.updateDetectedOutput(detected)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.service_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.service_channel_desc)
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }

    private fun updateNotification(isSleeping: Boolean) {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { mgr.notify(NOTIFICATION_ID, buildNotification(isSleeping)) }
    }

    private fun buildNotification(isSleeping: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, StudioAudioService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val profileName = StudioAudioRuntime.activeProfileSnapshot.profileName
        val sessionTag = StudioAudioRuntime.activeAudioSessionId.value.let { sid ->
            if (sid == 0) "Global Mix" else "Session #$sid"
        }
        val mixerSummary = StudioAudioRuntime.activeMixerNotificationSummary
        val contentText = when {
            StudioAudioRuntime.isMixerPlaybackActive -> {
                getString(R.string.service_notif_mixer_active, mixerSummary ?: "$profileName ($sessionTag)")
            }
            isSleeping -> getString(R.string.service_notif_sleep)
            else -> getString(R.string.service_notif_active, "$profileName ($sessionTag)")
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.service_notif_title))
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentPi)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    companion object {
        private const val TAG = "StudioAudioService"
        private const val CHANNEL_ID = "studio_eq_dsp_channel"
        private const val NOTIFICATION_ID = 4102
        private const val ACTIVE_POLL_INTERVAL_MS = 1000L
        private const val LEGACY_IDLE_POLL_INTERVAL_MS = 2500L
        private const val ORBIT_TICK_INTERVAL_MS = 80L
        private const val BACKGROUND_ORBIT_TICK_INTERVAL_MS = 200L
        const val ACTION_STOP = "com.example.audio.ACTION_STOP_DSP_SERVICE"

        fun start(context: Context): Boolean {
            val intent = Intent(context, StudioAudioService::class.java)
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Throwable) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "Foreground service start blocked on API 31+: ${e.message}")
                } else {
                    Log.w(TAG, "Failed to start StudioAudioService: ${e.message}")
                }
                false
            }
        }

        /**
         * Ensures the `mediaPlayback` Foreground Service is started while the app is in the
         * foreground (WIU) before beginning Dual-Deck `AudioTrack` playback on Android 17 (API 37+).
         */
        fun ensureRunningForForegroundPlayback(context: Context): Boolean {
            if (StudioAudioRuntime.isServiceRunning.value) {
                StudioAudioRuntime.onMixerNotificationRefreshCallback?.invoke()
                return true
            }
            return start(context)
        }

        fun stop(context: Context) {
            val intent = Intent(context, StudioAudioService::class.java)
            runCatching { context.stopService(intent) }
        }

        fun detectPrimaryOutput(
            outputs: Array<AudioDeviceInfo>,
            context: Context? = null
        ): Pair<AudioTarget, String> {
            val detected = StudioAudioRuntime.detectPrimaryOutputDetails(outputs, context)
            return detected.target to detected.deviceName
        }

        internal fun hasConfirmedActiveMediaPlayback(am: AudioManager?): Boolean {
            if (am == null) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val configs = runCatching { Api26PlaybackCallbackHelper.activeConfigs(am) }
                    .getOrNull()
                    .orEmpty()
                return configs.any { cfg ->
                    val usage = cfg.audioAttributes.usage
                    usage == AudioAttributes.USAGE_MEDIA ||
                        usage == AudioAttributes.USAGE_GAME
                }
            }
            return runCatching { am.isMusicActive }.getOrDefault(false)
        }

        internal fun shouldAcceptAudioEffectSessionOpen(
            sourcePackage: String,
            currentTrackPackage: String,
            currentTrackPlaying: Boolean,
            hasActiveMediaPlayback: Boolean,
            activeSessionId: Int = 0,
            boundSessionOwnerPackage: String? = null,
            sessionId: Int = 0,
            boundSessionOpenedAtMs: Long = 0L,
            nowMs: Long = 0L,
            previousOwnerStillPlaying: Boolean = false
        ): Boolean {
            val src = sourcePackage.trim()
            if (src.isEmpty()) return false
            val curPkg = currentTrackPackage.trim()
            if (curPkg.isNotEmpty()) {
                if (src.equals(curPkg, ignoreCase = true)) return true
                if (currentTrackPlaying) return false
            }
            if (!hasActiveMediaPlayback) return false
            val existingOwner = boundSessionOwnerPackage?.trim().orEmpty()
            if (activeSessionId > 0 && existingOwner.isNotEmpty() && !src.equals(existingOwner, ignoreCase = true)) {
                if (previousOwnerStillPlaying) return false
                // Reject attempts to hijack the same active sessionId (or unset/invalid sessionId),
                // while allowing legitimate player switching to a distinct new audio session during active playback.
                if (sessionId <= 0 || sessionId == activeSessionId) return false
                if (boundSessionOpenedAtMs > 0L && nowMs > 0L && nowMs < boundSessionOpenedAtMs) return false
            }
            return true
        }

        internal fun shouldAcceptAudioEffectSessionClose(
            sourcePackage: String,
            sessionId: Int,
            activeSessionId: Int,
            boundSessionOwnerPackage: String?
        ): Boolean {
            val src = sourcePackage.trim()
            if (src.isEmpty() || sessionId <= 0 || activeSessionId != sessionId) return false
            val owner = boundSessionOwnerPackage?.trim()
            if (owner.isNullOrEmpty()) return true
            return src.equals(owner, ignoreCase = true)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private object Api26PlaybackCallbackHelper {
        fun register(
            am: AudioManager,
            handler: Handler,
            onChanged: (Boolean) -> Unit
        ): AudioManager.AudioPlaybackCallback {
            val callback = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                    onChanged(!configs.isNullOrEmpty())
                }
            }
            am.registerAudioPlaybackCallback(callback, handler)
            return callback
        }

        fun activeConfigs(am: AudioManager): List<AudioPlaybackConfiguration> =
            am.activePlaybackConfigurations

        fun unregister(am: AudioManager, callback: Any) {
            am.unregisterAudioPlaybackCallback(callback as AudioManager.AudioPlaybackCallback)
        }
    }
}
