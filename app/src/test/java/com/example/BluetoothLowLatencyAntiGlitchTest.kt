package com.example

import android.app.Application
import android.media.AudioDeviceInfo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioTelemetryMonitor
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.dsp.HardwareDspController
import com.example.dsp.Master360MotionEngine
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceProfile
import com.example.model.EqBandHelper
import com.example.model.EqMode
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import com.example.viewmodel.StudioEqViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BluetoothLowLatencyAntiGlitchTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "studio_eq_data").deleteRecursively()
        resetRuntimeState()
    }

    @After
    fun tearDown() {
        resetRuntimeState()
        File(app.filesDir, "studio_eq_data").deleteRecursively()
    }

    private fun resetRuntimeState() {
        StudioAudioRuntime.bluetoothConnectGrantedOverride = true
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.updateUiForeground(true)
        StudioAudioRuntime.updateScreenInteractive(true)
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false
        StudioAudioRuntime.hardwareDsp.release()
        StudioEqPipeline.resetBluetoothFlowThrottleForTest()
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker",
            kind = ConnectedOutputKind.PHONE_SPEAKER
        )
    }

    @Test
    fun bluetoothFlowTickThrottle_enforces220msIntervalOnBtSpeakerAndEarbuds() {
        val btDevices = listOf(
            ConnectedOutputKind.BLUETOOTH_SPEAKER to "Boult BassBox Q60",
            ConnectedOutputKind.BLUETOOTH_HEADPHONES to "Sony WH-1000XM5"
        )
        for ((kind, name) in btDevices) {
            StudioEqPipeline.resetBluetoothFlowThrottleForTest()
            StudioAudioRuntime.updateDetectedOutput(
                target = AudioTarget.BLUETOOTH,
                deviceName = name,
                kind = kind
            )
            val profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
                soundSeparationEnabled = true,
                soundSeparationMode = SoundSeparationMode.AUTO_AI
            )

            // First tick at t=1000 ms dispatches immediately
            assertTrue(
                StudioEqPipeline.dispatchSynchronizedFlowTick(
                    masterX = 0.50f,
                    masterY = 0.50f,
                    profile = profile,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    bypass = false,
                    clippingGuard = true,
                    nowUptimeMs = 1_000L
                )
            )
            // Small orbit increments within < 220 ms (80 ms, 160 ms, 219 ms) must be throttled
            assertFalse(
                StudioEqPipeline.dispatchSynchronizedFlowTick(
                    masterX = 0.52f,
                    masterY = 0.51f,
                    profile = profile,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    bypass = false,
                    clippingGuard = true,
                    nowUptimeMs = 1_080L
                )
            )
            assertFalse(
                StudioEqPipeline.dispatchSynchronizedFlowTick(
                    masterX = 0.53f,
                    masterY = 0.52f,
                    profile = profile,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    bypass = false,
                    clippingGuard = true,
                    nowUptimeMs = 1_160L
                )
            )
            assertFalse(
                StudioEqPipeline.dispatchSynchronizedFlowTick(
                    masterX = 0.54f,
                    masterY = 0.52f,
                    profile = profile,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    bypass = false,
                    clippingGuard = true,
                    nowUptimeMs = 1_219L
                )
            )
            // At >= 220 ms interval (1220 ms), the tick dispatches cleanly
            assertTrue(
                StudioEqPipeline.dispatchSynchronizedFlowTick(
                    masterX = 0.55f,
                    masterY = 0.53f,
                    profile = profile,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    bypass = false,
                    clippingGuard = true,
                    nowUptimeMs = 1_220L
                )
            )
            assertEquals(3L, StudioEqPipeline.bluetoothFlowTicksThrottledCount)
            assertEquals(2L, StudioEqPipeline.bluetoothFlowTicksDispatchedCount)
            assertEquals(220L, StudioEqPipeline.BLUETOOTH_FLOW_TICK_INTERVAL_MS)
        }
    }

    @Test
    fun hardwareDspOnBluetooth_skipsSub015DbDeltas_neverRecreatesDp_andUsesLowLatencyTimings() {
        val dsp = HardwareDspController()
        dsp.isBluetoothOutputRoute = true

        assertEquals(0.15f, dsp.resolvedDbWriteEpsilon(AudioTarget.BLUETOOTH), 0.0001f)
        val btTimings = dsp.resolveLowLatencyTimingsForTarget(AudioTarget.BLUETOOTH)
        assertTrue("BT MBC attack must stay <= 12.5 ms", btTimings.mbcMaxAttackMs <= 12.5f)
        assertTrue("BT MBC release must stay <= 88 ms", btTimings.mbcMaxReleaseMs <= 88.0f)
        assertEquals(1.0f, btTimings.limiterAttackMs, 0.01f)
        assertEquals(36.0f, btTimings.limiterReleaseMs, 0.01f)

        val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            eqMode = EqMode.TEN_BAND,
            bands = listOf(2.0f, 1.5f, 0.5f, 0f, 0.5f, 1.0f, 1.2f, 1.5f, 1.8f, 1.0f),
            soundSeparationEnabled = true
        )

        dsp.applyProfile(
            profile = baseProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true,
            audioSessionId = 0
        )
        assertTrue("DynamicsProcessing must be attached cleanly", dsp.isAttached)
        assertFalse("DynamicsProcessing should not be on legacy fallback", dsp.usingLegacyFallback)
        val attachCountAfterInit = dsp.dynamicsAttachCount
        assertEquals(1, attachCountAfterInit)

        val execBeforeSubEpsilon = dsp.hardwareBinderWriteExecutedCount
        val savedBeforeSubEpsilon = dsp.hardwareBinderWriteSavedCount

        // Sub-0.15 dB tweak across bands (0.08 dB) and session change (Reel video session 199)
        // must skip redundant hardware Binder writes and NEVER recreate DynamicsProcessing
        val subEpsilonProfile = baseProfile.copy(
            bands = baseProfile.bands.mapIndexed { idx, g -> if (idx == 4) g + 0.08f else g }
        )
        dsp.applyProfile(
            profile = subEpsilonProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true,
            audioSessionId = 199
        )
        assertEquals(
            "DynamicsProcessing must NEVER release/recreate on BT Reel session switch",
            attachCountAfterInit,
            dsp.dynamicsAttachCount
        )
        assertEquals(
            "Sub-0.15 dB delta must execute 0 Binder writes on Bluetooth",
            execBeforeSubEpsilon,
            dsp.hardwareBinderWriteExecutedCount
        )
        assertTrue(
            "Sub-0.15 dB delta must increment saved Binder write counter",
            dsp.hardwareBinderWriteSavedCount > savedBeforeSubEpsilon
        )

        // Switching 10-band -> 15-band -> Parametric on BT keeps DynamicsProcessing alive in-place
        val execBeforeRealChange = dsp.hardwareBinderWriteExecutedCount
        val fifteenBandProfile = baseProfile.copy(
            eqMode = EqMode.FIFTEEN_BAND,
            bands15 = EqBandHelper.resample10To15(baseProfile.bands).mapIndexed { idx, g ->
                if (idx == 2) g + 0.85f else g
            }
        )
        dsp.applyProfile(
            profile = fifteenBandProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true,
            audioSessionId = 205
        )
        val peqProfile = fifteenBandProfile.copy(eqMode = EqMode.PARAMETRIC)
        dsp.applyProfile(
            profile = peqProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true,
            audioSessionId = 212
        )
        assertEquals(
            "DynamicsProcessing must stay attached in-place across 10/15/PEQ switches on BT",
            attachCountAfterInit,
            dsp.dynamicsAttachCount
        )
        assertTrue(
            "Meaningful >= 0.15 dB EQ changes must apply to hardware Binder",
            dsp.hardwareBinderWriteExecutedCount > execBeforeRealChange
        )
    }

    @Test
    fun bluetoothVideoReels_debounces350ms_pausesOrbit_preservesPerAppAndManualDolby() {
        val vm = StudioEqViewModel(app)
        vm.selectTarget(AudioTarget.AUTO)
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateUiForeground(false)

        // Simulate Bluetooth Speaker connection (Boult BassBox Q60)
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "Boult BassBox Q60",
            bluetoothDeviceClass = 0x200414,
            context = app
        )
        assertTrue(StudioAudioRuntime.isBluetoothOutputActive())
        assertEquals(350L, StudioAudioRuntime.BLUETOOTH_VIDEO_SWITCH_DEBOUNCE_MS)

        // Rapidly scroll through Instagram Reels & YouTube Shorts (< 350 ms apart)
        val cancelledBefore = vm.btVideoTrackDebounceCancelledCount
        val executedBefore = vm.btVideoTrackDebounceExecutedCount

        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(title = "Reel Clip 1", artist = "creator_a", packageName = "com.instagram.android", isPlaying = true)
        )
        Thread.sleep(60)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(title = "Reel Clip 2", artist = "creator_b", packageName = "com.instagram.android", isPlaying = true)
        )
        Thread.sleep(60)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(title = "YouTube Short 3", artist = "creator_c", packageName = "com.google.android.youtube", isPlaying = true)
        )
        Thread.sleep(60)

        // While rapid scrolling is inside the 350 ms window, earlier switches must be debounced/cancelled
        assertTrue(
            "Rapid Reel switches on Bluetooth must cancel earlier pending SongIq jobs",
            vm.btVideoTrackDebounceCancelledCount - cancelledBefore >= 2
        )
        assertEquals(
            "No SongIq preset switch may fire before the 350 ms BT video debounce window completes",
            executedBefore,
            vm.btVideoTrackDebounceExecutedCount
        )

        // Motion runtime must pause rapid [FLOW] 360° orbit during BT video playback to minimize A/V lag
        val motionDuringBtVideo = StudioAudioRuntime.resolveActiveMotionParameters(musicPlaying = true)
        assertFalse("Orbit motion must pause during BT video playback", motionDuringBtVideo.shouldMove)
        assertTrue(StudioAudioRuntime.isBluetoothVideoPlaybackActive())
        assertTrue(StudioAudioRuntime.shouldUseZeroJitterVideoSyncMode())

        // EQ & Sound Separation remain active on BT video
        assertTrue(vm.uiState.value.profile.soundSeparationEnabled)
        assertFalse(vm.uiState.value.bypass)

        // Wait past the 350 ms debounce window and confirm final Reel executes once cleanly
        Thread.sleep(480)
        assertEquals(
            "Exactly 1 debounced SongIq run should execute after scrolling settles",
            executedBefore + 1,
            vm.btVideoTrackDebounceExecutedCount
        )

        // Manual Dolby Atmos Synergy OFF: must NOT auto-enable Dolby stacking during BT video
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = true
        val (autoDolbyDuringBtVideo, autoDolbyLabel) = StudioAudioRuntime.refreshDolbyAtmosState(app)
        assertFalse(
            "Dolby stacking must NOT auto-enable during Bluetooth video playback",
            autoDolbyDuringBtVideo
        )
        assertEquals("Paused for BT Video Sync", autoDolbyLabel)

        // Manual Dolby Atmos Synergy ON by user: must remain untouched!
        vm.setDolbyAtmosSynergyAuto(true)
        assertTrue("User manual Dolby Atmos Synergy switch must stay ON", vm.uiState.value.dolbyAtmosSynergyAuto)
        assertTrue(StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)
        vm.setDolbyAtmosSynergyAuto(false)

        // Per-App Auto Profiles must still work immediately for video apps
        if (!vm.uiState.value.perAppAutoProfilesEnabled) {
            vm.togglePerAppAutoProfiles()
        }
        vm.upsertPerAppRule(
            packageName = "com.netflix.mediaclient",
            appLabel = "Netflix",
            presetIdOrMode = "master:${MasterDspMode.CINEMA_SURROUND.id}",
            displayLabel = "Cinema Surround"
        )
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(title = "Sci-Fi Episode 1", artist = "Netflix", packageName = "com.netflix.mediaclient", isPlaying = true)
        )
        Thread.sleep(80)
        assertEquals(
            MasterDspMode.CINEMA_SURROUND,
            vm.uiState.value.profile.masterDsp
        )
        assertTrue(
            vm.uiState.value.activePerAppRuleLabel?.contains("Netflix") == true
        )

        // Switching back to Spotify audio resumes normal [FLOW] 360° orbit choreography immediately
        vm.setMaster360OrbitEnabled(true)
        vm.setMasterOrbitMode(MasterOrbitMode.ORBIT_360)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(title = "Bhangra Dhol Anthem", artist = "Diljit Dosanjh", packageName = "com.spotify.music", isPlaying = true)
        )
        StudioAudioRuntime.applyAiMasterChoreography(
            Master360MotionEngine.AiMasterChoreographyDecision(
                shouldRotate = true,
                effectivePattern = MasterOrbitMode.ORBIT_360,
                recommendedSpeed = 0.65f,
                recommendedRadius = 0.24f,
                directiveLabel = "ORBIT 360 • LIVE"
            ),
            isAudioActive = true
        )
        assertFalse(StudioAudioRuntime.isBluetoothVideoPlaybackActive())
        assertTrue(
            "Orbit must resume smoothly when switching back to Spotify music",
            StudioAudioRuntime.resolveActiveMotionParameters(musicPlaying = true).shouldMove
        )
    }

    @Test
    fun audioTelemetryMonitor_keepsStableSessionZeroOnBluetoothVideoStarts() {
        val monitor = AudioTelemetryMonitor(app)
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "JBL Flip 6",
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER
        )
        monitor.simulateRunningSessionForTest(running = true, sessionId = 0)
        assertEquals(0, monitor.attachedSessionIdForTest())

        // Multiple short Reel/video audio session transitions must NOT tear down or recreate Visualizer
        monitor.rebindSessionIfNeeded(401)
        monitor.rebindSessionIfNeeded(402)
        monitor.rebindSessionIfNeeded(403)

        assertEquals(0, monitor.visualizerTeardownCount)
        assertEquals(3, monitor.btStableRebindSkipCount)
        assertEquals(0, monitor.attachedSessionIdForTest())
    }
}
