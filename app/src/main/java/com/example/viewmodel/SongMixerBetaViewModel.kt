package com.example.viewmodel

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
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
import com.example.dsp.NeuralStemSeparator
import com.example.dsp.RemixCopilotManifold100T
import com.example.dsp.SongMixerBetaEngine
import com.example.model.CrossfaderCurve
import com.example.model.DeckControlMode
import com.example.model.DeckUiState
import com.example.model.HybridMixerMode
import com.example.model.LiveDjFxState
import com.example.model.LiveStemFocus
import com.example.model.MediaTrackInfo
import com.example.model.MixerAiChatMessage
import com.example.model.MixerAiCopilotState
import com.example.model.MixerAudioEarsTelemetry
import com.example.model.MixerDeckId
import com.example.model.RemixQuickAction
import com.example.model.RemixSuggestionPlan
import com.example.model.SongMixerBetaState
import com.example.model.YouTubeSearchTab
import java.util.Locale
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * ViewModel for the Hybrid "Song Mixer (Beta)" console:
 * - **Mode 1 (`LIVE_FX`):** Non-destructive Live DJ FX routed through [StudioAudioRuntime]
 *   and `DynamicsProcessing` for Spotify, YouTube, YouTube Music, or any playing app.
 * - **Mode 2 (`DUAL_DECK`):** Parallel 2-deck PCM mixer ([SongMixerBetaEngine]) with
 *   on-demand ONNX Neural 3-Stem AI separation ([NeuralStemSeparator]), <= 1 GB active RAM budget,
 *   local `OpenDocument` / YouTube Audio loading, and complete memory wipe on exit.
 */
class SongMixerBetaViewModel(application: Application) : AndroidViewModel(application) {

    private data class DeckSeparationProgress(
        val isSeparating: Boolean = false,
        val progress: Float = 0f,
        val label: String? = null
    )

    @Volatile private var engine: SongMixerBetaEngine? = null
    @Volatile private var neuralSeparator: NeuralStemSeparator? = null
    private val modelDownloadMutex = Mutex()

    @Volatile private var hybridMode: HybridMixerMode = HybridMixerMode.DUAL_DECK
    @Volatile private var youtubeQuery: String = ""
    @Volatile private var youtubeActiveTab: YouTubeSearchTab = YouTubeSearchTab.FOR_YOU
    @Volatile private var youtubeResults: List<YouTubeAudioTrack> = emptyList()
    @Volatile private var savedYouTubeTracks: List<YouTubeAudioTrack> = emptyList()
    @Volatile private var recentYouTubeTracks: List<YouTubeAudioTrack> = emptyList()
    @Volatile private var youtubeSavedIds: Set<String> = emptySet()
    @Volatile private var expandedPlaylistId: String? = null
    @Volatile private var expandedPlaylistTracks: Map<String, List<YouTubeAudioTrack>> = emptyMap()
    @Volatile private var loadingPlaylistIds: Set<String> = emptySet()
    @Volatile private var localListsLoaded: Boolean = false
    @Volatile private var youtubePreviewTrack: YouTubeAudioTrack? = null
    @Volatile private var isYouTubePreviewLoading: Boolean = false
    @Volatile private var isYouTubePreviewPlaying: Boolean = false
    @Volatile private var youtubePreviewError: String? = null
    @Volatile private var isSearchingYouTube: Boolean = false
    @Volatile private var resolvingYouTubeTrackId: String? = null
    @Volatile private var youtubeError: String? = null
    @Volatile private var isOffline: Boolean = false

    @Volatile private var neuralStemsEnabled: Boolean = true
    @Volatile private var isNeuralModelDownloaded: Boolean = false
    @Volatile private var isDownloadingNeuralModel: Boolean = false
    @Volatile private var neuralModelDownloadProgress: Float = 0f
    @Volatile private var deckASepState: DeckSeparationProgress = DeckSeparationProgress()
    @Volatile private var deckBSepState: DeckSeparationProgress = DeckSeparationProgress()
    @Volatile private var isExitingAndWiping: Boolean = false

    @Volatile private var remixCopilotManifold: RemixCopilotManifold100T? = null
    @Volatile private var aiCopilotState: MixerAiCopilotState = MixerAiCopilotState()
    private var aiChatMsgCounter: Int = 0
    @Volatile private var aiDjTickCounter: Int = 0
    @Volatile private var aiDjLeadDeck: MixerDeckId = MixerDeckId.DECK_A
    @Volatile private var pendingCriticBeforeEars: MixerAudioEarsTelemetry? = null
    @Volatile private var pendingCriticDueAtMs: Long = 0L

    private val _state = MutableStateFlow(SongMixerBetaState())
    val state: StateFlow<SongMixerBetaState> = _state.asStateFlow()

    private val previewPlayerLock = Any()
    @Volatile private var previewMediaPlayer: MediaPlayer? = null
    @Volatile private var previewTempFile: File? = null

    private var uiTickerJob: Job? = null
    private var youtubeSearchJob: Job? = null
    private var youtubePreviewJob: Job? = null
    private var youtubeLoadJob: Job? = null
    private var playlistExpandJob: Job? = null
    private var deckALoadJob: Job? = null
    private var deckBLoadJob: Job? = null
    private var deckASepJob: Job? = null
    private var deckBSepJob: Job? = null
    private var modelDownloadJob: Job? = null
    private var prewarmJob: Job? = null
    private var copilotInitJob: Job? = null
    private var aiDjLoopJob: Job? = null

