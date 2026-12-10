package com.example.viewmodel

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioAudioService
import com.example.audio.StudioEqPipeline
import com.example.data.YouTubeAudioSearchClient
import com.example.data.YouTubeAudioTrack
import com.example.dsp.SongMixerBetaEngine
import com.example.model.CrossfaderCurve
import com.example.model.DeckControlMode
import com.example.model.HybridMixerMode
import com.example.model.LiveDjFxState
import com.example.model.LiveStemFocus
import com.example.model.MediaTrackInfo
import com.example.model.MixerDeckId
import com.example.model.SongMixerBetaState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * ViewModel for the Hybrid "Song Mixer (Beta)" console:
 * - **Mode 1 (`LIVE_FX`):** Non-destructive Live DJ FX routed through [StudioAudioRuntime]
 *   and `DynamicsProcessing` for Spotify, YouTube, YouTube Music, or any playing app.
 * - **Mode 2 (`DUAL_DECK`):** Parallel 2-deck PCM mixer ([SongMixerBetaEngine]) supporting both
 *   local `OpenDocument` files and YouTube Audio search/streaming via `NewPipeExtractor`, with platter touch hooks.
 */
class SongMixerBetaViewModel(application: Application) : AndroidViewModel(application) {

    private val engine = SongMixerBetaEngine(
        cacheDir = File(application.cacheDir, "song_mixer_beta"),
        onAudioSessionChanged = { sessionId ->
            StudioAudioRuntime.bindAudioSession(sessionId)
        }
    )

    @Volatile private var hybridMode: HybridMixerMode = HybridMixerMode.DUAL_DECK
    @Volatile private var youtubeQuery: String = ""
    @Volatile private var youtubeResults: List<YouTubeAudioTrack> = emptyList()
    @Volatile private var isSearchingYouTube: Boolean = false
    @Volatile private var resolvingYouTubeTrackId: String? = null
    @Volatile private var youtubeError: String? = null
    @Volatile private var isOffline: Boolean = false

    private val _state = MutableStateFlow(buildMergedState())
    val state: StateFlow<SongMixerBetaState> = _state.asStateFlow()

    private var uiTickerJob: Job? = null
    private var youtubeSearchJob: Job? = null
    private var youtubeLoadJob: Job? = null

