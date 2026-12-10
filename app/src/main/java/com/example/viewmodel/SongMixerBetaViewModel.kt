package com.example.viewmodel

import android.app.Application
import android.content.ComponentCallbacks2
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.StudioAudioRuntime
import com.example.data.AudiusSearchClient
import com.example.data.AudiusTrack
import com.example.dsp.SongMixerBetaEngine
import com.example.model.CrossfaderCurve
import com.example.model.DeckControlMode
import com.example.model.HybridMixerMode
import com.example.model.LiveDjFxState
import com.example.model.LiveStemFocus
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
 *   local `OpenDocument` files and Audius online search/streaming, with platter touch hooks.
 */
class SongMixerBetaViewModel(application: Application) : AndroidViewModel(application) {

    private val engine = SongMixerBetaEngine(
        cacheDir = File(application.cacheDir, "song_mixer_beta"),
        onAudioSessionChanged = { sessionId ->
            StudioAudioRuntime.bindAudioSession(sessionId)
        }
    )

    @Volatile private var hybridMode: HybridMixerMode = HybridMixerMode.DUAL_DECK
    @Volatile private var audiusQuery: String = ""
    @Volatile private var audiusResults: List<AudiusTrack> = emptyList()
    @Volatile private var isSearchingAudius: Boolean = false
    @Volatile private var audiusError: String? = null
    @Volatile private var isOffline: Boolean = false

    private val _state = MutableStateFlow(buildMergedState())
    val state: StateFlow<SongMixerBetaState> = _state.asStateFlow()

    private var uiTickerJob: Job? = null
    private var audiusSearchJob: Job? = null

    init {
        StudioAudioRuntime.onMixerMemoryTrimCallback = { level ->
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                engine.onMemoryPressure(isPlayingAllowed = StudioAudioRuntime.isUiForeground.value)
                syncSnapshot()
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

    // --- Audius Online Track Search & Stream Loading ---

    fun updateAudiusQuery(query: String) {
        audiusQuery = query.take(120)
        syncSnapshot()
    }

    fun searchAudius(query: String = audiusQuery) {
        val trimmed = query.trim().take(120)
        audiusQuery = trimmed
        audiusSearchJob?.cancel()
        if (trimmed.isEmpty()) {
            audiusResults = emptyList()
            audiusError = null
            isSearchingAudius = false
            syncSnapshot()
            return
        }

        val app = getApplication<Application>()
        if (!AudiusSearchClient.isNetworkAvailable(app)) {
            isOffline = true
            isSearchingAudius = false
            audiusError = "Offline — Local Dual-Deck & Live DJ FX remain ready"
            syncSnapshot()
            return
        }

        isOffline = false
        isSearchingAudius = true
        audiusError = null
        syncSnapshot()

        audiusSearchJob = viewModelScope.launch {
            val result = AudiusSearchClient.searchTracks(trimmed)
            isSearchingAudius = false
            result.onSuccess { tracks ->
                audiusResults = tracks
                audiusError = if (tracks.isEmpty()) "No Audius tracks found for \"$trimmed\"" else null
                isOffline = false
            }.onFailure {
                isOffline = !AudiusSearchClient.isNetworkAvailable(app)
                audiusError = if (isOffline) {
                    "Offline — Local Dual-Deck & Live DJ FX remain ready"
                } else {
                    "Audius unreachable right now — Local Dual-Deck & Live FX work offline"
                }
            }
            syncSnapshot()
        }
    }

    fun clearAudiusSearch() {
        audiusSearchJob?.cancel()
        audiusQuery = ""
        audiusResults = emptyList()
        isSearchingAudius = false
        audiusError = null
        syncSnapshot()
    }

    fun loadAudiusTrack(deck: MixerDeckId, track: AudiusTrack) {
        val app = getApplication<Application>()
        if (!AudiusSearchClient.isNetworkAvailable(app)) {
            isOffline = true
            audiusError = "Offline — connect to stream Audius tracks or load a local file"
            engine.setStatusMessage("Offline: cannot stream \"${track.title}\"")
            syncSnapshot()
            return
        }
        engine.markDeckLoading(deck, true)
        engine.setStatusMessage("Loading \"${track.title}\" onto ${deck.label}...")
        syncSnapshot()
        viewModelScope.launch {
            val label = if (track.artist.isNotBlank()) "${track.title} — ${track.artist}" else track.title
            withContext(Dispatchers.IO) {
                engine.loadTrackFromStreamUrl(
                    context = app,
                    deck = deck,
                    streamUrl = track.streamUrl,
                    displayTitle = label,
                    knownBpm = track.bpm
                )
            }
            syncSnapshot()
        }
    }

    // --- Mode 2: Dual-Deck Parallel PCM Mixer & Platter Hooks ---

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

    fun togglePlayPause(deck: MixerDeckId) {
        engine.togglePlayPause(deck)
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
        mode = hybridMode,
        liveDjFx = StudioAudioRuntime.liveDjFxState.value,
        audiusQuery = audiusQuery,
        audiusResults = audiusResults,
        isSearchingAudius = isSearchingAudius,
        audiusError = audiusError,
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
        audiusSearchJob?.cancel()
        audiusSearchJob = null
        uiTickerJob?.cancel()
        uiTickerJob = null
        StudioAudioRuntime.onMixerMemoryTrimCallback = null
        engine.release()
        super.onCleared()
    }
}
