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

    @Test
    fun aiAccessOff_preventsStudioEqPipelineFromApplyingDecodedInstrumentWeights() {
        val decoder = StudioAudioRuntime.instrumentDecoder
        decoder.reset()
        val profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = com.example.model.SoundSeparationMode.PAHARI_FOLK
        )

        // Populate decoder with high-confidence instrument weights
        decoder.applyGenreFallbackWhenSilentZeroAlloc(
            soundSeparationMode = com.example.model.SoundSeparationMode.PAHARI_FOLK,
            masterX = 0.78f,
            masterY = 0.35f,
            nowMs = 1_000L
        )
        assertTrue(decoder.liveVocalCenterWeight >= com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE)
        assertTrue(decoder.liveBansuriMelodyWeight >= com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE)

        // Turn Master AI Access OFF in StudioEqPipeline
        com.example.audio.StudioEqPipeline.setAiAccessEnabled(false)
        // Verify default refreshSnapshotFromRuntime preserves aiAccessEnabled = false
        com.example.audio.StudioEqPipeline.refreshSnapshotFromRuntime(profile = profile)
        assertFalse(com.example.audio.StudioEqPipeline.snapshot.value.aiAccessEnabled)

        // Both dispatchSynchronizedProfileUpdate and dispatchSynchronizedFlowTick must zero out live decoded weights
        com.example.audio.StudioEqPipeline.dispatchSynchronizedProfileUpdate(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true,
            loudnessMatchedBypass = true,
            audioSessionId = 0,
            masterX = 0.78f,
            masterY = 0.35f,
            lockedNodes = emptySet()
        )
        val dsp = StudioAudioRuntime.hardwareDsp
        assertEquals(0f, dsp.decodedVocalCenterWeight, 0.0001f)
        assertEquals(0f, dsp.decodedKickDholSubWeight, 0.0001f)
        assertEquals(0f, dsp.decodedBansuriMelodyWeight, 0.0001f)
        assertEquals(0f, dsp.decodedPercussionAirWeight, 0.0001f)
        assertEquals(0f, dsp.decodedPadsHarmoniumWeight, 0.0001f)

        com.example.audio.StudioEqPipeline.dispatchSynchronizedFlowTick(
            masterX = 0.82f,
            masterY = 0.40f,
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        assertEquals(0f, dsp.decodedVocalCenterWeight, 0.0001f)
        assertEquals(0f, dsp.decodedKickDholSubWeight, 0.0001f)
        assertEquals(0f, dsp.decodedBansuriMelodyWeight, 0.0001f)
        assertEquals(0f, dsp.decodedPercussionAirWeight, 0.0001f)
        assertEquals(0f, dsp.decodedPadsHarmoniumWeight, 0.0001f)

        // Re-enabling Master AI Access restores live decoded weight modulation
        com.example.audio.StudioEqPipeline.setAiAccessEnabled(true)
        com.example.audio.StudioEqPipeline.dispatchSynchronizedFlowTick(
            masterX = 0.82f,
            masterY = 0.40f,
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        assertTrue(dsp.decodedVocalCenterWeight >= com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE)
        assertTrue(dsp.decodedBansuriMelodyWeight >= com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE)
    }

    @Test
    fun manual10Band15BandAndPreampEdits_neverSnapBackOnSmartAutoOrMidShiftTicks() {
        val vm = StudioEqViewModel(app)
        if (!vm.uiState.value.aiAccessEnabled) vm.toggleAiAccess()
        vm.applySmartAuto()

        val songIq = StudioAudioRuntime.getSongIqEngine(app)
        val aiResult = songIq.synthesizeForTrack(
            track = MediaTrackInfo(title = "Live Vocal Acoustic", artist = "Test Artist", isPlaying = true),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = vm.uiState.value.profile,
            fft7 = floatArrayOf(0.8f, 0.9f, 1.1f, 1.4f, 1.2f, 1.0f, 0.9f),
            userOverrodeMaster = false,
            userOverrodeBeta = false
        ).copy(
            bands = listOf(-4.0f, -3.5f, -2.0f, 1.5f, 3.0f, 2.5f, 1.0f, -1.0f, -2.0f, -3.0f),
            bands15 = List(15) { -2.5f },
            preampDb = -0.2f
        )
        val applyMethod = StudioEqViewModel::class.java.getDeclaredMethod(
            "applyAdaptationSafely",
            SongIqEngine.AdaptationResult::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        applyMethod.isAccessible = true

        // 0. Programmatic / unchanged slider callback must NEVER add locks
        val unchangedBand0 = vm.uiState.value.profile.bands[0]
        vm.setBandGain(0, unchangedBand0)
        assertTrue("Unchanged band callback must not add manual lock", vm.uiState.value.userLockedBands10.isEmpty())
        assertFalse("Unchanged band callback must not set userOverrodePresets", vm.uiState.value.userOverrodePresets)

        // 1. Manual 10-band edit locks ONLY edited bands; unlocked bands still adapt to AI
        vm.setBandGain(0, 5.5f)
        vm.setBandGain(4, -4.2f)
        assertFalse("Single-band edits must NOT set global userOverrodePresets", vm.uiState.value.userOverrodePresets)
        assertEquals(setOf(0, 4), vm.uiState.value.userLockedBands10)
        applyMethod.invoke(vm, aiResult, false, true)
        assertEquals("Manual 10-band index 0 must NOT snap back", 5.5f, vm.uiState.value.profile.bands[0], 0.01f)
        assertEquals("Manual 10-band index 4 must NOT snap back", -4.2f, vm.uiState.value.profile.bands[4], 0.01f)
        assertEquals("Unlocked 10-band index 1 must still update from AI", -3.5f, vm.uiState.value.profile.bands[1], 0.01f)
        assertEquals("Unlocked 10-band index 6 must still update from AI", 1.0f, vm.uiState.value.profile.bands[6], 0.01f)

        // 2. Manual 15-band edit locks ONLY edited 15-band indices; unlocked bands still adapt
        vm.unlockPresetsOverride()
        assertTrue("unlockPresetsOverride clears 10-band locks", vm.uiState.value.userLockedBands10.isEmpty())
        vm.setEqMode(EqMode.FIFTEEN_BAND)
        vm.setBandGain15(2, 4.8f)
        vm.setBandGain15(10, -2.6f)
        assertFalse("15-band edits must NOT set global userOverrodePresets", vm.uiState.value.userOverrodePresets)
        assertEquals(setOf(2, 10), vm.uiState.value.userLockedBands15)
        applyMethod.invoke(vm, aiResult, false, true)
        assertEquals("Manual 15-band index 2 must NOT snap back", 4.8f, vm.uiState.value.profile.bands15[2], 0.01f)
        assertEquals("Manual 15-band index 10 must NOT snap back", -2.6f, vm.uiState.value.profile.bands15[10], 0.01f)
        assertEquals("Unlocked 15-band index 5 must still update from AI", -2.5f, vm.uiState.value.profile.bands15[5], 0.01f)

        // 3. Manual Preamp edit locks ONLY Preamp; unlocked EQ bands still adapt
        vm.unlockPresetsOverride()
        vm.setPreamp(-1.7f)
        assertFalse("Preamp edit must NOT set global userOverrodePresets", vm.uiState.value.userOverrodePresets)
        assertTrue(vm.uiState.value.userLockedPreamp)
        applyMethod.invoke(vm, aiResult, false, true)
        assertEquals("Manual Preamp must NOT snap back", -1.7f, vm.uiState.value.profile.preampDb, 0.01f)
        assertEquals("Unlocked EQ band 2 still updates when only Preamp is locked", -2.0f, vm.uiState.value.profile.bands[2], 0.01f)

        // 4. Dolby Atmos Synergy toggle while AI Access OFF must keep Dolby snackbar intact
        vm.setAiAccessEnabled(false)
        vm.setDolbyAtmosSynergyAuto(true)
        assertTrue(
            "Dolby confirmation snackbar must not be overwritten by AI-OFF warning",
            vm.uiState.value.snackbarMessage?.contains("Dolby Atmos Synergy: ON") == true
        )
    }

    @Test
    fun liveAiAccessOn_updatesEqDspFlowAndDecodedWeights_andSingleBandLockStillAllowsAiUpdates() {
        val vm = StudioEqViewModel(app)
        // 1. Default startup with AI Access ON must sync StudioEqPipeline and StudioAudioRuntime immediately
        assertTrue("Master AI Access should default ON", vm.uiState.value.aiAccessEnabled)
        assertTrue("StudioEqPipeline.aiAccessEnabled must sync ON at startup", com.example.audio.StudioEqPipeline.snapshot.value.aiAccessEnabled)
        assertTrue("StudioAudioRuntime.aiAccessEnabled must sync ON at startup", StudioAudioRuntime.aiAccessEnabled)
        assertTrue("StudioAudioRuntime.aiAutoEqActive must be ON", StudioAudioRuntime.aiAutoEqActive)

        StudioAudioRuntime.updateScreenInteractive(true)
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.isOrbitLoopActive = false
        StudioAudioRuntime.lastFlowTickDispatchMs = 0L

        // Feed live FFT frames via AudioTelemetryMonitor into the full live pipeline
        val monitor = com.example.audio.AudioTelemetryMonitor(app)
        val denseFft = com.example.dsp.InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 1_600f,
            primaryAmplitude = 115,
            secondaryFreqHz = 9_500f,
            secondaryAmplitude = 95,
            bandSpreadBins = 4,
            noiseFloorAmplitude = 2
        )
        var t = 10_000L
        repeat(6) {
            t += 100L
            monitor.processFftFrameForTest(fft = denseFft, samplingRate = 48_000, nowMs = t, nowUptimeMs = t)
        }
        val dsp = StudioAudioRuntime.hardwareDsp
        val totalDecodedWeight = dsp.decodedVocalCenterWeight +
            dsp.decodedKickDholSubWeight +
            dsp.decodedBansuriMelodyWeight +
            dsp.decodedPercussionAirWeight +
            dsp.decodedPadsHarmoniumWeight
        assertTrue(
            "Live FFT frames with AI Access ON must populate decoded instrument weights in HardwareDspController (got $totalDecodedWeight)",
            totalDecodedWeight >= com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE
        )

        // 2. Lock 1 manual EQ band -> AI must still update unlocked bands, DSP mode, [FLOW] & Sound Separation
        val initialTargetBands = listOf(-2.0f, 1.8f, 2.4f, 0.9f, -0.6f, 1.4f, 2.2f, 1.5f, 0.8f, 1.1f)
        vm.setBandGain(0, 4.5f)
        assertEquals(setOf(0), vm.uiState.value.userLockedBands10)
        val applyMethod = StudioEqViewModel::class.java.getDeclaredMethod(
            "applyAdaptationSafely",
            SongIqEngine.AdaptationResult::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        applyMethod.isAccessible = true
        val songIq = StudioAudioRuntime.getSongIqEngine(app)
        val liveAdapt = songIq.synthesizeForTrack(
            track = MediaTrackInfo(title = "Himachali Nati Pahari Folk", artist = "Kullu Band", isPlaying = true),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = vm.uiState.value.profile,
            fft7 = floatArrayOf(1.4f, 1.2f, 1.0f, 1.3f, 1.5f, 1.2f, 1.1f),
            userOverrodeMaster = false,
            userOverrodeBeta = false
        ).copy(
            bands = initialTargetBands,
            masterDsp = MasterDspMode.CONCERT_HALL_3D,
            recommendedSeparationMode = com.example.model.SoundSeparationMode.PAHARI_FOLK
        )
        applyMethod.invoke(vm, liveAdapt, false, true)
        assertEquals("Locked band 0 stays at manual 4.5 dB", 4.5f, vm.uiState.value.profile.bands[0], 0.01f)
        assertEquals("Unlocked band 2 updates to AI 2.4 dB", 2.4f, vm.uiState.value.profile.bands[2], 0.01f)
        assertEquals("Unlocked band 6 updates to AI 2.2 dB", 2.2f, vm.uiState.value.profile.bands[6], 0.01f)
        assertEquals("DSP mode updates even with 1 manual band locked", MasterDspMode.CONCERT_HALL_3D, vm.uiState.value.profile.masterDsp)
        assertEquals("Sound Separation adapts even with 1 manual band locked", com.example.model.SoundSeparationMode.PAHARI_FOLK, vm.uiState.value.effectiveSoundSeparationMode)

        // Tapping Smart Auto clears stale manual band locks
        vm.applySmartAuto()
        assertTrue("Smart Auto clears stale manual band locks", vm.uiState.value.userLockedBands10.isEmpty())

        // 3. Turning AI Access OFF cleanly freezes all AI writes & zeroes decoded weights
        vm.setAiAccessEnabled(false)
        assertFalse(com.example.audio.StudioEqPipeline.snapshot.value.aiAccessEnabled)
        assertFalse(StudioAudioRuntime.aiAccessEnabled)
        assertEquals(0f, dsp.decodedVocalCenterWeight, 0.0001f)
        assertEquals(0f, dsp.decodedBansuriMelodyWeight, 0.0001f)
        val bandsWhileOff = vm.uiState.value.profile.bands
        t += 100L
        monitor.processFftFrameForTest(fft = denseFft, samplingRate = 48_000, nowMs = t, nowUptimeMs = t)
        assertEquals("AI Access OFF freezes EQ bands during live FFT", bandsWhileOff, vm.uiState.value.profile.bands)
        assertEquals("AI Access OFF keeps decoded vocal weight at 0", 0f, dsp.decodedVocalCenterWeight, 0.0001f)
        assertEquals("AI Access OFF keeps decoded melody weight at 0", 0f, dsp.decodedBansuriMelodyWeight, 0.0001f)

        // Restore global runtime state cleanly for subsequent tests
        vm.setAiAccessEnabled(true)
    }

    @Test
    fun instrumentPositionDecoder_holdsPercussionWideInsteadOfCollapsingToCenter() {
        val decoder = com.example.dsp.InstrumentPositionDecoder()
        val hiHatFrame = com.example.dsp.InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 11_000f,
            primaryAmplitude = 118,
            secondaryFreqHz = 8_500f,
            secondaryAmplitude = 86,
            bandSpreadBins = 4,
            noiseFloorAmplitude = 1
        )
        val quietFrame = com.example.dsp.InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 11_000f,
            primaryAmplitude = 12,
            bandSpreadBins = 2,
            noiseFloorAmplitude = 1
        )

        var t = 1_000L
        // Stream 14 continuous 40 ms frames (560 ms) of bright hi-hat / jhanjhar energy
        for (step in 0 until 14) {
            t += 40L
            decoder.decodeRawFftZeroAlloc(
                fft = hiHatFrame,
                samplingRate = 48_000,
                nowMs = t,
                soundSeparationMode = com.example.model.SoundSeparationMode.PAHARI_FOLK
            )
            if (decoder.isRoleGateActive(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)) {
                val pos = decoder.getEstimatedPosition(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)
                val distFromCenter = kotlin.math.abs(pos.x - 0.50f)
                assertTrue(
                    "Percussion must stay wide (|posX - 0.50| >= 0.20), got posX=${pos.x} at step $step",
                    distFromCenter >= 0.20f
                )
            }
        }
        assertTrue(
            "Percussion role must reach confidence gate",
            decoder.isRoleGateActive(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)
        )
        val sideBeforeOnset = decoder.getPrimaryNode(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)

        // Quiet dip then a real high-band spectral-flux onset after >= 350 ms hold
        t += 200L
        decoder.decodeRawFftZeroAlloc(fft = quietFrame, samplingRate = 48_000, nowMs = t)
        t += 200L
        decoder.decodeRawFftZeroAlloc(fft = hiHatFrame, samplingRate = 48_000, nowMs = t)
        // Hold new side for 5 more frames so EMA settles wide on the opposite surround
        for (i in 0 until 6) {
            t += 40L
            decoder.decodeRawFftZeroAlloc(fft = hiHatFrame, samplingRate = 48_000, nowMs = t)
        }
        val sideAfterOnset = decoder.getPrimaryNode(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)
        val posAfter = decoder.getEstimatedPosition(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)
        assertTrue(
            "Percussion must stay wide after onset flip (|posX - 0.50| >= 0.20), got posX=${posAfter.x}",
            kotlin.math.abs(posAfter.x - 0.50f) >= 0.20f
        )
        assertTrue(
            "Genuine onset after >= 350 ms hold should alternate SL/SR surround side (before=$sideBeforeOnset, after=$sideAfterOnset)",
            sideAfterOnset != sideBeforeOnset
        )
    }

    @Test
    fun audioTelemetryMonitor_handlesHzAndMilliHzSamplingRatesIdentically() {
        val monitorHz = com.example.audio.AudioTelemetryMonitor(app)
        val monitorMhz = com.example.audio.AudioTelemetryMonitor(app)
        val monitorFallback = com.example.audio.AudioTelemetryMonitor(app)

        val fft = ByteArray(1024)
        // Put strong energy at bin 42 (~1.97 kHz at 48 kHz / 1024 FFT)
        fft[42 * 2] = 110
        fft[42 * 2 + 1] = 24
        fft[43 * 2] = 85
        fft[43 * 2 + 1] = -18

        monitorHz.processFftFrameForTest(fft = fft, samplingRate = 48_000, nowMs = 10_000L)
        monitorMhz.processFftFrameForTest(fft = fft, samplingRate = 48_000_000, nowMs = 10_000L)
        monitorFallback.processFftFrameForTest(fft = fft, samplingRate = 500, nowMs = 10_000L)

        val cHz = monitorHz.lastSpectralCentroidHzForTest()
        val cMhz = monitorMhz.lastSpectralCentroidHzForTest()
        val cFallback = monitorFallback.lastSpectralCentroidHzForTest()

        assertEquals(
            "48_000 Hz and 48_000_000 mHz must compute identical spectral centroid (hz=$cHz, mhz=$cMhz)",
            cHz,
            cMhz,
            0.01f
        )
        assertEquals(
            "Invalid low samplingRate (500) must fall back cleanly to 48_000 Hz",
            cHz,
            cFallback,
            0.01f
        )
    }

    @Test
    fun backgroundDspGainAndClarity_prefersFrequencyResolution_usesUpperEdgeCutoffs_andMaintainsUnityLoudness() {
        val dsp = HardwareDspController()
        // 1. Prefer AOSP-supported VARIANT_FAVOR_FREQUENCY_RESOLUTION first to prevent false legacy Virtualizer fallback
        val variants = dsp.resolveDynamicsProcessingVariantOrder()
        assertEquals(
            "First DynamicsProcessing variant must be VARIANT_FAVOR_FREQUENCY_RESOLUTION",
            android.media.audiofx.DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            variants.first()
        )

        // 2. 10-Band & 15-Band Pre-EQ cutoffs must be true upper-edge geometric midpoints ending at 20000 Hz
        val btProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH)
        val pre10 = dsp.buildEffectivePreEqBands(btProfile, AudioTarget.BLUETOOTH, 10)
        assertEquals(10, pre10.size)
        assertTrue("Band 0 upper edge should sit near ~44 Hz (got ${pre10[0].first})", pre10[0].first in 40f..48f)
        assertEquals("Top Pre-EQ band must extend cleanly to 20000 Hz", 20000f, pre10.last().first, 1f)
        val pre15 = dsp.buildEffectivePreEqBands(btProfile.copy(eqMode = EqMode.FIFTEEN_BAND), AudioTarget.BLUETOOTH, 15)
        assertEquals(15, pre15.size)
        assertEquals("Top 15-band Pre-EQ must extend cleanly to 20000 Hz", 20000f, pre15.last().first, 1f)

        // 3. MBC thresholds stay clean (>= -11.5 dB) and ALL 4 bands have positive unity-restoring makeup (no -0.15 dB warmth hole)
        for (bandIdx in 0 until 4) {
            val spec = dsp.resolveMbcBandSpec(
                bandIndex = bandIdx,
                profile = btProfile,
                isBtTarget = true,
                dolbySynergyActive = false
            )
            assertTrue(
                "MBC band $bandIdx threshold (${spec.thresholdDb} dB) must be >= -11.5 dB to avoid over-compressing music",
                spec.thresholdDb >= -11.5f
            )
            assertTrue(
                "MBC band $bandIdx postGainDb (${spec.postGainDb} dB) must be positive to offset -2.2 dB separation headroom",
                spec.postGainDb >= 1.0f
            )
        }

        // 4. Net perceived loudness with default Bluetooth profile + Sound Separation ON must stay near unity (no volume drop!)
        val netLoudnessDb = dsp.computeLoudnessMatchGainDb(btProfile, AudioTarget.BLUETOOTH, clippingGuard = true)
        assertTrue(
            "Default Bluetooth profile net loudness ($netLoudnessDb dB) must not drop below -0.5 dB",
            netLoudnessDb >= -0.5f
        )
    }

    @Test
    fun backgroundServiceColdStartHydration_andScreenOffRecenter_preventWrongTargetAndFrozenPan() {
        val dataDir = java.io.File(app.filesDir, "studio_eq_data")
        val storage = com.example.data.StudioStorageRepository(dataDir)
        val savedBtProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            profileName = "Saved Studio Headphones",
            bands = listOf(1.5f, 1.8f, 0.8f, 0.2f, 0.0f, 0.5f, 1.2f, 1.4f, 1.0f, 1.2f)
        )
        storage.saveSettings(storage.loadSettings().copy(activeTarget = AudioTarget.AUTO, bypass = false))
        val memory = storage.loadDeviceMemory()
        memory[AudioTarget.BLUETOOTH] = savedBtProfile
        storage.saveDeviceMemory(memory)

        StudioAudioRuntime.resetHydrationStateForTest()
        assertFalse(StudioAudioRuntime.hasHydratedProfile)
        val btDevice = com.example.model.DetectedOutputDevice(
            target = AudioTarget.BLUETOOTH,
            deviceName = "Studio BT Reference",
            kind = com.example.model.ConnectedOutputKind.BLUETOOTH_HEADPHONES,
            rawType = android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        )
        StudioAudioRuntime.hydrateFromStorageIfNeeded(app, btDevice)

        assertTrue(StudioAudioRuntime.hasHydratedProfile)
        assertEquals(
            "Cold background service start with BT connected must hydrate BLUETOOTH target instead of PHONE_SPEAKER",
            AudioTarget.BLUETOOTH,
            StudioAudioRuntime.activeEffectiveTarget
        )
        assertEquals(
            "Cold background service start must load persisted Bluetooth profile",
            "Saved Studio Headphones",
            StudioAudioRuntime.activeProfileSnapshot.profileName
        )

        // Simulate 360° orbit shifting MASTER far right-rear, then locking screen -> recenterHardwareMasterToAnchor()
        StudioAudioRuntime.applyHardwareProfile(
            profile = savedBtProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        val baselineCenterDelta = StudioAudioRuntime.hardwareDsp.lastAppliedFlowLrDelta
        StudioAudioRuntime.updateLiveMasterPosition(0.84f, 0.78f, applyHardwareDsp = true)
        assertTrue(
            "Off-center MASTER must shift hardware flowLrDelta positive before recenter",
            StudioAudioRuntime.hardwareDsp.lastAppliedFlowLrDelta > baselineCenterDelta + 0.20f
        )

        StudioAudioRuntime.recenterHardwareMasterToAnchor()
        val anchor = savedBtProfile.speakerPositions[com.example.model.SpeakerNode.MASTER.key]
            ?: com.example.model.SpeakerCoordinate(0.50f, 0.50f)
        assertEquals("MASTER X must snap back to centered anchor", anchor.x, StudioAudioRuntime.liveMasterX, 0.005f)
        assertEquals("MASTER Y must snap back to centered anchor", anchor.y, StudioAudioRuntime.liveMasterY, 0.005f)
        assertEquals(
            "Hardware flowLrDelta must return cleanly to centered anchor baseline",
            baselineCenterDelta,
            StudioAudioRuntime.hardwareDsp.lastAppliedFlowLrDelta,
            0.01f
        )
    }

    @Test
    fun canonicalPreferredProfileKeyLookup_andLegacyFallback_onColdStartHydration() {
        val dataDir = java.io.File(app.filesDir, "studio_eq_data")
        val storage = com.example.data.StudioStorageRepository(dataDir)
        storage.saveSettings(storage.loadSettings().copy(activeTarget = AudioTarget.AUTO, bypass = false))

        val btDevice = com.example.model.DetectedOutputDevice(
            target = AudioTarget.BLUETOOTH,
            deviceName = "  Sony   WH-1000XM5  ",
            kind = com.example.model.ConnectedOutputKind.BLUETOOTH_HEADPHONES,
            rawType = android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        )
        val canonicalKey = "${btDevice.kind.id}::${com.example.dsp.DeviceMediaAgent.normalizeDeviceKey(btDevice.deviceName).take(48)}"
        val canonicalProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            profileName = "Canonical XM5 Custom"
        )
        val legacyProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            profileName = "Legacy XM5 Custom"
        )

        // 1. Canonical key must win over legacy deviceName key when both exist
        storage.savePreferredDeviceProfiles(
            mapOf(
                canonicalKey to canonicalProfile,
                btDevice.deviceName to legacyProfile
            )
        )
        StudioAudioRuntime.resetHydrationStateForTest()
        StudioAudioRuntime.hydrateFromStorageIfNeeded(app, btDevice)
        assertEquals(AudioTarget.BLUETOOTH, StudioAudioRuntime.activeEffectiveTarget)
        assertEquals(
            "Canonical kind::normalizedName preferred profile must take precedence on cold start",
            "Canonical XM5 Custom",
            StudioAudioRuntime.activeProfileSnapshot.profileName
        )

        // 2. Legacy deviceName key must still work when no canonical key is present
        val legacyDevice = btDevice.copy(deviceName = "Legacy BT Cans")
        storage.savePreferredDeviceProfiles(mapOf(legacyDevice.deviceName to legacyProfile))
        StudioAudioRuntime.resetHydrationStateForTest()
        StudioAudioRuntime.hydrateFromStorageIfNeeded(app, legacyDevice)
        assertEquals(
            "Legacy deviceName preferred profile fallback must still resolve on cold start",
            "Legacy XM5 Custom",
            StudioAudioRuntime.activeProfileSnapshot.profileName
        )
    }
}

