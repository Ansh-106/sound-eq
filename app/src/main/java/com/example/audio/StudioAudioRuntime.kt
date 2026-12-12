package com.example.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.dsp.AbsoluteSoundManifold1B
import com.example.dsp.AllGenreMusicManifold100M
import com.example.dsp.CentroidBankEngine
import com.example.dsp.CoreTenBandDspEngine
import com.example.dsp.DeviceAcousticManifold100M
import com.example.dsp.DeviceMediaAgent
import com.example.dsp.HardwareDspController
import com.example.dsp.InstrumentPositionDecoder
import com.example.dsp.Master360MotionEngine
import com.example.dsp.PahariMusicManifold100M
import com.example.dsp.PhoneSpeakerManifold5M
import com.example.dsp.SongIqEngine
import java.util.Collections
import com.example.model.AudioEngineDiagnosticSnapshot
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DetectedOutputDevice
import com.example.model.DeviceProfile
import com.example.model.LiveDjFxState
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Lightweight process-wide audio runtime coordinator shared across [StudioAudioService],
 * [MediaSessionTrackListener], [com.example.StudioEqApplication], and [com.example.viewmodel.StudioEqViewModel].
 *
 * Targets < 30 MB foreground RAM and < 15 MB background service RAM on 4 GB RAM devices.
 */
object StudioAudioRuntime {

    val hardwareDsp: HardwareDspController = HardwareDspController().apply {
        onControlStatusChanged = { hasControl ->
            _oemControlLost.value = !hasControl
            _engineDiagnostics.value = buildDiagnosticSnapshot()
        }
    }

    val instrumentDecoder: InstrumentPositionDecoder = InstrumentPositionDecoder()

    @Volatile
    private var bankEngineInstance: CentroidBankEngine? = null

    @Volatile
    private var songIqEngineInstance: SongIqEngine? = null

    @Volatile
    private var coreDspEngineInstance: CoreTenBandDspEngine? = null

    @Volatile
    private var phoneSpeakerManifoldInstance: PhoneSpeakerManifold5M? = null

    @Volatile
    private var deviceManifold100MInstance: DeviceAcousticManifold100M? = null

    @Volatile
    private var pahariManifold100MInstance: PahariMusicManifold100M? = null

    @Volatile
    private var allGenreManifold100MInstance: AllGenreMusicManifold100M? = null

    @Volatile
    private var absoluteManifold1BInstance: AbsoluteSoundManifold1B? = null

    @Volatile
    var activeProfileSnapshot: DeviceProfile = DeviceProfile.defaultFor(AudioTarget.AUTO)
        private set

    @Volatile
    var activeEffectiveTarget: AudioTarget = AudioTarget.PHONE_SPEAKER
        private set

    @Volatile
    var hasHydratedProfile: Boolean = false
        private set

    @Volatile
    var activeBypass: Boolean = false
        private set

    @Volatile
    var activeLoudnessMatchedBypass: Boolean = true
        private set

    @Volatile
    var activeClippingGuard: Boolean = true
        private set

    @Volatile
    var aiAccessEnabled: Boolean = true

    @Volatile
    var aiAutoEqActive: Boolean = true

    @Volatile
    var master360OrbitEnabled: Boolean = true
        private set

    @Volatile
    var masterOrbitMode: MasterOrbitMode = MasterOrbitMode.AI_SMART
        private set

    @Volatile
    var masterOrbitSpeed: Float = 0.55f
        private set

    @Volatile
    var masterOrbitRadius: Float = 0.24f
        private set

    @Volatile
    var aiDrivesOrbitSpeed: Boolean = true
        private set

    @Volatile
    var aiDrivesOrbitRadius: Boolean = true
        private set

    @Volatile
    var aiChoreoShouldRotate: Boolean = false
        private set

    @Volatile
    var aiChoreoPattern: MasterOrbitMode = MasterOrbitMode.STATIC_CENTER
        private set

    @Volatile
    var aiChoreoSpeed: Float = 0.50f
        private set

    @Volatile
    var aiChoreoRadius: Float = 0.22f
        private set

    @Volatile
    var aiTeleportHoldUntilMs: Long = 0L
        private set

    @Volatile
    var teleportSyncPhaseRad: Float = 0f
        private set

    @Volatile
    var isTeleportGlideActive: Boolean = false
        private set

    @Volatile
    var onTeleportPhaseSyncCallback: ((Float) -> Unit)? = null

    @Volatile
    private var teleportStartX: Float = 0.50f

    @Volatile
    private var teleportStartY: Float = 0.50f

    @Volatile
    private var teleportTargetX: Float = 0.50f

    @Volatile
    private var teleportTargetY: Float = 0.50f

    @Volatile
    private var teleportGlideStartMs: Long = 0L

    @Volatile
    var liveMasterX: Float = 0.50f
        private set

    @Volatile
    var liveMasterY: Float = 0.50f
        private set

    @Volatile
    var activeLockedFlowNodes: Set<String> = emptySet()
        private set

    fun updateLockedFlowNodes(locked: Set<String>) {
        activeLockedFlowNodes = locked
        hardwareDsp.updateLockedFlowNodes(locked)
    }

    data class ActiveMotionParameters(
        val shouldMove: Boolean,
        val pattern: MasterOrbitMode,
        val speed: Float,
        val radius: Float
    )

    const val QUIET_PASSAGE_HOLD_MS = 4000L
    const val BLUETOOTH_VIDEO_SWITCH_DEBOUNCE_MS = 350L
    const val BLUETOOTH_ORBIT_TICK_INTERVAL_MS = 220L
    const val TELEPORT_GLIDE_DURATION_MS = 150L
    const val TELEPORT_GLIDE_TICK_MS = 40L

    @Volatile
    private var lastActivePlaybackMs: Long = 0L

    @Volatile
    var onLiveSpectrumFrame: ((FloatArray) -> Unit)? = null

    @Volatile
    var onOutputDeviceChanged: ((DetectedOutputDevice) -> Unit)? = null

    @Volatile
    var onMemoryTrimCallback: ((Int) -> Unit)? = null

    @Volatile
    var onMixerMemoryTrimCallback: ((Int) -> Unit)? = null

    @Volatile
    var onBecomingNoisyCallback: (() -> Unit)? = null

    @Volatile
    var onServiceStopRequestedCallback: (() -> Unit)? = null

    @Volatile
    var onMixerNotificationRefreshCallback: (() -> Unit)? = null

    @Volatile
    var isMixerPlaybackActive: Boolean = false
        private set

    @Volatile
    var activeMixerNotificationSummary: String? = null
        private set

    fun updateMixerPlaybackState(playing: Boolean, summary: String? = null) {
        isMixerPlaybackActive = playing
        activeMixerNotificationSummary = if (playing) summary?.takeIf { it.isNotBlank() } else null
        onMixerNotificationRefreshCallback?.invoke()
    }

    @Volatile
    var bluetoothConnectGrantedOverride: Boolean? = null

    data class RawOutputDescriptor(
        val type: Int,
        val productName: String = "",
        val bluetoothDeviceClass: Int? = null,
        val address: String? = null
    )

    private val a2dpProxyLock = Any()

    @Volatile
    private var a2dpProxy: BluetoothA2dp? = null

    @Volatile
    private var a2dpProxyRequested: Boolean = false

    @Volatile
    private var runtimeReleased: Boolean = false

    @Volatile
    private var isDeviceMonitorRegistered: Boolean = false

    fun isDeviceMonitorActive(): Boolean = isDeviceMonitorRegistered

    @Volatile
    private var monitoredAppContext: Context? = null

    private var runtimeAudioDeviceCallback: AudioDeviceCallback? = null
    private var runtimeRouteBroadcastReceiver: BroadcastReceiver? = null

    private val _currentTrack = MutableStateFlow(MediaTrackInfo())
    val currentTrack: StateFlow<MediaTrackInfo> = _currentTrack.asStateFlow()

    private val _liveDetectedTarget = MutableStateFlow(AudioTarget.PHONE_SPEAKER)
    val liveDetectedTarget: StateFlow<AudioTarget> = _liveDetectedTarget.asStateFlow()

    private val _liveDeviceName = MutableStateFlow("Phone Internal Speaker")
    val liveDeviceName: StateFlow<String> = _liveDeviceName.asStateFlow()

    private val _liveOutputKind = MutableStateFlow(ConnectedOutputKind.PHONE_SPEAKER)
    val liveOutputKind: StateFlow<ConnectedOutputKind> = _liveOutputKind.asStateFlow()

    private val _liveOutputDevice = MutableStateFlow(DetectedOutputDevice())
    val liveOutputDevice: StateFlow<DetectedOutputDevice> = _liveOutputDevice.asStateFlow()

    private val _isAudioActive = MutableStateFlow(false)
    val isAudioActive: StateFlow<Boolean> = _isAudioActive.asStateFlow()

    private val _isScreenInteractive = MutableStateFlow(true)
    val isScreenInteractive: StateFlow<Boolean> = _isScreenInteractive.asStateFlow()

    private val _isUiForeground = MutableStateFlow(true)
    val isUiForeground: StateFlow<Boolean> = _isUiForeground.asStateFlow()

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _isHardwareDspAttached = MutableStateFlow(false)
    val isHardwareDspAttached: StateFlow<Boolean> = _isHardwareDspAttached.asStateFlow()

