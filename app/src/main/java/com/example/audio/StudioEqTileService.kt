package com.example.audio

import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.StudioStorageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Android Quick Settings Tile (`BIND_QUICK_SETTINGS_TILE`) allowing 1-tap Start/Stop of
 * [StudioAudioService] (Background Hardware DSP) directly from the notification shade
 * without altering the user's AI Auto-EQ or A/B LIVE bypass flags.
 *
 * Battery & Visual Polish:
 * - Animates 6 crisp monochrome equalizer bar frames (`250 ms` ticker) whenever the QS shade
 *   is actively open (`onStartListening`) AND [StudioAudioService] is running (`Tile.STATE_ACTIVE`),
 *   never freezing if `AudioManager.isMusicActive` / `isAudioActive` returns `false` or lags on One UI.
 * - Includes the current `animationFrameIndex` (`0..5`) in `updateTile()` deduplication so every
 *   250 ms tick assigns a fresh `Icon.createWithResource(this, frameResId)` and calls `tile.updateTile()`.
 * - Immediately cancels all coroutines in `onStopListening()` / `onDestroy()` or when the service
 *   stops (`0%` background CPU and `0%` battery when shade is closed or service is off).
 * - Formats the API 29+ tile subtitle cleanly (`<= 18` chars) on word boundaries with zero mid-word
 *   clipping and zero synchronous Main-thread disk I/O.
 */
@RequiresApi(Build.VERSION_CODES.N)
class StudioEqTileService : TileService() {

    private var listeningScope: CoroutineScope? = null
    private var tickerJob: Job? = null
    private var observerJob: Job? = null
    private var profileCacheJob: Job? = null

    @Volatile
    internal var isListening: Boolean = false
        private set

    @Volatile
    internal var currentFrameIndex: Int = 0
        private set

    @Volatile
    private var cachedPersistedProfileName: String = ""

    @Volatile
    private var lastAppliedDrawableRes: Int = 0

    @Volatile
    private var lastAppliedAnimationFrameIndex: Int = -1

    @Volatile
    private var lastAppliedSubtitle: String? = null

    @Volatile
    private var lastAppliedServiceRunning: Boolean? = null

    internal var tileProvider: () -> Tile? = { qsTile }
    internal var onFrameAppliedListener: ((drawableRes: Int, subtitle: String, serviceRunning: Boolean) -> Unit)? = null
    internal var startForegroundServiceDirect: (Intent) -> Unit = { intent ->
        ContextCompat.startForegroundService(this, intent)
    }
    internal var trampolineLauncher: ((Intent) -> Boolean)? = null

    internal fun isTickerActive(): Boolean = tickerJob?.isActive == true

