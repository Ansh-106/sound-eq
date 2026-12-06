package com.example

import android.app.Application
import android.bluetooth.BluetoothClass
import android.media.AudioDeviceInfo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.data.StudioStorageRepository
import com.example.dsp.DeviceAcousticManifold100M
import com.example.dsp.DeviceMediaAgent
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DetectedOutputDevice
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.SpatialRenderMode
import com.example.viewmodel.StudioEqViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DeviceMediaAgentRobolectricTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        clearPersistedData()
        resetRuntime()
    }

    @After
    fun tearDown() {
        resetRuntime()
        clearPersistedData()
    }

    private fun clearPersistedData() {
        File(app.filesDir, "studio_eq_data").deleteRecursively()
    }

    private fun resetRuntime() {
        StudioAudioRuntime.bluetoothConnectGrantedOverride = true
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker"
        )
    }

    @Test
    fun boultBassBoxVariants_alwaysClassifyAsPartySpeaker_neverCarAudio() {
        val vm = StudioEqViewModel(app)
        val manifold = DeviceAcousticManifold100M(File(app.filesDir, "dsp_banks"))

        for (variant in listOf("Boult BassBox Q60", "BOULT BASSBOX Q60", "BassBox Q60")) {
            val detected = StudioAudioRuntime.simulateOutputRoute(
                type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                productName = variant,
                context = app
            )
            assertEquals(
                "'$variant' must resolve to BLUETOOTH_SPEAKER",
                ConnectedOutputKind.BLUETOOTH_SPEAKER,
                detected.kind
            )
            val state = vm.uiState.value
            assertEquals(
                "'$variant' must match PARTY_SPEAKER",
                DeviceCategory100M.PARTY_SPEAKER,
                state.matched100MCategory
            )
            assertNotEquals(DeviceCategory100M.CAR_AUDIO, state.matched100MCategory)
            assertEquals("Bluetooth Speaker", state.activeDeviceCategoryLabel)
            assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, state.profile.spatialMode)
            assertTrue(state.profile.limiterCeilingDb <= -0.5f)
            assertTrue(
                "Badge for '$variant' should reference Boult BassBox Q60 (was '${state.matched100MBadge}')",
                state.matched100MBadge?.contains("Boult BassBox Q60") == true
            )

            // Also verify direct 100M lookup never touches CAR_AUDIO
            val directMatch = manifold.matchOnConnect(
                productName = variant,
                rawDeviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER
            )
            assertEquals(DeviceCategory100M.PARTY_SPEAKER, directMatch.category)
        }
    }

    @Test
    fun genericBluetoothAudio_doesNotMatchFactoryCarStereo_defaultsToEarbuds() {
        val vm = StudioEqViewModel(app)

        for (genericName in listOf("Bluetooth Audio", "Bluetooth Device", "BT Media Audio")) {
            val detected = StudioAudioRuntime.simulateOutputRoute(
                type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                productName = genericName,
                context = app
            )
            assertEquals(ConnectedOutputKind.BLUETOOTH_HEADPHONES, detected.kind)
            val state = vm.uiState.value
            assertEquals(
                "'$genericName' must default to TWS_EARBUDS, not CAR_AUDIO",
                DeviceCategory100M.TWS_EARBUDS,
                state.matched100MCategory
            )
            assertNotEquals(DeviceCategory100M.CAR_AUDIO, state.matched100MCategory)
            assertFalse(
                "'$genericName' badge must NEVER mention Factory Car Stereo (was '${state.matched100MBadge}')",
                state.matched100MBadge?.contains("Car Stereo", ignoreCase = true) == true
            )
            assertEquals("Bluetooth Earbuds / Headphones", state.activeDeviceCategoryLabel)
        }
    }

    @Test
    fun namedDevicesAndBluetoothClass_classifyAccurately_withoutFalseCarTriggers() {
        val vm = StudioEqViewModel(app)

        // 1. JBL PartyBox -> PARTY_SPEAKER
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "JBL PartyBox", app)
        assertEquals(DeviceCategory100M.PARTY_SPEAKER, vm.uiState.value.matched100MCategory)

        // 2. boAt Airdopes -> TWS_EARBUDS
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "boAt Airdopes", app)
        assertEquals(DeviceCategory100M.TWS_EARBUDS, vm.uiState.value.matched100MCategory)

        // 3. Automotive head units -> CAR_AUDIO
        for (carName in listOf("Car Multimedia", "Pioneer DEH-X", "Suzuki SmartPlay")) {
            StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, carName, app)
            assertEquals(
                "'$carName' must classify as CAR_AUDIO",
                DeviceCategory100M.CAR_AUDIO,
                vm.uiState.value.matched100MCategory
            )
            assertEquals("Car Audio", vm.uiState.value.activeDeviceCategoryLabel)
        }

        // 4. Generic name WITH BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> CAR_AUDIO
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "Bluetooth Audio",
            context = app,
            bluetoothDeviceClass = BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
        )
        assertEquals(DeviceCategory100M.CAR_AUDIO, vm.uiState.value.matched100MCategory)

        // 5. Phone Internal Speaker -> PHONE_SPEAKER + 5M active
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Phone Internal Speaker", app)
        assertEquals(DeviceCategory100M.PHONE_SPEAKER, vm.uiState.value.matched100MCategory)
        assertEquals("Phone Speaker", vm.uiState.value.activeDeviceCategoryLabel)
        assertTrue(vm.uiState.value.phoneManifold5MActive)

        // 6. Substring/model-code safety: "Cardioid Mic X1" or "S20 Audio" must NOT trigger CAR_AUDIO
        val nonCar = DeviceMediaAgent.classifyDevice(
            DetectedOutputDevice(
                target = AudioTarget.BLUETOOTH,
                deviceName = "Cardioid S20 X1",
                rawType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            )
        )
        assertNotEquals(DeviceCategory100M.CAR_AUDIO, nonCar.category)
    }

    @Test
    fun manualDeviceTypeOverride_persistsAcrossSessions_andWinsOnReconnect() {
        val initialUpdates = StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount
        val vm1 = StudioEqViewModel(app)

        // Connect generic/ambiguous Bluetooth name -> starts as TWS_EARBUDS
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "Custom BT Box 99",
            context = app
        )
        assertEquals(DeviceCategory100M.TWS_EARBUDS, vm1.uiState.value.matched100MCategory)

        // User taps Change Type -> BT Speaker (PARTY_SPEAKER)
        vm1.setManualDeviceTypeOverride(DeviceCategory100M.PARTY_SPEAKER)
        assertEquals(DeviceCategory100M.PARTY_SPEAKER, vm1.uiState.value.matched100MCategory)
        assertEquals("Bluetooth Speaker", vm1.uiState.value.activeDeviceCategoryLabel)
        assertTrue(vm1.uiState.value.activeDeviceTypeManualOverride)
        assertTrue(
            "Manual device type change must push to HardwareDspController in-place",
            StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount > initialUpdates
        )

        // Wait briefly for IO persistence of settings
        Thread.sleep(250)

        // Recreate ViewModel & simulate disconnecting to Phone Speaker then reconnecting "Custom BT Box 99"
        val vm2 = StudioEqViewModel(app)
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            productName = "Phone Internal Speaker",
            context = app
        )
        assertEquals(DeviceCategory100M.PHONE_SPEAKER, vm2.uiState.value.matched100MCategory)

        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "Custom BT Box 99",
            context = app
        )
        assertEquals(
            "Saved manual override must win on reconnect in new ViewModel",
            DeviceCategory100M.PARTY_SPEAKER,
            vm2.uiState.value.matched100MCategory
        )
        assertTrue(vm2.uiState.value.activeDeviceTypeManualOverride)
        assertEquals(ConnectedOutputKind.BLUETOOTH_SPEAKER, vm2.uiState.value.liveOutputKind)

        // Clearing override restores automatic classification
        vm2.clearManualDeviceTypeOverride()
        assertFalse(vm2.uiState.value.activeDeviceTypeManualOverride)
        assertEquals(DeviceCategory100M.TWS_EARBUDS, vm2.uiState.value.matched100MCategory)
    }

    @Test
    fun stalePersistedSpeakerAsCarAudio_isAutoCorrectedToPartySpeakerOnLoad() {
        val storage = StudioStorageRepository(File(app.filesDir, "studio_eq_data"))
        val poisonedCarProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            profileName = "100M: Factory Car Stereo • Car Audio",
            stereoLayoutName = "Car Cabin Reference",
            spatialMode = SpatialRenderMode.BINAURAL,
            bands = listOf(5.0f, 3.5f, -2.5f, 0.5f, 1.0f, 1.5f, 2.0f, 1.0f, 0.5f, 0.0f),
            limiterCeilingDb = -0.3f
        )
        // Seed stale pre-fix bad cache in BOTH preferred_device_presets.json and device_memory.json
        storage.savePreferredDeviceProfiles(
            mapOf(
                "car_audio::boult bassbox q60" to poisonedCarProfile,
                "bt_speaker::jbl flip 6" to poisonedCarProfile.copy(profileName = "Matched: Car Audio • JBL Flip 6")
            )
        )
        storage.saveDeviceMemory(
            mapOf(
                AudioTarget.AUTO to poisonedCarProfile.copy(profileName = "100M: Boult BassBox Q60 • Car Audio"),
                AudioTarget.BLUETOOTH to poisonedCarProfile.copy(profileName = "100M: Boult BassBox Q60 • Factory Car Stereo"),
                AudioTarget.PHONE_SPEAKER to DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER),
                AudioTarget.WIRED_USB to DeviceProfile.defaultFor(AudioTarget.WIRED_USB)
            )
        )

        // 1. Direct repository load auto-purges/re-classifies stale speaker-as-car entries to PARTY_SPEAKER (Speaker XTC Wide)
        val cleanedPreferred = storage.loadPreferredDeviceProfiles()
        assertFalse(
            "Stale car_audio:: key for Boult BassBox Q60 must be purged",
            cleanedPreferred.containsKey("car_audio::boult bassbox q60")
        )
        val fixedBassBox = cleanedPreferred["bt_speaker::boult bassbox q60"]
        assertTrue("Re-classified Boult BassBox Q60 entry should exist under bt_speaker::", fixedBassBox != null)
        assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, fixedBassBox!!.spatialMode)
        assertFalse(DeviceMediaAgent.isStaleCarAudioProfile(fixedBassBox))

        val fixedFlip = cleanedPreferred["bt_speaker::jbl flip 6"]
        assertTrue(fixedFlip != null)
        assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, fixedFlip!!.spatialMode)
        assertFalse(DeviceMediaAgent.isStaleCarAudioProfile(fixedFlip))

        val cleanedMemory = storage.loadDeviceMemory()
        assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, cleanedMemory[AudioTarget.AUTO]!!.spatialMode)
        assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, cleanedMemory[AudioTarget.BLUETOOTH]!!.spatialMode)
        assertFalse(DeviceMediaAgent.isStaleCarAudioProfile(cleanedMemory[AudioTarget.AUTO]!!))

        // 2. Starting ViewModel and connecting "Boult BassBox Q60" classifies as PARTY_SPEAKER (Speaker XTC Wide)
        val vm = StudioEqViewModel(app)
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "Boult BassBox Q60",
            context = app
        )
        val state = vm.uiState.value
        assertEquals(DeviceCategory100M.PARTY_SPEAKER, state.matched100MCategory)
        assertEquals("Bluetooth Speaker", state.activeDeviceCategoryLabel)
        assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, state.profile.spatialMode)
        assertFalse(DeviceMediaAgent.isStaleCarAudioProfile(state.profile))
    }

    @Test
    fun manualActiveTarget_doesNotAutoApplyProfileWhenBluetoothConnectsOrDisconnects() {
        val vm = StudioEqViewModel(app)

        // User explicitly selects Phone Speaker (Auto-Route OFF) and customizes EQ + Master DSP
        vm.selectTarget(AudioTarget.PHONE_SPEAKER)
        vm.setBandGain(0, 5.5f)
        vm.setBandGain(5, -3.5f)
        vm.selectMasterDsp(MasterDspMode.STUDIO_GLUE)

        val lockedProfileBefore = vm.uiState.value.profile
        val lockedBadgeBefore = vm.uiState.value.matched100MBadge
        val lockedCategoryBefore = vm.uiState.value.matched100MCategory
        val dspUpdatesBefore = StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount

        // Connecting a Bluetooth speaker while activeTarget != AUTO must NOT overwrite EQ/DSP/Hardware
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "Boult BassBox Q60",
            context = app
        )

        assertEquals(AudioTarget.PHONE_SPEAKER, vm.uiState.value.activeTarget)
        assertEquals(lockedProfileBefore.bands, vm.uiState.value.profile.bands)
        assertEquals(lockedProfileBefore.masterDsp, vm.uiState.value.profile.masterDsp)
        assertEquals(lockedProfileBefore.spatialMode, vm.uiState.value.profile.spatialMode)
        assertEquals(lockedProfileBefore.preampDb, vm.uiState.value.profile.preampDb, 0.001f)
        assertEquals(lockedBadgeBefore, vm.uiState.value.matched100MBadge)
        assertEquals(lockedCategoryBefore, vm.uiState.value.matched100MCategory)
        assertEquals(
            "HardwareDspController must NOT be overwritten when activeTarget != AUTO",
            dspUpdatesBefore,
            StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount
        )
        // Passive live hardware telemetry still reports connected device name cleanly
        assertEquals("Boult BassBox Q60", vm.uiState.value.liveDeviceName)

        // Disconnecting back to Phone Internal Speaker also must NOT alter custom EQ/DSP
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            productName = "Phone Internal Speaker",
            context = app
        )
        assertEquals(lockedProfileBefore.bands, vm.uiState.value.profile.bands)
        assertEquals(lockedProfileBefore.masterDsp, vm.uiState.value.profile.masterDsp)
        assertEquals(dspUpdatesBefore, StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount)
    }

    @Test
    fun changeTypeManualOverride_persistsAcrossDisconnectReconnectWithoutSnapBack() {
        val vm = StudioEqViewModel(app)

        // Connect Boult BassBox Q60 (auto-classifies as PARTY_SPEAKER)
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "Boult BassBox Q60",
            context = app
        )
        assertEquals(DeviceCategory100M.PARTY_SPEAKER, vm.uiState.value.matched100MCategory)

        // User explicitly taps Change Type -> Home Theater
        val updatesBeforeOverride = StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount
        vm.setManualDeviceTypeOverride(DeviceCategory100M.HOME_THEATER)
        assertEquals(DeviceCategory100M.HOME_THEATER, vm.uiState.value.matched100MCategory)
        assertEquals("Home Theater", vm.uiState.value.activeDeviceCategoryLabel)
        assertTrue(vm.uiState.value.activeDeviceTypeManualOverride)
        assertTrue(StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount > updatesBeforeOverride)

        // Simulate disconnect to Phone Speaker and reconnect to Boult BassBox Q60 in SAME session
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            productName = "Phone Internal Speaker",
            context = app
        )
        assertEquals(DeviceCategory100M.PHONE_SPEAKER, vm.uiState.value.matched100MCategory)

        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "Boult BassBox Q60",
            context = app
        )
        assertEquals(DeviceCategory100M.HOME_THEATER, vm.uiState.value.matched100MCategory)
        assertEquals("Home Theater", vm.uiState.value.activeDeviceCategoryLabel)
        assertTrue(vm.uiState.value.activeDeviceTypeManualOverride)

        // Wait for serialized disk persistence, then verify across fresh ViewModel restart + reconnect
        Thread.sleep(250)
        val vmRestarted = StudioEqViewModel(app)
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            productName = "Phone Internal Speaker",
            context = app
        )
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "Boult BassBox Q60",
            context = app
        )
        assertEquals(
            "Explicit Change Type override must survive app restart + reconnect without snapping back",
            DeviceCategory100M.HOME_THEATER,
            vmRestarted.uiState.value.matched100MCategory
        )
        assertTrue(vmRestarted.uiState.value.activeDeviceTypeManualOverride)
    }
}