    private val _dspEngineModeLabel = MutableStateFlow("DynamicsProcessing HAL")
    val dspEngineModeLabel: StateFlow<String> = _dspEngineModeLabel.asStateFlow()

    private val _activeAudioSessionId = MutableStateFlow(0)
    val activeAudioSessionId: StateFlow<Int> = _activeAudioSessionId.asStateFlow()

    private val _oemControlLost = MutableStateFlow(false)
    val oemControlLost: StateFlow<Boolean> = _oemControlLost.asStateFlow()

    private val _engineDiagnostics = MutableStateFlow(hardwareDsp.buildDiagnosticSnapshot())
    val engineDiagnostics: StateFlow<AudioEngineDiagnosticSnapshot> = _engineDiagnostics.asStateFlow()

    private val _liveDjFxState = MutableStateFlow(LiveDjFxState())
    val liveDjFxState: StateFlow<LiveDjFxState> = _liveDjFxState.asStateFlow()

    private val _dolbyAtmosDetected = MutableStateFlow(false)
    val dolbyAtmosDetected: StateFlow<Boolean> = _dolbyAtmosDetected.asStateFlow()

    private val _dolbyAtmosName = MutableStateFlow("None")
    val dolbyAtmosName: StateFlow<String> = _dolbyAtmosName.asStateFlow()

    private val _dolbySynergyEnabled = MutableStateFlow(false)
    val dolbySynergyEnabled: StateFlow<Boolean> = _dolbySynergyEnabled.asStateFlow()

    private val _dolbySynergyAutoEngaged = MutableStateFlow(false)
    val dolbySynergyAutoEngaged: StateFlow<Boolean> = _dolbySynergyAutoEngaged.asStateFlow()

    @Volatile
    private var userManuallyDisabledDolbyAuto: Boolean = false

    @Volatile
    private var lastObservedSystemDolbyOn: Boolean = false

    private val _isLowRamDevice = MutableStateFlow(false)
    val isLowRamDevice: StateFlow<Boolean> = _isLowRamDevice.asStateFlow()

    /** Normalized AudioManager.STREAM_MUSIC volume ratio (0.0f..1.0f), updated reactively on volume/route events. */
    private val _liveMusicVolumeRatio = MutableStateFlow(0.60f)
    val liveMusicVolumeRatio: StateFlow<Float> = _liveMusicVolumeRatio.asStateFlow()

    @Volatile
    private var lastAppliedVolumeContourRatio: Float = 0.60f

    private val ZERO_SPEAKER_LEVELS: List<Float> =
        Collections.unmodifiableList(ArrayList<Float>(SpeakerNode.entries.size).apply {
            repeat(SpeakerNode.entries.size) { add(0f) }
        })
    private val SILENT_SPEAKER_DBS: List<Float> =
        Collections.unmodifiableList(ArrayList<Float>(SpeakerNode.entries.size).apply {
            repeat(SpeakerNode.entries.size) { add(-75f) }
        })

    private val levelPool: Array<ArrayList<Float>> = Array(3) {
        ArrayList<Float>(SpeakerNode.entries.size).apply {
            repeat(SpeakerNode.entries.size) { add(0f) }
        }
    }
    private val levelViews: Array<List<Float>> = Array(3) { idx ->
        Collections.unmodifiableList(levelPool[idx])
    }
    private val dbPool: Array<ArrayList<Float>> = Array(3) {
        ArrayList<Float>(SpeakerNode.entries.size).apply {
            repeat(SpeakerNode.entries.size) { add(-75f) }
        }
    }
    private val dbViews: Array<List<Float>> = Array(3) { idx ->
        Collections.unmodifiableList(dbPool[idx])
    }
    private val ZERO_RTA_BINS: List<Float> =
        Collections.unmodifiableList(ArrayList<Float>(15).apply {
            repeat(15) { add(0f) }
        })
    private val rtaPool: Array<ArrayList<Float>> = Array(3) {
        ArrayList<Float>(15).apply {
            repeat(15) { add(0f) }
        }
    }
    private val rtaViews: Array<List<Float>> = Array(3) { idx ->
        Collections.unmodifiableList(rtaPool[idx])
    }
    private val telemetryPublishLock = Any()
    private var telemetryPoolCursor = 0
    private var rtaPoolCursor = 0
    @Volatile
    private var lastHandledVolumeEventMs: Long = 0L
    @Volatile
    private var lastHandledVolumeRatio: Float = -1f

    private val _masterPeakDb = MutableStateFlow(-75f)
    val masterPeakDb: StateFlow<Float> = _masterPeakDb.asStateFlow()

    private val _speakerLevels = MutableStateFlow(ZERO_SPEAKER_LEVELS)
    val speakerLevels: StateFlow<List<Float>> = _speakerLevels.asStateFlow()

    private val _speakerDbs = MutableStateFlow(SILENT_SPEAKER_DBS)
    val speakerDbs: StateFlow<List<Float>> = _speakerDbs.asStateFlow()

    private val _rtaBins = MutableStateFlow(ZERO_RTA_BINS)
    val rtaBins: StateFlow<List<Float>> = _rtaBins.asStateFlow()

    private val _tileBypassEvent = MutableSharedFlow<Boolean>(extraBufferCapacity = 8)
    val tileBypassEvent: SharedFlow<Boolean> = _tileBypassEvent.asSharedFlow()

    private val _acousticFocusPoint = MutableStateFlow(SpeakerCoordinate(0.5f, 0.5f))
    val acousticFocusPoint: StateFlow<SpeakerCoordinate> = _acousticFocusPoint.asStateFlow()

    private val _liveMasterPosition = MutableStateFlow(SpeakerCoordinate(0.5f, 0.5f))
    val liveMasterPosition: StateFlow<SpeakerCoordinate> = _liveMasterPosition.asStateFlow()

    private val _liveMasterAzimuthDeg = MutableStateFlow(0f)
    val liveMasterAzimuthDeg: StateFlow<Float> = _liveMasterAzimuthDeg.asStateFlow()

    private val _masterMotionDirective = MutableStateFlow("PAUSED • WAITING FOR MUSIC")
    val masterMotionDirective: StateFlow<String> = _masterMotionDirective.asStateFlow()

    private val _masterAiEffectivePattern = MutableStateFlow(MasterOrbitMode.STATIC_CENTER)
    val masterAiEffectivePattern: StateFlow<MasterOrbitMode> = _masterAiEffectivePattern.asStateFlow()

    private val _masterTeleportNonce = MutableStateFlow(0L)
    val masterTeleportNonce: StateFlow<Long> = _masterTeleportNonce.asStateFlow()

    private val _masterTeleportOrigin = MutableStateFlow<SpeakerCoordinate?>(null)
    val masterTeleportOrigin: StateFlow<SpeakerCoordinate?> = _masterTeleportOrigin.asStateFlow()

    private val _coreDspLookupUs = MutableStateFlow(0.0f)
    val coreDspLookupUs: StateFlow<Float> = _coreDspLookupUs.asStateFlow()

    private val _coreDspMappedBytes = MutableStateFlow(0)
    val coreDspMappedBytes: StateFlow<Int> = _coreDspMappedBytes.asStateFlow()

    @Synchronized
    fun getBankEngine(context: Context): CentroidBankEngine {
        val existing = bankEngineInstance
        if (existing != null) return existing
        val dir = File(context.applicationContext.filesDir, "dsp_banks")
        return CentroidBankEngine(dir).also { bankEngineInstance = it }
    }

    @Synchronized
    fun getPhoneSpeakerManifold(context: Context): PhoneSpeakerManifold5M {
        val existing = phoneSpeakerManifoldInstance
        if (existing != null) return existing
        val dir = File(context.applicationContext.filesDir, "dsp_banks")
        return PhoneSpeakerManifold5M(dir).also { phoneSpeakerManifoldInstance = it }
    }

    @Synchronized
    fun getDeviceManifold100M(context: Context): DeviceAcousticManifold100M {
        val existing = deviceManifold100MInstance
        if (existing != null) return existing
        val dir = File(context.applicationContext.filesDir, "dsp_banks")
        return DeviceAcousticManifold100M(dir).also { deviceManifold100MInstance = it }
    }

    @Synchronized
    fun getPahariManifold100M(context: Context): PahariMusicManifold100M {
        val existing = pahariManifold100MInstance
        if (existing != null) return existing
        val dir = File(context.applicationContext.filesDir, "dsp_banks")
        return PahariMusicManifold100M(dir).also { pahariManifold100MInstance = it }
    }

    @Synchronized
    fun getAllGenreManifold100M(context: Context): AllGenreMusicManifold100M {
        val existing = allGenreManifold100MInstance
        if (existing != null) return existing
        val dir = File(context.applicationContext.filesDir, "dsp_banks")
        return AllGenreMusicManifold100M(dir).also { allGenreManifold100MInstance = it }
    }

    @Synchronized
    fun getAbsoluteManifold1B(context: Context): AbsoluteSoundManifold1B {
        val existing = absoluteManifold1BInstance
        if (existing != null) return existing
        val dir = File(context.applicationContext.filesDir, "dsp_banks")
        return AbsoluteSoundManifold1B(
            bankDir = dir,
            pahariManifold = getPahariManifold100M(context),
            allGenreManifold = getAllGenreManifold100M(context)
        ).also { absoluteManifold1BInstance = it }
    }

