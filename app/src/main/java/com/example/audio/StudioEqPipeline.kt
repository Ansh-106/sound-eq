package com.example.audio

import android.content.Context
import com.example.dsp.AllGenreMusicManifold100M
import com.example.dsp.DeviceCalibrationEngine
import com.example.dsp.PahariMusicManifold100M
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
     * Initializes all read-only indexed `MappedByteBuffer` banks on `Dispatchers.IO`.
     * Must NEVER be called synchronously on the Main thread.
     */
    fun initializeManifoldsOffMain(context: Context) {
        val appContext = context.applicationContext
        StudioAudioRuntime.getBankEngine(appContext).ensureInitialized()
        StudioAudioRuntime.getPhoneSpeakerManifold(appContext).ensureInitialized()
        StudioAudioRuntime.getDeviceManifold100M(appContext).ensureInitialized()
        StudioAudioRuntime.getPahariManifold100M(appContext).ensureInitialized()
        StudioAudioRuntime.getAllGenreManifold100M(appContext).ensureInitialized()
        StudioAudioRuntime.getAbsoluteManifold1B(appContext).ensureInitialized()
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
        val subtitle = StudioEqTileService.formatTileSubtitle(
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

    /**
     * Single synchronized Layer-3 DSP dispatch path for full profile updates.
     * Prevents `applyProfile(...)` and the 12.5 Hz `[FLOW]` motion loop from competing
     * or overwriting each other's independent Left/Right Post-EQ state.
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
        lockedNodes: Set<String>
    ) {
        synchronized(dspSyncLock) {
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
        }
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
}
