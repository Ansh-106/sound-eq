package com.example.viewmodel

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.MediaSessionTrackListener
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioAudioService
import com.example.audio.StudioEqTileHelper
import com.example.data.StudioStorageRepository
import com.example.dsp.DeviceAcousticManifold100M
import com.example.dsp.DeviceMediaAgent
import com.example.dsp.Master360MotionEngine
import com.example.dsp.SongIqEngine
import com.example.model.AppTab
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DetectedOutputDevice
import com.example.model.DeviceCategory100M
import com.example.model.DevicePresetMatch100M
import com.example.model.DeviceProfile
import com.example.model.EqBandHelper
import com.example.model.EqMode
import com.example.model.IndustryPresetCatalog
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.PeqFilterType
import com.example.model.PerAppProfileRule
import com.example.dsp.HardwareDspController
import com.example.model.SpatialRenderMode
import com.example.model.SoundSeparationMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import com.example.model.StudioEqUiState
import com.example.model.StudioPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

class StudioEqViewModel(application: Application) : AndroidViewModel(application) {

    private val storage = StudioStorageRepository(File(application.filesDir, "studio_eq_data"))
    private val bankEngine = StudioAudioRuntime.getBankEngine(application)
    private val phoneManifold = StudioAudioRuntime.getPhoneSpeakerManifold(application)
    private val deviceManifold100M = StudioAudioRuntime.getDeviceManifold100M(application)
    private val allGenreManifold100M = StudioAudioRuntime.getAllGenreManifold100M(application)
    private val absoluteManifold1B = StudioAudioRuntime.getAbsoluteManifold1B(application)
    private val songIqEngine = StudioAudioRuntime.getSongIqEngine(application)
    private val deviceMediaAgent = DeviceMediaAgent(deviceManifold100M, phoneManifold, songIqEngine, absoluteManifold1B)

    private val initialSettings = storage.loadSettings()
    private val deviceMemory: ConcurrentHashMap<AudioTarget, DeviceProfile> =
        ConcurrentHashMap(storage.loadDeviceMemory(initialSettings.manualDeviceTypeOverrides))
    private val preferredDeviceProfiles: ConcurrentHashMap<String, DeviceProfile> =
        ConcurrentHashMap(storage.loadPreferredDeviceProfiles(initialSettings.manualDeviceTypeOverrides))
    private val deviceTasteResiduals: ConcurrentHashMap<String, StudioStorageRepository.DeviceTasteResidual> =
        ConcurrentHashMap(storage.loadTasteResiduals())
    private val lastAiBaselineBands10: ConcurrentHashMap<String, List<Float>> = ConcurrentHashMap()
    private val lastAiBaselineSpatialWidth: ConcurrentHashMap<String, Float> = ConcurrentHashMap()
    private val outputKindMemory: ConcurrentHashMap<ConnectedOutputKind, DeviceProfile> =
        ConcurrentHashMap()
    @Volatile
    private var lastAppliedOutputDevice: DetectedOutputDevice? = null
    private var preAiSnapshot: DeviceProfile? = null
    private var lastProcessedTrackKey: String = ""
    private var lastAppliedPerAppPkg: String = ""
    @Volatile
    private var aiGenerationJob: Job? = null
    @Volatile
    private var btVideoTrackDebounceJob: Job? = null
    @Volatile
    private var presetGainRampJob: Job? = null
    @Volatile
    private var manualPresetOverrideSongKey: String? = null
    @Volatile
    internal var btVideoTrackDebounceCancelledCount: Int = 0
        private set
    @Volatile
    internal var btVideoTrackDebounceExecutedCount: Int = 0
        private set
    private val aiGenerationSeq = AtomicLong(0L)

    private fun cancelAiGeneration(): Long {
        val nextSeq = aiGenerationSeq.incrementAndGet()
        aiGenerationJob?.cancel()
        aiGenerationJob = null
        return nextSeq
    }

    private fun cancelBtVideoTrackDebounce() {
        if (btVideoTrackDebounceJob?.isActive == true) {
            btVideoTrackDebounceCancelledCount++
        }
        btVideoTrackDebounceJob?.cancel()
        btVideoTrackDebounceJob = null
    }
    private val persistLock = Any()
    private var persistDeviceMemoryJob: Job? = null
    @OptIn(ExperimentalCoroutinesApi::class)
    private val persistWriteDispatcher = Dispatchers.IO.limitedParallelism(1)
    @Volatile
    private var hasPendingDeviceMemoryWrite: Boolean = false
    private val liveFftLock = Any()
    @OptIn(ExperimentalCoroutinesApi::class)
    private val liveSpectrumDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val spectrumHandoffLock = Any()
    private val spectrumHandoffBuf = FloatArray(7)
    private val spectrumDrainBuf = FloatArray(7)
    private val mainSpectrumScratch = FloatArray(7)
    private val hasPendingSpectrumFrame = AtomicBoolean(false)
    private val spectrumDrainScheduled = AtomicBoolean(false)
    private val prevLiveFft7 = FloatArray(7) { 0.5f }
    private var hasPrevLiveFft = false
    private var lastLiveTeleportMs = 0L
    private var liveTeleportStep = 0
    private var lastSmartAutoRescoreMs = 0L

    private val acousticCritic = com.example.dsp.SelfImprovingAcousticCritic()
    @Volatile
    private var hasPendingTasteWrite: Boolean = false

    fun getLatestAcousticQualitySnapshot(): com.example.dsp.SelfImprovingAcousticCritic.AcousticQualitySnapshot =
        acousticCritic.latestSnapshot

    private fun <V> putBoundedDeviceMap(map: ConcurrentHashMap<String, V>, key: String, value: V, maxEntries: Int = 24) {
        if (map.size >= maxEntries && !map.containsKey(key)) {
            val evictKey = map.keys.firstOrNull { it != key }
            if (evictKey != null) map.remove(evictKey)
        }
        map[key] = value
    }

    private fun trimIdleCachesOnMemoryPressure(level: Int) {
        val activeKey = activeTasteDeviceKey(_uiState.value)
        if (lastAiBaselineBands10.size > 4) {
            lastAiBaselineBands10.keys.filter { it != activeKey }.forEach { lastAiBaselineBands10.remove(it) }
        }
        if (lastAiBaselineSpatialWidth.size > 4) {
            lastAiBaselineSpatialWidth.keys.filter { it != activeKey }.forEach { lastAiBaselineSpatialWidth.remove(it) }
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            acousticCritic.resetWindow()
        }
    }

    private fun activeTasteDeviceKey(state: StudioEqUiState = _uiState.value): String =
        DeviceMediaAgent.normalizeDeviceKey(state.liveDeviceName)
            .ifBlank { state.liveOutputKind.id }
            .take(48)

    private fun activeTasteResidual(state: StudioEqUiState = _uiState.value): StudioStorageRepository.DeviceTasteResidual? {
        if (!state.aiAccessEnabled) return null
        return deviceTasteResiduals[activeTasteDeviceKey(state)]
    }

    private fun restoreTrainedWeightsForDeviceKey(deviceKey: String) {
        val saved = deviceTasteResiduals[deviceKey]?.trainedSepWeights
        if (saved != null && saved.size == 5) {
            acousticCritic.loadTrainedSeparationWeights(saved)
            StudioAudioRuntime.hardwareDsp.updateTrainedSeparationWeightsZeroAlloc(
                vocal = saved[0],
                subBass = saved[1],
                bassDrum = saved[2],
                melody = saved[3],
                airPercussion = saved[4]
            )
        } else {
            acousticCritic.resetTrainedWeights()
            StudioAudioRuntime.hardwareDsp.updateTrainedSeparationWeightsZeroAlloc()
        }
    }

    private fun persistTasteResidualsAsync() {
        hasPendingTasteWrite = true
        val snapshot = deviceTasteResiduals.toMap()
        viewModelScope.launch(persistWriteDispatcher) {
            storage.saveTasteResiduals(snapshot)
            hasPendingTasteWrite = false
        }
    }

    private fun recordManualTasteEdit(
        newBands10: List<Float>? = null,
        newSpatialWidth: Float? = null
    ) {
        val state = _uiState.value
        val devKey = activeTasteDeviceKey(state)
        val bandDiffs = if (newBands10 != null && newBands10.size == 10) {
            val base = lastAiBaselineBands10[devKey]?.takeIf { it.size == 10 } ?: List(10) { 0f }
            List(10) { i -> (newBands10[i] - base[i]).coerceIn(-4.5f, 4.5f) }
        } else {
            null
        }
        val widthDiff = if (newSpatialWidth != null && newSpatialWidth.isFinite()) {
            val baseW = lastAiBaselineSpatialWidth[devKey] ?: 1.18f
            (newSpatialWidth - baseW).coerceIn(-0.60f, 0.60f)
        } else {
            null
        }
        val updated = StudioStorageRepository.updateResidualEma(
            existing = deviceTasteResiduals[devKey],
            bandDiffs = bandDiffs,
            spatialWidthDiff = widthDiff
        )
        putBoundedDeviceMap(deviceTasteResiduals, devKey, updated)
        _uiState.update {
            it.copy(
                learnedTasteSampleCount = updated.sampleCount,
                learnedTasteDeviceLabel = it.liveDeviceName
            )
        }
        persistTasteResidualsAsync()
    }

    fun resetLearnedTasteForActiveDevice() {
        val state = _uiState.value
        val devKey = activeTasteDeviceKey(state)
        val removed = deviceTasteResiduals.remove(devKey) != null
        acousticCritic.resetTrainedWeights()
        StudioAudioRuntime.hardwareDsp.updateTrainedSeparationWeightsZeroAlloc()
        _uiState.update {
            it.copy(
                learnedTasteSampleCount = 0,
                learnedTasteDeviceLabel = it.liveDeviceName,
                snackbarMessage = if (removed) {
                    "Reset learned taste for ${state.liveDeviceName}"
                } else {
                    "Learned taste already neutral for ${state.liveDeviceName}"
                }
            )
        }
        persistTasteResidualsAsync()
    }

    fun saveByokCloudAiConfig(
        providerId: String,
        apiKey: String,
        modelName: String,
        endpointUrl: String = ""
    ) {
        val provider = StudioStorageRepository.ByokCloudAiProvider.fromId(providerId)
        val trimmedEndpoint = endpointUrl.trim()
        if (provider == StudioStorageRepository.ByokCloudAiProvider.OPENAI_COMPATIBLE && trimmedEndpoint.isNotEmpty()) {
            val validated = com.example.data.YouTubeAudioSearchClient.validateSafeHttpsUrl(trimmedEndpoint)
            if (validated == null) {
                _uiState.update {
                    it.copy(snackbarMessage = "Blocked invalid or private HTTPS endpoint URL")
                }
                return
            }
        }
        val existing = storage.loadByokCloudAiConfig()
        val effectiveKey = apiKey.trim().ifBlank { existing.apiKey }
        val saved = storage.saveByokCloudAiConfig(
            StudioStorageRepository.ByokCloudAiConfig(
                provider = provider,
                apiKey = effectiveKey,
                modelName = modelName.trim().ifBlank { provider.defaultModel },
                customEndpointUrl = trimmedEndpoint
            )
        )
        _uiState.update {
            it.copy(
                byokProviderId = saved.provider.id,
                byokMaskedKey = saved.maskedKey,
                byokModelName = saved.effectiveModelName,
                byokEndpointUrl = saved.customEndpointUrl,
                hasByokApiKey = saved.hasApiKey,
                snackbarMessage = if (saved.hasApiKey) {
                    "Saved ${saved.provider.label} BYOK key (${saved.maskedKey})"
                } else {
                    "Saved Cloud AI Brain settings (Local 100T active)"
                }
            )
        }
        SongMixerBetaViewModel.activeInstance?.refreshByokConfig()
    }

    fun clearByokCloudAiConfig() {
        storage.clearByokCloudAiConfig()
        val emptyCfg = StudioStorageRepository.ByokCloudAiConfig()
        _uiState.update {
            it.copy(
                byokProviderId = emptyCfg.provider.id,
                byokMaskedKey = "",
                byokModelName = emptyCfg.effectiveModelName,
                byokEndpointUrl = "",
                hasByokApiKey = false,
                snackbarMessage = "Cleared Cloud AI API key — using Local 100T engine"
            )
        }
        SongMixerBetaViewModel.activeInstance?.refreshByokConfig()
    }

    fun refreshByokConfig() {
        val cfg = storage.loadByokCloudAiConfig()
        _uiState.update {
            it.copy(
                byokProviderId = cfg.provider.id,
                byokMaskedKey = cfg.maskedKey,
                byokModelName = cfg.effectiveModelName,
                byokEndpointUrl = cfg.customEndpointUrl,
                hasByokApiKey = cfg.hasApiKey
            )
        }
    }

    private fun currentLiveFftOrDefault(track: MediaTrackInfo): FloatArray {
        synchronized(liveFftLock) {
            if (hasPrevLiveFft) {
                var sum = 0f
                for (v in prevLiveFft7) sum += v
                if (sum > 0.35f) return prevLiveFft7.copyOf()
            }
        }
        return songIqEngine.defaultEnvelopeForTrack(track)
    }

    private val _uiState = MutableStateFlow(StudioEqUiState())
    val uiState: StateFlow<StudioEqUiState> = _uiState.asStateFlow()

    init {
        activeVmInstance.set(this)
        val settings = initialSettings
        val effectiveAiAuto = settings.aiAccessEnabled && settings.aiAutoEqEnabled
        com.example.audio.StudioEqPipeline.setAiAccessEnabled(settings.aiAccessEnabled)
        StudioAudioRuntime.aiAutoEqActive = effectiveAiAuto
        val effectiveAutoRoute = settings.aiAccessEnabled &&
            settings.aiFlowMapEnabled &&
            settings.flowAiMode &&
            !settings.userOverrodeFlowMap

        if (!settings.userOverrodeFlowMap) {
            for (target in AudioTarget.entries) {
                val raw = deviceMemory[target] ?: DeviceProfile.defaultFor(target)
                val migratedPct = raw.speakerNodePercentages.toMutableMap()
                val migratedGains = raw.speakerNodeGains.toMutableMap()
                val normalizedRoute = SpeakerNode.allNodeKeys
                normalizedRoute.forEach { key ->
                    val defaultPct = if (key == SpeakerNode.MASTER.key) 100 else 85
                    if (!raw.customRoute.contains(key) || (migratedPct[key] ?: 0) <= 1) {
                        migratedPct[key] = defaultPct
                        migratedGains[key] = defaultPct / 100f
                    }
                }
                deviceMemory[target] = raw.copy(
                    customRoute = normalizedRoute,
                    speakerNodePercentages = migratedPct,
                    speakerNodeGains = migratedGains
                )
            }
        }

        for (target in AudioTarget.entries) {
            val existing = deviceMemory[target] ?: DeviceProfile.defaultFor(target)
            deviceMemory[target] = existing.copy(
                soundSeparationEnabled = settings.soundSeparationEnabled,
                soundSeparationMode = settings.soundSeparationMode,
                soundSeparationStrength = settings.soundSeparationStrength
            )
        }
        val baseInitialProfile = (deviceMemory[settings.activeTarget]
            ?: DeviceProfile.defaultFor(settings.activeTarget))
            .copy(
                soundSeparationEnabled = settings.soundSeparationEnabled,
                soundSeparationMode = settings.soundSeparationMode,
                soundSeparationStrength = settings.soundSeparationStrength
            )
        val initialProfile = if (effectiveAutoRoute) {
            val initTarget = if (settings.activeTarget == AudioTarget.AUTO) AudioTarget.PHONE_SPEAKER else settings.activeTarget
            val decision = songIqEngine.evaluateFlowSpeakerLayout(
                fft7 = floatArrayOf(1.0f, 1.0f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f),
                trackFlavor = "Warm Groove",
                effectiveTarget = initTarget,
                spatialWidth = baseInitialProfile.spatialWidth,
                spatialDepth = baseInitialProfile.spatialDepth,
                vocalFocus = baseInitialProfile.stereoVocalCenterFocus,
                currentProfile = baseInitialProfile,
                isMidShift = false,
                sensitivity = settings.midShiftSensitivity,
                lockedNodes = settings.lockedFlowNodes,
                trackTitle = "Live Acoustic Stream"
            )
            baseInitialProfile.copy(
                customRoute = decision.customRoute,
                speakerPositions = decision.speakerPositions,
                speakerNodeGains = decision.speakerNodeGains,
                speakerNodePercentages = decision.speakerNodePercentages,
                soundSeparationEnabled = settings.soundSeparationEnabled,
                soundSeparationMode = settings.soundSeparationMode,
                soundSeparationStrength = settings.soundSeparationStrength
            ).also { deviceMemory[settings.activeTarget] = it }
        } else {
            baseInitialProfile
        }
        val userPresets = storage.loadUserPresets()

        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = settings.dolbyAtmosSynergyAuto
        val (initialDolbyDetected, initialDolbyName) = StudioAudioRuntime.refreshDolbyAtmosState(getApplication())
        val effectiveInitialDolbySynergy = StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled
        val initialDolbyAutoEngaged = StudioAudioRuntime.dolbySynergyAutoEngaged.value

        val initialByok = storage.loadByokCloudAiConfig()

        _uiState.value = StudioEqUiState(
            activeTarget = settings.activeTarget,
            profile = initialProfile,
            autoRouteMode = effectiveAutoRoute,
            aiAccessEnabled = settings.aiAccessEnabled,
            aiPresetsEnabled = settings.aiPresetsEnabled,
            aiMasterDspEnabled = settings.aiMasterDspEnabled,
            aiIndustryRackEnabled = settings.aiIndustryRackEnabled,
            aiBetaDspEnabled = settings.aiBetaDspEnabled,
            aiSpatial3dEnabled = settings.aiSpatial3dEnabled,
            aiFlowMapEnabled = settings.aiFlowMapEnabled,
            aiTenBandEnabled = settings.aiTenBandEnabled,
            aiFifteenBandEnabled = settings.aiFifteenBandEnabled,
            aiPeqEnabled = settings.aiPeqEnabled,
            aiEnhancersEnabled = settings.aiEnhancersEnabled,
            aiSoundSeparationEnabled = settings.aiSoundSeparationEnabled,
            aiSoundSeparationStrengthEnabled = settings.aiSoundSeparationStrengthEnabled,
            aiOrbitSpeedEnabled = settings.aiOrbitSpeedEnabled,
            aiOrbitRadiusEnabled = settings.aiOrbitRadiusEnabled,
            aiLrBalanceEnabled = settings.aiLrBalanceEnabled,
            aiMsImagerEnabled = settings.aiMsImagerEnabled,
            aiSubExciterEnabled = settings.aiSubExciterEnabled,
            aiMultibandGlueEnabled = settings.aiMultibandGlueEnabled,
            aiTruePeakLimiterEnabled = settings.aiTruePeakLimiterEnabled,
            flowAiMode = settings.flowAiMode,
            soundSeparationEnabled = settings.soundSeparationEnabled,
            soundSeparationMode = settings.soundSeparationMode,
            soundSeparationStrength = settings.soundSeparationStrength,
            effectiveSoundSeparationMode = initialProfile.effectiveSoundSeparationMode,
            userOverrodeSoundSeparationMode = settings.userOverrodeSoundSeparationMode,
            userOverrodeSoundSeparationStrength = settings.userOverrodeSoundSeparationStrength,
            dspSource = settings.dspSource,
            activeMatchedPresetTitle = if (initialProfile.profileName.startsWith("Song IQ:") || initialProfile.profileName == "Custom EQ" || initialProfile.profileName.startsWith("Smart Auto")) null else initialProfile.profileName,
            smartAutoActive = settings.aiAccessEnabled && settings.aiAutoEqEnabled && settings.aiPresetsEnabled && !settings.userOverrodePresets,
            bypass = settings.bypass,
            aiAutoEqEnabled = effectiveAiAuto,
            autoTuneEnabled = settings.autoTuneEnabled,
            clippingGuard = settings.clippingGuard,
            midShiftSensitivity = settings.midShiftSensitivity,
            userOverrodeMidShift = settings.userOverrodeMidShift,
            dolbyAtmosSynergyAuto = effectiveInitialDolbySynergy,
            dolbySynergyAutoEngaged = initialDolbyAutoEngaged,
            dolbyAtmosDetected = initialDolbyDetected,
            dolbyAtmosName = initialDolbyName,
            darkTheme = settings.darkTheme,
            userOverrodePresets = settings.userOverrodePresets,
            userOverrodeTenBand = settings.userOverrodeTenBand,
            userOverrodeFifteenBand = settings.userOverrodeFifteenBand,
            userOverrodePeq = settings.userOverrodePeq,
            userOverrodeEnhancers = settings.userOverrodeEnhancers,
            userOverrodeMasterDsp = settings.userOverrodeMasterDsp,
            userOverrodeIndustryRack = settings.userOverrodeIndustryRack,
            userOverrodeMsImager = settings.userOverrodeMsImager,
            userOverrodeSubExciter = settings.userOverrodeSubExciter,
            userOverrodeMultibandGlue = settings.userOverrodeMultibandGlue,
            userOverrodeTruePeakLimiter = settings.userOverrodeTruePeakLimiter,
            userOverrodeLrBalance = settings.userOverrodeLrBalance,
            userOverrodeBetaDsp = settings.userOverrodeBetaDsp,
            userOverrodeSpatial = settings.userOverrodeSpatial,
            userOverrodeStereoLayout = settings.userOverrodeStereoLayout,
            userOverrodeFlowMap = settings.userOverrodeFlowMap,
            userOverrodeOrbitSpeed = settings.userOverrodeOrbitSpeed,
            userOverrodeOrbitRadius = settings.userOverrodeOrbitRadius,
            lockedFlowNodes = settings.lockedFlowNodes,
            userLockedPeqBands = settings.userLockedPeqBands,
            userPinnedBassBoost = settings.userPinnedBassBoost,
            userPinnedVocalClarity = settings.userPinnedVocalClarity,
            userPinnedTrebleAir = settings.userPinnedTrebleAir,
            userPinnedSpeakerProtection = settings.userPinnedSpeakerProtection,
            phoneManifold5MActive = settings.activeTarget == AudioTarget.PHONE_SPEAKER,
            loudnessMatchedBypass = settings.loudnessMatchedBypass,
            showRtaOverlay = settings.showRtaOverlay,
            perAppAutoProfilesEnabled = settings.perAppAutoProfilesEnabled,
            perAppProfileRules = settings.perAppProfileRules,
            userPresets = userPresets,
            presetOrderIds = settings.presetOrderIds,
            hiddenBuiltInPresetIds = settings.hiddenBuiltInPresetIds,
            manualDeviceTypeOverrides = settings.manualDeviceTypeOverrides,
            learnedTasteSampleCount = deviceTasteResiduals[DeviceMediaAgent.normalizeDeviceKey("Phone Internal Speaker")]?.sampleCount ?: 0,
            learnedTasteDeviceLabel = "Phone Internal Speaker",
            master360OrbitEnabled = settings.master360OrbitEnabled,
            masterOrbitMode = settings.masterOrbitMode,
            masterOrbitSpeed = settings.masterOrbitSpeed,
            masterOrbitRadius = settings.masterOrbitRadius,
            liveMasterPosition = initialProfile.speakerPositions[SpeakerNode.MASTER.key]
                ?: SpeakerCoordinate(0.50f, 0.50f),
            bankRecordCount = bankEngine.dspTotalRecords,
            eqLutRecordCount = bankEngine.eqTotalRecords,
            stereoPreLayoutRecordCount = bankEngine.stereoTotalRecords,
            byokProviderId = initialByok.provider.id,
            byokMaskedKey = initialByok.maskedKey,
            byokModelName = initialByok.effectiveModelName,
            byokEndpointUrl = initialByok.customEndpointUrl,
            hasByokApiKey = initialByok.hasApiKey
        )
        StudioAudioRuntime.aiAutoEqActive = effectiveAiAuto
        StudioAudioRuntime.updateLockedFlowNodes(settings.lockedFlowNodes)
        pushMaster360Runtime(_uiState.value)
        restoreTrainedWeightsForDeviceKey(DeviceMediaAgent.normalizeDeviceKey("Phone Internal Speaker"))

        StudioAudioRuntime.onLiveSpectrumFrame = { fft7 ->
            dispatchLiveSpectrumFrame(fft7)
        }
        StudioAudioRuntime.onMemoryTrimCallback = { level ->
            trimIdleCachesOnMemoryPressure(level)
        }
        observeRuntimeFlows()
        pushProfileToHardware()
        refreshPermissionsAndDiagnostics()

        viewModelScope.launch(Dispatchers.IO) {
            com.example.audio.StudioEqPipeline.initializeManifoldsOffMain(getApplication())
            val initialFeatured = deviceManifold100M.search("", 20)
            _uiState.update {
                val totalRows = bankEngine.dspTotalRecords + bankEngine.eqTotalRecords + bankEngine.stereoTotalRecords
                it.copy(
                    bankRecordCount = bankEngine.dspTotalRecords,
                    eqLutRecordCount = bankEngine.eqTotalRecords,
                    stereoPreLayoutRecordCount = bankEngine.stereoTotalRecords,
                    coreDspLookupUs = StudioAudioRuntime.coreDspLookupUs.value,
                    coreDspMappedBytes = StudioAudioRuntime.coreDspMappedBytes.value,
                    deviceSearchResults = if (it.deviceSearchQuery.isBlank() && it.deviceSearchResults.isEmpty()) {
                        initialFeatured
                    } else {
                        it.deviceSearchResults
                    },
                    aiStatusText = if (it.aiAccessEnabled) {
                        if (it.aiAutoEqEnabled) {
                            "Smart Audio Tracking Active — Triple-AI, 5M Phone-360 & Judge ($totalRows rows)"
                        } else {
                            "Triple-AI, 11M DSP, 5M Phone-360 & 1M Stereo Ready ($totalRows rows)"
                        }
                    } else {
                        "AI Access OFF — 100% Manual Studio Control"
                    }
                )
            }
            detectInitialAudioOutput()
        }
    }

    private fun detectInitialAudioOutput() {
        val ctx = getApplication<Application>()
        val alreadyReceivedLiveDevice = lastAppliedOutputDevice != null
        StudioAudioRuntime.registerRealTimeDeviceMonitor(ctx, refreshNow = false)
        val am = ctx.getSystemService(AudioManager::class.java)
        if (!alreadyReceivedLiveDevice) {
            val detected = if (am != null) {
                val outputs = StudioAudioRuntime.queryActiveMediaOutputDevices(am)
                if (outputs.isEmpty() && StudioAudioRuntime.liveOutputDevice.value.kind != ConnectedOutputKind.PHONE_SPEAKER) {
                    StudioAudioRuntime.liveOutputDevice.value
                } else {
                    StudioAudioRuntime.detectPrimaryOutputDetails(outputs, ctx)
                }
            } else {
                StudioAudioRuntime.liveOutputDevice.value
            }
            if (lastAppliedOutputDevice != detected) {
                StudioAudioRuntime.updateDetectedOutput(detected)
            }
        }
        if (am != null && am.isMusicActive) {
            StudioAudioRuntime.updateAudioActive(true)
        }
    }

    private fun preferredDeviceKey(detected: DetectedOutputDevice, kind: ConnectedOutputKind = detected.kind): String {
        val cleanName = DeviceMediaAgent.normalizeDeviceKey(detected.deviceName).take(48)
        return "${kind.id}::$cleanName"
    }

