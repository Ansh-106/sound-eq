package com.example.audio

import android.content.Context

/**
 * Lightweight standalone compatibility stub retained for Song IQ diagnostics and tests.
 *
 * `BIND_NOTIFICATION_LISTENER_SERVICE` is intentionally not declared so APK installs remain
 * 1-tap Play Protect friendly; Song IQ uses real-time Visualizer FFT + BPM telemetry directly.
 */
class MediaSessionTrackListener {

    companion object {
        @Suppress("UNUSED_PARAMETER")
        fun isEnabled(context: Context): Boolean = false
    }
}
