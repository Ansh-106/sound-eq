package com.example.audio

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import com.example.model.MediaTrackInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight Android MediaSession track metadata listener for Song IQ.
 * Reads active media title/artist/playback state from Spotify, YouTube Music, Samsung Music, etc.
 * without polling or wake locks (event-driven via [MediaSessionManager]).
 */
class MediaSessionTrackListener : NotificationListenerService() {

    private var mediaSessionManager: MediaSessionManager? = null
    private val controllersLock = Any()
    private val trackedControllers =
        ConcurrentHashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        syncControllers(controllers.orEmpty())
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            val mgr = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            mediaSessionManager = mgr
            val component = ComponentName(this, MediaSessionTrackListener::class.java)
            mgr.addOnActiveSessionsChangedListener(sessionsListener, component)
            syncControllers(mgr.getActiveSessions(component))
        } catch (t: Throwable) {
            Log.w(TAG, "MediaSession listener attach failed: ${t.message}")
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        cleanupControllers()
        runCatching {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        }
        mediaSessionManager = null
    }

    override fun onDestroy() {
        cleanupControllers()
        runCatching {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        }
        super.onDestroy()
    }

    private fun syncControllers(controllers: List<MediaController>) {
        synchronized(controllersLock) {
            val activeTokens = HashSet<MediaSession.Token>(controllers.size)
            for (controller in controllers) {
                activeTokens.add(controller.sessionToken)
            }
            // Unregister ONLY sessions that are no longer active (avoids full callback churn & flicker)
            val staleTokens = trackedControllers.keys.filter { it !in activeTokens }
            for (stale in staleTokens) {
                trackedControllers.remove(stale)?.let { (oldController, oldCb) ->
                    runCatching { oldController.unregisterCallback(oldCb) }
                }
            }
            // Register ONLY newly appearing sessions
            for (controller in controllers) {
                val token = controller.sessionToken
                if (trackedControllers.containsKey(token)) continue
                val cb = object : MediaController.Callback() {
                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        if (shouldPublishFrom(controller, controller.playbackState)) {
                            publishFromController(controller, metadata, controller.playbackState)
                        }
                    }

                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        if (shouldPublishFrom(controller, state)) {
                            publishFromController(controller, controller.metadata, state)
                        } else {
                            // If this session paused/stopped while another session is actively playing,
                            // keep the active playing session published.
                            findOtherPlayingController(token)?.let { active ->
                                publishFromController(active, active.metadata, active.playbackState)
                            }
                        }
                    }
                }
                runCatching {
                    controller.registerCallback(cb)
                    trackedControllers[token] = controller to cb
                }
            }
            // Immediately publish the best active/playing controller
            val preferred = controllers.firstOrNull { isControllerPlaying(it) }
                ?: controllers.firstOrNull()
            if (preferred != null) {
                publishFromController(preferred, preferred.metadata, preferred.playbackState)
            }
        }
    }

    private fun isControllerPlaying(
        controller: MediaController,
        stateOverride: PlaybackState? = null
    ): Boolean {
        val state = stateOverride ?: runCatching { controller.playbackState }.getOrNull()
        return state?.state == PlaybackState.STATE_PLAYING
    }

    private fun findOtherPlayingController(excludeToken: MediaSession.Token): MediaController? {
        for ((token, pair) in trackedControllers) {
            if (token != excludeToken && isControllerPlaying(pair.first)) {
                return pair.first
            }
        }
        return null
    }

    private fun shouldPublishFrom(
        controller: MediaController,
        playbackState: PlaybackState?
    ): Boolean {
        if (isControllerPlaying(controller, playbackState)) return true
        return findOtherPlayingController(controller.sessionToken) == null
    }

    private fun publishFromController(
        controller: MediaController,
        metadata: MediaMetadata?,
        playbackState: PlaybackState?
    ) {
        val title = (metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))?.trim().orEmpty()
        val artist = (metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_AUTHOR))?.trim().orEmpty()
        val genre = metadata?.getString(MediaMetadata.METADATA_KEY_GENRE)?.trim().orEmpty()
        val album = (metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION))?.trim().orEmpty()
        val playing = playbackState?.state == PlaybackState.STATE_PLAYING

        val pkg = controller.packageName?.trim().orEmpty()
        if (title.isNotEmpty() || artist.isNotEmpty() || genre.isNotEmpty() || (playing && pkg.isNotEmpty())) {
            StudioAudioRuntime.updateTrack(
                MediaTrackInfo(
                    title = title,
                    artist = artist,
                    packageName = pkg,
                    isPlaying = playing,
                    genre = genre,
                    album = album
                )
            )
        }
    }

    private fun cleanupControllers() {
        synchronized(controllersLock) {
            cleanupControllersLocked()
        }
    }

    private fun cleanupControllersLocked() {
        val snapshot = trackedControllers.values.toList()
        trackedControllers.clear()
        for ((controller, cb) in snapshot) {
            runCatching { controller.unregisterCallback(cb) }
        }
    }

    companion object {
        private const val TAG = "MediaSessionTrack"

        fun isEnabled(context: Context): Boolean {
            val enabledListeners = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val expected = ComponentName(context, MediaSessionTrackListener::class.java).flattenToString()
            val shortExpected = ComponentName(context, MediaSessionTrackListener::class.java).flattenToShortString()
            return enabledListeners.contains(expected) || enabledListeners.contains(shortExpected)
        }
    }
}