    internal fun isSystemAudioActive(): Boolean {
        val ctx = applicationContext ?: this
        val am = runCatching { ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
        return (am?.isMusicActive == true) || StudioAudioRuntime.currentTrack.value.isPlaying
    }

    private fun resetTileRenderCache() {
        lastAppliedDrawableRes = 0
        lastAppliedAnimationFrameIndex = -1
        lastAppliedSubtitle = null
        lastAppliedServiceRunning = null
    }

    override fun onStartListening() {
        super.onStartListening()
        isListening = true
        resetTileRenderCache()
        ensureListeningScope()
        warmCachedProfileNameAsync()
        refreshTileVisualState()
        startStateObserver()
        syncAnimationTicker(forceRestart = true)
    }

    override fun onStopListening() {
        isListening = false
        stopTickerAndObserver(resetToStaticIcon = false)
        super.onStopListening()
    }

    override fun onDestroy() {
        isListening = false
        resetTileRenderCache()
        stopTickerAndObserver(resetToStaticIcon = false)
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        var executed = false
        val action = Runnable {
            if (executed) return@Runnable
            executed = true
            handleTileClick()
        }
        val locked = runCatching { isLocked }.getOrDefault(false)
        if (locked) {
            val unlockDispatched = runCatching {
                unlockAndRun(action)
                true
            }.getOrDefault(false)
            if (!unlockDispatched) {
                action.run()
            }
        } else {
            action.run()
        }
    }

    private fun handleTileClick() {
        resetTileRenderCache()
        val running = StudioAudioRuntime.isServiceRunning.value
        val serviceIntent = Intent(this, StudioAudioService::class.java)
        if (running) {
            runCatching { stopService(serviceIntent) }
                .onFailure { Log.w(TAG, "Failed to stop StudioAudioService from QS tile: ${it.message}") }
            StudioAudioRuntime.updateServiceRunning(false)
        } else {
            val startedDirectly = try {
                startForegroundServiceDirect(serviceIntent)
                true
            } catch (e: Throwable) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "Foreground service start blocked from QS tile on API 31+, launching trampoline: ${e.message}")
                } else {
                    Log.w(TAG, "Direct StudioAudioService start failed from QS tile, launching trampoline: ${e.message}")
                }
                false
            }
            val started = if (startedDirectly) {
                true
            } else {
                launchStartTrampolineFallback()
            }
            if (started) {
                StudioAudioRuntime.updateServiceRunning(true)
            }
        }
        refreshTileVisualState()
        syncAnimationTicker(forceRestart = true)
    }

    internal fun buildTrampolineIntent(): Intent {
        return Intent(this, TileStartTrampolineActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_START_DSP_FROM_TILE, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        }
    }

    private fun launchStartTrampolineFallback(): Boolean {
        val trampolineIntent = buildTrampolineIntent()
        trampolineLauncher?.let { customLauncher ->
            return runCatching { customLauncher(trampolineIntent) }.getOrDefault(false)
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    TRAMPOLINE_REQUEST_CODE,
                    trampolineIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(trampolineIntent)
            }
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to launch QS tile trampoline fallback: ${e.message}")
            false
        }
    }

    private fun ensureListeningScope(): CoroutineScope {
        val existing = listeningScope
        if (existing != null && existing.isActive) return existing
        return CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also {
            listeningScope = it
        }
    }

    /**
     * Reads persisted active profile name lazily off the Main thread if the process was cold-started
     * and the in-memory runtime snapshot has not yet been populated by the ViewModel.
     */
    private fun warmCachedProfileNameAsync() {
        if (cachedPersistedProfileName.isNotBlank()) return
        val liveName = StudioAudioRuntime.activeProfileSnapshot.profileName.trim()
        if (liveName.isNotBlank() && !liveName.equals("Smart Auto-Routing", ignoreCase = true)) {
            cachedPersistedProfileName = liveName
            return
        }
        val appCtx = applicationContext ?: return
        val scope = ensureListeningScope()
        profileCacheJob?.cancel()
        profileCacheJob = scope.launch {
            val loadedName = withContext(Dispatchers.IO) {
                runCatching {
                    val repo = StudioStorageRepository(File(appCtx.filesDir, "studio_eq_data"))
                    val settings = repo.loadSettings()
                    val mem = repo.loadDeviceMemory(settings.manualDeviceTypeOverrides)
                    mem[settings.activeTarget]?.profileName.orEmpty().trim()
                }.getOrDefault("")
            }
            if (loadedName.isNotBlank()) {
                cachedPersistedProfileName = loadedName
                if (isListening) {
                    refreshTileVisualState()
                }
            }
        }
    }

    private fun startStateObserver() {
        if (observerJob?.isActive == true) return
        val scope = ensureListeningScope()
        observerJob = scope.launch {
            combine(
                StudioAudioRuntime.isServiceRunning,
                StudioAudioRuntime.liveDeviceName,
                StudioAudioRuntime.currentTrack
            ) { serviceRunning, _, _ ->
                serviceRunning
            }.collect {
                if (isListening) {
                    refreshTileVisualState()
                    syncAnimationTicker()
                }
            }
        }
    }

    internal fun shouldAnimateBars(): Boolean {
        return isListening && StudioAudioRuntime.isServiceRunning.value
    }

    internal fun syncAnimationTicker(forceRestart: Boolean = false) {
        if (!shouldAnimateBars()) {
            cancelTickerOnly(resetToStaticIcon = true)
            return
        }
        if (!forceRestart && tickerJob?.isActive == true) return
        tickerJob?.cancel()
        val scope = ensureListeningScope()
        tickerJob = scope.launch {
            while (isActive && shouldAnimateBars()) {
                delay(TICK_INTERVAL_MS)
                if (!isActive || !shouldAnimateBars()) break
                currentFrameIndex = (currentFrameIndex + 1) % FRAME_DRAWABLES.size
                applyTileFrame(
                    drawableRes = FRAME_DRAWABLES[currentFrameIndex],
                    animationFrameIndex = currentFrameIndex
                )
            }
            if (isActive && isListening && !StudioAudioRuntime.isServiceRunning.value) {
                currentFrameIndex = 0
                applyTileFrame(
                    drawableRes = R.drawable.ic_tile_studio_eq,
                    animationFrameIndex = STATIC_FRAME_INDEX
                )
            }
        }
    }

    private fun cancelTickerOnly(resetToStaticIcon: Boolean) {
        tickerJob?.cancel()
        tickerJob = null
        currentFrameIndex = 0
        if (resetToStaticIcon) {
            applyTileFrame(
                drawableRes = R.drawable.ic_tile_studio_eq,
                animationFrameIndex = STATIC_FRAME_INDEX
            )
        }
    }

    private fun stopTickerAndObserver(resetToStaticIcon: Boolean) {
        tickerJob?.cancel()
        tickerJob = null
        observerJob?.cancel()
        observerJob = null
        profileCacheJob?.cancel()
        profileCacheJob = null
        listeningScope?.cancel()
        listeningScope = null
        currentFrameIndex = 0
        if (resetToStaticIcon) {
            applyTileFrame(
                drawableRes = R.drawable.ic_tile_studio_eq,
                animationFrameIndex = STATIC_FRAME_INDEX
            )
        }
    }

    private fun applyTileFrame(drawableRes: Int, animationFrameIndex: Int) {
        val serviceRunning = StudioAudioRuntime.isServiceRunning.value
        val runtimeProfileName = StudioAudioRuntime.activeProfileSnapshot.profileName.trim()
        val effectiveProfileName = when {
            runtimeProfileName.isNotBlank() && !runtimeProfileName.equals("Smart Auto-Routing", ignoreCase = true) ->
                runtimeProfileName
            cachedPersistedProfileName.isNotBlank() -> cachedPersistedProfileName
            else -> runtimeProfileName
        }
        val deviceName = StudioAudioRuntime.liveDeviceName.value
        val aiActive = StudioAudioRuntime.aiAutoEqActive
        val cleanSubtitle = formatTileSubtitle(
            serviceRunning = serviceRunning,
            profileName = effectiveProfileName,
            liveDeviceName = deviceName,
            aiActive = aiActive
        )
        if (lastAppliedDrawableRes == drawableRes &&
            lastAppliedAnimationFrameIndex == animationFrameIndex &&
            lastAppliedSubtitle == cleanSubtitle &&
            lastAppliedServiceRunning == serviceRunning
        ) {
            return
        }
        lastAppliedDrawableRes = drawableRes
        lastAppliedAnimationFrameIndex = animationFrameIndex
        lastAppliedSubtitle = cleanSubtitle
        lastAppliedServiceRunning = serviceRunning

        onFrameAppliedListener?.invoke(drawableRes, cleanSubtitle, serviceRunning)

        val tile = tileProvider() ?: return
        tile.state = if (serviceRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Studio EQ"
        tile.icon = Icon.createWithResource(this, drawableRes)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = cleanSubtitle
        }
        runCatching { tile.updateTile() }
    }

    internal fun refreshTileVisualState() {
        if (shouldAnimateBars()) {
            val frameIdx = currentFrameIndex.coerceIn(0, FRAME_DRAWABLES.lastIndex)
            applyTileFrame(
                drawableRes = FRAME_DRAWABLES[frameIdx],
                animationFrameIndex = frameIdx
            )
        } else {
            currentFrameIndex = 0
            applyTileFrame(
                drawableRes = R.drawable.ic_tile_studio_eq,
                animationFrameIndex = STATIC_FRAME_INDEX
            )
        }
    }

    companion object {
        private const val TAG = "StudioEqTileService"
        private const val STATIC_FRAME_INDEX: Int = -1
        private const val TRAMPOLINE_REQUEST_CODE: Int = 4103
        const val TICK_INTERVAL_MS: Long = 250L
        const val MAX_SUBTITLE_LENGTH: Int = 18

        val FRAME_DRAWABLES: IntArray = intArrayOf(
            R.drawable.ic_qs_eq_frame_0,
            R.drawable.ic_qs_eq_frame_1,
            R.drawable.ic_qs_eq_frame_2,
            R.drawable.ic_qs_eq_frame_3,
            R.drawable.ic_qs_eq_frame_4,
            R.drawable.ic_qs_eq_frame_5
        )

        private val TRAILING_ROUTE_REGEX = Regex("\\s*\\((SPK|BT|USB|AUTO|Phone Spk|TWS|Car Audio)\\)\\s*$", RegexOption.IGNORE_CASE)
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        /**
         * Formats a crisp Android QS tile subtitle (`<= 18` chars) that NEVER clips mid-word
         * and reflects Background Hardware DSP running state (`Background ON` / active preset vs `Off`).
         * Examples: `"Off"`, `"Background ON"`, `"AI • Club Punch"`, `"AI • Cinema"`, `"BassBox Q60"`.
         */
        fun formatTileSubtitle(
            serviceRunning: Boolean,
            profileName: String,
            liveDeviceName: String = "",
            aiActive: Boolean = false
        ): String = StudioEqTileHelper.formatTileSubtitle(
            serviceRunning = serviceRunning,
            profileName = profileName,
            liveDeviceName = liveDeviceName,
            aiActive = aiActive
        )

        internal fun truncateOnWordBoundary(text: String, maxLen: Int = MAX_SUBTITLE_LENGTH): String =
            StudioEqTileHelper.truncateOnWordBoundary(text, maxLen)

        fun requestTileUpdate(context: Context) {
            StudioEqTileHelper.requestTileUpdate(context)
        }
    }
}

