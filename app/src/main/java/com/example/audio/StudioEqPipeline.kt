package com.example.audio

import android.content.Context
import com.example.dsp.AllGenreMusicManifold100M
import com.example.dsp.CentroidBankEngine
import com.example.dsp.CoreTenBandDspEngine
import com.example.dsp.DeviceCalibrationEngine
import com.example.dsp.PahariMusicManifold100M
import com.example.dsp.SelfImprovingAcousticCritic
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerCoordinate
import com.example.model.StudioPreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 4-Layer Studio EQ Pipeline Orchestrator (`StudioEqPipeline`):
 *
 * Formally connects:
 * - **Layer 1 (Sensors & Inputs):** [StudioAudioRuntime], [MediaSessionTrackListener], [AudioTelemetryMonitor]
 * - **Layer 2 (AI Brain & Zero-Heap Manifolds `< 25 MB` Heap):** [com.example.dsp.DeviceMediaAgent],
 *   [DeviceCalibrationEngine], [com.example.dsp.DeviceAcousticManifold100M], [com.example.dsp.PhoneSpeakerManifold5M],
 *   [com.example.dsp.SongIqEngine], [PahariMusicManifold100M], [AllGenreMusicManifold100M],
 *   [com.example.dsp.InstrumentPositionDecoder], and [com.example.dsp.AbsoluteSoundManifold1B]
 * - **Layer 3 (Hardware DSP & Spatial Engine):** [com.example.dsp.HardwareDspController] (in-place
 *   `DynamicsProcessing` 10/15-Band/PEQ, Industry Rack, 4-Layer Sound Separation, Dolby Atmos Synergy `±3.5 dB` cap)
 * - **Layer 4 (UI & System Controls):** [com.example.viewmodel.StudioEqViewModel],
 *   [StudioEqTileService], and [StudioAudioService]
 *
 * Exposes a unified, zero-allocation [StateFlow] of [PipelineSnapshot] for UI, Foreground Service,
 * and Quick Settings Tile consumption without duplicating buffers or breaking existing features.
 */
object StudioEqPipeline {

    data class PipelineSnapshot(
        // Layer 1: Sensors & Route Inputs
        val effectiveTarget: AudioTarget = AudioTarget.PHONE_SPEAKER,
        val outputKind: ConnectedOutputKind = ConnectedOutputKind.PHONE_SPEAKER,
        val deviceName: String = "Phone Internal Speaker",
        val hardwareClass: DeviceCalibrationEngine.HardwareClass = DeviceCalibrationEngine.HardwareClass.PHONE_SPEAKER,
        val deviceCategory100M: DeviceCategory100M = DeviceCategory100M.PHONE_SPEAKER,
        val trackTitle: String = "",
        val trackArtist: String = "",
        val trackPackageName: String = "",
        val isAudioActive: Boolean = false,
        val isServiceRunning: Boolean = false,
        val isScreenInteractive: Boolean = true,

        // Layer 2: AI Brain, Manifolds & Live Instrument Decoder
        val aiAccessEnabled: Boolean = true,
        val aiAutoEqActive: Boolean = true,
        val activeGenreLabel: String = "Multi-Genre AI",
        val pahariSubGenre: PahariMusicManifold100M.PahariSubGenre? = null,
        val allGenreFamily: AllGenreMusicManifold100M.MusicGenreFamily? = null,
        val presetId1B: Long? = null,
        val decodedVocalConfidence: Float = 0f,
        val decodedBassConfidence: Float = 0f,
        val decodedMelodyConfidence: Float = 0f,
        val decodedAirConfidence: Float = 0f,
        // Full 236-Preset AI Scorer & Anti-Glitch Auto-Switch Telemetry
        val aiSelectedPresetId: String? = null,
        val aiSelectedPresetTitle: String? = null,
        val aiMatchConfidence: Float = 0f,
        val aiMatchReason: String = "",
        val aiEvaluatedPresetCount: Int = 236,
        val manualOverridePausedForSong: Boolean = false,
        val lastGainRampMs: Int = CoreTenBandDspEngine.DEFAULT_GAIN_RAMP_MS,

        // Layer 3: Hardware DSP, Sound Separation & Safety Guards
        val profileName: String = "Smart Auto-Routing",
        val bypass: Boolean = false,
        val preampDb: Float = -1.2f,
        val masterDsp: MasterDspMode = MasterDspMode.STUDIO_GLUE,
        val spatialMode: SpatialRenderMode = SpatialRenderMode.BINAURAL,
        val soundSeparationEnabled: Boolean = true,
        val soundSeparationMode: SoundSeparationMode = SoundSeparationMode.AUTO_AI,
        val effectiveSoundSeparationMode: SoundSeparationMode = SoundSeparationMode.HIP_HOP_POP,
        val dolbySynergyActive: Boolean = false,
        val flowLrDeltaCapDb: Float = 1.8f,
        val liveMasterPosition: SpeakerCoordinate = SpeakerCoordinate(0.50f, 0.50f),
        val masterOrbitMode: MasterOrbitMode = MasterOrbitMode.AI_SMART,

        // Layer 4: Quick Settings Tile & System Presentation
        val tileSubtitle: String = "Off"
    )

    private val _snapshot = MutableStateFlow(PipelineSnapshot())
    val snapshot: StateFlow<PipelineSnapshot> = _snapshot.asStateFlow()

    /**
     * Initializes only the core read-only indexed `MappedByteBuffer` bank ([CentroidBankEngine])
     * on `Dispatchers.IO`. Specialized manifolds (`PhoneSpeakerManifold5M`, `DeviceAcousticManifold100M`,
     * `PahariMusicManifold100M`, `AllGenreMusicManifold100M`, `AbsoluteSoundManifold1B`) initialize
     * lazily on first query to minimize cold-start I/O and background RAM.
     * Must NEVER be called synchronously on the Main thread.
     */
    fun initializeManifoldsOffMain(context: Context) {
        val appContext = context.applicationContext
        StudioAudioRuntime.getBankEngine(appContext).ensureInitialized()
        refreshSnapshotFromRuntime()
    }