    @Synchronized
    fun getSongIqEngine(context: Context): SongIqEngine {
        val existing = songIqEngineInstance
        if (existing != null) return existing
        return SongIqEngine(
            bankEngine = getBankEngine(context),
            phoneManifold = getPhoneSpeakerManifold(context),
            pahariManifold = getPahariManifold100M(context),
            allGenreManifold = getAllGenreManifold100M(context),
            absoluteManifold1B = getAbsoluteManifold1B(context)
        ).also { songIqEngineInstance = it }
    }

    @Synchronized
    fun getCoreDspEngine(context: Context): CoreTenBandDspEngine {
        val existing = coreDspEngineInstance
        if (existing != null) {
            existing.ensureInitialized()
            _coreDspMappedBytes.value = existing.mappedTableBytes
            return existing
        }
        val dir = File(context.applicationContext.filesDir, "dsp_banks")
        return CoreTenBandDspEngine(dir).also {
            it.ensureInitialized()
            _coreDspMappedBytes.value = it.mappedTableBytes
            coreDspEngineInstance = it
        }
    }

    internal fun isCoreDspEngineInitializedForTest(): Boolean = coreDspEngineInstance != null

    fun syncCoreDspEngine(
        profile: DeviceProfile,
        bypass: Boolean,
        masterOverride: SpeakerCoordinate? = SpeakerCoordinate(liveMasterX, liveMasterY),
        lockedNodes: Set<String> = activeLockedFlowNodes
    ) {
        val engine = coreDspEngineInstance ?: return
        runCatching {
            engine.configureFromProfile(
                profile = profile,
                bypass = bypass,
                masterOverride = masterOverride,
                lockedNodes = lockedNodes
            )
            _coreDspLookupUs.value = engine.lastLookupLatencyUs
            _coreDspMappedBytes.value = engine.mappedTableBytes
        }
    }

    fun applyHardwareProfile(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        bypass: Boolean,
        clippingGuard: Boolean,
        loudnessMatchedBypass: Boolean = activeLoudnessMatchedBypass,
        audioSessionId: Int = _activeAudioSessionId.value
    ) {
        activeProfileSnapshot = profile
        activeEffectiveTarget = effectiveTarget
        activeBypass = bypass
        activeLoudnessMatchedBypass = loudnessMatchedBypass
        activeClippingGuard = clippingGuard
        hasHydratedProfile = true

        val anchor = profile.speakerPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.50f, 0.50f)
        val isMovingOrbit = !bypass &&
            _isAudioActive.value &&
            resolveActiveMotionParameters(musicPlaying = true).shouldMove
        val mx = if (isMovingOrbit) liveMasterX else anchor.x
        val my = if (isMovingOrbit) liveMasterY else anchor.y
        liveMasterX = mx
        liveMasterY = my
        if (!isMovingOrbit) {
            val prevPos = _liveMasterPosition.value
            if (kotlin.math.abs(mx - prevPos.x) > 0.0005f || kotlin.math.abs(my - prevPos.y) > 0.0005f) {
                _liveMasterPosition.value = SpeakerCoordinate(mx, my)
            }
        }

