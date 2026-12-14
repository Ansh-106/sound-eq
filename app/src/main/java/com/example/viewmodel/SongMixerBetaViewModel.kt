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
import com.example.data.StudioStorageRepository
import com.example.data.YouTubeAudioSearchClient
import com.example.data.YouTubeAudioTrack
import com.example.dsp.NeuralStemSeparator
import com.example.dsp.RemixCopilotManifold100T
import com.example.dsp.SongMixerBetaEngine
import com.example.model.AiDjPhase
import com.example.model.AiDjStyle
import com.example.model.BeatFxDivision
import com.example.model.CrossfaderCurve
import com.example.model.DeckBeatFxType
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
import com.example.model.RemixDeckSettings
import com.example.model.RemixQuickAction
import com.example.model.RemixSuggestionPlan
import com.example.model.SongMixerBetaState
import com.example.model.YouTubeSearchTab
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
import java.io.FileOutputStream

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
    @Volatile private var preferHqMdxModel: Boolean = false
    @Volatile private var isNeuralModelDownloaded: Boolean = false
    @Volatile private var isDownloadingNeuralModel: Boolean = false
    @Volatile private var neuralModelDownloadProgress: Float = 0f
    @Volatile private var deckASepState: DeckSeparationProgress = DeckSeparationProgress()
    @Volatile private var deckBSepState: DeckSeparationProgress = DeckSeparationProgress()
    @Volatile private var isExitingAndWiping: Boolean = false

    @Volatile private var remixCopilotManifold: RemixCopilotManifold100T? = null
    private val storageRepo: StudioStorageRepository by lazy {
        StudioStorageRepository(File(application.filesDir, "studio_eq_data"))
    }
    @Volatile private var byokCloudAiConfig: StudioStorageRepository.ByokCloudAiConfig =
        StudioStorageRepository.ByokCloudAiConfig()
    @Volatile internal var testCloudAiClientOverride: OkHttpClient? = null
    @Volatile internal var testCloudAiBypassNetworkCheck: Boolean = false
    private val cloudAiHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10L, TimeUnit.SECONDS)
            .readTimeout(24L, TimeUnit.SECONDS)
            .writeTimeout(10L, TimeUnit.SECONDS)
            .callTimeout(28L, TimeUnit.SECONDS)
            .dns(YouTubeAudioSearchClient.safePublicDns)
            .addNetworkInterceptor(YouTubeAudioSearchClient.safeRedirectNetworkInterceptor)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    @Volatile private var aiCopilotState: MixerAiCopilotState = MixerAiCopilotState()
    private var aiChatMsgCounter: Int = 0
    @Volatile private var aiDjTickCounter: Int = 0
    @Volatile private var aiDjLeadDeck: MixerDeckId = MixerDeckId.DECK_A
    @Volatile private var aiDjPhase: AiDjPhase = AiDjPhase.LEAD_GROOVE
    @Volatile private var aiDjPhaseStartedAtMs: Long = 0L
    @Volatile private var aiDjPhaseDurationMs: Long = AI_DJ_LEAD_GROOVE_DEFAULT_MS
    @Volatile private var aiDjStyle: AiDjStyle = AiDjStyle.VOCAL_MASHUP
    @Volatile private var aiDjRequestedStyleOverride: AiDjStyle? = null
    private val aiDjStyleHistory: ArrayDeque<AiDjStyle> = ArrayDeque()
    @Volatile private var aiDjCreativeMoveApplied: Boolean = false
    @Volatile private var aiDjTensionSubStage: Int = 0
    @Volatile private var aiDjPhaseCycleCount: Int = 0
    @Volatile private var deckALoopEngagedAtMs: Long = 0L
    @Volatile private var deckAMaxLoopDurationMs: Long = 0L
    @Volatile private var deckALoopCooldownUntilMs: Long = 0L
    @Volatile private var deckBLoopEngagedAtMs: Long = 0L
    @Volatile private var deckBMaxLoopDurationMs: Long = 0L
    @Volatile private var deckBLoopCooldownUntilMs: Long = 0L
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
    private var cloudAiChatJob: Job? = null
    private var cloudAiDjJob: Job? = null
    private var cloudAiQuickActionJob: Job? = null
    private var cloudModelProbeJob: Job? = null
    @Volatile private var lastCloudAiDjSteerMs: Long = 0L
    @Volatile private var cloudAiDjLastPhase: AiDjPhase? = null
    @Volatile private var cachedCloudModelsCacheKey: String = ""
    @Volatile private var cachedCloudModels: List<String> = emptyList()
    @Volatile private var cachedCloudModelsAtMs: Long = 0L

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
        sep.preferHqMdxModel = preferHqMdxModel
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
        refreshByokConfigInternal()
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

    fun setPreferHqMdxModel(enabled: Boolean) {
        if (preferHqMdxModel == enabled) return
        preferHqMdxModel = enabled
        val activeSep = neuralSeparator
        activeSep?.preferHqMdxModel = enabled
        isNeuralModelDownloaded = activeSep?.isModelDownloaded() == true
        if (neuralStemsEnabled) {
            val snap = engine?.snapshotState()
            if (snap != null) {
                if (snap.deckA.isLoaded) {
                    launchStemSeparationForDeck(MixerDeckId.DECK_A)
                }
                if (snap.deckB.isLoaded) {
                    launchStemSeparationForDeck(MixerDeckId.DECK_B)
                }
            }
        }
        engine?.setStatusMessage(
            if (enabled) {
                "Neural Model: HQ (Kim_Vocal_2 MDX-Net)"
            } else {
                "Neural Model: Fast (Upgraded Spleeter)"
            }
        )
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
                if (!activeSep.isRecommendedModelDownloaded()) {
                    if (!YouTubeAudioSearchClient.isNetworkAvailable(app)) {
                        if (!activeSep.isModelDownloaded()) {
                            isOffline = true
                            updateDeckSepState(deck, DeckSeparationProgress())
                            activeEngine.setStatusMessage("Offline — real-time STFT stems active on ${deck.label}")
                            syncSnapshot()
                            return@launch
                        }
                    } else {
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
                            if (activeSep.isRecommendedModelDownloaded()) {
                                Result.success(activeSep.getActiveModelFile())
                            } else {
                                startedModelDownloadHere = true
                                isDownloadingNeuralModel = true
                                neuralModelDownloadProgress = 0f
                                try {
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
                                } finally {
                                    isDownloadingNeuralModel = false
                                }
                            }
                        }
                        if (startedModelDownloadHere) {
                            isDownloadingNeuralModel = false
                        }
                        isNeuralModelDownloaded = activeSep.isModelDownloaded()
                        if (dlResult.isFailure && !activeSep.isModelDownloaded()) {
                            val reason = dlResult.exceptionOrNull()?.message?.take(64) ?: "download failed"
                            updateDeckSepState(deck, DeckSeparationProgress())
                            activeEngine.setStatusMessage("Neural AI unavailable ($reason) — STFT stems active")
                            syncSnapshot()
                            return@launch
                        }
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

        playlistExpandJob?.cancel()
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
            if (!isYouTubePreviewPlaying && engine?.hasAnyDeckPlaying() == true) {
                pauseDualDeckPlaybackCleanly()
            }
            toggleYouTubePreviewPlayPause()
            return
        }
        // Fast chapter jump when another chapter from the same jukebox video is already buffered
        if (youtubePreviewTrack?.videoUrl == track.videoUrl && !isYouTubePreviewLoading) {
            val activePlayer = synchronized(previewPlayerLock) { previewMediaPlayer }
            if (activePlayer != null) {
                if (engine?.hasAnyDeckPlaying() == true) {
                    pauseDualDeckPlaybackCleanly()
                }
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

        if (engine?.hasAnyDeckPlaying() == true) {
            pauseDualDeckPlaybackCleanly()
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

    private fun isCloudAiReadyOnline(): Boolean =
        byokCloudAiConfig.hasApiKey &&
            (testCloudAiClientOverride != null ||
                testCloudAiBypassNetworkCheck ||
                YouTubeAudioSearchClient.isNetworkAvailable(getApplication()))

    fun setAiFullAccessEnabled(enabled: Boolean) {
        if (isExitingAndWiping) return
        val cloudControlling = enabled && byokCloudAiConfig.hasApiKey
        aiCopilotState = aiCopilotState.copy(
            aiFullAccessEnabled = enabled,
            isCloudAiControlling = cloudControlling
        )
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
                activeEngine.setStatusMessage(
                    if (cloudControlling) {
                        "Cloud AI Full Access ON — ${byokCloudAiConfig.effectiveModelName} controls stems, EQ, Beat FX, loops & master"
                    } else {
                        "AI Access ON — Live 100T EQ & Filter Sync active"
                    }
                )
                aiCopilotState = aiCopilotState.copy(
                    activeSuggestion = plan,
                    lastAppliedSummary = "Live Sync: ${plan.summary}"
                )
            } else {
                activeEngine.setStatusMessage("AI Access OFF — suggestions only (manual control)")
                aiCopilotState = aiCopilotState.copy(
                    aiDjAutonomousEnabled = false,
                    isCloudAiControlling = false,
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
                isCloudAiControlling = false,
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
        val nowMs = System.currentTimeMillis()
        resetAiDjStateMachineInternal(nowMs)
        val activeEngine = engine
        if (activeEngine != null) {
            val snap = activeEngine.snapshotState()
            if (snap.deckA.isLoaded) {
                activeEngine.populateSmartHotCuesIfEmpty(MixerDeckId.DECK_A)
                activeEngine.forceDisableAutoLoop(MixerDeckId.DECK_A)
            }
            if (snap.deckB.isLoaded) {
                activeEngine.populateSmartHotCuesIfEmpty(MixerDeckId.DECK_B)
                activeEngine.forceDisableAutoLoop(MixerDeckId.DECK_B)
            }
            aiDjLeadDeck = if (snap.crossfader > 0.15f && snap.deckB.isLoaded) {
                MixerDeckId.DECK_B
            } else {
                MixerDeckId.DECK_A
            }
            activeEngine.setStatusMessage("100T AI DJ Autonomous ON — Lead Groove on D${aiDjLeadDeck.shortLabel}")
        }
        val cloudActive = byokCloudAiConfig.hasApiKey
        aiCopilotState = aiCopilotState.copy(
            aiFullAccessEnabled = true,
            aiDjAutonomousEnabled = true,
            isCloudAiControlling = cloudActive,
            aiDjPhase = aiDjPhase,
            aiDjStyle = aiDjStyle,
            aiThinkingLine = if (cloudActive) {
                "CLOUD AI DJ (${byokCloudAiConfig.effectiveModelName}) • Lead Groove D${aiDjLeadDeck.shortLabel} • Full Mixer Control"
            } else {
                "GROOVE • D${aiDjLeadDeck.shortLabel} Lead playing clean (0 loops) • Next: Creative Mashup"
            }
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
        cloudAiDjJob?.cancel()
        cloudAiDjJob = null
        lastCloudAiDjSteerMs = 0L
        cloudAiDjLastPhase = null
        pendingCriticBeforeEars = null
        pendingCriticDueAtMs = 0L
    }

    private fun resetAiDjStateMachineInternal(nowMs: Long = 0L) {
        aiDjTickCounter = 0
        aiDjPhase = AiDjPhase.LEAD_GROOVE
        aiDjPhaseStartedAtMs = nowMs
        aiDjPhaseDurationMs = AI_DJ_LEAD_GROOVE_DEFAULT_MS
        aiDjStyle = AiDjStyle.VOCAL_MASHUP
        aiDjRequestedStyleOverride = null
        aiDjStyleHistory.clear()
        aiDjCreativeMoveApplied = false
        aiDjTensionSubStage = 0
        aiDjPhaseCycleCount = 0
        deckALoopEngagedAtMs = 0L
        deckAMaxLoopDurationMs = 0L
        deckALoopCooldownUntilMs = 0L
        deckBLoopEngagedAtMs = 0L
        deckBMaxLoopDurationMs = 0L
        deckBLoopCooldownUntilMs = 0L
        pendingCriticBeforeEars = null
        pendingCriticDueAtMs = 0L
    }

    private fun getLoopEngagedAtMs(deck: MixerDeckId): Long =
        if (deck == MixerDeckId.DECK_A) deckALoopEngagedAtMs else deckBLoopEngagedAtMs

    private fun getMaxLoopDurationMs(deck: MixerDeckId): Long =
        if (deck == MixerDeckId.DECK_A) deckAMaxLoopDurationMs else deckBMaxLoopDurationMs

    private fun getLoopCooldownUntilMs(deck: MixerDeckId): Long =
        if (deck == MixerDeckId.DECK_A) deckALoopCooldownUntilMs else deckBLoopCooldownUntilMs

    private fun setLoopTracker(deck: MixerDeckId, engagedAtMs: Long, maxDurationMs: Long) {
        if (deck == MixerDeckId.DECK_A) {
            deckALoopEngagedAtMs = engagedAtMs
            deckAMaxLoopDurationMs = maxDurationMs
        } else {
            deckBLoopEngagedAtMs = engagedAtMs
            deckBMaxLoopDurationMs = maxDurationMs
        }
    }

    private fun setLoopCooldownUntilMs(deck: MixerDeckId, cooldownUntilMs: Long) {
        if (deck == MixerDeckId.DECK_A) {
            deckALoopCooldownUntilMs = cooldownUntilMs
        } else {
            deckBLoopCooldownUntilMs = cooldownUntilMs
        }
    }

    /**
     * Engages a strictly timed AI beat loop (`4B`/`8B` max 8s; `2B`/`1B` max 3s) while enforcing
     * the 12-second per-deck cooldown so a song can never be trapped in an infinite loop.
     */
    internal fun engageTimedAiLoop(
        deck: MixerDeckId,
        beats: Int,
        nowMs: Long = System.currentTimeMillis(),
        allowTightenExisting: Boolean = false
    ): Boolean {
        val activeEngine = engine ?: return false
        if (beats !in intArrayOf(1, 2, 4, 8)) return false
        val currentlyLooping = getLoopEngagedAtMs(deck) > 0L
        if (!allowTightenExisting && !currentlyLooping && nowMs < getLoopCooldownUntilMs(deck)) {
            return false
        }
        val maxDurationMs = if (beats >= 4) AI_DJ_MAX_PHRASE_LOOP_MS else AI_DJ_MAX_ROLL_LOOP_MS
        activeEngine.setAutoLoopBeats(deck, beats)
        setLoopTracker(deck, engagedAtMs = nowMs, maxDurationMs = maxDurationMs)
        return true
    }

    private fun releaseAiLoopWithCooldown(
        activeEngine: SongMixerBetaEngine,
        deck: MixerDeckId,
        nowMs: Long
    ) {
        activeEngine.forceDisableAutoLoop(deck)
        setLoopTracker(deck, engagedAtMs = 0L, maxDurationMs = 0L)
        setLoopCooldownUntilMs(deck, nowMs + AI_DJ_LOOP_COOLDOWN_MS)
    }

    private fun enforceTimedLoopBudgets(
        activeEngine: SongMixerBetaEngine,
        snap: SongMixerBetaState,
        nowMs: Long
    ): Boolean {
        var releasedAny = false
        for (deckId in MixerDeckId.entries) {
            val deckState = if (deckId == MixerDeckId.DECK_A) snap.deckA else snap.deckB
            val activeBeats = deckState.activeLoopBeats
            val engagedAt = getLoopEngagedAtMs(deckId)
            val maxDur = getMaxLoopDurationMs(deckId)
            if (activeBeats != null) {
                if (engagedAt <= 0L || maxDur <= 0L) {
                    val budget = if (activeBeats >= 4) AI_DJ_MAX_PHRASE_LOOP_MS else AI_DJ_MAX_ROLL_LOOP_MS
                    setLoopTracker(deckId, engagedAtMs = nowMs, maxDurationMs = budget)
                } else if (nowMs - engagedAt >= maxDur) {
                    releaseAiLoopWithCooldown(activeEngine, deckId, nowMs)
                    releasedAny = true
                }
            } else if (engagedAt > 0L) {
                setLoopTracker(deckId, engagedAtMs = 0L, maxDurationMs = 0L)
                setLoopCooldownUntilMs(deckId, nowMs + AI_DJ_LOOP_COOLDOWN_MS)
            }
        }
        return releasedAny
    }

    private fun recordStyleHistory(style: AiDjStyle) {
        aiDjStyleHistory.addLast(style)
        while (aiDjStyleHistory.size > AI_DJ_STYLE_HISTORY_LIMIT) {
            aiDjStyleHistory.removeFirst()
        }
    }

    private fun pickNextNonRepeatingCreativeStyle(): AiDjStyle {
        val override = aiDjRequestedStyleOverride
        if (override != null) {
            aiDjRequestedStyleOverride = null
            return override
        }
        val candidates = RemixCopilotManifold100T.CREATIVE_MASHUP_STYLES
        val startIdx = (aiDjPhaseCycleCount + aiDjStyleHistory.size) % candidates.size
        // Prefer a style not in the recent cooldown history (last 2-3 moves)
        for (offset in candidates.indices) {
            val candidate = candidates[(startIdx + offset) % candidates.size]
            if (candidate !in aiDjStyleHistory) {
                return candidate
            }
        }
        // Fallback: guarantee strictly different from the immediate previous style
        val last = aiDjStyleHistory.lastOrNull()
        return candidates.firstOrNull { it != last } ?: AiDjStyle.DRUM_SWAP
    }

    private fun nextLeadGrooveDurationMs(): Long {
        val options = longArrayOf(30_000L, 35_000L, 40_000L, 45_000L)
        return options[aiDjPhaseCycleCount % options.size]
    }

    private fun nextCreativeMashupDurationMs(): Long {
        val options = longArrayOf(12_000L, 14_000L, 16_000L)
        return options[aiDjPhaseCycleCount % options.size]
    }

    private fun nextHandoffDurationMs(): Long {
        val options = longArrayOf(8_000L, 10_000L, 12_000L)
        return options[aiDjPhaseCycleCount % options.size]
    }

    /**
     * Executes one beat-aware autonomous 100T AI DJ state-machine cycle (~4 Hz).
     *
     * Accepts [nowMs] for deterministic unit testing of timed loop budgets, 12s cooldowns,
     * and full 4-phase progression (`LEAD_GROOVE -> CREATIVE_MASHUP -> HANDOFF_TRANSITION -> COMPLETE_AND_SWAP`).
     */
    internal fun stepAutonomousAiDjTick(
        forceCriticEval: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (isExitingAndWiping) return
        if (!aiCopilotState.aiDjAutonomousEnabled || !aiCopilotState.aiFullAccessEnabled) return
        val activeEngine = engine ?: return
        val manifold = remixCopilotManifold ?: return

        val snap = activeEngine.snapshotState()
        val ears = activeEngine.snapshotAudioEarsTelemetry()
        if (aiDjPhaseStartedAtMs <= 0L) {
            aiDjPhaseStartedAtMs = nowMs
        }

        // 0. Strict timed loop budget watchdog — NEVER let any deck stay trapped in a loop
        val loopReleasedByWatchdog = enforceTimedLoopBudgets(activeEngine, snap, nowMs)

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
        val leadState = if (leadDeck == MixerDeckId.DECK_A) snap.deckA else snap.deckB
        val incomingState = if (incomingDeck == MixerDeckId.DECK_A) snap.deckA else snap.deckB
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

        aiDjTickCounter++
        val elapsedMs = (nowMs - aiDjPhaseStartedAtMs).coerceAtLeast(0L)
        var thinkingLine: String
        var didMutateMix = loopReleasedByWatchdog

        when (aiDjPhase) {
            AiDjPhase.LEAD_GROOVE -> {
                // Phase 1 (16-24s): Lead song breathes naturally with 0 loops, clean full-bandwidth EQ/stems,
                // and crossfader firmly on the lead deck (-0.85f or +0.85f).
                if (snap.deckA.activeLoopBeats != null) {
                    releaseAiLoopWithCooldown(activeEngine, MixerDeckId.DECK_A, nowMs)
                    didMutateMix = true
                }
                if (snap.deckB.activeLoopBeats != null) {
                    releaseAiLoopWithCooldown(activeEngine, MixerDeckId.DECK_B, nowMs)
                    didMutateMix = true
                }
                val leadTargetCf = if (leadDeck == MixerDeckId.DECK_A) -0.85f else 0.85f
                val cfDiff = leadTargetCf - snap.crossfader
                if (abs(cfDiff) > 0.02f) {
                    val nextCf = if (abs(cfDiff) <= 0.08f) {
                        leadTargetCf
                    } else {
                        (snap.crossfader + cfDiff * 0.40f).coerceIn(-1f, 1f)
                    }
                    activeEngine.setCrossfader(nextCf)
                    didMutateMix = true
                }
                if (leadState.isLoaded &&
                    (abs(leadState.filterPosition) > 0.02f ||
                        abs(leadState.eqLowGain - 1.0f) > 0.05f ||
                        leadState.vocalsMuted || leadState.drumsMuted || leadState.harmonicsMuted)
                ) {
                    activeEngine.applyDeckRemixSettings(
                        deck = leadDeck,
                        settings = RemixDeckSettings(),
                        applyStems = true,
                        applyEqAndFilter = true
                    )
                    didMutateMix = true
                }

                val leadNearEnd = leadState.durationMs > 24_000L &&
                    (leadState.durationMs - leadState.positionMs) <= 18_000L &&
                    elapsedMs >= 4_000L
                if (bothLoaded && (elapsedMs >= aiDjPhaseDurationMs || leadNearEnd)) {
                    aiDjPhase = AiDjPhase.CREATIVE_MASHUP
                    aiDjPhaseStartedAtMs = nowMs
                    aiDjPhaseDurationMs = nextCreativeMashupDurationMs()
                    aiDjCreativeMoveApplied = false
                    aiDjTensionSubStage = 0
                    thinkingLine = "MASHUP • Bringing in D${incomingDeck.shortLabel} for creative blend"
                    didMutateMix = true
                } else {
                    val remSec = ((aiDjPhaseDurationMs - elapsedMs).coerceAtLeast(0L) / 1000L)
                    thinkingLine = if (bothLoaded) {
                        "GROOVE • D${leadDeck.shortLabel} Lead clean (0 loops) • Blend in ${remSec}s"
                    } else {
                        "GROOVE • D${leadDeck.shortLabel} playing full track cleanly (load 2nd deck to mashup)"
                    }
                }
            }

            AiDjPhase.CREATIVE_MASHUP -> {
                // Phase 2 (12-16s): Glide toward center and perform a non-repeating creative move from 5 styles.
                if (!aiDjCreativeMoveApplied) {
                    if (bothLoaded && leadState.isPlaying && !incomingState.isPlaying) {
                        activeEngine.ensureDeckPlayingForMix(incomingDeck, startAudioLoop = false)
                    }
                    val chosenStyle = pickNextNonRepeatingCreativeStyle()
                    aiDjStyle = chosenStyle
                    recordStyleHistory(chosenStyle)
                    aiDjCreativeMoveApplied = true
                    aiDjTensionSubStage = 0

                    val stylePlan = manifold.buildStylePresetPlan(chosenStyle, snap.deckA, snap.deckB, leadDeck, 0.0f)
                    val safeEntryA = stylePlan.deckATarget.copy(
                        filterPosition = stylePlan.deckATarget.filterPosition.coerceIn(
                            -RemixCopilotManifold100T.MAX_ROUTINE_AI_HPF,
                            RemixCopilotManifold100T.MAX_ROUTINE_AI_HPF
                        )
                    )
                    val safeEntryB = stylePlan.deckBTarget.copy(
                        filterPosition = stylePlan.deckBTarget.filterPosition.coerceIn(
                            -RemixCopilotManifold100T.MAX_ROUTINE_AI_HPF,
                            RemixCopilotManifold100T.MAX_ROUTINE_AI_HPF
                        )
                    )
                    when (chosenStyle) {
                        AiDjStyle.TENSION_BUILD_DROP -> {
                            activeEngine.applyDeckRemixSettings(MixerDeckId.DECK_A, safeEntryA, applyStems = true, applyEqAndFilter = true)
                            activeEngine.applyDeckRemixSettings(MixerDeckId.DECK_B, safeEntryB, applyStems = true, applyEqAndFilter = true)
                            val looped = engageTimedAiLoop(leadDeck, 4, nowMs)
                            thinkingLine = if (looped) {
                                "MASHUP • Tension Build: D${leadDeck.shortLabel} 4B timed loop + gentle HPF → Drop in 4s"
                            } else {
                                "MASHUP • Tension Build: D${leadDeck.shortLabel} buildup (loop cooldown) → Drop in 4s"
                            }
                        }

                        AiDjStyle.HOT_CUE_PHRASE_JUMP -> {
                            activeEngine.applyDeckRemixSettings(MixerDeckId.DECK_A, safeEntryA, applyStems = true, applyEqAndFilter = true)
                            activeEngine.applyDeckRemixSettings(MixerDeckId.DECK_B, safeEntryB, applyStems = true, applyEqAndFilter = true)
                            val cueSlot = if (aiDjPhaseCycleCount % 2 == 0) 1 else 3 // C2 Verse or C4 Drop
                            val cueLabel = if (cueSlot == 1) "C2" else "C4"
                            activeEngine.jumpToHotCueIfSet(incomingDeck, cueSlot)
                            thinkingLine = "MASHUP • Phrase Jump: D${incomingDeck.shortLabel} $cueLabel on-beat • Clean blend"
                        }

                        else -> {
                            activeEngine.applyDeckRemixSettings(MixerDeckId.DECK_A, safeEntryA, applyStems = true, applyEqAndFilter = true)
                            activeEngine.applyDeckRemixSettings(MixerDeckId.DECK_B, safeEntryB, applyStems = true, applyEqAndFilter = true)
                            thinkingLine = "MASHUP • ${chosenStyle.label} (D${leadDeck.shortLabel} + D${incomingDeck.shortLabel})"
                        }
                    }
                    didMutateMix = true
                } else {
                    // Ongoing creative mashup evolution + clash protection
                    if (aiDjStyle == AiDjStyle.TENSION_BUILD_DROP) {
                        when {
                            elapsedMs >= RemixCopilotManifold100T.MAX_RISER_DURATION_MS && aiDjTensionSubStage < 2 -> {
                                // Release loop immediately, reset HPF to 0.0f, slam into C4 drop (< 4s buildup)!
                                releaseAiLoopWithCooldown(activeEngine, leadDeck, nowMs)
                                activeEngine.forceDisableAutoLoop(incomingDeck)
                                activeEngine.applyDeckEqAndFilter(leadDeck, 0.74f, 0.96f, 1.00f, 0.0f)
                                activeEngine.applyDeckEqAndFilter(incomingDeck, 1.08f, 1.02f, 1.04f, 0.0f)
                                activeEngine.jumpToHotCueIfSet(incomingDeck, 3)
                                aiDjTensionSubStage = 2
                                didMutateMix = true
                                thinkingLine = "DROP • Loop OFF + HPF 0% → Slammed D${incomingDeck.shortLabel} C4 Drop!"
                            }

                            elapsedMs >= 1_800L && aiDjTensionSubStage == 0 -> {
                                // Short 2-second buildup roll before drop + rising HPF (capped <= +34%)
                                val sweepHpf = (0.28f * manifold.critic.hpfDepthWeight)
                                    .coerceIn(0.20f, RemixCopilotManifold100T.MAX_RISER_AI_HPF)
                                engageTimedAiLoop(leadDeck, 2, nowMs, allowTightenExisting = true)
                                activeEngine.applyDeckEqAndFilter(leadDeck, 0.72f, 1.02f, 1.08f, sweepHpf)
                                aiDjTensionSubStage = 1
                                didMutateMix = true
                                thinkingLine = "BUILDUP • D${leadDeck.shortLabel} 2B roll + HPF +${(sweepHpf * 100f).toInt()}% → Drop next"
                            }

                            else -> {
                                thinkingLine = "MASHUP • ${aiDjStyle.label} • Bass %.2f Voc %.2f".format(
                                    Locale.US,
                                    ears.bassClashScore,
                                    ears.vocalClashScore
                                )
                            }
                        }
                    } else {
                        // Real-time Audio Ears clash protection during non-buildup creative moves (no walkie-talkie thinness)
                        when {
                            ears.bassClashScore >= 0.45f && bothLoaded -> {
                                val targetLow = (0.72f * manifold.critic.bassCarveWeight)
                                    .coerceIn(RemixCopilotManifold100T.MIN_ROUTINE_AI_LOW, 0.84f)
                                val targetHpf = (0.12f * manifold.critic.hpfDepthWeight)
                                    .coerceIn(0.08f, RemixCopilotManifold100T.MAX_ROUTINE_AI_HPF)
                                activeEngine.applyDeckEqAndFilter(
                                    deck = incomingDeck,
                                    eqLowGain = targetLow,
                                    eqMidGain = if (incomingDeck == MixerDeckId.DECK_A) plan.deckATarget.eqMidGain else plan.deckBTarget.eqMidGain,
                                    eqHighGain = if (incomingDeck == MixerDeckId.DECK_A) plan.deckATarget.eqHighGain else plan.deckBTarget.eqHighGain,
                                    filterPosition = targetHpf
                                )
                                didMutateMix = true
                                thinkingLine = "MASHUP • ${aiDjStyle.label} • Ears trimmed D${incomingDeck.shortLabel} sub clash"
                            }

                            ears.vocalClashScore >= 0.45f && bothLoaded -> {
                                val incomingTarget = if (incomingDeck == MixerDeckId.DECK_A) plan.deckATarget else plan.deckBTarget
                                val leadVocActive = !leadState.vocalsMuted && leadState.vocalsGain > 0.02f
                                activeEngine.applyDeckRemixSettings(
                                    deck = incomingDeck,
                                    settings = incomingTarget.copy(
                                        vocalsGain = if (leadVocActive) 0.0f else (0.15f * manifold.critic.vocalDuckWeight).coerceIn(0.0f, 0.25f),
                                        vocalsMuted = leadVocActive,
                                        eqLowGain = incomingTarget.eqLowGain.coerceAtLeast(RemixCopilotManifold100T.MIN_ROUTINE_AI_LOW),
                                        eqMidGain = (0.76f * manifold.critic.midPocketWeight).coerceIn(0.62f, 0.86f),
                                        filterPosition = 0.0f
                                    ),
                                    applyStems = true,
                                    applyEqAndFilter = true
                                )
                                didMutateMix = true
                                thinkingLine = "MASHUP • ${aiDjStyle.label} • 1-Vocal Rule muted D${incomingDeck.shortLabel} VOC"
                            }

                            ears.clipRiskScore >= 0.55f && bothLoaded -> {
                                activeEngine.applyDeckEqAndFilter(incomingDeck, 0.86f, 0.90f, 0.94f, 0.0f)
                                didMutateMix = true
                                thinkingLine = "MASHUP • ${aiDjStyle.label} • Headroom guard active"
                            }

                            else -> {
                                thinkingLine = "MASHUP • ${aiDjStyle.label} • Ears Bass %.2f Voc %.2f".format(
                                    Locale.US,
                                    ears.bassClashScore,
                                    ears.vocalClashScore
                                )
                            }
                        }
                    }
                }

                // Smoothly glide crossfader toward center (~0.0f) during Creative Mashup
                val mashupCfTarget = if (aiDjStyle == AiDjStyle.HARD_CUT_SCRATCH) {
                    if (leadDeck == MixerDeckId.DECK_A) 0.35f else -0.35f
                } else {
                    0.0f
                }
                val cfDelta = mashupCfTarget - snap.crossfader
                if (abs(cfDelta) > 0.02f) {
                    val step = (cfDelta * (0.30f / manifold.critic.crossfadeSmoothWeight).coerceIn(0.18f, 0.42f))
                    activeEngine.setCrossfader((snap.crossfader + step).coerceIn(-1f, 1f))
                }

                val leadAlmostOver = leadState.durationMs > 12_000L &&
                    (leadState.durationMs - leadState.positionMs) <= 10_000L
                if (!bothLoaded || elapsedMs >= aiDjPhaseDurationMs || leadAlmostOver) {
                    // Release any active loop cleanly before Handoff
                    if (snap.deckA.activeLoopBeats != null) releaseAiLoopWithCooldown(activeEngine, MixerDeckId.DECK_A, nowMs)
                    if (snap.deckB.activeLoopBeats != null) releaseAiLoopWithCooldown(activeEngine, MixerDeckId.DECK_B, nowMs)
                    if (bothLoaded) {
                        aiDjPhase = AiDjPhase.HANDOFF_TRANSITION
                        aiDjPhaseStartedAtMs = nowMs
                        aiDjPhaseDurationMs = nextHandoffDurationMs()
                        thinkingLine = "HANDOFF • Gliding smoothly to D${incomingDeck.shortLabel} Lead"
                    } else {
                        aiDjPhase = AiDjPhase.LEAD_GROOVE
                        aiDjPhaseStartedAtMs = nowMs
                        aiDjPhaseDurationMs = nextLeadGrooveDurationMs()
                        thinkingLine = "GROOVE • D${leadDeck.shortLabel} Lead clean"
                    }
                    didMutateMix = true
                }
            }

            AiDjPhase.HANDOFF_TRANSITION -> {
                // Phase 3 (8-12s): Glide crossfader all the way to incoming deck (+/-0.90f),
                // fade/duck outgoing VOC/DRM smoothly (never thin walkie-talkie HPF, obey 1-Vocal Rule).
                val progress = (elapsedMs.toFloat() / aiDjPhaseDurationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                if (incomingState.activeLoopBeats != null) {
                    releaseAiLoopWithCooldown(activeEngine, incomingDeck, nowMs)
                }
                if (leadState.activeLoopBeats != null) {
                    releaseAiLoopWithCooldown(activeEngine, leadDeck, nowMs)
                }

                // New lead deck gets clean full-bandwidth stems/EQ & 0% filter
                activeEngine.applyDeckRemixSettings(
                    deck = incomingDeck,
                    settings = RemixDeckSettings(),
                    applyStems = true,
                    applyEqAndFilter = true
                )
                // Outgoing deck progressively fades smoothly without walkie-talkie HPF spikes;
                // enforce 1-Vocal Rule so incoming vocals enter cleanly without dual-vocal clash.
                val outDuck = (1.0f - progress * 0.85f).coerceIn(0.15f, 1.0f)
                val outLow = (0.86f - progress * 0.16f).coerceIn(RemixCopilotManifold100T.MIN_ROUTINE_AI_LOW, 0.88f)
                val outHpf = (progress * RemixCopilotManifold100T.MAX_ROUTINE_AI_HPF)
                    .coerceIn(0.0f, RemixCopilotManifold100T.MAX_ROUTINE_AI_HPF)
                val incomingHasVocals = !incomingState.vocalsMuted && incomingState.vocalsGain >= 0.35f
                val outVocGain = if (incomingHasVocals && progress >= 0.10f) 0.0f else outDuck * 0.85f
                val outVocMuted = incomingHasVocals && progress >= 0.10f
                activeEngine.applyDeckRemixSettings(
                    deck = leadDeck,
                    settings = RemixDeckSettings(
                        vocalsGain = outVocGain,
                        drumsGain = outDuck * 0.72f,
                        harmonicsGain = (1.0f - progress * 0.40f).coerceIn(0.60f, 1.0f),
                        vocalsMuted = outVocMuted,
                        eqLowGain = outLow,
                        eqMidGain = (0.94f - progress * 0.16f).coerceIn(0.78f, 0.94f),
                        eqHighGain = 0.96f,
                        filterPosition = outHpf
                    ),
                    applyStems = true,
                    applyEqAndFilter = true
                )

                val handoffTargetCf = if (incomingDeck == MixerDeckId.DECK_B) 0.90f else -0.90f
                val cfStep = if (progress >= 0.92f) {
                    handoffTargetCf
                } else {
                    val startCf = if (incomingDeck == MixerDeckId.DECK_B) 0.0f else 0.0f
                    val desired = startCf + (handoffTargetCf - startCf) * progress
                    val blended = snap.crossfader + (desired - snap.crossfader) * 0.55f
                    blended.coerceIn(-1f, 1f)
                }
                activeEngine.setCrossfader(cfStep)
                didMutateMix = true

                val outgoingFinished = leadState.durationMs > 0L &&
                    leadState.positionMs >= (leadState.durationMs - 1_500L).coerceAtLeast(0L)
                if (elapsedMs >= aiDjPhaseDurationMs || outgoingFinished) {
                    aiDjPhase = AiDjPhase.COMPLETE_AND_SWAP
                    aiDjPhaseStartedAtMs = nowMs
                    thinkingLine = "SWAP • Completing handoff to D${incomingDeck.shortLabel}"
                } else {
                    val pct = (progress * 100f).toInt()
                    thinkingLine = "HANDOFF ($pct%) • Fading D${leadDeck.shortLabel} out → D${incomingDeck.shortLabel} full lead"
                }
            }

            AiDjPhase.COMPLETE_AND_SWAP -> {
                // Phase 4: Pause/reset finished outgoing deck, promote incoming deck to new LEAD_GROOVE!
                activeEngine.forceDisableAutoLoop(MixerDeckId.DECK_A)
                activeEngine.forceDisableAutoLoop(MixerDeckId.DECK_B)
                activeEngine.pauseDeck(leadDeck)
                activeEngine.applyDeckRemixSettings(
                    deck = leadDeck,
                    settings = RemixDeckSettings(),
                    applyStems = true,
                    applyEqAndFilter = true
                )
                activeEngine.applyDeckRemixSettings(
                    deck = incomingDeck,
                    settings = RemixDeckSettings(),
                    applyStems = true,
                    applyEqAndFilter = true
                )
                aiDjLeadDeck = incomingDeck
                val newLeadCf = if (incomingDeck == MixerDeckId.DECK_A) -0.85f else 0.85f
                activeEngine.setCrossfader(newLeadCf)
                aiDjPhaseCycleCount++
                aiDjPhase = AiDjPhase.LEAD_GROOVE
                aiDjPhaseStartedAtMs = nowMs
                aiDjPhaseDurationMs = nextLeadGrooveDurationMs()
                aiDjCreativeMoveApplied = false
                aiDjTensionSubStage = 0
                didMutateMix = true
                thinkingLine = "GROOVE • Swapped! D${incomingDeck.shortLabel} is now Lead (D${leadDeck.shortLabel} paused & reset)"
            }
        }

        if (didMutateMix && pendingCriticBeforeEars == null) {
            pendingCriticBeforeEars = ears
            pendingCriticDueAtMs = nowMs + 1_500L
        }

        // When Cloud AI is active & online, give Cloud AI autonomous steering control on phase transitions
        // and periodically during active mashups/grooves so Cloud AI drives Beat FX, stems, EQ, loops & master.
        val cloudReady = isCloudAiReadyOnline()
        if (cloudReady) {
            val phaseChanged = cloudAiDjLastPhase != aiDjPhase
            val steerIntervalDue = (lastCloudAiDjSteerMs == 0L) || (nowMs - lastCloudAiDjSteerMs >= CLOUD_AI_DJ_STEER_INTERVAL_MS)
            val shouldTriggerCloudSteer = (phaseChanged && (aiDjPhase == AiDjPhase.CREATIVE_MASHUP || aiDjPhase == AiDjPhase.HANDOFF_TRANSITION)) ||
                (bothLoaded && steerIntervalDue)
            if (shouldTriggerCloudSteer && cloudAiDjJob?.isActive != true) {
                cloudAiDjLastPhase = aiDjPhase
                lastCloudAiDjSteerMs = nowMs
                launchCloudAiDjSteerAsync(
                    activeEngine = activeEngine,
                    manifold = manifold,
                    snap = activeEngine.snapshotState(),
                    ears = ears,
                    phase = aiDjPhase,
                    style = aiDjStyle,
                    leadDeck = aiDjLeadDeck
                )
            }
            if (!thinkingLine.startsWith("CLOUD AI")) {
                thinkingLine = "CLOUD AI (${byokCloudAiConfig.effectiveModelName}) • $thinkingLine"
            }
        }

        aiCopilotState = aiCopilotState.copy(
            aiDjPhase = aiDjPhase,
            aiDjStyle = aiDjStyle,
            isCloudAiControlling = cloudReady && aiCopilotState.aiFullAccessEnabled,
            earsTelemetry = ears,
            aiThinkingLine = thinkingLine,
            activeSuggestion = plan,
            trainingEpisodes = manifold.critic.trainingEpisodes,
            lastMixQualityScore = manifold.critic.lastQualityScore
        )
        syncSnapshot()
    }

    private fun launchCloudAiDjSteerAsync(
        activeEngine: SongMixerBetaEngine,
        manifold: RemixCopilotManifold100T,
        snap: SongMixerBetaState,
        ears: MixerAudioEarsTelemetry,
        phase: AiDjPhase,
        style: AiDjStyle,
        leadDeck: MixerDeckId
    ) {
        val cfg = byokCloudAiConfig
        if (!cfg.hasApiKey) return
        val client = testCloudAiClientOverride ?: cloudAiHttpClient
        val steerPrompt = "Autonomous Cloud AI DJ live steering during phase ${phase.name} (style: ${style.label}, " +
            "lead: ${leadDeck.label}, harmonicMatch: ${snap.harmonicKeyMatch}, keys: ${snap.deckA.detectedCamelotKey}/${snap.deckB.detectedCamelotKey}). " +
            "Use your full mixer access (stems, 3-band EQ, LPF/HPF, BPM-synced Beat FX, Slip Mode, timed loops, hot cues, crossfader curve, master width & club maximizer) " +
            "to keep the mix dynamic, exciting, and clash-free."
        cloudAiDjJob?.cancel()
        cloudAiDjJob = viewModelScope.launch {
            val cloudResult = withContext(Dispatchers.IO) {
                requestCloudAiRemixReply(
                    client = client,
                    manifold = manifold,
                    cfg = cfg,
                    prompt = steerPrompt,
                    snap = snap,
                    ears = ears,
                    leadDeck = leadDeck,
                    currentStyle = style,
                    allowRiserHpf = (style == AiDjStyle.TENSION_BUILD_DROP)
                )
            }
            if (isExitingAndWiping || engine !== activeEngine || !aiCopilotState.aiDjAutonomousEnabled || !aiCopilotState.aiFullAccessEnabled) {
                return@launch
            }
            val success = cloudResult.getOrNull() ?: return@launch
            val currentSnap = activeEngine.snapshotState()
            applyFullRemixPlanInternal(
                activeEngine = activeEngine,
                snap = currentSnap,
                plan = success.resolution.plan,
                releaseLoops = success.resolution.releaseLoops,
                nowMs = System.currentTimeMillis(),
                applyStems = true,
                applyEqAndFilter = true
            )
            if (success.autoSwitched) {
                val activeCfg = byokCloudAiConfig
                if (activeCfg.hasApiKey && activeCfg.provider == cfg.provider && activeCfg.apiKey == cfg.apiKey) {
                    val persisted = storageRepo.saveByokCloudAiConfig(activeCfg.copy(modelName = success.modelUsed))
                    byokCloudAiConfig = persisted
                    StudioEqViewModel.refreshByokFromExternal()
                }
            }
            aiCopilotState = aiCopilotState.copy(
                isCloudAiControlling = true,
                byokModelName = success.modelUsed,
                aiThinkingLine = "CLOUD AI DJ (${success.modelUsed}) • ${success.resolution.plan.archetypeLabel}",
                activeSuggestion = success.resolution.plan,
                lastAppliedSummary = "Cloud DJ: ${success.resolution.plan.archetypeLabel}",
                cloudReplyError = null
            )
            syncSnapshot()
        }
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

    private fun applyFullRemixPlanInternal(
        activeEngine: SongMixerBetaEngine,
        snap: SongMixerBetaState,
        plan: RemixSuggestionPlan,
        releaseLoops: Boolean,
        nowMs: Long,
        applyStems: Boolean = true,
        applyEqAndFilter: Boolean = true
    ) {
        if (releaseLoops) {
            releaseAiLoopWithCooldown(activeEngine, MixerDeckId.DECK_A, nowMs)
            releaseAiLoopWithCooldown(activeEngine, MixerDeckId.DECK_B, nowMs)
        }
        val loopA = plan.deckATarget.loopBeats
        val loopB = plan.deckBTarget.loopBeats
        activeEngine.applyDeckRemixSettings(
            deck = MixerDeckId.DECK_A,
            settings = plan.deckATarget.copy(loopBeats = null),
            applyStems = applyStems,
            applyEqAndFilter = applyEqAndFilter
        )
        activeEngine.applyDeckRemixSettings(
            deck = MixerDeckId.DECK_B,
            settings = plan.deckBTarget.copy(loopBeats = null),
            applyStems = applyStems,
            applyEqAndFilter = applyEqAndFilter
        )
        if (loopA != null) {
            if (loopA <= 0) releaseAiLoopWithCooldown(activeEngine, MixerDeckId.DECK_A, nowMs)
            else engageTimedAiLoop(MixerDeckId.DECK_A, loopA, nowMs)
        }
        if (loopB != null) {
            if (loopB <= 0) releaseAiLoopWithCooldown(activeEngine, MixerDeckId.DECK_B, nowMs)
            else engageTimedAiLoop(MixerDeckId.DECK_B, loopB, nowMs)
        }
        plan.crossfaderCurveTarget?.let { activeEngine.setCrossfaderCurve(it) }
        plan.crossfaderTarget?.let { activeEngine.setCrossfader(it) }
        plan.syncBpmTargetDeck?.let { syncDeck ->
            if (snap.deckA.isLoaded && snap.deckB.isLoaded) {
                activeEngine.syncDeckBpm(syncDeck)
            }
        }
        plan.masterStereoWidthTarget?.let { activeEngine.setMasterStereoWidth(it) }
        plan.masterClubBoostTarget?.let { activeEngine.setMasterClubBoost(it) }
    }

    fun applyCopilotQuickAction(action: RemixQuickAction) {
        val activeEngine = engine ?: return
        if (isExitingAndWiping) return
        val manifold = remixCopilotManifold

        // When Cloud AI is active & online with Full Access, let Cloud AI drive the quick action
        // across ALL studio mixer controls (stems, EQ, Beat FX, Slip Mode, loops, master stage).
        if (manifold != null && aiCopilotState.aiFullAccessEnabled && isCloudAiReadyOnline()) {
            val cfg = byokCloudAiConfig
            val snap = activeEngine.snapshotState()
            val ears = activeEngine.snapshotAudioEarsTelemetry()
            val client = testCloudAiClientOverride ?: cloudAiHttpClient
            val leadSnapshot = aiDjLeadDeck
            val styleSnapshot = aiDjStyle
            aiCopilotState = aiCopilotState.copy(
                isCloudReplyLoading = true,
                cloudReplyError = null
            )
            syncSnapshot()
            cloudAiQuickActionJob?.cancel()
            cloudAiQuickActionJob = viewModelScope.launch {
                val cloudResult = withContext(Dispatchers.IO) {
                    requestCloudAiRemixReply(
                        client = client,
                        manifold = manifold,
                        cfg = cfg,
                        prompt = "Execute Pro DJ Quick Action '${action.label}' (${action.shortSummary}) with full studio mixer access (stems, EQ, filter, Beat FX, Slip Mode, loops, crossfader curve, master width & club maximizer).",
                        snap = snap,
                        ears = ears,
                        leadDeck = leadSnapshot,
                        currentStyle = styleSnapshot,
                        allowRiserHpf = false
                    )
                }
                if (isExitingAndWiping || engine !== activeEngine) {
                    if (!isExitingAndWiping && aiCopilotState.isCloudReplyLoading) {
                        aiCopilotState = aiCopilotState.copy(isCloudReplyLoading = false)
                        syncSnapshot()
                    }
                    return@launch
                }
                val cloudSuccess = cloudResult.getOrNull()
                if (cloudSuccess != null) {
                    val curSnap = activeEngine.snapshotState()
                    applyFullRemixPlanInternal(
                        activeEngine = activeEngine,
                        snap = curSnap,
                        plan = cloudSuccess.resolution.plan,
                        releaseLoops = cloudSuccess.resolution.releaseLoops,
                        nowMs = System.currentTimeMillis(),
                        applyStems = action.applyStems,
                        applyEqAndFilter = action.applyEqAndFilter
                    )
                    if (cloudSuccess.autoSwitched) {
                        val activeCfg = byokCloudAiConfig
                        if (activeCfg.hasApiKey && activeCfg.provider == cfg.provider && activeCfg.apiKey == cfg.apiKey) {
                            val persisted = storageRepo.saveByokCloudAiConfig(activeCfg.copy(modelName = cloudSuccess.modelUsed))
                            byokCloudAiConfig = persisted
                            StudioEqViewModel.refreshByokFromExternal()
                        }
                    }
                    activeEngine.setStatusMessage("Cloud AI Applied: ${cloudSuccess.resolution.plan.archetypeLabel}")
                    aiCopilotState = aiCopilotState.copy(
                        isCloudReplyLoading = false,
                        isCloudAiControlling = true,
                        byokModelName = cloudSuccess.modelUsed,
                        cloudReplyError = null,
                        lastAppliedSummary = "Cloud AI: ${cloudSuccess.resolution.plan.archetypeLabel}",
                        activeSuggestion = cloudSuccess.resolution.plan
                    )
                    syncSnapshot()
                } else {
                    // Fallback to local 100T quick action only if every cloud model fails
                    applyLocalQuickActionInternal(activeEngine, action)
                    val brief = cloudResult.exceptionOrNull()?.message?.take(72)
                    aiCopilotState = aiCopilotState.copy(
                        isCloudReplyLoading = false,
                        cloudReplyError = if (brief != null) "Cloud fallback ($brief) → Local 100T" else "Cloud fallback → Local 100T"
                    )
                    syncSnapshot()
                }
            }
            return
        }

        applyLocalQuickActionInternal(activeEngine, action)
        syncSnapshot()
    }

    private fun applyLocalQuickActionInternal(
        activeEngine: SongMixerBetaEngine,
        action: RemixQuickAction
    ) {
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
    }

    fun applyCopilotPlan(plan: RemixSuggestionPlan, applyStems: Boolean = true) {
        val activeEngine = engine ?: return
        if (isExitingAndWiping) return
        val snap = activeEngine.snapshotState()
        applyFullRemixPlanInternal(
            activeEngine = activeEngine,
            snap = snap,
            plan = plan,
            releaseLoops = false,
            nowMs = System.currentTimeMillis(),
            applyStems = applyStems,
            applyEqAndFilter = true
        )
        val labelPrefix = if (aiCopilotState.isCloudAiControlling) "Cloud AI" else "100T Copilot"
        activeEngine.setStatusMessage("$labelPrefix Applied: ${plan.archetypeLabel}")
        aiCopilotState = aiCopilotState.copy(
            lastAppliedSummary = "Applied ${plan.archetypeLabel}",
            activeSuggestion = plan
        )
        syncSnapshot()
    }

    fun calibrateCopilotWeights() {
        val activeEngine = engine ?: return
        val manifold = remixCopilotManifold ?: return
        if (isExitingAndWiping) return
        val ears = activeEngine.snapshotAudioEarsTelemetry()
        val score = manifold.critic.calibrateWeightsFromEars(ears)
        viewModelScope.launch(Dispatchers.IO) {
            manifold.critic.saveToDisk()
        }
        val snap = activeEngine.snapshotState()
        val refreshed = manifold.solveRemixPlan(snap.deckA, snap.deckB, snap.crossfader, ears = ears)
        aiCopilotState = aiCopilotState.copy(
            earsTelemetry = ears,
            trainingEpisodes = manifold.critic.trainingEpisodes,
            lastMixQualityScore = score,
            aiThinkingLine = "Calibrated AI weights • Q ${(score * 100f).toInt()}%",
            activeSuggestion = refreshed
        )
        activeEngine.setStatusMessage("Calibrated AI DJ weights (Ep ${manifold.critic.trainingEpisodes})")
        syncSnapshot()
    }

    fun resetCopilotWeights() {
        val manifold = remixCopilotManifold ?: return
        if (isExitingAndWiping) return
        viewModelScope.launch(Dispatchers.IO) {
            manifold.critic.resetWeightsAndSave()
        }
        manifold.critic.resetRamState()
        val activeEngine = engine
        val refreshed = if (activeEngine != null) {
            val snap = activeEngine.snapshotState()
            manifold.solveRemixPlan(snap.deckA, snap.deckB, snap.crossfader)
        } else {
            aiCopilotState.activeSuggestion
        }
        aiCopilotState = aiCopilotState.copy(
            trainingEpisodes = 0,
            lastMixQualityScore = 0.0f,
            aiThinkingLine = "Reset AI weights to 1.00 studio baseline",
            activeSuggestion = refreshed
        )
        activeEngine?.setStatusMessage("Reset AI DJ mixing weights to 1.00 baseline")
        syncSnapshot()
    }

    fun refreshByokConfig() {
        if (isExitingAndWiping) return
        refreshByokConfigInternal()
        syncSnapshot()
    }

    private fun refreshByokConfigInternal() {
        val prevCfg = byokCloudAiConfig
        val cfg = storageRepo.loadByokCloudAiConfig()
        val configChanged = prevCfg.provider != cfg.provider ||
            prevCfg.apiKey != cfg.apiKey ||
            prevCfg.customEndpointUrl != cfg.customEndpointUrl ||
            prevCfg.effectiveModelName != cfg.effectiveModelName
        byokCloudAiConfig = cfg
        if (configChanged) {
            cloudModelProbeJob?.cancel()
            cloudModelProbeJob = null
            cloudAiChatJob?.cancel()
            cloudAiChatJob = null
            cloudAiQuickActionJob?.cancel()
            cloudAiQuickActionJob = null
            clearCachedCloudModelsInternal()
        }
        val grantFullCloudAccess = cfg.hasApiKey
        aiCopilotState = aiCopilotState.copy(
            aiFullAccessEnabled = if (grantFullCloudAccess) true else aiCopilotState.aiFullAccessEnabled,
            isCloudAiControlling = grantFullCloudAccess,
            byokProviderId = cfg.provider.id,
            byokProviderLabel = cfg.provider.label,
            hasByokKey = cfg.hasApiKey,
            byokMaskedKey = cfg.maskedKey,
            byokModelName = cfg.effectiveModelName,
            byokEndpointUrl = cfg.customEndpointUrl,
            isProbingCloudModels = if (configChanged) false else aiCopilotState.isProbingCloudModels,
            isCloudReplyLoading = if (configChanged) false else aiCopilotState.isCloudReplyLoading,
            cloudModelStatus = if (configChanged || !cfg.hasApiKey) null else aiCopilotState.cloudModelStatus,
            cloudReplyError = if (configChanged || !cfg.hasApiKey) null else aiCopilotState.cloudReplyError
        )
    }

    fun saveByokCloudAiConfig(
        providerId: String,
        apiKey: String,
        modelName: String,
        endpointUrl: String = ""
    ) {
        if (isExitingAndWiping) return
        val provider = StudioStorageRepository.ByokCloudAiProvider.fromId(providerId)
        val trimmedEndpoint = endpointUrl.trim()
        if (provider == StudioStorageRepository.ByokCloudAiProvider.OPENAI_COMPATIBLE && trimmedEndpoint.isNotEmpty()) {
            val validated = YouTubeAudioSearchClient.validateSafeHttpsUrl(trimmedEndpoint)
            if (validated == null) {
                aiCopilotState = aiCopilotState.copy(
                    cloudReplyError = "Blocked invalid or private HTTPS endpoint URL."
                )
                syncSnapshot()
                return
            }
        }
        val cleanKey = apiKey.trim().ifBlank { byokCloudAiConfig.apiKey }
        val saved = storageRepo.saveByokCloudAiConfig(
            StudioStorageRepository.ByokCloudAiConfig(
                provider = provider,
                apiKey = cleanKey,
                modelName = modelName.trim().ifBlank { provider.defaultModel },
                customEndpointUrl = trimmedEndpoint
            )
        )
        byokCloudAiConfig = saved
        cloudModelProbeJob?.cancel()
        cloudModelProbeJob = null
        clearCachedCloudModelsInternal()
        val canProbeNow = saved.hasApiKey &&
            (testCloudAiClientOverride != null ||
                testCloudAiBypassNetworkCheck ||
                YouTubeAudioSearchClient.isNetworkAvailable(getApplication()))
        // Hand over full mixer control automatically whenever Cloud AI becomes active!
        aiCopilotState = aiCopilotState.copy(
            aiFullAccessEnabled = if (saved.hasApiKey) true else aiCopilotState.aiFullAccessEnabled,
            isCloudAiControlling = saved.hasApiKey,
            byokProviderId = saved.provider.id,
            byokProviderLabel = saved.provider.label,
            hasByokKey = saved.hasApiKey,
            byokMaskedKey = saved.maskedKey,
            byokModelName = saved.effectiveModelName,
            byokEndpointUrl = saved.customEndpointUrl,
            isProbingCloudModels = canProbeNow,
            cloudModelStatus = if (canProbeNow) "Testing available models..." else null,
            cloudReplyError = null
        )
        StudioEqViewModel.refreshByokFromExternal()
        engine?.setStatusMessage(
            if (saved.hasApiKey && canProbeNow) {
                "Cloud AI Full Control ON — testing ${saved.provider.label} models..."
            } else if (saved.hasApiKey) {
                "Cloud AI Full Control ready (${saved.provider.label} • ${saved.maskedKey})"
            } else {
                "Saved AI Brain settings (using Local 100T engine)"
            }
        )
        syncSnapshot()
        if (canProbeNow) {
            probeAndSelectBestCloudModelAsync(saved)
        }
    }

    private fun clearCachedCloudModelsInternal() {
        cachedCloudModelsCacheKey = ""
        cachedCloudModels = emptyList()
        cachedCloudModelsAtMs = 0L
    }

    private fun probeAndSelectBestCloudModelAsync(savedCfg: StudioStorageRepository.ByokCloudAiConfig) {
        val client = testCloudAiClientOverride ?: cloudAiHttpClient
        cloudModelProbeJob?.cancel()
        cloudModelProbeJob = viewModelScope.launch {
            val probeResult = withContext(Dispatchers.IO) {
                discoverAndProbeBestCloudModel(client, savedCfg)
            }
            if (isExitingAndWiping) return@launch
            // Ignore stale probe results if the user changed or cleared the key meanwhile
            val currentCfg = byokCloudAiConfig
            if (!currentCfg.hasApiKey ||
                currentCfg.provider != savedCfg.provider ||
                currentCfg.apiKey != savedCfg.apiKey ||
                currentCfg.customEndpointUrl != savedCfg.customEndpointUrl
            ) {
                return@launch
            }
            if (probeResult.bestModel != null) {
                val updated = if (probeResult.bestModel != currentCfg.effectiveModelName) {
                    storageRepo.saveByokCloudAiConfig(currentCfg.copy(modelName = probeResult.bestModel))
                } else {
                    currentCfg
                }
                byokCloudAiConfig = updated
                val statusText = "Full Access Active • ${updated.effectiveModelName} (${probeResult.testedCount}/${probeResult.availableCount} tested)"
                aiCopilotState = aiCopilotState.copy(
                    aiFullAccessEnabled = true,
                    isCloudAiControlling = true,
                    byokModelName = updated.effectiveModelName,
                    isProbingCloudModels = false,
                    cloudModelStatus = statusText,
                    cloudReplyError = null
                )
                StudioEqViewModel.refreshByokFromExternal()
                engine?.setStatusMessage("Cloud AI Full Control active on ${updated.effectiveModelName}")
            } else {
                val reason = probeResult.failureReason ?: "no working model responded"
                aiCopilotState = aiCopilotState.copy(
                    isProbingCloudModels = false,
                    cloudModelStatus = null,
                    cloudReplyError = "Auto-test: $reason (will retry on chat)"
                )
                engine?.setStatusMessage("Cloud AI auto-test: $reason")
            }
            syncSnapshot()
        }
    }

    fun clearByokCloudAiConfig() {
        cloudAiChatJob?.cancel()
        cloudAiChatJob = null
        cloudAiDjJob?.cancel()
        cloudAiDjJob = null
        cloudAiQuickActionJob?.cancel()
        cloudAiQuickActionJob = null
        cloudModelProbeJob?.cancel()
        cloudModelProbeJob = null
        clearCachedCloudModelsInternal()
        storageRepo.clearByokCloudAiConfig()
        val emptyCfg = StudioStorageRepository.ByokCloudAiConfig()
        byokCloudAiConfig = emptyCfg
        aiCopilotState = aiCopilotState.copy(
            isCloudAiControlling = false,
            byokProviderId = emptyCfg.provider.id,
            byokProviderLabel = emptyCfg.provider.label,
            hasByokKey = false,
            byokMaskedKey = "",
            byokModelName = emptyCfg.effectiveModelName,
            byokEndpointUrl = "",
            isCloudReplyLoading = false,
            isProbingCloudModels = false,
            cloudModelStatus = null,
            cloudReplyError = null
        )
        StudioEqViewModel.refreshByokFromExternal()
        engine?.setStatusMessage("Cleared Cloud AI API key — using Local 100T engine")
        syncSnapshot()
    }

    private fun applyChatResolutionInternal(
        activeEngine: SongMixerBetaEngine,
        snap: SongMixerBetaState,
        resolution: RemixCopilotManifold100T.RemixChatResolution,
        nowMs: Long
    ): Boolean {
        val requestedStyle = resolution.requestedStyle
        if (requestedStyle != null) {
            aiDjStyle = requestedStyle
            recordStyleHistory(requestedStyle)
            aiDjRequestedStyleOverride = requestedStyle
        }
        val autoApply = aiCopilotState.aiFullAccessEnabled || aiCopilotState.aiDjAutonomousEnabled
        if (autoApply) {
            applyFullRemixPlanInternal(
                activeEngine = activeEngine,
                snap = snap,
                plan = resolution.plan,
                releaseLoops = resolution.releaseLoops,
                nowMs = nowMs,
                applyStems = true,
                applyEqAndFilter = true
            )
            val prefix = if (aiCopilotState.isCloudAiControlling) "Cloud AI" else "AI Copilot"
            activeEngine.setStatusMessage("$prefix Auto-Applied: ${resolution.plan.archetypeLabel}")
        }
        return autoApply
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
        val nowMs = System.currentTimeMillis()
        val localResolution = manifold.parseRemixChatPrompt(
            rawPrompt = clean,
            deckA = snap.deckA,
            deckB = snap.deckB,
            crossfader = snap.crossfader,
            currentStyle = aiDjStyle,
            leadDeck = aiDjLeadDeck
        )

        val cfg = byokCloudAiConfig
        val canTryCloud = cfg.hasApiKey &&
            (testCloudAiClientOverride != null ||
                testCloudAiBypassNetworkCheck ||
                YouTubeAudioSearchClient.isNetworkAvailable(getApplication()))

        if (!canTryCloud) {
            // Instant deterministic Local 100T execution (zero coroutine lag & offline-first)
            val autoApply = applyChatResolutionInternal(activeEngine, snap, localResolution, nowMs)
            val aiMsg = MixerAiChatMessage(
                id = "a_${++aiChatMsgCounter}",
                isFromUser = false,
                text = localResolution.replyText,
                plan = localResolution.plan,
                autoApplied = autoApply
            )
            val updatedHistory = (aiCopilotState.chatHistory + userMsg + aiMsg)
                .takeLast(MAX_AI_CHAT_MESSAGES)
            val requestedStyle = localResolution.requestedStyle
            aiCopilotState = aiCopilotState.copy(
                aiDjStyle = aiDjStyle,
                aiThinkingLine = if (requestedStyle != null && aiCopilotState.aiDjAutonomousEnabled) {
                    "VIBE • Switched to ${requestedStyle.label} (loops cleared)"
                } else {
                    aiCopilotState.aiThinkingLine
                },
                isFloatingBoxExpanded = true,
                isChatOpen = true,
                isCloudReplyLoading = false,
                cloudReplyError = if (cfg.hasApiKey) "Offline — used Local 100T engine" else null,
                activeSuggestion = localResolution.plan,
                lastAppliedSummary = if (autoApply) "Auto-Applied: ${localResolution.plan.archetypeLabel}" else aiCopilotState.lastAppliedSummary,
                chatHistory = updatedHistory
            )
            syncSnapshot()
            return
        }

        // Optional BYOK Cloud AI Path: show user message + loading indicator, then apply clamped JSON or fallback locally
        val historyWithUser = (aiCopilotState.chatHistory + userMsg).takeLast(MAX_AI_CHAT_MESSAGES)
        aiCopilotState = aiCopilotState.copy(
            isFloatingBoxExpanded = true,
            isChatOpen = true,
            isCloudReplyLoading = true,
            cloudReplyError = null,
            chatHistory = historyWithUser
        )
        syncSnapshot()

        val earsSnapshot = activeEngine.snapshotAudioEarsTelemetry()
        val leadSnapshot = aiDjLeadDeck
        val styleSnapshot = aiDjStyle
        val client = testCloudAiClientOverride ?: cloudAiHttpClient
        val allowRiser = false

        cloudAiChatJob?.cancel()
        cloudAiChatJob = viewModelScope.launch {
            val cloudResult = withContext(Dispatchers.IO) {
                requestCloudAiRemixReply(
                    client = client,
                    manifold = manifold,
                    cfg = cfg,
                    prompt = clean,
                    snap = snap,
                    ears = earsSnapshot,
                    leadDeck = leadSnapshot,
                    currentStyle = styleSnapshot,
                    allowRiserHpf = allowRiser
                )
            }
            if (isExitingAndWiping || engine !== activeEngine) {
                if (!isExitingAndWiping && aiCopilotState.isCloudReplyLoading) {
                    aiCopilotState = aiCopilotState.copy(isCloudReplyLoading = false)
                    syncSnapshot()
                }
                return@launch
            }
            val cloudSuccess = cloudResult.getOrNull()
            val chosen = cloudSuccess?.resolution ?: localResolution
            val currentSnap = activeEngine.snapshotState()
            val autoApply = applyChatResolutionInternal(activeEngine, currentSnap, chosen, System.currentTimeMillis())
            if (cloudSuccess != null && cloudSuccess.autoSwitched) {
                val activeCfg = byokCloudAiConfig
                if (activeCfg.hasApiKey && activeCfg.provider == cfg.provider && activeCfg.apiKey == cfg.apiKey) {
                    val persisted = storageRepo.saveByokCloudAiConfig(activeCfg.copy(modelName = cloudSuccess.modelUsed))
                    byokCloudAiConfig = persisted
                    StudioEqViewModel.refreshByokFromExternal()
                }
            }
            val prefix = if (cloudSuccess != null) "Cloud (${cfg.provider.label}): " else ""
            val aiMsg = MixerAiChatMessage(
                id = "a_${++aiChatMsgCounter}",
                isFromUser = false,
                text = "$prefix${chosen.replyText}",
                plan = chosen.plan,
                autoApplied = autoApply
            )
            val errNote = cloudResult.exceptionOrNull()?.let { ex ->
                val brief = ex.message?.take(72)?.ifBlank { null }
                if (brief != null) "Cloud fallback ($brief) → Local 100T" else "Cloud fallback → Local 100T"
            }
            val modelStatusNote = when {
                cloudSuccess != null && cloudSuccess.autoSwitched ->
                    "Auto-selected best working model: ${cloudSuccess.modelUsed}"
                cloudSuccess != null ->
                    aiCopilotState.cloudModelStatus ?: "Active model: ${cloudSuccess.modelUsed}"
                else -> aiCopilotState.cloudModelStatus
            }
            aiCopilotState = aiCopilotState.copy(
                aiDjStyle = aiDjStyle,
                isFloatingBoxExpanded = true,
                isChatOpen = true,
                isCloudReplyLoading = false,
                byokModelName = cloudSuccess?.modelUsed ?: aiCopilotState.byokModelName,
                cloudModelStatus = modelStatusNote,
                cloudReplyError = errNote,
                activeSuggestion = chosen.plan,
                lastAppliedSummary = if (autoApply) "Auto-Applied: ${chosen.plan.archetypeLabel}" else aiCopilotState.lastAppliedSummary,
                chatHistory = (aiCopilotState.chatHistory + aiMsg).takeLast(MAX_AI_CHAT_MESSAGES)
            )
            syncSnapshot()
        }
    }

    private data class CloudRemixSuccess(
        val resolution: RemixCopilotManifold100T.RemixChatResolution,
        val modelUsed: String,
        val autoSwitched: Boolean,
        val modelsTried: Int
    )

    private data class CloudModelProbeSummary(
        val bestModel: String?,
        val testedCount: Int,
        val availableCount: Int,
        val failureReason: String?
    )

    private data class SingleCloudModelCallOutcome(
        val text: String?,
        val httpCode: Int,
        val errorSummary: String?
    )

    private fun readBoundedResponseBytes(resp: okhttp3.Response): ByteArray {
        val respBody = resp.body ?: return ByteArray(0)
        return respBody.byteStream().use { input ->
            val buffer = ByteArray(4096)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (total < MAX_CLOUD_RESPONSE_BYTES) {
                val read = input.read(buffer, 0, minOf(buffer.size, MAX_CLOUD_RESPONSE_BYTES - total))
                if (read <= 0) break
                out.write(buffer, 0, read)
                total += read
            }
            out.toByteArray()
        }
    }

    private fun extractGeminiResponseText(payload: JSONObject): String {
        val parts = payload.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return ""
        val answerBuilder = StringBuilder()
        val thoughtFallback = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val text = part.optString("text", "")
            if (text.isEmpty()) continue
            if (part.optBoolean("thought", false)) {
                thoughtFallback.append(text)
            } else {
                answerBuilder.append(text)
            }
        }
        return answerBuilder.toString().ifBlank { thoughtFallback.toString() }
    }

    private fun extractOpenAiResponseText(payload: JSONObject): String {
        val msg = payload.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?: return ""
        val content = msg.opt("content")
        val direct = when (content) {
            is String -> content
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    val item = content.optJSONObject(i) ?: continue
                    val t = item.optString("text", "")
                    if (t.isNotEmpty()) append(t)
                }
            }
            else -> ""
        }
        return direct.ifBlank { msg.optString("reasoning_content", "") }
    }

    private fun deriveOpenAiModelsEndpointUrl(chatEndpointUrl: String): String? {
        val base = chatEndpointUrl.trim().ifBlank { "https://api.openai.com/v1/chat/completions" }
        val normalized = base.substringBefore('?').substringBefore('#').trimEnd('/')
        val candidate = when {
            normalized.endsWith("/chat/completions") -> normalized.removeSuffix("/chat/completions") + "/models"
            normalized.endsWith("/completions") -> normalized.removeSuffix("/completions") + "/models"
            normalized.endsWith("/v1") -> "$normalized/models"
            normalized.endsWith("/models") -> normalized
            else -> "$normalized/models"
        }
        return YouTubeAudioSearchClient.validateSafeHttpsUrl(candidate)
    }

    private fun isEligibleChatModelId(
        modelId: String,
        provider: StudioStorageRepository.ByokCloudAiProvider
    ): Boolean {
        val lower = modelId.lowercase(Locale.US)
        if (lower.isBlank()) return false
        val excludedTokens = listOf(
            "embedding", "embed-", "imagen", "veo", "tts", "whisper", "transcribe",
            "moderation", "dall-e", "sora", "babbage", "davinci", "realtime",
            "native-audio", "-audio", "audio-", "aqa", "bisection", "robotics",
            "computer-use", "-live", "live-", "image-generation", "image-preview"
        )
        if (excludedTokens.any { lower.contains(it) }) return false
        return when (provider) {
            StudioStorageRepository.ByokCloudAiProvider.GEMINI -> lower.startsWith("gemini")
            StudioStorageRepository.ByokCloudAiProvider.OPENAI_COMPATIBLE -> true
        }
    }

    internal fun scoreCloudModelForRemix(
        modelId: String,
        provider: StudioStorageRepository.ByokCloudAiProvider
    ): Int {
        val lower = modelId.lowercase(Locale.US)
        val isPreviewOrExp = lower.contains("exp") || lower.contains("preview") || lower.contains("beta")
        val stabilityPenalty = if (isPreviewOrExp) -18 else 0
        if (provider == StudioStorageRepository.ByokCloudAiProvider.GEMINI) {
            return when {
                lower == "gemini-2.5-flash" -> 995
                lower.startsWith("gemini-3") && lower.contains("flash") && !lower.contains("lite") -> 992 + stabilityPenalty
                lower.startsWith("gemini-2.5-flash") && !lower.contains("lite") -> 988 + stabilityPenalty
                lower == "gemini-2.5-pro" -> 975
                lower.startsWith("gemini-3") && lower.contains("pro") -> 972 + stabilityPenalty
                lower.startsWith("gemini-2.5-pro") -> 968 + stabilityPenalty
                lower == "gemini-2.5-flash-lite" -> 955
                lower.startsWith("gemini-2.5-flash-lite") -> 950 + stabilityPenalty
                lower == "gemini-2.0-flash" -> 925
                lower.startsWith("gemini-2.0-flash") && !lower.contains("lite") -> 920 + stabilityPenalty
                lower == "gemini-2.0-flash-lite" -> 895
                lower.startsWith("gemini-2.0-flash-lite") -> 890 + stabilityPenalty
                lower.startsWith("gemini-1.5-pro") -> 860 + stabilityPenalty
                lower.startsWith("gemini-1.5-flash") -> 840 + stabilityPenalty
                else -> {
                    val versionMatch = Regex("gemini-(\\d+)(?:\\.(\\d+))?").find(lower)
                    val major = versionMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                    val minor = versionMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                    val roleBonus = when {
                        lower.contains("flash") && !lower.contains("lite") -> 50
                        lower.contains("pro") -> 40
                        lower.contains("lite") -> 25
                        else -> 10
                    }
                    (600 + major * 80 + minor * 10 + roleBonus + stabilityPenalty).coerceIn(100, 990)
                }
            }
        }
        return when {
            lower == "gpt-4.1" -> 990
            lower == "gpt-4o" -> 985
            lower == "gpt-4.1-mini" -> 980
            lower == "gpt-4o-mini" -> 975
            lower.contains("claude") && (lower.contains("sonnet-4") || lower.contains("3.7-sonnet") || lower.contains("3-7-sonnet")) -> 978 + stabilityPenalty
            lower.contains("claude") && (lower.contains("3.5-sonnet") || lower.contains("3-5-sonnet")) -> 968 + stabilityPenalty
            lower.contains("gemini-2.5-flash") -> 972 + stabilityPenalty
            lower.contains("deepseek-chat") || lower.contains("deepseek-v3") -> 955 + stabilityPenalty
            lower.contains("llama-3.3-70b") -> 945 + stabilityPenalty
            lower.contains("qwen") && (lower.contains("72b") || lower.contains("2.5") || lower.contains("3")) -> 935 + stabilityPenalty
            lower.contains("gpt-4") -> 915 + stabilityPenalty
            lower.contains("gpt-3.5") -> 820 + stabilityPenalty
            lower.contains("mini") || lower.contains("flash") -> 880 + stabilityPenalty
            else -> 760 + stabilityPenalty
        }
    }

    internal fun buildRankedCloudModelCandidates(
        provider: StudioStorageRepository.ByokCloudAiProvider,
        discoveredModels: List<String>,
        preferredModel: String,
        prioritizePreferred: Boolean,
        customEndpointUrl: String = ""
    ): List<String> {
        val curatedFallbacks = when (provider) {
            StudioStorageRepository.ByokCloudAiProvider.GEMINI -> listOf(
                "gemini-2.5-flash",
                "gemini-2.5-pro",
                "gemini-2.5-flash-lite",
                "gemini-2.0-flash",
                "gemini-2.0-flash-lite",
                "gemini-1.5-pro",
                "gemini-1.5-flash"
            )
            StudioStorageRepository.ByokCloudAiProvider.OPENAI_COMPATIBLE -> {
                val isDefaultOpenAi = customEndpointUrl.isBlank() || customEndpointUrl.contains("api.openai.com", ignoreCase = true)
                if (isDefaultOpenAi) {
                    listOf("gpt-4.1-mini", "gpt-4o-mini", "gpt-4.1", "gpt-4o", "gpt-3.5-turbo")
                } else {
                    emptyList()
                }
            }
        }
        val cleanPreferred = StudioStorageRepository.sanitizeModelName(preferredModel, provider)
        val merged = LinkedHashSet<String>()
        for (m in discoveredModels) {
            val clean = StudioStorageRepository.sanitizeModelName(m, provider)
            if (isEligibleChatModelId(clean, provider)) merged.add(clean)
        }
        if (discoveredModels.isEmpty() || provider == StudioStorageRepository.ByokCloudAiProvider.GEMINI) {
            for (m in curatedFallbacks) merged.add(m)
        }
        if (cleanPreferred.isNotBlank()) merged.add(cleanPreferred)

        val discoveredSet = discoveredModels.map { StudioStorageRepository.sanitizeModelName(it, provider) }.toSet()
        val ranked = merged.sortedWith(
            compareByDescending<String> { model ->
                // Prefer models confirmed present in the live /models response over static fallbacks
                val liveBonus = if (discoveredSet.isNotEmpty() && model in discoveredSet) 120 else 0
                scoreCloudModelForRemix(model, provider) + liveBonus
            }.thenBy { it }
        )
        return if (prioritizePreferred && cleanPreferred.isNotBlank()) {
            listOf(cleanPreferred) + ranked.filterNot { it == cleanPreferred }
        } else {
            ranked
        }.take(MAX_CLOUD_MODELS_TO_PROBE)
    }

    private fun getOrFetchAvailableCloudModels(
        client: OkHttpClient,
        cfg: StudioStorageRepository.ByokCloudAiConfig,
        safeApiKey: String
    ): List<String> {
        val cacheKey = "${cfg.provider.id}|${cfg.customEndpointUrl.trim()}|${safeApiKey.hashCode()}|${safeApiKey.length}"
        val now = System.currentTimeMillis()
        if (cachedCloudModelsCacheKey == cacheKey &&
            cachedCloudModels.isNotEmpty() &&
            now - cachedCloudModelsAtMs < CLOUD_MODELS_CACHE_TTL_MS
        ) {
            return cachedCloudModels
        }
        val fetched = fetchAvailableCloudModels(client, cfg, safeApiKey)
        if (fetched.isNotEmpty()) {
            cachedCloudModelsCacheKey = cacheKey
            cachedCloudModels = fetched
            cachedCloudModelsAtMs = now
        }
        return fetched
    }

    private fun fetchAvailableCloudModels(
        client: OkHttpClient,
        cfg: StudioStorageRepository.ByokCloudAiConfig,
        safeApiKey: String
    ): List<String> = runCatching {
        val request = when (cfg.provider) {
            StudioStorageRepository.ByokCloudAiProvider.GEMINI -> {
                val url = YouTubeAudioSearchClient.validateSafeHttpsUrl(
                    "https://generativelanguage.googleapis.com/v1beta/models?pageSize=100"
                ) ?: return@runCatching emptyList()
                Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", safeApiKey)
                    .get()
                    .build()
            }
            StudioStorageRepository.ByokCloudAiProvider.OPENAI_COMPATIBLE -> {
                val url = deriveOpenAiModelsEndpointUrl(cfg.customEndpointUrl)
                    ?: return@runCatching emptyList()
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $safeApiKey")
                    .get()
                    .build()
            }
        }
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching emptyList()
            val payload = JSONObject(String(readBoundedResponseBytes(resp), Charsets.UTF_8))
            val discovered = ArrayList<String>()
            when (cfg.provider) {
                StudioStorageRepository.ByokCloudAiProvider.GEMINI -> {
                    val modelsArr = payload.optJSONArray("models") ?: return@runCatching emptyList()
                    for (i in 0 until modelsArr.length()) {
                        val item = modelsArr.optJSONObject(i) ?: continue
                        val methods = item.optJSONArray("supportedGenerationMethods")
                        var supportsGenerate = (methods == null)
                        if (methods != null) {
                            for (m in 0 until methods.length()) {
                                if (methods.optString(m) == "generateContent") {
                                    supportsGenerate = true
                                    break
                                }
                            }
                        }
                        if (!supportsGenerate) continue
                        val rawName = item.optString("name", "").removePrefix("models/").trim()
                        if (rawName.isNotEmpty() && isEligibleChatModelId(rawName, cfg.provider)) {
                            discovered.add(rawName)
                        }
                    }
                }
                StudioStorageRepository.ByokCloudAiProvider.OPENAI_COMPATIBLE -> {
                    val dataArr = payload.optJSONArray("data") ?: return@runCatching emptyList()
                    for (i in 0 until dataArr.length()) {
                        val item = dataArr.optJSONObject(i) ?: continue
                        val id = item.optString("id", "").trim()
                        if (id.isNotEmpty() && isEligibleChatModelId(id, cfg.provider)) {
                            discovered.add(id)
                        }
                    }
                }
            }
            discovered
        }
    }.getOrDefault(emptyList())

    private fun executeSingleCloudModelCall(
        client: OkHttpClient,
        cfg: StudioStorageRepository.ByokCloudAiConfig,
        safeApiKey: String,
        modelName: String,
        systemPrompt: String,
        userContent: String,
        maxOutputTokens: Int,
        enforceJsonMode: Boolean
    ): SingleCloudModelCallOutcome {
        val cleanModel = StudioStorageRepository.sanitizeModelName(modelName, cfg.provider)
        val request = when (cfg.provider) {
            StudioStorageRepository.ByokCloudAiProvider.GEMINI -> {
                val safeModel = URLEncoder.encode(cleanModel, "UTF-8")
                val targetUrl = YouTubeAudioSearchClient.validateSafeHttpsUrl(
                    "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent"
                ) ?: return SingleCloudModelCallOutcome(null, 0, "Invalid Gemini endpoint")
                val bodyJson = JSONObject().apply {
                    put("contents", JSONArray().apply {
                        put(JSONObject().apply {
                            put("parts", JSONArray().apply {
                                put(JSONObject().put("text", "$systemPrompt\n\n$userContent"))
                            })
                        })
                    })
                    put("generationConfig", JSONObject().apply {
                        if (enforceJsonMode) put("responseMimeType", "application/json")
                        put("temperature", 0.4)
                        put("maxOutputTokens", maxOutputTokens)
                    })
                }.toString()
                Request.Builder()
                    .url(targetUrl)
                    .header("x-goog-api-key", safeApiKey)
                    .header("Content-Type", "application/json")
                    .post(bodyJson.toRequestBody(BYOK_JSON_MEDIA_TYPE))
                    .build()
            }
            StudioStorageRepository.ByokCloudAiProvider.OPENAI_COMPATIBLE -> {
                val rawUrl = cfg.customEndpointUrl.trim()
                    .ifBlank { "https://api.openai.com/v1/chat/completions" }
                val targetUrl = YouTubeAudioSearchClient.validateSafeHttpsUrl(rawUrl)
                    ?: return SingleCloudModelCallOutcome(null, 0, "Blocked invalid/private HTTPS endpoint")
                val bodyJson = JSONObject().apply {
                    put("model", cleanModel)
                    put("temperature", 0.4)
                    put("max_tokens", maxOutputTokens)
                    if (enforceJsonMode) {
                        put("response_format", JSONObject().put("type", "json_object"))
                    }
                    put("messages", JSONArray().apply {
                        put(JSONObject().apply {
                            put("role", "system")
                            put("content", systemPrompt)
                        })
                        put(JSONObject().apply {
                            put("role", "user")
                            put("content", userContent)
                        })
                    })
                }.toString()
                Request.Builder()
                    .url(targetUrl)
                    .header("Authorization", "Bearer $safeApiKey")
                    .header("Content-Type", "application/json")
                    .post(bodyJson.toRequestBody(BYOK_JSON_MEDIA_TYPE))
                    .build()
            }
        }

        return runCatching {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@runCatching SingleCloudModelCallOutcome(null, resp.code, "HTTP ${resp.code}")
                }
                val rawBytes = readBoundedResponseBytes(resp)
                if (rawBytes.isEmpty()) {
                    return@runCatching SingleCloudModelCallOutcome(null, resp.code, "Empty response")
                }
                val payload = JSONObject(String(rawBytes, Charsets.UTF_8))
                val modelText = when (cfg.provider) {
                    StudioStorageRepository.ByokCloudAiProvider.GEMINI -> extractGeminiResponseText(payload)
                    StudioStorageRepository.ByokCloudAiProvider.OPENAI_COMPATIBLE -> extractOpenAiResponseText(payload)
                }
                if (modelText.isBlank()) {
                    SingleCloudModelCallOutcome(null, resp.code, "Empty model text")
                } else {
                    SingleCloudModelCallOutcome(modelText, resp.code, null)
                }
            }
        }.getOrElse { err ->
            SingleCloudModelCallOutcome(null, 0, err.javaClass.simpleName)
        }
    }

    private fun discoverAndProbeBestCloudModel(
        client: OkHttpClient,
        cfg: StudioStorageRepository.ByokCloudAiConfig
    ): CloudModelProbeSummary {
        val safeApiKey = StudioStorageRepository.sanitizeHttpHeaderApiKey(cfg.apiKey)
        if (safeApiKey.isEmpty()) {
            return CloudModelProbeSummary(null, 0, 0, "Invalid API key")
        }
        val discovered = getOrFetchAvailableCloudModels(client, cfg, safeApiKey)
        val candidates = buildRankedCloudModelCandidates(
            provider = cfg.provider,
            discoveredModels = discovered,
            preferredModel = cfg.effectiveModelName,
            prioritizePreferred = false,
            customEndpointUrl = cfg.customEndpointUrl
        )
        var tested = 0
        var lastError: String? = null
        val probeSystem = "Respond ONLY with JSON {\"ok\":true}."
        val probeUser = "Ping"
        for (model in candidates) {
            tested++
            var outcome = executeSingleCloudModelCall(
                client = client,
                cfg = cfg,
                safeApiKey = safeApiKey,
                modelName = model,
                systemPrompt = probeSystem,
                userContent = probeUser,
                maxOutputTokens = 256,
                enforceJsonMode = true
            )
            if (outcome.text == null && outcome.httpCode == 400) {
                outcome = executeSingleCloudModelCall(
                    client = client,
                    cfg = cfg,
                    safeApiKey = safeApiKey,
                    modelName = model,
                    systemPrompt = probeSystem,
                    userContent = probeUser,
                    maxOutputTokens = 256,
                    enforceJsonMode = false
                )
            }
            if (!outcome.text.isNullOrBlank()) {
                return CloudModelProbeSummary(
                    bestModel = model,
                    testedCount = tested,
                    availableCount = candidates.size,
                    failureReason = null
                )
            }
            lastError = outcome.errorSummary ?: lastError
            if (outcome.httpCode == 401) {
                return CloudModelProbeSummary(null, tested, candidates.size, "Invalid API key (HTTP 401)")
            }
        }
        return CloudModelProbeSummary(
            bestModel = null,
            testedCount = tested,
            availableCount = candidates.size,
            failureReason = lastError ?: "No reachable model"
        )
    }

    private fun normalizeCloudAiRemixJson(rawText: String): String {
        val trimmed = rawText.trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return rawText
        return runCatching {
            val obj = JSONObject(trimmed.substring(start, end + 1))
            if (!obj.has("deckATarget") && obj.has("deckA")) {
                obj.put("deckATarget", obj.get("deckA"))
            }
            if (!obj.has("deckBTarget") && obj.has("deckB")) {
                obj.put("deckBTarget", obj.get("deckB"))
            }
            if (!obj.has("crossfaderTarget") && obj.has("crossfader")) {
                obj.put("crossfaderTarget", obj.get("crossfader"))
            }
            obj.toString()
        }.getOrDefault(rawText)
    }

    private fun requestCloudAiRemixReply(
        client: OkHttpClient,
        manifold: RemixCopilotManifold100T,
        cfg: StudioStorageRepository.ByokCloudAiConfig,
        prompt: String,
        snap: SongMixerBetaState,
        ears: MixerAudioEarsTelemetry,
        leadDeck: MixerDeckId,
        currentStyle: AiDjStyle,
        allowRiserHpf: Boolean
    ): Result<CloudRemixSuccess> = runCatching {
        val systemPrompt = "You are a pro Studio AI DJ with FULL real-time mixer access across all stems, EQ, filters, " +
            "BPM-synced Beat FX, CDJ Slip Mode, beat loops, hot cues, vinyl brake, tempo, crossfader curve, and master stage. " +
            "Respond ONLY with a compact JSON object matching {\"replyText\":string,\"archetypeLabel\":string," +
            "\"crossfader\":float(-1..1)|null,\"crossfaderCurve\":\"CONSTANT_POWER\"|\"FAST_CUT\"|\"BASS_SWAP\"|null," +
            "\"syncBpmTargetDeck\":\"DECK_A\"|\"DECK_B\"|\"NONE\"|null," +
            "\"masterStereoWidth\":float(0.7..1.5)|null,\"masterClubBoost\":float(0..1)|null," +
            "\"requestedStyle\":string|null,\"releaseLoops\":bool," +
            "\"deckA\":{\"vocalsGain\":float(0..1.5),\"drumsGain\":float(0..1.5),\"harmonicsGain\":float(0..1.5)," +
            "\"vocalsMuted\":bool,\"drumsMuted\":bool,\"harmonicsMuted\":bool,\"eqLowGain\":float(0.7..1.5)," +
            "\"eqMidGain\":float(0.45..1.5),\"eqHighGain\":float(0.55..1.5),\"filterPosition\":float(-0.14..0.14)," +
            "\"beatFxType\":\"OFF\"|\"DUB_ECHO\"|\"BEAT_REPEAT\"|\"HALL_REVERB\"|\"JET_FLANGER\"," +
            "\"beatFxWet\":float(0..1),\"beatFxDivision\":\"1/4\"|\"1/2\"|\"3/4\"|\"1B\",\"slipMode\":bool," +
            "\"loopBeats\":0|1|2|4|8|null,\"hotCueSlot\":0..3|null,\"vinylBrake\":bool|null,\"tempoPercent\":float(-16..16)|null,\"play\":bool|null}," +
            "\"deckB\":{...}}. Never create walkie-talkie sound: keep eqLowGain>=0.70 and filterPosition in [-0.14, 0.14], " +
            "and enforce the 1-Vocal Rule (never play vocals on both decks simultaneously)."

        fun safeJsonDouble(value: Float, fallback: Double = 0.0): Double =
            if (value.isFinite()) value.toDouble() else fallback

        fun deckStateToJson(d: DeckUiState): JSONObject = JSONObject().apply {
            put("title", d.trackTitle.take(60))
            put("bpm", safeJsonDouble(d.effectiveBpm, 120.0))
            put("camelotKey", d.detectedCamelotKey)
            put("isPlaying", d.isPlaying)
            put("vocalsGain", safeJsonDouble(d.vocalsGain, 1.0))
            put("drumsGain", safeJsonDouble(d.drumsGain, 1.0))
            put("harmonicsGain", safeJsonDouble(d.harmonicsGain, 1.0))
            put("vocalsMuted", d.vocalsMuted)
            put("drumsMuted", d.drumsMuted)
            put("harmonicsMuted", d.harmonicsMuted)
            put("eqLowGain", safeJsonDouble(d.eqLowGain, 1.0))
            put("eqMidGain", safeJsonDouble(d.eqMidGain, 1.0))
            put("eqHighGain", safeJsonDouble(d.eqHighGain, 1.0))
            put("filterPosition", safeJsonDouble(d.filterPosition, 0.0))
            put("beatFxType", d.beatFxType.name)
            put("beatFxWet", safeJsonDouble(d.beatFxWet, 0.0))
            put("beatFxDivision", d.beatFxDivision.label)
            put("slipMode", d.slipModeEnabled)
            put("activeLoopBeats", d.activeLoopBeats ?: 0)
        }

        val userStateContext = "Mix state: " + JSONObject().apply {
            put("prompt", prompt.take(400))
            put("leadDeck", leadDeck.name)
            put("style", currentStyle.label)
            put("aiDjPhase", aiDjPhase.name)
            put("crossfader", safeJsonDouble(snap.crossfader, 0.5))
            put("crossfaderCurve", snap.crossfaderCurve.name)
            put("harmonicKeyMatch", snap.harmonicKeyMatch)
            put("masterStereoWidth", safeJsonDouble(snap.masterStereoWidth, 1.0))
            put("masterClubBoost", safeJsonDouble(snap.masterClubBoost, 0.0))
            put("deckATitle", snap.deckA.trackTitle.take(60))
            put("deckBTitle", snap.deckB.trackTitle.take(60))
            put("deckABpm", safeJsonDouble(snap.deckA.effectiveBpm, 120.0))
            put("deckBBpm", safeJsonDouble(snap.deckB.effectiveBpm, 120.0))
            put("deckA", deckStateToJson(snap.deckA))
            put("deckB", deckStateToJson(snap.deckB))
            put("bassClash", safeJsonDouble(ears.bassClashScore, 0.0))
            put("vocalClash", safeJsonDouble(ears.vocalClashScore, 0.0))
            put("mudScore", safeJsonDouble(ears.mudScore, 0.0))
        }.toString()

        val safeApiKey = StudioStorageRepository.sanitizeHttpHeaderApiKey(cfg.apiKey)
        if (safeApiKey.isEmpty()) {
            throw IllegalArgumentException("Invalid Cloud AI API key")
        }

        val primaryModel = StudioStorageRepository.sanitizeModelName(cfg.effectiveModelName, cfg.provider)
        val maxTokens = if (cfg.provider == StudioStorageRepository.ByokCloudAiProvider.GEMINI) 2048 else 1024

        fun tryModel(modelId: String): Pair<RemixCopilotManifold100T.RemixChatResolution?, SingleCloudModelCallOutcome> {
            var outcome = executeSingleCloudModelCall(
                client = client,
                cfg = cfg,
                safeApiKey = safeApiKey,
                modelName = modelId,
                systemPrompt = systemPrompt,
                userContent = userStateContext,
                maxOutputTokens = maxTokens,
                enforceJsonMode = true
            )
            if (outcome.text == null && outcome.httpCode == 400) {
                outcome = executeSingleCloudModelCall(
                    client = client,
                    cfg = cfg,
                    safeApiKey = safeApiKey,
                    modelName = modelId,
                    systemPrompt = systemPrompt,
                    userContent = userStateContext,
                    maxOutputTokens = maxTokens,
                    enforceJsonMode = false
                )
            }
            val parsed = outcome.text?.let { raw ->
                manifold.parseAndClampCloudAiRemixJson(
                    rawJson = normalizeCloudAiRemixJson(raw),
                    deckA = snap.deckA,
                    deckB = snap.deckB,
                    crossfader = snap.crossfader,
                    leadDeck = leadDeck,
                    allowRiserHpf = allowRiserHpf
                )
            }
            val finalOutcome = if (outcome.text != null && parsed == null) {
                outcome.copy(errorSummary = "Malformed JSON")
            } else {
                outcome
            }
            return parsed to finalOutcome
        }

        // 1. Try the active/verified model first (zero extra round-trips when it works)
        var attempts = 1
        val (primaryParsed, primaryOutcome) = tryModel(primaryModel)
        if (primaryParsed != null) {
            return@runCatching CloudRemixSuccess(
                resolution = primaryParsed,
                modelUsed = primaryModel,
                autoSwitched = false,
                modelsTried = attempts
            )
        }
        if (primaryOutcome.httpCode == 401) {
            throw IllegalStateException("Invalid API key (HTTP 401)")
        }

        // 2. Active model failed -> discover EVERY available model from the provider and test in best-first order!
        var lastError = primaryOutcome.errorSummary ?: "HTTP ${primaryOutcome.httpCode}"
        val discovered = getOrFetchAvailableCloudModels(client, cfg, safeApiKey)
        val fallbackCandidates = buildRankedCloudModelCandidates(
            provider = cfg.provider,
            discoveredModels = discovered,
            preferredModel = primaryModel,
            prioritizePreferred = false,
            customEndpointUrl = cfg.customEndpointUrl
        ).filterNot { it == primaryModel }

        for (candidateModel in fallbackCandidates) {
            attempts++
            val (parsed, outcome) = tryModel(candidateModel)
            if (parsed != null) {
                return@runCatching CloudRemixSuccess(
                    resolution = parsed,
                    modelUsed = candidateModel,
                    autoSwitched = true,
                    modelsTried = attempts
                )
            }
            lastError = outcome.errorSummary ?: lastError
            if (outcome.httpCode == 401) {
                throw IllegalStateException("Invalid API key (HTTP 401)")
            }
        }
        throw IllegalStateException("tried $attempts models: $lastError")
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

    fun setDeckBeatFxType(deck: MixerDeckId, type: DeckBeatFxType) {
        engine?.setDeckBeatFxType(deck, type)
        syncSnapshot()
    }

    fun setDeckBeatFxWet(deck: MixerDeckId, wet: Float) {
        engine?.setDeckBeatFxWet(deck, wet)
        syncSnapshot()
    }

    fun setDeckBeatFxDivision(deck: MixerDeckId, division: BeatFxDivision) {
        engine?.setDeckBeatFxDivision(deck, division)
        syncSnapshot()
    }

    fun setDeckSlipMode(deck: MixerDeckId, enabled: Boolean) {
        engine?.setDeckSlipMode(deck, enabled)
        syncSnapshot()
    }

    fun setMasterStereoWidth(width: Float) {
        engine?.setMasterStereoWidth(width)
        syncSnapshot()
    }

    fun setMasterClubBoost(boost: Float) {
        engine?.setMasterClubBoost(boost)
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
            YouTubeAudioSearchClient.clearMemoryCaches()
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
            cloudAiChatJob?.cancel()
            cloudAiChatJob = null
            cloudAiDjJob?.cancel()
            cloudAiDjJob = null
            cloudAiQuickActionJob?.cancel()
            cloudAiQuickActionJob = null
            cloudModelProbeJob?.cancel()
            cloudModelProbeJob = null
            lastCloudAiDjSteerMs = 0L
            cloudAiDjLastPhase = null
            clearCachedCloudModelsInternal()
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
            resetAiDjStateMachineInternal(0L)
            aiDjLeadDeck = MixerDeckId.DECK_A
            byokCloudAiConfig = StudioStorageRepository.ByokCloudAiConfig()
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
                preferHqMdxModel = preferHqMdxModel,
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
            preferHqMdxModel = preferHqMdxModel,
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
        if (!file.exists() || !file.isFile || file.length() > MAX_TRACKS_JSON_BYTES) return emptyList()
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
            file.parentFile?.mkdirs()
            val bytes = arr.toString().toByteArray(Charsets.UTF_8)
            val tmpFile = File(file.parentFile, "${file.name}.tmp")
            try {
                FileOutputStream(tmpFile).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                if (!tmpFile.renameTo(file)) {
                    if (file.exists()) file.delete()
                    if (!tmpFile.renameTo(file)) {
                        tmpFile.copyTo(file, overwrite = true)
                        tmpFile.delete()
                    }
                }
            } finally {
                if (tmpFile.exists()) runCatching { tmpFile.delete() }
            }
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
        internal const val AI_DJ_MAX_PHRASE_LOOP_MS = 8_000L // 4B/8B loop max 6-10s
        internal const val AI_DJ_MAX_ROLL_LOOP_MS = 3_000L // 2B/1B buildup roll max 2-4s
        internal const val AI_DJ_LOOP_COOLDOWN_MS = 12_000L // 12s per-deck cooldown after loop release
        internal const val AI_DJ_LEAD_GROOVE_DEFAULT_MS = 32_000L // 30-45s Lead Groove phase
        private const val AI_DJ_STYLE_HISTORY_LIMIT = 3
        private const val SAVED_TRACKS_FILE_NAME = "youtube_saved_tracks.json"
        private const val RECENT_TRACKS_FILE_NAME = "youtube_recent_tracks.json"
        private const val MAX_TRACKS_JSON_BYTES = 256 * 1024L
        private const val MAX_CLOUD_RESPONSE_BYTES = 256 * 1024
        private const val MAX_CLOUD_MODELS_TO_PROBE = 12
        private const val CLOUD_MODELS_CACHE_TTL_MS = 10 * 60 * 1000L
        private const val CLOUD_AI_DJ_STEER_INTERVAL_MS = 12_000L
        private val BYOK_JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        @Volatile
        internal var activeInstance: SongMixerBetaViewModel? = null
    }
}