    private val audioManager: AudioManager? by lazy {
        application.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    private var activeFocusRequest: Any? = null
    @Volatile private var hasAudioFocus: Boolean = false
    @Volatile private var resumeDeckAOnFocusGain: Boolean = false
    @Volatile private var resumeDeckBOnFocusGain: Boolean = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        val activeEngine = engine ?: return@OnAudioFocusChangeListener
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                activeEngine.setDuckGain(0.25f)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                val snap = activeEngine.snapshotState()
                resumeDeckAOnFocusGain = snap.deckA.isPlaying
                resumeDeckBOnFocusGain = snap.deckB.isPlaying
                activeEngine.pauseAllDecks()
                StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
                syncSnapshot()
                updateTickerState()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                activeEngine.setDuckGain(1.0f)
                val shouldResumeA = resumeDeckAOnFocusGain
                val shouldResumeB = resumeDeckBOnFocusGain
                resumeDeckAOnFocusGain = false
                resumeDeckBOnFocusGain = false
                if ((shouldResumeA || shouldResumeB) &&
                    (StudioAudioRuntime.isUiForeground.value || StudioAudioRuntime.isServiceRunning.value)
                ) {
                    if (shouldResumeA && !activeEngine.snapshotState().deckA.isPlaying) {
                        activeEngine.togglePlayPause(MixerDeckId.DECK_A)
                    }
                    if (shouldResumeB && !activeEngine.snapshotState().deckB.isPlaying) {
                        activeEngine.togglePlayPause(MixerDeckId.DECK_B)
                    }
                    StudioAudioRuntime.updateMixerPlaybackState(
                        playing = activeEngine.hasAnyDeckPlaying(),
                        summary = buildPlaybackNotificationSummary()
                    )
                    syncSnapshot()
                    updateTickerState()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeDeckAOnFocusGain = false
                resumeDeckBOnFocusGain = false
                activeEngine.setDuckGain(1.0f)
                activeEngine.pauseAllDecks()
                abandonAudioFocus()
                StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
                syncSnapshot()
                updateTickerState()
            }
        }
    }

    init {
        viewModelScope.launch {
            combine(
                StudioAudioRuntime.isUiForeground,
                StudioAudioRuntime.isScreenInteractive
            ) { fg, interactive -> fg && interactive }
                .distinctUntilChanged()
                .collect { visible ->
                    if (!isExitingAndWiping && engine != null) {
                        if (visible) {
                            syncSnapshot()
                        }
                        updateTickerState()
                    }
                }
        }
    }

    fun hasActiveEngine(): Boolean = engine != null

    fun hasActiveNeuralSeparator(): Boolean = neuralSeparator != null

    internal fun getEngineForTest(): SongMixerBetaEngine? = engine

    internal fun getNeuralSeparatorForTest(): NeuralStemSeparator? = neuralSeparator

    internal fun getRemixCopilotManifoldForTest(): RemixCopilotManifold100T? = remixCopilotManifold

    internal fun hasActivePreviewPlayerForTest(): Boolean =
        synchronized(previewPlayerLock) { previewMediaPlayer != null }

    internal fun attachTestPreviewPlayerForTest(player: MediaPlayer, track: YouTubeAudioTrack) {
        synchronized(previewPlayerLock) {
            previewMediaPlayer?.let { prev ->
                runCatching { prev.stop() }
                runCatching { prev.release() }
            }
            previewMediaPlayer = player
        }
        youtubePreviewTrack = track
        isYouTubePreviewLoading = false
        isYouTubePreviewPlaying = true
        syncSnapshot()
    }

    /**
     * Lazily allocates [SongMixerBetaEngine], [NeuralStemSeparator], and [RemixCopilotManifold100T]
     * only when Song Mixer (Beta) is actually opened, ensuring 0 MB mixer RAM allocation while closed.
     */
    fun onMixerOpened() {
        if (isExitingAndWiping) return
        activeInstance = this
        val app = getApplication<Application>()
        if (engine == null) {
            engine = SongMixerBetaEngine(
                cacheDir = File(app.cacheDir, "song_mixer_beta"),
                onAudioSessionChanged = { sessionId ->
                    StudioAudioRuntime.bindAudioSession(sessionId)
                }
            )
        }
        val sep = neuralSeparator ?: NeuralStemSeparator(app).also { neuralSeparator = it }
        isNeuralModelDownloaded = sep.isModelDownloaded()

        val manifold = remixCopilotManifold ?: RemixCopilotManifold100T(
            bankDir = File(app.filesDir, "dsp_banks")
        ).also { remixCopilotManifold = it }
        if (!manifold.isReady && copilotInitJob?.isActive != true) {
            copilotInitJob = viewModelScope.launch(Dispatchers.IO) {
                try {
                    val ready = manifold.ensureInitialized()
                    if (!isExitingAndWiping && remixCopilotManifold === manifold) {
                        val snap = engine?.snapshotState()
                        val initialPlan = if (snap != null) {
                            manifold.solveRemixPlan(snap.deckA, snap.deckB, snap.crossfader)
                        } else {
                            null
                        }
                        aiCopilotState = aiCopilotState.copy(
                            isManifoldReady = ready,
                            manifoldMappedBytes = manifold.mappedBytes,
                            trainingEpisodes = manifold.critic.trainingEpisodes,
                            lastMixQualityScore = manifold.critic.lastQualityScore,
                            activeSuggestion = aiCopilotState.activeSuggestion ?: initialPlan
                        )
                        syncSnapshot()
                    }
                } catch (_: CancellationException) {
                    // Cancelled cleanly on mixer exit
                } catch (_: Throwable) {
                    // Safe analytic fallback remains active
                }
            }
        }
        registerRuntimeCallbacks()
        syncSnapshot()
        updateTickerState()
    }

    private fun registerRuntimeCallbacks() {
        StudioAudioRuntime.onMixerMemoryTrimCallback = { level ->
            val activeEngine = engine
            if (!isExitingAndWiping && activeEngine != null && level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                val uiForeground = StudioAudioRuntime.isUiForeground.value
                activeEngine.onMemoryPressure(isPlayingAllowed = uiForeground)
                if (!uiForeground) {
                    if (!activeEngine.hasAnyDeckPlaying()) {
                        prewarmJob?.cancel()
                        prewarmJob = null
                        modelDownloadJob?.cancel()
                        modelDownloadJob = null
                        cancelAllSeparationJobs()
                    }
                    neuralSeparator?.closeNativeHandles()
                    deleteDeckYouTubeCacheFiles(deck = null)
                    if (!activeEngine.hasAnyDeckPlaying()) {
                        NeuralStemSeparator.wipeAllMixerTempCacheFiles(getApplication<Application>().cacheDir)
                    }
                }
                syncSnapshot()
                updateTickerState()
            }
        }
        StudioAudioRuntime.onBecomingNoisyCallback = {
            val activeEngine = engine
            if (activeEngine != null && activeEngine.hasAnyDeckPlaying()) {
                resumeDeckAOnFocusGain = false
                resumeDeckBOnFocusGain = false
                activeEngine.pauseAllDecks()
                abandonAudioFocus()
                StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
                activeEngine.setStatusMessage("Paused — audio output disconnected")
                syncSnapshot()
                updateTickerState()
            }
        }
        StudioAudioRuntime.onServiceStopRequestedCallback = {
            val activeEngine = engine
            if ((activeEngine != null && activeEngine.hasAnyDeckPlaying()) || hasAudioFocus) {
                resumeDeckAOnFocusGain = false
                resumeDeckBOnFocusGain = false
                activeEngine?.pauseAllDecks()
                abandonAudioFocus()
                StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
                syncSnapshot()
                updateTickerState()
            }
        }
    }

    /**
     * Optional manual ONNX `OrtSession` pre-warm on `Dispatchers.IO` if the `.onnx` model
     * is already downloaded and >= 450 MB free RAM is available. Not called eagerly on mixer
     * open so idle Song Mixer consumes 0 MB of ONNX native RAM until separation starts.
     */
    fun prewarmSessionAsync() {
        val activeSep = neuralSeparator ?: return
        if (!neuralStemsEnabled || isExitingAndWiping) return
        if (!activeSep.isModelDownloaded() || !activeSep.hasSufficientRamForNeuralStems()) return
        if (activeSep.hasActiveNativeSession() || prewarmJob?.isActive == true) return
        prewarmJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!isExitingAndWiping && neuralStemsEnabled && neuralSeparator === activeSep) {
                    activeSep.prewarmSession()
                }
            } catch (_: CancellationException) {
                // Cancelled cleanly on exit
            } catch (_: Throwable) {
                // Safe no-op; separation falls back cleanly if ONNX unavailable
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
        engine?.setStatusMessage("Live DJ FX reset to neutral (0.0 dB)")
        syncSnapshot()
    }

    private fun updateLiveFx(transform: (LiveDjFxState) -> LiveDjFxState) {
        val next = transform(StudioAudioRuntime.liveDjFxState.value)
        StudioAudioRuntime.updateLiveDjFx(next)
        syncSnapshot()
    }

    // --- Neural AI Stem Controls & Model Storage Management ---

    fun setNeuralStemsEnabled(enabled: Boolean) {
        if (neuralStemsEnabled == enabled) return
        neuralStemsEnabled = enabled
        if (!enabled) {
            prewarmJob?.cancel()
            prewarmJob = null
            cancelAllSeparationJobs()
            modelDownloadJob?.cancel()
            modelDownloadJob = null
            isDownloadingNeuralModel = false
            neuralModelDownloadProgress = 0f
            val activeSep = neuralSeparator
            viewModelScope.launch(Dispatchers.IO) {
                activeSep?.closeNativeHandles()
            }
            engine?.setStatusMessage("Neural AI Stems paused — built-in STFT stems active")
            syncSnapshot()
            return
        }
        val snap = engine?.snapshotState()
        if (snap != null) {
            if (snap.deckA.isLoaded && !snap.deckA.neuralStemsReady) {
                launchStemSeparationForDeck(MixerDeckId.DECK_A)
            }
            if (snap.deckB.isLoaded && !snap.deckB.neuralStemsReady) {
                launchStemSeparationForDeck(MixerDeckId.DECK_B)
            }
        }
        syncSnapshot()
    }

    fun clearDownloadedAiModel() {
        prewarmJob?.cancel()
        prewarmJob = null
        cancelAllSeparationJobs()
        modelDownloadJob?.cancel()
        modelDownloadJob = null
        isDownloadingNeuralModel = false
        neuralModelDownloadProgress = 0f
        val app = getApplication<Application>()
        val existingSep = neuralSeparator
        viewModelScope.launch {
            val freed = withContext(Dispatchers.IO) {
                modelDownloadMutex.withLock {
                    if (existingSep != null) {
                        existingSep.clearDownloadedModels()
                    } else {
                        NeuralStemSeparator.clearDownloadedModels(app)
                    }
                }
            }
            isNeuralModelDownloaded = neuralSeparator?.isModelDownloaded() == true
            val mb = freed / (1024f * 1024f)
            engine?.setStatusMessage(
                if (freed > 0L) {
                    String.format(java.util.Locale.US, "Cleared Neural AI model (%.1f MB freed)", mb)
                } else {
                    "Neural AI model cache cleared"
                }
            )
            syncSnapshot()
        }
    }

    private fun cancelSeparationJob(deck: MixerDeckId) {
        if (deck == MixerDeckId.DECK_A) {
            deckASepJob?.cancel()
            deckASepJob = null
            deckASepState = DeckSeparationProgress()
        } else {
            deckBSepJob?.cancel()
            deckBSepJob = null
            deckBSepState = DeckSeparationProgress()
        }
    }

    private fun cancelAllSeparationJobs() {
        cancelSeparationJob(MixerDeckId.DECK_A)
        cancelSeparationJob(MixerDeckId.DECK_B)
    }

    private fun updateDeckSepState(deck: MixerDeckId, next: DeckSeparationProgress) {
        if (deck == MixerDeckId.DECK_A) {
            deckASepState = next
        } else {
            deckBSepState = next
        }
        syncSnapshot()
    }

    private fun launchStemSeparationForDeck(deck: MixerDeckId) {
        if (!neuralStemsEnabled || isExitingAndWiping) return
        val activeEngine = engine ?: return
        val activeSep = neuralSeparator ?: return
        val (sourceFile, totalFrames, expectedGen) = activeEngine.getDeckSourcePcmSnapshot(deck)
        if (sourceFile == null || !sourceFile.exists() || totalFrames <= 0) return

        cancelSeparationJob(deck)
        val app = getApplication<Application>()

        val job = viewModelScope.launch {
            try {
                val (availMemBytes, isLowMem) = activeSep.getMemoryAvailability()
                if (isLowMem || availMemBytes < NeuralStemSeparator.MIN_REQUIRED_AVAIL_RAM_BYTES) {
                    val availMb = (availMemBytes / (1024L * 1024L)).coerceAtLeast(0L)
                    updateDeckSepState(deck, DeckSeparationProgress())
                    activeEngine.setStatusMessage(
                        "Low RAM ($availMb MB free) — built-in STFT stems active on ${deck.label}"
                    )
                    syncSnapshot()
                    return@launch
                }

                var startedModelDownloadHere = false
                if (!activeSep.isModelDownloaded()) {
                    if (!YouTubeAudioSearchClient.isNetworkAvailable(app)) {
                        isOffline = true
                        updateDeckSepState(deck, DeckSeparationProgress())
                        activeEngine.setStatusMessage("Offline — real-time STFT stems active on ${deck.label}")
                        syncSnapshot()
                        return@launch
                    }
                    updateDeckSepState(
                        deck,
                        DeckSeparationProgress(
                            isSeparating = true,
                            progress = 0f,
                            label = if (isDownloadingNeuralModel) {
                                "Waiting for Neural AI Model..."
                            } else {
                                "Downloading Neural AI Model... 0%"
                            }
                        )
                    )
                    var lastDlPct = -1
                    val dlResult = modelDownloadMutex.withLock {
                        if (isExitingAndWiping || engine !== activeEngine || neuralSeparator !== activeSep) {
                            throw CancellationException("Mixer closed")
                        }
                        if (activeSep.isModelDownloaded()) {
                            Result.success(activeSep.getModelFile())
                        } else {
                            startedModelDownloadHere = true
                            isDownloadingNeuralModel = true
                            neuralModelDownloadProgress = 0f
                            activeSep.ensureModelDownloaded { frac ->
                                val pct = (frac * 100f).toInt().coerceIn(0, 100)
                                if (pct != lastDlPct && (pct == 100 || pct - lastDlPct >= 2)) {
                                    lastDlPct = pct
                                    neuralModelDownloadProgress = frac
                                    updateDeckSepState(
                                        deck,
                                        DeckSeparationProgress(
                                            isSeparating = true,
                                            progress = frac,
                                            label = "Downloading Neural AI Model... $pct%"
                                        )
                                    )
                                }
                            }
                        }
                    }
                    if (startedModelDownloadHere) {
                        isDownloadingNeuralModel = false
                    }
                    isNeuralModelDownloaded = activeSep.isModelDownloaded()
                    if (dlResult.isFailure) {
                        val reason = dlResult.exceptionOrNull()?.message?.take(64) ?: "download failed"
                        updateDeckSepState(deck, DeckSeparationProgress())
                        activeEngine.setStatusMessage("Neural AI unavailable ($reason) — STFT stems active")
                        syncSnapshot()
                        return@launch
                    }
                }

                isNeuralModelDownloaded = true
                var lastSepPct = -1
                var attachedProgressively = false
                updateDeckSepState(
                    deck,
                    DeckSeparationProgress(
                        isSeparating = true,
                        progress = 0.02f,
                        label = "Separating Stems with Neural AI... 2%"
                    )
                )

                // Submit directly to NeuralStemSeparator's shared chunk-level round-robin scheduler
                // (never locks across an entire song, so Deck 2 interleaves immediately with Deck 1).
                var pendingAttachFiles: Triple<File, File, File>? = null
                val sepResult = activeSep.separatePcmFileToStems(
                    deck = deck,
                    sourcePcmFile = sourceFile,
                    totalFrames = totalFrames,
                    outputCacheDir = app.cacheDir,
                    initialPlayheadFrame = activeEngine.getDeckPlayheadFrame(deck),
                    onProgressiveReady = { readyFrames, vocFile, drmFile, hrmFile ->
                        if (isExitingAndWiping || engine !== activeEngine) {
                            throw CancellationException("Mixer closed")
                        }
                        pendingAttachFiles = Triple(vocFile, drmFile, hrmFile)
                        if (!attachedProgressively && readyFrames > 1) {
                            val attached = activeEngine.attachNeuralThreeStems(
                                deck = deck,
                                vocFile = vocFile,
                                drmFile = drmFile,
                                hrmFile = hrmFile,
                                frames = totalFrames,
                                expectedGeneration = expectedGen,
                                initialReadyFrames = readyFrames
                            )
                            if (attached) {
                                attachedProgressively = true
                                activeEngine.setStatusMessage(
                                    if (readyFrames < totalFrames) {
                                        "Neural 3-Stem AI active on ${deck.label} (streaming remaining...)"
                                    } else {
                                        "Neural 3-Stem AI active on ${deck.label}"
                                    }
                                )
                                syncSnapshot()
                            }
                        } else if (attachedProgressively) {
                            activeEngine.updateNeuralReadyFrames(
                                deck = deck,
                                readyFrames = readyFrames,
                                expectedGeneration = expectedGen
                            )
                        }
                    },
                    onChunkRangeReady = { chunkIdx, stepFrames, totalChunks, contiguousReadyFrames ->
                        if (!isExitingAndWiping && engine === activeEngine) {
                            if (!attachedProgressively) {
                                val files = pendingAttachFiles
                                if (files != null) {
                                    val attached = activeEngine.attachNeuralThreeStems(
                                        deck = deck,
                                        vocFile = files.first,
                                        drmFile = files.second,
                                        hrmFile = files.third,
                                        frames = totalFrames,
                                        expectedGeneration = expectedGen,
                                        initialReadyFrames = contiguousReadyFrames,
                                        initialReadyChunkIndex = chunkIdx,
                                        chunkStepFrames = stepFrames,
                                        totalChunks = totalChunks
                                    )
                                    if (attached) {
                                        attachedProgressively = true
                                        activeEngine.setStatusMessage(
                                            "Neural 3-Stem AI active on ${deck.label} (streaming remaining...)"
                                        )
                                        syncSnapshot()
                                    }
                                }
                            } else {
                                activeEngine.markNeuralChunkReady(
                                    deck = deck,
                                    chunkIndex = chunkIdx,
                                    stepFrames = stepFrames,
                                    totalChunks = totalChunks,
                                    contiguousReadyFrames = contiguousReadyFrames,
                                    expectedGeneration = expectedGen
                                )
                            }
                        }
                    },
                    onProgress = { frac ->
                        val pct = (frac * 100f).toInt().coerceIn(0, 100)
                        if (pct != lastSepPct && (pct == 100 || pct - lastSepPct >= 2)) {
                            lastSepPct = pct
                            updateDeckSepState(
                                deck,
                                DeckSeparationProgress(
                                    isSeparating = true,
                                    progress = frac,
                                    label = "Separating Stems with Neural AI... $pct%"
                                )
                            )
                        }
                    }
                )

                if (isExitingAndWiping || engine !== activeEngine) {
                    sepResult.getOrNull()?.let { s ->
                        runCatching { s.vocalsFile.delete() }
                        runCatching { s.drumsFile.delete() }
                        runCatching { s.harmonicsFile.delete() }
                    }
                    return@launch
                }

                val stems = sepResult.getOrNull()
                if (stems != null) {
                    if (attachedProgressively) {
                        activeEngine.updateNeuralReadyFrames(
                            deck = deck,
                            readyFrames = stems.totalFrames,
                            expectedGeneration = expectedGen
                        )
                        activeEngine.setStatusMessage("Neural 3-Stem AI active on ${deck.label}")
                    } else {
                        val attached = withContext(Dispatchers.IO) {
                            activeEngine.attachNeuralThreeStems(
                                deck = deck,
                                vocFile = stems.vocalsFile,
                                drmFile = stems.drumsFile,
                                hrmFile = stems.harmonicsFile,
                                frames = stems.totalFrames,
                                expectedGeneration = expectedGen,
                                initialReadyFrames = stems.totalFrames
                            )
                        }
                        if (attached) {
                            activeEngine.setStatusMessage("Neural 3-Stem AI active on ${deck.label}")
                        } else {
                            runCatching { stems.vocalsFile.delete() }
                            runCatching { stems.drumsFile.delete() }
                            runCatching { stems.harmonicsFile.delete() }
                        }
                    }
                } else {
                    if (attachedProgressively) {
                        activeEngine.clearNeuralThreeStems(deck, expectedGeneration = expectedGen)
                    }
                    val err = sepResult.exceptionOrNull()?.message?.take(64) ?: "fallback to STFT"
                    activeEngine.setStatusMessage("Using real-time STFT stems ($err)")
                }
            } catch (ce: CancellationException) {
                activeEngine.clearNeuralThreeStems(deck, expectedGeneration = expectedGen)
                throw ce
            } catch (t: Throwable) {
                activeEngine.clearNeuralThreeStems(deck, expectedGeneration = expectedGen)
                if (!activeSep.hasActiveOrPendingTasks()) {
                    activeSep.closeNativeHandles()
                }
                val reason = t.message?.take(48) ?: t::class.java.simpleName
                activeEngine.setStatusMessage("Neural AI fallback ($reason) — STFT stems active")
            } finally {
                if (!isExitingAndWiping && engine === activeEngine) {
                    updateDeckSepState(deck, DeckSeparationProgress())
                }
            }
        }

        if (deck == MixerDeckId.DECK_A) {
            deckASepJob = job
        } else {
            deckBSepJob = job
        }
    }

    // --- YouTube Audio Search, Instagram Notes Recommendations, Saved/Recent & Tap-to-Preview ---

    fun onYouTubeSearchOpened() {
        if (isExitingAndWiping) return
        viewModelScope.launch {
            ensureLocalTrackListsLoaded()
            if (youtubeQuery.isBlank()) {
                loadActiveYouTubeTabTracks()
            } else {
                syncSnapshot()
            }
        }
    }

    fun onYouTubeSearchClosed() {
        stopAndReleaseYouTubePreview()
    }

    fun selectYouTubeTab(tab: YouTubeSearchTab) {
        if (isExitingAndWiping) return
        youtubeActiveTab = tab
        youtubeQuery = ""
        youtubeSearchJob?.cancel()
        youtubeError = null
        expandedPlaylistId = null
        viewModelScope.launch {
            ensureLocalTrackListsLoaded()
            loadActiveYouTubeTabTracks()
        }
    }

    fun togglePlaylistExpand(track: YouTubeAudioTrack) {
        if (isExitingAndWiping || !track.isPlaylist) return
        if (expandedPlaylistId == track.id) {
            expandedPlaylistId = null
            syncSnapshot()
            return
        }
        expandedPlaylistId = track.id
        if (expandedPlaylistTracks.containsKey(track.id)) {
            syncSnapshot()
            return
        }

        val app = getApplication<Application>()
        if (YouTubeAudioSearchClient.testPlaylistTracksOverride == null &&
            !YouTubeAudioSearchClient.isNetworkAvailable(app)
        ) {
            isOffline = true
            youtubeError = "Offline — connect to expand playlist tracklist"
            syncSnapshot()
            return
        }

        isOffline = false
        loadingPlaylistIds = loadingPlaylistIds + track.id
        syncSnapshot()

        playlistExpandJob = viewModelScope.launch {
            try {
                val children = YouTubeAudioSearchClient.fetchPlaylistTracks(track)
                if (isExitingAndWiping) return@launch
                val updatedMap = LinkedHashMap<String, List<YouTubeAudioTrack>>(expandedPlaylistTracks.size + 1)
                for ((k, v) in expandedPlaylistTracks) {
                    if (k != track.id) updatedMap[k] = v
                }
                while (updatedMap.size >= MAX_CACHED_PLAYLISTS) {
                    val oldestKey = updatedMap.keys.firstOrNull() ?: break
                    updatedMap.remove(oldestKey)
                }
                updatedMap[track.id] = children
                expandedPlaylistTracks = updatedMap
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (!isExitingAndWiping) {
                    expandedPlaylistTracks = expandedPlaylistTracks + (track.id to emptyList())
                }
            } finally {
                if (!isExitingAndWiping) {
                    loadingPlaylistIds = loadingPlaylistIds - track.id
                    syncSnapshot()
                }
            }
        }
    }

    fun toggleSaveYouTubeTrack(track: YouTubeAudioTrack) {
        if (isExitingAndWiping) return
        viewModelScope.launch {
            ensureLocalTrackListsLoaded()
            val current = savedYouTubeTracks
            val exists = current.any { it.id == track.id }
            val updated = if (exists) {
                current.filterNot { it.id == track.id }
            } else {
                (listOf(track) + current.filterNot { it.id == track.id }).take(MAX_LOCAL_TRACK_HISTORY)
            }
            savedYouTubeTracks = updated
            youtubeSavedIds = updated.mapTo(HashSet(updated.size)) { it.id }
            if (youtubeActiveTab == YouTubeSearchTab.SAVED && youtubeQuery.isBlank()) {
                youtubeResults = updated
                youtubeError = null
            }
            syncSnapshot()
            withContext(Dispatchers.IO) {
                writeTracksJsonFile(savedTracksFile(), updated)
            }
        }
    }

    private fun recordRecentYouTubeTrack(track: YouTubeAudioTrack) {
        if (isExitingAndWiping) return
        viewModelScope.launch {
            ensureLocalTrackListsLoaded()
            val updated = (listOf(track) + recentYouTubeTracks.filterNot { it.id == track.id })
                .take(MAX_LOCAL_TRACK_HISTORY)
            recentYouTubeTracks = updated
            if (youtubeActiveTab == YouTubeSearchTab.RECENT && youtubeQuery.isBlank()) {
                youtubeResults = updated
            }
            syncSnapshot()
            withContext(Dispatchers.IO) {
                writeTracksJsonFile(recentTracksFile(), updated)
            }
        }
    }

    private suspend fun ensureLocalTrackListsLoaded() {
        if (localListsLoaded) return
        val (saved, recent) = withContext(Dispatchers.IO) {
            readTracksJsonFile(savedTracksFile()) to readTracksJsonFile(recentTracksFile())
        }
        savedYouTubeTracks = saved
        recentYouTubeTracks = recent
        youtubeSavedIds = saved.mapTo(HashSet(saved.size)) { it.id }
        localListsLoaded = true
    }

    private fun loadActiveYouTubeTabTracks() {
        val tab = youtubeActiveTab
        youtubeSearchJob?.cancel()
        when (tab) {
            YouTubeSearchTab.SAVED -> {
                isSearchingYouTube = false
                youtubeResults = savedYouTubeTracks
                youtubeError = null
                syncSnapshot()
                return
            }
            YouTubeSearchTab.RECENT -> {
                isSearchingYouTube = false
                youtubeResults = recentYouTubeTracks
                youtubeError = null
                syncSnapshot()
                return
            }
            YouTubeSearchTab.FOR_YOU, YouTubeSearchTab.TRENDING -> {
                val app = getApplication<Application>()
                if (YouTubeAudioSearchClient.testRecommendationOverride == null &&
                    !YouTubeAudioSearchClient.isNetworkAvailable(app)
                ) {
                    isOffline = true
                    isSearchingYouTube = false
                    youtubeResults = emptyList()
                    youtubeError = "Offline — Saved & Recent lists or Local Dual-Deck remain ready"
                    syncSnapshot()
                    return
                }
                isOffline = false
                isSearchingYouTube = true
                youtubeError = null
                syncSnapshot()
                youtubeSearchJob = viewModelScope.launch {
                    val result = YouTubeAudioSearchClient.fetchRecommendations(tab)
                    if (youtubeActiveTab != tab || youtubeQuery.isNotBlank() || isExitingAndWiping) {
                        return@launch
                    }
                    isSearchingYouTube = false
                    result.onSuccess { tracks ->
                        youtubeResults = tracks
                        youtubeError = if (tracks.isEmpty()) "No ${tab.label} tracks available right now" else null
                        isOffline = false
                    }.onFailure { err ->
                        isOffline = !YouTubeAudioSearchClient.isNetworkAvailable(app)
                        youtubeError = if (isOffline) {
                            "Offline — Local Dual-Deck & Live DJ FX remain ready"
                        } else {
                            "Could not load ${tab.label} (${err.message?.take(56) ?: "unreachable"})"
                        }
                    }
                    syncSnapshot()
                }
            }
        }
    }

    fun togglePreviewYouTubeTrack(track: YouTubeAudioTrack) {
        if (isExitingAndWiping) return
        if (track.isPlaylist) {
            togglePlaylistExpand(track)
            return
        }
        if (youtubePreviewTrack?.id == track.id && !isYouTubePreviewLoading) {
            toggleYouTubePreviewPlayPause()
            return
        }
        // Fast chapter jump when another chapter from the same jukebox video is already buffered
        if (youtubePreviewTrack?.videoUrl == track.videoUrl && !isYouTubePreviewLoading) {
            val activePlayer = synchronized(previewPlayerLock) { previewMediaPlayer }
            if (activePlayer != null) {
                val seekMs = (track.startTimeSec.toLong() * 1000L)
                    .coerceIn(0L, Int.MAX_VALUE.toLong())
                    .toInt()
                val jumped = runCatching {
                    activePlayer.seekTo(seekMs)
                    if (!activePlayer.isPlaying) activePlayer.start()
                    true
                }.getOrDefault(false)
                if (jumped) {
                    recordRecentYouTubeTrack(track)
                    youtubePreviewTrack = track
                    isYouTubePreviewPlaying = true
                    youtubePreviewError = null
                    syncSnapshot()
                    return
                }
            }
        }
        stopAndReleaseYouTubePreview(sync = false)
        val app = getApplication<Application>()
        if (!YouTubeAudioSearchClient.isNetworkAvailable(app)) {
            isOffline = true
            youtubePreviewTrack = track
            isYouTubePreviewLoading = false
            isYouTubePreviewPlaying = false
            youtubePreviewError = "Offline — connect to preview audio"
            syncSnapshot()
            return
        }

        recordRecentYouTubeTrack(track)
        youtubePreviewTrack = track
        isYouTubePreviewLoading = true
        isYouTubePreviewPlaying = false
        youtubePreviewError = null
        syncSnapshot()

        youtubePreviewJob = viewModelScope.launch {
            try {
                val resolved = YouTubeAudioSearchClient.resolveAudioStream(track.videoUrl).getOrNull()
                if (isExitingAndWiping || youtubePreviewTrack?.id != track.id) return@launch

                val startedDirect = if (resolved != null) {
                    withContext(Dispatchers.IO) {
                        prepareAndStartPreviewPlayer(
                            app = app,
                            track = track,
                            streamUrl = resolved.url,
                            userAgent = resolved.userAgent,
                            localFile = null
                        )
                    }
                } else {
                    false
                }
                if (isExitingAndWiping || youtubePreviewTrack?.id != track.id) {
                    if (startedDirect) stopAndReleaseYouTubePreview(sync = false)
                    return@launch
                }
                if (startedDirect) {
                    isYouTubePreviewLoading = false
                    isYouTubePreviewPlaying = true
                    youtubePreviewError = null
                    syncSnapshot()
                    return@launch
                }

                // Fallback: download into bounded temp preview file via hardened VideoPlayback POST protocol
                val previewFile = YouTubeAudioSearchClient.resolveAndDownloadAudioToCacheFile(
                    videoUrl = track.videoUrl,
                    cacheDir = app.cacheDir,
                    deckPrefix = "mixer_preview"
                ).getOrNull()
                if (isExitingAndWiping || youtubePreviewTrack?.id != track.id) {
                    previewFile?.let { runCatching { it.delete() } }
                    return@launch
                }
                if (previewFile == null) {
                    isYouTubePreviewLoading = false
                    isYouTubePreviewPlaying = false
                    youtubePreviewError = "Preview unavailable — tap Load 1 or Load 2"
                    syncSnapshot()
                    return@launch
                }
                val startedLocal = withContext(Dispatchers.IO) {
                    prepareAndStartPreviewPlayer(
                        app = app,
                        track = track,
                        streamUrl = null,
                        userAgent = null,
                        localFile = previewFile
                    )
                }
                if (isExitingAndWiping || youtubePreviewTrack?.id != track.id) {
                    stopAndReleaseYouTubePreview(sync = false)
                    return@launch
                }
                isYouTubePreviewLoading = false
                isYouTubePreviewPlaying = startedLocal
                youtubePreviewError = if (startedLocal) null else "Preview unavailable — tap Load 1 or Load 2"
                syncSnapshot()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (!isExitingAndWiping && youtubePreviewTrack?.id == track.id) {
                    isYouTubePreviewLoading = false
                    isYouTubePreviewPlaying = false
                    youtubePreviewError = "Preview unavailable — tap Load 1 or Load 2"
                    syncSnapshot()
                }
            }
        }
    }

    private fun prepareAndStartPreviewPlayer(
        app: Application,
        track: YouTubeAudioTrack,
        streamUrl: String?,
        userAgent: String?,
        localFile: File?
    ): Boolean {
        var player: MediaPlayer? = null
        return try {
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                if (localFile != null) {
                    setDataSource(localFile.absolutePath)
                } else if (streamUrl != null) {
                    val headers = mapOf(
                        "User-Agent" to (userAgent?.takeIf { it.isNotBlank() } ?: YouTubeAudioSearchClient.USER_AGENT)
                    )
                    setDataSource(app, Uri.parse(streamUrl), headers)
                } else {
                    return false
                }
                setOnCompletionListener {
                    if (youtubePreviewTrack?.id == track.id) {
                        isYouTubePreviewPlaying = false
                        syncSnapshot()
                    }
                }
                setOnErrorListener { _, _, _ ->
                    if (youtubePreviewTrack?.id == track.id) {
                        isYouTubePreviewPlaying = false
                        isYouTubePreviewLoading = false
                        syncSnapshot()
                    }
                    true
                }
                prepare()
                if (track.startTimeSec > 0) {
                    val seekMs = (track.startTimeSec.toLong() * 1000L)
                        .coerceIn(0L, Int.MAX_VALUE.toLong())
                        .toInt()
                    runCatching { seekTo(seekMs) }
                }
            }
            if (isExitingAndWiping || youtubePreviewTrack?.id != track.id) {
                runCatching { player.release() }
                localFile?.let { runCatching { it.delete() } }
                return false
            }
            synchronized(previewPlayerLock) {
                previewMediaPlayer?.let { old ->
                    runCatching { old.stop() }
                    runCatching { old.release() }
                }
                previewTempFile?.let { oldFile ->
                    if (oldFile != localFile) runCatching { oldFile.delete() }
                }
                previewMediaPlayer = player
                previewTempFile = localFile
            }
            player.start()
            true
        } catch (_: Throwable) {
            runCatching { player?.release() }
            localFile?.let { runCatching { it.delete() } }
            false
        }
    }

    fun toggleYouTubePreviewPlayPause() {
        val track = youtubePreviewTrack ?: return
        if (isYouTubePreviewLoading) return
        val player = synchronized(previewPlayerLock) { previewMediaPlayer }
        if (player == null) {
            togglePreviewYouTubeTrack(track)
            return
        }
        runCatching {
            if (player.isPlaying) {
                player.pause()
                isYouTubePreviewPlaying = false
            } else {
                player.start()
                isYouTubePreviewPlaying = true
            }
        }.onFailure {
            isYouTubePreviewPlaying = false
        }
        syncSnapshot()
    }

    fun stopAndReleaseYouTubePreview(sync: Boolean = true) {
        youtubePreviewJob?.cancel()
        youtubePreviewJob = null
        val playerToRelease: MediaPlayer?
        val fileToDelete: File?
        synchronized(previewPlayerLock) {
            playerToRelease = previewMediaPlayer
            previewMediaPlayer = null
            fileToDelete = previewTempFile
            previewTempFile = null
        }
        if (playerToRelease != null) {
            runCatching { if (playerToRelease.isPlaying) playerToRelease.stop() }
            runCatching { playerToRelease.reset() }
            runCatching { playerToRelease.release() }
        }
        if (fileToDelete != null) {
            runCatching { fileToDelete.delete() }
        }
        youtubePreviewTrack = null
        isYouTubePreviewLoading = false
        isYouTubePreviewPlaying = false
        youtubePreviewError = null
        if (sync) syncSnapshot()
    }

    fun updateYouTubeQuery(query: String) {
        youtubeQuery = query.take(120)
        syncSnapshot()
    }

    fun searchYouTube(query: String = youtubeQuery) {
        val trimmed = query.trim().take(120)
        youtubeQuery = trimmed
        youtubeSearchJob?.cancel()
        expandedPlaylistId = null
        if (trimmed.isEmpty()) {
            loadActiveYouTubeTabTracks()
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
        expandedPlaylistId = null
        isSearchingYouTube = false
        youtubeError = null
        loadActiveYouTubeTabTracks()
    }

    fun loadYouTubeTrack(
        deck: MixerDeckId,
        track: YouTubeAudioTrack,
        onLoaded: () -> Unit = {}
    ) {
        stopAndReleaseYouTubePreview(sync = false)
        recordRecentYouTubeTrack(track)
        val activeEngine = engine ?: return
        val app = getApplication<Application>()
        if (!YouTubeAudioSearchClient.isNetworkAvailable(app)) {
            isOffline = true
            youtubeError = "Offline — connect to load YouTube audio or pick a local file"
            activeEngine.setStatusMessage("Offline: cannot load \"${track.title}\"")
            syncSnapshot()
            return
        }
        cancelSeparationJob(deck)
        if (deck == MixerDeckId.DECK_A) {
            deckALoadJob?.cancel()
        } else {
            deckBLoadJob?.cancel()
        }
        isOffline = false
        youtubeError = null
        resolvingYouTubeTrackId = track.id
        activeEngine.markDeckLoading(deck, true)
        activeEngine.setStatusMessage("Extracting YouTube audio for \"${track.title}\"...")
        syncSnapshot()

        val loadJob = viewModelScope.launch {
            var downloadedFile: File? = null
            var finished = false
            try {
                val deckPrefix = "mixer_${deck.name.lowercase()}"
                withContext(Dispatchers.IO) {
                    deleteDeckYouTubeCacheFiles(deck)
                }

                val downloadResult = YouTubeAudioSearchClient.resolveAndDownloadAudioToCacheFile(
                    videoUrl = track.videoUrl,
                    cacheDir = app.cacheDir,
                    deckPrefix = deckPrefix,
                    onPhaseChanged = { phase ->
                        if (phase == "downloading" && engine === activeEngine && !isExitingAndWiping) {
                            activeEngine.setStatusMessage("Downloading \"${track.title}\" onto ${deck.label}...")
                            syncSnapshot()
                        }
                    }
                )
                downloadedFile = downloadResult.getOrNull()
                if (isExitingAndWiping || engine !== activeEngine) {
                    downloadedFile?.let { runCatching { it.delete() } }
                    downloadedFile = null
                    return@launch
                }
                if (downloadedFile == null) {
                    val reason = downloadResult.exceptionOrNull()?.message?.take(96) ?: "download failed"
                    youtubeError = "Could not download audio for \"${track.title}\": $reason"
                    activeEngine.setStatusMessage("YouTube audio load failed: $reason")
                    return@launch
                }

                activeEngine.setStatusMessage("Decoding \"${track.title}\" onto ${deck.label}...")
                syncSnapshot()

                val label = if (track.artist.isNotBlank()) "${track.title} — ${track.artist}" else track.title
                val localAudioFile = downloadedFile
                val decoded = withContext(Dispatchers.IO) {
                    try {
                        activeEngine.loadTrackFromLocalFile(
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
                if (isExitingAndWiping || engine !== activeEngine) {
                    NeuralStemSeparator.wipeAllMixerTempCacheFiles(app.cacheDir)
                    return@launch
                }
                if (decoded) {
                    if (track.startTimeSec > 0) {
                        activeEngine.seekToMs(deck, track.startTimeSec.toLong() * 1000L)
                    }
                    youtubeError = null
                    publishDeckTrackMetadataForAi(
                        title = track.title,
                        artist = track.artist,
                        isPlaying = activeEngine.hasAnyDeckPlaying()
                    )
                    syncSnapshot()
                    onLoaded()
                    if (neuralStemsEnabled) {
                        launchStemSeparationForDeck(deck)
                    }
                } else {
                    youtubeError = activeEngine.snapshotState().statusMessage
                        ?: "Could not decode YouTube audio stream for \"${track.title}\""
                    syncSnapshot()
                }
            } finally {
                if (downloadedFile != null) {
                    runCatching { downloadedFile.delete() }
                }
                if (resolvingYouTubeTrackId == track.id) {
                    resolvingYouTubeTrackId = null
                }
                if (!finished && !isExitingAndWiping && engine === activeEngine) {
                    activeEngine.markDeckLoading(deck, false)
                    syncSnapshot()
                }
            }
        }
        if (deck == MixerDeckId.DECK_A) {
            deckALoadJob = loadJob
        } else {
            deckBLoadJob = loadJob
        }
    }

    // --- Mode 2: Dual-Deck Parallel PCM Mixer & Platter Hooks ---

    fun loadTrackFromUri(deck: MixerDeckId, uri: Uri) {
        val activeEngine = engine ?: return
        val app = getApplication<Application>()
        cancelSeparationJob(deck)
        if (deck == MixerDeckId.DECK_A) {
            deckALoadJob?.cancel()
        } else {
            deckBLoadJob?.cancel()
        }
        activeEngine.markDeckLoading(deck, true)
        syncSnapshot()
        val job = viewModelScope.launch {
            val displayName = withContext(Dispatchers.IO) {
                deleteDeckYouTubeCacheFiles(deck)
                resolveDisplayName(app, uri)
            }
            val loaded = withContext(Dispatchers.IO) {
                if (isExitingAndWiping || engine !== activeEngine) return@withContext false
                activeEngine.loadTrackFromUri(app, deck, uri, displayName)
            }
            if (isExitingAndWiping || engine !== activeEngine) {
                NeuralStemSeparator.wipeAllMixerTempCacheFiles(app.cacheDir)
                return@launch
            }
            if (loaded) {
                val (parsedTitle, parsedArtist) = parseLocalTrackMetadata(displayName)
                publishDeckTrackMetadataForAi(
                    title = parsedTitle,
                    artist = parsedArtist,
                    isPlaying = activeEngine.hasAnyDeckPlaying()
                )
                syncSnapshot()
                if (neuralStemsEnabled) {
                    launchStemSeparationForDeck(deck)
                }
            } else {
                syncSnapshot()
            }
        }
        if (deck == MixerDeckId.DECK_A) {
            deckALoadJob = job
        } else {
            deckBLoadJob = job
        }
    }

    fun togglePlayPause(deck: MixerDeckId) {
        val activeEngine = engine ?: return
        val current = activeEngine.snapshotState()
        val targetDeckState = if (deck == MixerDeckId.DECK_A) current.deckA else current.deckB
        if (!targetDeckState.isLoaded) return

        val willStartPlayback = !targetDeckState.isPlaying
        if (willStartPlayback && !prepareForegroundPlaybackAndFocus(activeEngine)) {
            syncSnapshot()
            return
        }

        resumeDeckAOnFocusGain = false
        resumeDeckBOnFocusGain = false
        activeEngine.togglePlayPause(deck)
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
        val activeEngine = engine ?: return
        activeEngine.seekToMs(deck, positionMs)
        neuralSeparator?.prioritizePlayheadFrame(deck, activeEngine.getDeckPlayheadFrame(deck))
        syncSnapshot()
    }

    fun scrubRelativeMs(deck: MixerDeckId, deltaMs: Long) {
        val activeEngine = engine ?: return
        activeEngine.scrubRelativeMs(deck, deltaMs)
        neuralSeparator?.prioritizePlayheadFrame(deck, activeEngine.getDeckPlayheadFrame(deck))
        syncSnapshot()
    }

    fun nudgePitchBend(deck: MixerDeckId, bendPercent: Float) {
        engine?.nudgePitchBend(deck, bendPercent)
        syncSnapshot()
    }

    fun setVinylBrake(deck: MixerDeckId, active: Boolean) {
        engine?.setVinylBrake(deck, active)
        syncSnapshot()
    }

    fun setDeckControlMode(deck: MixerDeckId, mode: DeckControlMode) {
        engine?.setDeckControlMode(deck, mode)
        syncSnapshot()
    }

    fun setStemGain(deck: MixerDeckId, slot: SongMixerBetaEngine.StemSlot, gain: Float) {
        engine?.setStemGain(deck, slot, gain)
        onStemAdjustedForCopilot(deck, slot)
        syncSnapshot()
    }

    fun toggleStemMute(deck: MixerDeckId, slot: SongMixerBetaEngine.StemSlot) {
        engine?.toggleStemMute(deck, slot)
        onStemAdjustedForCopilot(deck, slot)
        syncSnapshot()
    }

    fun toggleStemSolo(deck: MixerDeckId, slot: SongMixerBetaEngine.StemSlot) {
        engine?.toggleStemSolo(deck, slot)
        onStemAdjustedForCopilot(deck, slot)
        syncSnapshot()
    }

    // --- 100T AI Remix Copilot: Master Access Toggle, Live EQ+LPF/HPF Sync, Quick Apply & Chat ---

    fun setAiFullAccessEnabled(enabled: Boolean) {
        if (isExitingAndWiping) return
        aiCopilotState = aiCopilotState.copy(aiFullAccessEnabled = enabled)
        val activeEngine = engine
        val manifold = remixCopilotManifold
        if (activeEngine != null && manifold != null) {
            val snap = activeEngine.snapshotState()
            val plan = manifold.solveRemixPlan(snap.deckA, snap.deckB, snap.crossfader)
            if (enabled) {
                activeEngine.applyDeckEqAndFilter(
                    deck = MixerDeckId.DECK_A,
                    eqLowGain = plan.deckATarget.eqLowGain,
                    eqMidGain = plan.deckATarget.eqMidGain,
                    eqHighGain = plan.deckATarget.eqHighGain,
                    filterPosition = plan.deckATarget.filterPosition
                )
                activeEngine.applyDeckEqAndFilter(
                    deck = MixerDeckId.DECK_B,
                    eqLowGain = plan.deckBTarget.eqLowGain,
                    eqMidGain = plan.deckBTarget.eqMidGain,
                    eqHighGain = plan.deckBTarget.eqHighGain,
                    filterPosition = plan.deckBTarget.filterPosition
                )
                activeEngine.setStatusMessage("AI Access ON — Live 100T EQ & Filter Sync active")
                aiCopilotState = aiCopilotState.copy(
                    activeSuggestion = plan,
                    lastAppliedSummary = "Live Sync: ${plan.summary}"
                )
            } else {
                activeEngine.setStatusMessage("AI Access OFF — suggestions only (manual control)")
                aiCopilotState = aiCopilotState.copy(
                    aiDjAutonomousEnabled = false,
                    aiThinkingLine = "",
                    activeSuggestion = plan
                )
            }
        }
        if (!enabled) {
            stopAutonomousAiDjLoopInternal()
            aiCopilotState = aiCopilotState.copy(
                aiFullAccessEnabled = false,
                aiDjAutonomousEnabled = false,
                aiThinkingLine = ""
            )
        }
        syncSnapshot()
    }

    fun toggleAiFullAccessEnabled() {
        setAiFullAccessEnabled(!aiCopilotState.aiFullAccessEnabled)
    }

    /**
     * Dedicated Autonomous 100T AI DJ toggle:
     * - Turning ON requires/enables Master `AI Access: ON`, populates smart musical `C1`–`C4` cues
     *   if empty, and starts a ~4 Hz beat-aware autonomous loop combining the 100T Remix Manifold,
     *   real-time Audio Ears telemetry, `RemixMixCritic` self-training, `C1`–`C4` hot cues, and
     *   `1B`–`8B` beat loops.
     * - Turning OFF (or turning `AI Access` OFF) immediately stops touching all mixer controls.
     */
    fun setAiDjAutonomousEnabled(enabled: Boolean) {
        if (isExitingAndWiping) return
        if (!enabled) {
            stopAutonomousAiDjLoopInternal()
            aiCopilotState = aiCopilotState.copy(
                aiDjAutonomousEnabled = false,
                aiThinkingLine = ""
            )
            engine?.setStatusMessage("Autonomous AI DJ stopped — manual control")
            syncSnapshot()
            return
        }
        val activeEngine = engine
        if (activeEngine != null) {
            if (activeEngine.snapshotState().deckA.isLoaded) {
                activeEngine.populateSmartHotCuesIfEmpty(MixerDeckId.DECK_A)
            }
            if (activeEngine.snapshotState().deckB.isLoaded) {
                activeEngine.populateSmartHotCuesIfEmpty(MixerDeckId.DECK_B)
            }
            val snap = activeEngine.snapshotState()
            aiDjLeadDeck = if (snap.crossfader > 0.15f && snap.deckB.isLoaded) {
                MixerDeckId.DECK_B
            } else {
                MixerDeckId.DECK_A
            }
            activeEngine.setStatusMessage("100T AI DJ Autonomous ON — listening via Audio Ears")
        }
        aiDjTickCounter = 0
        pendingCriticBeforeEars = null
        pendingCriticDueAtMs = 0L
        aiCopilotState = aiCopilotState.copy(
            aiFullAccessEnabled = true,
            aiDjAutonomousEnabled = true,
            aiThinkingLine = "AI DJ Active • Listening via Audio Ears & mapping C1–C4 cues..."
        )
        syncSnapshot()

        if (aiDjLoopJob?.isActive != true) {
            aiDjLoopJob = viewModelScope.launch {
                while (isActive &&
                    !isExitingAndWiping &&
                    aiCopilotState.aiDjAutonomousEnabled &&
                    aiCopilotState.aiFullAccessEnabled
                ) {
                    stepAutonomousAiDjTick(forceCriticEval = false)
                    delay(AI_DJ_TICK_INTERVAL_MS)
                }
            }
        }
    }

    fun toggleAiDjAutonomousEnabled() {
        setAiDjAutonomousEnabled(!aiCopilotState.aiDjAutonomousEnabled)
    }

    private fun stopAutonomousAiDjLoopInternal() {
        aiDjLoopJob?.cancel()
        aiDjLoopJob = null
        pendingCriticBeforeEars = null
        pendingCriticDueAtMs = 0L
    }

    /**
     * Executes one beat-aware autonomous 100T AI DJ thinking cycle (~4 Hz).
     * Also callable directly in unit tests for deterministic verification without sleeps.
     */
    internal fun stepAutonomousAiDjTick(forceCriticEval: Boolean = false) {
        if (isExitingAndWiping) return
        if (!aiCopilotState.aiDjAutonomousEnabled || !aiCopilotState.aiFullAccessEnabled) return
        val activeEngine = engine ?: return
        val manifold = remixCopilotManifold ?: return

        val snap = activeEngine.snapshotState()
        val ears = activeEngine.snapshotAudioEarsTelemetry()
        val nowMs = System.currentTimeMillis()

        // 1. Self-training RemixMixCritic evaluation 1-2s after previous AI mix action
        val beforeEars = pendingCriticBeforeEars
        if (beforeEars != null && (forceCriticEval || nowMs >= pendingCriticDueAtMs)) {
            manifold.critic.evaluateAndTrain(beforeEars, ears)
            pendingCriticBeforeEars = null
            viewModelScope.launch(Dispatchers.IO) {
                manifold.critic.saveToDisk()
            }
        }

        // 2. Auto-populate musical C1-C4 hot cues if any loaded deck has empty cue slots
        if (snap.deckA.isLoaded && snap.deckA.hotCuesMs.any { it == null }) {
            activeEngine.populateSmartHotCuesIfEmpty(MixerDeckId.DECK_A)
        }
        if (snap.deckB.isLoaded && snap.deckB.hotCuesMs.any { it == null }) {
            activeEngine.populateSmartHotCuesIfEmpty(MixerDeckId.DECK_B)
        }

        val leadDeck = aiDjLeadDeck
        val incomingDeck = leadDeck.opposite()
        val bothLoaded = snap.deckA.isLoaded && snap.deckB.isLoaded

        // 3. Beat-sync tempo if loaded decks diverge
        if (bothLoaded && abs(snap.deckA.effectiveBpm - snap.deckB.effectiveBpm) >= 1.2f) {
            activeEngine.syncDeckBpm(incomingDeck)
        }

        // 4. Solve live 100T plan informed by real-time Audio Ears & learned critic weights
        val plan = manifold.solveRemixPlan(
            deckA = snap.deckA,
            deckB = snap.deckB,
            crossfader = snap.crossfader,
            ears = ears
        )

        val tick = aiDjTickCounter++
        val phase = tick % 16
        var thinkingLine: String
        var didMutateMix = false

        when {
            phase == 4 && (snap.deckA.isLoaded || snap.deckB.isLoaded) -> {
                // Engage 4B instrumental loop on lead deck to layer vocals/harmonics smoothly
                activeEngine.setAutoLoopBeats(leadDeck, 4)
                activeEngine.applyDeckEqAndFilter(
                    deck = leadDeck,
                    eqLowGain = 1.0f,
                    eqMidGain = 1.0f,
                    eqHighGain = 1.0f,
                    filterPosition = 0.0f
                )
                if (ears.bassClashScore >= 0.45f && bothLoaded) {
                    val targetLow = (0.58f * manifold.critic.bassCarveWeight).coerceIn(0.38f, 0.68f)
                    val targetHpf = (0.20f * manifold.critic.hpfDepthWeight).coerceIn(0.14f, 0.34f)
                    activeEngine.applyDeckEqAndFilter(
                        deck = incomingDeck,
                        eqLowGain = targetLow,
                        eqMidGain = if (incomingDeck == MixerDeckId.DECK_A) plan.deckATarget.eqMidGain else plan.deckBTarget.eqMidGain,
                        eqHighGain = if (incomingDeck == MixerDeckId.DECK_A) plan.deckATarget.eqHighGain else plan.deckBTarget.eqHighGain,
                        filterPosition = targetHpf
                    )
                }
                thinkingLine = "Phrase loop • D${leadDeck.shortLabel} 4B Loop ON → Prepping D${incomingDeck.shortLabel} C2/C4"
                didMutateMix = true
            }

            phase == 8 && (snap.deckA.isLoaded || snap.deckB.isLoaded) -> {
                // Tension buildup roll: 4B -> 2B + rising HPF sweep on outgoing lead deck
                val sweepHpf = (0.20f * manifold.critic.hpfDepthWeight).coerceIn(0.14f, 0.30f)
                activeEngine.setAutoLoopBeats(leadDeck, 2)
                activeEngine.applyDeckEqAndFilter(
                    deck = leadDeck,
                    eqLowGain = 0.78f,
                    eqMidGain = 1.02f,
                    eqHighGain = 1.05f,
                    filterPosition = sweepHpf
                )
                thinkingLine = "Tension buildup • D${leadDeck.shortLabel} 2B Loop + HPF +${(sweepHpf * 100f).toInt()}% → Cueing D${incomingDeck.shortLabel} C4"
                didMutateMix = true
            }

            phase == 10 && (snap.deckA.isLoaded || snap.deckB.isLoaded) -> {
                // Tight 1B roll right before drop
                val peakHpf = (0.30f * manifold.critic.hpfDepthWeight).coerceIn(0.22f, 0.40f)
                activeEngine.setAutoLoopBeats(leadDeck, 1)
                activeEngine.applyDeckEqAndFilter(
                    deck = leadDeck,
                    eqLowGain = 0.65f,
                    eqMidGain = 1.04f,
                    eqHighGain = 1.08f,
                    filterPosition = peakHpf
                )
                thinkingLine = "Drop roll • D${leadDeck.shortLabel} 1B Loop + HPF +${(peakHpf * 100f).toInt()}% → Dropping D${incomingDeck.shortLabel} C4"
                didMutateMix = true
            }

            phase == 12 && (snap.deckA.isLoaded || snap.deckB.isLoaded) -> {
                // Release loop, auto-reset filters cleanly to 0.0 (zero stuck walkie-talkie filter!), drop into C4!
                activeEngine.setAutoLoopBeats(leadDeck, 0)
                activeEngine.applyDeckEqAndFilter(leadDeck, 1.0f, 1.0f, 1.0f, 0.0f)
                if (bothLoaded) {
                    activeEngine.setAutoLoopBeats(incomingDeck, 0)
                    activeEngine.applyDeckEqAndFilter(incomingDeck, 1.04f, 1.02f, 1.02f, 0.0f)
                    val jumped = activeEngine.jumpToHotCueIfSet(incomingDeck, 3) ||
                        activeEngine.jumpToHotCueIfSet(incomingDeck, 1)
                    val nextCf = if (incomingDeck == MixerDeckId.DECK_B) 0.45f else -0.45f
                    activeEngine.setCrossfader(nextCf)
                    aiDjLeadDeck = incomingDeck
                    thinkingLine = if (jumped) {
                        "Drop released • D${leadDeck.shortLabel} Loop OFF + FLT 0% → Dropped D${incomingDeck.shortLabel} C4"
                    } else {
                        "Drop released • D${leadDeck.shortLabel} Loop OFF → Gliding to D${incomingDeck.shortLabel}"
                    }
                } else {
                    activeEngine.jumpToHotCueIfSet(leadDeck, 3)
                    thinkingLine = "Drop released • D${leadDeck.shortLabel} Loop OFF + FLT 0% → C4 Drop"
                }
                didMutateMix = true
            }

            ears.bassClashScore >= 0.45f -> {
                // Heard strong sub-bass clash: carve incoming deck LOW + gentle HPF
                val targetLow = (0.58f * manifold.critic.bassCarveWeight).coerceIn(0.38f, 0.68f)
                val targetHpf = (0.20f * manifold.critic.hpfDepthWeight).coerceIn(0.14f, 0.34f)
                activeEngine.applyDeckEqAndFilter(
                    deck = incomingDeck,
                    eqLowGain = targetLow,
                    eqMidGain = if (incomingDeck == MixerDeckId.DECK_A) plan.deckATarget.eqMidGain else plan.deckBTarget.eqMidGain,
                    eqHighGain = if (incomingDeck == MixerDeckId.DECK_A) plan.deckATarget.eqHighGain else plan.deckBTarget.eqHighGain,
                    filterPosition = targetHpf
                )
                thinkingLine = String.format(
                    Locale.US,
                    "Heard bass clash (%.2f) • Carving D%s LOW + HPF → Protecting sub",
                    ears.bassClashScore,
                    incomingDeck.shortLabel
                )
                didMutateMix = true
            }

            ears.vocalClashScore >= 0.45f -> {
                // Heard competing vocals: duck incoming VOC & carve MID pocket, keeping filters neutral (0.0)
                val incomingTarget = if (incomingDeck == MixerDeckId.DECK_A) plan.deckATarget else plan.deckBTarget
                activeEngine.applyDeckRemixSettings(
                    deck = incomingDeck,
                    settings = incomingTarget.copy(
                        vocalsGain = (0.18f * manifold.critic.vocalDuckWeight).coerceIn(0.0f, 0.30f),
                        eqMidGain = (0.74f * manifold.critic.midPocketWeight).coerceIn(0.55f, 0.84f),
                        filterPosition = 0.0f
                    ),
                    applyStems = true,
                    applyEqAndFilter = true
                )
                thinkingLine = String.format(
                    Locale.US,
                    "Heard vocal clash (%.2f) • Ducking D%s VOC + MID pocket",
                    ears.vocalClashScore,
                    incomingDeck.shortLabel
                )
                didMutateMix = true
            }

            else -> {
                // Smooth crossfader glide & headroom guard between phrase cues
                if (ears.clipRiskScore >= 0.55f) {
                    activeEngine.applyDeckEqAndFilter(
                        deck = incomingDeck,
                        eqLowGain = 0.86f,
                        eqMidGain = 0.90f,
                        eqHighGain = 0.94f,
                        filterPosition = 0.0f
                    )
                    didMutateMix = true
                    thinkingLine = String.format(
                        Locale.US,
                        "Headroom guard (pk %.2f) • Trimming D%s for zero clipping",
                        ears.masterPeak,
                        incomingDeck.shortLabel
                    )
                } else {
                    val targetCf = if (bothLoaded) {
                        if (aiDjLeadDeck == MixerDeckId.DECK_A) -0.15f else 0.15f
                    } else {
                        snap.crossfader
                    }
                    val step = (targetCf - snap.crossfader) * (0.20f / manifold.critic.crossfadeSmoothWeight).coerceIn(0.10f, 0.30f)
                    if (abs(step) > 0.01f) {
                        activeEngine.setCrossfader((snap.crossfader + step).coerceIn(-1f, 1f))
                    }
                    thinkingLine = String.format(
                        Locale.US,
                        "Ears Live • Bass %.2f Voc %.2f Mud %.2f • Next: D%s C4",
                        ears.bassClashScore,
                        ears.vocalClashScore,
                        ears.mudScore,
                        incomingDeck.shortLabel
                    )
                }
            }
        }

        if (didMutateMix && pendingCriticBeforeEars == null) {
            pendingCriticBeforeEars = ears
            pendingCriticDueAtMs = nowMs + 1_500L
        }

        aiCopilotState = aiCopilotState.copy(
            earsTelemetry = ears,
            aiThinkingLine = thinkingLine,
            activeSuggestion = plan,
            trainingEpisodes = manifold.critic.trainingEpisodes,
            lastMixQualityScore = manifold.critic.lastQualityScore
        )
        syncSnapshot()
    }

    fun setCopilotFloatingBoxExpanded(expanded: Boolean) {
        if (isExitingAndWiping) return
        aiCopilotState = aiCopilotState.copy(isFloatingBoxExpanded = expanded)
        if (expanded && aiCopilotState.activeSuggestion == null) {
            refreshCopilotSuggestion()
        }
        syncSnapshot()
    }

    fun toggleCopilotFloatingBoxExpanded() {
        setCopilotFloatingBoxExpanded(!aiCopilotState.isFloatingBoxExpanded)
    }

    fun setCopilotChatOpen(open: Boolean) {
        if (isExitingAndWiping) return
        aiCopilotState = aiCopilotState.copy(
            isFloatingBoxExpanded = if (open) true else aiCopilotState.isFloatingBoxExpanded,
            isChatOpen = open
        )
        syncSnapshot()
    }

    fun toggleCopilotChatOpen() {
        setCopilotChatOpen(!aiCopilotState.isChatOpen)
    }

    fun refreshCopilotSuggestion(
        changedDeck: MixerDeckId? = null,
        changedSlot: SongMixerBetaEngine.StemSlot? = null
    ) {
        if (isExitingAndWiping) return
        val activeEngine = engine ?: return
        val manifold = remixCopilotManifold ?: return
        val snap = activeEngine.snapshotState()
        val plan = manifold.solveRemixPlan(
            deckA = snap.deckA,
            deckB = snap.deckB,
            crossfader = snap.crossfader,
            changedDeck = changedDeck,
            changedSlot = changedSlot
        )
        aiCopilotState = aiCopilotState.copy(
            isManifoldReady = manifold.isReady,
            manifoldMappedBytes = manifold.mappedBytes,
            activeSuggestion = plan
        )
        syncSnapshot()
    }

    fun applyCopilotQuickAction(action: RemixQuickAction) {
        val activeEngine = engine ?: return
        if (isExitingAndWiping) return
        activeEngine.applyDeckRemixSettings(
            deck = MixerDeckId.DECK_A,
            settings = action.deckATarget,
            applyStems = action.applyStems,
            applyEqAndFilter = action.applyEqAndFilter
        )
        activeEngine.applyDeckRemixSettings(
            deck = MixerDeckId.DECK_B,
            settings = action.deckBTarget,
            applyStems = action.applyStems,
            applyEqAndFilter = action.applyEqAndFilter
        )
        action.crossfaderTarget?.let { xf ->
            activeEngine.setCrossfader(xf)
        }
        action.syncBpmTargetDeck?.let { syncDeck ->
            val snap = activeEngine.snapshotState()
            if (snap.deckA.isLoaded && snap.deckB.isLoaded) {
                activeEngine.syncDeckBpm(syncDeck)
            }
        }
        activeEngine.setStatusMessage("100T Copilot Applied: ${action.label}")
        val snapAfter = activeEngine.snapshotState()
        val refreshed = remixCopilotManifold?.solveRemixPlan(
            snapAfter.deckA,
            snapAfter.deckB,
            snapAfter.crossfader
        )
        aiCopilotState = aiCopilotState.copy(
            lastAppliedSummary = "${action.label}: ${action.shortSummary}",
            activeSuggestion = refreshed ?: aiCopilotState.activeSuggestion
        )
        syncSnapshot()
    }

    fun applyCopilotPlan(plan: RemixSuggestionPlan, applyStems: Boolean = true) {
        val activeEngine = engine ?: return
        if (isExitingAndWiping) return
        activeEngine.applyDeckRemixSettings(
            deck = MixerDeckId.DECK_A,
            settings = plan.deckATarget,
            applyStems = applyStems,
            applyEqAndFilter = true
        )
        activeEngine.applyDeckRemixSettings(
            deck = MixerDeckId.DECK_B,
            settings = plan.deckBTarget,
            applyStems = applyStems,
            applyEqAndFilter = true
        )
        plan.crossfaderTarget?.let { xf ->
            activeEngine.setCrossfader(xf)
        }
        plan.syncBpmTargetDeck?.let { syncDeck ->
            val snap = activeEngine.snapshotState()
            if (snap.deckA.isLoaded && snap.deckB.isLoaded) {
                activeEngine.syncDeckBpm(syncDeck)
            }
        }
        activeEngine.setStatusMessage("100T Copilot Applied: ${plan.archetypeLabel}")
        aiCopilotState = aiCopilotState.copy(
            lastAppliedSummary = "Applied ${plan.archetypeLabel}",
            activeSuggestion = plan
        )
        syncSnapshot()
    }

    fun sendCopilotChatMessage(rawPrompt: String) {
        val clean = rawPrompt.trim()
        if (clean.isEmpty() || isExitingAndWiping) return
        val activeEngine = engine ?: return
        val manifold = remixCopilotManifold ?: return

        val userMsg = MixerAiChatMessage(
            id = "u_${++aiChatMsgCounter}",
            isFromUser = true,
            text = clean
        )
        val snap = activeEngine.snapshotState()
        val resolution = manifold.parseRemixChatPrompt(
            rawPrompt = clean,
            deckA = snap.deckA,
            deckB = snap.deckB,
            crossfader = snap.crossfader
        )
        val autoApply = aiCopilotState.aiFullAccessEnabled
        if (autoApply) {
            activeEngine.applyDeckRemixSettings(
                deck = MixerDeckId.DECK_A,
                settings = resolution.plan.deckATarget,
                applyStems = true,
                applyEqAndFilter = true
            )
            activeEngine.applyDeckRemixSettings(
                deck = MixerDeckId.DECK_B,
                settings = resolution.plan.deckBTarget,
                applyStems = true,
                applyEqAndFilter = true
            )
            resolution.plan.crossfaderTarget?.let { activeEngine.setCrossfader(it) }
            resolution.plan.syncBpmTargetDeck?.let { syncDeck ->
                if (snap.deckA.isLoaded && snap.deckB.isLoaded) {
                    activeEngine.syncDeckBpm(syncDeck)
                }
            }
            activeEngine.setStatusMessage("AI Copilot Auto-Applied: ${resolution.plan.archetypeLabel}")
        }

        val aiMsg = MixerAiChatMessage(
            id = "a_${++aiChatMsgCounter}",
            isFromUser = false,
            text = resolution.replyText,
            plan = resolution.plan,
            autoApplied = autoApply
        )
        val updatedHistory = (aiCopilotState.chatHistory + userMsg + aiMsg)
            .takeLast(MAX_AI_CHAT_MESSAGES)
        aiCopilotState = aiCopilotState.copy(
            isFloatingBoxExpanded = true,
            isChatOpen = true,
            activeSuggestion = resolution.plan,
            lastAppliedSummary = if (autoApply) "Auto-Applied: ${resolution.plan.archetypeLabel}" else aiCopilotState.lastAppliedSummary,
            chatHistory = updatedHistory
        )
        syncSnapshot()
    }

    private fun onStemAdjustedForCopilot(
        deck: MixerDeckId,
        slot: SongMixerBetaEngine.StemSlot
    ) {
        val activeEngine = engine ?: return
        val manifold = remixCopilotManifold ?: return
        if (isExitingAndWiping) return
        val snap = activeEngine.snapshotState()
        val ears = activeEngine.snapshotAudioEarsTelemetry()
        val plan = manifold.solveRemixPlan(
            deckA = snap.deckA,
            deckB = snap.deckB,
            crossfader = snap.crossfader,
            changedDeck = deck,
            changedSlot = slot,
            ears = ears
        )
        if (aiCopilotState.aiFullAccessEnabled) {
            activeEngine.applyDeckEqAndFilter(
                deck = MixerDeckId.DECK_A,
                eqLowGain = plan.deckATarget.eqLowGain,
                eqMidGain = plan.deckATarget.eqMidGain,
                eqHighGain = plan.deckATarget.eqHighGain,
                filterPosition = plan.deckATarget.filterPosition
            )
            activeEngine.applyDeckEqAndFilter(
                deck = MixerDeckId.DECK_B,
                eqLowGain = plan.deckBTarget.eqLowGain,
                eqMidGain = plan.deckBTarget.eqMidGain,
                eqHighGain = plan.deckBTarget.eqHighGain,
                filterPosition = plan.deckBTarget.filterPosition
            )
            aiCopilotState = aiCopilotState.copy(
                earsTelemetry = ears,
                activeSuggestion = plan,
                lastAppliedSummary = "Live EQ/Filter Sync: ${plan.summary}"
            )
        } else {
            // Master AI Access is OFF: NEVER mutate either deck's EQ or LPF/HPF automatically.
            aiCopilotState = aiCopilotState.copy(
                earsTelemetry = ears,
                activeSuggestion = plan
            )
        }
    }

    fun setMuteFxEchoEnabled(deck: MixerDeckId, enabled: Boolean) {
        engine?.setMuteFxEchoEnabled(deck, enabled)
        syncSnapshot()
    }

    fun setClassicEqGain(deck: MixerDeckId, slot: SongMixerBetaEngine.EqSlot, gain: Float) {
        engine?.setClassicEqGain(deck, slot, gain)
        syncSnapshot()
    }

    fun setFilterPosition(deck: MixerDeckId, position: Float) {
        engine?.setFilterPosition(deck, position)
        syncSnapshot()
    }

    fun resetFilter(deck: MixerDeckId) {
        engine?.setFilterPosition(deck, 0f)
        syncSnapshot()
    }

    fun setTempoPercent(deck: MixerDeckId, percent: Float) {
        engine?.setTempoPercent(deck, percent)
        syncSnapshot()
    }

    fun resetTempo(deck: MixerDeckId) {
        engine?.setTempoPercent(deck, 0f)
        syncSnapshot()
    }

    fun syncDeckBpm(deck: MixerDeckId) {
        engine?.syncDeckBpm(deck)
        syncSnapshot()
    }

    fun triggerHotCue(deck: MixerDeckId, slotIndex: Int) {
        val activeEngine = engine ?: return
        activeEngine.triggerHotCue(deck, slotIndex)
        neuralSeparator?.prioritizePlayheadFrame(deck, activeEngine.getDeckPlayheadFrame(deck))
        syncSnapshot()
    }

    fun clearHotCue(deck: MixerDeckId, slotIndex: Int) {
        engine?.clearHotCue(deck, slotIndex)
        syncSnapshot()
    }

    fun toggleAutoLoop(deck: MixerDeckId, beats: Int) {
        engine?.toggleAutoLoop(deck, beats)
        syncSnapshot()
    }

    fun setCrossfader(value: Float) {
        engine?.setCrossfader(value)
        syncSnapshot()
    }

    fun setCrossfaderCurve(curve: CrossfaderCurve) {
        engine?.setCrossfaderCurve(curve)
        syncSnapshot()
    }

    fun setAutomixEnabled(enabled: Boolean) {
        engine?.setAutomixEnabled(enabled)
        syncSnapshot()
    }

    fun triggerMixNow() {
        val activeEngine = engine ?: return
        if (!prepareForegroundPlaybackAndFocus(activeEngine)) {
            syncSnapshot()
            return
        }
        resumeDeckAOnFocusGain = false
        resumeDeckBOnFocusGain = false
        activeEngine.triggerMixNow(startAudioLoop = true)
        syncPlaybackServiceAndFocusState()
        syncSnapshot()
        updateTickerState()
    }

    fun pauseDualDeckPlaybackCleanly() {
        val activeEngine = engine ?: return
        if (!activeEngine.hasAnyDeckPlaying() && !hasAudioFocus) return
        resumeDeckAOnFocusGain = false
        resumeDeckBOnFocusGain = false
        activeEngine.setDuckGain(1.0f)
        activeEngine.pauseAllDecks()
        abandonAudioFocus()
        StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
        syncSnapshot()
        updateTickerState()
    }

    /**
     * Full RAM & cache erase when leaving Song Mixer (Beta) via corner Exit, system Back,
     * navigation switch, or disposal:
     * - Cancels active decode, YouTube download, and Neural AI separation coroutines immediately.
     * - Calls `engine?.releaseAndWipeAllMemory()` and sets `engine = null`.
     * - Calls `neuralSeparator?.closeNativeHandles()` and sets `neuralSeparator = null`.
     * - Deletes all temporary `deck_*` and `mixer_*` cache files while preserving `.onnx` models.
     * - Resets `_state.value = SongMixerBetaState()` and unregisters runtime callbacks.
     */
    fun exitAndEraseAllRam() {
        if (isExitingAndWiping) return
        isExitingAndWiping = true
        try {
            if (activeInstance === this) {
                activeInstance = null
            }
            val app = getApplication<Application>()
            stopAndReleaseYouTubePreview(sync = false)
            YouTubeAudioSearchClient.evictThumbnailCache()
            youtubeSearchJob?.cancel()
            youtubeSearchJob = null
            youtubeLoadJob?.cancel()
            youtubeLoadJob = null
            playlistExpandJob?.cancel()
            playlistExpandJob = null
            deckALoadJob?.cancel()
            deckALoadJob = null
            deckBLoadJob?.cancel()
            deckBLoadJob = null
            modelDownloadJob?.cancel()
            modelDownloadJob = null
            prewarmJob?.cancel()
            prewarmJob = null
            copilotInitJob?.cancel()
            copilotInitJob = null
            stopAutonomousAiDjLoopInternal()
            cancelAllSeparationJobs()
            uiTickerJob?.cancel()
            uiTickerJob = null

            hybridMode = HybridMixerMode.DUAL_DECK
            youtubeQuery = ""
            youtubeActiveTab = YouTubeSearchTab.FOR_YOU
            youtubeResults = emptyList()
            savedYouTubeTracks = emptyList()
            recentYouTubeTracks = emptyList()
            youtubeSavedIds = emptySet()
            expandedPlaylistId = null
            expandedPlaylistTracks = emptyMap()
            loadingPlaylistIds = emptySet()
            localListsLoaded = false
            isSearchingYouTube = false
            resolvingYouTubeTrackId = null
            youtubeError = null
            isOffline = false
            isNeuralModelDownloaded = false
            isDownloadingNeuralModel = false
            neuralModelDownloadProgress = 0f
            deckASepState = DeckSeparationProgress()
            deckBSepState = DeckSeparationProgress()
            aiDjTickCounter = 0
            aiDjLeadDeck = MixerDeckId.DECK_A
            aiCopilotState = MixerAiCopilotState()
            resumeDeckAOnFocusGain = false
            resumeDeckBOnFocusGain = false

            val activeManifold = remixCopilotManifold
            remixCopilotManifold = null
            activeManifold?.close()

            val activeSep = neuralSeparator
            neuralSeparator = null
            activeSep?.closeNativeHandles()

            val activeEngine = engine
            engine = null
            activeEngine?.releaseAndWipeAllMemory(extraCacheRoot = app.cacheDir)

            deleteDeckYouTubeCacheFiles(deck = null)
            NeuralStemSeparator.wipeAllMixerTempCacheFiles(app.cacheDir)
            NeuralStemSeparator.wipeAllMixerTempCacheFiles(File(app.cacheDir, "song_mixer_beta"))

            abandonAudioFocus()
            StudioAudioRuntime.onMixerMemoryTrimCallback = null
            StudioAudioRuntime.onBecomingNoisyCallback = null
            StudioAudioRuntime.onServiceStopRequestedCallback = null
            StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
            StudioAudioRuntime.bindAudioSession(0)

            _state.value = SongMixerBetaState()
            System.gc()
        } finally {
            isExitingAndWiping = false
        }
    }

    fun exitAndWipeAllMemory() {
        exitAndEraseAllRam()
    }

    fun stopAll() {
        exitAndEraseAllRam()
    }

    private fun prepareForegroundPlaybackAndFocus(activeEngine: SongMixerBetaEngine): Boolean {
        val app = getApplication<Application>()
        if (!StudioAudioRuntime.isUiForeground.value && !StudioAudioRuntime.isServiceRunning.value) {
            activeEngine.setStatusMessage("Open Studio EQ to start audio playback")
            return false
        }
        StudioAudioService.ensureRunningForForegroundPlayback(app)
        if (!requestAudioFocusIfNeeded()) {
            activeEngine.setStatusMessage("Audio focus unavailable — pause other media first")
            return false
        }
        activeEngine.setDuckGain(1.0f)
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
        val playing = engine?.hasAnyDeckPlaying() == true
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
        val snap = engine?.snapshotState() ?: return "Dual-Deck Console"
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

    private fun buildMergedState(): SongMixerBetaState {
        val activeEngine = engine
        if (activeEngine == null) {
            return SongMixerBetaState(
                mode = hybridMode,
                liveDjFx = StudioAudioRuntime.liveDjFxState.value,
                youtubeQuery = youtubeQuery,
                youtubeActiveTab = youtubeActiveTab,
                youtubeResults = youtubeResults,
                youtubeSavedIds = youtubeSavedIds,
                expandedPlaylistId = expandedPlaylistId,
                expandedPlaylistTracks = expandedPlaylistTracks,
                loadingPlaylistIds = loadingPlaylistIds,
                youtubePreviewTrack = youtubePreviewTrack,
                isYouTubePreviewLoading = isYouTubePreviewLoading,
                isYouTubePreviewPlaying = isYouTubePreviewPlaying,
                youtubePreviewError = youtubePreviewError,
                isSearchingYouTube = isSearchingYouTube,
                resolvingYouTubeTrackId = resolvingYouTubeTrackId,
                youtubeError = youtubeError,
                isOffline = isOffline,
                neuralStemsEnabled = neuralStemsEnabled,
                isNeuralModelDownloaded = isNeuralModelDownloaded,
                isDownloadingNeuralModel = isDownloadingNeuralModel,
                neuralModelDownloadProgress = neuralModelDownloadProgress,
                aiCopilot = aiCopilotState
            )
        }
        val base = activeEngine.snapshotState()
        val sepA = deckASepState
        val sepB = deckBSepState
        return base.copy(
            mode = hybridMode,
            liveDjFx = StudioAudioRuntime.liveDjFxState.value,
            deckA = base.deckA.copy(
                isSeparatingStems = sepA.isSeparating,
                stemSeparationProgress = sepA.progress,
                stemSeparationLabel = sepA.label
            ),
            deckB = base.deckB.copy(
                isSeparatingStems = sepB.isSeparating,
                stemSeparationProgress = sepB.progress,
                stemSeparationLabel = sepB.label
            ),
            youtubeQuery = youtubeQuery,
            youtubeActiveTab = youtubeActiveTab,
            youtubeResults = youtubeResults,
            youtubeSavedIds = youtubeSavedIds,
            expandedPlaylistId = expandedPlaylistId,
            expandedPlaylistTracks = expandedPlaylistTracks,
            loadingPlaylistIds = loadingPlaylistIds,
            youtubePreviewTrack = youtubePreviewTrack,
            isYouTubePreviewLoading = isYouTubePreviewLoading,
            isYouTubePreviewPlaying = isYouTubePreviewPlaying,
            youtubePreviewError = youtubePreviewError,
            isSearchingYouTube = isSearchingYouTube,
            resolvingYouTubeTrackId = resolvingYouTubeTrackId,
            youtubeError = youtubeError,
            isOffline = isOffline,
            neuralStemsEnabled = neuralStemsEnabled,
            isNeuralModelDownloaded = isNeuralModelDownloaded,
            isDownloadingNeuralModel = isDownloadingNeuralModel,
            neuralModelDownloadProgress = neuralModelDownloadProgress,
            aiCopilot = aiCopilotState.copy(
                earsTelemetry = activeEngine.snapshotAudioEarsTelemetry()
            )
        )
    }

    private fun syncSnapshot() {
        if (isExitingAndWiping) return
        _state.value = buildMergedState()
    }

    private fun updateTickerState() {
        val snap = _state.value
        val active = snap.deckA.isPlaying || snap.deckB.isPlaying || snap.isAutomixing
        val uiVisible = StudioAudioRuntime.isUiForeground.value && StudioAudioRuntime.isScreenInteractive.value
        if (active && uiVisible && !isExitingAndWiping) {
            if (uiTickerJob?.isActive == true) return
            uiTickerJob = viewModelScope.launch {
                while (isActive) {
                    delay(100L) // 10 Hz battery-throttled telemetry
                    if (!StudioAudioRuntime.isUiForeground.value || !StudioAudioRuntime.isScreenInteractive.value || isExitingAndWiping) {
                        break
                    }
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

    private fun savedTracksFile(): File =
        File(getApplication<Application>().filesDir, SAVED_TRACKS_FILE_NAME)

    private fun recentTracksFile(): File =
        File(getApplication<Application>().filesDir, RECENT_TRACKS_FILE_NAME)

    private fun readTracksJsonFile(file: File): List<YouTubeAudioTrack> {
        if (!file.exists() || !file.isFile) return emptyList()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            val arr = JSONArray(raw)
            val out = ArrayList<YouTubeAudioTrack>(arr.length().coerceAtMost(MAX_LOCAL_TRACK_HISTORY))
            for (i in 0 until arr.length()) {
                if (out.size >= MAX_LOCAL_TRACK_HISTORY) break
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val title = obj.optString("title").trim()
                val videoUrl = obj.optString("videoUrl").trim()
                if (id.isEmpty() || title.isEmpty() || videoUrl.isEmpty()) continue
                val artist = obj.optString("artist").trim().ifBlank { "YouTube" }
                val durationSec = obj.optInt("durationSec", 0).coerceAtLeast(0)
                val thumb = obj.optString("thumbnailUrl").trim().takeIf { it.isNotEmpty() }
                val playlistId = obj.optString("playlistId").trim().takeIf { it.isNotEmpty() }
                val isPlaylist = obj.optBoolean(
                    "isPlaylist",
                    playlistId != null || durationSec >= YouTubeAudioSearchClient.JUKEBOX_MIN_DURATION_SEC
                )
                val trackCountHint = obj.optInt("trackCountHint", 0).takeIf { it > 0 }
                val startTimeSec = obj.optInt("startTimeSec", 0).coerceAtLeast(0)
                val endTimeSec = obj.optInt("endTimeSec", 0).takeIf { it > startTimeSec }
                out.add(
                    YouTubeAudioTrack(
                        id = id,
                        title = title,
                        artist = artist,
                        durationSec = durationSec,
                        thumbnailUrl = thumb,
                        videoUrl = videoUrl,
                        isPlaylist = isPlaylist,
                        playlistId = playlistId,
                        trackCountHint = trackCountHint,
                        startTimeSec = startTimeSec,
                        endTimeSec = endTimeSec
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun writeTracksJsonFile(file: File, tracks: List<YouTubeAudioTrack>) {
        runCatching {
            val arr = JSONArray()
            for (track in tracks.take(MAX_LOCAL_TRACK_HISTORY)) {
                arr.put(
                    JSONObject().apply {
                        put("id", track.id)
                        put("title", track.title)
                        put("artist", track.artist)
                        put("durationSec", track.durationSec)
                        put("thumbnailUrl", track.thumbnailUrl.orEmpty())
                        put("videoUrl", track.videoUrl)
                        put("isPlaylist", track.isPlaylist)
                        put("playlistId", track.playlistId.orEmpty())
                        put("trackCountHint", track.trackCountHint ?: 0)
                        put("startTimeSec", track.startTimeSec)
                        put("endTimeSec", track.endTimeSec ?: 0)
                    }
                )
            }
            file.writeText(arr.toString(), Charsets.UTF_8)
        }
    }

    private fun deleteDeckYouTubeCacheFiles(deck: MixerDeckId?) {
        val cacheRoot = getApplication<Application>().cacheDir
        val prefixes = if (deck != null) {
            listOf("mixer_${deck.name.lowercase()}.")
        } else {
            listOf("mixer_deck_a.", "mixer_deck_b.", "mixer_preview.")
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
        exitAndEraseAllRam()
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

    companion object {
        private const val MAX_LOCAL_TRACK_HISTORY = 50
        private const val MAX_CACHED_PLAYLISTS = 16
        private const val MAX_AI_CHAT_MESSAGES = 24
        private const val AI_DJ_TICK_INTERVAL_MS = 250L // ~4 Hz beat-aware autonomous AI DJ loop
        private const val SAVED_TRACKS_FILE_NAME = "youtube_saved_tracks.json"
        private const val RECENT_TRACKS_FILE_NAME = "youtube_recent_tracks.json"

        @Volatile
        internal var activeInstance: SongMixerBetaViewModel? = null
    }
}
