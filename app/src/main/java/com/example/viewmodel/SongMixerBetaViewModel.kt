package com.example.viewmodel

import android.app.Application
import android.content.ComponentCallbacks2
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.SongMixerOnlineClient
import com.example.audio.StudioAudioRuntime
import com.example.dsp.SongMixerBetaEngine
import com.example.model.CrossfaderCurve
import com.example.model.DeckControlMode
import com.example.model.MixHelperSuggestion
import com.example.model.MixerDeckId
import com.example.model.OnlineTrackCandidate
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
import java.net.URI

/**
 * ViewModel for the "Song Mixer (Beta)" console supporting local audio mixing AND optional
 * online track previews, direct HTTPS audio URL loading, and cloud-assisted mix suggestions
 * with automatic local offline fallback.
 *
 * Bridges [SongMixerBetaEngine] to Compose UI via an immutable [StateFlow]<[SongMixerBetaState]>,
 * binds the mixer's [android.media.AudioTrack] audioSessionId into [StudioAudioRuntime] so Studio EQ's
 * hardware DSP chain processes the live mix seamlessly, and releases idle resources on `onTrimMemory`.
 */
class SongMixerBetaViewModel(application: Application) : AndroidViewModel(application) {

    private val engine = SongMixerBetaEngine(
        cacheDir = File(application.cacheDir, "song_mixer_beta"),
        onAudioSessionChanged = { sessionId ->
            StudioAudioRuntime.bindAudioSession(sessionId)
        }
    )

    @Volatile private var isOnlineAvailable: Boolean = SongMixerOnlineClient.isNetworkConnected(application)
    @Volatile private var onlineSearchLoading: Boolean = false
    @Volatile private var onlineSearchResults: List<OnlineTrackCandidate> = emptyList()
    @Volatile private var mixSuggestionLoading: Boolean = false
    @Volatile private var activeMixSuggestion: MixHelperSuggestion? = null

    private val _state = MutableStateFlow(buildMergedState())
    val state: StateFlow<SongMixerBetaState> = _state.asStateFlow()

    private var uiTickerJob: Job? = null
    private var onlineSearchJob: Job? = null
    private var mixSuggestionJob: Job? = null