    /**
     * Immediately synchronizes master AI Access state in the pipeline snapshot before
     * any subsequent hardware DSP profile or `[FLOW]` tick dispatch executes.
     */
    fun setAiAccessEnabled(enabled: Boolean) {
        StudioAudioRuntime.aiAccessEnabled = enabled
        if (_snapshot.value.aiAccessEnabled != enabled) {
            _snapshot.value = _snapshot.value.copy(aiAccessEnabled = enabled)
        }
    }

    /**
     * Synchronizes the unified 4-layer [PipelineSnapshot] from [StudioAudioRuntime] and
     * [DeviceCalibrationEngine] whenever Layer 1 (route/track/telemetry), Layer 2 (AI manifolds/decoder),
     * or Layer 3 (Hardware DSP/Sound Separation/Dolby Synergy) updates.
     */
    fun refreshSnapshotFromRuntime(
        profile: DeviceProfile = StudioAudioRuntime.activeProfileSnapshot,
        effectiveTarget: AudioTarget = StudioAudioRuntime.activeEffectiveTarget,
        bypass: Boolean = StudioAudioRuntime.activeBypass,
        aiAccessEnabled: Boolean = _snapshot.value.aiAccessEnabled,
        activeGenreLabel: String = _snapshot.value.activeGenreLabel,
        pahariSubGenre: PahariMusicManifold100M.PahariSubGenre? = _snapshot.value.pahariSubGenre,
        allGenreFamily: AllGenreMusicManifold100M.MusicGenreFamily? = _snapshot.value.allGenreFamily,
        presetId1B: Long? = _snapshot.value.presetId1B,
        deviceCategoryOverride: DeviceCategory100M? = null
    ) {
        StudioAudioRuntime.aiAccessEnabled = aiAccessEnabled
        val liveDevice = StudioAudioRuntime.liveOutputDevice.value
        val outputKind = StudioAudioRuntime.liveOutputKind.value
        val track: MediaTrackInfo = StudioAudioRuntime.currentTrack.value
        val prevSnap = _snapshot.value
        val sameLiveDevice = prevSnap.deviceName.isNotBlank() &&
            prevSnap.deviceName == liveDevice.deviceName &&
            prevSnap.outputKind == outputKind
        val category = deviceCategoryOverride
            ?: if (sameLiveDevice) prevSnap.deviceCategory100M
            else when (outputKind) {
                ConnectedOutputKind.PHONE_SPEAKER -> DeviceCategory100M.PHONE_SPEAKER
                ConnectedOutputKind.BLUETOOTH_SPEAKER -> DeviceCategory100M.PARTY_SPEAKER
                ConnectedOutputKind.BLUETOOTH_HEADPHONES -> DeviceCategory100M.TWS_EARBUDS
                ConnectedOutputKind.WIRED_HEADPHONES,
                ConnectedOutputKind.USB_DAC -> DeviceCategory100M.OVER_EAR_IEM
            }
        val dsp = StudioAudioRuntime.hardwareDsp
        val dolbyActive = dsp.isDolbySynergyActive
        val calSpec = DeviceCalibrationEngine.getCalibrationSpec(
            category = category,
            outputKind = outputKind,
            effectiveTarget = effectiveTarget,
            dolbySynergyActive = dolbyActive
        )
        val decoder = StudioAudioRuntime.instrumentDecoder
        val serviceRunning = StudioAudioRuntime.isServiceRunning.value
        val subtitle = StudioEqTileHelper.formatTileSubtitle(
            serviceRunning = serviceRunning,
            profileName = profile.profileName,
            liveDeviceName = liveDevice.deviceName,
            aiActive = StudioAudioRuntime.aiAutoEqActive
        )

        _snapshot.value = PipelineSnapshot(
            effectiveTarget = effectiveTarget,
            outputKind = outputKind,
            deviceName = liveDevice.deviceName,
            hardwareClass = calSpec.hardwareClass,
            deviceCategory100M = category,
            trackTitle = track.title,
            trackArtist = track.artist,
            trackPackageName = track.packageName,
            isAudioActive = StudioAudioRuntime.isAudioActive.value,
            isServiceRunning = serviceRunning,
            isScreenInteractive = StudioAudioRuntime.isScreenInteractive.value,
            aiAccessEnabled = aiAccessEnabled,
            aiAutoEqActive = StudioAudioRuntime.aiAutoEqActive,
            activeGenreLabel = activeGenreLabel,
            pahariSubGenre = pahariSubGenre,
            allGenreFamily = allGenreFamily,
            presetId1B = presetId1B,
            decodedVocalConfidence = decoder.getConfidence(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.LEAD_VOCALS),
            decodedBassConfidence = decoder.getConfidence(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB),
            decodedMelodyConfidence = decoder.getConfidence(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY),
            decodedAirConfidence = decoder.getConfidence(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR),
            aiSelectedPresetId = prevSnap.aiSelectedPresetId,
            aiSelectedPresetTitle = prevSnap.aiSelectedPresetTitle,
            aiMatchConfidence = prevSnap.aiMatchConfidence,
            aiMatchReason = prevSnap.aiMatchReason,
            aiEvaluatedPresetCount = prevSnap.aiEvaluatedPresetCount,
            manualOverridePausedForSong = prevSnap.manualOverridePausedForSong,
            lastGainRampMs = prevSnap.lastGainRampMs,
            profileName = profile.profileName,
            bypass = bypass,
            preampDb = profile.preampDb,
            masterDsp = profile.masterDsp,
            spatialMode = profile.spatialMode,
            soundSeparationEnabled = profile.soundSeparationEnabled,
            soundSeparationMode = profile.soundSeparationMode,
            effectiveSoundSeparationMode = profile.effectiveSoundSeparationMode,
            dolbySynergyActive = dolbyActive,
            flowLrDeltaCapDb = calSpec.flowLrDeltaCapDb,
            liveMasterPosition = StudioAudioRuntime.liveMasterPosition.value,
            masterOrbitMode = StudioAudioRuntime.masterOrbitMode,
            tileSubtitle = subtitle
        )
    }

    private val dspSyncLock = Any()