        StudioEqPipeline.dispatchSynchronizedProfileUpdate(
            profile = profile,
            effectiveTarget = effectiveTarget,
            bypass = bypass,
            clippingGuard = clippingGuard,
            loudnessMatchedBypass = loudnessMatchedBypass,
            audioSessionId = audioSessionId,
            masterX = mx,
            masterY = my,
            lockedNodes = activeLockedFlowNodes
        )
        _isHardwareDspAttached.value = hardwareDsp.isAttached
        _dspEngineModeLabel.value = hardwareDsp.engineModeLabel
        _activeAudioSessionId.value = if (hardwareDsp.isAttached) {
            hardwareDsp.attachedSessionId
        } else {
            audioSessionId.coerceAtLeast(0)
        }
        _oemControlLost.value = hardwareDsp.oemControlLost
        _engineDiagnostics.value = hardwareDsp.buildDiagnosticSnapshot()
        StudioEqPipeline.refreshSnapshotFromRuntime(
            profile = profile,
            effectiveTarget = effectiveTarget,
            bypass = bypass
        )
    }

    /**
     * Hydrates the user's saved EQ profile and true connected output target on cold Background
     * Service startup (e.g. from the Quick Settings Tile or before ViewModel init completes),
     * preventing stale `PHONE_SPEAKER` cuts from being pushed onto Bluetooth or Wired headphones.
     */
    fun hydrateFromStorageIfNeeded(
        context: Context,
        detected: DetectedOutputDevice = _liveOutputDevice.value
    ) {
        if (hasHydratedProfile) {
            // If runtime was never explicitly bound to a non-default target and still sits on the
            // initial PHONE_SPEAKER placeholder while a headphone/BT route is live, align target now.
            if (activeEffectiveTarget == AudioTarget.PHONE_SPEAKER &&
                detected.target != AudioTarget.PHONE_SPEAKER &&
                activeProfileSnapshot.profileName == "Smart Auto-Routing"
            ) {
                activeEffectiveTarget = detected.target
            }
            return
        }
        val appCtx = context.applicationContext ?: context
        val dataDir = File(appCtx.filesDir, "studio_eq_data")
        runCatching {
            val storage = com.example.data.StudioStorageRepository(dataDir)
            val persisted = storage.loadSettings()
            val memory = storage.loadDeviceMemory(persisted.manualDeviceTypeOverrides)
            val preferred = storage.loadPreferredDeviceProfiles(persisted.manualDeviceTypeOverrides)
            val resolvedTarget = if (persisted.activeTarget == AudioTarget.AUTO) {
                detected.target
            } else {
                persisted.activeTarget
            }
            val normalizedDeviceName = DeviceMediaAgent.normalizeDeviceKey(detected.deviceName).take(48)
            val canonicalPreferredKey = "${detected.kind.id}::$normalizedDeviceName"
            val classifiedPreferredKey = "${DeviceMediaAgent.classifyDevice(detected, persisted.manualDeviceTypeOverrides).outputKind.id}::$normalizedDeviceName"
            val matchedPreferredProfile = if (persisted.activeTarget == AudioTarget.AUTO) {
                preferred[canonicalPreferredKey]
                    ?: preferred[classifiedPreferredKey]
                    ?: preferred[detected.deviceName]
                    ?: preferred[detected.deviceName.trim()]
            } else {
                null
            }
            val resolvedProfile = when {
                matchedPreferredProfile != null ->
                    matchedPreferredProfile
                memory.containsKey(resolvedTarget) ->
                    memory[resolvedTarget]!!
                else ->
                    DeviceProfile.defaultForKind(detected.kind, detected.deviceName)
            }
            activeProfileSnapshot = resolvedProfile
            activeEffectiveTarget = resolvedTarget
            activeBypass = persisted.bypass
            activeClippingGuard = persisted.clippingGuard
            activeLoudnessMatchedBypass = persisted.loudnessMatchedBypass
            aiAccessEnabled = persisted.aiAccessEnabled
            aiAutoEqActive = persisted.aiAutoEqEnabled
            hasHydratedProfile = true
        }.onFailure {
            activeEffectiveTarget = detected.target
            activeProfileSnapshot = DeviceProfile.defaultForKind(detected.kind, detected.deviceName)
            hasHydratedProfile = true
        }
    }

    internal fun resetHydrationStateForTest() {
        hasHydratedProfile = false
        activeEffectiveTarget = AudioTarget.PHONE_SPEAKER
        activeProfileSnapshot = DeviceProfile.defaultFor(AudioTarget.AUTO)
        activeBypass = false
    }

    private val tilePersistenceExecutor: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "StudioEqTilePersist").apply { isDaemon = true }
        }
    }

    /**
     * Toggles Studio EQ bypass immediately from the Android Quick Settings Tile (works even if UI isn't open),
     * applies in-memory + hardware DSP bypass synchronously on the calling thread, dispatches
     * [StudioStorageRepository] persistence onto a background thread (zero Main-thread disk I/O),
     * and notifies any live ViewModel collector.
     */
    fun toggleBypassFromTile(context: Context): Boolean {
        val nextBypass = !activeBypass
        activeBypass = nextBypass
        applyHardwareProfile(
            profile = activeProfileSnapshot,
            effectiveTarget = activeEffectiveTarget,
            bypass = nextBypass,
            clippingGuard = activeClippingGuard,
            loudnessMatchedBypass = activeLoudnessMatchedBypass,
            audioSessionId = _activeAudioSessionId.value
        )
        _tileBypassEvent.tryEmit(nextBypass)
        if (nextBypass) clearLiveMeters()

        val dataDir = File(context.applicationContext.filesDir, "studio_eq_data")
        runCatching {
            tilePersistenceExecutor.execute {
                runCatching {
                    val storage = com.example.data.StudioStorageRepository(dataDir)
                    val persisted = storage.loadSettings()
                    storage.saveSettings(persisted.copy(bypass = nextBypass))
                }
            }
        }
        return nextBypass
    }

    /**
     * Switches DSP session dynamically when a music player opens/closes an Android AudioEffect
     * control session (essential for Xiaomi/Vivo/Oppo ROMs that restrict global session 0).
     */
    fun bindAudioSession(sessionId: Int) {
        val safeId = sessionId.coerceAtLeast(0)
        // On Bluetooth output, maintain a stable global mix (session 0) attachment so short Reel/video
        // AudioEffect open/close broadcasts never tear down & recreate DynamicsProcessing.
        if (isBluetoothOutputActive() &&
            hardwareDsp.isAttached &&
            !hardwareDsp.usingLegacyFallback &&
            hardwareDsp.attachedSessionId == 0
        ) {
            return
        }
        if (safeId == _activeAudioSessionId.value && hardwareDsp.isAttached) return
        _activeAudioSessionId.value = safeId
        applyHardwareProfile(
            profile = activeProfileSnapshot,
            effectiveTarget = activeEffectiveTarget,
            bypass = activeBypass,
            clippingGuard = activeClippingGuard,
            audioSessionId = safeId
        )
    }

    /**
     * Applies non-destructive Live DJ FX (Master Filter Sweep, 3-Band Kills, Live 3-Stem Isolators)
     * directly onto the active hardware `DynamicsProcessing` session (Spotify, YouTube Music, or any playing app)
     * without mutating the user's saved [DeviceProfile].
     */
    fun updateLiveDjFx(nextState: LiveDjFxState) {
        val safeSweep = if (nextState.filterSweep.isFinite()) {
            nextState.filterSweep.coerceIn(-1f, 1f)
        } else {
            0f
        }
        val sanitized = nextState.copy(filterSweep = safeSweep)
        _liveDjFxState.value = sanitized
        hardwareDsp.updateLiveDjFxZeroAlloc(sanitized)
        applyHardwareProfile(
            profile = activeProfileSnapshot,
            effectiveTarget = activeEffectiveTarget,
            bypass = activeBypass,
            clippingGuard = activeClippingGuard,
            loudnessMatchedBypass = activeLoudnessMatchedBypass,
            audioSessionId = _activeAudioSessionId.value
        )
    }

    /**
     * Immediately resets all Live DJ FX offsets to neutral (`0.0 dB`) and re-syncs hardware DSP.
     */
    fun resetLiveDjFx() {
        updateLiveDjFx(LiveDjFxState())
    }

    private val LOW_LATENCY_VIDEO_PACKAGES: Set<String> = setOf(
        "com.instagram.android",
        "com.instagram.barcelona",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.google.android.youtube",
        "com.netflix.mediaclient",
        "com.amazon.avod.thirdpartyclient",
        "com.disney.disneyplus",
        "tv.twitch.android.app",
        "com.facebook.katana",
        "com.snapchat.android"
    )

    fun isLowLatencyVideoAppPackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return false
        return LOW_LATENCY_VIDEO_PACKAGES.contains(pkg) ||
            pkg.contains("instagram") ||
            pkg.contains("tiktok") ||
            pkg.contains("musically") ||
            pkg.contains("snapchat")
    }

    val isLowLatencyVideoAppActive: Boolean
        get() = isLowLatencyVideoAppPackage(_currentTrack.value.packageName)

    fun isBluetoothOutputKind(kind: ConnectedOutputKind): Boolean =
        kind == ConnectedOutputKind.BLUETOOTH_HEADPHONES || kind == ConnectedOutputKind.BLUETOOTH_SPEAKER

    fun isBluetoothOutputActive(): Boolean =
        isBluetoothOutputKind(_liveOutputKind.value) ||
            _liveDetectedTarget.value == AudioTarget.BLUETOOTH ||
            activeEffectiveTarget == AudioTarget.BLUETOOTH

    fun isBluetoothVideoPlaybackActive(): Boolean =
        isBluetoothOutputActive() && isLowLatencyVideoAppActive

    /**
     * Returns true when video/Reels playback requires suspending continuous `[FLOW]` 360° orbit modulation
     * (when Studio EQ is backgrounded during any video/Reels app OR whenever outputting over Bluetooth during video/Reels playback).
     * Hardware EQ, Per-App Auto Profiles, and Sound Separation remain 100% active at < 4 ms latency.
     */
    fun shouldUseZeroJitterVideoSyncMode(): Boolean =
        isLowLatencyVideoAppActive && (!_isUiForeground.value || isBluetoothOutputActive())

    fun updateTrack(info: MediaTrackInfo) {
        _currentTrack.value = info
    }

    fun updateDetectedOutput(
        target: AudioTarget,
        deviceName: String,
        kind: ConnectedOutputKind = ConnectedOutputKind.fromTargetAndName(target, deviceName),
        rawType: Int = defaultRawTypeForKind(kind),
        bluetoothDeviceClass: Int? = null
    ): DetectedOutputDevice {
        val detected = DetectedOutputDevice(
            target = target,
            deviceName = deviceName,
            kind = kind,
            rawType = rawType,
            bluetoothDeviceClass = bluetoothDeviceClass
        )
        _liveDetectedTarget.value = target
        _liveDeviceName.value = deviceName
        _liveOutputKind.value = kind
        _liveOutputDevice.value = detected
        hardwareDsp.isBluetoothEarbudsRoute = (kind == ConnectedOutputKind.BLUETOOTH_HEADPHONES)
        hardwareDsp.isBluetoothOutputRoute = isBluetoothOutputKind(kind) || target == AudioTarget.BLUETOOTH
        onOutputDeviceChanged?.invoke(detected)
        return detected
    }

    fun updateDetectedOutput(detected: DetectedOutputDevice): DetectedOutputDevice =
        updateDetectedOutput(
            target = detected.target,
            deviceName = detected.deviceName,
            kind = detected.kind,
            rawType = detected.rawType,
            bluetoothDeviceClass = detected.bluetoothDeviceClass
        )

    private fun defaultRawTypeForKind(kind: ConnectedOutputKind): Int = when (kind) {
        ConnectedOutputKind.USB_DAC -> AudioDeviceInfo.TYPE_USB_HEADSET
        ConnectedOutputKind.WIRED_HEADPHONES -> AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        ConnectedOutputKind.BLUETOOTH_HEADPHONES -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        ConnectedOutputKind.BLUETOOTH_SPEAKER -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioDeviceInfo.TYPE_BLE_SPEAKER
        } else {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        }
        ConnectedOutputKind.PHONE_SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    }

    /**
     * Clean, non-crashing check for `BLUETOOTH_CONNECT` (Android 12+ / API 31+).
     * On API <= 30, standard install-time `BLUETOOTH` permission suffices.
     */
    fun hasBluetoothConnectPermission(context: Context? = monitoredAppContext): Boolean {
        bluetoothConnectGrantedOverride?.let { return it }
        if (context == null) return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    private fun ensureA2dpProfileProxyAsync(context: Context) {
        if (!hasBluetoothConnectPermission(context)) return
        synchronized(a2dpProxyLock) {
            if (runtimeReleased || a2dpProxy != null || a2dpProxyRequested) return
            a2dpProxyRequested = true
        }
        val appCtx = context.applicationContext ?: context
        val adapter = runCatching {
            appCtx.getSystemService(BluetoothManager::class.java)?.adapter
        }.getOrNull()
        if (adapter == null) {
            synchronized(a2dpProxyLock) {
                a2dpProxyRequested = false
            }
            return
        }
        val started = runCatching {
            adapter.getProfileProxy(
                appCtx,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                        if (profile == BluetoothProfile.A2DP && proxy is BluetoothA2dp) {
                            val closeStaleProxy = synchronized(a2dpProxyLock) {
                                if (runtimeReleased) {
                                    true
                                } else {
                                    a2dpProxy = proxy
                                    false
                                }
                            }
                            if (closeStaleProxy) {
                                runCatching {
                                    adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy)
                                }
                            } else {
                                refreshDetectedOutputFromSystem(monitoredAppContext ?: appCtx)
                            }
                        }
                    }

                    override fun onServiceDisconnected(profile: Int) {
                        if (profile == BluetoothProfile.A2DP) {
                            synchronized(a2dpProxyLock) {
                                a2dpProxy = null
                                a2dpProxyRequested = false
                            }
                        }
                    }
                },
                BluetoothProfile.A2DP
            )
        }.getOrDefault(false)
        if (!started) {
            synchronized(a2dpProxyLock) {
                a2dpProxyRequested = false
            }
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun onA2dpProxyConnectedForTest(
        proxy: BluetoothA2dp?,
        onCloseImmediate: () -> Unit
    ): Boolean {
        val shouldClose = synchronized(a2dpProxyLock) {
            if (runtimeReleased) {
                true
            } else {
                a2dpProxy = proxy
                false
            }
        }
        if (shouldClose) {
            onCloseImmediate()
            return false
        }
        return true
    }

    @androidx.annotation.VisibleForTesting
    internal fun resetRuntimeReleasedForTest() {
        synchronized(a2dpProxyLock) {
            runtimeReleased = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun queryBluetoothDeviceDetailsSafely(
        context: Context?,
        candidateName: String?,
        candidateAddress: String? = null
    ): Pair<String?, Int?> {
        if (!hasBluetoothConnectPermission(context) || context == null) return null to null
        return runCatching {
            ensureA2dpProfileProxyAsync(context)
            // Query ONLY actively connected A2DP devices via BluetoothA2dp proxy.
            // Never call BluetoothManager.getConnectedDevices(A2DP) (throws IllegalArgumentException)
            // and never fall back to arbitrary bondedDevices.
            val currentProxy = synchronized(a2dpProxyLock) { a2dpProxy }
            val connectedA2dp = runCatching { currentProxy?.connectedDevices }
                .getOrNull()
                .orEmpty()
            if (connectedA2dp.isEmpty()) return@runCatching null to null

            val targetAddr = candidateAddress?.trim()?.takeIf { it.isNotBlank() }
            val targetName = candidateName?.trim()?.lowercase().orEmpty()
            val hasMeaningfulTargetName = targetName.isNotEmpty() &&
                DeviceMediaAgent.stripGenericAudioStopWords(targetName).isNotEmpty()

            val matchedDevice = when {
                targetAddr != null -> connectedA2dp.firstOrNull { dev ->
                    dev.address?.equals(targetAddr, ignoreCase = true) == true
                } ?: if (hasMeaningfulTargetName) {
                    connectedA2dp.firstOrNull { dev ->
                        val n = dev.name?.trim()?.lowercase().orEmpty()
                        n.isNotEmpty() && (n == targetName || n.contains(targetName) || targetName.contains(n))
                    }
                } else if (connectedA2dp.size == 1) {
                    connectedA2dp.first()
                } else {
                    null
                }
                hasMeaningfulTargetName -> connectedA2dp.firstOrNull { dev ->
                    val n = dev.name?.trim()?.lowercase().orEmpty()
                    n.isNotEmpty() && (n == targetName || n.contains(targetName) || targetName.contains(n))
                }
                connectedA2dp.size == 1 -> connectedA2dp.first()
                else -> connectedA2dp.firstOrNull { !it.name.isNullOrBlank() }
            }
            val resolvedName = matchedDevice?.name?.trim()?.takeIf { it.isNotBlank() }
            val resolvedClass = runCatching { matchedDevice?.bluetoothClass?.deviceClass }.getOrNull()
            resolvedName to resolvedClass
        }.getOrDefault(null to null)
    }

    private fun cleanHardwareProductName(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        // On some Android OEM HALs, built-in speaker or generic routes report Build.MODEL as productName
        if (trimmed.equals(Build.MODEL, ignoreCase = true) ||
            trimmed.equals(Build.DEVICE, ignoreCase = true) ||
            trimmed.equals("Phone", ignoreCase = true)
        ) {
            return null
        }
        return trimmed
    }

    /**
     * Evaluates active output routes in exact priority order:
     * 1. USB-C / USB DAC (`TYPE_USB_HEADSET`, `TYPE_USB_DEVICE`, `TYPE_USB_ACCESSORY`)
     * 2. Wired Headphones / Aux (`TYPE_WIRED_HEADPHONES`, `TYPE_WIRED_HEADSET`, `TYPE_LINE_ANALOG`, `TYPE_LINE_DIGITAL`, `TYPE_AUX_LINE`)
     * 3. Bluetooth Audio (`TYPE_BLUETOOTH_A2DP`, `TYPE_BLE_HEADSET`, `TYPE_BLE_SPEAKER`, `TYPE_HEARING_AID`)
     *    distinguishing BT Headphones/Earbuds vs BT Speaker via `TYPE_BLE_SPEAKER` and productName keywords
     * 4. Phone Internal Speaker (`TYPE_BUILTIN_SPEAKER`)
     */
    fun resolvePrimaryOutputFromDescriptors(
        descriptors: List<RawOutputDescriptor>,
        context: Context? = monitoredAppContext
    ): DetectedOutputDevice {
        // 1. USB-C / USB DAC
        val usbDac = descriptors.firstOrNull { dev ->
            dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                dev.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
        if (usbDac != null) {
            val name = cleanHardwareProductName(usbDac.productName) ?: "USB-C / USB DAC"
            return DetectedOutputDevice(
                target = AudioTarget.WIRED_USB,
                deviceName = name,
                kind = ConnectedOutputKind.USB_DAC,
                rawType = usbDac.type
            )
        }

        // 2. Wired Headphones / Aux
        val wired = descriptors.firstOrNull { dev ->
            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_LINE_ANALOG ||
                dev.type == AudioDeviceInfo.TYPE_LINE_DIGITAL ||
                dev.type == AudioDeviceInfo.TYPE_AUX_LINE
        }
        if (wired != null) {
            val name = cleanHardwareProductName(wired.productName) ?: "Wired Headphones / Aux"
            return DetectedOutputDevice(
                target = AudioTarget.WIRED_USB,
                deviceName = name,
                kind = ConnectedOutputKind.WIRED_HEADPHONES,
                rawType = wired.type
            )
        }

        // 3. Bluetooth Audio (manual/speaker-first/car-tightened/TWS fallback via DeviceMediaAgent)
        val bt = descriptors.firstOrNull { dev ->
            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_HEARING_AID ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
        if (bt != null) {
            val btPermitted = hasBluetoothConnectPermission(context)
            val hwName = cleanHardwareProductName(bt.productName)
            val (btSysName, btSysClass) = queryBluetoothDeviceDetailsSafely(context, hwName, bt.address)
            val rawCleanName = when {
                hwName != null && DeviceMediaAgent.stripGenericAudioStopWords(hwName.lowercase()).isNotEmpty() -> hwName
                !btSysName.isNullOrBlank() -> btSysName
                else -> hwName
            }
            val effectiveBtClass = bt.bluetoothDeviceClass ?: btSysClass
            val preDetected = DetectedOutputDevice(
                target = AudioTarget.BLUETOOTH,
                deviceName = rawCleanName.orEmpty(),
                kind = ConnectedOutputKind.BLUETOOTH_HEADPHONES,
                rawType = bt.type,
                bluetoothDeviceClass = effectiveBtClass
            )
            val classification = DeviceMediaAgent.classifyDevice(preDetected)
            val displayLabel = if (btPermitted && !rawCleanName.isNullOrBlank()) {
                rawCleanName
            } else if (!btPermitted) {
                "Bluetooth Audio"
            } else if (classification.outputKind == ConnectedOutputKind.BLUETOOTH_SPEAKER) {
                "Bluetooth Speaker"
            } else {
                "Bluetooth Audio"
            }
            return DetectedOutputDevice(
                target = AudioTarget.BLUETOOTH,
                deviceName = displayLabel,
                kind = classification.outputKind,
                rawType = bt.type,
                bluetoothDeviceClass = effectiveBtClass
            )
        }

        // 4. Phone Internal Speaker
        return DetectedOutputDevice(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker",
            kind = ConnectedOutputKind.PHONE_SPEAKER,
            rawType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        )
    }

    fun detectPrimaryOutputDetails(
        outputs: Array<AudioDeviceInfo>,
        context: Context? = monitoredAppContext
    ): DetectedOutputDevice {
        val descriptors = outputs.map { dev ->
            val pName = runCatching { dev.productName?.toString().orEmpty() }.getOrDefault("")
            val addr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { dev.address.takeIf { it.isNotBlank() } }.getOrNull()
            } else {
                null
            }
            RawOutputDescriptor(type = dev.type, productName = pName, address = addr)
        }
        return resolvePrimaryOutputFromDescriptors(descriptors, context)
    }

    @Synchronized
    fun registerRealTimeDeviceMonitor(context: Context, refreshNow: Boolean = true) {
        val appCtx = context.applicationContext
        monitoredAppContext = appCtx
        synchronized(a2dpProxyLock) {
            runtimeReleased = false
        }
        if (isDeviceMonitorRegistered) {
            if (refreshNow) refreshDetectedOutputFromSystem(appCtx)
            return
        }
        runCatching {
            val handler = Handler(Looper.getMainLooper())
            val callback = runtimeAudioDeviceCallback ?: object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    refreshDetectedOutputFromSystem(monitoredAppContext)
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    refreshDetectedOutputFromSystem(monitoredAppContext)
                }
            }.also { runtimeAudioDeviceCallback = it }

            val receiver = runtimeRouteBroadcastReceiver ?: object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    when (intent?.action) {
                        ACTION_VOLUME_CHANGED -> handleSystemVolumeChanged(ctx ?: monitoredAppContext)
                        AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                            onBecomingNoisyCallback?.invoke()
                            refreshDetectedOutputFromSystem(ctx ?: monitoredAppContext)
                        }
                        else -> refreshDetectedOutputFromSystem(ctx ?: monitoredAppContext)
                    }
                }
            }.also { runtimeRouteBroadcastReceiver = it }

            val am = appCtx.getSystemService(AudioManager::class.java)
            am?.registerAudioDeviceCallback(callback, handler)
            val filter = IntentFilter().apply {
                addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                addAction(AudioManager.ACTION_HEADSET_PLUG)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
                addAction(ACTION_VOLUME_CHANGED)
            }
            ContextCompat.registerReceiver(
                appCtx,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isDeviceMonitorRegistered = true
        }
        if (refreshNow) {
            refreshDetectedOutputFromSystem(appCtx)
        }
    }

    @SuppressLint("NewApi")
    fun queryActiveMediaOutputDevices(am: AudioManager): Array<AudioDeviceInfo> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val mediaAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val activeMedia = runCatching {
                am.getAudioDevicesForAttributes(mediaAttrs)
            }.getOrNull()
            if (!activeMedia.isNullOrEmpty()) {
                return activeMedia.toTypedArray()
            }
        }
        return runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrNull()
            ?: emptyArray()
    }

    const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"

    fun refreshMusicVolumeRatio(context: Context? = monitoredAppContext): Float {
        val ctx = context ?: monitoredAppContext
        val am = ctx?.getSystemService(AudioManager::class.java) ?: return _liveMusicVolumeRatio.value
        val maxVol = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        if (maxVol <= 0) return _liveMusicVolumeRatio.value
        val curVol = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        if (curVol < 0) return _liveMusicVolumeRatio.value
        val ratio = (curVol.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
        _liveMusicVolumeRatio.value = ratio
        hardwareDsp.currentMusicVolumeRatio = ratio
        return ratio
    }

    fun setMusicVolumeRatioForTest(ratio: Float) {
        val clamped = if (ratio.isFinite()) ratio.coerceIn(0f, 1f) else 0.60f
        _liveMusicVolumeRatio.value = clamped
        hardwareDsp.currentMusicVolumeRatio = clamped
        lastAppliedVolumeContourRatio = clamped
    }

    fun handleSystemVolumeChanged(context: Context? = monitoredAppContext) {
        val prev = lastAppliedVolumeContourRatio
        val next = refreshMusicVolumeRatio(context)
        val nowMs = android.os.SystemClock.uptimeMillis()
        if (kotlin.math.abs(next - lastHandledVolumeRatio) < 0.002f &&
            (nowMs - lastHandledVolumeEventMs) in 0L..120L
        ) {
            return
        }
        lastHandledVolumeRatio = next
        lastHandledVolumeEventMs = nowMs
        val prevTier = volumeContourTier(prev)
        val nextTier = volumeContourTier(next)
        val movedInActiveContour = (nextTier != 1 || prevTier != 1) && kotlin.math.abs(next - prev) >= 0.04f
        if ((prevTier != nextTier || movedInActiveContour) && hardwareDsp.isAttached && !activeBypass) {
            lastAppliedVolumeContourRatio = next
            applyHardwareProfile(
                profile = activeProfileSnapshot,
                effectiveTarget = activeEffectiveTarget,
                bypass = activeBypass,
                clippingGuard = activeClippingGuard,
                audioSessionId = _activeAudioSessionId.value
            )
        } else if (prevTier == 1 && nextTier == 1) {
            lastAppliedVolumeContourRatio = next
        }
    }

    private fun volumeContourTier(ratio: Float): Int = when {
        ratio < 0.35f -> 0
        ratio > 0.85f -> 2
        else -> 1
    }

    fun refreshDetectedOutputFromSystem(context: Context? = monitoredAppContext): DetectedOutputDevice {
        val ctx = context ?: monitoredAppContext
        refreshMusicVolumeRatio(ctx)
        val am = ctx?.getSystemService(AudioManager::class.java)
        if (am == null) {
            return _liveOutputDevice.value
        }
        val outputs = queryActiveMediaOutputDevices(am)
        val detected = detectPrimaryOutputDetails(outputs, ctx)
        return updateDetectedOutput(detected)
    }

    /**
     * Simulates an instantaneous hardware output device switch (for unit testing and diagnostics),
     * running the exact 4-tier priority classifier and notifying listeners immediately.
     */
    fun simulateOutputRoute(
        type: Int,
        productName: String = "",
        context: Context? = monitoredAppContext,
        bluetoothDeviceClass: Int? = null
    ): DetectedOutputDevice {
        val detected = resolvePrimaryOutputFromDescriptors(
            descriptors = listOf(
                RawOutputDescriptor(
                    type = type,
                    productName = productName,
                    bluetoothDeviceClass = bluetoothDeviceClass
                )
            ),
            context = context
        )
        return updateDetectedOutput(detected)
    }

    fun simulateOutputRoutes(
        descriptors: List<RawOutputDescriptor>,
        context: Context? = monitoredAppContext
    ): DetectedOutputDevice {
        val detected = resolvePrimaryOutputFromDescriptors(descriptors = descriptors, context = context)
        return updateDetectedOutput(detected)
    }

    fun refreshDolbyAtmosState(context: Context? = null): Pair<Boolean, String> {
        // Keep user's manual dolbySynergyAutoEnabled switch untouched, but do NOT auto-enable/detect
        // Dolby spatial stacking during Bluetooth video/Reels playback so A/V latency stays minimal.
        if (isBluetoothVideoPlaybackActive() && !hardwareDsp.dolbySynergyAutoEnabled) {
            _dolbyAtmosDetected.value = false
            _dolbyAtmosName.value = "Paused for BT Video Sync"
            _dolbySynergyEnabled.value = false
            _dolbySynergyAutoEngaged.value = false
            _dspEngineModeLabel.value = hardwareDsp.engineModeLabel
            _engineDiagnostics.value = hardwareDsp.buildDiagnosticSnapshot()
            return false to "Paused for BT Video Sync"
        }
        val (detected, name) = hardwareDsp.detectDolbyAtmosOrSpatializer(context)
        var synergyToggledBySystem = false

        if (detected) {
            // Fresh phone Dolby Atmos OFF -> ON transition clears any prior manual OFF override
            // so turning phone Dolby Atmos ON always auto-engages Dolby Atmos Synergy.
            if (!lastObservedSystemDolbyOn) {
                userManuallyDisabledDolbyAuto = false
            }
            if (!userManuallyDisabledDolbyAuto && !hardwareDsp.dolbySynergyAutoEnabled) {
                hardwareDsp.dolbySynergyAutoEnabled = true
                _dolbySynergyAutoEngaged.value = true
                synergyToggledBySystem = true
            }
        } else {
            userManuallyDisabledDolbyAuto = false
            if (_dolbySynergyAutoEngaged.value && hardwareDsp.dolbySynergyAutoEnabled) {
                // Phone Dolby Atmos turned OFF -> automatically unlock Full Studio EQ mode!
                hardwareDsp.dolbySynergyAutoEnabled = false
                _dolbySynergyAutoEngaged.value = false
                synergyToggledBySystem = true
            } else if (!hardwareDsp.dolbySynergyAutoEnabled) {
                _dolbySynergyAutoEngaged.value = false
            }
        }

        lastObservedSystemDolbyOn = detected
        _dolbyAtmosDetected.value = detected
        _dolbyAtmosName.value = name
        _dolbySynergyEnabled.value = hardwareDsp.dolbySynergyAutoEnabled
        _dspEngineModeLabel.value = hardwareDsp.engineModeLabel
        _engineDiagnostics.value = hardwareDsp.buildDiagnosticSnapshot()

        if (synergyToggledBySystem && hardwareDsp.isAttached) {
            applyHardwareProfile(
                profile = activeProfileSnapshot,
                effectiveTarget = activeEffectiveTarget,
                bypass = activeBypass,
                clippingGuard = activeClippingGuard,
                audioSessionId = _activeAudioSessionId.value
            )
        }
        return detected to name
    }

    fun setDolbySynergyAuto(enabled: Boolean, context: Context? = null) {
        if (!enabled) {
            userManuallyDisabledDolbyAuto = _dolbyAtmosDetected.value || lastObservedSystemDolbyOn
            _dolbySynergyAutoEngaged.value = false
        } else {
            userManuallyDisabledDolbyAuto = false
            // Explicit manual ON stays enabled even if phone Dolby Atmos is currently OFF
            _dolbySynergyAutoEngaged.value = false
        }
        hardwareDsp.dolbySynergyAutoEnabled = enabled
        _dolbySynergyEnabled.value = enabled
        refreshDolbyAtmosState(context)
        if (hardwareDsp.isAttached) {
            applyHardwareProfile(
                profile = activeProfileSnapshot,
                effectiveTarget = activeEffectiveTarget,
                bypass = activeBypass,
                clippingGuard = activeClippingGuard,
                audioSessionId = _activeAudioSessionId.value
            )
        }
    }

    fun resetDolbyAutoSyncState() {
        userManuallyDisabledDolbyAuto = false
        lastObservedSystemDolbyOn = false
        _dolbySynergyAutoEngaged.value = false
        _dolbySynergyEnabled.value = hardwareDsp.dolbySynergyAutoEnabled
    }

    fun updateAudioActive(active: Boolean) {
        if (active) {
            lastActivePlaybackMs = android.os.SystemClock.uptimeMillis()
        } else {
            lastActivePlaybackMs = 0L
        }
        _isAudioActive.value = active
        if (!active) clearLiveMeters()
    }

    /**
     * 4.0s Quiet-Passage Hold (`QUIET_PASSAGE_HOLD_MS = 4000L`):
     * Holds active playback & DSP state across brief pauses, beat drops, or quiet intros (< 4.0s)
     * so audio never cuts out or resets to flat before genuine silence sleep (>= 4.0s).
     */
    fun evaluateQuietPassageHold(
        rawAudioActive: Boolean,
        nowMs: Long = android.os.SystemClock.uptimeMillis()
    ): Boolean {
        if (rawAudioActive) {
            lastActivePlaybackMs = nowMs
            _isAudioActive.value = true
            return true
        }
        val elapsedSilenceMs = if (lastActivePlaybackMs > 0L && nowMs >= lastActivePlaybackMs) {
            nowMs - lastActivePlaybackMs
        } else {
            Long.MAX_VALUE
        }
        val heldActive = elapsedSilenceMs < QUIET_PASSAGE_HOLD_MS
        if (!heldActive) {
            _isAudioActive.value = false
            clearLiveMeters()
        } else if (!_isAudioActive.value) {
            _isAudioActive.value = true
        }
        return heldActive
    }

    fun updateScreenInteractive(interactive: Boolean) {
        _isScreenInteractive.value = interactive
        if (!interactive) clearLiveMeters()
    }

    fun updateUiForeground(foreground: Boolean) {
        _isUiForeground.value = foreground
        if (!foreground) clearLiveMeters()
    }

    fun updateServiceRunning(running: Boolean) {
        if (running) {
            synchronized(a2dpProxyLock) {
                runtimeReleased = false
            }
        }
        _isServiceRunning.value = running
    }

    fun updateLowRamDevice(isLowRam: Boolean) {
        _isLowRamDevice.value = isLowRam
    }

    /**
     * Responds to [ComponentCallbacks2.onTrimMemory] under Android 17 App Memory Limits by
     * immediately dropping UI meter buffers and idle cooldown/history state. Clean read-only
     * OS-page-cached LUT/manifold readers remain open on `TRIM_MEMORY_UI_HIDDEN` (the kernel
     * reclaims clean read-only `mmap` pages automatically without fd churn) and are only closed
     * under severe `TRIM_MEMORY_COMPLETE` pressure or in [releaseHardwareAndBanks].
     */
    fun onMemoryPressure(level: Int) {
        clearLiveMeters()
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            songIqEngineInstance?.resetShiftHistory()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            runCatching { pahariManifold100MInstance?.close() }
            runCatching { allGenreManifold100MInstance?.close() }
            runCatching { deviceManifold100MInstance?.close() }
            runCatching { phoneSpeakerManifoldInstance?.close() }
            runCatching { absoluteManifold1BInstance?.close() }
        }
        onMemoryTrimCallback?.invoke(level)
        onMixerMemoryTrimCallback?.invoke(level)
    }

    @Volatile
    var lastSpectralCentroidHz: Float = 1850f
        private set

    @Volatile
    var lastDynamicRangeDb: Float = 9.5f
        private set

    fun publishTelemetry(
        peakDb: Float,
        levels: FloatArray,
        dbs: FloatArray,
        fft7: FloatArray,
        focusX: Float = 0.5f,
        focusY: Float = 0.5f,
        rta15: FloatArray? = null,
        spectralCentroidHz: Float = Float.NaN,
        dynamicRangeDb: Float = Float.NaN
    ) {
        if (spectralCentroidHz.isFinite() && spectralCentroidHz > 20f) {
            lastSpectralCentroidHz = spectralCentroidHz.coerceIn(60f, 18000f)
        }
        if (dynamicRangeDb.isFinite() && dynamicRangeDb > 0f) {
            lastDynamicRangeDb = dynamicRangeDb.coerceIn(2.0f, 24.0f)
        }
        _masterPeakDb.value = if (peakDb.isFinite()) peakDb else -75f
        var hasFftEnergy = false
        for (i in 0 until fft7.size) {
            val v = fft7[i]
            if (v.isFinite() && v > 0.05f) {
                hasFftEnergy = true
                break
            }
        }
        val hasLiveSignal = _isAudioActive.value || hasFftEnergy
        if (_isUiForeground.value && _isScreenInteractive.value) {
            synchronized(telemetryPublishLock) {
                val slotIdx = telemetryPoolCursor
                telemetryPoolCursor = (telemetryPoolCursor + 1) % 3
                val dstLevels = levelPool[slotIdx]
                val dstDbs = dbPool[slotIdx]
                val count = minOf(SpeakerNode.entries.size, levels.size, dbs.size)
                for (i in 0 until count) {
                    dstLevels[i] = levels[i]
                    dstDbs[i] = dbs[i]
                }
                _speakerLevels.value = levelViews[slotIdx]
                _speakerDbs.value = dbViews[slotIdx]
                if (rta15 != null && hasLiveSignal) {
                    val rtaSlot = rtaPoolCursor
                    rtaPoolCursor = (rtaPoolCursor + 1) % 3
                    val dstRta = rtaPool[rtaSlot]
                    val rtaCount = minOf(15, rta15.size)
                    for (i in 0 until rtaCount) {
                        val v = rta15[i]
                        dstRta[i] = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
                    }
                    _rtaBins.value = rtaViews[rtaSlot]
                } else if (!hasLiveSignal) {
                    _rtaBins.value = ZERO_RTA_BINS
                }
            }
            val safeX = if (focusX.isFinite()) focusX.coerceIn(0.10f, 0.90f) else 0.5f
            val safeY = if (focusY.isFinite()) focusY.coerceIn(0.10f, 0.90f) else 0.5f
            val prevFocus = _acousticFocusPoint.value
            if (kotlin.math.abs(safeX - prevFocus.x) > 0.002f || kotlin.math.abs(safeY - prevFocus.y) > 0.002f) {
                _acousticFocusPoint.value = SpeakerCoordinate(safeX, safeY)
            }
        }
        if (aiAccessEnabled && aiAutoEqActive && _isScreenInteractive.value && hasLiveSignal) {
            onLiveSpectrumFrame?.invoke(fft7)
        }
    }

    fun configureMaster360Orbit(
        enabled: Boolean,
        mode: MasterOrbitMode,
        speed: Float,
        radius: Float,
        aiDrivesSpeed: Boolean = aiDrivesOrbitSpeed,
        aiDrivesRadius: Boolean = aiDrivesOrbitRadius
    ) {
        master360OrbitEnabled = enabled
        masterOrbitMode = mode
        masterOrbitSpeed = if (speed.isFinite()) speed.coerceIn(0.15f, 1.50f) else 0.55f
        masterOrbitRadius = if (radius.isFinite()) radius.coerceIn(0.08f, 0.34f) else 0.24f
        aiDrivesOrbitSpeed = aiDrivesSpeed
        aiDrivesOrbitRadius = aiDrivesRadius
        if (!enabled || mode == MasterOrbitMode.STATIC_CENTER) {
            aiTeleportHoldUntilMs = 0L
            _masterMotionDirective.value = "CENTER FIXED"
            val anchor = activeProfileSnapshot.speakerPositions[SpeakerNode.MASTER.key]
                ?: SpeakerCoordinate(0.50f, 0.50f)
            updateLiveMasterPosition(anchor.x, anchor.y, applyHardwareDsp = true)
        } else if (!_isAudioActive.value) {
            _masterMotionDirective.value = "PAUSED • WAITING FOR MUSIC"
        } else if (mode != MasterOrbitMode.AI_SMART) {
            _masterMotionDirective.value = "${mode.label.uppercase()} • LIVE"
        }
    }

    /**
     * Applies a trained AI choreography decision from [Master360MotionEngine] / [SongIqEngine].
     * Strictly playback-gated: when no song is playing, MASTER stays calm at anchor (`0% CPU`).
     * When playing, either holds rock-solid center (vocals/podcasts), glides smoothly, or executes
     * an instantaneous **AI TELEPORT** jump on song drops & mid-song shifts!
     */
    private fun computeLandingPhaseRad(dx: Float, dy: Float): Float {
        if (kotlin.math.hypot(dx, dy) < 0.001f) return 0f
        var angle = kotlin.math.atan2(dx.toDouble(), (-dy).toDouble()).toFloat()
        val twoPi = (2.0 * kotlin.math.PI).toFloat()
        if (angle < 0f) angle += twoPi
        return angle.coerceIn(0f, twoPi)
    }

    /**
     * Advances the active 150 ms smooth teleport glide toward `(teleportTargetX, teleportTargetY)`.
     * Zero allocations per tick. Returns `true` while gliding, `false` when landed/inactive.
     */
    fun stepTeleportGlideZeroAlloc(nowMs: Long = android.os.SystemClock.uptimeMillis()): Boolean {
        if (!isTeleportGlideActive) return false
        val elapsed = (nowMs - teleportGlideStartMs).coerceAtLeast(0L)
        val rawT = (elapsed.toFloat() / TELEPORT_GLIDE_DURATION_MS.toFloat()).coerceIn(0.25f, 1f)
        if (rawT >= 1f) {
            isTeleportGlideActive = false
            updateLiveMasterPosition(teleportTargetX, teleportTargetY, applyHardwareDsp = true)
            return false
        }
        val nextX = teleportStartX + (teleportTargetX - teleportStartX) * rawT
        val nextY = teleportStartY + (teleportTargetY - teleportStartY) * rawT
        updateLiveMasterPosition(nextX, nextY, applyHardwareDsp = true)
        return true
    }

    fun applyAiMasterChoreography(
        decision: Master360MotionEngine.AiMasterChoreographyDecision,
        isAudioActive: Boolean = _isAudioActive.value,
        glideAsync: Boolean = _isServiceRunning.value || isOrbitLoopActive
    ) {
        aiChoreoShouldRotate = decision.shouldRotate
        aiChoreoPattern = decision.effectivePattern
        if (aiDrivesOrbitSpeed) {
            aiChoreoSpeed = decision.recommendedSpeed.coerceIn(0.15f, 1.50f)
        }
        if (aiDrivesOrbitRadius) {
            aiChoreoRadius = decision.recommendedRadius.coerceIn(0.08f, 0.34f)
        }
        _masterAiEffectivePattern.value = decision.effectivePattern

        if (!isAudioActive || activeBypass) {
            aiTeleportHoldUntilMs = 0L
            isTeleportGlideActive = false
            _masterMotionDirective.value = if (activeBypass) "BYPASSED" else "PAUSED • WAITING FOR MUSIC"
            val anchor = activeProfileSnapshot.speakerPositions[SpeakerNode.MASTER.key]
                ?: SpeakerCoordinate(0.50f, 0.50f)
            updateLiveMasterPosition(anchor.x, anchor.y, applyHardwareDsp = !activeBypass)
            return
        }

        if (!master360OrbitEnabled || masterOrbitMode != MasterOrbitMode.AI_SMART) {
            return
        }

        if (isBluetoothVideoPlaybackActive()) {
            aiTeleportHoldUntilMs = 0L
            isTeleportGlideActive = false
            _masterMotionDirective.value = "BT VIDEO SYNC • PAUSED"
            val anchor = activeProfileSnapshot.speakerPositions[SpeakerNode.MASTER.key]
                ?: SpeakerCoordinate(0.50f, 0.50f)
            updateLiveMasterPosition(anchor.x, anchor.y, applyHardwareDsp = true)
            return
        }

        _masterMotionDirective.value = decision.directiveLabel

        if (decision.shouldTeleport && decision.teleportTarget != null) {
            val origin = _liveMasterPosition.value
            val target = decision.teleportTarget
            val anchor = activeProfileSnapshot.speakerPositions[SpeakerNode.MASTER.key]
                ?: SpeakerCoordinate(0.50f, 0.50f)
            val landingPhase = computeLandingPhaseRad(target.x - anchor.x, target.y - anchor.y)
            teleportSyncPhaseRad = landingPhase
            onTeleportPhaseSyncCallback?.invoke(landingPhase)

            _masterTeleportOrigin.value = origin
            _masterTeleportNonce.value = _masterTeleportNonce.value + 1L
            val now = android.os.SystemClock.uptimeMillis()
            val holdMs = decision.teleportHoldMs.coerceIn(600L, 3000L)
            if (glideAsync) {
                teleportStartX = origin.x
                teleportStartY = origin.y
                teleportTargetX = target.x
                teleportTargetY = target.y
                teleportGlideStartMs = now
                isTeleportGlideActive = true
                aiTeleportHoldUntilMs = now + TELEPORT_GLIDE_DURATION_MS + holdMs
                val step1X = origin.x + (target.x - origin.x) * 0.25f
                val step1Y = origin.y + (target.y - origin.y) * 0.25f
                updateLiveMasterPosition(step1X, step1Y, applyHardwareDsp = true)
            } else {
                isTeleportGlideActive = false
                aiTeleportHoldUntilMs = now + holdMs
                updateLiveMasterPosition(target.x, target.y, applyHardwareDsp = true)
            }
        } else if (!decision.shouldRotate) {
            aiTeleportHoldUntilMs = 0L
            isTeleportGlideActive = false
            val anchor = activeProfileSnapshot.speakerPositions[SpeakerNode.MASTER.key]
                ?: SpeakerCoordinate(0.50f, 0.50f)
            updateLiveMasterPosition(anchor.x, anchor.y, applyHardwareDsp = true)
        }
    }

    /**
     * Resolves whether `MASTER` should actively rotate right now, strictly gated by active playback
     * and paused automatically during Bluetooth video/Reels playback to minimize A/V lip-sync lag.
     */
    fun resolveActiveMotionParameters(musicPlaying: Boolean = _isAudioActive.value): ActiveMotionParameters {
        if (!musicPlaying ||
            activeBypass ||
            !master360OrbitEnabled ||
            masterOrbitMode == MasterOrbitMode.STATIC_CENTER ||
            isBluetoothVideoPlaybackActive()
        ) {
            return ActiveMotionParameters(
                shouldMove = false,
                pattern = MasterOrbitMode.STATIC_CENTER,
                speed = masterOrbitSpeed,
                radius = masterOrbitRadius
            )
        }
        return if (masterOrbitMode == MasterOrbitMode.AI_SMART) {
            val effectivePat = if (aiChoreoShouldRotate && aiChoreoPattern != MasterOrbitMode.STATIC_CENTER) {
                aiChoreoPattern
            } else {
                MasterOrbitMode.STATIC_CENTER
            }
            ActiveMotionParameters(
                shouldMove = effectivePat != MasterOrbitMode.STATIC_CENTER,
                pattern = effectivePat,
                speed = if (aiDrivesOrbitSpeed) aiChoreoSpeed else masterOrbitSpeed,
                radius = if (aiDrivesOrbitRadius) aiChoreoRadius else masterOrbitRadius
            )
        } else {
            ActiveMotionParameters(
                shouldMove = true,
                pattern = masterOrbitMode,
                speed = masterOrbitSpeed,
                radius = masterOrbitRadius
            )
        }
    }

    @Volatile
    var isOrbitLoopActive: Boolean = false

    @Volatile
    var lastFlowTickDispatchMs: Long = 0L

    fun updateLiveMasterPosition(
        x: Float,
        y: Float,
        applyHardwareDsp: Boolean = true,
        forceDispatch: Boolean = false
    ) {
        val sx = if (x.isFinite()) x.coerceIn(0.08f, 0.92f) else 0.50f
        val sy = if (y.isFinite()) y.coerceIn(0.08f, 0.92f) else 0.50f
        liveMasterX = sx
        liveMasterY = sy
        val profile = activeProfileSnapshot
        val anchor = profile.speakerPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.50f, 0.50f)
        val cues = Master360MotionEngine.computeSurroundCues(sx, sy, anchor)

        val prev = _liveMasterPosition.value
        if (kotlin.math.abs(sx - prev.x) > 0.0005f || kotlin.math.abs(sy - prev.y) > 0.0005f) {
            _liveMasterPosition.value = SpeakerCoordinate(sx, sy)
        }
        _liveMasterAzimuthDeg.value = cues.azimuthDeg

        if (applyHardwareDsp && !activeBypass) {
            lastFlowTickDispatchMs = android.os.SystemClock.uptimeMillis()
            StudioEqPipeline.dispatchSynchronizedFlowTick(
                masterX = sx,
                masterY = sy,
                profile = profile,
                effectiveTarget = activeEffectiveTarget,
                bypass = activeBypass,
                clippingGuard = activeClippingGuard,
                forceDispatch = forceDispatch
            )
            coreDspEngineInstance?.updateMaster360Position(
                masterX = sx,
                masterY = sy,
                baseLrBalance = profile.lrBalance,
                anchor = anchor,
                flowLrDelta = hardwareDsp.lastAppliedFlowLrDelta
            )
        }
    }

    fun clearLiveMeters() {
        _masterPeakDb.value = -75f
        _speakerLevels.value = ZERO_SPEAKER_LEVELS
        _speakerDbs.value = SILENT_SPEAKER_DBS
        _rtaBins.value = ZERO_RTA_BINS
        _acousticFocusPoint.value = SpeakerCoordinate(0.5f, 0.5f)
        aiTeleportHoldUntilMs = 0L
        isTeleportGlideActive = false
        _masterMotionDirective.value = if (!master360OrbitEnabled || masterOrbitMode == MasterOrbitMode.STATIC_CENTER) {
            "CENTER FIXED"
        } else {
            "PAUSED • WAITING FOR MUSIC"
        }
        val anchor = activeProfileSnapshot.speakerPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.5f, 0.5f)
        liveMasterX = anchor.x
        liveMasterY = anchor.y
        val prev = _liveMasterPosition.value
        if (kotlin.math.abs(anchor.x - prev.x) > 0.0005f || kotlin.math.abs(anchor.y - prev.y) > 0.0005f) {
            _liveMasterPosition.value = anchor
        }
        _liveMasterAzimuthDeg.value = 0f
    }

    /**
     * Snaps the live 360° MASTER coordinate AND the attached hardware DSP stage cleanly back to
     * the profile's centered anchor whenever background orbit pauses (screen off, video app focus,
     * or playback idle), so hardware L/R panning & rear-pinna filtering never freeze off-center.
     */
    fun recenterHardwareMasterToAnchor() {
        val anchor = activeProfileSnapshot.speakerPositions[SpeakerNode.MASTER.key]
            ?: SpeakerCoordinate(0.50f, 0.50f)
        val alreadyCentered = kotlin.math.abs(liveMasterX - anchor.x) <= 0.002f &&
            kotlin.math.abs(liveMasterY - anchor.y) <= 0.002f
        if (!alreadyCentered || kotlin.math.abs(hardwareDsp.lastAppliedFlowLrDelta) > 0.02f) {
            updateLiveMasterPosition(
                x = anchor.x,
                y = anchor.y,
                applyHardwareDsp = !activeBypass,
                forceDispatch = true
            )
        }
    }

    fun releaseHardwareAndBanks() {
        instrumentDecoder.reset()
        hardwareDsp.release()
        _isHardwareDspAttached.value = false
        _dspEngineModeLabel.value = hardwareDsp.engineModeLabel
        bankEngineInstance?.close()
        bankEngineInstance = null
        phoneSpeakerManifoldInstance?.close()
        phoneSpeakerManifoldInstance = null
        deviceManifold100MInstance?.close()
        deviceManifold100MInstance = null
        pahariManifold100MInstance?.close()
        pahariManifold100MInstance = null
        allGenreManifold100MInstance?.close()
        allGenreManifold100MInstance = null
        absoluteManifold1BInstance?.close()
        absoluteManifold1BInstance = null
        songIqEngineInstance = null
        coreDspEngineInstance?.close()
        coreDspEngineInstance = null
        val proxyToClose = synchronized(a2dpProxyLock) {
            runtimeReleased = true
            val existing = a2dpProxy
            a2dpProxy = null
            a2dpProxyRequested = false
            existing
        }
        if (proxyToClose != null) {
            runCatching {
                val adapter = monitoredAppContext?.getSystemService(BluetoothManager::class.java)?.adapter
                adapter?.closeProfileProxy(BluetoothProfile.A2DP, proxyToClose)
            }
        }
        _coreDspLookupUs.value = 0.0f
        _coreDspMappedBytes.value = 0
    }
}
