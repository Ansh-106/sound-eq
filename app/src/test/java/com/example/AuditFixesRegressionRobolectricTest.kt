package com.example

import android.app.Application
import android.bluetooth.BluetoothManager
import android.media.AudioDeviceInfo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.data.StudioStorageRepository
import com.example.dsp.HardwareDspController
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.EqBandHelper
import com.example.model.EqMode
import com.example.model.IndustryPresetCatalog
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.viewmodel.StudioEqViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesRegressionRobolectricTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "studio_eq_data").deleteRecursively()
        resetRuntime()
    }

    @After
    fun tearDown() {
        resetRuntime()
        File(app.filesDir, "studio_eq_data").deleteRecursively()
    }

    private fun resetRuntime() {
        StudioAudioRuntime.bluetoothConnectGrantedOverride = true
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
    }

    @Test
    fun bluetoothDetection_neverFallsBackToArbitraryBondedDevicesWhenNoA2dpConnected() {
        val btMgr = app.getSystemService(BluetoothManager::class.java)
        val adapter = btMgr?.adapter
        assertNotNull(adapter)
        val shadowAdapter = Shadows.shadowOf(adapter)
        val fakeCar = adapter!!.getRemoteDevice("AA:BB:CC:DD:EE:FF")
        Shadows.shadowOf(fakeCar).setName("Honda HandsFreeLink Car Audio")
        shadowAdapter.setBondedDevices(setOf(fakeCar))

        // Generic Bluetooth A2DP descriptor with NO actively connected A2DP proxy device
        val detected = StudioAudioRuntime.resolvePrimaryOutputFromDescriptors(
            descriptors = listOf(
                StudioAudioRuntime.RawOutputDescriptor(
                    type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    productName = "Bluetooth Audio"
                )
            ),
            context = app
        )

        assertFalse(
            "Must NEVER guess an arbitrary unconnected bonded car stereo from bondedDevices",
            detected.deviceName.contains("Honda", ignoreCase = true) ||
                detected.deviceName.contains("Car", ignoreCase = true)
        )
        assertEquals("Bluetooth Audio", detected.deviceName)
        assertEquals(ConnectedOutputKind.BLUETOOTH_HEADPHONES, detected.kind)
    }

    @Test
    fun masterAiAccessOff_preventsDeviceMediaAgentAnd1BManifoldFromOverwritingManualPeq() {
        val vm = StudioEqViewModel(app)
        vm.selectTarget(AudioTarget.AUTO)
        vm.setEqMode(EqMode.PARAMETRIC)

        // Ensure Master AI Access is OFF while section aiPeqEnabled remains true
        if (vm.uiState.value.aiAccessEnabled) {
            vm.toggleAiAccess()
        }
        assertFalse(vm.uiState.value.aiAccessEnabled)

        // Manually customize PEQ Band 0 and Band 4
        vm.updatePeqBand(bandIndex = 0, centerHz = 45, gainDb = 4.2f, q = 1.85f, filterType = PeqFilterType.LOW_SHELF)
        vm.updatePeqBand(bandIndex = 4, centerHz = 1150, gainDb = -3.1f, q = 3.20f, filterType = PeqFilterType.PEAK)
        val expectedBand0 = vm.uiState.value.profile.peqBands[0]
        val expectedBand4 = vm.uiState.value.profile.peqBands[4]

        // Connect a new Bluetooth speaker with Auto-Route ON & Master AI Access OFF
        StudioAudioRuntime.simulateOutputRoute(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "JBL PartyBox 310",
            context = app
        )

        val decision = com.example.dsp.DeviceMediaAgent(
            deviceManifold100M = StudioAudioRuntime.getDeviceManifold100M(app),
            phoneManifold = StudioAudioRuntime.getPhoneSpeakerManifold(app),
            songIqEngine = StudioAudioRuntime.getSongIqEngine(app),
            absoluteManifold1B = StudioAudioRuntime.getAbsoluteManifold1B(app)
        ).resolveForDeviceAndContent(
            detected = com.example.model.DetectedOutputDevice(
                target = AudioTarget.BLUETOOTH,
                deviceName = "JBL PartyBox 310",
                kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                rawType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            ),
            manualOverrides = emptyMap(),
            savedPreferredProfile = null,
            seedMemoryProfile = vm.uiState.value.profile,
            track = MediaTrackInfo(title = "Club Drop", artist = "DJ Test", isPlaying = true),
            fft7 = floatArrayOf(1.6f, 1.4f, 0.9f, 0.8f, 0.9f, 1.2f, 1.3f),
            sensitivity = com.example.model.MidShiftSensitivity.NORMAL,
            aiAccessEnabled = false,
            aiAutoEqEnabled = true,
            smartAutoActive = true,
            aiPresetsEnabled = true,
            aiMasterDspEnabled = true,
            aiIndustryRackEnabled = true,
            aiMsImagerEnabled = true,
            aiSubExciterEnabled = true,
            aiMultibandGlueEnabled = true,
            aiTruePeakLimiterEnabled = true,
            aiLrBalanceEnabled = true,
            aiBetaDspEnabled = true,
            aiSpatial3dEnabled = true,
            allowFlowAi = true,
            aiPeqEnabled = true,
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            userOverrodeSpatial = false,
            userOverrodeStereo = false,
            userOverrodePresets = false,
            userOverrodeIndustryRack = false,
            userOverrodeMsImager = false,
            userOverrodeSubExciter = false,
            userOverrodeMultibandGlue = false,
            userOverrodeTruePeakLimiter = false,
            userOverrodeLrBalance = false,
            userOverrodeFlowMap = false,
            lockedFlowNodes = emptySet(),
            lockedPeqBands = emptySet(),
            userPresets = emptyList(),
            hiddenBuiltInPresetIds = emptySet(),
            userPinnedBassBoost = false,
            userPinnedVocalClarity = false,
            userPinnedTrebleAir = false,
            userPinnedSpeakerProtection = false,
            dolbySynergyActive = false,
            activeTarget = AudioTarget.AUTO,
            forceApply = true
        )

        assertTrue("Adaptation must be null when Master AI Access is OFF", decision.adaptationResult == null)
        assertEquals(
            "Manual PEQ band 0 centerHz must not be overwritten by 1B AI when Master AI Access is OFF",
            45,
            expectedBand0.centerHz
        )
        assertEquals(
            "Manual PEQ band 4 Q must not be overwritten by 1B AI when Master AI Access is OFF",
            3.20f,
            expectedBand4.q,
            0.01f
        )
        assertEquals(
            "1B AI shelf/frequency mutation must not run when aiAccessEnabled=false",
            EqBandHelper.defaultPeqBandsFrom(decision.baseProfile.bands),
            decision.baseProfile.peqBands
        )
    }

    @Test
    fun importedApoPresetAndManualPreset_areNotOverwrittenByLiveAiAdaptationUntilUnlocked() {
        val vm = StudioEqViewModel(app)
        if (!vm.uiState.value.aiAccessEnabled) vm.toggleAiAccess()
        if (!vm.uiState.value.aiAutoEqEnabled) vm.toggleAiAutoEq()

        val apoTxt = """
            Preamp: -1.4 dB
            Filter 1: ON LSC Fc 38 Hz Gain 3.5 dB Q 0.75
            Filter 2: ON PK Fc 72 Hz Gain 2.2 dB Q 1.40
            Filter 3: ON PK Fc 140 Hz Gain -1.8 dB Q 1.80
            Filter 4: ON PK Fc 290 Hz Gain -2.1 dB Q 2.10
            Filter 5: ON PK Fc 580 Hz Gain 0.6 dB Q 1.50
            Filter 6: ON PK Fc 1150 Hz Gain 1.4 dB Q 2.00
            Filter 7: ON PK Fc 2350 Hz Gain 2.5 dB Q 2.40
            Filter 8: ON PK Fc 4100 Hz Gain -1.6 dB Q 3.10
            Filter 9: ON PK Fc 6400 Hz Gain -2.4 dB Q 4.20
            Filter 10: ON PK Fc 9200 Hz Gain 1.8 dB Q 1.90
            Filter 11: ON PK Fc 12500 Hz Gain 2.1 dB Q 1.40
            Filter 12: ON HSC Fc 15800 Hz Gain 2.8 dB Q 0.80
        """.trimIndent()

        assertTrue(vm.importEqualizerApoPreset(apoTxt, "Custom_12Band_IEM.txt"))
        assertTrue(vm.uiState.value.userOverrodePresets)
        assertEquals(12, vm.uiState.value.profile.peqBands.size)
        val importedPeq = vm.uiState.value.profile.peqBands
        val importedBands10 = vm.uiState.value.profile.bands
        val importedBands15 = vm.uiState.value.profile.bands15
        val importedPreamp = vm.uiState.value.profile.preampDb

        val songIq = StudioAudioRuntime.getSongIqEngine(app)
        val realAiResult = songIq.synthesizeForTrack(
            track = MediaTrackInfo(title = "Heavy Bass Club Remix", artist = "Test DJ", isPlaying = true),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH),
            fft7 = floatArrayOf(1.8f, 1.7f, 0.9f, 0.8f, 0.9f, 1.3f, 1.5f),
            userOverrodeMaster = false,
            userOverrodeBeta = false
        ).copy(
            bands = listOf(8.0f, 7.0f, 5.0f, 1.0f, -2.0f, 0.0f, 3.0f, 4.0f, 5.0f, 6.0f),
            bands15 = List(15) { 4.5f },
            peqBands = EqBandHelper.defaultPeqBandsFrom(List(10) { 6.0f }),
            preampDb = -2.0f
        )

        val applyMethod = StudioEqViewModel::class.java.getDeclaredMethod(
            "applyAdaptationSafely",
            SongIqEngine.AdaptationResult::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        applyMethod.isAccessible = true
        applyMethod.invoke(vm, realAiResult, false, false)

        // Imported 12-band APO preset MUST remain completely intact (not overwritten or truncated to 10)
        assertEquals(12, vm.uiState.value.profile.peqBands.size)
        assertEquals(importedPeq, vm.uiState.value.profile.peqBands)
        assertEquals(importedBands10, vm.uiState.value.profile.bands)
        assertEquals(importedBands15, vm.uiState.value.profile.bands15)
        assertEquals(importedPreamp, vm.uiState.value.profile.preampDb, 0.01f)

        // Same protection for a built-in manual preset
        val rockPreset = IndustryPresetCatalog.builtInPresets.first { it.id != "auto" }
        vm.applyPreset(rockPreset)
        val rockBands = vm.uiState.value.profile.bands
        applyMethod.invoke(vm, realAiResult, false, false)
        assertEquals("Manual preset bands must remain locked until unlocked", rockBands, vm.uiState.value.profile.bands)

        // Once the user unlocks presets for AI, AI adaptation is allowed to update EQ again
        vm.unlockPresetsOverride()
        assertFalse(vm.uiState.value.userOverrodePresets)
        applyMethod.invoke(vm, realAiResult, false, true)
        assertEquals(realAiResult.bands, vm.uiState.value.profile.bands)
    }

    @Test
    fun dolbySynergyClamps15BandAndPeq_andDefaultForKindSyncsAllEqModes() {
        val dsp = HardwareDspController()
        val hotProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            eqMode = EqMode.PARAMETRIC,
            bands = listOf(9.5f, -8.2f, 6.0f, 4.1f, -5.0f, 3.0f, 7.2f, -4.5f, 8.8f, 11.0f),
            bands15 = List(15) { i -> if (i % 2 == 0) 9.0f else -7.5f },
            peqBands = listOf(
                PeqBand(32, 10.5f, 0.8f, PeqFilterType.LOW_SHELF, true),
                PeqBand(1000, -6.8f, 1.6f, PeqFilterType.PEAK, true),
                PeqBand(12000, 8.4f, 0.9f, PeqFilterType.HIGH_SHELF, true)
            )
        )

        val shaped = dsp.shapeProfileForDolbySynergy(hotProfile, synergyActive = true)
        assertTrue("10-band gains must be <= ±3.5 dB", shaped.bands.all { it in -3.5f..3.5f })
        assertTrue("15-band gains must be <= ±3.5 dB", shaped.bands15.all { it in -3.5f..3.5f })
        assertTrue("PEQ gains must be <= ±3.5 dB", shaped.peqBands.all { it.gainDb in -3.5f..3.5f })
        assertEquals(3.5f, shaped.peqBands[0].gainDb, 0.01f)
        assertEquals(-3.5f, shaped.peqBands[1].gainDb, 0.01f)
        assertEquals(3.5f, shaped.peqBands[2].gainDb, 0.01f)

        // Verify DeviceProfile.defaultForKind keeps bands, bands15, and peqBands synced for every kind
        for (kind in ConnectedOutputKind.entries) {
            val profile = DeviceProfile.defaultForKind(kind)
            val expected15 = EqBandHelper.resample10To15(profile.bands)
            val expectedPeq = EqBandHelper.defaultPeqBandsFrom(profile.bands)
            assertEquals("bands15 must match bands for $kind", expected15, profile.bands15)
            assertEquals("peqBands must match bands for $kind", expectedPeq, profile.peqBands)
        }
    }

    @Test
    fun cachedSongProfile_persistsAndRestoresCalibratedPeqBands() {
        val repo = StudioStorageRepository(File(app.filesDir, "studio_eq_data"))
        val customPeq = listOf(
            PeqBand(42, 2.8f, 0.72f, PeqFilterType.LOW_SHELF, true),
            PeqBand(1240, -1.9f, 2.35f, PeqFilterType.PEAK, true),
            PeqBand(13600, 2.4f, 0.85f, PeqFilterType.HIGH_SHELF, true)
        )
        val entry = StudioStorageRepository.CachedSongProfile(
            bands = listOf(2.5f, 2.0f, 1.0f, 0.0f, -0.5f, 0.5f, 1.2f, 1.5f, 1.8f, 2.2f),
            preampDb = -1.1f,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            label = "Test Track Cached",
            peqBands = customPeq
        )
        repo.putCachedSongProfile("bt::test_track", entry)
        val loaded = repo.getCachedSongProfile("bt::test_track")
        assertNotNull(loaded)
        assertEquals(customPeq, loaded!!.peqBands)
    }
}