    const val PROFILE_UPDATE_THROTTLE_WIRED_MS = 35L
    const val PROFILE_UPDATE_THROTTLE_BT_MS = 100L

    private data class PendingProfileDispatch(
        val profile: DeviceProfile,
        val effectiveTarget: AudioTarget,
        val bypass: Boolean,
        val clippingGuard: Boolean,
        val loudnessMatchedBypass: Boolean,
        val audioSessionId: Int,
        val masterX: Float,
        val masterY: Float,
        val lockedNodes: Set<String>
    )

    private val profileFlushExecutor: java.util.concurrent.ScheduledExecutorService by lazy {
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "StudioEqProfileFlush").apply { isDaemon = true }
        }
    }

    @Volatile
    var lastProfileDispatchUptimeMs: Long = 0L
        private set

    @Volatile
    var profileUpdatesCoalescedCount: Long = 0L
        private set

    @Volatile
    var profileUpdatesDispatchedCount: Long = 0L
        private set

    private var pendingProfileDispatch: PendingProfileDispatch? = null
    private var pendingFlushFuture: java.util.concurrent.ScheduledFuture<*>? = null
    private var lastProfBypass: Boolean? = null
    private var lastProfTarget: AudioTarget? = null
    private var lastProfSessionId: Int = Int.MIN_VALUE
    private var lastProfAiEnabled: Boolean? = null
    private var lastProfIsCar: Boolean? = null
    private var lastProfDeviceName: String? = null
    private var lastProfProfileName: String? = null
    private var lastProfMasterDsp: MasterDspMode? = null
    private var lastProfBetaDsp: com.example.model.BetaDspMode? = null
    private var lastProfSpatialMode: SpatialRenderMode? = null
    private var lastProfSepEnabled: Boolean? = null
    private var lastProfSepMode: SoundSeparationMode? = null
    private var lastProfClippingGuard: Boolean? = null
    private var lastProfLoudnessMatched: Boolean? = null
    private var lastProfMasterX: Float = Float.NaN
    private var lastProfMasterY: Float = Float.NaN

    fun resetProfileUpdateThrottleForTest() {
        synchronized(dspSyncLock) {
            pendingFlushFuture?.cancel(false)
            pendingFlushFuture = null
            pendingProfileDispatch = null
            lastProfileDispatchUptimeMs = 0L
            profileUpdatesCoalescedCount = 0L
            profileUpdatesDispatchedCount = 0L
            lastProfBypass = null
            lastProfTarget = null
            lastProfSessionId = Int.MIN_VALUE
            lastProfAiEnabled = null
            lastProfIsCar = null
            lastProfDeviceName = null
            lastProfProfileName = null
            lastProfMasterDsp = null
            lastProfBetaDsp = null
            lastProfSpatialMode = null
            lastProfSepEnabled = null
            lastProfSepMode = null
            lastProfClippingGuard = null
            lastProfLoudnessMatched = null
            lastProfMasterX = Float.NaN
            lastProfMasterY = Float.NaN
        }
    }

    /**
     * Cancels any queued trailing slider-coalescing flush without dispatching it,
     * preventing a delayed flush from re-attaching hardware DSP after teardown.
     */
    fun cancelPendingProfileFlush() {
        synchronized(dspSyncLock) {
            pendingFlushFuture?.cancel(false)
            pendingFlushFuture = null
            pendingProfileDispatch = null
        }
    }

    /** Flushes any coalesced trailing slider update immediately (used by trailing timer and deterministic tests). */
    fun flushPendingProfileUpdateForTest(nowUptimeMs: Long = safeUptimeMillis()): Boolean {
        synchronized(dspSyncLock) {
            val pending = pendingProfileDispatch ?: return false
            pendingFlushFuture?.cancel(false)
            pendingFlushFuture = null
            pendingProfileDispatch = null
            executeSynchronizedProfileUpdateLocked(
                profile = pending.profile,
                effectiveTarget = pending.effectiveTarget,
                bypass = pending.bypass,
                clippingGuard = pending.clippingGuard,
                loudnessMatchedBypass = pending.loudnessMatchedBypass,
                audioSessionId = pending.audioSessionId,
                masterX = pending.masterX,
                masterY = pending.masterY,
                lockedNodes = pending.lockedNodes,
                nowUptimeMs = nowUptimeMs
            )
            return true
        }
    }

    /**
     * Single synchronized Layer-3 DSP dispatch path for full profile updates.
     * Prevents `applyProfile(...)` and the 12.5 Hz `[FLOW]` motion loop from competing
     * or overwriting each other's independent Left/Right Post-EQ state.
     *
     * Coalesces rapid continuous slider drags to max ~28 Hz (`35 ms`) on wired/speaker
     * and 10 Hz (`100 ms`) on Bluetooth with a trailing flush so final slider values are
     * never lost, while ALWAYS dispatching bypass toggles and discrete/structural changes
     * immediately.
     */
    fun dispatchSynchronizedProfileUpdate(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        bypass: Boolean,
        clippingGuard: Boolean,
        loudnessMatchedBypass: Boolean,
        audioSessionId: Int,
        masterX: Float,
        masterY: Float,
        lockedNodes: Set<String>,
        nowUptimeMs: Long = safeUptimeMillis(),
        forceImmediate: Boolean = false
    ): Boolean {
        synchronized(dspSyncLock) {
            val liveDev = StudioAudioRuntime.liveOutputDevice.value
            val normDevName = com.example.dsp.DeviceMediaAgent.normalizeDeviceKey(liveDev.deviceName)
            val isCar = _snapshot.value.deviceCategory100M == DeviceCategory100M.CAR_AUDIO ||
                (!com.example.dsp.DeviceMediaAgent.hasSpeakerPriorityToken(normDevName) &&
                    com.example.dsp.DeviceMediaAgent.hasExplicitCarAudioToken(normDevName, liveDev.bluetoothDeviceClass))
            val aiEnabled = _snapshot.value.aiAccessEnabled && StudioAudioRuntime.aiAccessEnabled
            val isBluetooth = (effectiveTarget == AudioTarget.BLUETOOTH) ||
                (effectiveTarget == AudioTarget.AUTO &&
                    (StudioAudioRuntime.isBluetoothOutputActive() || StudioAudioRuntime.isBluetoothOutputKind(_snapshot.value.outputKind)))
            val minIntervalMs = if (isBluetooth) PROFILE_UPDATE_THROTTLE_BT_MS else PROFILE_UPDATE_THROTTLE_WIRED_MS

            val masterJump = if (lastProfMasterX.isNaN() || lastProfMasterY.isNaN()) {
                true
            } else {
                kotlin.math.hypot(masterX - lastProfMasterX, masterY - lastProfMasterY) >= 0.15f
            }
            val structuralChanged = (lastProfileDispatchUptimeMs == 0L) ||
                (lastProfBypass != bypass) ||
                (lastProfTarget != effectiveTarget) ||
                (lastProfSessionId != audioSessionId) ||
                (lastProfAiEnabled != aiEnabled) ||
                (lastProfIsCar != isCar) ||
                (lastProfDeviceName != liveDev.deviceName) ||
                (lastProfProfileName != profile.profileName) ||
                (lastProfMasterDsp != profile.masterDsp) ||
                (lastProfBetaDsp != profile.betaDsp) ||
                (lastProfSpatialMode != profile.spatialMode) ||
                (lastProfSepEnabled != profile.soundSeparationEnabled) ||
                (lastProfSepMode != profile.effectiveSoundSeparationMode) ||
                (lastProfClippingGuard != clippingGuard) ||
                (lastProfLoudnessMatched != loudnessMatchedBypass) ||
                masterJump

            val elapsedMs = nowUptimeMs - lastProfileDispatchUptimeMs
            if (!forceImmediate && !structuralChanged && elapsedMs in 0L until minIntervalMs) {
                pendingProfileDispatch = PendingProfileDispatch(
                    profile = profile,
                    effectiveTarget = effectiveTarget,
                    bypass = bypass,
                    clippingGuard = clippingGuard,
                    loudnessMatchedBypass = loudnessMatchedBypass,
                    audioSessionId = audioSessionId,
                    masterX = masterX,
                    masterY = masterY,
                    lockedNodes = lockedNodes
                )
                profileUpdatesCoalescedCount++
                val existing = pendingFlushFuture
                if (existing == null || existing.isDone || existing.isCancelled) {
                    val delayMs = (minIntervalMs - elapsedMs).coerceAtLeast(1L)
                    pendingFlushFuture = runCatching {
                        profileFlushExecutor.schedule(
                            { flushPendingProfileUpdateForTest() },
                            delayMs,
                            java.util.concurrent.TimeUnit.MILLISECONDS
                        )
                    }.getOrNull()
                }
                return false
            }

            pendingFlushFuture?.cancel(false)
            pendingFlushFuture = null
            pendingProfileDispatch = null
            executeSynchronizedProfileUpdateLocked(
                profile = profile,
                effectiveTarget = effectiveTarget,
                bypass = bypass,
                clippingGuard = clippingGuard,
                loudnessMatchedBypass = loudnessMatchedBypass,
                audioSessionId = audioSessionId,
                masterX = masterX,
                masterY = masterY,
                lockedNodes = lockedNodes,
                nowUptimeMs = nowUptimeMs
            )
            return true
        }
    }

    private fun executeSynchronizedProfileUpdateLocked(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        bypass: Boolean,
        clippingGuard: Boolean,
        loudnessMatchedBypass: Boolean,
        audioSessionId: Int,
        masterX: Float,
        masterY: Float,
        lockedNodes: Set<String>,
        nowUptimeMs: Long
    ) {
        val dsp = StudioAudioRuntime.hardwareDsp
        val liveDev = StudioAudioRuntime.liveOutputDevice.value
        val normDevName = com.example.dsp.DeviceMediaAgent.normalizeDeviceKey(liveDev.deviceName)
        val isCar = _snapshot.value.deviceCategory100M == DeviceCategory100M.CAR_AUDIO ||
            (!com.example.dsp.DeviceMediaAgent.hasSpeakerPriorityToken(normDevName) &&
                com.example.dsp.DeviceMediaAgent.hasExplicitCarAudioToken(normDevName, liveDev.bluetoothDeviceClass))
        dsp.isCarAudioRoute = isCar

        val aiEnabled = _snapshot.value.aiAccessEnabled && StudioAudioRuntime.aiAccessEnabled
        if (aiEnabled && !bypass && profile.soundSeparationEnabled &&
            StudioAudioRuntime.instrumentDecoder.dominantInstrumentConfidence <
            com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE
        ) {
            StudioAudioRuntime.instrumentDecoder.applyGenreFallbackWhenSilentZeroAlloc(
                soundSeparationMode = profile.effectiveSoundSeparationMode,
                masterX = masterX,
                masterY = masterY
            )
        }
        dsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = StudioAudioRuntime.instrumentDecoder,
            aiAccessEnabled = aiEnabled,
            soundSeparationEnabled = profile.soundSeparationEnabled && !bypass
        )
        dsp.applyProfile(
            profile = profile,
            effectiveTarget = effectiveTarget,
            bypass = bypass,
            clippingGuard = clippingGuard,
            loudnessMatchedBypass = loudnessMatchedBypass,
            audioSessionId = audioSessionId,
            masterXOverride = masterX,
            masterYOverride = masterY,
            lockedNodes = lockedNodes
        )

        lastProfileDispatchUptimeMs = nowUptimeMs
        profileUpdatesDispatchedCount++
        lastProfBypass = bypass
        lastProfTarget = effectiveTarget
        lastProfSessionId = audioSessionId
        lastProfAiEnabled = aiEnabled
        lastProfIsCar = isCar
        lastProfDeviceName = liveDev.deviceName
        lastProfProfileName = profile.profileName
        lastProfMasterDsp = profile.masterDsp
        lastProfBetaDsp = profile.betaDsp
        lastProfSpatialMode = profile.spatialMode
        lastProfSepEnabled = profile.soundSeparationEnabled
        lastProfSepMode = profile.effectiveSoundSeparationMode
        lastProfClippingGuard = clippingGuard
        lastProfLoudnessMatched = loudnessMatchedBypass
        lastProfMasterX = masterX
        lastProfMasterY = masterY
    }

    const val BLUETOOTH_FLOW_TICK_INTERVAL_MS = 220L

    @Volatile
    var lastBtFlowDispatchUptimeMs: Long = 0L
        private set

    @Volatile
    var bluetoothFlowTicksThrottledCount: Long = 0L
        private set

    @Volatile
    var bluetoothFlowTicksDispatchedCount: Long = 0L
        private set

    @Volatile
    private var lastBtFlowSepEnabled: Boolean? = null

    @Volatile
    private var lastBtFlowSepMode: SoundSeparationMode? = null

    @Volatile
    private var lastBtFlowSepStrength: Float = Float.NaN

    @Volatile
    private var lastBtFlowSpatialMode: SpatialRenderMode? = null

    @Volatile
    private var lastBtFlowAiAccessEnabled: Boolean? = null

    private fun safeUptimeMillis(): Long = try {
        android.os.SystemClock.uptimeMillis()
    } catch (_: Throwable) {
        System.nanoTime() / 1_000_000L
    }

    fun resetBluetoothFlowThrottleForTest() {
        synchronized(dspSyncLock) {
            lastBtFlowDispatchUptimeMs = 0L
            bluetoothFlowTicksThrottledCount = 0L
            bluetoothFlowTicksDispatchedCount = 0L
            lastBtFlowSepEnabled = null
            lastBtFlowSepMode = null
            lastBtFlowSepStrength = Float.NaN
            lastBtFlowSpatialMode = null
            lastBtFlowAiAccessEnabled = null
        }
    }

    /**
     * Single synchronized Layer-3 DSP dispatch path for `[FLOW]` spatial motion ticks
     * and live FFT modulation updates.
     *
     * On Bluetooth output (`BLUETOOTH_SPEAKER` / `BLUETOOTH_HEADPHONES`), throttles routine
     * `DynamicsProcessing` IPC writes from `80 ms` to `220 ms` (~4.5 Hz) so A2DP audio buffers
     * stay completely glitch-free while preserving immediate response on manual jumps/changes.
     */
    fun dispatchSynchronizedFlowTick(
        masterX: Float,
        masterY: Float,
        profile: DeviceProfile = StudioAudioRuntime.activeProfileSnapshot,
        effectiveTarget: AudioTarget = StudioAudioRuntime.activeEffectiveTarget,
        bypass: Boolean = StudioAudioRuntime.activeBypass,
        clippingGuard: Boolean = StudioAudioRuntime.activeClippingGuard,
        nowUptimeMs: Long = safeUptimeMillis(),
        forceDispatch: Boolean = false
    ): Boolean {
        if (bypass) return false
        synchronized(dspSyncLock) {
            val dsp = StudioAudioRuntime.hardwareDsp
            val aiEnabled = _snapshot.value.aiAccessEnabled && StudioAudioRuntime.aiAccessEnabled
            val isBluetooth = (effectiveTarget == AudioTarget.BLUETOOTH) ||
                (effectiveTarget == AudioTarget.AUTO &&
                    (StudioAudioRuntime.isBluetoothOutputActive() || StudioAudioRuntime.isBluetoothOutputKind(_snapshot.value.outputKind)))
            if (isBluetooth && !forceDispatch) {
                val jumpDist = kotlin.math.hypot(masterX - dsp.liveMasterX, masterY - dsp.liveMasterY)
                val curSepMode = profile.effectiveSoundSeparationMode
                val curSepStrength = profile.soundSeparationStrength
                val structuralChanged = (lastBtFlowSepEnabled != profile.soundSeparationEnabled) ||
                    (lastBtFlowSepMode != curSepMode) ||
                    lastBtFlowSepStrength.isNaN() ||
                    kotlin.math.abs(curSepStrength - lastBtFlowSepStrength) >= 0.02f ||
                    (lastBtFlowSpatialMode != profile.spatialMode) ||
                    (lastBtFlowAiAccessEnabled != aiEnabled)
                val elapsedMs = nowUptimeMs - lastBtFlowDispatchUptimeMs
                if (lastBtFlowDispatchUptimeMs > 0L &&
                    elapsedMs in 0L until BLUETOOTH_FLOW_TICK_INTERVAL_MS &&
                    jumpDist < 0.20f &&
                    !structuralChanged
                ) {
                    bluetoothFlowTicksThrottledCount++
                    return false
                }
                lastBtFlowDispatchUptimeMs = nowUptimeMs
                lastBtFlowSepEnabled = profile.soundSeparationEnabled
                lastBtFlowSepMode = curSepMode
                lastBtFlowSepStrength = curSepStrength
                lastBtFlowSpatialMode = profile.spatialMode
                lastBtFlowAiAccessEnabled = aiEnabled
                bluetoothFlowTicksDispatchedCount++
            }

            if (aiEnabled && profile.soundSeparationEnabled &&
                StudioAudioRuntime.instrumentDecoder.dominantInstrumentConfidence <
                com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE
            ) {
                StudioAudioRuntime.instrumentDecoder.applyGenreFallbackWhenSilentZeroAlloc(
                    soundSeparationMode = profile.effectiveSoundSeparationMode,
                    masterX = masterX,
                    masterY = masterY
                )
            }
            dsp.updateDecodedInstrumentWeightsZeroAlloc(
                decoder = StudioAudioRuntime.instrumentDecoder,
                aiAccessEnabled = aiEnabled,
                soundSeparationEnabled = profile.soundSeparationEnabled
            )
            dsp.applyMaster360Position(
                masterX = masterX,
                masterY = masterY,
                profile = profile,
                effectiveTarget = effectiveTarget,
                bypass = bypass,
                clippingGuard = clippingGuard
            )
            return true
        }
    }

    // =========================================================================
    // FULL 236-PRESET AUTO-SWITCHING, HYSTERESIS (3s), COOLDOWN & 350ms RAMPING
    // =========================================================================

    const val DEFAULT_PRESET_RAMP_MS: Long = 350L
    const val MID_SONG_HYSTERESIS_HOLD_MS: Long = 3_000L
    const val MID_SONG_SWITCH_COOLDOWN_MS: Long = 3_000L
    const val MID_SONG_HYSTERESIS_MARGIN: Float = 2.4f

    data class AutoPresetSwitchDecision(
        val shouldSwitch: Boolean,
        val selectedPreset: StudioPreset,
        val confidence: Float,
        val reason: String,
        val evaluatedCount: Int,
        val recommendedRampMs: Int = DEFAULT_PRESET_RAMP_MS.toInt(),
        val suppressedByHysteresis: Boolean = false,
        val pausedByManualOverride: Boolean = false,
        val isTrackChangeEvaluation: Boolean = false,
        val scoreMarginOverActive: Float = 0f
    )

    private val autoSwitchLock = Any()
    private var activeTrackKey: String = ""
    private var activeTrackPackage: String = ""
    private var activeAiPreset: StudioPreset? = null
    private var activeAiConfidence: Float = 0f
    private var activeAiReason: String = ""
    private var lastPresetSwitchMs: Long = 0L
    private var pendingChallengerId: String? = null
    private var pendingChallengerSinceMs: Long = 0L
    private var manualOverrideTrackKey: String? = null
    private var manualOverridePresetId: String? = null
    private var manualOverridePresetTitle: String? = null

    fun buildTrackKey(track: MediaTrackInfo): String {
        val t = track.title.trim().lowercase()
        val a = track.artist.trim().lowercase()
        val p = track.packageName.trim().lowercase()
        return if (t.isBlank() && a.isBlank()) "" else "$t|$a|$p"
    }

    /**
     * Records a user's manual preset tap so auto-switching pauses for the current song
     * and resumes automatically when the next song starts (or when unlocked).
     */
    fun recordManualPresetOverrideForCurrentSong(
        presetId: String?,
        presetTitle: String,
        track: MediaTrackInfo = StudioAudioRuntime.currentTrack.value
    ) {
        synchronized(autoSwitchLock) {
            val pkg = track.packageName.trim().lowercase()
            if (pkg.isNotEmpty()) {
                activeTrackPackage = pkg
            }
            val key = buildTrackKey(track).ifBlank { activeTrackKey.ifBlank { "__live_stream__" } }
            manualOverrideTrackKey = key
            manualOverridePresetId = presetId
            manualOverridePresetTitle = presetTitle
            pendingChallengerId = null
            pendingChallengerSinceMs = 0L
            _snapshot.value = _snapshot.value.copy(
                manualOverridePausedForSong = true,
                aiMatchReason = "Manual override active for this song"
            )
        }
    }

    /** Clears per-song manual override so AI resumes automatic 236-preset matching. */
    fun clearManualPresetOverride() {
        synchronized(autoSwitchLock) {
            manualOverrideTrackKey = null
            manualOverridePresetId = null
            manualOverridePresetTitle = null
            pendingChallengerId = null
            pendingChallengerSinceMs = 0L
            _snapshot.value = _snapshot.value.copy(
                manualOverridePausedForSong = false
            )
        }
    }

    fun isManualOverridePausedForSong(
        track: MediaTrackInfo = StudioAudioRuntime.currentTrack.value
    ): Boolean = synchronized(autoSwitchLock) {
        val overrideKey = manualOverrideTrackKey ?: return false
        val currentKey = buildTrackKey(track).ifBlank { activeTrackKey.ifBlank { "__live_stream__" } }
        overrideKey == currentKey
    }

    /**
     * Triggered automatically when a new song starts (via MediaSession, YouTube Audio, or local deck load).
     * Clears any per-song manual override from the previous track, resets hysteresis/cooldown timers,
     * and immediately runs a full 236-preset evaluation.
     */
    fun onTrackChangedEvaluate236Presets(
        track: MediaTrackInfo,
        telemetry: SelfImprovingAcousticCritic.LiveAcousticTelemetry? = null,
        effectiveTarget: AudioTarget = StudioAudioRuntime.activeEffectiveTarget,
        outputKind: ConnectedOutputKind = StudioAudioRuntime.liveOutputKind.value,
        nowMs: Long = safeUptimeMillis(),
        hiddenPresetIds: Set<String> = emptySet()
    ): AutoPresetSwitchDecision {
        synchronized(autoSwitchLock) {
            val newKey = buildTrackKey(track)
            val newPackage = track.packageName.trim().lowercase()
            val transitionedToEmptyKey = activeTrackKey.isNotBlank() && newKey.isBlank()
            val packageChanged = newPackage != activeTrackPackage &&
                (newPackage.isNotBlank() || activeTrackPackage.isNotBlank())
            val isNewSong = (newKey.isNotBlank() && newKey != activeTrackKey) ||
                transitionedToEmptyKey ||
                packageChanged
            if (isNewSong) {
                activeTrackKey = newKey
                activeTrackPackage = newPackage
                manualOverrideTrackKey = null
                manualOverridePresetId = null
                manualOverridePresetTitle = null
                pendingChallengerId = null
                pendingChallengerSinceMs = 0L
                lastPresetSwitchMs = 0L
            }

            val effectiveTelemetry = telemetry ?: SelfImprovingAcousticCritic.LiveAcousticTelemetry(
                spectralCentroidHz = StudioAudioRuntime.lastSpectralCentroidHz,
                dynamicRangeDb = StudioAudioRuntime.lastDynamicRangeDb
            )

            val evaluation = SelfImprovingAcousticCritic.evaluateAll236Presets(
                telemetry = effectiveTelemetry,
                trackTitle = track.title,
                trackArtist = track.artist,
                trackPackageName = track.packageName,
                effectiveTarget = effectiveTarget,
                outputKind = outputKind,
                currentPresetId = if (isNewSong) null else activeAiPreset?.id,
                hiddenPresetIds = hiddenPresetIds
            )

            val prevId = activeAiPreset?.id
            val switched = isNewSong || prevId == null || prevId != evaluation.topPreset.id
            activeAiPreset = evaluation.topPreset
            activeAiConfidence = evaluation.confidence
            activeAiReason = evaluation.reason
            if (switched) {
                lastPresetSwitchMs = nowMs
            }

            _snapshot.value = _snapshot.value.copy(
                trackTitle = track.title,
                trackArtist = track.artist,
                trackPackageName = track.packageName,
                aiSelectedPresetId = evaluation.topPreset.id,
                aiSelectedPresetTitle = evaluation.topPreset.title,
                aiMatchConfidence = evaluation.confidence,
                aiMatchReason = evaluation.reason,
                aiEvaluatedPresetCount = evaluation.evaluatedCount,
                manualOverridePausedForSong = false,
                lastGainRampMs = DEFAULT_PRESET_RAMP_MS.toInt()
            )

            return AutoPresetSwitchDecision(
                shouldSwitch = switched,
                selectedPreset = evaluation.topPreset,
                confidence = evaluation.confidence,
                reason = evaluation.reason,
                evaluatedCount = evaluation.evaluatedCount,
                recommendedRampMs = DEFAULT_PRESET_RAMP_MS.toInt(),
                suppressedByHysteresis = false,
                pausedByManualOverride = false,
                isTrackChangeEvaluation = true,
                scoreMarginOverActive = evaluation.scoreMargin
            )
        }
    }

    /**
     * Evaluates all 236 presets mid-song with hysteresis & 3-second cooldown protection:
     * - Respects per-song manual override until the next song begins.
     * - Requires a challenger preset to beat the currently active preset by at least
     *   [MID_SONG_HYSTERESIS_MARGIN] continuously for >= [MID_SONG_HYSTERESIS_HOLD_MS] (3000 ms),
     *   and enforces a >= [MID_SONG_SWITCH_COOLDOWN_MS] (3000 ms) post-switch cooldown.
     */
    fun evaluateMidSongTelemetry236Presets(
        telemetry: SelfImprovingAcousticCritic.LiveAcousticTelemetry,
        track: MediaTrackInfo = StudioAudioRuntime.currentTrack.value,
        effectiveTarget: AudioTarget = StudioAudioRuntime.activeEffectiveTarget,
        outputKind: ConnectedOutputKind = StudioAudioRuntime.liveOutputKind.value,
        nowMs: Long = safeUptimeMillis(),
        hiddenPresetIds: Set<String> = emptySet(),
        estimatedBpm: Float = 104f,
        onsetFlux: Float = 0.24f
    ): AutoPresetSwitchDecision {
        synchronized(autoSwitchLock) {
            val currentTrackKey = buildTrackKey(track)
            val currentPackage = track.packageName.trim().lowercase()
            val transitionedToEmptyKey = activeTrackKey.isNotBlank() && currentTrackKey.isBlank()
            val packageChanged = currentPackage != activeTrackPackage &&
                (currentPackage.isNotBlank() || activeTrackPackage.isNotBlank())
            if ((currentTrackKey.isNotBlank() && currentTrackKey != activeTrackKey) ||
                transitionedToEmptyKey ||
                packageChanged
            ) {
                return onTrackChangedEvaluate236Presets(
                    track = track,
                    telemetry = telemetry,
                    effectiveTarget = effectiveTarget,
                    outputKind = outputKind,
                    nowMs = nowMs,
                    hiddenPresetIds = hiddenPresetIds
                )
            }

            // Honor per-song manual override until next song starts
            val overrideKey = manualOverrideTrackKey
            val resolvedKey = currentTrackKey.ifBlank { activeTrackKey.ifBlank { "__live_stream__" } }
            if (overrideKey != null && overrideKey == resolvedKey) {
                val fallbackPreset = activeAiPreset ?: CentroidBankEngine.getIndexed236Presets().first().preset
                return AutoPresetSwitchDecision(
                    shouldSwitch = false,
                    selectedPreset = fallbackPreset,
                    confidence = activeAiConfidence,
                    reason = "Manual override active for this song",
                    evaluatedCount = CentroidBankEngine.indexed236PresetCount(),
                    recommendedRampMs = DEFAULT_PRESET_RAMP_MS.toInt(),
                    suppressedByHysteresis = false,
                    pausedByManualOverride = true,
                    isTrackChangeEvaluation = false
                )
            }

            val currentPreset = activeAiPreset
            val evaluation = SelfImprovingAcousticCritic.evaluateAll236Presets(
                telemetry = telemetry,
                trackTitle = track.title,
                trackArtist = track.artist,
                trackPackageName = track.packageName,
                effectiveTarget = effectiveTarget,
                outputKind = outputKind,
                currentPresetId = currentPreset?.id,
                hiddenPresetIds = hiddenPresetIds,
                estimatedBpm = estimatedBpm,
                onsetFlux = onsetFlux
            )

            // First-ever selection on an active stream switches immediately
            if (currentPreset == null) {
                activeAiPreset = evaluation.topPreset
                activeAiConfidence = evaluation.confidence
                activeAiReason = evaluation.reason
                lastPresetSwitchMs = nowMs
                pendingChallengerId = null
                pendingChallengerSinceMs = 0L
                _snapshot.value = _snapshot.value.copy(
                    aiSelectedPresetId = evaluation.topPreset.id,
                    aiSelectedPresetTitle = evaluation.topPreset.title,
                    aiMatchConfidence = evaluation.confidence,
                    aiMatchReason = evaluation.reason,
                    aiEvaluatedPresetCount = evaluation.evaluatedCount,
                    manualOverridePausedForSong = false,
                    lastGainRampMs = DEFAULT_PRESET_RAMP_MS.toInt()
                )
                return AutoPresetSwitchDecision(
                    shouldSwitch = true,
                    selectedPreset = evaluation.topPreset,
                    confidence = evaluation.confidence,
                    reason = evaluation.reason,
                    evaluatedCount = evaluation.evaluatedCount,
                    recommendedRampMs = DEFAULT_PRESET_RAMP_MS.toInt(),
                    scoreMarginOverActive = evaluation.scoreMargin
                )
            }

            // Same preset still winning -> clear any challenger and refresh confidence/reason
            if (evaluation.topPreset.id == currentPreset.id) {
                pendingChallengerId = null
                pendingChallengerSinceMs = 0L
                activeAiConfidence = evaluation.confidence
                activeAiReason = evaluation.reason
                _snapshot.value = _snapshot.value.copy(
                    aiSelectedPresetId = currentPreset.id,
                    aiSelectedPresetTitle = currentPreset.title,
                    aiMatchConfidence = evaluation.confidence,
                    aiMatchReason = evaluation.reason,
                    aiEvaluatedPresetCount = evaluation.evaluatedCount
                )
                return AutoPresetSwitchDecision(
                    shouldSwitch = false,
                    selectedPreset = currentPreset,
                    confidence = evaluation.confidence,
                    reason = evaluation.reason,
                    evaluatedCount = evaluation.evaluatedCount,
                    recommendedRampMs = DEFAULT_PRESET_RAMP_MS.toInt(),
                    scoreMarginOverActive = 0f
                )
            }

            val currentScore = evaluation.scoreForPreset(currentPreset.id) ?: (evaluation.topScore - MID_SONG_HYSTERESIS_MARGIN)
            val marginOverActive = evaluation.topScore - currentScore
            val cooldownElapsed = (lastPresetSwitchMs == 0L) || ((nowMs - lastPresetSwitchMs) >= MID_SONG_SWITCH_COOLDOWN_MS)

            if (marginOverActive < MID_SONG_HYSTERESIS_MARGIN) {
                // Margin too narrow -> reset challenger to avoid mid-song thrashing
                pendingChallengerId = null
                pendingChallengerSinceMs = 0L
                return AutoPresetSwitchDecision(
                    shouldSwitch = false,
                    selectedPreset = currentPreset,
                    confidence = activeAiConfidence,
                    reason = activeAiReason.ifBlank { evaluation.reason },
                    evaluatedCount = evaluation.evaluatedCount,
                    recommendedRampMs = DEFAULT_PRESET_RAMP_MS.toInt(),
                    suppressedByHysteresis = true,
                    scoreMarginOverActive = marginOverActive
                )
            }

            if (pendingChallengerId != evaluation.topPreset.id) {
                pendingChallengerId = evaluation.topPreset.id
                pendingChallengerSinceMs = nowMs
                return AutoPresetSwitchDecision(
                    shouldSwitch = false,
                    selectedPreset = currentPreset,
                    confidence = activeAiConfidence,
                    reason = activeAiReason.ifBlank { evaluation.reason },
                    evaluatedCount = evaluation.evaluatedCount,
                    recommendedRampMs = DEFAULT_PRESET_RAMP_MS.toInt(),
                    suppressedByHysteresis = true,
                    scoreMarginOverActive = marginOverActive
                )
            }

            val heldMs = (nowMs - pendingChallengerSinceMs).coerceAtLeast(0L)
            if (heldMs >= MID_SONG_HYSTERESIS_HOLD_MS && cooldownElapsed) {
                activeAiPreset = evaluation.topPreset
                activeAiConfidence = evaluation.confidence
                activeAiReason = evaluation.reason
                lastPresetSwitchMs = nowMs
                pendingChallengerId = null
                pendingChallengerSinceMs = 0L
                _snapshot.value = _snapshot.value.copy(
                    aiSelectedPresetId = evaluation.topPreset.id,
                    aiSelectedPresetTitle = evaluation.topPreset.title,
                    aiMatchConfidence = evaluation.confidence,
                    aiMatchReason = evaluation.reason,
                    aiEvaluatedPresetCount = evaluation.evaluatedCount,
                    manualOverridePausedForSong = false,
                    lastGainRampMs = DEFAULT_PRESET_RAMP_MS.toInt()
                )
                return AutoPresetSwitchDecision(
                    shouldSwitch = true,
                    selectedPreset = evaluation.topPreset,
                    confidence = evaluation.confidence,
                    reason = evaluation.reason,
                    evaluatedCount = evaluation.evaluatedCount,
                    recommendedRampMs = DEFAULT_PRESET_RAMP_MS.toInt(),
                    suppressedByHysteresis = false,
                    scoreMarginOverActive = marginOverActive
                )
            }

            return AutoPresetSwitchDecision(
                shouldSwitch = false,
                selectedPreset = currentPreset,
                confidence = activeAiConfidence,
                reason = activeAiReason.ifBlank { evaluation.reason },
                evaluatedCount = evaluation.evaluatedCount,
                recommendedRampMs = DEFAULT_PRESET_RAMP_MS.toInt(),
                suppressedByHysteresis = true,
                scoreMarginOverActive = marginOverActive
            )
        }
    }

    /**
     * Smoothstep interpolation of 10-band EQ gains (`from` -> `to`) across `progress01 in 0..1`
     * used for click-free `300–400 ms` (`350 ms`) hardware EQ transitions.
     */
    fun interpolateBands10(
        fromBands: List<Float>,
        toBands: List<Float>,
        progress01: Float
    ): List<Float> {
        val t = progress01.coerceIn(0f, 1f)
        val eased = t * t * (3f - 2f * t)
        return List(10) { i ->
            val a = fromBands.getOrElse(i) { 0f }.let { if (it.isFinite()) it else 0f }
            val b = toBands.getOrElse(i) { 0f }.let { if (it.isFinite()) it else 0f }
            val v = a + (b - a) * eased
            if (v.isFinite()) v.coerceIn(-12f, 12f) else 0f
        }
    }

    /** Resets internal 236-preset auto-switch coordinator state (for deterministic unit tests). */
    fun resetAutoPresetSwitchStateForTest() {
        synchronized(autoSwitchLock) {
            activeTrackKey = ""
            activeTrackPackage = ""
            activeAiPreset = null
            activeAiConfidence = 0f
            activeAiReason = ""
            lastPresetSwitchMs = 0L
            pendingChallengerId = null
            pendingChallengerSinceMs = 0L
            manualOverrideTrackKey = null
            manualOverridePresetId = null
            manualOverridePresetTitle = null
            _snapshot.value = _snapshot.value.copy(
                aiSelectedPresetId = null,
                aiSelectedPresetTitle = null,
                aiMatchConfidence = 0f,
                aiMatchReason = "",
                aiEvaluatedPresetCount = 236,
                manualOverridePausedForSong = false
            )
        }
    }
}
