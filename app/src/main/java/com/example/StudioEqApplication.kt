package com.example

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import com.example.audio.StudioAudioRuntime
import com.example.data.YouTubeAudioSearchClient

/**
 * Low-RAM (4 GB phone) aware Application class implementing [ComponentCallbacks2.onTrimMemory]
 * to drop non-essential UI buffers immediately when backgrounded or under memory pressure.
 */
class StudioEqApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        val am = getSystemService(ActivityManager::class.java)
        val isLowRam = am?.isLowRamDevice ?: false
        StudioAudioRuntime.updateLowRamDevice(isLowRam)
        StudioAudioRuntime.registerRealTimeDeviceMonitor(this)
        runCatching { YouTubeAudioSearchClient.ensureInitialized() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            StudioAudioRuntime.onMemoryPressure(level)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        StudioAudioRuntime.onMemoryPressure(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
    }
}