    private val audioManager: AudioManager? =
        application.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var activeFocusRequest: Any? = null
    @Volatile private var hasAudioFocus: Boolean = false
    @Volatile private var resumeDeckAOnFocusGain: Boolean = false
    @Volatile private var resumeDeckBOnFocusGain: Boolean = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                engine.setDuckGain(0.25f)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                val snap = engine.snapshotState()
                resumeDeckAOnFocusGain = snap.deckA.isPlaying
                resumeDeckBOnFocusGain = snap.deckB.isPlaying
                engine.pauseAllDecks()
                // Keep mediaPlayback FGS active during short transient interruptions per Android 17 guidelines
                StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
                syncSnapshot()
                updateTickerState()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                engine.setDuckGain(1.0f)
                val shouldResumeA = resumeDeckAOnFocusGain
                val shouldResumeB = resumeDeckBOnFocusGain
                resumeDeckAOnFocusGain = false
                resumeDeckBOnFocusGain = false
                if ((shouldResumeA || shouldResumeB) &&
                    (StudioAudioRuntime.isUiForeground.value || StudioAudioRuntime.isServiceRunning.value)
                ) {
                    if (shouldResumeA && !engine.snapshotState().deckA.isPlaying) {
                        engine.togglePlayPause(MixerDeckId.DECK_A)
                    }
                    if (shouldResumeB && !engine.snapshotState().deckB.isPlaying) {
                        engine.togglePlayPause(MixerDeckId.DECK_B)
                    }
                    StudioAudioRuntime.updateMixerPlaybackState(
                        playing = engine.hasAnyDeckPlaying(),
                        summary = buildPlaybackNotificationSummary()
                    )
                    syncSnapshot()
                    updateTickerState()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeDeckAOnFocusGain = false
                resumeDeckBOnFocusGain = false
                engine.setDuckGain(1.0f)
                engine.pauseAllDecks()
                abandonAudioFocus()
                StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
                syncSnapshot()
                updateTickerState()
            }
        }
    }

    init {
        StudioAudioRuntime.onMixerMemoryTrimCallback = { level ->
            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                val uiForeground = StudioAudioRuntime.isUiForeground.value
                engine.onMemoryPressure(isPlayingAllowed = uiForeground)
                if (!uiForeground) {
                    deleteDeckYouTubeCacheFiles(deck = null)
                }
                syncSnapshot()
            }
        }
        StudioAudioRuntime.onBecomingNoisyCallback = {
            if (engine.hasAnyDeckPlaying()) {
                resumeDeckAOnFocusGain = false
                resumeDeckBOnFocusGain = false
                engine.pauseAllDecks()
                abandonAudioFocus()
                StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
                engine.setStatusMessage("Paused — audio output disconnected")
                syncSnapshot()
                updateTickerState()
            }
        }
        StudioAudioRuntime.onServiceStopRequestedCallback = {
            if (engine.hasAnyDeckPlaying() || hasAudioFocus) {
                resumeDeckAOnFocusGain = false
                resumeDeckBOnFocusGain = false
                engine.pauseAllDecks()
                abandonAudioFocus()
                StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
                syncSnapshot()
                updateTickerState()
            }
        }
    }

    // --- Hybrid Mode & Mode 1: Live DJ FX (Spotify / YouTube / Any Playing App) ---

    fun setHybridMode(mode: HybridMixerMode) {
        if (hybridMode == mode) return
        hybridMode = mode
        syncSnapshot()
    }

    fun setLiveFilterSweep(position: Float) {
        val safe = if (position.isFinite()) position.coerceIn(-1f, 1f) else 0f
        updateLiveFx { it.copy(filterSweep = safe) }
    }

    fun resetLiveFilterSweep() {
        updateLiveFx { it.copy(filterSweep = 0f) }
    }

    fun toggleLiveKillLow() {
        updateLiveFx { it.copy(killLowLatched = !it.killLowLatched) }
    }

    fun toggleLiveKillMid() {
        updateLiveFx { it.copy(killMidLatched = !it.killMidLatched) }
    }

    fun toggleLiveKillHigh() {
        updateLiveFx { it.copy(killHighLatched = !it.killHighLatched) }
    }

    fun setLiveMomentaryKillLow(active: Boolean) {
        updateLiveFx { it.copy(killLowMomentary = active) }
    }

    fun setLiveMomentaryKillMid(active: Boolean) {
        updateLiveFx { it.copy(killMidMomentary = active) }
    }

    fun setLiveMomentaryKillHigh(active: Boolean) {
        updateLiveFx { it.copy(killHighMomentary = active) }
    }

    fun selectLiveStemFocus(focus: LiveStemFocus) {
        updateLiveFx { current ->
            val next = if (current.stemFocus == focus && focus != LiveStemFocus.FULL) {
                LiveStemFocus.FULL
            } else {
                focus
            }
            current.copy(stemFocus = next)
        }
    }

    fun resetLiveDjFx() {
        StudioAudioRuntime.resetLiveDjFx()
        engine.setStatusMessage("Live DJ FX reset to neutral (0.0 dB)")
        syncSnapshot()
    }

    private fun updateLiveFx(transform: (LiveDjFxState) -> LiveDjFxState) {
        val next = transform(StudioAudioRuntime.liveDjFxState.value)
        StudioAudioRuntime.updateLiveDjFx(next)
        syncSnapshot()
    }

    // --- YouTube Audio Search & Direct Audio Stream Loading (NewPipeExtractor) ---

    fun updateYouTubeQuery(query: String) {
        youtubeQuery = query.take(120)
        syncSnapshot()
    }

    fun searchYouTube(query: String = youtubeQuery) {
        val trimmed = query.trim().take(120)
        youtubeQuery = trimmed
        youtubeSearchJob?.cancel()
        if (trimmed.isEmpty()) {
            youtubeResults = emptyList()
            youtubeError = null
            isSearchingYouTube = false
            syncSnapshot()
            return
        }

        val app = getApplication<Application>()
        if (!YouTubeAudioSearchClient.isNetworkAvailable(app)) {
            isOffline = true
            isSearchingYouTube = false
            youtubeError = "Offline — Local Dual-Deck & Live DJ FX remain ready"
            syncSnapshot()
            return
        }

        isOffline = false
        isSearchingYouTube = true
        youtubeError = null
        syncSnapshot()

        youtubeSearchJob = viewModelScope.launch {
            val result = YouTubeAudioSearchClient.searchSongs(trimmed)
            isSearchingYouTube = false
            result.onSuccess { tracks ->
                youtubeResults = tracks
                youtubeError = if (tracks.isEmpty()) "No YouTube audio tracks found for \"$trimmed\"" else null
                isOffline = false
            }.onFailure { err ->
                isOffline = !YouTubeAudioSearchClient.isNetworkAvailable(app)
                youtubeError = if (isOffline) {
                    "Offline — Local Dual-Deck & Live DJ FX remain ready"
                } else {
                    "YouTube search failed (${err.message?.take(64) ?: "unreachable"}) — Local Dual-Deck & Live FX work offline"
                }
            }
            syncSnapshot()
        }
    }

    fun clearYouTubeSearch() {
        youtubeSearchJob?.cancel()
        youtubeQuery = ""
        youtubeResults = emptyList()
        isSearchingYouTube = false
        youtubeError = null
        syncSnapshot()
    }

    fun loadYouTubeTrack(
        deck: MixerDeckId,
        track: YouTubeAudioTrack,
        onLoaded: () -> Unit = {}
    ) {
        val app = getApplication<Application>()
        if (!YouTubeAudioSearchClient.isNetworkAvailable(app)) {
            isOffline = true
            youtubeError = "Offline — connect to load YouTube audio or pick a local file"
            engine.setStatusMessage("Offline: cannot load \"${track.title}\"")
            syncSnapshot()
            return
        }
        youtubeLoadJob?.cancel()
        isOffline = false
        youtubeError = null
        resolvingYouTubeTrackId = track.id
        engine.markDeckLoading(deck, true)
        engine.setStatusMessage("Extracting YouTube audio for \"${track.title}\"...")
        syncSnapshot()

        youtubeLoadJob = viewModelScope.launch {
            var downloadedFile: File? = null
            var finished = false
            try {
                val resolvedResult = YouTubeAudioSearchClient.resolveAudioStream(track.videoUrl)
                val resolvedAudio = resolvedResult.getOrNull()
                if (resolvedAudio == null) {
                    val reason = resolvedResult.exceptionOrNull()?.message?.take(80) ?: "stream extraction failed"
                    youtubeError = "Could not extract audio for \"${track.title}\": $reason"
                    engine.setStatusMessage("YouTube extraction failed: $reason")
                    return@launch
                }

                engine.setStatusMessage("Downloading \"${track.title}\" onto ${deck.label}...")
                syncSnapshot()

                val safeExt = if (resolvedAudio.extension == "webm") "webm" else "m4a"
                val cacheTarget = withContext(Dispatchers.IO) {
                    deleteDeckYouTubeCacheFiles(deck)
                    File(app.cacheDir, "mixer_${deck.name.lowercase()}.$safeExt")
                }

                val downloadResult = YouTubeAudioSearchClient.downloadAudioToCacheFile(
                    resolved = resolvedAudio,
                    targetFile = cacheTarget
                )
                downloadedFile = downloadResult.getOrNull()
                if (downloadedFile == null) {
                    val reason = downloadResult.exceptionOrNull()?.message?.take(80) ?: "download failed"
                    youtubeError = "Could not download audio for \"${track.title}\": $reason"
                    engine.setStatusMessage("YouTube audio download failed: $reason")
                    return@launch
                }

                engine.setStatusMessage("Decoding \"${track.title}\" onto ${deck.label}...")
                syncSnapshot()

                val label = if (track.artist.isNotBlank()) "${track.title} — ${track.artist}" else track.title
                val localAudioFile = downloadedFile
                val decoded = withContext(Dispatchers.IO) {
                    try {
                        engine.loadTrackFromLocalFile(
                            context = app,
                            deck = deck,
                            file = localAudioFile,
                            displayTitle = label,
                            knownBpm = null,
                            onlineSource = true
                        )
                    } finally {
                        runCatching { localAudioFile.delete() }
                    }
                }
                downloadedFile = null
                finished = true
                if (decoded) {
                    youtubeError = null
                    publishDeckTrackMetadataForAi(
                        title = track.title,
                        artist = track.artist,
                        isPlaying = engine.hasAnyDeckPlaying()
                    )
                    syncSnapshot()
                    onLoaded()
                } else {
                    youtubeError = engine.snapshotState().statusMessage
                        ?: "Could not decode YouTube audio stream for \"${track.title}\""
                    syncSnapshot()
                }
            } finally {
                // Once decoded into the deck's mmap PCM file (or on failure/cancellation),
                // remove the temporary compressed .m4a/.webm download so cache stays bounded.
                if (downloadedFile != null) {
                    runCatching { downloadedFile.delete() }
                }
                if (resolvingYouTubeTrackId == track.id) {
                    resolvingYouTubeTrackId = null
                }
                if (!finished) {
                    engine.markDeckLoading(deck, false)
                    syncSnapshot()
                }
            }
        }
    }

    // --- Mode 2: Dual-Deck Parallel PCM Mixer & Platter Hooks ---

    fun loadTrackFromUri(deck: MixerDeckId, uri: Uri) {
        val app = getApplication<Application>()
        engine.markDeckLoading(deck, true)
        syncSnapshot()
        viewModelScope.launch {
            val displayName = withContext(Dispatchers.IO) {
                deleteDeckYouTubeCacheFiles(deck)
                resolveDisplayName(app, uri)
            }
            val loaded = withContext(Dispatchers.IO) {
                engine.loadTrackFromUri(app, deck, uri, displayName)
            }
            if (loaded) {
                val (parsedTitle, parsedArtist) = parseLocalTrackMetadata(displayName)
                publishDeckTrackMetadataForAi(
                    title = parsedTitle,
                    artist = parsedArtist,
                    isPlaying = engine.hasAnyDeckPlaying()
                )
            }
            syncSnapshot()
        }
    }

    fun togglePlayPause(deck: MixerDeckId) {
        val current = engine.snapshotState()
        val targetDeckState = if (deck == MixerDeckId.DECK_A) current.deckA else current.deckB
        if (!targetDeckState.isLoaded) return

        val willStartPlayback = !targetDeckState.isPlaying
        if (willStartPlayback && !prepareForegroundPlaybackAndFocus()) {
            syncSnapshot()
            return
        }

        resumeDeckAOnFocusGain = false
        resumeDeckBOnFocusGain = false
        engine.togglePlayPause(deck)
        if (willStartPlayback && targetDeckState.trackTitle.isNotBlank()) {
            val (parsedTitle, parsedArtist) = parseLocalTrackMetadata(targetDeckState.trackTitle)
            publishDeckTrackMetadataForAi(
                title = parsedTitle,
                artist = parsedArtist,
                isPlaying = true
            )
        }
        syncPlaybackServiceAndFocusState()
        syncSnapshot()
        updateTickerState()
    }

    fun seekToMs(deck: MixerDeckId, positionMs: Long) {
        engine.seekToMs(deck, positionMs)
        syncSnapshot()
    }

    fun scrubRelativeMs(deck: MixerDeckId, deltaMs: Long) {
        engine.scrubRelativeMs(deck, deltaMs)
        syncSnapshot()
    }

    fun nudgePitchBend(deck: MixerDeckId, bendPercent: Float) {
        engine.nudgePitchBend(deck, bendPercent)
        syncSnapshot()
    }

    fun setVinylBrake(deck: MixerDeckId, active: Boolean) {
        engine.setVinylBrake(deck, active)
        syncSnapshot()
    }

    fun setDeckControlMode(deck: MixerDeckId, mode: DeckControlMode) {
        engine.setDeckControlMode(deck, mode)
        syncSnapshot()
    }

    fun setStemGain(deck: MixerDeckId, slot: SongMixerBetaEngine.StemSlot, gain: Float) {
        engine.setStemGain(deck, slot, gain)
        syncSnapshot()
    }

    fun toggleStemMute(deck: MixerDeckId, slot: SongMixerBetaEngine.StemSlot) {
        engine.toggleStemMute(deck, slot)
        syncSnapshot()
    }

    fun toggleStemSolo(deck: MixerDeckId, slot: SongMixerBetaEngine.StemSlot) {
        engine.toggleStemSolo(deck, slot)
        syncSnapshot()
    }

    fun setMuteFxEchoEnabled(deck: MixerDeckId, enabled: Boolean) {
        engine.setMuteFxEchoEnabled(deck, enabled)
        syncSnapshot()
    }

    fun setClassicEqGain(deck: MixerDeckId, slot: SongMixerBetaEngine.EqSlot, gain: Float) {
        engine.setClassicEqGain(deck, slot, gain)
        syncSnapshot()
    }

    fun setFilterPosition(deck: MixerDeckId, position: Float) {
        engine.setFilterPosition(deck, position)
        syncSnapshot()
    }

    fun resetFilter(deck: MixerDeckId) {
        engine.setFilterPosition(deck, 0f)
        syncSnapshot()
    }

    fun setTempoPercent(deck: MixerDeckId, percent: Float) {
        engine.setTempoPercent(deck, percent)
        syncSnapshot()
    }

    fun resetTempo(deck: MixerDeckId) {
        engine.setTempoPercent(deck, 0f)
        syncSnapshot()
    }

    fun syncDeckBpm(deck: MixerDeckId) {
        engine.syncDeckBpm(deck)
        syncSnapshot()
    }

    fun triggerHotCue(deck: MixerDeckId, slotIndex: Int) {
        engine.triggerHotCue(deck, slotIndex)
        syncSnapshot()
    }

    fun clearHotCue(deck: MixerDeckId, slotIndex: Int) {
        engine.clearHotCue(deck, slotIndex)
        syncSnapshot()
    }

    fun toggleAutoLoop(deck: MixerDeckId, beats: Int) {
        engine.toggleAutoLoop(deck, beats)
        syncSnapshot()
    }

    fun setCrossfader(value: Float) {
        engine.setCrossfader(value)
        syncSnapshot()
    }

    fun setCrossfaderCurve(curve: CrossfaderCurve) {
        engine.setCrossfaderCurve(curve)
        syncSnapshot()
    }

    fun setAutomixEnabled(enabled: Boolean) {
        engine.setAutomixEnabled(enabled)
        syncSnapshot()
    }

    fun triggerMixNow() {
        if (!prepareForegroundPlaybackAndFocus()) {
            syncSnapshot()
            return
        }
        resumeDeckAOnFocusGain = false
        resumeDeckBOnFocusGain = false
        engine.triggerMixNow(startAudioLoop = true)
        syncPlaybackServiceAndFocusState()
        syncSnapshot()
        updateTickerState()
    }

    fun pauseDualDeckPlaybackCleanly() {
        if (!engine.hasAnyDeckPlaying() && !hasAudioFocus) return
        resumeDeckAOnFocusGain = false
        resumeDeckBOnFocusGain = false
        engine.setDuckGain(1.0f)
        engine.pauseAllDecks()
        abandonAudioFocus()
        StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
        syncSnapshot()
        updateTickerState()
    }

    fun stopAll() {
        youtubeLoadJob?.cancel()
        youtubeLoadJob = null
        resolvingYouTubeTrackId = null
        resumeDeckAOnFocusGain = false
        resumeDeckBOnFocusGain = false
        engine.setDuckGain(1.0f)
        engine.release()
        deleteDeckYouTubeCacheFiles(deck = null)
        abandonAudioFocus()
        StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
        syncSnapshot()
        updateTickerState()
    }

    /**
     * Android 17 (API 37) Background Audio Hardening:
     * Ensures `StudioAudioService` (`foregroundServiceType="mediaPlayback"`) is running with an
     * active ongoing notification (started WIU while foreground) before requesting audio focus and
     * starting `AudioTrack` output.
     */
    private fun prepareForegroundPlaybackAndFocus(): Boolean {
        val app = getApplication<Application>()
        if (!StudioAudioRuntime.isUiForeground.value && !StudioAudioRuntime.isServiceRunning.value) {
            engine.setStatusMessage("Open Studio EQ to start audio playback")
            return false
        }
        StudioAudioService.ensureRunningForForegroundPlayback(app)
        if (!requestAudioFocusIfNeeded()) {
            engine.setStatusMessage("Audio focus unavailable — pause other media first")
            return false
        }
        engine.setDuckGain(1.0f)
        return true
    }

    private fun requestAudioFocusIfNeeded(): Boolean {
        if (hasAudioFocus) return true
        val am = audioManager ?: return true
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val existing = activeFocusRequest
            val request = existing ?: Api26AudioFocusHelper.buildMusicFocusRequest(audioFocusListener)
                .also { activeFocusRequest = it }
            runCatching { Api26AudioFocusHelper.requestFocus(am, request) }
                .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                am.requestAudioFocus(
                    audioFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN
                )
            }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        }
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        hasAudioFocus = granted
        return granted
    }

    private fun abandonAudioFocus() {
        val am = audioManager
        if (am != null && hasAudioFocus) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = activeFocusRequest
                if (request != null) {
                    runCatching { Api26AudioFocusHelper.abandonFocus(am, request) }
                }
            } else {
                @Suppress("DEPRECATION")
                runCatching { am.abandonAudioFocus(audioFocusListener) }
            }
        }
        hasAudioFocus = false
    }

    private fun syncPlaybackServiceAndFocusState() {
        val playing = engine.hasAnyDeckPlaying()
        if (playing) {
            StudioAudioRuntime.updateMixerPlaybackState(
                playing = true,
                summary = buildPlaybackNotificationSummary()
            )
        } else {
            StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
            if (!resumeDeckAOnFocusGain && !resumeDeckBOnFocusGain) {
                abandonAudioFocus()
            }
        }
    }

    private fun buildPlaybackNotificationSummary(): String {
        val snap = engine.snapshotState()
        return when {
            snap.deckA.isPlaying && snap.deckB.isPlaying ->
                "Deck 1 + Deck 2 Mix"
            snap.deckA.isPlaying ->
                snap.deckA.trackTitle.ifBlank { "Deck 1" }
            snap.deckB.isPlaying ->
                snap.deckB.trackTitle.ifBlank { "Deck 2" }
            else -> "Dual-Deck Console"
        }
    }

    private fun buildMergedState(): SongMixerBetaState = engine.snapshotState().copy(
        mode = hybridMode,
        liveDjFx = StudioAudioRuntime.liveDjFxState.value,
        youtubeQuery = youtubeQuery,
        youtubeResults = youtubeResults,
        isSearchingYouTube = isSearchingYouTube,
        resolvingYouTubeTrackId = resolvingYouTubeTrackId,
        youtubeError = youtubeError,
        isOffline = isOffline
    )

    private fun syncSnapshot() {
        _state.value = buildMergedState()
    }

    private fun updateTickerState() {
        val snap = _state.value
        val active = snap.deckA.isPlaying || snap.deckB.isPlaying || snap.isAutomixing
        if (active) {
            if (uiTickerJob?.isActive == true) return
            uiTickerJob = viewModelScope.launch {
                while (isActive) {
                    delay(120L)
                    val next = buildMergedState()
                    _state.value = next
                    if (!next.deckA.isPlaying && !next.deckB.isPlaying && !next.isAutomixing) {
                        break
                    }
                }
            }
        } else {
            uiTickerJob?.cancel()
            uiTickerJob = null
        }
    }

    private fun publishDeckTrackMetadataForAi(
        title: String,
        artist: String,
        isPlaying: Boolean
    ) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isBlank()) return
        val app = getApplication<Application>()
        val trackInfo = MediaTrackInfo(
            title = cleanTitle,
            artist = cleanArtist,
            packageName = app.packageName,
            isPlaying = isPlaying
        )
        StudioAudioRuntime.updateTrack(trackInfo)
        StudioEqPipeline.onTrackChangedEvaluate236Presets(
            track = trackInfo,
            effectiveTarget = StudioAudioRuntime.activeEffectiveTarget,
            outputKind = StudioAudioRuntime.liveOutputKind.value
        )
    }

    private fun parseLocalTrackMetadata(rawName: String): Pair<String, String> {
        val stripped = rawName
            .substringBeforeLast('.')
            .replace('_', ' ')
            .trim()
        val emDashParts = stripped.split(" — ", limit = 2)
        if (emDashParts.size == 2 && emDashParts[0].isNotBlank() && emDashParts[1].isNotBlank()) {
            return emDashParts[0].trim() to emDashParts[1].trim()
        }
        val hyphenParts = stripped.split(" - ", limit = 2)
        if (hyphenParts.size == 2 && hyphenParts[0].isNotBlank() && hyphenParts[1].isNotBlank()) {
            return hyphenParts[1].trim() to hyphenParts[0].trim()
        }
        return stripped to ""
    }

    private fun resolveDisplayName(app: Application, uri: Uri): String {
        return runCatching {
            app.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "Local Track"
    }

    private fun deleteDeckYouTubeCacheFiles(deck: MixerDeckId?) {
        val cacheRoot = getApplication<Application>().cacheDir
        val prefixes = if (deck != null) {
            listOf("mixer_${deck.name.lowercase()}.")
        } else {
            listOf("mixer_deck_a.", "mixer_deck_b.")
        }
        runCatching {
            cacheRoot.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val lower = file.name.lowercase(java.util.Locale.US)
                val matchesDeck = prefixes.any { lower.startsWith(it) }
                if (matchesDeck && (lower.endsWith(".m4a") || lower.endsWith(".webm") || lower.endsWith(".tmp"))) {
                    runCatching { file.delete() }
                }
            }
        }
    }

    override fun onCleared() {
        youtubeSearchJob?.cancel()
        youtubeSearchJob = null
        youtubeLoadJob?.cancel()
        youtubeLoadJob = null
        uiTickerJob?.cancel()
        uiTickerJob = null
        StudioAudioRuntime.onMixerMemoryTrimCallback = null
        StudioAudioRuntime.onBecomingNoisyCallback = null
        StudioAudioRuntime.onServiceStopRequestedCallback = null
        StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
        abandonAudioFocus()
        engine.release()
        deleteDeckYouTubeCacheFiles(deck = null)
        super.onCleared()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private object Api26AudioFocusHelper {
        fun buildMusicFocusRequest(
            listener: AudioManager.OnAudioFocusChangeListener
        ): AudioFocusRequest {
            return AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(listener)
                .build()
        }

        fun requestFocus(am: AudioManager, request: Any): Int {
            return am.requestAudioFocus(request as AudioFocusRequest)
        }

        fun abandonFocus(am: AudioManager, request: Any) {
            am.abandonAudioFocusRequest(request as AudioFocusRequest)
        }
    }
}