    /**
     * Immediately applies the saved preferred device memory or [DeviceMediaAgent] + [DeviceAcousticManifold100M]
     * calibration + 5M Phone-360 link + Song IQ tuning whenever the active output device changes
     * (or user changes device type) and `Auto-Route` is enabled.
     */
    private fun handleDetectedOutputDeviceChange(
        detected: DetectedOutputDevice,
        forceApply: Boolean = false
    ) {
        val prevDevice = lastAppliedOutputDevice
        val routeChanged = prevDevice == null ||
            detected.target != prevDevice.target ||
            detected.kind != prevDevice.kind ||
            detected.deviceName != prevDevice.deviceName ||
            detected.bluetoothDeviceClass != prevDevice.bluetoothDeviceClass
        lastAppliedOutputDevice = detected

        val stateBefore = _uiState.value
        val prelimClass = DeviceMediaAgent.classifyDevice(detected, stateBefore.manualDeviceTypeOverrides)
        if (prevDevice?.deviceName != detected.deviceName || prevDevice.target != detected.target) {
            acousticCritic.resetWindow()
        }

        // Strictly honor manual target selection: when activeTarget != AUTO (Auto-Route OFF),
        // update only passive hardware telemetry and NEVER overwrite active EQ/DSP/100M profile.
        if (stateBefore.activeTarget != AudioTarget.AUTO && !forceApply) {
            _uiState.update {
                it.copy(
                    liveDetectedTarget = detected.target,
                    liveDeviceName = detected.deviceName,
                    liveOutputKind = prelimClass.outputKind,
                    activeDeviceCategoryLabel = prelimClass.uiTypeLabel,
                    activeDeviceTypeManualOverride = prelimClass.isManualOverride
                )
            }
            return
        }

        val allowFlowAi = stateBefore.aiFlowMapEnabled && stateBefore.flowAiMode && !stateBefore.userOverrodeFlowMap
        val liveFft = currentLiveFftOrDefault(stateBefore.currentTrack)
        val deviceKey = preferredDeviceKey(detected, prelimClass.outputKind)
        val savedPreferred = if (forceApply) null else preferredDeviceProfiles[deviceKey]
        val seedBase = outputKindMemory[prelimClass.outputKind]

        val decision = deviceMediaAgent.resolveForDeviceAndContent(
            detected = detected,
            manualOverrides = stateBefore.manualDeviceTypeOverrides,
            savedPreferredProfile = savedPreferred,
            seedMemoryProfile = seedBase,
            track = stateBefore.currentTrack,
            fft7 = liveFft,
            sensitivity = stateBefore.midShiftSensitivity,
            aiAccessEnabled = stateBefore.aiAccessEnabled,
            aiAutoEqEnabled = stateBefore.aiAutoEqEnabled,
            smartAutoActive = stateBefore.smartAutoActive,
            aiPresetsEnabled = stateBefore.aiPresetsEnabled,
            aiMasterDspEnabled = stateBefore.aiMasterDspEnabled,
            aiIndustryRackEnabled = stateBefore.aiIndustryRackEnabled,
            aiMsImagerEnabled = stateBefore.aiMsImagerEnabled,
            aiSubExciterEnabled = stateBefore.aiSubExciterEnabled,
            aiMultibandGlueEnabled = stateBefore.aiMultibandGlueEnabled,
            aiTruePeakLimiterEnabled = stateBefore.aiTruePeakLimiterEnabled,
            aiLrBalanceEnabled = stateBefore.aiLrBalanceEnabled,
            aiBetaDspEnabled = stateBefore.aiBetaDspEnabled,
            aiSpatial3dEnabled = stateBefore.aiSpatial3dEnabled,
            allowFlowAi = allowFlowAi,
            aiPeqEnabled = stateBefore.aiAccessEnabled && stateBefore.aiPeqEnabled,
            userOverrodeMaster = stateBefore.userOverrodeMasterDsp,
            userOverrodeBeta = stateBefore.userOverrodeBetaDsp,
            userOverrodeSpatial = stateBefore.userOverrodeSpatial,
            userOverrodeStereo = stateBefore.userOverrodeStereoLayout,
            userOverrodePresets = stateBefore.userOverrodePresets,
            userOverrodeIndustryRack = stateBefore.userOverrodeIndustryRack,
            userOverrodeMsImager = stateBefore.userOverrodeMsImager,
            userOverrodeSubExciter = stateBefore.userOverrodeSubExciter,
            userOverrodeMultibandGlue = stateBefore.userOverrodeMultibandGlue,
            userOverrodeTruePeakLimiter = stateBefore.userOverrodeTruePeakLimiter,
            userOverrodeLrBalance = stateBefore.userOverrodeLrBalance,
            userOverrodeFlowMap = stateBefore.userOverrodeFlowMap,
            lockedFlowNodes = stateBefore.lockedFlowNodes,
            lockedPeqBands = stateBefore.userLockedPeqBands,
            userPresets = stateBefore.userPresets,
            hiddenBuiltInPresetIds = stateBefore.hiddenBuiltInPresetIds,
            userPinnedBassBoost = stateBefore.userPinnedBassBoost,
            userPinnedVocalClarity = stateBefore.userPinnedVocalClarity,
            userPinnedTrebleAir = stateBefore.userPinnedTrebleAir,
            userPinnedSpeakerProtection = stateBefore.userPinnedSpeakerProtection,
            dolbySynergyActive = stateBefore.isDolbySynergyActive,
            activeTarget = stateBefore.activeTarget,
            forceApply = forceApply,
            learnedTasteResidual = if (stateBefore.aiAccessEnabled) {
                deviceTasteResiduals[DeviceMediaAgent.normalizeDeviceKey(detected.deviceName).ifBlank { prelimClass.outputKind.id }.take(48)]
            } else {
                null
            }
        )

        val tasteKeyForDetected = DeviceMediaAgent.normalizeDeviceKey(detected.deviceName)
            .ifBlank { decision.classification.outputKind.id }
            .take(48)
        lastAiBaselineBands10[tasteKeyForDetected] = decision.baseProfile.bands
        lastAiBaselineSpatialWidth[tasteKeyForDetected] = decision.baseProfile.spatialWidth
        if (routeChanged || forceApply) {
            restoreTrainedWeightsForDeviceKey(tasteKeyForDetected)
        }

        _uiState.update {
            it.copy(
                liveDetectedTarget = detected.target,
                liveDeviceName = detected.deviceName,
                liveOutputKind = decision.classification.outputKind,
                activeDeviceCategoryLabel = decision.classification.uiTypeLabel,
                activeDeviceTypeManualOverride = decision.classification.isManualOverride,
                matched100MBadge = decision.badgeText,
                matched100MPresetId = decision.match100M.presetId,
                matched100MCategory = decision.match100M.category,
                learnedTasteSampleCount = deviceTasteResiduals[tasteKeyForDetected]?.sampleCount ?: 0,
                learnedTasteDeviceLabel = detected.deviceName
            )
        }

        if (!routeChanged && !forceApply) return
        if (!decision.shouldAutoApplyProfile) return

        val state = _uiState.value
        if (prevDevice != null && state.activeTarget == AudioTarget.AUTO) {
            outputKindMemory[prevDevice.kind] = state.profile
        }

        if (state.activeTarget != AudioTarget.AUTO && !forceApply) {
            return
        }

        cancelAiGeneration()
        val adaptation = decision.adaptationResult
        if (adaptation != null) {
            if (_uiState.value.aiAccessEnabled) {
                applyAdaptationSafely(
                    result = adaptation,
                    showToast = false,
                    keepSmartAuto = state.smartAutoActive
                )
            }
            val appliedProfile = _uiState.value.profile
            outputKindMemory[decision.classification.outputKind] = appliedProfile
            deviceMemory[detected.target] = appliedProfile
            deviceMemory[state.activeTarget] = appliedProfile
            if (decision.classification.isManualOverride) {
                putBoundedDeviceMap(preferredDeviceProfiles, deviceKey, appliedProfile, maxEntries = 32)
                val preferredSnapshot = preferredDeviceProfiles.toMap()
                viewModelScope.launch(persistWriteDispatcher) {
                    storage.savePreferredDeviceProfiles(preferredSnapshot)
                }
            }
        } else {
            var appliedProfile = state.profile
            _uiState.update { s ->
                val p = s.profile
                val canSpatial = s.aiAccessEnabled && s.aiSpatial3dEnabled && !s.userOverrodeSpatial
                val canMsImager = s.aiAccessEnabled && s.aiIndustryRackEnabled && s.aiMsImagerEnabled && !s.userOverrodeMsImager
                val canPeq = s.aiAccessEnabled && s.aiPeqEnabled
                val rawNext = decision.baseProfile.copy(
                    soundSeparationEnabled = s.soundSeparationEnabled,
                    soundSeparationMode = s.soundSeparationMode,
                    soundSeparationStrength = p.soundSeparationStrength,
                    resolvedAutoSeparationMode = p.resolvedAutoSeparationMode,
                    spatialWidth = if (canSpatial) decision.baseProfile.spatialWidth else p.spatialWidth,
                    spatialDepth = if (canSpatial) decision.baseProfile.spatialDepth else p.spatialDepth,
                    spatialRoomSize = if (canSpatial) decision.baseProfile.spatialRoomSize else p.spatialRoomSize,
                    spatialDeHarshAmount = if (canSpatial) decision.baseProfile.spatialDeHarshAmount else p.spatialDeHarshAmount,
                    msImagerWidth = if (canMsImager) decision.baseProfile.msImagerWidth else p.msImagerWidth
                )
                val nextProfile = if (!canPeq) {
                    rawNext.copy(peqBands = p.peqBands)
                } else if (s.userLockedPeqBands.isNotEmpty()) {
                    val mergedPeq = EqBandHelper.mergeAiPeqWithLocks(
                        currentPeq = p.peqBands,
                        aiPeq = rawNext.peqBands,
                        lockedIndices = s.userLockedPeqBands,
                        dolbySynergyActive = s.isDolbySynergyActive
                    )
                    rawNext.copy(peqBands = mergedPeq)
                } else {
                    rawNext
                }
                appliedProfile = nextProfile
                s.copy(
                    profile = nextProfile,
                    soundSeparationStrength = nextProfile.soundSeparationStrength,
                    effectiveSoundSeparationMode = nextProfile.effectiveSoundSeparationMode,
                    phoneManifold5MActive = detected.target == AudioTarget.PHONE_SPEAKER,
                    aiStatusText = "${decision.badgeText} (${nextProfile.spatialMode.label})"
                )
            }
            outputKindMemory[decision.classification.outputKind] = appliedProfile
            deviceMemory[detected.target] = appliedProfile
            deviceMemory[state.activeTarget] = appliedProfile
            if (decision.classification.isManualOverride) {
                putBoundedDeviceMap(preferredDeviceProfiles, deviceKey, appliedProfile, maxEntries = 32)
                val preferredSnapshot = preferredDeviceProfiles.toMap()
                viewModelScope.launch(persistWriteDispatcher) {
                    storage.savePreferredDeviceProfiles(preferredSnapshot)
                }
            }
            pushProfileToHardware()
            persistDeviceMemoryAsync()
        }
    }

    /**
     * Permanently stores a user's manual device-type override for the currently active Bluetooth/output
     * productName and immediately re-runs [DeviceMediaAgent] classification + hardware DSP update.
     */
    fun setManualDeviceTypeOverride(category: DeviceCategory100M) {
        val currentState = _uiState.value
        val activeDetected = lastAppliedOutputDevice ?: StudioAudioRuntime.liveOutputDevice.value
        val activeName = activeDetected.deviceName.ifBlank { currentState.liveDeviceName }
        val normalizedKey = DeviceMediaAgent.normalizeDeviceKey(activeName)
        if (normalizedKey.isEmpty()) return

        val updatedOverrides = currentState.manualDeviceTypeOverrides.toMutableMap().apply {
            put(normalizedKey, category)
        }
        // Clear any previously cached auto-profile under old kind keys for this device name
        val suffix = "::${normalizedKey.take(48)}"
        preferredDeviceProfiles.keys.filter { it.endsWith(suffix) }.forEach {
            preferredDeviceProfiles.remove(it)
        }

        _uiState.update {
            it.copy(
                manualDeviceTypeOverrides = updatedOverrides,
                snackbarMessage = "Device type set to ${category.shortTag} for $activeName"
            )
        }
        val preferredSnapshot = preferredDeviceProfiles.toMap()
        viewModelScope.launch(persistWriteDispatcher) {
            storage.savePreferredDeviceProfiles(preferredSnapshot)
        }
        persistSettingsAsync()
        handleDetectedOutputDeviceChange(activeDetected, forceApply = true)
    }

    fun clearManualDeviceTypeOverride() {
        val currentState = _uiState.value
        val activeDetected = lastAppliedOutputDevice ?: StudioAudioRuntime.liveOutputDevice.value
        val activeName = activeDetected.deviceName.ifBlank { currentState.liveDeviceName }
        val normalizedKey = DeviceMediaAgent.normalizeDeviceKey(activeName)
        if (!currentState.manualDeviceTypeOverrides.containsKey(normalizedKey)) return

        val updatedOverrides = currentState.manualDeviceTypeOverrides.toMutableMap().apply {
            remove(normalizedKey)
        }
        _uiState.update {
            it.copy(
                manualDeviceTypeOverrides = updatedOverrides,
                snackbarMessage = "Restored Auto detection for $activeName"
            )
        }
        persistSettingsAsync()
        handleDetectedOutputDeviceChange(activeDetected, forceApply = true)
    }

    /**
     * Searches the 100M Device Acoustic Manifold in < 20 ms without loading bulk preset lists into JVM heap.
     */
    fun searchDevicePresets100M(query: String) {
        val safeQuery = query.take(64)
        val matches = deviceManifold100M.search(safeQuery, DeviceAcousticManifold100M.MAX_SEARCH_RESULTS)
        val searchMs = matches.firstOrNull()?.searchTimeMs ?: 0.2f
        _uiState.update {
            it.copy(
                deviceSearchQuery = safeQuery,
                deviceSearchResults = matches,
                deviceSearchDurationMs = searchMs
            )
        }
    }

    fun clearDeviceSearch100M() {
        val featured = deviceManifold100M.search("", DeviceAcousticManifold100M.MAX_SEARCH_RESULTS)
        _uiState.update {
            it.copy(
                deviceSearchQuery = "",
                deviceSearchResults = featured,
                deviceSearchDurationMs = featured.firstOrNull()?.searchTimeMs ?: 0.1f
            )
        }
    }

    /**
     * 1-tap Apply from the 100M Device Search bar: applies full device EQ/Spatial/DSP calibration,
     * honors active Pin-ON flags & Zero Volume-Dip clamp, saves as preferred profile for the current
     * route, and pushes in-place to [HardwareDspController].
     */
    fun applyDevicePreset100M(match: DevicePresetMatch100M) {
        cancelAiGeneration()
        val state = _uiState.value
        val converted = deviceManifold100M.toDeviceProfile(match, state.profile).let { prof ->
            prof.copy(
                bassBoost = if (state.userPinnedBassBoost) true else prof.bassBoost,
                vocalClarity = if (state.userPinnedVocalClarity) true else prof.vocalClarity,
                trebleAir = if (state.userPinnedTrebleAir) true else prof.trebleAir,
                speakerProtection = if (state.userPinnedSpeakerProtection) true else prof.speakerProtection,
                preampDb = prof.preampDb.coerceIn(-2.0f, 0.0f)
            )
        }
        val detected = lastAppliedOutputDevice ?: StudioAudioRuntime.liveOutputDevice.value
        val classifiedKind = DeviceMediaAgent.classifyDevice(detected, state.manualDeviceTypeOverrides).outputKind
        val deviceKey = preferredDeviceKey(detected, classifiedKind)
        putBoundedDeviceMap(preferredDeviceProfiles, deviceKey, converted, maxEntries = 32)
        outputKindMemory[classifiedKind] = converted
        deviceMemory[state.activeTarget] = converted

        val badge = "Matched: ${match.deviceName} • ${match.categoryLabel} ${match.formattedPresetId}"
        _uiState.update {
            it.copy(
                profile = converted,
                userOverrodePresets = true,
                smartAutoActive = false,
                activeMatchedPresetTitle = match.deviceName,
                matched100MBadge = badge,
                matched100MPresetId = match.presetId,
                matched100MCategory = match.category,
                phoneManifold5MActive = match.category == DeviceCategory100M.PHONE_SPEAKER ||
                    effectiveTarget(state) == AudioTarget.PHONE_SPEAKER,
                aiStatusText = "$badge (${match.spatialMode.label})",
                snackbarMessage = "Applied ${match.deviceName} (${match.categoryLabel} ${match.formattedPresetId})"
            )
        }
        pushProfileToHardware()
        persistDeviceMemoryAsync()
        val preferredSnapshot = preferredDeviceProfiles.toMap()
        viewModelScope.launch(persistWriteDispatcher) {
            storage.savePreferredDeviceProfiles(preferredSnapshot)
        }
        persistSettingsAsync()
    }