    init {
        StudioAudioRuntime.onMixerMemoryTrimCallback = { level ->
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                engine.onMemoryPressure(isPlayingAllowed = StudioAudioRuntime.isUiForeground.value)
                syncSnapshot()
            }
        }
    }

    fun refreshConnectivity() {
        val app = getApplication<Application>()
        isOnlineAvailable = SongMixerOnlineClient.isNetworkConnected(app)
        syncSnapshot()
    }

    fun loadTrackFromUri(deck: MixerDeckId, uri: Uri) {
        val app = getApplication<Application>()
        engine.markDeckLoading(deck, true)
        syncSnapshot()
        viewModelScope.launch {
            val displayName = withContext(Dispatchers.IO) {
                resolveDisplayName(app, uri)
            }
            withContext(Dispatchers.IO) {
                engine.loadTrackFromUri(app, deck, uri, displayName)
            }
            syncSnapshot()
        }
    }

    fun searchOnlineTracks(query: String) {
        val trimmed = query.trim()
        val app = getApplication<Application>()
        isOnlineAvailable = SongMixerOnlineClient.isNetworkConnected(app)
        if (trimmed.isEmpty()) {
            onlineSearchResults = emptyList()
            onlineSearchLoading = false
            syncSnapshot()
            return
        }
        if (!isOnlineAvailable) {
            onlineSearchLoading = false
            onlineSearchResults = emptyList()
            engine.setStatusMessage("Offline — online search unavailable; use Load Local File instead.")
            syncSnapshot()
            return
        }
        onlineSearchJob?.cancel()
        onlineSearchLoading = true
        syncSnapshot()
        onlineSearchJob = viewModelScope.launch {
            val results = withContext(Dispatchers.IO) {
                SongMixerOnlineClient.searchOnlineTracks(app, trimmed)
            }
            isOnlineAvailable = SongMixerOnlineClient.isNetworkConnected(app)
            onlineSearchLoading = false
            onlineSearchResults = results
            if (results.isEmpty()) {
                engine.setStatusMessage(
                    if (isOnlineAvailable) "No playable HTTPS previews found for \"$trimmed\"."
                    else "Offline — reconnect to search online previews."
                )
            }
            syncSnapshot()
        }
    }

    fun loadOnlineCandidate(deck: MixerDeckId, candidate: OnlineTrackCandidate) {
        val app = getApplication<Application>()
        engine.markDeckLoading(deck, true)
        syncSnapshot()
        viewModelScope.launch {
            val displayTitle = "${candidate.title} - ${candidate.artist}".take(48)
            withContext(Dispatchers.IO) {
                val onlineBpm = SongMixerOnlineClient.fetchOnlineTrackBpm(app, candidate.id)
                engine.loadTrackFromHttpsUrl(
                    context = app,
                    deck = deck,
                    rawUrl = candidate.previewUrl,
                    displayTitle = displayTitle,
                    bpmOverride = onlineBpm
                )
            }
            isOnlineAvailable = SongMixerOnlineClient.isNetworkConnected(app)
            syncSnapshot()
        }
    }

    fun loadTrackFromUrl(deck: MixerDeckId, rawUrl: String) {
        val app = getApplication<Application>()
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            engine.setStatusMessage("Enter a public https:// audio URL to load.")
            syncSnapshot()
            return
        }
        engine.markDeckLoading(deck, true)
        syncSnapshot()
        viewModelScope.launch {
            val inferredTitle = runCatching {
                val path = URI(trimmed).path.orEmpty()
                path.substringAfterLast('/').substringBeforeLast('.').ifBlank { "Online Stream" }
            }.getOrDefault("Online Stream")
            withContext(Dispatchers.IO) {
                engine.loadTrackFromHttpsUrl(
                    context = app,
                    deck = deck,
                    rawUrl = trimmed,
                    displayTitle = inferredTitle,
                    bpmOverride = null
                )
            }
            isOnlineAvailable = SongMixerOnlineClient.isNetworkConnected(app)
            syncSnapshot()
        }
    }

    fun requestMixSuggestion() {
        val app = getApplication<Application>()
        val snap = engine.snapshotState()
        mixSuggestionJob?.cancel()
        mixSuggestionLoading = true
        syncSnapshot()
        mixSuggestionJob = viewModelScope.launch {
            val suggestion = withContext(Dispatchers.IO) {
                SongMixerOnlineClient.computeMixHelperSuggestion(
                    context = app,
                    deckA = snap.deckA,
                    deckB = snap.deckB,
                    allowOnlineLookup = true
                )
            }
            isOnlineAvailable = SongMixerOnlineClient.isNetworkConnected(app)
            mixSuggestionLoading = false
            activeMixSuggestion = suggestion
            engine.setStatusMessage(suggestion.summary)
            syncSnapshot()
        }
    }

    fun applyMixSuggestion() {
        val suggestion = activeMixSuggestion ?: return
        engine.configureAutomixFromSuggestion(
            curve = suggestion.recommendedCurve,
            durationSec = suggestion.recommendedTransitionSec
        )
        val snap = engine.snapshotState()
        if (snap.deckA.isLoaded && snap.deckB.isLoaded) {
            engine.syncDeckBpm(MixerDeckId.DECK_B)
        }
        engine.setStatusMessage(
            "Applied ${suggestion.recommendedCurve.label} (${suggestion.recommendedTransitionSec}s) + BPM Sync"
        )
        syncSnapshot()
    }

    fun togglePlayPause(deck: MixerDeckId) {
        engine.togglePlayPause(deck)
        syncSnapshot()
        updateTickerState()
    }

    fun seekToMs(deck: MixerDeckId, positionMs: Long) {
        engine.seekToMs(deck, positionMs)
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
        engine.triggerMixNow(startAudioLoop = true)
        syncSnapshot()
        updateTickerState()
    }

    fun stopAll() {
        engine.release()
        syncSnapshot()
        updateTickerState()
    }

    private fun buildMergedState(): SongMixerBetaState = engine.snapshotState().copy(
        isOnlineAvailable = isOnlineAvailable,
        onlineSearchLoading = onlineSearchLoading,
        onlineSearchResults = onlineSearchResults,
        mixSuggestionLoading = mixSuggestionLoading,
        activeMixSuggestion = activeMixSuggestion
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

    override fun onCleared() {
        uiTickerJob?.cancel()
        onlineSearchJob?.cancel()
        mixSuggestionJob?.cancel()
        uiTickerJob = null
        StudioAudioRuntime.onMixerMemoryTrimCallback = null
        engine.release()
        super.onCleared()
    }
}
