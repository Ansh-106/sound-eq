package com.example.audio

import android.app.Activity
import android.os.Build
import android.os.Bundle
import com.example.MainActivity

/**
 * Zero-UI translucent trampoline Activity (`Theme.Translucent.NoTitleBar`) used exclusively
 * when [StudioEqTileService] is tapped on Android 12–16 (API 31+, including One UI Power Saving)
 * and direct background `startForegroundService()` is blocked with
 * [android.app.ForegroundServiceStartNotAllowedException].
 *
 * Launching this Activity via `TileService.startActivityAndCollapse(...)` grants a transient
 * foreground exemption so [StudioAudioService.start] succeeds immediately, then finishes with
 * zero window transition animation and without flashing the main app UI.
 */
class TileStartTrampolineActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra(MainActivity.EXTRA_START_DSP_FROM_TILE, false) == true) {
            val started = StudioAudioService.start(applicationContext)
            if (started) {
                StudioAudioRuntime.updateServiceRunning(true)
            }
            StudioEqTileService.requestTileUpdate(applicationContext)
        }
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