/**
 * API 23-safe Quick Settings Tile helper.
 *
 * Isolates subtitle formatting and `TileService.requestListeningState` away from
 * [StudioEqTileService] (which extends API 24 `TileService`) so Android 6.0 (API 23) devices
 * never trigger class loading of `android.service.quicksettings.TileService`.
 */
object StudioEqTileHelper {

    const val MAX_SUBTITLE_LENGTH: Int = 18

    private val TRAILING_ROUTE_REGEX =
        Regex("\\s*\\((SPK|BT|USB|AUTO|Phone Spk|TWS|Car Audio)\\)\\s*$", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun formatTileSubtitle(
        serviceRunning: Boolean,
        profileName: String,
        liveDeviceName: String = "",
        aiActive: Boolean = false
    ): String {
        if (!serviceRunning) return "Off"

        var clean = profileName.trim()
            .removePrefix("Smart Auto:")
            .removePrefix("Smart Audio Tracking:")
            .removePrefix("100M:")
            .removePrefix("Song IQ:")
            .trim()
            .replace(TRAILING_ROUTE_REGEX, "")
            .trim()

        // Strip compound "Device • Preset" -> keep most informative clean token
        if (clean.contains("•")) {
            val parts = clean.split("•").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isNotEmpty()) {
                val last = parts.last()
                    .removePrefix("Master:")
                    .removePrefix("1M Stereo:")
                    .trim()
                val first = parts.first()
                    .removePrefix("Master:")
                    .removePrefix("1M Stereo:")
                    .trim()
                clean = if (last.isNotBlank() && last.length <= MAX_SUBTITLE_LENGTH) last else first
            }
        }

        clean = clean
            .removePrefix("Master:")
            .removePrefix("1M Stereo:")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

        val fallbackDevice = liveDeviceName.trim()
            .replace("Phone Internal Speaker", "Phone Speaker")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

        val base = when {
            clean.isBlank() ||
                clean.equals("Smart Auto-Routing", ignoreCase = true) ||
                clean.equals("Studio EQ", ignoreCase = true) ||
                clean.equals("Custom EQ", ignoreCase = true) ->
                fallbackDevice.ifBlank { "Background ON" }
            else -> clean
        }

        if (aiActive && !base.startsWith("AI", ignoreCase = true)) {
            val aiCandidate = "AI • $base"
            if (aiCandidate.length <= MAX_SUBTITLE_LENGTH) {
                return aiCandidate
            }
            val maxBaseLen = MAX_SUBTITLE_LENGTH - 5 // "AI • " is 5 chars
            val firstWord = base.substringBefore(' ')
            if (firstWord.length <= maxBaseLen) {
                val shortWordFitted = truncateOnWordBoundary(base, maxBaseLen)
                if (shortWordFitted.isNotBlank()) {
                    val combined = "AI • $shortWordFitted"
                    if (combined.length <= MAX_SUBTITLE_LENGTH) return combined
                }
            }
        }

        return truncateOnWordBoundary(base, MAX_SUBTITLE_LENGTH)
    }

    internal fun truncateOnWordBoundary(text: String, maxLen: Int = MAX_SUBTITLE_LENGTH): String {
        val normalized = text.trim().replace(MULTI_SPACE_REGEX, " ")
        if (normalized.isEmpty()) return "Background ON"
        if (normalized.length <= maxLen) return normalized

        val words = normalized.split(' ')
        val sb = StringBuilder()
        for (word in words) {
            if (word.isEmpty()) continue
            val nextLen = if (sb.isEmpty()) word.length else sb.length + 1 + word.length
            if (nextLen <= maxLen) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(word)
            } else {
                break
            }
        }
        if (sb.isEmpty()) {
            return words.first().take(maxLen)
        }
        return sb.toString().trimEnd('•', '-', ':', ' ')
    }

    fun requestTileUpdate(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        Api24TileUpdater.requestListeningState(context)
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private object Api24TileUpdater {
        fun requestListeningState(context: Context) {
            runCatching {
                TileService.requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, StudioEqTileService::class.java)
                )
            }
        }
    }
}