    private fun observeRuntimeFlows() {
        viewModelScope.launch {
            StudioAudioRuntime.currentTrack.collect { track ->
                if (activeVmInstance.get() !== this@StudioEqViewModel) return@collect
                _uiState.update { it.copy(currentTrack = track) }
                onTrackMetadataUpdated(track)
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.liveOutputDevice.collect { detected ->
                if (activeVmInstance.get() !== this@StudioEqViewModel) return@collect
                handleDetectedOutputDeviceChange(detected)
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.liveDetectedTarget.collect { detected ->
                if (activeVmInstance.get() !== this@StudioEqViewModel) return@collect
                _uiState.update { it.copy(liveDetectedTarget = detected) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.liveDeviceName.collect { name ->
                if (activeVmInstance.get() !== this@StudioEqViewModel) return@collect
                _uiState.update { it.copy(liveDeviceName = name) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.isAudioActive.collect { active ->
                if (activeVmInstance.get() !== this@StudioEqViewModel) return@collect
                val wasActive = _uiState.value.isAudioActive
                _uiState.update { it.copy(isAudioActive = active) }
                if (active && !wasActive) {
                    evaluateCurrentTrackChoreography()
                } else if (!active) {
                    synchronized(liveFftLock) {
                        hasPrevLiveFft = false
                    }
                }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.isScreenInteractive.collect { interactive ->
                _uiState.update { it.copy(isScreenInteractive = interactive) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.isServiceRunning.collect { running ->
                _uiState.update { it.copy(isServiceRunning = running) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.isHardwareDspAttached.collect { attached ->
                _uiState.update { it.copy(isHardwareDspAttached = attached) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.dspEngineModeLabel.collect { label ->
                _uiState.update { it.copy(dspEngineModeLabel = label) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.activeAudioSessionId.collect { sid ->
                _uiState.update { it.copy(activeAudioSessionId = sid) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.oemControlLost.collect { lost ->
                _uiState.update { it.copy(oemControlLost = lost) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.engineDiagnostics.collect { diag ->
                _uiState.update { it.copy(engineDiagnostics = diag) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.dolbyAtmosDetected.collect { detected ->
                _uiState.update { it.copy(dolbyAtmosDetected = detected) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.dolbyAtmosName.collect { name ->
                _uiState.update { it.copy(dolbyAtmosName = name) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.dolbySynergyEnabled.collect { enabled ->
                if (activeVmInstance.get() !== this@StudioEqViewModel) return@collect
                val prev = _uiState.value.dolbyAtmosSynergyAuto
                val autoEngaged = StudioAudioRuntime.dolbySynergyAutoEngaged.value
                _uiState.update {
                    it.copy(
                        dolbyAtmosSynergyAuto = enabled,
                        dolbySynergyAutoEngaged = autoEngaged
                    )
                }
                if (prev != enabled) {
                    if (enabled && _uiState.value.aiAccessEnabled) {
                        generateSongIqEq(silentSnackbar = true)
                    } else {
                        pushProfileToHardware()
                    }
                }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.dolbySynergyAutoEngaged.collect { autoEngaged ->
                _uiState.update { it.copy(dolbySynergyAutoEngaged = autoEngaged) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.isLowRamDevice.collect { lowRam ->
                _uiState.update { it.copy(isLowRamDevice = lowRam) }
            }
        }
        // NOTE: 30 FPS / 12.5 Hz telemetry (masterPeakDb, speakerLevels, speakerDbs, acousticFocusPoint,
        // liveMasterPosition, liveMasterAzimuthDeg) is collected ONLY inside leaf UI composables via
        // StudioAudioRuntime flows so outer screens NEVER recompose at 30 FPS!
        viewModelScope.launch {
            StudioAudioRuntime.coreDspLookupUs.collect { us ->
                _uiState.update { it.copy(coreDspLookupUs = us) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.coreDspMappedBytes.collect { bytes ->
                _uiState.update { it.copy(coreDspMappedBytes = bytes) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.masterMotionDirective.collect { directive ->
                _uiState.update { it.copy(masterMotionDirective = directive) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.masterAiEffectivePattern.collect { pattern ->
                _uiState.update { it.copy(masterAiEffectivePattern = pattern) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.masterTeleportNonce.collect { nonce ->
                _uiState.update { it.copy(masterTeleportNonce = nonce) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.masterTeleportOrigin.collect { origin ->
                _uiState.update { it.copy(masterTeleportOrigin = origin) }
            }
        }
        viewModelScope.launch {
            StudioAudioRuntime.tileBypassEvent.collect { bypassed ->
                _uiState.update { state ->
                    if (state.bypass == bypassed) state
                    else state.copy(bypass = bypassed)
                }
            }
        }
    }

    fun effectiveTarget(state: StudioEqUiState = _uiState.value): AudioTarget =
        if (state.activeTarget == AudioTarget.AUTO) state.liveDetectedTarget else state.activeTarget

    // -------------------------------------------------------------------------
    // Master & Per-Section AI Access Switches
    // -------------------------------------------------------------------------

    private fun recomputeAutoRouteMode(state: StudioEqUiState): Boolean =
        state.aiAccessEnabled && state.aiFlowMapEnabled && state.flowAiMode && !state.userOverrodeFlowMap

    fun toggleAiAccess() {
        setAiAccessEnabled(!_uiState.value.aiAccessEnabled)
    }

    fun setAiAccessEnabled(enabled: Boolean) {
        if (!enabled) {
            cancelAiGeneration()
            cancelBtVideoTrackDebounce()
            aiGenerationJob = null
            _uiState.update {
                it.copy(
                    aiAccessEnabled = false,
                    aiAutoEqEnabled = false,
                    autoRouteMode = false,
                    smartAutoActive = false,
                    aiStatusText = "AI Access OFF — 100% Manual Studio Control",
                    snackbarMessage = "AI Access OFF — All EQ, Presets, Stereo, 3D Spatial, Beta DSP & FLOW are Manual"
                )
            }
            com.example.audio.StudioEqPipeline.setAiAccessEnabled(false)
            StudioAudioRuntime.aiAutoEqActive = false
            StudioAudioRuntime.instrumentDecoder.reset()
            StudioAudioRuntime.hardwareDsp.updateDecodedInstrumentWeightsZeroAlloc(
                decoder = StudioAudioRuntime.instrumentDecoder,
                aiAccessEnabled = false,
                soundSeparationEnabled = false
            )
        } else {
            com.example.audio.StudioEqPipeline.setAiAccessEnabled(true)
            StudioAudioRuntime.aiAutoEqActive = true
            _uiState.update {
                val nextState = it.copy(
                    aiAccessEnabled = true,
                    aiAutoEqEnabled = true,
                    smartAutoActive = it.aiPresetsEnabled && !it.userOverrodePresets,
                    aiStatusText = "Smart Audio Tracking ON — Triple-AI, 3D Judge & FLOW Ready",
                    snackbarMessage = "AI Access ON — Smart Audio Tracking & Per-Section AI Active"
                )
                nextState.copy(autoRouteMode = recomputeAutoRouteMode(nextState))
            }
        }
        pushMaster360Runtime(_uiState.value)
        pushProfileToHardware()
        persistSettingsAsync()
        if (enabled) {
            generateSongIqEq(silentSnackbar = true)
        }
    }

    fun setSectionAiPresets(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiPresetsEnabled = enabled,
                smartAutoActive = if (enabled && it.aiAccessEnabled && !it.userOverrodePresets) true else if (!enabled) false else it.smartAutoActive,
                snackbarMessage = if (enabled) "Presets AI Access ON" else "Presets AI Access OFF (Manual)"
            )
        }
        if (enabled && _uiState.value.aiAccessEnabled && !_uiState.value.userOverrodePresets) {
            applySmartAuto()
        } else {
            persistSettingsAsync()
        }
    }

    fun setSectionAiMasterDsp(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiMasterDspEnabled = enabled,
                snackbarMessage = if (enabled) "7 Master DSP AI Access ON" else "7 Master DSP AI Access OFF (Manual)"
            )
        }
        persistSettingsAsync()
    }

    fun setSectionAiIndustryRack(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiIndustryRackEnabled = enabled,
                snackbarMessage = if (enabled) "Industry Rack AI Access ON" else "Industry Rack AI Access OFF (Manual)"
            )
        }
        persistSettingsAsync()
    }

    fun setSectionAiBetaDsp(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiBetaDspEnabled = enabled,
                snackbarMessage = if (enabled) "6 Beta DSP AI Access ON" else "6 Beta DSP AI Access OFF (Manual)"
            )
        }
        persistSettingsAsync()
    }

    fun setSectionAiSpatial3d(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiSpatial3dEnabled = enabled,
                snackbarMessage = if (enabled) "3D Spatial & 1M Stereo AI Access ON" else "3D Spatial & 1M Stereo AI Access OFF (Manual)"
            )
        }
        persistSettingsAsync()
    }

    fun setSectionAiFlowMap(enabled: Boolean) {
        _uiState.update { state ->
            val next = state.copy(
                aiFlowMapEnabled = enabled,
                snackbarMessage = if (enabled) "[FLOW] Speaker Map AI Access ON" else "[FLOW] Speaker Map AI Access OFF (Manual)"
            )
            next.copy(autoRouteMode = recomputeAutoRouteMode(next))
        }
        if (enabled) {
            refreshFlowLayoutFromAi()
        }
        pushMaster360Runtime()
        persistSettingsAsync()
    }

    fun setSectionAiTenBand(enabled: Boolean) {
        cancelAiGeneration()
        _uiState.update {
            it.copy(
                aiTenBandEnabled = enabled,
                snackbarMessage = if (enabled) "10-Band EQ AI Access ON" else "10-Band EQ AI Access OFF (Manual)"
            )
        }
        persistSettingsAsync()
        if (enabled && _uiState.value.aiAccessEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun setSectionAiFifteenBand(enabled: Boolean) {
        cancelAiGeneration()
        _uiState.update {
            it.copy(
                aiFifteenBandEnabled = enabled,
                snackbarMessage = if (enabled) "15-Band EQ AI Access ON" else "15-Band EQ AI Access OFF (Manual)"
            )
        }
        persistSettingsAsync()
        if (enabled && _uiState.value.aiAccessEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun setSectionAiPeq(enabled: Boolean) {
        cancelAiGeneration()
        _uiState.update {
            it.copy(
                aiPeqEnabled = enabled,
                snackbarMessage = if (enabled) "Parametric PEQ AI Access ON" else "Parametric PEQ AI Access OFF (Manual)"
            )
        }
        if (enabled) {
            refreshPeqFromAi()
        }
        persistSettingsAsync()
    }

    fun setSectionAiEnhancers(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiEnhancersEnabled = enabled,
                snackbarMessage = if (enabled) "Preamp & Quick Enhancers AI Access ON" else "Preamp & Quick Enhancers AI Access OFF (Manual)"
            )
        }
        persistSettingsAsync()
        if (enabled && _uiState.value.aiAccessEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun setSectionAiSoundSeparation(enabled: Boolean) {
        if (!enabled) {
            cancelAiGeneration()
        }
        _uiState.update {
            it.copy(
                aiSoundSeparationEnabled = enabled,
                snackbarMessage = if (enabled) "Sound Separation AI Access ON" else "Sound Separation AI Access OFF (Manual)"
            )
        }
        persistSettingsAsync()
        val s = _uiState.value
        if (enabled && s.aiAccessEnabled && (!s.userOverrodeSoundSeparationMode || (s.aiSoundSeparationStrengthEnabled && !s.userOverrodeSoundSeparationStrength))) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun setAiSoundSeparationStrengthEnabled(enabled: Boolean) {
        if (!enabled) {
            cancelAiGeneration()
        }
        _uiState.update {
            it.copy(
                aiSoundSeparationStrengthEnabled = enabled,
                snackbarMessage = if (enabled) "Separation Strength AI ON" else "Separation Strength AI OFF (Manual)"
            )
        }
        persistSettingsAsync()
        val s = _uiState.value
        if (enabled && s.aiAccessEnabled && s.aiSoundSeparationEnabled && !s.userOverrodeSoundSeparationStrength) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    private fun refreshPeqFromAi() {
        val state = _uiState.value
        if (!state.aiAccessEnabled || !state.aiPeqEnabled) return
        val target = effectiveTarget(state)
        val liveFft = currentLiveFftOrDefault(state.currentTrack)
        val allowFlowAi = state.aiAccessEnabled && state.aiFlowMapEnabled && state.flowAiMode && !state.userOverrodeFlowMap
        val result = songIqEngine.synthesizeForTrack(
            track = state.currentTrack,
            effectiveTarget = target,
            currentProfile = state.profile,
            fft7 = liveFft,
            sensitivity = state.midShiftSensitivity,
            userOverrodeMaster = state.userOverrodeMasterDsp,
            userOverrodeBeta = state.userOverrodeBetaDsp,
            userOverrodeSpatial = state.userOverrodeSpatial,
            userOverrodeStereo = state.userOverrodeStereoLayout,
            userOverrodePresets = state.userOverrodePresets,
            userOverrodeIndustryRack = state.userOverrodeIndustryRack,
            userOverrodeMsImager = state.userOverrodeMsImager,
            userOverrodeSubExciter = state.userOverrodeSubExciter,
            userOverrodeMultibandGlue = state.userOverrodeMultibandGlue,
            userOverrodeTruePeakLimiter = state.userOverrodeTruePeakLimiter,
            userOverrodeLrBalance = state.userOverrodeLrBalance,
            userOverrodeFlowMap = state.userOverrodeFlowMap,
            lockedFlowNodes = state.lockedFlowNodes,
            aiAllowsPresets = state.aiAccessEnabled && state.aiPresetsEnabled,
            aiAllowsMaster = state.aiAccessEnabled && state.aiMasterDspEnabled,
            aiAllowsIndustryRack = state.aiAccessEnabled && state.aiIndustryRackEnabled,
            aiAllowsMsImager = state.aiAccessEnabled && state.aiMsImagerEnabled,
            aiAllowsSubExciter = state.aiAccessEnabled && state.aiSubExciterEnabled,
            aiAllowsMultibandGlue = state.aiAccessEnabled && state.aiMultibandGlueEnabled,
            aiAllowsTruePeakLimiter = state.aiAccessEnabled && state.aiTruePeakLimiterEnabled,
            aiAllowsLrBalance = state.aiAccessEnabled && state.aiLrBalanceEnabled,
            aiAllowsBeta = state.aiAccessEnabled && state.aiBetaDspEnabled,
            aiAllowsSpatial = state.aiAccessEnabled && state.aiSpatial3dEnabled,
            aiAllowsFlowMap = allowFlowAi,
            aiAllowsPeq = state.aiAccessEnabled && state.aiPeqEnabled,
            aiAllowsSoundSeparation = state.aiAccessEnabled && state.aiSoundSeparationEnabled,
            aiAllowsSoundSeparationStrength = state.aiAccessEnabled && state.aiSoundSeparationStrengthEnabled,
            userOverrodeSoundSeparationStrength = state.userOverrodeSoundSeparationStrength,
            lockedPeqBands = state.userLockedPeqBands,
            userPresets = state.userPresets,
            hiddenBuiltInPresetIds = state.hiddenBuiltInPresetIds,
            userPinnedBassBoost = state.userPinnedBassBoost,
            userPinnedVocalClarity = state.userPinnedVocalClarity,
            userPinnedTrebleAir = state.userPinnedTrebleAir,
            userPinnedSpeakerProtection = state.userPinnedSpeakerProtection,
            dolbySynergyActive = state.isDolbySynergyActive,
            outputKind = state.liveOutputKind,
            deviceCategory100M = state.matched100MCategory,
            learnedTasteResidual = activeTasteResidual(state),
            aiAccessEnabled = state.aiAccessEnabled
        )
        val aiPeq = result.peqBands?.takeIf { it.isNotEmpty() }
            ?: EqBandHelper.defaultPeqBandsFrom(result.bands)
        var committed = false
        _uiState.update { s ->
            if (!s.aiAccessEnabled || !s.aiPeqEnabled) return@update s
            val mergedPeq = EqBandHelper.mergeAiPeqWithLocks(
                currentPeq = s.profile.peqBands,
                aiPeq = aiPeq,
                lockedIndices = s.userLockedPeqBands,
                dolbySynergyActive = s.isDolbySynergyActive
            )
            val raw10 = if (s.profile.eqMode == EqMode.PARAMETRIC) EqBandHelper.peqToBands10(mergedPeq) else s.profile.bands
            val preserved10 = if (s.userLockedBands10.isNotEmpty()) {
                List(10) { idx ->
                    if (idx in s.userLockedBands10) s.profile.bands.getOrElse(idx) { 0f }
                    else raw10.getOrElse(idx) { 0f }
                }
            } else {
                raw10
            }
            val raw15 = if (s.profile.eqMode == EqMode.PARAMETRIC) EqBandHelper.peqToBands15(mergedPeq) else s.profile.bands15
            val preserved15 = if (s.userLockedBands15.isNotEmpty() && s.profile.bands15.size == 15) {
                List(15) { idx ->
                    if (idx in s.userLockedBands15) s.profile.bands15[idx]
                    else raw15.getOrElse(idx) { 0f }
                }
            } else {
                raw15
            }
            val updated = s.profile.copy(
                peqBands = mergedPeq,
                bands = preserved10,
                bands15 = preserved15
            )
            deviceMemory[s.activeTarget] = updated
            committed = true
            s.copy(profile = updated)
        }
        if (committed) {
            pushProfileToHardware()
            persistDeviceMemoryAsync()
        }
    }

    fun setAiOrbitSpeedEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiOrbitSpeedEnabled = enabled,
                snackbarMessage = if (enabled) "Orbit Speed AI Access ON" else "Orbit Speed AI Access OFF (Manual)"
            )
        }
        pushMaster360Runtime()
        if (enabled) evaluateCurrentTrackChoreography()
        persistSettingsAsync()
    }

    fun setAiOrbitRadiusEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiOrbitRadiusEnabled = enabled,
                snackbarMessage = if (enabled) "360° Surround Depth / Radius AI Access ON" else "360° Surround Depth / Radius AI Access OFF (Manual)"
            )
        }
        pushMaster360Runtime()
        if (enabled) evaluateCurrentTrackChoreography()
        persistSettingsAsync()
    }

    fun setAiLrBalanceEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiLrBalanceEnabled = enabled,
                snackbarMessage = if (enabled) "L/R Balance AI Access ON (-6%..+6%)" else "L/R Balance AI Access OFF (Manual)"
            )
        }
        persistSettingsAsync()
    }

    fun setAiMsImagerEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiMsImagerEnabled = enabled,
                snackbarMessage = if (enabled) "[M/S] Imager AI ON (0.6x..1.5x)" else "[M/S] Imager AI OFF (Manual)"
            )
        }
        persistSettingsAsync()
    }

    fun setAiSubExciterEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiSubExciterEnabled = enabled,
                snackbarMessage = if (enabled) "Sub-Bass Exciter AI ON" else "Sub-Bass Exciter AI OFF (Manual)"
            )
        }
        persistSettingsAsync()
    }

    fun setAiMultibandGlueEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiMultibandGlueEnabled = enabled,
                snackbarMessage = if (enabled) "Multiband Glue & Punch AI ON" else "Multiband Glue & Punch AI OFF (Manual)"
            )
        }
        persistSettingsAsync()
    }

    fun setAiTruePeakLimiterEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                aiTruePeakLimiterEnabled = enabled,
                snackbarMessage = if (enabled) "True-Peak Limiter AI ON" else "True-Peak Limiter AI OFF (Manual)"
            )
        }
        persistSettingsAsync()
    }

    fun setSmartAutoMode(enabled: Boolean) {
        if (enabled) {
            applySmartAuto()
        } else {
            _uiState.update {
                it.copy(
                    smartAutoActive = false,
                    snackbarMessage = "Smart Auto-Matching paused"
                )
            }
            persistSettingsAsync()
        }
    }

    fun setFlowAiMode(aiMode: Boolean) {
        _uiState.update { state ->
            val next = state.copy(
                flowAiMode = aiMode,
                snackbarMessage = if (aiMode) {
                    if (state.userOverrodeFlowMap) "[FLOW] AI Mode Selected (Unlock Manual Lock to resume AI)" else "[FLOW] Dynamic 360° AI Speaker Routing & % Allocation ON"
                } else {
                    "[FLOW] Switched to 100% Manual Mode"
                }
            )
            next.copy(autoRouteMode = recomputeAutoRouteMode(next))
        }
        persistSettingsAsync()
        if (aiMode) {
            refreshFlowLayoutFromAi()
        }
    }

    private fun refreshFlowLayoutFromAi() {
        val current = _uiState.value
        if (!current.aiAccessEnabled || !current.aiFlowMapEnabled || !current.flowAiMode || current.userOverrodeFlowMap) return
        val target = effectiveTarget(current)
        val title = current.currentTrack.displayTitle.ifBlank { "Live Acoustic Stream" }
        val flavor = songIqEngine.classifyTrackFlavor(title)
        val fft = synchronized(liveFftLock) {
            if (hasPrevLiveFft) prevLiveFft7.copyOf() else floatArrayOf(1.0f, 1.0f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f)
        }
        val decision = songIqEngine.evaluateFlowSpeakerLayout(
            fft7 = fft,
            trackFlavor = flavor,
            effectiveTarget = target,
            spatialWidth = current.profile.spatialWidth,
            spatialDepth = current.profile.spatialDepth,
            vocalFocus = current.profile.stereoVocalCenterFocus,
            currentProfile = current.profile,
            isMidShift = false,
            sensitivity = current.midShiftSensitivity,
            lockedNodes = current.lockedFlowNodes,
            trackTitle = title
        )
        updateActiveProfile { p ->
            p.copy(
                speakerPositions = decision.speakerPositions,
                speakerNodeGains = decision.speakerNodeGains,
                speakerNodePercentages = decision.speakerNodePercentages,
                customRoute = decision.customRoute
            )
        }
    }

    // -------------------------------------------------------------------------
    // Navigation & Theme
    // -------------------------------------------------------------------------

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun toggleDarkTheme() {
        _uiState.update { it.copy(darkTheme = !it.darkTheme) }
        persistSettingsAsync()
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    // -------------------------------------------------------------------------
    // Audio Target Switching & Per-Device Auto-Memory (AI NEVER hijacks target)
    // -------------------------------------------------------------------------

    fun selectTarget(target: AudioTarget) {
        val current = _uiState.value
        if (current.activeTarget == target) return

        cancelAiGeneration()
        preAiSnapshot = null
        deviceMemory[current.activeTarget] = current.profile

        val rawRestored = deviceMemory[target] ?: DeviceProfile.defaultFor(target)
        val isPhone = (if (target == AudioTarget.AUTO) current.liveDetectedTarget else target) == AudioTarget.PHONE_SPEAKER
        val restored = if (isPhone) {
            rawRestored.copy(
                spatialMode = com.example.dsp.PhoneSpeakerManifold5M.resolvePhoneSpatialMode(
                    currentMode = rawRestored.spatialMode,
                    aiAccessEnabled = current.aiAccessEnabled,
                    userOverrodeSpatial = current.userOverrodeSpatial
                )
            )
        } else {
            rawRestored
        }
        acousticCritic.resetWindow()
        StudioAudioRuntime.instrumentDecoder.reset()
        _uiState.update {
            it.copy(
                activeTarget = target,
                profile = restored,
                effectiveSoundSeparationMode = restored.effectiveSoundSeparationMode,
                phoneManifold5MActive = isPhone,
                snackbarMessage = "Target switched to ${target.label} (Profile restored)"
            )
        }
        pushProfileToHardware()
        persistDeviceMemoryAsync()
        persistSettingsAsync()
    }

    // -------------------------------------------------------------------------
    // 10-Band EQ, Clamped Preamp (-2.0..0.0 dB), Reset Flat & Instant A/B Bypass
    // -------------------------------------------------------------------------

    fun setEqMode(mode: EqMode) {
        if (_uiState.value.profile.eqMode == mode) return
        cancelAiGeneration()
        updateActiveProfile { p ->
            val ensured15 = if (p.bands15.size == 15) p.bands15 else EqBandHelper.resample10To15(p.bands)
            val ensuredPeq = if (p.peqBands.isNotEmpty()) p.peqBands else EqBandHelper.defaultPeqBandsFrom(p.bands)
            p.copy(
                eqMode = mode,
                bands15 = ensured15,
                peqBands = ensuredPeq
            )
        }
        _uiState.update {
            it.copy(snackbarMessage = "EQ View: ${mode.label}")
        }
        val postState = _uiState.value
        if (mode == EqMode.PARAMETRIC &&
            postState.aiAccessEnabled &&
            postState.aiPeqEnabled &&
            postState.aiAutoEqEnabled &&
            !postState.userOverrodePresets
        ) {
            refreshPeqFromAi()
        }
        persistSettingsAsync()
    }

    fun toggleRtaOverlay() {
        _uiState.update { state ->
            val next = !state.showRtaOverlay
            state.copy(
                showRtaOverlay = next,
                snackbarMessage = if (next) "Live RTA Spectrum Overlay ON" else "Live RTA Spectrum Overlay OFF"
            )
        }
        persistSettingsAsync()
    }

    fun toggleLoudnessMatchedBypass() {
        _uiState.update { state ->
            val next = !state.loudnessMatchedBypass
            state.copy(
                loudnessMatchedBypass = next,
                snackbarMessage = if (next) {
                    "Loudness-Matched A/B Bypass ON"
                } else {
                    "Raw Direct A/B Bypass ON (Gain-unmatched)"
                }
            )
        }
        pushProfileToHardware()
        persistSettingsAsync()
    }

    fun setBandGain(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0..9 || !gainDb.isFinite()) return
        val snapped = ((gainDb.coerceIn(-12.0f, 12.0f)) * 10f).roundToInt() / 10f
        val currentGain = _uiState.value.profile.bands.getOrElse(bandIndex) { 0f }
        // Ignore programmatic / unchanged UI slider callbacks so initial binds never add locks
        if (kotlin.math.abs(snapped - currentGain) < 0.05f) return
        cancelAiGeneration()
        updateActiveProfile { p ->
            val locked15 = _uiState.value.userLockedBands15
            val lockedPeq = _uiState.value.userLockedPeqBands
            val updated = p.bands.toMutableList()
            updated[bandIndex] = snapped
            val raw15 = EqBandHelper.resample10To15(updated)
            val updated15 = if (locked15.isNotEmpty() && p.bands15.size == 15) {
                List(15) { idx -> if (idx in locked15) p.bands15[idx] else raw15.getOrElse(idx) { 0f } }
            } else {
                raw15
            }
            val rawPeq = if (p.peqBands.size == 10) {
                p.peqBands.mapIndexed { idx, b -> if (idx == bandIndex && idx !in lockedPeq) b.copy(gainDb = snapped) else b }
            } else {
                EqBandHelper.defaultPeqBandsFrom(updated)
            }
            val updatedPeq = if (lockedPeq.isNotEmpty()) {
                EqBandHelper.mergeAiPeqWithLocks(
                    currentPeq = p.peqBands,
                    aiPeq = rawPeq,
                    lockedIndices = lockedPeq,
                    dolbySynergyActive = _uiState.value.isDolbySynergyActive
                )
            } else {
                rawPeq
            }
            p.copy(
                bands = updated,
                bands15 = updated15,
                peqBands = updatedPeq,
                profileName = "Custom EQ"
            )
        }
        if (bandIndex !in _uiState.value.userLockedBands10 || !_uiState.value.userOverrodeTenBand) {
            _uiState.update {
                it.copy(
                    userLockedBands10 = it.userLockedBands10 + bandIndex,
                    userOverrodeTenBand = true
                )
            }
            persistSettingsAsync()
        }
        recordManualTasteEdit(newBands10 = _uiState.value.profile.bands)
    }

    fun setBandGain15(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0..14 || !gainDb.isFinite()) return
        val snapped = ((gainDb.coerceIn(-12.0f, 12.0f)) * 10f).roundToInt() / 10f
        val current15 = _uiState.value.profile.bands15.takeIf { it.size == 15 }
            ?: EqBandHelper.resample10To15(_uiState.value.profile.bands)
        val currentGain = current15.getOrElse(bandIndex) { 0f }
        // Ignore programmatic / unchanged UI slider callbacks so initial binds never add locks
        if (kotlin.math.abs(snapped - currentGain) < 0.05f) return
        cancelAiGeneration()
        updateActiveProfile { p ->
            val locked10 = _uiState.value.userLockedBands10
            val lockedPeq = _uiState.value.userLockedPeqBands
            val base15 = if (p.bands15.size == 15) p.bands15.toMutableList() else EqBandHelper.resample10To15(p.bands).toMutableList()
            base15[bandIndex] = snapped
            val raw10 = EqBandHelper.resample15To10(base15)
            val resampled10 = if (locked10.isNotEmpty() && p.bands.size == 10) {
                List(10) { idx -> if (idx in locked10) p.bands[idx] else raw10.getOrElse(idx) { 0f } }
            } else {
                raw10
            }
            val rawPeq = if (p.peqBands.size == 15) {
                p.peqBands.mapIndexed { idx, b -> if (idx == bandIndex && idx !in lockedPeq) b.copy(gainDb = snapped) else b }
            } else {
                EqBandHelper.defaultPeqBandsFrom(resampled10)
            }
            val updatedPeq = if (lockedPeq.isNotEmpty()) {
                EqBandHelper.mergeAiPeqWithLocks(
                    currentPeq = p.peqBands,
                    aiPeq = rawPeq,
                    lockedIndices = lockedPeq,
                    dolbySynergyActive = _uiState.value.isDolbySynergyActive
                )
            } else {
                rawPeq
            }
            p.copy(
                bands15 = base15,
                bands = resampled10,
                peqBands = updatedPeq,
                profileName = "Custom 15-Band EQ"
            )
        }
        if (bandIndex !in _uiState.value.userLockedBands15 || !_uiState.value.userOverrodeFifteenBand) {
            _uiState.update {
                it.copy(
                    userLockedBands15 = it.userLockedBands15 + bandIndex,
                    userOverrodeFifteenBand = true
                )
            }
            persistSettingsAsync()
        }
        recordManualTasteEdit(newBands10 = _uiState.value.profile.bands)
    }

    fun resetBand15(bandIndex: Int) {
        if (bandIndex !in 0..14) return
        updateActiveProfile { p ->
            val base15 = if (p.bands15.size == 15) p.bands15.toMutableList() else EqBandHelper.resample10To15(p.bands).toMutableList()
            base15[bandIndex] = 0.0f
            val resampled10 = EqBandHelper.resample15To10(base15)
            p.copy(
                bands15 = base15,
                bands = resampled10,
                peqBands = if (p.peqBands.size == 15) {
                    p.peqBands.mapIndexed { idx, b -> if (idx == bandIndex) b.copy(gainDb = 0.0f) else b }
                } else {
                    EqBandHelper.defaultPeqBandsFrom(resampled10)
                }
            )
        }
        _uiState.update {
            val remaining = it.userLockedBands15 - bandIndex
            it.copy(
                userLockedBands15 = remaining,
                userOverrodeFifteenBand = remaining.isNotEmpty()
            )
        }
        persistSettingsAsync()
    }

    fun updatePeqBand(
        bandIndex: Int,
        centerHz: Int? = null,
        gainDb: Float? = null,
        q: Float? = null,
        filterType: PeqFilterType? = null,
        enabled: Boolean? = null
    ) {
        applyPeqBandEdit(
            bandIndex = bandIndex,
            centerHz = centerHz,
            gainDb = gainDb,
            q = q,
            filterType = filterType,
            enabled = enabled,
            lockBand = true
        )
    }

    private fun applyPeqBandEdit(
        bandIndex: Int,
        centerHz: Int? = null,
        gainDb: Float? = null,
        q: Float? = null,
        filterType: PeqFilterType? = null,
        enabled: Boolean? = null,
        lockBand: Boolean
    ) {
        cancelAiGeneration()
        updateActiveProfile { p ->
            val locked10 = _uiState.value.userLockedBands10
            val locked15 = _uiState.value.userLockedBands15
            val basePeq = (if (p.peqBands.isNotEmpty() && bandIndex in p.peqBands.indices) p.peqBands else EqBandHelper.defaultPeqBandsFrom(p.bands)).toMutableList()
            if (bandIndex !in basePeq.indices) return@updateActiveProfile p
            val old = basePeq[bandIndex]
            val safeGain = gainDb?.takeIf { it.isFinite() }?.let { ((it.coerceIn(-12f, 12f)) * 10f).roundToInt() / 10f } ?: old.gainDb
            val safeQ = q?.takeIf { it.isFinite() }?.let { ((it.coerceIn(0.30f, 8.0f)) * 100f).roundToInt() / 100f } ?: old.q
            val safeFc = centerHz?.coerceIn(20, 20000) ?: old.centerHz
            basePeq[bandIndex] = old.copy(
                centerHz = safeFc,
                gainDb = safeGain,
                q = safeQ,
                filterType = filterType ?: old.filterType,
                enabled = enabled ?: old.enabled
            )
            val raw10 = EqBandHelper.peqToBands10(basePeq)
            val preserved10 = if (locked10.isNotEmpty() && p.bands.size == 10) {
                List(10) { idx -> if (idx in locked10) p.bands[idx] else raw10.getOrElse(idx) { 0f } }
            } else {
                raw10
            }
            val raw15 = EqBandHelper.peqToBands15(basePeq)
            val preserved15 = if (locked15.isNotEmpty() && p.bands15.size == 15) {
                List(15) { idx -> if (idx in locked15) p.bands15[idx] else raw15.getOrElse(idx) { 0f } }
            } else {
                raw15
            }
            p.copy(
                peqBands = basePeq,
                bands = preserved10,
                bands15 = preserved15,
                profileName = "Parametric EQ"
            )
        }
        if (lockBand && bandIndex >= 0) {
            val wasLocked = bandIndex in _uiState.value.userLockedPeqBands && _uiState.value.userOverrodePeq
            if (!wasLocked) {
                _uiState.update {
                    it.copy(
                        userLockedPeqBands = it.userLockedPeqBands + bandIndex,
                        userOverrodePeq = true
                    )
                }
                persistSettingsAsync()
            }
            if (gainDb != null) {
                recordManualTasteEdit(newBands10 = _uiState.value.profile.bands)
            }
        }
    }

    fun resetPeqBand(bandIndex: Int) {
        val state = _uiState.value
        val wasLocked = bandIndex in state.userLockedPeqBands
        if (wasLocked) {
            _uiState.update {
                val remaining = it.userLockedPeqBands - bandIndex
                it.copy(
                    userLockedPeqBands = remaining,
                    userOverrodePeq = remaining.isNotEmpty()
                )
            }
        }
        if (state.aiAccessEnabled && state.aiPeqEnabled) {
            refreshPeqFromAi()
            _uiState.update {
                it.copy(snackbarMessage = "PEQ Band B${bandIndex + 1} unlocked — AI tuning resumed")
            }
            persistSettingsAsync()
            return
        }
        val defaultFc = com.example.model.BAND_FREQUENCIES.getOrElse(bandIndex) {
            com.example.model.BAND_FREQUENCIES_15.getOrElse(bandIndex) { 1000 }
        }
        val currentSize = state.profile.peqBands.size.coerceAtLeast(10)
        val defaultType = when (bandIndex) {
            0 -> PeqFilterType.LOW_SHELF
            currentSize - 1 -> PeqFilterType.HIGH_SHELF
            else -> PeqFilterType.PEAK
        }
        applyPeqBandEdit(
            bandIndex = bandIndex,
            centerHz = defaultFc,
            gainDb = 0.0f,
            q = 1.41f,
            filterType = defaultType,
            enabled = true,
            lockBand = false
        )
        if (wasLocked) persistSettingsAsync()
    }

    fun resetBand(bandIndex: Int) {
        if (bandIndex !in 0..9) return
        updateActiveProfile { p ->
            val updated = p.bands.toMutableList()
            updated[bandIndex] = 0.0f
            val updated15 = EqBandHelper.resample10To15(updated)
            p.copy(
                bands = updated,
                bands15 = updated15,
                peqBands = if (p.peqBands.size == 10) {
                    p.peqBands.mapIndexed { idx, b -> if (idx == bandIndex) b.copy(gainDb = 0.0f) else b }
                } else {
                    EqBandHelper.defaultPeqBandsFrom(updated)
                }
            )
        }
        _uiState.update {
            val remaining = it.userLockedBands10 - bandIndex
            it.copy(
                userLockedBands10 = remaining,
                userOverrodeTenBand = remaining.isNotEmpty()
            )
        }
        persistSettingsAsync()
    }

    fun setPreamp(preampDb: Float) {
        if (!preampDb.isFinite()) return
        val clamped = ((preampDb.coerceIn(-2.0f, 0.0f)) * 10f).roundToInt() / 10f
        // Ignore programmatic / unchanged UI slider callbacks so initial binds never lock preamp
        if (kotlin.math.abs(clamped - _uiState.value.profile.preampDb) < 0.05f) return
        cancelAiGeneration()
        updateActiveProfile { it.copy(preampDb = clamped) }
        if (!_uiState.value.userLockedPreamp || !_uiState.value.userOverrodeEnhancers) {
            _uiState.update { it.copy(userLockedPreamp = true, userOverrodeEnhancers = true) }
            persistSettingsAsync()
        }
    }

    fun nudgePreamp(deltaDb: Float) {
        if (!deltaDb.isFinite()) return
        setPreamp(_uiState.value.profile.preampDb + deltaDb)
    }

    fun resetFlat() {
        cancelAiGeneration()
        val flat10 = List(10) { 0.0f }
        updateActiveProfile { p ->
            p.copy(
                profileName = "Flat Studio Reference",
                bands = flat10,
                bands15 = List(15) { 0.0f },
                peqBands = EqBandHelper.defaultPeqBandsFrom(flat10),
                preampDb = 0.0f,
                bassBoost = false,
                vocalClarity = false,
                trebleAir = false
            )
        }
        _uiState.update {
            it.copy(
                userLockedPeqBands = emptySet(),
                userLockedBands10 = emptySet(),
                userLockedBands15 = emptySet(),
                userOverrodeTenBand = false,
                userOverrodeFifteenBand = false,
                userOverrodePeq = false,
                userOverrodeEnhancers = false,
                userLockedPreamp = false,
                userPinnedBassBoost = false,
                userPinnedVocalClarity = false,
                userPinnedTrebleAir = false,
                snackbarMessage = "EQ reset flat to 0.0 dB"
            )
        }
        persistSettingsAsync()
    }

    fun toggleBypass() {
        _uiState.update { state ->
            val next = !state.bypass
            state.copy(
                bypass = next,
                snackbarMessage = if (next) {
                    if (state.loudnessMatchedBypass) "A/B Bypass ON (Loudness-Matched)" else "A/B Bypass ON — Pure dry signal"
                } else {
                    "DSP Active — Profile engaged"
                }
            )
        }
        pushProfileToHardware()
        persistSettingsAsync()
    }

    // -------------------------------------------------------------------------
    // Quick Enhancers — Pin-ON ("Build Around It") Rule:
    // Turning a toggle ON pins it ON so AI never turns it off automatically and
    // instead tunes surrounding EQ, preamp (-2.0..0.0 dB), stereo & DSP around it.
    // Turning it OFF clears the pin so AI can freely manage it again.
    // -------------------------------------------------------------------------

    fun toggleBassBoost() {
        val nextOn = !_uiState.value.profile.bassBoost
        _uiState.update {
            val stillPinned = nextOn ||
                it.userPinnedVocalClarity ||
                it.userPinnedTrebleAir ||
                it.userPinnedSpeakerProtection ||
                it.userLockedPreamp
            it.copy(
                userPinnedBassBoost = nextOn,
                userOverrodeEnhancers = stillPinned,
                snackbarMessage = if (nextOn) {
                    "Punch Bass ON (Pinned — AI will build around it)"
                } else {
                    "Punch Bass OFF (Pin cleared — AI free to control)"
                }
            )
        }
        updateActiveProfile { it.copy(bassBoost = nextOn) }
        persistSettingsAsync()
    }

    fun toggleVocalClarity() {
        val nextOn = !_uiState.value.profile.vocalClarity
        _uiState.update {
            val stillPinned = it.userPinnedBassBoost ||
                nextOn ||
                it.userPinnedTrebleAir ||
                it.userPinnedSpeakerProtection ||
                it.userLockedPreamp
            it.copy(
                userPinnedVocalClarity = nextOn,
                userOverrodeEnhancers = stillPinned,
                snackbarMessage = if (nextOn) {
                    "Vocal Clarity ON (Pinned — AI will build around it)"
                } else {
                    "Vocal Clarity OFF (Pin cleared — AI free to control)"
                }
            )
        }
        updateActiveProfile { it.copy(vocalClarity = nextOn) }
        persistSettingsAsync()
    }

    fun toggleTrebleAir() {
        val nextOn = !_uiState.value.profile.trebleAir
        _uiState.update {
            val stillPinned = it.userPinnedBassBoost ||
                it.userPinnedVocalClarity ||
                nextOn ||
                it.userPinnedSpeakerProtection ||
                it.userLockedPreamp
            it.copy(
                userPinnedTrebleAir = nextOn,
                userOverrodeEnhancers = stillPinned,
                snackbarMessage = if (nextOn) {
                    "High Air ON (Pinned — AI will build around it)"
                } else {
                    "High Air OFF (Pin cleared — AI free to control)"
                }
            )
        }
        updateActiveProfile { it.copy(trebleAir = nextOn) }
        persistSettingsAsync()
    }

    fun toggleSpeakerProtection() {
        val nextOn = !_uiState.value.profile.speakerProtection
        _uiState.update {
            val stillPinned = it.userPinnedBassBoost ||
                it.userPinnedVocalClarity ||
                it.userPinnedTrebleAir ||
                nextOn ||
                it.userLockedPreamp
            it.copy(
                userPinnedSpeakerProtection = nextOn,
                userOverrodeEnhancers = stillPinned,
                snackbarMessage = if (nextOn) {
                    "Spk Protect ON (Pinned — AI will build around it)"
                } else {
                    "Spk Protect OFF (Pin cleared — AI free to control)"
                }
            )
        }
        updateActiveProfile { it.copy(speakerProtection = nextOn) }
        persistSettingsAsync()
    }

    // -------------------------------------------------------------------------
    // Industry DSP Panel & Pro Engine Stereo / 1M Stereo Pre-Layout Controls
    // -------------------------------------------------------------------------

    fun setMsImagerEnabled(enabled: Boolean) {
        _uiState.update { it.copy(userOverrodeMsImager = true) }
        updateActiveProfile { it.copy(msImagerEnabled = enabled) }
        persistSettingsAsync()
    }

    fun setMsImagerWidth(width: Float) {
        if (!width.isFinite()) return
        _uiState.update { it.copy(userOverrodeMsImager = true) }
        updateActiveProfile {
            it.copy(msImagerWidth = ((width.coerceIn(0.6f, 1.5f)) * 100f).roundToInt() / 100f)
        }
        persistSettingsAsync()
    }

    fun resetMsImagerWidth() {
        _uiState.update {
            it.copy(
                userOverrodeMsImager = false,
                snackbarMessage = "[M/S] Imager reset to 1.00x (AI Unlocked)"
            )
        }
        updateActiveProfile { it.copy(msImagerWidth = 1.00f) }
        persistSettingsAsync()
    }

    fun unlockMsImagerOverride() {
        _uiState.update {
            it.copy(
                userOverrodeMsImager = false,
                snackbarMessage = "[M/S] Imager unlocked for AI"
            )
        }
        persistSettingsAsync()
    }

    fun setStereoVocalCenterFocus(focus: Float) {
        if (!focus.isFinite()) return
        _uiState.update { it.copy(userOverrodeIndustryRack = true, userOverrodeStereoLayout = true) }
        updateActiveProfile {
            it.copy(stereoVocalCenterFocus = ((focus.coerceIn(0.40f, 0.95f)) * 100f).roundToInt() / 100f)
        }
        persistSettingsAsync()
    }

    fun setSpatialDeHarshAmount(amount: Float) {
        if (!amount.isFinite()) return
        _uiState.update { it.copy(userOverrodeSpatial = true) }
        updateActiveProfile {
            it.copy(spatialDeHarshAmount = ((amount.coerceIn(0.0f, 1.0f)) * 100f).roundToInt() / 100f)
        }
        persistSettingsAsync()
    }

    fun setSubExciterEnabled(enabled: Boolean) {
        _uiState.update { it.copy(userOverrodeSubExciter = true, userOverrodeIndustryRack = true) }
        updateActiveProfile { it.copy(subExciterEnabled = enabled) }
        persistSettingsAsync()
    }

    fun setSubExciterAmount(amount: Float) {
        if (!amount.isFinite()) return
        _uiState.update { it.copy(userOverrodeSubExciter = true, userOverrodeIndustryRack = true) }
        updateActiveProfile { it.copy(subExciterAmount = ((amount.coerceIn(0f, 1f)) * 100f).roundToInt() / 100f) }
        persistSettingsAsync()
    }

    fun setMultibandGlueEnabled(enabled: Boolean) {
        _uiState.update { it.copy(userOverrodeMultibandGlue = true, userOverrodeIndustryRack = true) }
        updateActiveProfile { it.copy(multibandGlueEnabled = enabled) }
        persistSettingsAsync()
    }

    fun setMultibandGlueAmount(amount: Float) {
        if (!amount.isFinite()) return
        _uiState.update { it.copy(userOverrodeMultibandGlue = true, userOverrodeIndustryRack = true) }
        updateActiveProfile { it.copy(multibandGlueAmount = ((amount.coerceIn(0f, 1f)) * 100f).roundToInt() / 100f) }
        persistSettingsAsync()
    }

    fun setTransientPunchAmount(amount: Float) {
        if (!amount.isFinite()) return
        _uiState.update { it.copy(userOverrodeMultibandGlue = true, userOverrodeIndustryRack = true) }
        updateActiveProfile { it.copy(transientPunchAmount = ((amount.coerceIn(0f, 1f)) * 100f).roundToInt() / 100f) }
        persistSettingsAsync()
    }

    fun setTruePeakLimiterEnabled(enabled: Boolean) {
        _uiState.update { it.copy(userOverrodeTruePeakLimiter = true, userOverrodeIndustryRack = true) }
        updateActiveProfile { it.copy(truePeakLimiterEnabled = enabled) }
        persistSettingsAsync()
    }

    fun setLimiterCeilingDb(ceilingDb: Float) {
        if (!ceilingDb.isFinite()) return
        _uiState.update { it.copy(userOverrodeTruePeakLimiter = true, userOverrodeIndustryRack = true) }
        updateActiveProfile { it.copy(limiterCeilingDb = ((ceilingDb.coerceIn(-2.0f, -0.1f)) * 10f).roundToInt() / 10f) }
        persistSettingsAsync()
    }

    // -------------------------------------------------------------------------
    // 7 Master DSP Modes + 6 Beta DSP Modes + Per-Section & Per-Processor Unlocks
    // -------------------------------------------------------------------------

    fun selectMasterDsp(mode: MasterDspMode) {
        _uiState.update { it.copy(userOverrodeMasterDsp = true) }
        updateActiveProfile { it.copy(masterDsp = mode) }
        persistSettingsAsync()
    }

    fun selectBetaDsp(mode: BetaDspMode) {
        _uiState.update { it.copy(userOverrodeBetaDsp = true) }
        updateActiveProfile { it.copy(betaDsp = mode) }
        persistSettingsAsync()
    }

    fun unlockPresetsOverride() {
        manualPresetOverrideSongKey = null
        com.example.audio.StudioEqPipeline.clearManualPresetOverride()
        _uiState.update {
            it.copy(
                userOverrodePresets = false,
                userOverrodeTenBand = false,
                userOverrodeFifteenBand = false,
                userOverrodePeq = false,
                userLockedBands10 = emptySet(),
                userLockedBands15 = emptySet(),
                userLockedPreamp = false,
                smartAutoActive = it.aiAccessEnabled && it.aiPresetsEnabled,
                snackbarMessage = "Industry & User Presets unlocked for AI"
            )
        }
        if (_uiState.value.aiAccessEnabled && _uiState.value.aiPresetsEnabled) {
            applySmartAuto()
        } else {
            persistSettingsAsync()
        }
    }

    fun unlockTenBandOverrides() {
        _uiState.update {
            it.copy(
                userLockedBands10 = emptySet(),
                userOverrodeTenBand = false,
                snackbarMessage = "All 10-Band EQ sliders unlocked for AI"
            )
        }
        persistSettingsAsync()
        if (_uiState.value.aiAccessEnabled && _uiState.value.aiTenBandEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun unlockFifteenBandOverrides() {
        _uiState.update {
            it.copy(
                userLockedBands15 = emptySet(),
                userOverrodeFifteenBand = false,
                snackbarMessage = "All 15-Band EQ sliders unlocked for AI"
            )
        }
        persistSettingsAsync()
        if (_uiState.value.aiAccessEnabled && _uiState.value.aiFifteenBandEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun unlockEnhancersOverrides() {
        _uiState.update {
            it.copy(
                userOverrodeEnhancers = false,
                userLockedPreamp = false,
                userPinnedBassBoost = false,
                userPinnedVocalClarity = false,
                userPinnedTrebleAir = false,
                userPinnedSpeakerProtection = false,
                snackbarMessage = "Preamp & Quick Enhancers unlocked for AI"
            )
        }
        persistSettingsAsync()
        if (_uiState.value.aiAccessEnabled && _uiState.value.aiEnhancersEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun unlockSoundSeparationOverride() {
        _uiState.update {
            it.copy(
                userOverrodeSoundSeparationMode = false,
                userOverrodeSoundSeparationStrength = false,
                soundSeparationMode = SoundSeparationMode.AUTO_AI,
                snackbarMessage = "Sound Separation & Separation Strength unlocked for Auto AI"
            )
        }
        updateActiveProfile { it.copy(soundSeparationMode = SoundSeparationMode.AUTO_AI) }
        persistSettingsAsync()
        if (_uiState.value.aiAccessEnabled && _uiState.value.aiSoundSeparationEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun unlockSoundSeparationStrengthOverride() {
        _uiState.update {
            it.copy(
                userOverrodeSoundSeparationStrength = false,
                snackbarMessage = "Separation Strength unlocked for AI"
            )
        }
        persistSettingsAsync()
        val s = _uiState.value
        if (s.aiAccessEnabled && s.aiSoundSeparationEnabled && s.aiSoundSeparationStrengthEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun unlockMasterDspOverride() {
        _uiState.update {
            it.copy(
                userOverrodeMasterDsp = false,
                snackbarMessage = "7 Master DSP Modes unlocked for AI"
            )
        }
        persistSettingsAsync()
    }

    fun unlockIndustryRackOverride() {
        _uiState.update {
            it.copy(
                userOverrodeIndustryRack = false,
                userOverrodeMsImager = false,
                userOverrodeSubExciter = false,
                userOverrodeMultibandGlue = false,
                userOverrodeTruePeakLimiter = false,
                userOverrodeStereoLayout = false,
                snackbarMessage = "Industry Rack & M/S Imager unlocked for AI"
            )
        }
        persistSettingsAsync()
    }

    fun unlockSubExciterOverride() {
        _uiState.update { s ->
            val keepRackLock = s.userOverrodeMultibandGlue || s.userOverrodeTruePeakLimiter || s.userOverrodeStereoLayout
            s.copy(
                userOverrodeSubExciter = false,
                userOverrodeIndustryRack = keepRackLock,
                snackbarMessage = "Sub-Bass Harmonic Exciter unlocked for AI"
            )
        }
        persistSettingsAsync()
    }

    fun unlockMultibandGlueOverride() {
        _uiState.update { s ->
            val keepRackLock = s.userOverrodeSubExciter || s.userOverrodeTruePeakLimiter || s.userOverrodeStereoLayout
            s.copy(
                userOverrodeMultibandGlue = false,
                userOverrodeIndustryRack = keepRackLock,
                snackbarMessage = "Multiband Glue & Transient Punch unlocked for AI"
            )
        }
        persistSettingsAsync()
    }

    fun unlockTruePeakLimiterOverride() {
        _uiState.update { s ->
            val keepRackLock = s.userOverrodeSubExciter || s.userOverrodeMultibandGlue || s.userOverrodeStereoLayout
            s.copy(
                userOverrodeTruePeakLimiter = false,
                userOverrodeIndustryRack = keepRackLock,
                snackbarMessage = "True-Peak Limiter unlocked for AI"
            )
        }
        persistSettingsAsync()
    }

    fun unlockLrBalanceOverride() {
        _uiState.update {
            it.copy(
                userOverrodeLrBalance = false,
                snackbarMessage = "L / R Channel Balance unlocked for AI micro-centering"
            )
        }
        persistSettingsAsync()
    }

    fun unlockBetaDspOverride() {
        _uiState.update {
            it.copy(
                userOverrodeBetaDsp = false,
                snackbarMessage = "6 Beta DSP Modes unlocked for AI"
            )
        }
        persistSettingsAsync()
    }

    fun unlockOrbitSpeedOverride() {
        _uiState.update {
            it.copy(
                userOverrodeOrbitSpeed = false,
                snackbarMessage = "Orbit Speed unlocked for AI"
            )
        }
        pushMaster360Runtime()
        evaluateCurrentTrackChoreography()
        persistSettingsAsync()
    }

    fun unlockOrbitRadiusOverride() {
        _uiState.update {
            it.copy(
                userOverrodeOrbitRadius = false,
                snackbarMessage = "360° Surround Depth / Radius unlocked for AI"
            )
        }
        pushMaster360Runtime()
        evaluateCurrentTrackChoreography()
        persistSettingsAsync()
    }

    fun unlockFlowMapOverride() {
        _uiState.update { state ->
            val next = state.copy(
                userOverrodeFlowMap = false,
                userOverrodeOrbitSpeed = false,
                userOverrodeOrbitRadius = false,
                userOverrodeSoundSeparationMode = false,
                userOverrodeSoundSeparationStrength = false,
                soundSeparationMode = SoundSeparationMode.AUTO_AI,
                lockedFlowNodes = emptySet(),
                snackbarMessage = "[FLOW] 360° Speaker Map & Sound Separation unlocked for AI"
            )
            next.copy(autoRouteMode = recomputeAutoRouteMode(next))
        }
        updateActiveProfile { it.copy(soundSeparationMode = SoundSeparationMode.AUTO_AI) }
        StudioAudioRuntime.updateLockedFlowNodes(emptySet())
        refreshFlowLayoutFromAi()
        pushMaster360Runtime()
        evaluateCurrentTrackChoreography()
        persistSettingsAsync()
        if (_uiState.value.aiAccessEnabled && _uiState.value.aiSoundSeparationEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun unlockAllPeqOverrides() {
        _uiState.update {
            it.copy(
                userLockedPeqBands = emptySet(),
                userOverrodePeq = false,
                snackbarMessage = "All Parametric PEQ bands unlocked for AI"
            )
        }
        refreshPeqFromAi()
        persistSettingsAsync()
    }

    fun unlockPeqBandOverride(bandIndex: Int) {
        _uiState.update {
            val remaining = it.userLockedPeqBands - bandIndex
            it.copy(
                userLockedPeqBands = remaining,
                userOverrodePeq = remaining.isNotEmpty(),
                snackbarMessage = "PEQ Band B${bandIndex + 1} unlocked for AI"
            )
        }
        refreshPeqFromAi()
        persistSettingsAsync()
    }

    fun unlockDspManualOverrides() {
        _uiState.update { state ->
            val disabledModules = buildList {
                if (!state.aiPresetsEnabled) add("Presets")
                if (!state.aiTenBandEnabled) add("10-Band")
                if (!state.aiFifteenBandEnabled) add("15-Band")
                if (!state.aiPeqEnabled) add("PEQ")
                if (!state.aiEnhancersEnabled) add("Enhancers")
                if (!state.aiMasterDspEnabled) add("Master DSP")
                if (!state.aiIndustryRackEnabled) add("Industry Rack")
                if (!state.aiMsImagerEnabled) add("M/S Imager")
                if (!state.aiSubExciterEnabled) add("Sub Exciter")
                if (!state.aiMultibandGlueEnabled) add("Multiband Glue")
                if (!state.aiTruePeakLimiterEnabled) add("True-Peak Limiter")
                if (!state.aiLrBalanceEnabled) add("L/R Balance")
                if (!state.aiBetaDspEnabled) add("Beta DSP")
                if (!state.aiSpatial3dEnabled) add("3D Spatial")
                if (!state.aiFlowMapEnabled) add("360° Flow")
                if (!state.aiOrbitSpeedEnabled) add("Orbit Speed")
                if (!state.aiOrbitRadiusEnabled) add("Orbit Radius")
                if (!state.aiSoundSeparationEnabled) add("Separation")
                if (!state.aiSoundSeparationStrengthEnabled) add("Sep Strength")
            }
            val msg = when {
                !state.aiAccessEnabled ->
                    "Manual locks cleared (Master AI Access is OFF in PRO Settings)"
                disabledModules.isNotEmpty() ->
                    "Manual locks cleared (Module AI OFF for: ${disabledModules.joinToString(", ")})"
                else ->
                    "All DSP, Rack, Balance, PEQ, Separation, [FLOW] & Preset sections unlocked for AI"
            }
            val next = state.copy(
                userOverrodePresets = false,
                userOverrodeTenBand = false,
                userOverrodeFifteenBand = false,
                userOverrodePeq = false,
                userOverrodeEnhancers = false,
                userOverrodeMasterDsp = false,
                userOverrodeIndustryRack = false,
                userOverrodeMsImager = false,
                userOverrodeSubExciter = false,
                userOverrodeMultibandGlue = false,
                userOverrodeTruePeakLimiter = false,
                userOverrodeLrBalance = false,
                userOverrodeBetaDsp = false,
                userOverrodeSpatial = false,
                userOverrodeStereoLayout = false,
                userOverrodeFlowMap = false,
                userOverrodeOrbitSpeed = false,
                userOverrodeOrbitRadius = false,
                userOverrodeSoundSeparationMode = false,
                userOverrodeSoundSeparationStrength = false,
                soundSeparationMode = SoundSeparationMode.AUTO_AI,
                lockedFlowNodes = emptySet(),
                userLockedPeqBands = emptySet(),
                userLockedBands10 = emptySet(),
                userLockedBands15 = emptySet(),
                userLockedPreamp = false,
                snackbarMessage = msg
            )
            next.copy(autoRouteMode = recomputeAutoRouteMode(next))
        }
        StudioAudioRuntime.updateLockedFlowNodes(emptySet())
        updateActiveProfile { it.copy(soundSeparationMode = SoundSeparationMode.AUTO_AI) }
        refreshPeqFromAi()
        pushMaster360Runtime()
        persistSettingsAsync()
        if (_uiState.value.aiAccessEnabled && _uiState.value.aiSoundSeparationEnabled) {
            generateSongIqEq(silentSnackbar = true, debounceMs = 25L)
        }
    }

    fun unlockSpatialOverride() {
        _uiState.update {
            it.copy(
                userOverrodeSpatial = false,
                userOverrodeStereoLayout = false,
                snackbarMessage = "3D Spatial & 1M Stereo unlocked for AI"
            )
        }
        persistSettingsAsync()
    }

    // -------------------------------------------------------------------------
    // 3D Spatial Soundstage + [FLOW] 360° Speaker Map
    // -------------------------------------------------------------------------

    fun setSpatializerEnabled(enabled: Boolean) {
        _uiState.update { it.copy(userOverrodeSpatial = true) }
        updateActiveProfile { it.copy(spatializerEnabled = enabled) }
        persistSettingsAsync()
    }

    fun setSpatialWidth(width: Float) {
        if (!width.isFinite()) return
        val snappedWidth = ((width.coerceIn(0.5f, 2.0f)) * 100f).roundToInt() / 100f
        _uiState.update { it.copy(userOverrodeSpatial = true) }
        updateActiveProfile { it.copy(spatialWidth = snappedWidth) }
        recordManualTasteEdit(newSpatialWidth = snappedWidth)
        persistSettingsAsync()
    }

    fun setSpatialDepth(depth: Float) {
        if (!depth.isFinite()) return
        _uiState.update { it.copy(userOverrodeSpatial = true) }
        updateActiveProfile { it.copy(spatialDepth = ((depth.coerceIn(0f, 1f)) * 100f).roundToInt() / 100f) }
        persistSettingsAsync()
    }

    fun setSpatialRoomSize(room: Float) {
        if (!room.isFinite()) return
        _uiState.update { it.copy(userOverrodeSpatial = true) }
        updateActiveProfile { it.copy(spatialRoomSize = ((room.coerceIn(0f, 1f)) * 100f).roundToInt() / 100f) }
        persistSettingsAsync()
    }

    fun setSpatialMode(mode: SpatialRenderMode) {
        _uiState.update { it.copy(userOverrodeSpatial = true) }
        updateActiveProfile { it.copy(spatialMode = mode) }
        persistSettingsAsync()
    }

    fun toggleSpatialHrtfLayer(enabled: Boolean) {
        val cur = _uiState.value.profile.spatialMode
        val next = when {
            enabled && cur.usesSpeakerXtc -> SpatialRenderMode.HYBRID_HRTF_XTC
            enabled -> SpatialRenderMode.BINAURAL
            !enabled && cur.usesSpeakerXtc -> SpatialRenderMode.CROSSTALK_CANCEL
            else -> SpatialRenderMode.BINAURAL
        }
        setSpatialMode(next)
    }

    fun toggleSpatialXtcLayer(enabled: Boolean) {
        val cur = _uiState.value.profile.spatialMode
        val next = when {
            enabled && cur.usesBinauralHrtf -> SpatialRenderMode.HYBRID_HRTF_XTC
            enabled -> SpatialRenderMode.CROSSTALK_CANCEL
            !enabled && cur.usesBinauralHrtf -> SpatialRenderMode.BINAURAL
            else -> SpatialRenderMode.CROSSTALK_CANCEL
        }
        setSpatialMode(next)
    }

    fun setSoundSeparationEnabled(enabled: Boolean) {
        for (target in AudioTarget.entries) {
            val existing = deviceMemory[target] ?: DeviceProfile.defaultFor(target)
            deviceMemory[target] = existing.copy(soundSeparationEnabled = enabled)
        }
        _uiState.update { state ->
            val updatedProfile = state.profile.copy(soundSeparationEnabled = enabled)
            deviceMemory[state.activeTarget] = updatedProfile
            state.copy(
                soundSeparationEnabled = enabled,
                profile = updatedProfile,
                snackbarMessage = if (enabled) {
                    "Multi-Band Sound Separation ON (VOCAL -> C • BASS -> SUB • INST -> L/R • AIR -> SL/SR)"
                } else {
                    "Multi-Band Sound Separation OFF (Standard Stereo Routing)"
                }
            )
        }
        if (!enabled) {
            StudioAudioRuntime.instrumentDecoder.reset()
        }
        val s = _uiState.value
        StudioAudioRuntime.hardwareDsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = StudioAudioRuntime.instrumentDecoder,
            aiAccessEnabled = s.aiAccessEnabled,
            soundSeparationEnabled = enabled
        )
        pushProfileToHardware()
        StudioAudioRuntime.updateLiveMasterPosition(
            x = s.liveMasterPosition.x,
            y = s.liveMasterPosition.y,
            applyHardwareDsp = !s.bypass
        )
        persistDeviceMemoryAsync()
        persistSettingsAsync()
    }

    fun setSoundSeparationMode(mode: SoundSeparationMode) {
        val manualOverride = mode != SoundSeparationMode.AUTO_AI
        for (target in AudioTarget.entries) {
            val existing = deviceMemory[target] ?: DeviceProfile.defaultFor(target)
            deviceMemory[target] = existing.copy(soundSeparationMode = mode)
        }
        _uiState.update { state ->
            val resolvedAuto = state.profile.resolvedAutoSeparationMode
            val effectiveMode = if (mode == SoundSeparationMode.AUTO_AI) {
                if (resolvedAuto == SoundSeparationMode.AUTO_AI) SoundSeparationMode.HIP_HOP_POP else resolvedAuto
            } else {
                mode
            }
            val updatedPercentages = if (!state.userOverrodeFlowMap || mode != SoundSeparationMode.AUTO_AI) {
                HardwareDspController.computeModeDirectionalPercentages(
                    mode = effectiveMode,
                    currentPercentages = state.profile.speakerNodePercentages,
                    lockedNodes = state.lockedFlowNodes,
                    dolbySynergyActive = state.isDolbySynergyActive
                )
            } else {
                state.profile.speakerNodePercentages
            }
            val updatedGains = updatedPercentages.mapValues { (key, pct) ->
                if (key == SpeakerNode.MASTER.key) 1.0f else (pct / 100f).coerceIn(0f, 1.25f)
            }
            val updatedProfile = state.profile.copy(
                soundSeparationEnabled = true,
                soundSeparationMode = mode,
                speakerNodePercentages = updatedPercentages,
                speakerNodeGains = updatedGains
            )
            deviceMemory[state.activeTarget] = updatedProfile
            state.copy(
                soundSeparationEnabled = true,
                soundSeparationMode = mode,
                effectiveSoundSeparationMode = updatedProfile.effectiveSoundSeparationMode,
                userOverrodeSoundSeparationMode = manualOverride,
                profile = updatedProfile,
                snackbarMessage = if (mode == SoundSeparationMode.AUTO_AI) {
                    "Sound Separation: Auto AI (${updatedProfile.effectiveSoundSeparationMode.label}) — ${updatedProfile.effectiveSoundSeparationMode.tagSummary}"
                } else {
                    "Sound Separation: ${mode.label} — ${mode.tagSummary}"
                }
            )
        }
        val s = _uiState.value
        StudioAudioRuntime.hardwareDsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = StudioAudioRuntime.instrumentDecoder,
            aiAccessEnabled = s.aiAccessEnabled,
            soundSeparationEnabled = s.soundSeparationEnabled
        )
        pushProfileToHardware()
        StudioAudioRuntime.updateLiveMasterPosition(
            x = s.liveMasterPosition.x,
            y = s.liveMasterPosition.y,
            applyHardwareDsp = !s.bypass
        )
        persistDeviceMemoryAsync()
        persistSettingsAsync()
    }

    fun setSoundSeparationStrength(strength: Float) {
        cancelAiGeneration()
        val clamped = (((if (strength.isFinite()) strength else 1.0f).coerceIn(0.50f, 1.35f) * 100f).roundToInt() / 100f)
        for (target in AudioTarget.entries) {
            val existing = deviceMemory[target] ?: DeviceProfile.defaultFor(target)
            deviceMemory[target] = existing.copy(
                soundSeparationEnabled = true,
                soundSeparationStrength = clamped
            )
        }
        _uiState.update { state ->
            val updatedProfile = state.profile.copy(
                soundSeparationEnabled = true,
                soundSeparationStrength = clamped
            )
            deviceMemory[state.activeTarget] = updatedProfile
            val presetLabel = when {
                kotlin.math.abs(clamped - 0.75f) < 0.02f -> "Natural (0.75x)"
                kotlin.math.abs(clamped - 1.00f) < 0.02f -> "Studio (1.00x)"
                kotlin.math.abs(clamped - 1.30f) < 0.02f -> "Ultra (1.30x)"
                else -> String.format(java.util.Locale.US, "%.2fx", clamped)
            }
            state.copy(
                soundSeparationEnabled = true,
                soundSeparationStrength = clamped,
                userOverrodeSoundSeparationStrength = true,
                profile = updatedProfile,
                snackbarMessage = "6-Zone Separation Strength: $presetLabel (Manual Lock)"
            )
        }
        val s = _uiState.value
        StudioAudioRuntime.hardwareDsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = StudioAudioRuntime.instrumentDecoder,
            aiAccessEnabled = s.aiAccessEnabled,
            soundSeparationEnabled = s.soundSeparationEnabled
        )
        pushProfileToHardware()
        StudioAudioRuntime.updateLiveMasterPosition(
            x = s.liveMasterPosition.x,
            y = s.liveMasterPosition.y,
            applyHardwareDsp = !s.bypass
        )
        persistDeviceMemoryAsync()
        persistSettingsAsync()
    }

    fun toggleCustomRouteNode(nodeKey: String) {
        _uiState.update {
            it.copy(
                userOverrodeFlowMap = true,
                autoRouteMode = false,
                lockedFlowNodes = it.lockedFlowNodes + nodeKey
            )
        }
        StudioAudioRuntime.updateLockedFlowNodes(_uiState.value.lockedFlowNodes)
        updateActiveProfile { p ->
            val next = if (p.customRoute.isEmpty()) {
                SpeakerNode.allNodeKeys.toMutableList()
            } else {
                p.customRoute.toMutableList()
            }
            val nextPct = p.speakerNodePercentages.toMutableMap()
            val nextGains = p.speakerNodeGains.toMutableMap()
            if (next.contains(nodeKey)) {
                next.remove(nodeKey)
                nextPct[nodeKey] = 0
                nextGains[nodeKey] = 0.0f
            } else {
                next.add(nodeKey)
                val restoredPct = if (nodeKey == SpeakerNode.MASTER.key) 100 else 85
                nextPct[nodeKey] = restoredPct
                nextGains[nodeKey] = restoredPct / 100f
            }
            p.copy(
                customRoute = next,
                speakerNodePercentages = nextPct,
                speakerNodeGains = nextGains
            )
        }
        persistSettingsAsync()
    }

    fun clearCustomRoute() {
        _uiState.update {
            it.copy(
                userOverrodeFlowMap = true,
                autoRouteMode = false,
                snackbarMessage = "Custom route open — All 13 plates balanced (Manual Lock)"
            )
        }
        updateActiveProfile {
            it.copy(
                customRoute = emptyList(),
                speakerNodePercentages = SpeakerNode.defaultNodePercentages(),
                speakerNodeGains = SpeakerNode.defaultNodeGains()
            )
        }
        persistSettingsAsync()
    }

    fun resetDefaultCustomRoute() {
        _uiState.update {
            it.copy(
                userOverrodeFlowMap = true,
                autoRouteMode = false,
                snackbarMessage = "All 13-node default 360° speaker route restored (Manual Lock)"
            )
        }
        updateActiveProfile {
            it.copy(
                customRoute = SpeakerNode.allNodeKeys,
                speakerNodePercentages = SpeakerNode.defaultNodePercentages(),
                speakerNodeGains = SpeakerNode.defaultNodeGains()
            )
        }
        persistSettingsAsync()
    }

    /**
     * Persists a manually dragged 360° speaker plate position (`0.08..0.92` normalized)
     * per audio target and immediately locks `[FLOW]` to Manual Override (`Zero Snap-Back`).
     */
    fun updateSpeakerPosition(nodeKey: String, x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        if (SpeakerNode.entries.none { it.key == nodeKey }) return
        val nx = (x.coerceIn(0.08f, 0.92f) * 1000f).roundToInt() / 1000f
        val ny = (y.coerceIn(0.08f, 0.92f) * 1000f).roundToInt() / 1000f
        val draggedMaster = nodeKey == SpeakerNode.MASTER.key
        _uiState.update {
            it.copy(
                userOverrodeFlowMap = true,
                autoRouteMode = false,
                lockedFlowNodes = it.lockedFlowNodes + nodeKey,
                master360OrbitEnabled = if (draggedMaster) false else it.master360OrbitEnabled,
                masterOrbitMode = if (draggedMaster) MasterOrbitMode.STATIC_CENTER else it.masterOrbitMode
            )
        }
        StudioAudioRuntime.updateLockedFlowNodes(_uiState.value.lockedFlowNodes)
        updateActiveProfile { p ->
            val updatedMap = p.speakerPositions.toMutableMap()
            updatedMap[nodeKey] = SpeakerCoordinate(nx, ny)
            p.copy(speakerPositions = updatedMap)
        }
        if (draggedMaster) {
            val s = _uiState.value
            pushMaster360Runtime(s)
            StudioAudioRuntime.updateLiveMasterPosition(nx, ny, applyHardwareDsp = !s.bypass)
        }
        persistSettingsAsync()
    }

    fun resetSpeakerPositions() {
        _uiState.update {
            it.copy(
                userOverrodeFlowMap = true,
                autoRouteMode = false,
                lockedFlowNodes = emptySet(),
                snackbarMessage = "360° speaker plate layout reset to studio ring"
            )
        }
        StudioAudioRuntime.updateLockedFlowNodes(emptySet())
        updateActiveProfile {
            it.copy(
                speakerPositions = SpeakerNode.defaultNormalizedPositions(),
                speakerNodeGains = SpeakerNode.defaultNodeGains(),
                speakerNodePercentages = SpeakerNode.defaultNodePercentages()
            )
        }
        val s = _uiState.value
        if (!s.master360OrbitEnabled || s.masterOrbitMode == MasterOrbitMode.STATIC_CENTER) {
            StudioAudioRuntime.updateLiveMasterPosition(0.50f, 0.50f, applyHardwareDsp = !s.bypass)
        }
        persistSettingsAsync()
    }

    // -------------------------------------------------------------------------
    // 360° Moving MASTER Surround Orbit Controls
    // -------------------------------------------------------------------------

    fun setMaster360OrbitEnabled(enabled: Boolean) {
        val current = _uiState.value
        val nextMode = when {
            enabled && current.masterOrbitMode == MasterOrbitMode.STATIC_CENTER -> MasterOrbitMode.AI_SMART
            else -> current.masterOrbitMode
        }
        _uiState.update {
            it.copy(
                master360OrbitEnabled = enabled,
                masterOrbitMode = nextMode,
                snackbarMessage = if (enabled) {
                    if (current.isAudioActive) {
                        "360° Master Motion ON (${nextMode.label})"
                    } else {
                        "360° Master Motion Armed (${nextMode.label} — starts when music plays)"
                    }
                } else {
                    "360° Master Motion OFF (Centered)"
                }
            )
        }
        pushMaster360Runtime()
        if (enabled) {
            evaluateCurrentTrackChoreography()
        }
        persistSettingsAsync()
    }

    fun setMasterOrbitMode(mode: MasterOrbitMode) {
        val enabled = mode != MasterOrbitMode.STATIC_CENTER
        val playing = _uiState.value.isAudioActive
        _uiState.update {
            it.copy(
                masterOrbitMode = mode,
                master360OrbitEnabled = enabled,
                snackbarMessage = when {
                    !enabled -> "Master Position Fixed (Drag MASTER anywhere)"
                    playing -> "360° Master Motion: ${mode.label}"
                    else -> "${mode.label} armed — moves only while music is playing"
                }
            )
        }
        pushMaster360Runtime()
        if (enabled) {
            evaluateCurrentTrackChoreography()
        }
        persistSettingsAsync()
    }

    fun setMasterOrbitSpeed(speed: Float) {
        if (!speed.isFinite()) return
        val snapped = ((speed.coerceIn(0.15f, 1.50f)) * 100f).roundToInt() / 100f
        _uiState.update { it.copy(masterOrbitSpeed = snapped, userOverrodeOrbitSpeed = true) }
        pushMaster360Runtime()
        persistSettingsAsync()
    }

    fun setMasterOrbitRadius(radius: Float) {
        if (!radius.isFinite()) return
        val snapped = ((radius.coerceIn(0.08f, 0.34f)) * 100f).roundToInt() / 100f
        _uiState.update { it.copy(masterOrbitRadius = snapped, userOverrodeOrbitRadius = true) }
        pushMaster360Runtime()
        persistSettingsAsync()
    }

    fun publishCanvasMasterOrbitPosition(x: Float, y: Float) {
        val s = _uiState.value
        if (!s.isAudioActive || s.bypass || !x.isFinite() || !y.isFinite()) return
        StudioAudioRuntime.updateLiveMasterPosition(x, y, applyHardwareDsp = true)
    }

    private fun pushMaster360Runtime(s: StudioEqUiState = _uiState.value) {
        StudioAudioRuntime.configureMaster360Orbit(
            enabled = s.master360OrbitEnabled,
            mode = s.masterOrbitMode,
            speed = s.masterOrbitSpeed,
            radius = s.masterOrbitRadius,
            aiDrivesSpeed = s.aiAccessEnabled && s.aiOrbitSpeedEnabled && !s.userOverrodeOrbitSpeed,
            aiDrivesRadius = s.aiAccessEnabled && s.aiOrbitRadiusEnabled && !s.userOverrodeOrbitRadius
        )
    }

    private fun applyAiOrbitDecisionToUiAndRuntime(
        decision: Master360MotionEngine.AiMasterChoreographyDecision
    ) {
        var latestState: StudioEqUiState? = null
        _uiState.update { s ->
            val canAiSpeed = s.aiAccessEnabled && s.aiOrbitSpeedEnabled && !s.userOverrodeOrbitSpeed
            val canAiRadius = s.aiAccessEnabled && s.aiOrbitRadiusEnabled && !s.userOverrodeOrbitRadius
            val nextSpeed = if (canAiSpeed && s.master360OrbitEnabled && s.masterOrbitMode != MasterOrbitMode.STATIC_CENTER) {
                val safeSpeed = if (decision.recommendedSpeed.isFinite()) decision.recommendedSpeed else s.masterOrbitSpeed
                ((safeSpeed.coerceIn(0.15f, 1.50f)) * 100f).roundToInt() / 100f
            } else {
                s.masterOrbitSpeed
            }
            val nextRadius = if (canAiRadius && s.master360OrbitEnabled && s.masterOrbitMode != MasterOrbitMode.STATIC_CENTER) {
                val safeRadius = if (decision.recommendedRadius.isFinite()) decision.recommendedRadius else s.masterOrbitRadius
                ((safeRadius.coerceIn(0.08f, 0.34f)) * 100f).roundToInt() / 100f
            } else {
                s.masterOrbitRadius
            }
            s.copy(
                masterOrbitSpeed = nextSpeed,
                masterOrbitRadius = nextRadius
            ).also { latestState = it }
        }
        val latest = latestState ?: _uiState.value
        pushMaster360Runtime(latest)
        if (latest.master360OrbitEnabled && latest.masterOrbitMode == MasterOrbitMode.AI_SMART && latest.aiAccessEnabled) {
            StudioAudioRuntime.applyAiMasterChoreography(
                decision = decision,
                isAudioActive = latest.isAudioActive
            )
        }
    }

    private fun evaluateCurrentTrackChoreography(fft7: FloatArray? = null) {
        val s = _uiState.value
        if (!s.master360OrbitEnabled || s.masterOrbitMode == MasterOrbitMode.STATIC_CENTER) return
        if (!s.aiAccessEnabled) return
        if (StudioAudioRuntime.isBluetoothVideoPlaybackActive() || StudioAudioRuntime.shouldUseZeroJitterVideoSyncMode()) {
            pushMaster360Runtime(s)
            return
        }
        val title = s.currentTrack.displayTitle.ifBlank { "Live Acoustic Stream" }
        val flavor = songIqEngine.classifyTrackFlavor(title)
        val anchor = s.profile.speakerPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.50f, 0.50f)
        val nowMs = System.currentTimeMillis()
        val decision = Master360MotionEngine.evaluateAiChoreography(
            trackTitle = title,
            trackFlavor = flavor,
            fft7 = fft7 ?: floatArrayOf(1.0f, 1.0f, 0.9f, 0.9f, 0.9f, 1.0f, 1.0f),
            effectiveTarget = effectiveTarget(s),
            anchor = anchor,
            teleportStep = liveTeleportStep,
            nowMs = nowMs,
            lastTeleportMs = lastLiveTeleportMs
        )
        if (decision.shouldTeleport) {
            lastLiveTeleportMs = nowMs
            liveTeleportStep++
        }
        applyAiOrbitDecisionToUiAndRuntime(decision)
    }

    // -------------------------------------------------------------------------
    // Triple-AI [AI] Auto-EQ, Mid-Song Checks, 1M Stereo & 360° Spatial Judge AI
    // -------------------------------------------------------------------------

    fun toggleAiAutoEq() {
        val current = _uiState.value
        if (!current.aiAccessEnabled) {
            _uiState.update {
                it.copy(
                    snackbarMessage = "AI Access is OFF in Pro Settings — Enable AI Access to use AI Auto-EQ"
                )
            }
            return
        }

        val nextEnabled = !current.aiAutoEqEnabled
        com.example.audio.StudioEqPipeline.setAiAccessEnabled(current.aiAccessEnabled)
        StudioAudioRuntime.aiAutoEqActive = nextEnabled

        if (nextEnabled) {
            preAiSnapshot = current.profile
            songIqEngine.resetShiftHistory()
            _uiState.update {
                it.copy(
                    aiAutoEqEnabled = true,
                    smartAutoActive = it.aiPresetsEnabled,
                    userOverrodePresets = false,
                    userLockedBands10 = emptySet(),
                    userLockedBands15 = emptySet(),
                    userLockedPreamp = false
                )
            }
            generateSongIqEq(silentSnackbar = false)
        } else {
            cancelAiGeneration()
            aiGenerationJob = null

            val snap = preAiSnapshot
            preAiSnapshot = null
            _uiState.update { state ->
                val restored = if (snap != null) {
                    snap.copy(
                        spatializerEnabled = if (state.userOverrodeSpatial) state.profile.spatializerEnabled else snap.spatializerEnabled,
                        spatialWidth = if (state.userOverrodeSpatial) state.profile.spatialWidth else snap.spatialWidth,
                        spatialDepth = if (state.userOverrodeSpatial) state.profile.spatialDepth else snap.spatialDepth,
                        spatialRoomSize = if (state.userOverrodeSpatial) state.profile.spatialRoomSize else snap.spatialRoomSize,
                        spatialMode = if (state.userOverrodeSpatial) state.profile.spatialMode else snap.spatialMode,
                        customRoute = if (state.userOverrodeFlowMap || !state.flowAiMode) state.profile.customRoute else snap.customRoute,
                        speakerPositions = if (state.userOverrodeFlowMap || !state.flowAiMode) state.profile.speakerPositions else snap.speakerPositions,
                        speakerNodeGains = if (state.userOverrodeFlowMap || !state.flowAiMode) state.profile.speakerNodeGains else snap.speakerNodeGains,
                        lrBalance = state.profile.lrBalance,
                        masterDsp = if (state.userOverrodeMasterDsp) state.profile.masterDsp else snap.masterDsp,
                        betaDsp = if (state.userOverrodeBetaDsp) state.profile.betaDsp else snap.betaDsp
                    )
                } else {
                    state.profile
                }
                deviceMemory[state.activeTarget] = restored
                state.copy(
                    aiAutoEqEnabled = false,
                    smartAutoActive = false,
                    profile = restored,
                    aiStatusText = "Smart Audio Tracking Paused — Manual Curve Active",
                    snackbarMessage = "AI Auto-EQ OFF — Manual curve active"
                )
            }
            pushProfileToHardware()
            persistDeviceMemoryAsync()
        }
        persistSettingsAsync()
    }

    fun toggleAutoTune() {
        if (!_uiState.value.aiAccessEnabled) {
            _uiState.update {
                it.copy(snackbarMessage = "AI Access is OFF in Pro Settings")
            }
            return
        }
        _uiState.update { it.copy(autoTuneEnabled = !it.autoTuneEnabled) }
        persistSettingsAsync()
    }

    fun generateSongIqEq(
        silentSnackbar: Boolean = false,
        forceSmartAuto: Boolean = false,
        debounceMs: Long = 0L
    ) {
        val state = _uiState.value
        if (!state.aiAccessEnabled) {
            if (!silentSnackbar) {
                _uiState.update {
                    it.copy(
                        snackbarMessage = "AI Access is OFF in Pro Settings — Enable AI Access for AI tuning"
                    )
                }
            }
            return
        }

        val genToken = cancelAiGeneration()
        val expectAiOn = state.aiAutoEqEnabled
        aiGenerationJob = viewModelScope.launch(Dispatchers.Default) {
            if (debounceMs > 0L) {
                delay(debounceMs)
                if (!isActive || aiGenerationSeq.get() != genToken) return@launch
            }
            val liveState = _uiState.value
            if (!liveState.aiAccessEnabled) return@launch
            if (expectAiOn && !liveState.aiAutoEqEnabled) return@launch
            val runtimeTrack = StudioAudioRuntime.currentTrack.value
            val effectiveTrack = if (runtimeTrack != liveState.currentTrack) {
                _uiState.update { it.copy(currentTrack = runtimeTrack) }
                runtimeTrack
            } else {
                liveState.currentTrack
            }
            val target = effectiveTarget(liveState)
            val allowFlowAi = liveState.aiAccessEnabled && liveState.aiFlowMapEnabled && liveState.flowAiMode && !liveState.userOverrodeFlowMap
            val result = songIqEngine.synthesizeForTrack(
                track = effectiveTrack,
                effectiveTarget = target,
                currentProfile = liveState.profile,
                fft7 = currentLiveFftOrDefault(effectiveTrack),
                sensitivity = liveState.midShiftSensitivity,
                userOverrodeMaster = liveState.userOverrodeMasterDsp,
                userOverrodeBeta = liveState.userOverrodeBetaDsp,
                userOverrodeSpatial = liveState.userOverrodeSpatial,
                userOverrodeStereo = liveState.userOverrodeStereoLayout,
                userOverrodePresets = liveState.userOverrodePresets,
                userOverrodeIndustryRack = liveState.userOverrodeIndustryRack,
                userOverrodeMsImager = liveState.userOverrodeMsImager,
                userOverrodeSubExciter = liveState.userOverrodeSubExciter,
                userOverrodeMultibandGlue = liveState.userOverrodeMultibandGlue,
                userOverrodeTruePeakLimiter = liveState.userOverrodeTruePeakLimiter,
                userOverrodeLrBalance = liveState.userOverrodeLrBalance,
                userOverrodeFlowMap = liveState.userOverrodeFlowMap,
                lockedFlowNodes = liveState.lockedFlowNodes,
                aiAllowsPresets = liveState.aiAccessEnabled && liveState.aiPresetsEnabled,
                aiAllowsMaster = liveState.aiAccessEnabled && liveState.aiMasterDspEnabled,
                aiAllowsIndustryRack = liveState.aiAccessEnabled && liveState.aiIndustryRackEnabled,
                aiAllowsMsImager = liveState.aiAccessEnabled && liveState.aiMsImagerEnabled,
                aiAllowsSubExciter = liveState.aiAccessEnabled && liveState.aiSubExciterEnabled,
                aiAllowsMultibandGlue = liveState.aiAccessEnabled && liveState.aiMultibandGlueEnabled,
                aiAllowsTruePeakLimiter = liveState.aiAccessEnabled && liveState.aiTruePeakLimiterEnabled,
                aiAllowsLrBalance = liveState.aiAccessEnabled && liveState.aiLrBalanceEnabled,
                aiAllowsBeta = liveState.aiAccessEnabled && liveState.aiBetaDspEnabled,
                aiAllowsSpatial = liveState.aiAccessEnabled && liveState.aiSpatial3dEnabled,
                aiAllowsFlowMap = allowFlowAi,
                aiAllowsPeq = liveState.aiAccessEnabled && liveState.aiPeqEnabled,
                aiAllowsSoundSeparation = liveState.aiAccessEnabled && liveState.aiSoundSeparationEnabled,
                aiAllowsSoundSeparationStrength = liveState.aiAccessEnabled && liveState.aiSoundSeparationStrengthEnabled,
                userOverrodeSoundSeparationStrength = liveState.userOverrodeSoundSeparationStrength,
                lockedPeqBands = liveState.userLockedPeqBands,
                userPresets = liveState.userPresets,
                hiddenBuiltInPresetIds = liveState.hiddenBuiltInPresetIds,
                userPinnedBassBoost = liveState.userPinnedBassBoost,
                userPinnedVocalClarity = liveState.userPinnedVocalClarity,
                userPinnedTrebleAir = liveState.userPinnedTrebleAir,
                userPinnedSpeakerProtection = liveState.userPinnedSpeakerProtection,
                dolbySynergyActive = liveState.isDolbySynergyActive,
                outputKind = liveState.liveOutputKind,
                deviceCategory100M = liveState.matched100MCategory,
                learnedTasteResidual = activeTasteResidual(liveState),
                aiAccessEnabled = liveState.aiAccessEnabled
            )
            if (!isActive || aiGenerationSeq.get() != genToken) return@launch
            val postState = _uiState.value
            if (!postState.aiAccessEnabled) return@launch
            if (expectAiOn && !postState.aiAutoEqEnabled) return@launch
            applyAdaptationInternal(
                result = result,
                showToast = !silentSnackbar,
                keepSmartAuto = postState.smartAutoActive,
                choreoNowMs = System.currentTimeMillis(),
                expectedGenToken = genToken
            )
            if (!isActive || aiGenerationSeq.get() != genToken || !_uiState.value.aiAccessEnabled) return@launch
            val cacheKey = "${target.id}::${effectiveTrack.displayTitle.ifBlank { "live_stream" }}"
            storage.putCachedSongProfile(
                cacheKey,
                StudioStorageRepository.CachedSongProfile(
                    bands = result.bands,
                    preampDb = result.preampDb,
                    masterDsp = result.masterDsp,
                    betaDsp = result.betaDsp,
                    dspSource = result.dspSource,
                    label = result.profileLabel,
                    matchedPresetTitle = result.matchedPresetTitle,
                    stereoLayoutName = result.stereoLayoutName,
                    stereoVocalCenterFocus = result.stereoVocalCenterFocus,
                    spatialMode = result.spatialMode,
                    spatialWidth = result.spatialWidth,
                    spatialDepth = result.spatialDepth,
                    spatialRoomSize = result.spatialRoomSize,
                    msImagerWidth = result.msImagerWidth,
                    spatialDeHarshAmount = result.spatialDeHarshAmount,
                    subExciterEnabled = result.subExciterEnabled,
                    subExciterAmount = result.subExciterAmt,
                    multibandGlueEnabled = result.multibandGlueEnabled,
                    multibandGlueAmount = result.multibandGlueAmt,
                    transientPunchAmount = result.transientPunchAmt,
                    truePeakLimiterEnabled = result.truePeakLimiterEnabled,
                    limiterCeilingDb = result.limiterCeilingDb,
                    lrBalance = result.lrBalance,
                    bassBoost = result.bassBoost,
                    vocalClarity = result.vocalClarity,
                    trebleAir = result.trebleAir,
                    speakerProtection = result.speakerProtection,
                    customRoute = result.customRoute,
                    speakerPositions = result.speakerPositions,
                    speakerNodeGains = result.speakerNodeGains,
                    speakerNodePercentages = result.speakerNodePercentages,
                    microHaasDelayMs = result.microHaasDelayMs,
                    phoneManifold5MPresetId = result.phoneManifold5MPresetId,
                    recommendedOrbitSpeed = result.masterChoreography.recommendedSpeed,
                    recommendedOrbitRadius = result.masterChoreography.recommendedRadius,
                    peqBands = result.peqBands,
                    soundSeparationMode = result.recommendedSeparationMode,
                    soundSeparationStrength = result.recommendedSeparationStrength
                )
            )
        }
    }

    /**
     * Active Smart Auto action: computes and applies real EQ, clamped preamp, 5M Phone-360 / 1M Stereo,
     * 360° Spatial (`Binaural HRTF` / `Speaker XTC Wide` / `Hybrid HRTF+XTC`), Industry Rack,
     * `[M/S] Imager`, L/R micro-balance, dynamic `[FLOW]` routing + `%`, and matching Industry/User Preset.
     */
    fun applySmartAuto() {
        val state = _uiState.value
        if (!state.aiAccessEnabled) {
            _uiState.update {
                it.copy(snackbarMessage = "AI Access is OFF in Pro Settings — Enable AI Access for Smart Auto")
            }
            return
        }
        cancelAiGeneration()
        preAiSnapshot = null
        com.example.audio.StudioEqPipeline.setAiAccessEnabled(true)
        StudioAudioRuntime.aiAutoEqActive = true
        lastProcessedTrackKey = state.currentTrack.displayTitle

        val target = effectiveTarget(state)
        val allowFlowAi = state.aiAccessEnabled && state.aiFlowMapEnabled && state.flowAiMode && !state.userOverrodeFlowMap
        val liveFft = currentLiveFftOrDefault(state.currentTrack)
        val localResult = songIqEngine.synthesizeForTrack(
            track = state.currentTrack,
            effectiveTarget = target,
            currentProfile = state.profile,
            fft7 = liveFft,
            sensitivity = state.midShiftSensitivity,
            userOverrodeMaster = state.userOverrodeMasterDsp,
            userOverrodeBeta = state.userOverrodeBetaDsp,
            userOverrodeSpatial = state.userOverrodeSpatial,
            userOverrodeStereo = state.userOverrodeStereoLayout,
            userOverrodePresets = false,
            userOverrodeIndustryRack = state.userOverrodeIndustryRack,
            userOverrodeMsImager = state.userOverrodeMsImager,
            userOverrodeSubExciter = state.userOverrodeSubExciter,
            userOverrodeMultibandGlue = state.userOverrodeMultibandGlue,
            userOverrodeTruePeakLimiter = state.userOverrodeTruePeakLimiter,
            userOverrodeLrBalance = state.userOverrodeLrBalance,
            userOverrodeFlowMap = state.userOverrodeFlowMap,
            lockedFlowNodes = state.lockedFlowNodes,
            aiAllowsPresets = state.aiAccessEnabled && state.aiPresetsEnabled,
            aiAllowsMaster = state.aiAccessEnabled && state.aiMasterDspEnabled,
            aiAllowsIndustryRack = state.aiAccessEnabled && state.aiIndustryRackEnabled,
            aiAllowsMsImager = state.aiAccessEnabled && state.aiMsImagerEnabled,
            aiAllowsSubExciter = state.aiAccessEnabled && state.aiSubExciterEnabled,
            aiAllowsMultibandGlue = state.aiAccessEnabled && state.aiMultibandGlueEnabled,
            aiAllowsTruePeakLimiter = state.aiAccessEnabled && state.aiTruePeakLimiterEnabled,
            aiAllowsLrBalance = state.aiAccessEnabled && state.aiLrBalanceEnabled,
            aiAllowsBeta = state.aiAccessEnabled && state.aiBetaDspEnabled,
            aiAllowsSpatial = state.aiAccessEnabled && state.aiSpatial3dEnabled,
            aiAllowsFlowMap = allowFlowAi,
            aiAllowsPeq = state.aiAccessEnabled && state.aiPeqEnabled,
            aiAllowsSoundSeparation = state.aiAccessEnabled && state.aiSoundSeparationEnabled,
            aiAllowsSoundSeparationStrength = state.aiAccessEnabled && state.aiSoundSeparationStrengthEnabled,
            userOverrodeSoundSeparationStrength = state.userOverrodeSoundSeparationStrength,
            lockedPeqBands = state.userLockedPeqBands,
            userPresets = state.userPresets,
            hiddenBuiltInPresetIds = state.hiddenBuiltInPresetIds,
            userPinnedBassBoost = state.userPinnedBassBoost,
            userPinnedVocalClarity = state.userPinnedVocalClarity,
            userPinnedTrebleAir = state.userPinnedTrebleAir,
            userPinnedSpeakerProtection = state.userPinnedSpeakerProtection,
            dolbySynergyActive = state.isDolbySynergyActive,
            outputKind = state.liveOutputKind,
            deviceCategory100M = state.matched100MCategory,
            learnedTasteResidual = activeTasteResidual(state),
            aiAccessEnabled = state.aiAccessEnabled
        )
        _uiState.update {
            it.copy(
                aiAutoEqEnabled = true,
                smartAutoActive = true,
                userOverrodePresets = false,
                userLockedBands10 = emptySet(),
                userLockedBands15 = emptySet(),
                userLockedPreamp = false
            )
        }
        lastSmartAutoRescoreMs = System.currentTimeMillis()
        val activePresetLabel = localResult.matchedPresetTitle ?: "Master: Studio Glue"
        applyAdaptationSafely(
            result = localResult.copy(
                matchedPresetTitle = localResult.matchedPresetTitle,
                profileLabel = "Smart Auto: $activePresetLabel (${target.shortLabel})",
                statusMessage = "Smart Auto -> $activePresetLabel • ${localResult.masterDsp.label} • ${localResult.spatialMode.label}"
            ),
            showToast = true,
            keepSmartAuto = true
        )
    }

    private fun onTrackMetadataUpdated(track: MediaTrackInfo) {
        val pkg = track.packageName.trim()
        if (pkg.isNotEmpty() && !_uiState.value.observedMediaPackages.contains(pkg)) {
            _uiState.update { s ->
                s.copy(observedMediaPackages = (listOf(pkg) + s.observedMediaPackages).distinct().take(16))
            }
        }

        val stateBefore = _uiState.value
        val isBtActive = StudioAudioRuntime.isBluetoothOutputActive() ||
            StudioAudioRuntime.isBluetoothOutputKind(stateBefore.liveOutputKind) ||
            effectiveTarget(stateBefore) == AudioTarget.BLUETOOTH
        val isVideoApp = StudioAudioRuntime.isLowLatencyVideoAppPackage(pkg)

        // During Bluetooth video/Reels playback, refresh motion runtime (pausing rapid [FLOW] 360 orbit modulation)
        // and refresh Dolby state without auto-enabling stacking, while keeping Per-App Auto Profiles active.
        if (isBtActive && isVideoApp) {
            pushMaster360Runtime(stateBefore)
            StudioAudioRuntime.refreshDolbyAtmosState(getApplication())
        }

        if (applyPerAppProfileIfMatched(track)) {
            val titleKey = track.displayTitle
            if (titleKey.isNotBlank()) lastProcessedTrackKey = titleKey
            return
        }

        val titleKey = track.displayTitle
        if (titleKey.isBlank() || titleKey == lastProcessedTrackKey) return

        // On Bluetooth output during video/Reels apps (YouTube, Instagram, TikTok, Netflix, etc.),
        // debounce rapid MediaSession track/Reel switches by 350 ms before running SongIqEngine / preset switches.
        if (isBtActive && isVideoApp) {
            cancelBtVideoTrackDebounce()
            val genToken = cancelAiGeneration()
            btVideoTrackDebounceJob = viewModelScope.launch(Dispatchers.Default) {
                delay(StudioAudioRuntime.BLUETOOTH_VIDEO_SWITCH_DEBOUNCE_MS)
                if (!isActive || aiGenerationSeq.get() != genToken || !_uiState.value.aiAccessEnabled) return@launch
                btVideoTrackDebounceExecutedCount++
                processTrackChangeForSongIq(track = track, titleKey = titleKey, debouncedToken = genToken)
            }
            return
        }

        cancelBtVideoTrackDebounce()
        processTrackChangeForSongIq(track = track, titleKey = titleKey, debouncedToken = null)
    }

    private fun processTrackChangeForSongIq(
        track: MediaTrackInfo,
        titleKey: String,
        debouncedToken: Long?
    ) {
        if (titleKey == lastProcessedTrackKey) return
        lastProcessedTrackKey = titleKey
        // Immediately reset genre hysteresis, shift history, instrument EMA locks, and critic window
        // on song change so stale positions/context from the previous song never bleed into the new track.
        allGenreManifold100M.resetGenreHysteresis(titleKey)
        songIqEngine.resetShiftHistory()
        StudioAudioRuntime.instrumentDecoder.reset()
        acousticCritic.resetWindow()

        // Resume AI auto-switching on new song if the user manually overrode a preset on the previous song
        val newSongKey = com.example.audio.StudioEqPipeline.buildTrackKey(track)
        val prevOverrideKey = manualPresetOverrideSongKey
        if (prevOverrideKey != null && newSongKey.isNotBlank() && prevOverrideKey != newSongKey) {
            manualPresetOverrideSongKey = null
            com.example.audio.StudioEqPipeline.clearManualPresetOverride()
            _uiState.update { s ->
                s.copy(
                    userOverrodePresets = false,
                    smartAutoActive = s.aiAccessEnabled && s.aiPresetsEnabled
                )
            }
        }

        val state = _uiState.value
        if (!state.aiAccessEnabled) return
        if (!state.autoTuneEnabled && !state.aiAutoEqEnabled) return

        val target = effectiveTarget(state)
        val liveFftFor236 = currentLiveFftOrDefault(track)
        val telemetry236 = com.example.dsp.SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
            fft7 = liveFftFor236,
            spectralCentroidHz = StudioAudioRuntime.lastSpectralCentroidHz,
            dynamicRangeDb = StudioAudioRuntime.lastDynamicRangeDb
        )
        val decision236 = com.example.audio.StudioEqPipeline.onTrackChangedEvaluate236Presets(
            track = track,
            telemetry = telemetry236,
            effectiveTarget = target,
            outputKind = state.liveOutputKind,
            hiddenPresetIds = state.hiddenBuiltInPresetIds
        )
        _uiState.update { s ->
            s.copy(
                aiMatchReason = decision236.reason,
                aiMatchConfidence = decision236.confidence,
                aiEvaluatedPresetCount = decision236.evaluatedCount
            )
        }

        val cacheKey = "${target.id}::$titleKey"
        val genToken = debouncedToken ?: cancelAiGeneration()
        aiGenerationJob = viewModelScope.launch(Dispatchers.Default) {
            val cached = storage.getCachedSongProfile(cacheKey)
            if (!isActive || aiGenerationSeq.get() != genToken) return@launch
            val flavor = songIqEngine.classifyTrackFlavor(titleKey)
            val liveSubBassSnapshot = synchronized(liveFftLock) {
                if (hasPrevLiveFft) prevLiveFft7.copyOf() else null
            }
            val isStaleVocalCache = cached != null &&
                (cached.matchedPresetTitle == "Master: Vocal Clarity" ||
                    cached.matchedPresetTitle == "Crystal Speech" ||
                    cached.masterDsp == MasterDspMode.VOCAL_CLARITY) &&
                (flavor != "Crystal Acoustic" ||
                    (liveSubBassSnapshot != null && ((liveSubBassSnapshot[0] + liveSubBassSnapshot[1]) * 0.5f >= 1.02f || liveSubBassSnapshot[0] >= 1.15f)))
            if (cached != null && !isStaleVocalCache) {
                if (!isActive || aiGenerationSeq.get() != genToken) return@launch
                if (!_uiState.value.aiAccessEnabled) return@launch
                var committedCacheHit = false
                _uiState.update { s ->
                    if (!s.aiAccessEnabled || aiGenerationSeq.get() != genToken) return@update s
                    val p = s.profile
                    val canMaster = s.aiAccessEnabled && s.aiMasterDspEnabled && !s.userOverrodeMasterDsp
                    val canBeta = s.aiAccessEnabled && s.aiBetaDspEnabled && !s.userOverrodeBetaDsp
                    val canIndustryRackSection = s.aiAccessEnabled && s.aiIndustryRackEnabled
                    val canMsImager = canIndustryRackSection && s.aiMsImagerEnabled && !s.userOverrodeMsImager
                    val canSubExciter = canIndustryRackSection && s.aiSubExciterEnabled && !s.userOverrodeSubExciter
                    val canMultibandGlue = canIndustryRackSection && s.aiMultibandGlueEnabled && !s.userOverrodeMultibandGlue
                    val canTruePeakLimiter = canIndustryRackSection && s.aiTruePeakLimiterEnabled && !s.userOverrodeTruePeakLimiter
                    val canLrBalance = s.aiAccessEnabled && s.aiLrBalanceEnabled && !s.userOverrodeLrBalance
                    val canSpatial = s.aiAccessEnabled && s.aiSpatial3dEnabled && !s.userOverrodeSpatial
                    val canStereo = s.aiAccessEnabled && s.aiSpatial3dEnabled && !s.userOverrodeStereoLayout
                    val canFlow = s.aiAccessEnabled && s.aiFlowMapEnabled && s.flowAiMode && !s.userOverrodeFlowMap
                    val canPresets = s.aiAccessEnabled && s.aiPresetsEnabled && !s.userOverrodePresets
                    val canTenBand = s.aiAccessEnabled && s.aiTenBandEnabled
                    val canFifteenBand = s.aiAccessEnabled && s.aiFifteenBandEnabled
                    val canPeq = s.aiAccessEnabled && s.aiPeqEnabled
                    val canEnhancers = s.aiAccessEnabled && s.aiEnhancersEnabled
                    val canSoundSeparation = s.aiAccessEnabled && s.aiSoundSeparationEnabled && !s.userOverrodeSoundSeparationMode
                    val canSoundSeparationStrength = s.aiAccessEnabled && s.aiSoundSeparationEnabled && s.aiSoundSeparationStrengthEnabled && !s.userOverrodeSoundSeparationStrength
                    val canAiSpeed = s.aiAccessEnabled && s.aiOrbitSpeedEnabled && !s.userOverrodeOrbitSpeed
                    val canAiRadius = s.aiAccessEnabled && s.aiOrbitRadiusEnabled && !s.userOverrodeOrbitRadius

                    val freshFlow = if (canFlow) {
                        val flavor = songIqEngine.classifyTrackFlavor(titleKey)
                        val fft = synchronized(liveFftLock) {
                            if (hasPrevLiveFft) prevLiveFft7.copyOf() else floatArrayOf(1.0f, 1.0f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f)
                        }
                        songIqEngine.evaluateFlowSpeakerLayout(
                            fft7 = fft,
                            trackFlavor = flavor,
                            effectiveTarget = target,
                            spatialWidth = if (canSpatial) cached.spatialWidth else p.spatialWidth,
                            spatialDepth = if (canSpatial) cached.spatialDepth else p.spatialDepth,
                            vocalFocus = if (canMsImager && canStereo) cached.stereoVocalCenterFocus else p.stereoVocalCenterFocus,
                            currentProfile = p,
                            isMidShift = false,
                            sensitivity = s.midShiftSensitivity,
                            lockedNodes = s.lockedFlowNodes,
                            trackTitle = titleKey
                        )
                    } else null
                    val lockEqFromPreset = s.userOverrodePresets
                    val cachedPeqSource = cached.peqBands?.takeIf { it.isNotEmpty() }
                        ?: EqBandHelper.defaultPeqBandsFrom(cached.bands)
                    val cachedPeq = if (lockEqFromPreset) {
                        p.peqBands
                    } else if (canPeq) {
                        EqBandHelper.mergeAiPeqWithLocks(
                            currentPeq = p.peqBands,
                            aiPeq = cachedPeqSource,
                            lockedIndices = s.userLockedPeqBands,
                            dolbySynergyActive = s.isDolbySynergyActive
                        )
                    } else {
                        p.peqBands
                    }
                    val rawCached10 = when {
                        lockEqFromPreset || !canTenBand -> p.bands
                        p.eqMode == EqMode.PARAMETRIC && (!canPeq || s.userLockedPeqBands.isNotEmpty()) ->
                            EqBandHelper.peqToBands10(cachedPeq)
                        else -> cached.bands
                    }
                    val cachedBands10 = if (!lockEqFromPreset && canTenBand && s.userLockedBands10.isNotEmpty()) {
                        List(10) { idx ->
                            if (idx in s.userLockedBands10) p.bands.getOrElse(idx) { 0f }
                            else rawCached10.getOrElse(idx) { 0f }
                        }
                    } else {
                        rawCached10
                    }
                    val rawCached15 = when {
                        lockEqFromPreset || !canFifteenBand -> p.bands15
                        p.eqMode == EqMode.PARAMETRIC && (!canPeq || s.userLockedPeqBands.isNotEmpty()) ->
                            EqBandHelper.peqToBands15(cachedPeq)
                        else -> EqBandHelper.resample10To15(cached.bands)
                    }
                    val cachedBands15 = if (!lockEqFromPreset && canFifteenBand && s.userLockedBands15.isNotEmpty()) {
                        val cur15 = if (p.bands15.size == 15) p.bands15 else EqBandHelper.resample10To15(p.bands)
                        List(15) { idx ->
                            if (idx in s.userLockedBands15) cur15.getOrElse(idx) { 0f }
                            else rawCached15.getOrElse(idx) { 0f }
                        }
                    } else {
                        rawCached15
                    }
                    val (cachedGenreFamily, _, _) = allGenreManifold100M.classifyGenre(
                        title = track.title,
                        artist = track.artist,
                        album = "${track.genre} ${track.album}".trim(),
                        packageName = track.packageName
                    )
                    val cachedSepAuto = cached.soundSeparationMode ?: cachedGenreFamily.recommendedSeparationMode
                    val rawCachedSepStrength = (cached.soundSeparationStrength ?: when (cachedGenreFamily) {
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.PODCAST_GAMING_SPEECH -> 0.72f
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ,
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL,
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.JAZZ_SOUL,
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.LOFI_AMBIENT -> 0.95f
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.ELECTRONIC_EDM,
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.ROCK_METAL_LIVE,
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.POP_BOLLYWOOD_DESI,
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.PUNJABI_BHANGRA,
                        com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily.GAMING_CINEMA_PODCAST -> 1.18f
                        else -> 1.12f
                    }).let { base ->
                        var v = base
                        if (target == AudioTarget.PHONE_SPEAKER) v = v.coerceAtMost(1.15f)
                        if (s.isDolbySynergyActive) v = v.coerceAtMost(0.90f)
                        ((v.coerceIn(0.65f, 1.30f) * 100f).roundToInt() / 100f)
                    }
                    val rawMerged = p.copy(
                        profileName = if (canPresets || !s.userOverrodePresets) cached.label else p.profileName,
                        bands = cachedBands10,
                        bands15 = cachedBands15,
                        peqBands = cachedPeq,
                        preampDb = if (lockEqFromPreset || s.userLockedPreamp || !canEnhancers) p.preampDb else cached.preampDb.coerceIn(-2.0f, 0.0f),
                        masterDsp = if (canMaster) cached.masterDsp else p.masterDsp,
                        betaDsp = if (canBeta) cached.betaDsp else p.betaDsp,
                        stereoLayoutName = if (canStereo) cached.stereoLayoutName else p.stereoLayoutName,
                        stereoVocalCenterFocus = if (canMsImager && canStereo) cached.stereoVocalCenterFocus else p.stereoVocalCenterFocus,
                        msImagerWidth = if (canMsImager) cached.msImagerWidth else p.msImagerWidth,
                        subExciterEnabled = if (canSubExciter) cached.subExciterEnabled else p.subExciterEnabled,
                        subExciterAmount = if (canSubExciter) cached.subExciterAmount else p.subExciterAmount,
                        multibandGlueEnabled = if (canMultibandGlue) cached.multibandGlueEnabled else p.multibandGlueEnabled,
                        multibandGlueAmount = if (canMultibandGlue) cached.multibandGlueAmount else p.multibandGlueAmount,
                        transientPunchAmount = if (canMultibandGlue) cached.transientPunchAmount else p.transientPunchAmount,
                        truePeakLimiterEnabled = if (canTruePeakLimiter) cached.truePeakLimiterEnabled else p.truePeakLimiterEnabled,
                        limiterCeilingDb = if (canTruePeakLimiter) cached.limiterCeilingDb else p.limiterCeilingDb,
                        lrBalance = if (canLrBalance) cached.lrBalance.coerceIn(-0.06f, 0.06f) else p.lrBalance,
                        spatialMode = if (target == AudioTarget.PHONE_SPEAKER) {
                            com.example.dsp.PhoneSpeakerManifold5M.resolvePhoneSpatialMode(
                                currentMode = if (canSpatial) cached.spatialMode else p.spatialMode,
                                aiAccessEnabled = s.aiAccessEnabled,
                                userOverrodeSpatial = s.userOverrodeSpatial
                            )
                        } else if (canSpatial) {
                            cached.spatialMode
                        } else {
                            p.spatialMode
                        },
                        spatialWidth = if (canSpatial) cached.spatialWidth else p.spatialWidth,
                        spatialDepth = if (canSpatial) cached.spatialDepth else p.spatialDepth,
                        spatialRoomSize = if (canSpatial) cached.spatialRoomSize else p.spatialRoomSize,
                        spatialDeHarshAmount = if (canSpatial) cached.spatialDeHarshAmount else p.spatialDeHarshAmount,
                        bassBoost = if (s.userPinnedBassBoost) true else if (canEnhancers) (cached.bassBoost ?: p.bassBoost) else p.bassBoost,
                        vocalClarity = if (s.userPinnedVocalClarity) true else if (canEnhancers) (cached.vocalClarity ?: p.vocalClarity) else p.vocalClarity,
                        trebleAir = if (s.userPinnedTrebleAir) true else if (canEnhancers) (cached.trebleAir ?: p.trebleAir) else p.trebleAir,
                        speakerProtection = if (s.userPinnedSpeakerProtection) true else if (canEnhancers) (cached.speakerProtection ?: p.speakerProtection) else p.speakerProtection,
                        customRoute = freshFlow?.customRoute ?: p.customRoute,
                        speakerPositions = freshFlow?.speakerPositions ?: p.speakerPositions,
                        speakerNodeGains = freshFlow?.speakerNodeGains ?: p.speakerNodeGains,
                        speakerNodePercentages = freshFlow?.speakerNodePercentages ?: p.speakerNodePercentages,
                        soundSeparationStrength = if (canSoundSeparationStrength) rawCachedSepStrength else p.soundSeparationStrength,
                        resolvedAutoSeparationMode = if (canSoundSeparation) cachedSepAuto else p.resolvedAutoSeparationMode,
                        microHaasDelayMs = if (canSpatial) cached.microHaasDelayMs else p.microHaasDelayMs,
                        phoneManifold5MPresetId = cached.phoneManifold5MPresetId
                    )
                    val merged = if (s.isDolbySynergyActive) {
                        StudioAudioRuntime.hardwareDsp.shapeProfileForDolbySynergy(
                            profile = rawMerged,
                            synergyActive = true
                        )
                    } else {
                        rawMerged
                    }
                    deviceMemory[s.activeTarget] = merged
                    val nextSpeed = if (canAiSpeed && s.master360OrbitEnabled && s.masterOrbitMode != MasterOrbitMode.STATIC_CENTER) {
                        val safeSpeed = if (cached.recommendedOrbitSpeed.isFinite()) cached.recommendedOrbitSpeed else s.masterOrbitSpeed
                        ((safeSpeed.coerceIn(0.15f, 1.50f)) * 100f).roundToInt() / 100f
                    } else {
                        s.masterOrbitSpeed
                    }
                    val nextRadius = if (canAiRadius && s.master360OrbitEnabled && s.masterOrbitMode != MasterOrbitMode.STATIC_CENTER) {
                        val safeRadius = if (cached.recommendedOrbitRadius.isFinite()) cached.recommendedOrbitRadius else s.masterOrbitRadius
                        ((safeRadius.coerceIn(0.08f, 0.34f)) * 100f).roundToInt() / 100f
                    } else {
                        s.masterOrbitRadius
                    }
                    committedCacheHit = true
                    s.copy(
                        profile = merged,
                        soundSeparationStrength = merged.soundSeparationStrength,
                        effectiveSoundSeparationMode = merged.effectiveSoundSeparationMode,
                        activeMusicGenreLabel = cachedGenreFamily.displayName,
                        autoRouteMode = recomputeAutoRouteMode(s),
                        dspSource = cached.dspSource,
                        masterOrbitSpeed = nextSpeed,
                        masterOrbitRadius = nextRadius,
                        phoneManifold5MActive = target == AudioTarget.PHONE_SPEAKER,
                        activeMatchedPresetTitle = if (canPresets) cached.matchedPresetTitle ?: s.activeMatchedPresetTitle else s.activeMatchedPresetTitle,
                        aiStatusText = "Song IQ Cache Hit [${cached.dspSource.label}] • ${cached.label}"
                    )
                }
                if (!committedCacheHit) return@launch
                pushMaster360Runtime()
                evaluateCurrentTrackChoreography()
                pushProfileToHardware()
                persistDeviceMemoryAsync()
            } else {
                if (!isActive || aiGenerationSeq.get() != genToken || !_uiState.value.aiAccessEnabled) return@launch
                generateSongIqEq(silentSnackbar = true)
            }
        }
    }

    private fun dispatchLiveSpectrumFrame(fft7: FloatArray) {
        val count = minOf(fft7.size, 7)
        if (Looper.myLooper() == Looper.getMainLooper()) {
            for (i in 0 until count) mainSpectrumScratch[i] = fft7[i]
            for (i in count until 7) mainSpectrumScratch[i] = 0f
            handleLiveSpectrumFrame(mainSpectrumScratch)
            return
        }
        synchronized(spectrumHandoffLock) {
            for (i in 0 until count) spectrumHandoffBuf[i] = fft7[i]
            for (i in count until 7) spectrumHandoffBuf[i] = 0f
            hasPendingSpectrumFrame.set(true)
        }
        if (spectrumDrainScheduled.compareAndSet(false, true)) {
            viewModelScope.launch(liveSpectrumDispatcher) {
                do {
                    try {
                        while (true) {
                            val gotFrame = synchronized(spectrumHandoffLock) {
                                if (!hasPendingSpectrumFrame.getAndSet(false)) {
                                    false
                                } else {
                                    System.arraycopy(spectrumHandoffBuf, 0, spectrumDrainBuf, 0, 7)
                                    true
                                }
                            }
                            if (!gotFrame) break
                            handleLiveSpectrumFrame(spectrumDrainBuf)
                        }
                    } finally {
                        spectrumDrainScheduled.set(false)
                    }
                } while (hasPendingSpectrumFrame.get() && spectrumDrainScheduled.compareAndSet(false, true))
            }
        }
    }

    internal fun handleLiveSpectrumFrame(
        fft7: FloatArray,
        nowMs: Long = System.currentTimeMillis()
    ) = synchronized(liveFftLock) {
        var sum = 0f
        for (i in 0 until minOf(7, fft7.size)) {
            val v = fft7[i]
            if (v.isFinite()) sum += v.coerceIn(0f, 3f)
        }
        val frameMean = sum / 7f
        val state = _uiState.value
        val hasLiveAudioSignal = state.isAudioActive || state.currentTrack.isPlaying || frameMean > 0.12f
        if (!state.aiAccessEnabled || !state.isScreenInteractive || !hasLiveAudioSignal) {
            if (frameMean > 0.12f) {
                for (i in 0 until 7) {
                    val v = if (i < fft7.size && fft7[i].isFinite()) fft7[i].coerceIn(0f, 3f) else 0.5f
                    prevLiveFft7[i] = v
                }
                hasPrevLiveFft = true
            }
            return@synchronized
        }

        // Fast AI Teleport detection on sudden live bass drops, risers, or chorus hits
        // Note: InstrumentPositionDecoder is driven exclusively by high-res decodeRawFftZeroAlloc() in AudioTelemetryMonitor.
        if (hasPrevLiveFft &&
            !state.bypass &&
            state.master360OrbitEnabled &&
            state.masterOrbitMode == MasterOrbitMode.AI_SMART &&
            state.aiFlowMapEnabled &&
            !state.userOverrodeFlowMap &&
            !StudioAudioRuntime.isBluetoothVideoPlaybackActive() &&
            !StudioAudioRuntime.shouldUseZeroJitterVideoSyncMode() &&
            (nowMs - lastLiveTeleportMs) >= Master360MotionEngine.TELEPORT_COOLDOWN_MS
        ) {
            val title = state.currentTrack.displayTitle.ifBlank { "Live Acoustic Stream" }
            val flavor = songIqEngine.classifyTrackFlavor(title)
            val anchor = state.profile.speakerPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.50f, 0.50f)
            val teleportDecision = Master360MotionEngine.evaluateLiveTransientTeleport(
                currentFft7 = fft7,
                previousFft7 = prevLiveFft7,
                trackTitle = title,
                trackFlavor = flavor,
                effectiveTarget = effectiveTarget(state),
                anchor = anchor,
                radius = state.masterOrbitRadius,
                teleportStep = liveTeleportStep,
                nowMs = nowMs,
                lastTeleportMs = lastLiveTeleportMs
            )
            if (teleportDecision != null) {
                lastLiveTeleportMs = nowMs
                liveTeleportStep++
                applyAiOrbitDecisionToUiAndRuntime(teleportDecision)
            }
        }
        for (i in 0 until 7) {
            val v = if (i < fft7.size && fft7[i].isFinite()) fft7[i].coerceIn(0f, 3f) else 0.5f
            prevLiveFft7[i] = v
        }
        hasPrevLiveFft = true

        if (!state.aiAutoEqEnabled && !state.autoTuneEnabled && !state.smartAutoActive) return@synchronized

        // Closed-loop Self-Improving AI Acoustic Critic: observes live audio quality and gently
        // self-refines per-device calibration (±0.12 dB/cycle, bounded ±1.5 dB, honors all locks & AI Access).
        if (!state.bypass && !state.userOverrodePresets) {
            val devKey = activeTasteDeviceKey(state)
            val selfProposal = acousticCritic.observeSpectrumFrame(
                fft7 = fft7,
                effectiveTarget = effectiveTarget(state),
                currentProfileBands10 = state.profile.bands,
                existingResidual = deviceTasteResiduals[devKey],
                lockedBands10 = state.userLockedBands10,
                nowMs = nowMs
            )
            if (selfProposal != null && _uiState.value.aiAccessEnabled) {
                val nextResidual = com.example.dsp.SelfImprovingAcousticCritic.foldSelfRefinement(
                    existing = deviceTasteResiduals[devKey],
                    proposal = selfProposal
                )
                putBoundedDeviceMap(deviceTasteResiduals, devKey, nextResidual)
                val tw = acousticCritic.currentTrainedWeights()
                StudioAudioRuntime.hardwareDsp.updateTrainedSeparationWeightsZeroAlloc(
                    vocal = tw.vocalWeight,
                    subBass = tw.subBassWeight,
                    bassDrum = tw.bassDrumWeight,
                    melody = tw.melodyWeight,
                    airPercussion = tw.airPercussionWeight
                )
                var appliedLiveRefinement = false
                _uiState.update { s ->
                    if (!s.aiAccessEnabled || s.bypass) return@update s
                    val canApplyLiveEq = s.aiAutoEqEnabled && !s.userOverrodePresets &&
                        (s.aiTenBandEnabled || s.aiFifteenBandEnabled || s.aiPeqEnabled)
                    val updatedProfile = if (canApplyLiveEq) {
                        val p = s.profile
                        val bandCap = if (s.isDolbySynergyActive) 3.5f else 8.5f
                        val candidate10 = List(10) { idx ->
                            val rawCur = p.bands.getOrElse(idx) { 0f }
                            val cur = if (rawCur.isFinite()) rawCur else 0f
                            if (idx in s.userLockedBands10) {
                                cur
                            } else {
                                val rawDelta = selfProposal.bandMicroDeltas10.getOrElse(idx) { 0f }
                                val delta = if (rawDelta.isFinite()) rawDelta else 0f
                                val nextVal = cur + delta
                                val safeNext = if (nextVal.isFinite()) nextVal.coerceIn(-bandCap, bandCap) else 0f
                                (safeNext * 100f).roundToInt() / 100f
                            }
                        }
                        val refined10 = if (s.aiTenBandEnabled) candidate10 else p.bands
                        val refined15 = if (s.aiFifteenBandEnabled) {
                            EqBandHelper.resample10To15(candidate10).mapIndexed { idx, v ->
                                if (idx in s.userLockedBands15) p.bands15.getOrElse(idx) { v } else v
                            }
                        } else {
                            p.bands15
                        }
                        val refinedPeq = if (p.peqBands.size == 10 && s.aiPeqEnabled) {
                            p.peqBands.mapIndexed { idx, band ->
                                if (idx in s.userLockedPeqBands) band else band.copy(gainDb = candidate10[idx])
                            }
                        } else {
                            p.peqBands
                        }
                        val canWidth = s.aiSpatial3dEnabled && !s.userOverrodeSpatial
                        val minW = if (s.isDolbySynergyActive) 0.88f else 0.85f
                        val maxW = when {
                            s.isDolbySynergyActive -> 1.08f
                            effectiveTarget(s) == AudioTarget.PHONE_SPEAKER -> 1.24f
                            else -> 1.48f
                        }
                        val refinedWidth = if (canWidth && selfProposal.spatialWidthMicroDelta.isFinite() && kotlin.math.abs(selfProposal.spatialWidthMicroDelta) >= 0.005f) {
                            val stepDelta = if (s.isDolbySynergyActive) {
                                selfProposal.spatialWidthMicroDelta * 0.45f
                            } else {
                                selfProposal.spatialWidthMicroDelta
                            }
                            val rawBaseW = if (s.isDolbySynergyActive && p.spatialWidth !in 0.88f..1.08f) {
                                com.example.dsp.HardwareDspController.remapDolbyWidth(p.spatialWidth)
                            } else {
                                p.spatialWidth
                            }
                            val baseW = if (rawBaseW.isFinite()) rawBaseW else 1.0f
                            val nextW = (baseW + stepDelta).let { if (it.isFinite()) it.coerceIn(minW, maxW) else 1.0f }
                            (nextW * 100f).roundToInt() / 100f
                        } else {
                            p.spatialWidth
                        }
                        appliedLiveRefinement = true
                        val nextP = p.copy(
                            bands = refined10,
                            bands15 = refined15,
                            peqBands = refinedPeq,
                            spatialWidth = refinedWidth
                        )
                        deviceMemory[s.activeTarget] = nextP
                        nextP
                    } else {
                        s.profile
                    }
                    s.copy(
                        profile = updatedProfile,
                        learnedTasteSampleCount = nextResidual.sampleCount,
                        learnedTasteDeviceLabel = s.liveDeviceName
                    )
                }
                if (appliedLiveRefinement) {
                    pushProfileToHardware()
                }
                persistTasteResidualsAsync()
            }
        }

        val allowFlowAi = state.aiFlowMapEnabled && state.flowAiMode && !state.userOverrodeFlowMap
        val canLiveSmartAuto = state.aiPresetsEnabled && !state.userOverrodePresets
        if (canLiveSmartAuto) {
            val liveTelemetry = com.example.dsp.SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
                fft7 = fft7,
                spectralCentroidHz = StudioAudioRuntime.lastSpectralCentroidHz,
                dynamicRangeDb = StudioAudioRuntime.lastDynamicRangeDb
            )
            val midDecision = com.example.audio.StudioEqPipeline.evaluateMidSongTelemetry236Presets(
                telemetry = liveTelemetry,
                track = state.currentTrack,
                effectiveTarget = effectiveTarget(state),
                outputKind = state.liveOutputKind,
                nowMs = nowMs,
                hiddenPresetIds = state.hiddenBuiltInPresetIds,
                estimatedBpm = state.estimatedBpm
            )
            if (!midDecision.pausedByManualOverride &&
                (midDecision.reason != state.aiMatchReason ||
                    kotlin.math.abs(midDecision.confidence - state.aiMatchConfidence) >= 0.04f)
            ) {
                _uiState.update { s ->
                    s.copy(
                        aiMatchReason = midDecision.reason,
                        aiMatchConfidence = midDecision.confidence,
                        aiEvaluatedPresetCount = midDecision.evaluatedCount
                    )
                }
            }
        }
        val result = songIqEngine.onAudioSpectrumFrame(
            fft7 = fft7,
            nowMs = nowMs,
            sensitivity = state.midShiftSensitivity,
            currentProfile = state.profile,
            effectiveTarget = effectiveTarget(state),
            track = state.currentTrack,
            userOverrodeMaster = state.userOverrodeMasterDsp,
            userOverrodeBeta = state.userOverrodeBetaDsp,
            userOverrodeSpatial = state.userOverrodeSpatial,
            userOverrodeStereo = state.userOverrodeStereoLayout,
            userOverrodePresets = state.userOverrodePresets,
            userOverrodeIndustryRack = state.userOverrodeIndustryRack,
            userOverrodeMsImager = state.userOverrodeMsImager,
            userOverrodeSubExciter = state.userOverrodeSubExciter,
            userOverrodeMultibandGlue = state.userOverrodeMultibandGlue,
            userOverrodeTruePeakLimiter = state.userOverrodeTruePeakLimiter,
            userOverrodeLrBalance = state.userOverrodeLrBalance,
            userOverrodeFlowMap = state.userOverrodeFlowMap,
            lockedFlowNodes = state.lockedFlowNodes,
            aiAllowsPresets = state.aiAccessEnabled && state.aiPresetsEnabled,
            aiAllowsMaster = state.aiAccessEnabled && state.aiMasterDspEnabled,
            aiAllowsIndustryRack = state.aiAccessEnabled && state.aiIndustryRackEnabled,
            aiAllowsMsImager = state.aiAccessEnabled && state.aiMsImagerEnabled,
            aiAllowsSubExciter = state.aiAccessEnabled && state.aiSubExciterEnabled,
            aiAllowsMultibandGlue = state.aiAccessEnabled && state.aiMultibandGlueEnabled,
            aiAllowsTruePeakLimiter = state.aiAccessEnabled && state.aiTruePeakLimiterEnabled,
            aiAllowsLrBalance = state.aiAccessEnabled && state.aiLrBalanceEnabled,
            aiAllowsBeta = state.aiAccessEnabled && state.aiBetaDspEnabled,
            aiAllowsSpatial = state.aiAccessEnabled && state.aiSpatial3dEnabled,
            aiAllowsFlowMap = state.aiAccessEnabled && allowFlowAi,
            aiAllowsPeq = state.aiAccessEnabled && state.aiPeqEnabled,
            aiAllowsSoundSeparation = state.aiAccessEnabled && state.aiSoundSeparationEnabled,
            aiAllowsSoundSeparationStrength = state.aiAccessEnabled && state.aiSoundSeparationStrengthEnabled,
            userOverrodeSoundSeparationStrength = state.userOverrodeSoundSeparationStrength,
            lockedPeqBands = state.userLockedPeqBands,
            userPresets = state.userPresets,
            hiddenBuiltInPresetIds = state.hiddenBuiltInPresetIds,
            aiAccessEnabled = state.aiAccessEnabled,
            userPinnedBassBoost = state.userPinnedBassBoost,
            userPinnedVocalClarity = state.userPinnedVocalClarity,
            userPinnedTrebleAir = state.userPinnedTrebleAir,
            userPinnedSpeakerProtection = state.userPinnedSpeakerProtection,
            userOverrodeMidShift = state.userOverrodeMidShift,
            dolbySynergyActive = state.isDolbySynergyActive,
            outputKind = state.liveOutputKind,
            deviceCategory100M = state.matched100MCategory,
            learnedTasteResidual = activeTasteResidual(state)
        )

        if (result == null) {
            if (canLiveSmartAuto) {
                val liveSubBass = ((fft7.getOrElse(0) { 0.8f } + fft7.getOrElse(1) { 0.8f }) * 0.5f)
                val stuckOnVocalClarityWithBass = (state.activeMatchedPresetTitle == "Master: Vocal Clarity" ||
                    state.activeMatchedPresetTitle == "Crystal Speech" ||
                    state.profile.masterDsp == MasterDspMode.VOCAL_CLARITY) &&
                    (liveSubBass >= 1.02f || fft7.getOrElse(0) { 0.8f } >= 1.15f)
                val periodicDue = (nowMs - lastSmartAutoRescoreMs) >= 4000L
                val fastUnstickDue = stuckOnVocalClarityWithBass && (nowMs - lastSmartAutoRescoreMs) >= 450L
                if (periodicDue || fastUnstickDue) {
                    songIqEngine.analyzeBeatAndPacing(fft7, nowMs)
                    val target = effectiveTarget(state)
                    val liveRes = songIqEngine.synthesizeForTrack(
                        track = state.currentTrack,
                        effectiveTarget = target,
                        currentProfile = state.profile,
                        fft7 = fft7,
                        sensitivity = state.midShiftSensitivity,
                        userOverrodeMaster = state.userOverrodeMasterDsp,
                        userOverrodeBeta = state.userOverrodeBetaDsp,
                        userOverrodeSpatial = state.userOverrodeSpatial,
                        userOverrodeStereo = state.userOverrodeStereoLayout,
                        userOverrodePresets = false,
                        userOverrodeIndustryRack = state.userOverrodeIndustryRack,
                        userOverrodeMsImager = state.userOverrodeMsImager,
                        userOverrodeSubExciter = state.userOverrodeSubExciter,
                        userOverrodeMultibandGlue = state.userOverrodeMultibandGlue,
                        userOverrodeTruePeakLimiter = state.userOverrodeTruePeakLimiter,
                        userOverrodeLrBalance = state.userOverrodeLrBalance,
                        userOverrodeFlowMap = state.userOverrodeFlowMap,
                        lockedFlowNodes = state.lockedFlowNodes,
                        aiAllowsPresets = state.aiAccessEnabled && state.aiPresetsEnabled,
                        aiAllowsMaster = state.aiAccessEnabled && state.aiMasterDspEnabled,
                        aiAllowsIndustryRack = state.aiAccessEnabled && state.aiIndustryRackEnabled,
                        aiAllowsMsImager = state.aiAccessEnabled && state.aiMsImagerEnabled,
                        aiAllowsSubExciter = state.aiAccessEnabled && state.aiSubExciterEnabled,
                        aiAllowsMultibandGlue = state.aiAccessEnabled && state.aiMultibandGlueEnabled,
                        aiAllowsTruePeakLimiter = state.aiAccessEnabled && state.aiTruePeakLimiterEnabled,
                        aiAllowsLrBalance = state.aiAccessEnabled && state.aiLrBalanceEnabled,
                        aiAllowsBeta = state.aiAccessEnabled && state.aiBetaDspEnabled,
                        aiAllowsSpatial = state.aiAccessEnabled && state.aiSpatial3dEnabled,
                        aiAllowsFlowMap = state.aiAccessEnabled && allowFlowAi,
                        aiAllowsPeq = state.aiAccessEnabled && state.aiPeqEnabled,
                        aiAllowsSoundSeparation = state.aiAccessEnabled && state.aiSoundSeparationEnabled,
                        aiAllowsSoundSeparationStrength = state.aiAccessEnabled && state.aiSoundSeparationStrengthEnabled,
                        userOverrodeSoundSeparationStrength = state.userOverrodeSoundSeparationStrength,
                        lockedPeqBands = state.userLockedPeqBands,
                        userPresets = state.userPresets,
                        hiddenBuiltInPresetIds = state.hiddenBuiltInPresetIds,
                        userPinnedBassBoost = state.userPinnedBassBoost,
                        userPinnedVocalClarity = state.userPinnedVocalClarity,
                        userPinnedTrebleAir = state.userPinnedTrebleAir,
                        userPinnedSpeakerProtection = state.userPinnedSpeakerProtection,
                        dolbySynergyActive = state.isDolbySynergyActive,
                        outputKind = state.liveOutputKind,
                        deviceCategory100M = state.matched100MCategory,
                        learnedTasteResidual = activeTasteResidual(state),
                        aiAccessEnabled = state.aiAccessEnabled
                    )
                    if (!_uiState.value.aiAccessEnabled) return@synchronized
                    lastSmartAutoRescoreMs = nowMs
                    val peqShifted = state.aiPeqEnabled &&
                        state.profile.eqMode == EqMode.PARAMETRIC &&
                        liveRes.peqBands != null &&
                        liveRes.peqBands != state.profile.peqBands
                    val eqShifted = liveRes.bands.indices.any { i ->
                        i !in state.userLockedBands10 &&
                            kotlin.math.abs(liveRes.bands[i] - state.profile.bands.getOrElse(i) { 0f }) >= 0.45f
                    }
                    val sepShifted = (state.aiSoundSeparationEnabled &&
                        !state.userOverrodeSoundSeparationMode &&
                        liveRes.recommendedSeparationMode != state.profile.resolvedAutoSeparationMode) ||
                        (state.aiSoundSeparationEnabled &&
                            state.aiSoundSeparationStrengthEnabled &&
                            !state.userOverrodeSoundSeparationStrength &&
                            kotlin.math.abs(liveRes.recommendedSeparationStrength - state.profile.soundSeparationStrength) >= 0.04f)
                    val spatialShifted = state.aiSpatial3dEnabled && !state.userOverrodeSpatial && (
                        kotlin.math.abs(liveRes.spatialWidth - state.profile.spatialWidth) >= 0.03f ||
                            kotlin.math.abs(liveRes.spatialDepth - state.profile.spatialDepth) >= 0.03f ||
                            kotlin.math.abs(liveRes.spatialRoomSize - state.profile.spatialRoomSize) >= 0.02f ||
                            kotlin.math.abs(liveRes.spatialDeHarshAmount - state.profile.spatialDeHarshAmount) >= 0.03f
                        )
                    val msShifted = state.aiIndustryRackEnabled &&
                        state.aiMsImagerEnabled &&
                        !state.userOverrodeMsImager &&
                        kotlin.math.abs(liveRes.msImagerWidth - state.profile.msImagerWidth) >= 0.03f
                    val orbitShifted = state.master360OrbitEnabled &&
                        state.masterOrbitMode != MasterOrbitMode.STATIC_CENTER && (
                        (state.aiOrbitSpeedEnabled && !state.userOverrodeOrbitSpeed &&
                            kotlin.math.abs(liveRes.masterChoreography.recommendedSpeed - state.masterOrbitSpeed) >= 0.04f) ||
                            (state.aiOrbitRadiusEnabled && !state.userOverrodeOrbitRadius &&
                                kotlin.math.abs(liveRes.masterChoreography.recommendedRadius - state.masterOrbitRadius) >= 0.02f)
                        )
                    if (liveRes.matchedPresetTitle != state.activeMatchedPresetTitle ||
                        liveRes.masterDsp != state.profile.masterDsp ||
                        peqShifted ||
                        eqShifted ||
                        sepShifted ||
                        spatialShifted ||
                        msShifted ||
                        orbitShifted
                    ) {
                        val activePresetLabel = liveRes.matchedPresetTitle ?: "Master: Studio Glue"
                        applyAdaptationInternal(
                            result = liveRes.copy(
                                profileLabel = "Smart Auto: $activePresetLabel (${target.shortLabel})",
                                statusMessage = "Smart Auto Live -> $activePresetLabel • ${liveRes.detectedSongType.label} (${liveRes.detectedSection.label}) • ${liveRes.masterDsp.label}"
                            ),
                            showToast = false,
                            keepSmartAuto = true,
                            choreoNowMs = nowMs
                        )
                    }
                }
            }
            return@synchronized
        }

        if (!_uiState.value.aiAccessEnabled) return@synchronized
        lastSmartAutoRescoreMs = nowMs
        val target = effectiveTarget(state)
        val formattedResult = if (canLiveSmartAuto && result.matchedPresetTitle != null) {
            val transitionTag = if (result.sectionTransitionReason.isNotBlank()) " • ${result.sectionTransitionReason}" else ""
            result.copy(
                profileLabel = "Smart Auto: ${result.matchedPresetTitle} (${target.shortLabel})",
                statusMessage = "Smart Auto Live -> ${result.matchedPresetTitle} • ${result.detectedSongType.label} (${result.detectedSection.label})$transitionTag • ${result.masterDsp.label}"
            )
        } else {
            result
        }
        applyAdaptationInternal(
            result = formattedResult,
            showToast = false,
            keepSmartAuto = state.smartAutoActive || canLiveSmartAuto,
            choreoNowMs = nowMs
        )
    }

    private fun applyAdaptationSafely(
        result: SongIqEngine.AdaptationResult,
        showToast: Boolean,
        keepSmartAuto: Boolean = _uiState.value.smartAutoActive
    ) = applyAdaptationInternal(
        result = result,
        showToast = showToast,
        keepSmartAuto = keepSmartAuto,
        choreoNowMs = System.currentTimeMillis()
    )

    private fun applyAdaptationInternal(
        result: SongIqEngine.AdaptationResult,
        showToast: Boolean,
        keepSmartAuto: Boolean,
        choreoNowMs: Long,
        expectedGenToken: Long? = null
    ) {
        if (!_uiState.value.aiAccessEnabled) return
        if (expectedGenToken != null && aiGenerationSeq.get() != expectedGenToken) return
        val previousBands10 = _uiState.value.profile.bands
        val baselineKey = activeTasteDeviceKey(_uiState.value)
        var committed = false
        _uiState.update { state ->
            if (!state.aiAccessEnabled || (expectedGenToken != null && aiGenerationSeq.get() != expectedGenToken)) {
                return@update state
            }
            val p = state.profile
            val canMaster = state.aiAccessEnabled && state.aiMasterDspEnabled && !state.userOverrodeMasterDsp
            val canBeta = state.aiAccessEnabled && state.aiBetaDspEnabled && !state.userOverrodeBetaDsp
            val canIndustryRackSection = state.aiAccessEnabled && state.aiIndustryRackEnabled
            val canMsImager = canIndustryRackSection && state.aiMsImagerEnabled && !state.userOverrodeMsImager
            val canSubExciter = canIndustryRackSection && state.aiSubExciterEnabled && !state.userOverrodeSubExciter
            val canMultibandGlue = canIndustryRackSection && state.aiMultibandGlueEnabled && !state.userOverrodeMultibandGlue
            val canTruePeakLimiter = canIndustryRackSection && state.aiTruePeakLimiterEnabled && !state.userOverrodeTruePeakLimiter
            val canLrBalance = state.aiAccessEnabled && state.aiLrBalanceEnabled && !state.userOverrodeLrBalance
            val canSpatial = state.aiAccessEnabled && state.aiSpatial3dEnabled && !state.userOverrodeSpatial
            val canStereo = state.aiAccessEnabled && state.aiSpatial3dEnabled && !state.userOverrodeStereoLayout
            val canFlow = state.aiAccessEnabled && state.aiFlowMapEnabled && state.flowAiMode && !state.userOverrodeFlowMap
            val canPresets = state.aiAccessEnabled && state.aiPresetsEnabled && !state.userOverrodePresets
            val canTenBand = state.aiAccessEnabled && state.aiTenBandEnabled
            val canFifteenBand = state.aiAccessEnabled && state.aiFifteenBandEnabled
            val canPeq = state.aiAccessEnabled && state.aiPeqEnabled
            val canEnhancers = state.aiAccessEnabled && state.aiEnhancersEnabled
            val canSoundSeparation = state.aiAccessEnabled && state.aiSoundSeparationEnabled && !state.userOverrodeSoundSeparationMode
            val canSoundSeparationStrength = state.aiAccessEnabled && state.aiSoundSeparationEnabled && state.aiSoundSeparationStrengthEnabled && !state.userOverrodeSoundSeparationStrength

            val resolvedProfileName = when {
                keepSmartAuto && !state.userOverrodePresets -> result.profileLabel
                !canPresets && state.activeMatchedPresetTitle != null -> p.profileName
                else -> result.profileLabel
            }

            val lockEqFromPreset = state.userOverrodePresets
            val aiPeqCandidate = result.peqBands?.takeIf { it.isNotEmpty() }
                ?: EqBandHelper.defaultPeqBandsFrom(result.bands)
            val resolvedPeq = if (lockEqFromPreset) {
                p.peqBands
            } else if (canPeq) {
                EqBandHelper.mergeAiPeqWithLocks(
                    currentPeq = p.peqBands,
                    aiPeq = aiPeqCandidate,
                    lockedIndices = state.userLockedPeqBands,
                    dolbySynergyActive = state.isDolbySynergyActive
                )
            } else {
                p.peqBands
            }
            val preservePeqDerivedGraphic = p.eqMode == EqMode.PARAMETRIC &&
                (!canPeq || state.userLockedPeqBands.isNotEmpty())
            val rawResolved10 = when {
                lockEqFromPreset || !canTenBand -> p.bands
                preservePeqDerivedGraphic -> EqBandHelper.peqToBands10(resolvedPeq)
                else -> result.bands
            }
            val resolvedBands10 = if (!lockEqFromPreset && canTenBand && state.userLockedBands10.isNotEmpty()) {
                List(10) { idx ->
                    if (idx in state.userLockedBands10) p.bands.getOrElse(idx) { 0f }
                    else rawResolved10.getOrElse(idx) { 0f }
                }
            } else {
                rawResolved10
            }
            val rawResolved15 = when {
                lockEqFromPreset || !canFifteenBand -> p.bands15
                preservePeqDerivedGraphic -> EqBandHelper.peqToBands15(resolvedPeq)
                else -> result.bands15?.takeIf { it.size == 15 } ?: EqBandHelper.resample10To15(result.bands)
            }
            val resolvedBands15 = if (!lockEqFromPreset && canFifteenBand && state.userLockedBands15.isNotEmpty()) {
                val cur15 = if (p.bands15.size == 15) p.bands15 else EqBandHelper.resample10To15(p.bands)
                List(15) { idx ->
                    if (idx in state.userLockedBands15) cur15.getOrElse(idx) { 0f }
                    else rawResolved15.getOrElse(idx) { 0f }
                }
            } else {
                rawResolved15
            }

            val nextResolvedAutoSep = if (canSoundSeparation) result.recommendedSeparationMode else p.resolvedAutoSeparationMode
            val nextSepMode = if (canSoundSeparation) {
                SoundSeparationMode.AUTO_AI
            } else {
                p.soundSeparationMode
            }
            val nextSepStrength = if (canSoundSeparationStrength) {
                result.recommendedSeparationStrength.coerceIn(0.50f, 1.35f)
            } else {
                p.soundSeparationStrength
            }
            val effectiveSepForFlow = if (nextSepMode == SoundSeparationMode.AUTO_AI) {
                if (nextResolvedAutoSep == SoundSeparationMode.AUTO_AI) SoundSeparationMode.CINEMA_SPATIAL else nextResolvedAutoSep
            } else {
                nextSepMode
            }
            val resolvedFlowPercentages = if (canFlow) {
                if (p.soundSeparationEnabled) {
                    HardwareDspController.computeModeDirectionalPercentages(
                        mode = effectiveSepForFlow,
                        currentPercentages = result.speakerNodePercentages,
                        lockedNodes = state.lockedFlowNodes,
                        dolbySynergyActive = state.isDolbySynergyActive
                    )
                } else {
                    result.speakerNodePercentages
                }
            } else {
                p.speakerNodePercentages
            }
            val resolvedFlowGains = if (canFlow) {
                resolvedFlowPercentages.mapValues { (key, pct) ->
                    if (key == SpeakerNode.MASTER.key) 1.0f else (pct / 100f).coerceIn(0f, 1.25f)
                }
            } else {
                p.speakerNodeGains
            }
            val resolvedCustomRoute = if (canFlow) result.customRoute else p.customRoute

            val updated = p.copy(
                profileName = resolvedProfileName,
                bands = resolvedBands10,
                bands15 = resolvedBands15,
                peqBands = resolvedPeq,
                preampDb = if (lockEqFromPreset || state.userLockedPreamp || !canEnhancers) p.preampDb else result.preampDb.coerceIn(-2.0f, 0.0f),
                masterDsp = if (canMaster) result.masterDsp else p.masterDsp,
                betaDsp = if (canBeta) result.betaDsp else p.betaDsp,
                msImagerEnabled = if (canMsImager) result.msImagerEnabled else p.msImagerEnabled,
                msImagerWidth = if (canMsImager) result.msImagerWidth else p.msImagerWidth,
                stereoLayoutName = if (canStereo) result.stereoLayoutName else p.stereoLayoutName,
                stereoVocalCenterFocus = if (canMsImager && canStereo) result.stereoVocalCenterFocus else p.stereoVocalCenterFocus,
                subMonoCutoffHz = result.subMonoCutoffHz,
                spatialDeHarshAmount = if (canSpatial) result.spatialDeHarshAmount else p.spatialDeHarshAmount,
                spatializerEnabled = if (canSpatial) result.spatializerEnabled else p.spatializerEnabled,
                spatialMode = if ((if (state.activeTarget == AudioTarget.AUTO) state.liveDetectedTarget else state.activeTarget) == AudioTarget.PHONE_SPEAKER) {
                    com.example.dsp.PhoneSpeakerManifold5M.resolvePhoneSpatialMode(
                        currentMode = if (canSpatial) result.spatialMode else p.spatialMode,
                        aiAccessEnabled = state.aiAccessEnabled,
                        userOverrodeSpatial = state.userOverrodeSpatial
                    )
                } else if (canSpatial) {
                    result.spatialMode
                } else {
                    p.spatialMode
                },
                spatialWidth = if (canSpatial) result.spatialWidth else p.spatialWidth,
                spatialDepth = if (canSpatial) result.spatialDepth else p.spatialDepth,
                spatialRoomSize = if (canSpatial) result.spatialRoomSize else p.spatialRoomSize,
                subExciterEnabled = if (canSubExciter) result.subExciterEnabled else p.subExciterEnabled,
                subExciterAmount = if (canSubExciter) result.subExciterAmt else p.subExciterAmount,
                multibandGlueEnabled = if (canMultibandGlue) result.multibandGlueEnabled else p.multibandGlueEnabled,
                multibandGlueAmount = if (canMultibandGlue) result.multibandGlueAmt else p.multibandGlueAmount,
                transientPunchAmount = if (canMultibandGlue) result.transientPunchAmt else p.transientPunchAmount,
                truePeakLimiterEnabled = if (canTruePeakLimiter) result.truePeakLimiterEnabled else p.truePeakLimiterEnabled,
                limiterCeilingDb = if (canTruePeakLimiter) result.limiterCeilingDb else p.limiterCeilingDb,
                lrBalance = if (canLrBalance) result.lrBalance.coerceIn(-0.06f, 0.06f) else p.lrBalance,
                bassBoost = if (state.userPinnedBassBoost) true else if (canEnhancers) result.bassBoost else p.bassBoost,
                vocalClarity = if (state.userPinnedVocalClarity) true else if (canEnhancers) result.vocalClarity else p.vocalClarity,
                trebleAir = if (state.userPinnedTrebleAir) true else if (canEnhancers) result.trebleAir else p.trebleAir,
                speakerProtection = if (state.userPinnedSpeakerProtection) true else if (canEnhancers) result.speakerProtection else p.speakerProtection,
                speakerPositions = if (canFlow) result.speakerPositions else p.speakerPositions,
                speakerNodeGains = resolvedFlowGains,
                speakerNodePercentages = resolvedFlowPercentages,
                customRoute = resolvedCustomRoute,
                soundSeparationMode = nextSepMode,
                soundSeparationStrength = nextSepStrength,
                resolvedAutoSeparationMode = nextResolvedAutoSep,
                microHaasDelayMs = if (canSpatial) result.microHaasDelayMs else p.microHaasDelayMs,
                phoneManifold5MPresetId = result.phoneManifold5MPresetId ?: p.phoneManifold5MPresetId
            )
            deviceMemory[state.activeTarget] = updated
            val nextMatchedPreset = if (canPresets) {
                result.matchedPresetTitle ?: state.activeMatchedPresetTitle
            } else {
                state.activeMatchedPresetTitle
            }
            val nextGenreLabel = result.pahariSubGenre?.label
                ?: result.allGenreFamily?.displayName
                ?: result.detectedSongType.label
            val next = state.copy(
                profile = updated,
                soundSeparationMode = updated.soundSeparationMode,
                soundSeparationStrength = updated.soundSeparationStrength,
                effectiveSoundSeparationMode = updated.effectiveSoundSeparationMode,
                activeMusicGenreLabel = nextGenreLabel,
                smartAutoActive = keepSmartAuto,
                activeMatchedPresetTitle = nextMatchedPreset,
                dspSource = result.dspSource,
                judgeConfidenceScore = result.judgeScore,
                spatialJudgeScore = result.spatialJudgeScore,
                spatialJudgeSummary = result.spatialJudgeSummary,
                phoneManifold5MActive = result.phoneManifold5MActive,
                phoneManifold5MSummary = if (result.phoneManifold5MSummary.isNotBlank()) result.phoneManifold5MSummary else state.phoneManifold5MSummary,
                estimatedBpm = result.estimatedBpm,
                liveRmsEnergy = result.liveRmsEnergy,
                lastShiftRampMs = result.recommendedRampMs,
                aiStatusText = result.statusMessage,
                lastBankSearchMs = result.searchTimeMs,
                snackbarMessage = if (showToast) result.statusMessage else state.snackbarMessage
            )
            committed = true
            next.copy(autoRouteMode = recomputeAutoRouteMode(next))
        }
        if (!committed) return
        if (result.bands.size == 10) {
            putBoundedDeviceMap(lastAiBaselineBands10, baselineKey, result.bands)
        }
        putBoundedDeviceMap(lastAiBaselineSpatialWidth, baselineKey, result.spatialWidth)
        val pipeSnap = com.example.audio.StudioEqPipeline.snapshot.value
        _uiState.update { state ->
            state.copy(
                aiMatchReason = pipeSnap.aiMatchReason.ifBlank { state.aiMatchReason },
                aiMatchConfidence = if (pipeSnap.aiMatchConfidence > 0f) pipeSnap.aiMatchConfidence else state.aiMatchConfidence,
                aiEvaluatedPresetCount = pipeSnap.aiEvaluatedPresetCount
            )
        }
        val cooledChoreography = if (result.masterChoreography.shouldTeleport) {
            if ((choreoNowMs - lastLiveTeleportMs) >= Master360MotionEngine.TELEPORT_COOLDOWN_MS) {
                lastLiveTeleportMs = choreoNowMs
                liveTeleportStep++
                result.masterChoreography
            } else {
                result.masterChoreography.copy(shouldTeleport = false, teleportTarget = null)
            }
        } else {
            result.masterChoreography
        }
        applyAiOrbitDecisionToUiAndRuntime(cooledChoreography)
        val updatedState = _uiState.value
        val updatedBands10 = updatedState.profile.bands
        val maxBandDelta = previousBands10.indices.maxOfOrNull { idx ->
            kotlin.math.abs(updatedBands10.getOrElse(idx) { 0f } - previousBands10.getOrElse(idx) { 0f })
        } ?: 0f
        presetGainRampJob?.cancel()
        pushProfileToHardware()
        if (maxBandDelta >= 0.45f) {
            val rampMs = result.recommendedRampMs.coerceIn(
                com.example.dsp.CoreTenBandDspEngine.MIN_GAIN_RAMP_MS,
                com.example.dsp.CoreTenBandDspEngine.MAX_GAIN_RAMP_MS
            )
            StudioAudioRuntime.getCoreDspEngine(getApplication()).transitionToProfile(
                profile = updatedState.profile,
                rampMs = rampMs,
                bypass = updatedState.bypass,
                lockedNodes = updatedState.lockedFlowNodes
            )
        }
        persistDeviceMemoryAsync()
        persistSettingsAsync()
    }

    /**
     * Smoothly interpolates 10-band hardware EQ gains over ~350 ms using smoothstep easing
     * so switching presets produces zero clicks or pops.
     */
    private fun rampHardwareProfileTransition(
        fromBands10: List<Float>,
        rampMs: Long = com.example.audio.StudioEqPipeline.DEFAULT_PRESET_RAMP_MS
    ) {
        presetGainRampJob?.cancel()
        val finalState = _uiState.value
        val targetBands10 = finalState.profile.bands
        val steps = 7
        val clampedMs = rampMs.coerceIn(300L, 400L)
        val stepDelayMs = (clampedMs / steps).coerceAtLeast(35L)
        presetGainRampJob = viewModelScope.launch(Dispatchers.Default) {
            for (step in 1 until steps) {
                if (!isActive) return@launch
                val progress = step.toFloat() / steps.toFloat()
                val blended10 = com.example.audio.StudioEqPipeline.interpolateBands10(
                    fromBands = fromBands10,
                    toBands = targetBands10,
                    progress01 = progress
                )
                val stepState = _uiState.value
                val stepProfile = stepState.profile.copy(
                    bands = blended10,
                    bands15 = EqBandHelper.resample10To15(blended10)
                )
                StudioAudioRuntime.applyHardwareProfile(
                    profile = stepProfile,
                    effectiveTarget = effectiveTarget(stepState),
                    bypass = stepState.bypass,
                    clippingGuard = stepState.clippingGuard,
                    loudnessMatchedBypass = stepState.loudnessMatchedBypass
                )
                delay(stepDelayMs)
            }
            if (isActive) {
                pushProfileToHardware()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Presets (Smart Auto + Industry + Master + 1M Stereo + User Save / Load / Delete)
    // -------------------------------------------------------------------------

    fun applyPreset(preset: StudioPreset) {
        cancelAiGeneration()

        // If the user activates "Smart Auto-Routing" (id == "auto") and AI Access is ON,
        // actively evaluate and apply a real matched Industry/User preset + 5M Phone-360 / 1M Stereo + 360° Spatial + FLOW
        // while keeping Smart Audio Tracking continuously active!
        if (preset.id == "auto" && _uiState.value.aiAccessEnabled) {
            preAiSnapshot = null
            com.example.audio.StudioEqPipeline.setAiAccessEnabled(true)
            StudioAudioRuntime.aiAutoEqActive = true
            val state = _uiState.value
            lastProcessedTrackKey = state.currentTrack.displayTitle
            val target = effectiveTarget(state)
            val allowFlowAi = state.aiFlowMapEnabled && state.flowAiMode && !state.userOverrodeFlowMap
            val result = songIqEngine.synthesizeForTrack(
                track = state.currentTrack,
                effectiveTarget = target,
                currentProfile = state.profile,
                fft7 = currentLiveFftOrDefault(state.currentTrack),
                sensitivity = state.midShiftSensitivity,
                userOverrodeMaster = state.userOverrodeMasterDsp,
                userOverrodeBeta = state.userOverrodeBetaDsp,
                userOverrodeSpatial = state.userOverrodeSpatial,
                userOverrodeStereo = state.userOverrodeStereoLayout,
                userOverrodePresets = false,
                userOverrodeIndustryRack = state.userOverrodeIndustryRack,
                userOverrodeMsImager = state.userOverrodeMsImager,
                userOverrodeSubExciter = state.userOverrodeSubExciter,
                userOverrodeMultibandGlue = state.userOverrodeMultibandGlue,
                userOverrodeTruePeakLimiter = state.userOverrodeTruePeakLimiter,
                userOverrodeLrBalance = state.userOverrodeLrBalance,
                userOverrodeFlowMap = state.userOverrodeFlowMap,
                lockedFlowNodes = state.lockedFlowNodes,
                aiAllowsPresets = state.aiAccessEnabled && state.aiPresetsEnabled,
                aiAllowsMaster = state.aiAccessEnabled && state.aiMasterDspEnabled,
                aiAllowsIndustryRack = state.aiAccessEnabled && state.aiIndustryRackEnabled,
                aiAllowsMsImager = state.aiAccessEnabled && state.aiMsImagerEnabled,
                aiAllowsSubExciter = state.aiAccessEnabled && state.aiSubExciterEnabled,
                aiAllowsMultibandGlue = state.aiAccessEnabled && state.aiMultibandGlueEnabled,
                aiAllowsTruePeakLimiter = state.aiAccessEnabled && state.aiTruePeakLimiterEnabled,
                aiAllowsLrBalance = state.aiAccessEnabled && state.aiLrBalanceEnabled,
                aiAllowsBeta = state.aiAccessEnabled && state.aiBetaDspEnabled,
                aiAllowsSpatial = state.aiAccessEnabled && state.aiSpatial3dEnabled,
                aiAllowsFlowMap = state.aiAccessEnabled && allowFlowAi,
                aiAllowsPeq = state.aiAccessEnabled && state.aiPeqEnabled,
                aiAllowsSoundSeparation = state.aiAccessEnabled && state.aiSoundSeparationEnabled,
                aiAllowsSoundSeparationStrength = state.aiAccessEnabled && state.aiSoundSeparationStrengthEnabled,
                userOverrodeSoundSeparationStrength = state.userOverrodeSoundSeparationStrength,
                lockedPeqBands = state.userLockedPeqBands,
                userPresets = state.userPresets,
                hiddenBuiltInPresetIds = state.hiddenBuiltInPresetIds,
                userPinnedBassBoost = state.userPinnedBassBoost,
                userPinnedVocalClarity = state.userPinnedVocalClarity,
                userPinnedTrebleAir = state.userPinnedTrebleAir,
                userPinnedSpeakerProtection = state.userPinnedSpeakerProtection,
                dolbySynergyActive = state.isDolbySynergyActive,
                outputKind = state.liveOutputKind,
                deviceCategory100M = state.matched100MCategory,
                learnedTasteResidual = activeTasteResidual(state),
                aiAccessEnabled = state.aiAccessEnabled
            )
            _uiState.update {
                it.copy(
                    aiAutoEqEnabled = true,
                    smartAutoActive = true,
                    userOverrodePresets = false,
                    userLockedBands10 = emptySet(),
                    userLockedBands15 = emptySet(),
                    userLockedPreamp = false
                )
            }
            val matchedLabel = result.matchedPresetTitle ?: "Harman Target 2020"
            applyAdaptationSafely(
                result = result.copy(
                    matchedPresetTitle = result.matchedPresetTitle,
                    profileLabel = "Smart Auto: $matchedLabel (${target.shortLabel})",
                    statusMessage = "Smart Auto Matched $matchedLabel • ${result.masterDsp.label} • ${result.spatialMode.label}"
                ),
                showToast = true,
                keepSmartAuto = true
            )
            return
        }

        // Manual preset selection pauses AI auto-switching for the current song
        // (automatically resumes when the next song starts or when the user taps "Unlock for AI"),
        // while keeping Sound Separation mode, 360° directional percentages, Phone Speaker safety,
        // and Dolby Synergy fully aligned with the chosen preset.
        acousticCritic.resetWindow()
        StudioAudioRuntime.instrumentDecoder.reset()
        val currentTrackNow = _uiState.value.currentTrack
        manualPresetOverrideSongKey = com.example.audio.StudioEqPipeline.buildTrackKey(currentTrackNow)
            .ifBlank { "__live_stream__" }
        com.example.audio.StudioEqPipeline.recordManualPresetOverrideForCurrentSong(
            presetId = preset.id,
            presetTitle = preset.title,
            track = currentTrackNow
        )
        val inferredPresetSepAuto = resolvePresetAutoSeparationMode(preset)
        _uiState.update {
            val nextSepMode = if (!it.userOverrodeSoundSeparationMode) {
                preset.soundSeparationMode
            } else {
                it.soundSeparationMode
            }
            val resolvedEffectiveSep = if (nextSepMode == SoundSeparationMode.AUTO_AI) {
                inferredPresetSepAuto
            } else {
                nextSepMode
            }
            it.copy(
                userOverrodePresets = true,
                userLockedBands10 = emptySet(),
                userLockedBands15 = emptySet(),
                userLockedPreamp = false,
                smartAutoActive = false,
                activeMatchedPresetTitle = preset.title,
                aiMatchReason = "Manual override active for this song",
                soundSeparationMode = nextSepMode,
                effectiveSoundSeparationMode = resolvedEffectiveSep
            )
        }
        val stateNow = _uiState.value
        val activeTargetNow = effectiveTarget(stateNow)
        updateActiveProfile { p ->
            val resolvedEqMode = preset.eqMode ?: p.eqMode
            val resolved15 = preset.effectiveBands15
            val resolvedPeq = preset.effectivePeqBands
            val nextSepMode = if (stateNow.userOverrodeSoundSeparationMode) p.soundSeparationMode else preset.soundSeparationMode
            val nextResolvedAutoSep = if (stateNow.userOverrodeSoundSeparationMode) p.resolvedAutoSeparationMode else inferredPresetSepAuto
            val effectiveSepForMap = if (nextSepMode == SoundSeparationMode.AUTO_AI) nextResolvedAutoSep else nextSepMode
            val updatedPercentages = if (!stateNow.userOverrodeFlowMap) {
                HardwareDspController.computeModeDirectionalPercentages(
                    mode = effectiveSepForMap,
                    currentPercentages = p.speakerNodePercentages,
                    lockedNodes = stateNow.lockedFlowNodes,
                    dolbySynergyActive = stateNow.isDolbySynergyActive
                )
            } else {
                p.speakerNodePercentages
            }
            val updatedGains = updatedPercentages.mapValues { (key, pct) ->
                if (key == SpeakerNode.MASTER.key) 1.0f else (pct / 100f).coerceIn(0f, 1.25f)
            }
            val rawSpatialMode = preset.spatialMode ?: p.spatialMode
            val safeSpatialMode = if (activeTargetNow == AudioTarget.PHONE_SPEAKER) {
                com.example.dsp.PhoneSpeakerManifold5M.resolvePhoneSpatialMode(
                    currentMode = rawSpatialMode,
                    aiAccessEnabled = stateNow.aiAccessEnabled,
                    userOverrodeSpatial = stateNow.userOverrodeSpatial
                )
            } else {
                rawSpatialMode
            }
            val rawApplied = p.copy(
                profileName = preset.title,
                bands = preset.bands,
                bands15 = resolved15,
                peqBands = resolvedPeq,
                eqMode = resolvedEqMode,
                preampDb = preset.preampDb.coerceIn(-2.0f, 0.0f),
                bassBoost = if (stateNow.userPinnedBassBoost) true else preset.bassBoost,
                vocalClarity = if (stateNow.userPinnedVocalClarity) true else preset.vocalClarity,
                trebleAir = if (stateNow.userPinnedTrebleAir) true else preset.trebleAir,
                speakerProtection = if (stateNow.userPinnedSpeakerProtection) true else preset.speakerProtection,
                masterDsp = preset.masterDsp,
                betaDsp = preset.betaDsp,
                spatialMode = safeSpatialMode,
                spatialWidth = preset.spatialWidth ?: p.spatialWidth,
                spatialDepth = preset.spatialDepth ?: p.spatialDepth,
                spatialRoomSize = preset.spatialRoomSize ?: p.spatialRoomSize,
                msImagerWidth = preset.msImagerWidth ?: p.msImagerWidth,
                stereoVocalCenterFocus = preset.stereoVocalCenterFocus ?: p.stereoVocalCenterFocus,
                stereoLayoutName = preset.stereoLayoutName ?: if (preset.category == "1M Stereo") preset.title else p.stereoLayoutName,
                subExciterAmount = if (stateNow.userOverrodeSubExciter) p.subExciterAmount else preset.subExciterAmount,
                multibandGlueAmount = if (stateNow.userOverrodeMultibandGlue) p.multibandGlueAmount else preset.multibandGlueAmount,
                transientPunchAmount = if (stateNow.userOverrodeIndustryRack) p.transientPunchAmount else preset.transientPunchAmount,
                limiterCeilingDb = if (stateNow.userOverrodeTruePeakLimiter) p.limiterCeilingDb else preset.limiterCeilingDb,
                soundSeparationMode = nextSepMode,
                resolvedAutoSeparationMode = nextResolvedAutoSep,
                speakerNodePercentages = updatedPercentages,
                speakerNodeGains = updatedGains
            )
            if (stateNow.isDolbySynergyActive) {
                StudioAudioRuntime.hardwareDsp.shapeProfileForDolbySynergy(
                    profile = rawApplied,
                    synergyActive = true
                )
            } else {
                rawApplied
            }
        }
        _uiState.update {
            it.copy(
                snackbarMessage = "Applied ${preset.category} preset: ${preset.title} (Manual Lock)"
            )
        }
        persistSettingsAsync()
    }

    private fun resolvePresetAutoSeparationMode(preset: StudioPreset): SoundSeparationMode {
        if (preset.soundSeparationMode != SoundSeparationMode.AUTO_AI) return preset.soundSeparationMode
        val text = "${preset.id} ${preset.title} ${preset.category}".lowercase(Locale.US)
        return when {
            text.contains("pahari") || text.contains("folk") || text.contains("indian") ||
                text.contains("classical") && text.contains("indian") ||
                text.contains("bhangra") || text.contains("qawwali") || text.contains("sufi") ||
                text.contains("bollywood") || text.contains("world") || text.contains("traditional") ||
                text.contains("acoustic") || text.contains("country") -> SoundSeparationMode.PAHARI_FOLK
            text.contains("cinema") || text.contains("movie") || text.contains("score") ||
                text.contains("orchestra") || text.contains("symphon") || text.contains("atmos") ||
                text.contains("hall") || text.contains("esports") || text.contains("gaming") ||
                preset.masterDsp == MasterDspMode.CINEMA_SURROUND ||
                preset.masterDsp == MasterDspMode.CONCERT_HALL_3D -> SoundSeparationMode.CINEMA_SPATIAL
            text.contains("rock") || text.contains("metal") || text.contains("punk") ||
                text.contains("grunge") || text.contains("guitar") || text.contains("live") ||
                text.contains("jazz") || text.contains("blues") -> SoundSeparationMode.ROCK_LIVE
            text.contains("edm") || text.contains("electronic") || text.contains("techno") ||
                text.contains("house") || text.contains("trance") || text.contains("dubstep") ||
                text.contains("dnb") || text.contains("drum & bass") || text.contains("synth") ||
                text.contains("phonk") || text.contains("club") -> SoundSeparationMode.ELECTRONIC_EDM
            else -> SoundSeparationMode.HIP_HOP_POP
        }
    }

    fun saveCurrentAsUserPreset(rawName: String) {
        val cleanName = rawName.trim().ifBlank { "My Studio Preset" }.take(32)
        val p = _uiState.value.profile
        val newPreset = StudioPreset(
            id = "user_${System.currentTimeMillis()}",
            title = cleanName,
            subtitle = "${p.masterDsp.label} • ${p.stereoLayoutName.removePrefix("1M Stereo: ")} • Preamp ${String.format(Locale.US, "%.1f", p.preampDb)} dB",
            category = "User",
            bands = p.bands,
            preampDb = p.preampDb,
            bassBoost = p.bassBoost,
            vocalClarity = p.vocalClarity,
            trebleAir = p.trebleAir,
            speakerProtection = p.speakerProtection,
            masterDsp = p.masterDsp,
            betaDsp = p.betaDsp,
            isUserPreset = true,
            spatialMode = p.spatialMode,
            spatialWidth = p.spatialWidth,
            spatialDepth = p.spatialDepth,
            spatialRoomSize = p.spatialRoomSize,
            msImagerWidth = p.msImagerWidth,
            stereoVocalCenterFocus = p.stereoVocalCenterFocus,
            stereoLayoutName = p.stereoLayoutName,
            soundSeparationMode = _uiState.value.soundSeparationMode,
            subExciterAmount = p.subExciterAmount,
            multibandGlueAmount = p.multibandGlueAmount,
            transientPunchAmount = p.transientPunchAmount,
            limiterCeilingDb = p.limiterCeilingDb,
            eqMode = p.eqMode,
            bands15 = p.bands15,
            peqBands = p.peqBands
        )
        val updatedList = listOf(newPreset) + _uiState.value.userPresets
        _uiState.update { state ->
            val currentOrder = state.orderedVisiblePresets().map { it.id }
            val nextOrder = listOf(newPreset.id) + currentOrder.filterNot { it == newPreset.id }
            state.copy(
                userPresets = updatedList,
                presetOrderIds = nextOrder,
                snackbarMessage = "Saved preset: $cleanName"
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            storage.saveUserPresets(updatedList)
        }
        persistSettingsAsync()
    }

    fun deleteUserPreset(id: String) {
        val target = _uiState.value.userPresets.firstOrNull { it.id == id && it.isUserPreset } ?: return
        val updatedList = _uiState.value.userPresets.filterNot { it.id == id }
        _uiState.update { state ->
            val clearMatched = state.activeMatchedPresetTitle == target.title
            state.copy(
                userPresets = updatedList,
                presetOrderIds = state.presetOrderIds.filterNot { it == id },
                activeMatchedPresetTitle = if (clearMatched) null else state.activeMatchedPresetTitle,
                snackbarMessage = "Deleted preset: ${target.title}"
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            storage.saveUserPresets(updatedList)
        }
        persistSettingsAsync()
    }

    fun importEqualizerApoPreset(rawText: String, fileNameHint: String? = null): Boolean {
        val parsed = StudioStorageRepository.parseEqualizerApoTxt(rawText, fileNameHint)
        if (parsed == null) {
            _uiState.update {
                it.copy(snackbarMessage = "Invalid Equalizer APO .txt preset file")
            }
            return false
        }
        val updatedList = listOf(parsed) + _uiState.value.userPresets
        _uiState.update { state ->
            val currentOrder = state.orderedVisiblePresets().map { it.id }
            val nextOrder = listOf(parsed.id) + currentOrder.filterNot { it == parsed.id }
            state.copy(
                userPresets = updatedList,
                presetOrderIds = nextOrder
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            storage.saveUserPresets(updatedList)
        }
        applyPreset(parsed)
        _uiState.update {
            it.copy(snackbarMessage = "Imported APO Preset: ${parsed.title}")
        }
        return true
    }

    fun buildEqualizerApoExportPayload(preset: StudioPreset? = null): Pair<String, String> {
        val state = _uiState.value
        val active = state.profile
        val titleSource = preset?.title ?: state.activeMatchedPresetTitle ?: active.profileName
        val safeFileBase = titleSource.replace(Regex("[^A-Za-z0-9_.-]+"), "_").trim('_').ifBlank { "StudioEQ_Preset" }
        val exportTarget = preset ?: StudioPreset(
            id = "export_active",
            title = titleSource,
            subtitle = "Studio EQ Export",
            category = "User",
            bands = active.bands,
            preampDb = active.preampDb,
            eqMode = active.eqMode,
            bands15 = active.bands15,
            peqBands = active.peqBands
        )
        val text = StudioStorageRepository.exportPresetToEqualizerApoTxt(preset = exportTarget, activeProfile = active)
        return "${safeFileBase}.txt" to text
    }

    /**
     * Deletes a User Preset permanently, or removes a Built-in Industry/Stereo/Master preset
     * from the visible `INDUSTRY & USER PRESETS` grid (non-destructive via `hiddenBuiltInPresetIds`
     * so it can always be restored cleanly).
     */
    fun removePresetFromLibrary(presetId: String) {
        val state = _uiState.value
        val userTarget = state.userPresets.firstOrNull { it.id == presetId && it.isUserPreset }
        if (userTarget != null) {
            deleteUserPreset(presetId)
            return
        }
        val builtInTarget = IndustryPresetCatalog.builtInPresets.firstOrNull { it.id == presetId && it.id != "auto" }
            ?: return
        _uiState.update { s ->
            val clearMatched = s.activeMatchedPresetTitle == builtInTarget.title
            s.copy(
                hiddenBuiltInPresetIds = s.hiddenBuiltInPresetIds + builtInTarget.id,
                presetOrderIds = s.presetOrderIds.filterNot { it == builtInTarget.id },
                activeMatchedPresetTitle = if (clearMatched) null else s.activeMatchedPresetTitle,
                snackbarMessage = "Removed preset: ${builtInTarget.title} (Tap Restore to bring back)"
            )
        }
        persistSettingsAsync()
    }

    fun restoreHiddenBuiltInPresets() {
        if (_uiState.value.hiddenBuiltInPresetIds.isEmpty()) return
        _uiState.update { state ->
            state.copy(
                hiddenBuiltInPresetIds = emptySet(),
                snackbarMessage = "Restored all hidden Industry presets"
            )
        }
        persistSettingsAsync()
    }

    /**
     * Moves [draggedId] to the slot occupied by [targetId] inside the unified
     * `INDUSTRY & USER PRESETS` grid and persists the custom order.
     */
    fun reorderPreset(draggedId: String, targetId: String) {
        if (draggedId == targetId) return
        _uiState.update { state ->
            val currentIds = state.orderedVisiblePresets().map { it.id }.toMutableList()
            val fromIndex = currentIds.indexOf(draggedId)
            val toIndex = currentIds.indexOf(targetId)
            if (fromIndex == -1 || toIndex == -1 || fromIndex == toIndex) return@update state
            val moved = currentIds.removeAt(fromIndex)
            currentIds.add(toIndex, moved)
            state.copy(presetOrderIds = currentIds)
        }
        persistSettingsAsync()
    }

    // -------------------------------------------------------------------------
    // Pro Settings, Balance, Service & Diagnostics
    // -------------------------------------------------------------------------

    fun setLrBalance(balance: Float) {
        if (!balance.isFinite()) return
        val snapped = ((balance.coerceIn(-1.0f, 1.0f)) * 100f).roundToInt() / 100f
        _uiState.update { it.copy(userOverrodeLrBalance = true) }
        updateActiveProfile { it.copy(lrBalance = snapped) }
        persistSettingsAsync()
    }

    fun setMidShiftSensitivity(sensitivity: MidShiftSensitivity) {
        val manualLock = sensitivity != MidShiftSensitivity.AUTO_BEAT
        _uiState.update {
            it.copy(
                midShiftSensitivity = sensitivity,
                userOverrodeMidShift = manualLock
            )
        }
        persistSettingsAsync()
    }

    fun cycleMidShiftSensitivity() {
        val next = when (_uiState.value.midShiftSensitivity) {
            MidShiftSensitivity.AUTO_BEAT -> MidShiftSensitivity.FAST
            MidShiftSensitivity.FAST -> MidShiftSensitivity.NORMAL
            MidShiftSensitivity.NORMAL -> MidShiftSensitivity.SLOW
            MidShiftSensitivity.SLOW -> MidShiftSensitivity.AUTO_BEAT
        }
        _uiState.update {
            it.copy(
                midShiftSensitivity = next,
                userOverrodeMidShift = next != MidShiftSensitivity.AUTO_BEAT,
                snackbarMessage = "Mid-Shift Sensitivity: ${next.label}"
            )
        }
        persistSettingsAsync()
    }

    fun toggleDolbyAtmosSynergy() {
        setDolbyAtmosSynergyAuto(!_uiState.value.dolbyAtmosSynergyAuto)
    }

    fun setDolbyAtmosSynergyAuto(enabled: Boolean) {
        val ctx = getApplication<Application>()
        StudioAudioRuntime.setDolbySynergyAuto(enabled, ctx)
        val (detected, name) = StudioAudioRuntime.refreshDolbyAtmosState(ctx)
        _uiState.update {
            it.copy(
                dolbyAtmosSynergyAuto = StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled,
                dolbySynergyAutoEngaged = StudioAudioRuntime.dolbySynergyAutoEngaged.value,
                dolbyAtmosDetected = detected,
                dolbyAtmosName = name,
                snackbarMessage = if (enabled) {
                    "Dolby Atmos Synergy: ON (±3.5 dB Cooperative Mode)"
                } else {
                    "Dolby Atmos Synergy: OFF (Full Studio EQ Power Mode)"
                }
            )
        }
        if (enabled && _uiState.value.aiAccessEnabled) {
            generateSongIqEq(silentSnackbar = true)
        } else {
            pushProfileToHardware()
        }
        persistSettingsAsync()
    }

    fun toggleClippingGuard() {
        _uiState.update { it.copy(clippingGuard = !it.clippingGuard) }
        pushProfileToHardware()
        persistSettingsAsync()
    }

    fun toggleBackgroundService() {
        val ctx = getApplication<Application>()
        if (_uiState.value.isServiceRunning) {
            StudioAudioService.stop(ctx)
        } else {
            StudioAudioService.start(ctx)
        }
    }

    fun togglePerAppAutoProfiles() {
        _uiState.update { state ->
            val next = !state.perAppAutoProfilesEnabled
            state.copy(
                perAppAutoProfilesEnabled = next,
                activePerAppRuleLabel = if (!next) null else state.activePerAppRuleLabel,
                snackbarMessage = if (next) "Per-App Auto-Profiles ON" else "Per-App Auto-Profiles OFF"
            )
        }
        if (!_uiState.value.perAppAutoProfilesEnabled) {
            lastAppliedPerAppPkg = ""
        } else {
            applyPerAppProfileIfMatched(_uiState.value.currentTrack)
        }
        persistSettingsAsync()
    }

    fun upsertPerAppRule(
        packageName: String,
        appLabel: String,
        presetIdOrMode: String,
        displayLabel: String
    ) {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isBlank()) return
        val newRule = PerAppProfileRule(
            packageName = cleanPkg,
            appLabel = appLabel.trim().ifBlank { cleanPkg },
            presetIdOrMode = presetIdOrMode.trim().ifBlank { "ai_auto_eq" },
            displayLabel = displayLabel.trim().ifBlank { "AI Auto-EQ" }
        )
        _uiState.update { state ->
            val updated = listOf(newRule) + state.perAppProfileRules.filterNot {
                it.packageName.equals(cleanPkg, ignoreCase = true)
            }
            state.copy(
                perAppProfileRules = updated,
                snackbarMessage = "Bound ${newRule.appLabel} -> ${newRule.displayLabel}"
            )
        }
        if (lastAppliedPerAppPkg.equals(cleanPkg, ignoreCase = true)) {
            lastAppliedPerAppPkg = ""
        }
        applyPerAppProfileIfMatched(_uiState.value.currentTrack)
        persistSettingsAsync()
    }

    fun removePerAppRule(packageName: String) {
        val cleanPkg = packageName.trim()
        _uiState.update { state ->
            val updated = state.perAppProfileRules.filterNot {
                it.packageName.equals(cleanPkg, ignoreCase = true)
            }
            val clearedActive = if (lastAppliedPerAppPkg.equals(cleanPkg, ignoreCase = true)) null else state.activePerAppRuleLabel
            state.copy(
                perAppProfileRules = updated,
                activePerAppRuleLabel = clearedActive,
                snackbarMessage = "Removed app auto-profile rule"
            )
        }
        if (lastAppliedPerAppPkg.equals(cleanPkg, ignoreCase = true)) {
            lastAppliedPerAppPkg = ""
        }
        persistSettingsAsync()
    }

    private fun applyPerAppProfileIfMatched(track: MediaTrackInfo): Boolean {
        val state = _uiState.value
        val pkg = track.packageName.trim()
        if (!state.perAppAutoProfilesEnabled || pkg.isBlank()) {
            if (lastAppliedPerAppPkg.isNotEmpty()) {
                lastAppliedPerAppPkg = ""
                _uiState.update { it.copy(activePerAppRuleLabel = null) }
            }
            return false
        }
        val rule = state.perAppProfileRules.firstOrNull { it.packageName.equals(pkg, ignoreCase = true) }
        if (rule == null) {
            if (lastAppliedPerAppPkg.isNotEmpty()) {
                lastAppliedPerAppPkg = ""
                _uiState.update { it.copy(activePerAppRuleLabel = null) }
            }
            return false
        }
        if (!track.isPlaying && track.displayTitle.isBlank()) {
            return false
        }
        if (lastAppliedPerAppPkg.equals(pkg, ignoreCase = true)) {
            return rule.presetIdOrMode != "ai_auto_eq"
        }
        lastAppliedPerAppPkg = pkg
        val ruleBanner = "App Auto: ${rule.appLabel} -> ${rule.displayLabel}"
        when {
            rule.presetIdOrMode == "ai_auto_eq" -> {
                _uiState.update { it.copy(activePerAppRuleLabel = ruleBanner) }
                if (state.aiAccessEnabled) {
                    applySmartAuto()
                }
                return false
            }
            rule.presetIdOrMode.startsWith("master:") -> {
                val modeId = rule.presetIdOrMode.removePrefix("master:").toIntOrNull()
                val masterMode = MasterDspMode.fromId(modeId ?: 0)
                val matchedBuiltIn = IndustryPresetCatalog.builtInPresets.firstOrNull {
                    it.masterDsp == masterMode && it.id != "auto"
                }
                if (matchedBuiltIn != null) {
                    applyPreset(matchedBuiltIn)
                } else {
                    selectMasterDsp(masterMode)
                }
                _uiState.update { it.copy(activePerAppRuleLabel = ruleBanner) }
                return true
            }
            else -> {
                val allPresets = state.userPresets + IndustryPresetCatalog.builtInPresets
                val preset = allPresets.firstOrNull { it.id == rule.presetIdOrMode }
                if (preset != null) {
                    applyPreset(preset)
                    _uiState.update { it.copy(activePerAppRuleLabel = ruleBanner) }
                    return true
                }
            }
        }
        return false
    }

    fun refreshPermissionsAndDiagnostics() {
        val ctx = getApplication<Application>()
        val hasAudio = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val hasBtConnect = StudioAudioRuntime.hasBluetoothConnectPermission(ctx)
        val hasNotifListener = MediaSessionTrackListener.isEnabled(ctx)
        val hasPostNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pm = ctx.getSystemService(PowerManager::class.java)
        val ignoringBatteryOpt = runCatching {
            pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
        }.getOrDefault(false)
        val (dolbyDetected, dolbyName) = StudioAudioRuntime.refreshDolbyAtmosState(ctx)
        val syncedDolbySynergy = StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled
        val syncedDolbyAutoEngaged = StudioAudioRuntime.dolbySynergyAutoEngaged.value

        val rt = Runtime.getRuntime()
        val rawUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024f * 1024f)
        val usedMb = rawUsedMb.coerceAtLeast(0.0f)

        _uiState.update {
            it.copy(
                hasRecordAudioPermission = hasAudio,
                hasBluetoothConnectPermission = hasBtConnect,
                hasNotificationListenerAccess = hasNotifListener,
                hasPostNotificationsPermission = hasPostNotif,
                isIgnoringBatteryOptimizations = ignoringBatteryOpt,
                dolbyAtmosSynergyAuto = syncedDolbySynergy,
                dolbySynergyAutoEngaged = syncedDolbyAutoEngaged,
                dolbyAtmosDetected = dolbyDetected,
                dolbyAtmosName = dolbyName,
                estimatedRamMb = (usedMb * 10f).roundToInt() / 10f
            )
        }
    }

    private fun updateActiveProfile(transform: (DeviceProfile) -> DeviceProfile) {
        _uiState.update { state ->
            val updated = transform(state.profile)
            deviceMemory[state.activeTarget] = updated
            state.copy(profile = updated)
        }
        pushProfileToHardware()
        persistDeviceMemoryAsync()
    }

    private fun pushProfileToHardware() {
        if (activeVmInstance.get() !== this) return
        val state = _uiState.value
        com.example.audio.StudioEqPipeline.setAiAccessEnabled(state.aiAccessEnabled)
        StudioAudioRuntime.updateLockedFlowNodes(state.lockedFlowNodes)
        StudioAudioRuntime.applyHardwareProfile(
            profile = state.profile,
            effectiveTarget = effectiveTarget(state),
            bypass = state.bypass,
            clippingGuard = state.clippingGuard,
            loudnessMatchedBypass = state.loudnessMatchedBypass
        )
        com.example.audio.StudioEqPipeline.refreshSnapshotFromRuntime(
            aiAccessEnabled = state.aiAccessEnabled,
            activeGenreLabel = state.activeMusicGenreLabel,
            deviceCategoryOverride = state.matched100MCategory
        )
        StudioEqTileHelper.requestTileUpdate(getApplication())
    }

    private fun persistDeviceMemoryAsync() {
        val snapshot = deviceMemory.toMap()
        synchronized(persistLock) {
            hasPendingDeviceMemoryWrite = true
            persistDeviceMemoryJob?.cancel()
            persistDeviceMemoryJob = viewModelScope.launch(persistWriteDispatcher) {
                delay(350L)
                storage.saveDeviceMemory(snapshot)
                synchronized(persistLock) {
                    if (persistDeviceMemoryJob === coroutineContext[Job]) {
                        hasPendingDeviceMemoryWrite = false
                    }
                }
            }
        }
    }

    private fun persistSettingsAsync() {
        val s = _uiState.value
        val persisted = StudioStorageRepository.PersistedSettings(
            activeTarget = s.activeTarget,
            bypass = s.bypass,
            loudnessMatchedBypass = s.loudnessMatchedBypass,
            showRtaOverlay = s.showRtaOverlay,
            perAppAutoProfilesEnabled = s.perAppAutoProfilesEnabled,
            perAppProfileRules = s.perAppProfileRules,
            aiAccessEnabled = s.aiAccessEnabled,
            aiPresetsEnabled = s.aiPresetsEnabled,
            aiMasterDspEnabled = s.aiMasterDspEnabled,
            aiIndustryRackEnabled = s.aiIndustryRackEnabled,
            aiBetaDspEnabled = s.aiBetaDspEnabled,
            aiSpatial3dEnabled = s.aiSpatial3dEnabled,
            aiFlowMapEnabled = s.aiFlowMapEnabled,
            aiTenBandEnabled = s.aiTenBandEnabled,
            aiFifteenBandEnabled = s.aiFifteenBandEnabled,
            aiPeqEnabled = s.aiPeqEnabled,
            aiEnhancersEnabled = s.aiEnhancersEnabled,
            aiSoundSeparationEnabled = s.aiSoundSeparationEnabled,
            aiSoundSeparationStrengthEnabled = s.aiSoundSeparationStrengthEnabled,
            aiOrbitSpeedEnabled = s.aiOrbitSpeedEnabled,
            aiOrbitRadiusEnabled = s.aiOrbitRadiusEnabled,
            aiLrBalanceEnabled = s.aiLrBalanceEnabled,
            aiMsImagerEnabled = s.aiMsImagerEnabled,
            aiSubExciterEnabled = s.aiSubExciterEnabled,
            aiMultibandGlueEnabled = s.aiMultibandGlueEnabled,
            aiTruePeakLimiterEnabled = s.aiTruePeakLimiterEnabled,
            flowAiMode = s.flowAiMode,
            soundSeparationEnabled = s.soundSeparationEnabled,
            soundSeparationMode = s.soundSeparationMode,
            soundSeparationStrength = s.soundSeparationStrength,
            userOverrodeSoundSeparationMode = s.userOverrodeSoundSeparationMode,
            userOverrodeSoundSeparationStrength = s.userOverrodeSoundSeparationStrength,
            aiAutoEqEnabled = s.aiAutoEqEnabled,
            autoTuneEnabled = s.autoTuneEnabled,
            clippingGuard = s.clippingGuard,
            midShiftSensitivity = s.midShiftSensitivity,
            userOverrodeMidShift = s.userOverrodeMidShift,
            dolbyAtmosSynergyAuto = s.dolbyAtmosSynergyAuto,
            darkTheme = s.darkTheme,
            userOverrodePresets = s.userOverrodePresets,
            userOverrodeTenBand = s.userOverrodeTenBand,
            userOverrodeFifteenBand = s.userOverrodeFifteenBand,
            userOverrodePeq = s.userOverrodePeq,
            userOverrodeEnhancers = s.userOverrodeEnhancers,
            userOverrodeMasterDsp = s.userOverrodeMasterDsp,
            userOverrodeIndustryRack = s.userOverrodeIndustryRack,
            userOverrodeMsImager = s.userOverrodeMsImager,
            userOverrodeSubExciter = s.userOverrodeSubExciter,
            userOverrodeMultibandGlue = s.userOverrodeMultibandGlue,
            userOverrodeTruePeakLimiter = s.userOverrodeTruePeakLimiter,
            userOverrodeLrBalance = s.userOverrodeLrBalance,
            userOverrodeBetaDsp = s.userOverrodeBetaDsp,
            userOverrodeSpatial = s.userOverrodeSpatial,
            userOverrodeStereoLayout = s.userOverrodeStereoLayout,
            userOverrodeFlowMap = s.userOverrodeFlowMap,
            userOverrodeOrbitSpeed = s.userOverrodeOrbitSpeed,
            userOverrodeOrbitRadius = s.userOverrodeOrbitRadius,
            lockedFlowNodes = s.lockedFlowNodes,
            userLockedPeqBands = s.userLockedPeqBands,
            userPinnedBassBoost = s.userPinnedBassBoost,
            userPinnedVocalClarity = s.userPinnedVocalClarity,
            userPinnedTrebleAir = s.userPinnedTrebleAir,
            userPinnedSpeakerProtection = s.userPinnedSpeakerProtection,
            dspSource = s.dspSource,
            presetOrderIds = s.presetOrderIds,
            hiddenBuiltInPresetIds = s.hiddenBuiltInPresetIds,
            master360OrbitEnabled = s.master360OrbitEnabled,
            masterOrbitMode = s.masterOrbitMode,
            masterOrbitSpeed = s.masterOrbitSpeed,
            masterOrbitRadius = s.masterOrbitRadius,
            manualDeviceTypeOverrides = s.manualDeviceTypeOverrides
        )
        viewModelScope.launch(persistWriteDispatcher) {
            storage.saveSettings(persisted)
        }
    }

    override fun onCleared() {
        val wasActive = activeVmInstance.compareAndSet(this, null)
        cancelBtVideoTrackDebounce()
        cancelAiGeneration()
        presetGainRampJob?.cancel()
        presetGainRampJob = null
        val shouldFlush = synchronized(persistLock) {
            persistDeviceMemoryJob?.cancel()
            persistDeviceMemoryJob = null
            val pending = hasPendingDeviceMemoryWrite
            hasPendingDeviceMemoryWrite = false
            pending
        }
        if (shouldFlush) {
            val snapshot = deviceMemory.toMap()
            runCatching { storage.saveDeviceMemory(snapshot) }
        }
        if (hasPendingTasteWrite) {
            hasPendingTasteWrite = false
            val tasteSnap = deviceTasteResiduals.toMap()
            runCatching { storage.saveTasteResiduals(tasteSnap) }
        }
        if (wasActive) {
            StudioAudioRuntime.onLiveSpectrumFrame = null
            StudioAudioRuntime.onOutputDeviceChanged = null
            StudioAudioRuntime.onMemoryTrimCallback = null
        }
        super.onCleared()
    }

    companion object {
        private val activeVmInstance = AtomicReference<StudioEqViewModel?>(null)

        internal fun refreshByokFromExternal() {
            activeVmInstance.get()?.refreshByokConfig()
        }
    }
}
