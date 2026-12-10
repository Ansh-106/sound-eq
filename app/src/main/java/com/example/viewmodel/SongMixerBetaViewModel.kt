package com.example.viewmodel

import android.app.Application
import android.content.ComponentCallbacks2
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.StudioAudioRuntime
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
 * ViewModel for the 100% local, offline Hybrid "Song Mixer (Beta)" console:
 * - **Mode 1 (`LIVE_FX`):** Non-destructive Live DJ FX routed directly through [StudioAudioRuntime]
 *   and `DynamicsProcessing` for Spotify, YouTube, YouTube Music, or any playing app.
 * - **Mode 2 (`DUAL_DECK`):** Dual-Deck local PCM mixer ([SongMixerBetaEngine]) whose `AudioTrack`
 *   session binds cleanly into [StudioAudioRuntime].
 */
class SongMixerBetaViewModel(application: Application) : AndroidViewModel(application) {

    private val engine = SongMixerBetaEngine(
        cacheDir = File(application.cacheDir, "song_mixer_beta"),
        onAudioSessionChanged = { sessionId ->
            StudioAudioRuntime.bindAudioSession(sessionId)
        }
    )

    @Volatile private var hybridMode: HybridMixerMode = HybridMixerMode.LIVE_FX

    private val _state = MutableStateFlow(buildMergedState())
    val state: StateFlow<SongMixerBetaState> = _state.asStateFlow()

    private var uiTickerJob: Job? = null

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

    // --- Mode 2: Dual-Deck Local PCM Mixer ---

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
        liveDjFx = StudioAudioRuntime.liveDjFxState.value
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
        uiTickerJob = null
        StudioAudioRuntime.onMixerMemoryTrimCallback = null
        engine.release()
        super.onCleared()
    }
}
