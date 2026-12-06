package com.example

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.data.StudioStorageRepository
import com.example.dsp.CentroidBankEngine
import com.example.dsp.CoreTenBandDspEngine
import com.example.dsp.GeminiCloudAdvisor
import com.example.dsp.HardwareDspController
import com.example.dsp.Master360MotionEngine
import com.example.dsp.PhoneSpeakerManifold5M
import com.example.dsp.SongIqEngine
import com.example.model.AppTab
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.DeviceProfile
import com.example.model.DspSource
import com.example.model.IndustryPresetCatalog
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import com.example.model.StudioPreset
import com.example.viewmodel.StudioEqViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Before
    fun resetRuntimeState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "studio_eq_data").deleteRecursively()
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.bluetoothConnectGrantedOverride = null
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker"
        )
    }

    @Test
    fun appNameMatchesPlatformMetadata() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Studio EQ", context.getString(R.string.app_name))
    }

    @Test
    fun syncCliIsCompletelyRemovedFromViewModel() {
        val methods = StudioEqViewModel::class.java.declaredMethods.map { it.name }
        assertTrue(
            "syncAudioState or any Sync CLI method must NOT exist in StudioEqViewModel",
            methods.none {
                it.equals("syncAudioState", ignoreCase = true) ||
                    it.contains("SyncCli", ignoreCase = true) ||
                    it.contains("CliBridge", ignoreCase = true) ||
                    it.startsWith("sync", ignoreCase = true)
            }
        )
    }

    @Test
    fun geminiCloudAdvisor_parsesAndClampsStrictly_andFallsBackInstantlyOnTimeoutOrDisabled() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.cacheDir, "cloud_banks_${System.nanoTime()}")
        val cacheDir = File(context.cacheDir, "cloud_cache_${System.nanoTime()}")
        val callCount = AtomicInteger(0)

        val mockJsonResponse = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "text": "{\"bands\":[15.0,4.2,2.1,-1.5,-2.0,1.0,2.5,1.8,0.5,2.2],\"preampDb\":-9.5,\"masterDspId\":2,\"betaDspId\":4,\"stereoLayout\":\"Cloud Holographic Stage\",\"lowEndMonoAnchorHz\":80,\"spatialMode\":\"binaural\",\"spatialWidth\":3.5,\"spatialDepth\":1.9,\"spatialRoomSize\":0.95,\"preference\":\"GEMINI_CLOUD_AI\",\"note\":\"Crisp 360 Cloud Master\"}"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val successTransport = GeminiCloudAdvisor.CloudHttpTransport { endpoint, apiKey, _, timeoutMs ->
            callCount.incrementAndGet()
            assertTrue("Must use HTTPS Gemini endpoint", endpoint.startsWith("https://generativelanguage.googleapis.com/"))
            assertEquals(GeminiCloudAdvisor.TIMEOUT_MS, timeoutMs)
            assertEquals("TEST_KEY_123", apiKey)
            mockJsonResponse
        }

        try {
            CentroidBankEngine(dir).use { bank ->
                val advisor = GeminiCloudAdvisor(successTransport)
                val iq = SongIqEngine(bank, advisor)
                val baseProfile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER)
                val track = MediaTrackInfo(title = "Orchestra Cinema Score", artist = "Studio", isPlaying = true)

                // 1. Online Cloud AI ON -> returns clamped Gemini Cloud AI result
                val cloudRes = iq.synthesizeForTrackHybrid(
                    context = null,
                    track = track,
                    effectiveTarget = AudioTarget.PHONE_SPEAKER,
                    currentProfile = baseProfile,
                    aiAccessEnabled = true,
                    cloudAiEnabled = true,
                    effectiveApiKey = "TEST_KEY_123",
                    userOverrodeMaster = false,
                    userOverrodeBeta = false,
                    userOverrodeSpatial = false,
                    userOverrodeStereo = false
                )
                assertEquals(1, callCount.get())
                assertEquals(DspSource.GEMINI_CLOUD_AI, cloudRes.dspSource)
                assertTrue("Preamp must be clamped -2.0..0.0 dB", cloudRes.preampDb in -2.0f..0.0f)
                assertEquals(-2.0f, cloudRes.preampDb, 0.01f)
                assertTrue("Phone speaker spatial width must be route-clamped <= 1.22x", cloudRes.spatialWidth <= 1.22f)
                assertTrue("Phone speaker room size must be route-clamped <= 0.28", cloudRes.spatialRoomSize <= 0.28f)
                assertTrue("Sub-bass mono anchor must be clamped 120..150 Hz", cloudRes.subMonoCutoffHz in 120..150)
                assertEquals(MasterDspMode.CONCERT_HALL_3D, cloudRes.masterDsp)
                assertEquals(BetaDspMode.MICRO_HAAS_360, cloudRes.betaDsp)
                assertEquals("Cloud Holographic Stage", cloudRes.stereoLayoutName)

                // 2. Cloud AI OFF -> makes ZERO network calls and uses local MappedByteBuffer banks
                val offlineDisabledRes = iq.synthesizeForTrackHybrid(
                    context = null,
                    track = track,
                    effectiveTarget = AudioTarget.PHONE_SPEAKER,
                    currentProfile = baseProfile,
                    aiAccessEnabled = true,
                    cloudAiEnabled = false,
                    effectiveApiKey = "TEST_KEY_123",
                    userOverrodeMaster = false,
                    userOverrodeBeta = false
                )
                assertEquals("cloudAiEnabled=false must make zero network calls", 1, callCount.get())
                assertTrue(offlineDisabledRes.dspSource != DspSource.GEMINI_CLOUD_AI)

                // 3. Placeholder key MY_GEMINI_API_KEY -> treated as unconfigured, zero network calls
                val placeholderRes = iq.synthesizeForTrackHybrid(
                    context = null,
                    track = track,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    currentProfile = baseProfile,
                    aiAccessEnabled = true,
                    cloudAiEnabled = true,
                    effectiveApiKey = "MY_GEMINI_API_KEY",
                    userOverrodeMaster = false,
                    userOverrodeBeta = false
                )
                assertEquals("Placeholder key must not trigger network calls", 1, callCount.get())
                assertTrue(placeholderRes.dspSource != DspSource.GEMINI_CLOUD_AI)

                // 4. Timeout / Network Exception -> instant clean fallback to local banks
                val failingAdvisor = GeminiCloudAdvisor(
                    GeminiCloudAdvisor.CloudHttpTransport { _, _, _, _ ->
                        throw java.net.SocketTimeoutException("Simulated 2.5s timeout")
                    }
                )
                val fallbackIq = SongIqEngine(bank, failingAdvisor)
                val fallbackRes = fallbackIq.synthesizeForTrackHybrid(
                    context = null,
                    track = track,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    currentProfile = baseProfile,
                    aiAccessEnabled = true,
                    cloudAiEnabled = true,
                    effectiveApiKey = "TEST_KEY_123",
                    userOverrodeMaster = false,
                    userOverrodeBeta = false
                )
                assertTrue("Timeout must fall back to local banks", fallbackRes.dspSource != DspSource.GEMINI_CLOUD_AI)
                assertTrue(fallbackRes.bands.all { it.isFinite() })
                assertTrue(fallbackRes.preampDb in -2.0f..0.0f)

                // 5. Per-song cache prevents hitting Cloud AI twice for the same song + route
                val repo = StudioStorageRepository(cacheDir)
                val cacheKey = "${AudioTarget.BLUETOOTH.id}::${track.displayTitle}"
                repo.putCachedSongProfile(
                    cacheKey,
                    StudioStorageRepository.CachedSongProfile(
                        bands = cloudRes.bands,
                        preampDb = cloudRes.preampDb,
                        masterDsp = cloudRes.masterDsp,
                        betaDsp = cloudRes.betaDsp,
                        dspSource = cloudRes.dspSource,
                        label = cloudRes.profileLabel,
                        stereoLayoutName = cloudRes.stereoLayoutName
                    )
                )
                val cachedHit = repo.getCachedSongProfile(cacheKey)
                assertNotNull("Cached Cloud AI song profile must hit on second lookup", cachedHit)
                assertEquals(DspSource.GEMINI_CLOUD_AI, cachedHit!!.dspSource)
                assertEquals("Cloud Holographic Stage", cachedHit.stereoLayoutName)
            }
        } finally {
            dir.deleteRecursively()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun storageRepository_persistsPerDeviceMemoryPresetsCloudSettingsAndSongCache() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.cacheDir, "studio_storage_test_${System.nanoTime()}")
        val repo = StudioStorageRepository(dir)

        // Verify first-launch defaults: AI Access, Cloud AI, Smart Audio Tracking, FLOW AI Mode & all 6 per-section AI switches ON
        val defaultSettings = repo.loadSettings()
        assertTrue("aiAccessEnabled must default to true", defaultSettings.aiAccessEnabled)
        assertTrue("cloudAiEnabled must default to true", defaultSettings.cloudAiEnabled)
        assertTrue("aiAutoEqEnabled must default to true", defaultSettings.aiAutoEqEnabled)
        assertTrue("flowAiMode must default to true", defaultSettings.flowAiMode)
        assertTrue(defaultSettings.aiPresetsEnabled)
        assertTrue(defaultSettings.aiMasterDspEnabled)
        assertTrue(defaultSettings.aiIndustryRackEnabled)
        assertTrue(defaultSettings.aiBetaDspEnabled)
        assertTrue(defaultSettings.aiSpatial3dEnabled)
        assertTrue(defaultSettings.aiFlowMapEnabled)
        assertEquals("", defaultSettings.cloudApiKeyOverride)

        repo.saveSettings(
            defaultSettings.copy(
                aiAccessEnabled = false,
                cloudAiEnabled = false,
                aiPresetsEnabled = false,
                aiMasterDspEnabled = false,
                aiIndustryRackEnabled = false,
                aiBetaDspEnabled = false,
                aiSpatial3dEnabled = false,
                aiFlowMapEnabled = false,
                flowAiMode = false,
                userOverrodeIndustryRack = true,
                userOverrodeFlowMap = true,
                cloudApiKeyOverride = "LOCAL_TEST_OVERRIDE_KEY"
            )
        )
        val reloadedSettings = repo.loadSettings()
        assertFalse(reloadedSettings.aiAccessEnabled)
        assertFalse(reloadedSettings.cloudAiEnabled)
        assertFalse(reloadedSettings.aiPresetsEnabled)
        assertFalse(reloadedSettings.aiMasterDspEnabled)
        assertFalse(reloadedSettings.aiIndustryRackEnabled)
        assertFalse(reloadedSettings.aiBetaDspEnabled)
        assertFalse(reloadedSettings.aiSpatial3dEnabled)
        assertFalse(reloadedSettings.aiFlowMapEnabled)
        assertFalse(reloadedSettings.flowAiMode)
        assertTrue(reloadedSettings.userOverrodeIndustryRack)
        assertTrue(reloadedSettings.userOverrodeFlowMap)
        assertEquals("LOCAL_TEST_OVERRIDE_KEY", reloadedSettings.cloudApiKeyOverride)

        val mem = repo.loadDeviceMemory()
        mem[AudioTarget.BLUETOOTH] = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            profileName = "My BT Custom",
            bands = listOf(4f, 3f, 2f, 0f, -1f, 1f, 2f, 2f, 1f, 2f),
            spatialWidth = 1.65f,
            customRoute = listOf("MASTER", "L", "R", "SUB"),
            speakerNodeGains = mapOf("MASTER" to 1.0f, "SUB" to 1.22f, "C" to 1.10f),
            lrBalance = -0.25f
        )
        mem[AudioTarget.PHONE_SPEAKER] = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER).copy(
            profileName = "My Phone Spk",
            bands = listOf(1f, 1f, 0f, 0f, 0f, 2f, 3f, 2f, 1f, 0f),
            customRoute = listOf("MASTER", "C")
        )
        repo.saveDeviceMemory(mem)

        val reloaded = repo.loadDeviceMemory()
        assertEquals("My BT Custom", reloaded[AudioTarget.BLUETOOTH]?.profileName)
        assertEquals(1.65f, reloaded[AudioTarget.BLUETOOTH]?.spatialWidth ?: 0f, 0.001f)
        assertEquals(listOf("MASTER", "L", "R", "SUB"), reloaded[AudioTarget.BLUETOOTH]?.customRoute)
        assertEquals(1.22f, reloaded[AudioTarget.BLUETOOTH]?.speakerNodeGains?.get("SUB") ?: 0f, 0.001f)
        assertEquals(-0.25f, reloaded[AudioTarget.BLUETOOTH]?.lrBalance ?: 0f, 0.001f)
        assertEquals("My Phone Spk", reloaded[AudioTarget.PHONE_SPEAKER]?.profileName)
        assertEquals(listOf("MASTER", "C"), reloaded[AudioTarget.PHONE_SPEAKER]?.customRoute)
        assertNotEquals(reloaded[AudioTarget.BLUETOOTH]?.bands, reloaded[AudioTarget.PHONE_SPEAKER]?.bands)

        val preset = StudioPreset(
            id = "u1",
            title = "Night Jazz",
            subtitle = "Warm studio preset",
            category = "User",
            bands = List(10) { 1.5f },
            preampDb = -1.0f,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
            isUserPreset = true
        )
        repo.saveUserPresets(listOf(preset))
        val presets = repo.loadUserPresets()
        assertEquals(1, presets.size)
        assertEquals("Night Jazz", presets[0].title)

        repo.putCachedSongProfile(
            "bluetooth::Track A",
            StudioStorageRepository.CachedSongProfile(
                bands = List(10) { 0.5f },
                preampDb = -0.8f,
                masterDsp = MasterDspMode.CLUB_PUNCH,
                betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                label = "Song IQ: Track A"
            )
        )
        val cached = repo.getCachedSongProfile("bluetooth::Track A")
        assertEquals("Song IQ: Track A", cached?.label)
        assertEquals(-0.8f, cached?.preampDb ?: 0f, 0.01f)
        dir.deleteRecursively()
    }

    @Test
    fun viewModel_autoSwitchAiAccessPreampButtonsSmartAutoAndManualLocks() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        // 0. First-launch defaults: AI Access, Cloud AI, Smart Audio Tracking, all 6 per-section toggles & FLOW AI ON
        assertTrue("AI Access must default ON", vm.uiState.value.aiAccessEnabled)
        assertTrue("Cloud AI must default ON", vm.uiState.value.cloudAiEnabled)
        assertTrue("Smart Audio Tracking must default ON", vm.uiState.value.aiAutoEqEnabled)
        assertTrue("FLOW AI Mode must default ON", vm.uiState.value.flowAiMode)
        assertTrue("autoRouteMode must default ON when unlocked in AI mode", vm.uiState.value.autoRouteMode)
        assertTrue(vm.uiState.value.aiPresetsEnabled)
        assertTrue(vm.uiState.value.aiMasterDspEnabled)
        assertTrue(vm.uiState.value.aiIndustryRackEnabled)
        assertTrue(vm.uiState.value.aiBetaDspEnabled)
        assertTrue(vm.uiState.value.aiSpatial3dEnabled)
        assertTrue(vm.uiState.value.aiFlowMapEnabled)

        // 1. Complete Preamp Quick-Step & Reset Controls strictly clamped -2.0..0.0 dB
        vm.setPreamp(-2.0f)
        assertEquals(-2.0f, vm.uiState.value.profile.preampDb, 0.01f)
        vm.nudgePreamp(-0.6f) // Must stay clamped at -2.0 dB
        assertEquals(-2.0f, vm.uiState.value.profile.preampDb, 0.01f)
        vm.nudgePreamp(0.3f)
        assertEquals(-1.7f, vm.uiState.value.profile.preampDb, 0.01f)
        vm.nudgePreamp(0.5f)
        assertEquals(-1.2f, vm.uiState.value.profile.preampDb, 0.01f)
        vm.nudgePreamp(-0.6f)
        assertEquals(-1.8f, vm.uiState.value.profile.preampDb, 0.01f)
        vm.setPreamp(0.0f) // Reset Flat 0.0 dB
        assertEquals(0.0f, vm.uiState.value.profile.preampDb, 0.01f)
        vm.nudgePreamp(0.5f) // Must stay clamped at 0.0 dB
        assertEquals(0.0f, vm.uiState.value.profile.preampDb, 0.01f)

        // 2. Target Switching & Per-Device Auto-Memory (toggling custom route sets Manual Lock for FLOW)
        vm.selectTarget(AudioTarget.BLUETOOTH)
        vm.setBandGain(0, 6.5f)
        vm.setPreamp(-1.5f)
        vm.setSpatialWidth(1.80f)
        vm.toggleCustomRouteNode("C")
        assertTrue("Manual FLOW node toggle must lock FLOW against AI snap-back", vm.uiState.value.userOverrodeFlowMap)
        assertFalse("autoRouteMode must turn false when user manually locked FLOW", vm.uiState.value.autoRouteMode)
        val btRoute = vm.uiState.value.profile.customRoute
        val btBands = vm.uiState.value.profile.bands

        vm.selectTarget(AudioTarget.PHONE_SPEAKER)
        vm.setBandGain(0, -2.0f)
        assertEquals(-2.0f, vm.uiState.value.profile.bands[0], 0.01f)

        // Switch back to Bluetooth -> exact profile restored!
        vm.selectTarget(AudioTarget.BLUETOOTH)
        assertEquals(AudioTarget.BLUETOOTH, vm.uiState.value.activeTarget)
        assertEquals(btBands, vm.uiState.value.profile.bands)
        assertEquals(1.80f, vm.uiState.value.profile.spatialWidth, 0.01f)
        assertEquals(btRoute, vm.uiState.value.profile.customRoute)

        // 3. Working Smart Auto while FLOW is Manual-Locked -> preserves locked [CUSTOM ROUTE]
        vm.unlockDspManualOverrides()
        vm.resetFlat()
        assertTrue(vm.uiState.value.profile.bands.all { it == 0.0f })
        StudioAudioRuntime.updateTrack(MediaTrackInfo(title = "Club Bass Drop", artist = "DJ Test", isPlaying = true))
        vm.applySmartAuto()
        assertTrue("Smart Auto must stay active", vm.uiState.value.smartAutoActive)
        assertTrue("Smart Audio Tracking must stay ON", vm.uiState.value.aiAutoEqEnabled)
        assertTrue("StudioAudioRuntime.aiAutoEqActive must stay ON", StudioAudioRuntime.aiAutoEqActive)
        assertTrue(
            "Smart Auto must compute active non-flat EQ curve",
            vm.uiState.value.profile.bands.any { it != 0.0f }
        )
        assertEquals("Locked FLOW [CUSTOM ROUTE] must not snap back during Smart Auto", btRoute, vm.uiState.value.profile.customRoute)
        assertEquals("AudioTarget must never be hijacked by Smart Auto", AudioTarget.BLUETOOTH, vm.uiState.value.activeTarget)
        assertTrue("Smart Auto preamp must stay clamped -2.0..0.0 dB", vm.uiState.value.profile.preampDb in -2.0f..0.0f)

        // Unlock FLOW for AI -> Smart Auto actively updates FLOW speaker positions, gains & customRoute
        vm.unlockFlowMapOverride()
        assertTrue("Unlocking FLOW in AI mode must re-enable autoRouteMode", vm.uiState.value.autoRouteMode)
        vm.applySmartAuto()
        assertTrue("AI FLOW positioning must populate 13 speaker coordinates", vm.uiState.value.profile.speakerPositions.size == 13)
        assertEquals(0.50f, vm.uiState.value.profile.speakerPositions["SUB"]!!.x, 0.001f)

        // Verify Smart Auto-Routing Industry Preset runs active synthesis and matches a genuine preset (never stuck on "Smart Auto-Routing")
        val smartAutoPreset = IndustryPresetCatalog.builtInPresets.first { it.id == "auto" }
        vm.applyPreset(smartAutoPreset)
        assertTrue(vm.uiState.value.smartAutoActive)
        assertTrue(vm.uiState.value.aiAutoEqEnabled)
        assertTrue(vm.uiState.value.profile.profileName.startsWith("Smart Auto"))
        assertNotNull(vm.uiState.value.activeMatchedPresetTitle)
        assertNotEquals("Smart Auto-Routing", vm.uiState.value.activeMatchedPresetTitle)

        // 4. Master, Beta, Industry Rack, Presets & 3D Spatial manual override locks (Zero Snap-Back)
        vm.selectMasterDsp(MasterDspMode.CONCERT_HALL_3D)
        vm.selectBetaDsp(BetaDspMode.MICRO_HAAS_360)
        vm.setSpatialWidth(1.62f)
        vm.setSubExciterAmount(0.42f)
        assertTrue(vm.uiState.value.userOverrodeMasterDsp)
        assertTrue(vm.uiState.value.userOverrodeBetaDsp)
        assertTrue(vm.uiState.value.userOverrodeSpatial)
        assertTrue(vm.uiState.value.userOverrodeIndustryRack)

        vm.applySmartAuto()
        assertEquals(MasterDspMode.CONCERT_HALL_3D, vm.uiState.value.profile.masterDsp)
        assertEquals(BetaDspMode.MICRO_HAAS_360, vm.uiState.value.profile.betaDsp)
        assertEquals(1.62f, vm.uiState.value.profile.spatialWidth, 0.01f)
        assertEquals(0.42f, vm.uiState.value.profile.subExciterAmount, 0.01f)

        // Per-section AI switches block AI updates cleanly even when not manually locked
        vm.unlockMasterDspOverride()
        vm.unlockBetaDspOverride()
        vm.unlockIndustryRackOverride()
        vm.unlockSpatialOverride()
        vm.setSectionAiMasterDsp(false)
        vm.setSectionAiBetaDsp(false)
        vm.setSectionAiIndustryRack(false)
        vm.setSectionAiSpatial3d(false)
        vm.setSectionAiPresets(false)
        vm.applySmartAuto()
        assertEquals(MasterDspMode.CONCERT_HALL_3D, vm.uiState.value.profile.masterDsp)
        assertEquals(BetaDspMode.MICRO_HAAS_360, vm.uiState.value.profile.betaDsp)
        assertEquals(1.62f, vm.uiState.value.profile.spatialWidth, 0.01f)
        assertEquals(0.42f, vm.uiState.value.profile.subExciterAmount, 0.01f)
        vm.setSectionAiMasterDsp(true)
        vm.setSectionAiBetaDsp(true)
        vm.setSectionAiIndustryRack(true)
        vm.setSectionAiSpatial3d(true)
        vm.setSectionAiPresets(true)

        // 5. Master AI Access OFF -> freezes ALL automated AI edits
        vm.setAiAccessEnabled(false)
        assertFalse(vm.uiState.value.aiAccessEnabled)
        assertFalse(vm.uiState.value.aiAutoEqEnabled)
        val frozenProfile = vm.uiState.value.profile
        vm.applySmartAuto()
        vm.toggleAiAutoEq()
        assertEquals("AI Access OFF must block Smart Auto changes", frozenProfile, vm.uiState.value.profile)
        assertFalse("AI Access OFF must prevent enabling AI Auto-EQ", vm.uiState.value.aiAutoEqEnabled)

        // Re-enable AI Access & test Cloud AI toggle + masked key override
        vm.setAiAccessEnabled(true)
        assertTrue(vm.uiState.value.aiAccessEnabled)
        vm.setCloudApiKeyOverride("TEST_SETTINGS_KEY")
        assertTrue(vm.uiState.value.hasEffectiveCloudApiKey)
        assertTrue(vm.uiState.value.cloudAiStatusLabel.contains("Custom Settings Key"))
        vm.toggleCloudAiEnabled()
        assertFalse(vm.uiState.value.cloudAiEnabled)
        assertTrue(vm.uiState.value.cloudAiStatusLabel.contains("Offline"))
        vm.clearCloudApiKeyOverride()
        assertEquals("", vm.uiState.value.cloudApiKeyOverride)

        // 6. Instant A/B Bypass, User Preset Save/Load/Delete, Balance & Tabs
        assertFalse(vm.uiState.value.bypass)
        vm.toggleBypass()
        assertTrue(vm.uiState.value.bypass)
        vm.toggleBypass()
        assertFalse(vm.uiState.value.bypass)

        vm.setBandGain(5, 4.5f)
        vm.saveCurrentAsUserPreset("Studio Vocal Test")
        val saved = vm.uiState.value.userPresets.first { it.title == "Studio Vocal Test" }
        vm.resetFlat()
        assertTrue(vm.uiState.value.profile.bands.all { it == 0.0f })
        vm.applyPreset(saved)
        assertEquals(4.5f, vm.uiState.value.profile.bands[5], 0.01f)
        vm.deleteUserPreset(saved.id)
        assertTrue(vm.uiState.value.userPresets.none { it.id == saved.id })

        vm.setLrBalance(0.4f)
        assertEquals(0.4f, vm.uiState.value.profile.lrBalance, 0.01f)
        vm.setMidShiftSensitivity(MidShiftSensitivity.FAST)
        assertEquals(MidShiftSensitivity.FAST, vm.uiState.value.midShiftSensitivity)
        vm.selectTab(AppTab.FLOW)
        assertEquals(AppTab.FLOW, vm.uiState.value.selectedTab)
        vm.selectTab(AppTab.PRO)
        assertEquals(AppTab.PRO, vm.uiState.value.selectedTab)
    }

    @Test
    fun batteryOptimizationHelper_checksPowerManagerAndBuildsSafeSettingsIntent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ignoring = com.example.ui.components.isAppIgnoringBatteryOptimizations(context)
        assertFalse("Default test process should not be whitelisted yet", ignoring)

        val intent = com.example.ui.components.createBatteryOptimizationSettingsIntent(context)
        val validActions = setOf(
            android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        )
        assertTrue(
            "Intent action must open battery optimization or app details settings, was ${intent.action}",
            intent.action in validActions
        )
    }

    @Test
    fun audioEngineDiagnostics_reportsActiveHalPipelineAndSessionBinding() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        val diag = vm.uiState.value.engineDiagnostics

        assertTrue("SDK int must be >= 26", diag.sdkInt >= 26)
        assertTrue("DynamicsProcessing API must be supported on API 36 test environment", diag.dynamicsProcessingApiSupported)
        assertTrue("Active engine title must be populated", diag.activeEngineTitle.isNotBlank())
        assertTrue("Engine mode label must be populated", diag.engineModeLabel.isNotBlank())
        assertTrue(
            "Session binding label must report Global Output Mix or Per-App Media Session",
            diag.sessionBindingLabel.contains("Global Output Mix") || diag.sessionBindingLabel.contains("Media Session")
        )
    }

    @Test
    fun speakerMapPositions_persistPerDevice_lockOnManualDrag_andResumeWhenUnlockedForAi() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        vm.selectTarget(AudioTarget.BLUETOOTH)
        vm.updateSpeakerPosition("FL", 0.22f, 0.18f)
        vm.updateSpeakerPosition("FR", 0.84f, 0.21f)
        // Hostile / out-of-bounds input must clamp safely to [0.08..0.92]
        vm.updateSpeakerPosition("SUB", 2.5f, -1.0f)
        assertEquals(0.92f, vm.uiState.value.profile.speakerPositions["SUB"]!!.x, 0.001f)
        assertEquals(0.08f, vm.uiState.value.profile.speakerPositions["SUB"]!!.y, 0.001f)
        assertTrue("Dragging speaker node must engage FLOW Manual Lock", vm.uiState.value.userOverrodeFlowMap)
        assertFalse("Dragging speaker node must turn autoRouteMode false", vm.uiState.value.autoRouteMode)

        val savedBtPositions = vm.uiState.value.profile.speakerPositions

        // AI Smart Auto must NEVER overwrite user-dragged speakerPositions while Manual Lock is active
        vm.applySmartAuto()
        assertEquals(
            "AI Smart Auto must preserve manual 360° speaker positions when locked",
            savedBtPositions,
            vm.uiState.value.profile.speakerPositions
        )

        // Unlocking FLOW for AI allows AI to re-center SUB at 0.50 symmetrically
        vm.unlockFlowMapOverride()
        assertFalse(vm.uiState.value.userOverrodeFlowMap)
        assertTrue(vm.uiState.value.autoRouteMode)
        vm.applySmartAuto()
        assertEquals(0.50f, vm.uiState.value.profile.speakerPositions["SUB"]!!.x, 0.001f)

        // Switching to Manual mode preserves positions cleanly even when AI runs
        vm.setFlowAiMode(false)
        assertFalse(vm.uiState.value.flowAiMode)
        assertFalse(vm.uiState.value.autoRouteMode)
        vm.updateSpeakerPosition("FL", 0.22f, 0.18f)
        vm.updateSpeakerPosition("FR", 0.84f, 0.21f)
        vm.updateSpeakerPosition("SUB", 0.92f, 0.08f)

        // Switching device targets preserves separate speaker layouts per target
        vm.selectTarget(AudioTarget.PHONE_SPEAKER)
        val phoneSub = vm.uiState.value.profile.speakerPositions["SUB"]!!
        assertNotEquals(0.92f, phoneSub.x, 0.01f)

        vm.selectTarget(AudioTarget.BLUETOOTH)
        assertEquals(0.22f, vm.uiState.value.profile.speakerPositions["FL"]!!.x, 0.001f)
        assertEquals(0.84f, vm.uiState.value.profile.speakerPositions["FR"]!!.x, 0.001f)

        // Reset layout restores default studio ring
        vm.resetSpeakerPositions()
        assertNotEquals(0.92f, vm.uiState.value.profile.speakerPositions["SUB"]!!.x, 0.01f)

        // Verify StudioStorageRepository serializes and reloads custom speakerPositions cleanly
        val dir = File(app.cacheDir, "speaker_pos_test_${System.nanoTime()}")
        try {
            val repo = StudioStorageRepository(dir)
            val mem = repo.loadDeviceMemory()
            val customPositions = mem[AudioTarget.WIRED_USB]!!.speakerPositions.toMutableMap().apply {
                put("L", SpeakerCoordinate(0.15f, 0.45f))
                put("R", SpeakerCoordinate(0.88f, 0.55f))
            }
            mem[AudioTarget.WIRED_USB] = mem[AudioTarget.WIRED_USB]!!.copy(speakerPositions = customPositions)
            repo.saveDeviceMemory(mem)

            val reloaded = repo.loadDeviceMemory()[AudioTarget.WIRED_USB]!!.speakerPositions
            assertEquals(0.15f, reloaded["L"]!!.x, 0.001f)
            assertEquals(0.45f, reloaded["L"]!!.y, 0.001f)
            assertEquals(0.88f, reloaded["R"]!!.x, 0.001f)
            assertEquals(0.55f, reloaded["R"]!!.y, 0.001f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fullAiAccess_lrBalanceAndPerProcessorIndustryRackTogglesLocks_andAcousticFocusTelemetry() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        // 1. Default ON states for L/R Balance & individual Industry Rack processors
        assertTrue(vm.uiState.value.aiLrBalanceEnabled)
        assertTrue(vm.uiState.value.aiSubExciterEnabled)
        assertTrue(vm.uiState.value.aiMultibandGlueEnabled)
        assertTrue(vm.uiState.value.aiTruePeakLimiterEnabled)

        // 2. L/R Balance manual drag engages lock (zero snap-back), unlock clears lock
        vm.setLrBalance(-0.18f)
        assertEquals(-0.18f, vm.uiState.value.profile.lrBalance, 0.001f)
        assertTrue("Manual L/R drag must engage userOverrodeLrBalance", vm.uiState.value.userOverrodeLrBalance)
        vm.applySmartAuto()
        assertEquals("Locked L/R balance must not snap back", -0.18f, vm.uiState.value.profile.lrBalance, 0.001f)

        vm.unlockLrBalanceOverride()
        assertFalse(vm.uiState.value.userOverrodeLrBalance)
        vm.setAiLrBalanceEnabled(false)
        assertFalse(vm.uiState.value.aiLrBalanceEnabled)
        vm.setLrBalance(0.05f)
        assertEquals(0.05f, vm.uiState.value.profile.lrBalance, 0.001f)
        vm.unlockLrBalanceOverride()
        vm.setAiLrBalanceEnabled(true)

        // 3. Individual Industry Rack Processor AI toggles & Manual Locks
        vm.setSubExciterAmount(0.77f)
        assertTrue(vm.uiState.value.userOverrodeSubExciter)
        vm.setMultibandGlueAmount(0.61f)
        assertTrue(vm.uiState.value.userOverrodeMultibandGlue)
        vm.setLimiterCeilingDb(-1.4f)
        assertTrue(vm.uiState.value.userOverrodeTruePeakLimiter)

        vm.applySmartAuto()
        assertEquals(0.77f, vm.uiState.value.profile.subExciterAmount, 0.01f)
        assertEquals(0.61f, vm.uiState.value.profile.multibandGlueAmount, 0.01f)
        assertEquals(-1.4f, vm.uiState.value.profile.limiterCeilingDb, 0.01f)

        vm.unlockSubExciterOverride()
        vm.unlockMultibandGlueOverride()
        vm.unlockTruePeakLimiterOverride()
        assertFalse(vm.uiState.value.userOverrodeSubExciter)
        assertFalse(vm.uiState.value.userOverrodeMultibandGlue)
        assertFalse(vm.uiState.value.userOverrodeTruePeakLimiter)

        vm.setAiSubExciterEnabled(false)
        vm.setAiMultibandGlueEnabled(false)
        vm.setAiTruePeakLimiterEnabled(false)
        vm.applySmartAuto()
        assertEquals(0.77f, vm.uiState.value.profile.subExciterAmount, 0.01f)
        assertEquals(0.61f, vm.uiState.value.profile.multibandGlueAmount, 0.01f)
        assertEquals(-1.4f, vm.uiState.value.profile.limiterCeilingDb, 0.01f)

        // 4. Smart Auto mode toggle + Live Acoustic Focus telemetry publish & reset
        vm.setSmartAutoMode(false)
        assertFalse(vm.uiState.value.smartAutoActive)
        vm.setSmartAutoMode(true)
        assertTrue(vm.uiState.value.smartAutoActive)

        StudioAudioRuntime.updateUiForeground(true)
        StudioAudioRuntime.updateScreenInteractive(true)
        StudioAudioRuntime.publishTelemetry(
            peakDb = -8.0f,
            levels = FloatArray(13) { 0.5f },
            dbs = FloatArray(13) { -12.0f },
            fft7 = FloatArray(7) { 1.0f },
            focusX = 0.68f,
            focusY = 0.34f
        )
        assertEquals(0.68f, StudioAudioRuntime.acousticFocusPoint.value.x, 0.001f)
        assertEquals(0.34f, StudioAudioRuntime.acousticFocusPoint.value.y, 0.001f)
        StudioAudioRuntime.clearLiveMeters()
        assertEquals(0.50f, StudioAudioRuntime.acousticFocusPoint.value.x, 0.001f)
        assertEquals(0.50f, StudioAudioRuntime.acousticFocusPoint.value.y, 0.001f)

        // 5. Storage persistence for new AI switches, overrides & lockedFlowNodes
        val dir = File(app.cacheDir, "full_ai_persist_${System.nanoTime()}")
        try {
            val repo = StudioStorageRepository(dir)
            val s = repo.loadSettings().copy(
                aiLrBalanceEnabled = false,
                aiSubExciterEnabled = false,
                aiMultibandGlueEnabled = false,
                aiTruePeakLimiterEnabled = false,
                userOverrodeLrBalance = true,
                userOverrodeSubExciter = true,
                userOverrodeMultibandGlue = true,
                userOverrodeTruePeakLimiter = true,
                lockedFlowNodes = setOf("FL", "SL", "SUB")
            )
            repo.saveSettings(s)
            val loaded = repo.loadSettings()
            assertFalse(loaded.aiLrBalanceEnabled)
            assertFalse(loaded.aiSubExciterEnabled)
            assertFalse(loaded.aiMultibandGlueEnabled)
            assertFalse(loaded.aiTruePeakLimiterEnabled)
            assertTrue(loaded.userOverrodeLrBalance)
            assertTrue(loaded.userOverrodeSubExciter)
            assertTrue(loaded.userOverrodeMultibandGlue)
            assertTrue(loaded.userOverrodeTruePeakLimiter)
            assertEquals(setOf("FL", "SL", "SUB"), loaded.lockedFlowNodes)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pinOnEnhancers_buildAroundItRule_keepsTogglesOnAcrossAiAndClearsWhenTurnedOff() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        // Start with all 4 enhancers OFF
        if (vm.uiState.value.profile.bassBoost) vm.toggleBassBoost()
        if (vm.uiState.value.profile.vocalClarity) vm.toggleVocalClarity()
        if (vm.uiState.value.profile.trebleAir) vm.toggleTrebleAir()
        if (vm.uiState.value.profile.speakerProtection) vm.toggleSpeakerProtection()

        assertFalse(vm.uiState.value.userPinnedBassBoost)
        assertFalse(vm.uiState.value.userPinnedVocalClarity)
        assertFalse(vm.uiState.value.userPinnedTrebleAir)
        assertFalse(vm.uiState.value.userPinnedSpeakerProtection)

        // Turn all 4 ON -> must pin them ON
        vm.toggleBassBoost()
        vm.toggleVocalClarity()
        vm.toggleTrebleAir()
        vm.toggleSpeakerProtection()

        assertTrue(vm.uiState.value.userPinnedBassBoost)
        assertTrue(vm.uiState.value.userPinnedVocalClarity)
        assertTrue(vm.uiState.value.userPinnedTrebleAir)
        assertTrue(vm.uiState.value.userPinnedSpeakerProtection)

        // Running Smart Auto across a bright/bass-heavy track must keep all 4 pinned ON and build around them
        StudioAudioRuntime.updateTrack(MediaTrackInfo("Bass Drop 808 Club", "DJ Sub", "pkg.test"))
        vm.applySmartAuto()

        val afterAi = vm.uiState.value.profile
        assertTrue("Pinned Punch Bass must stay ON during Smart Auto", afterAi.bassBoost)
        assertTrue("Pinned Vocal Clarity must stay ON during Smart Auto", afterAi.vocalClarity)
        assertTrue("Pinned High Air must stay ON during Smart Auto", afterAi.trebleAir)
        assertTrue("Pinned Spk Protect must stay ON during Smart Auto", afterAi.speakerProtection)
        assertTrue("Preamp must stay clamped in -2.0..0.0 dB with extra headroom", afterAi.preampDb in -2.0f..-0.8f)

        // Turning a toggle OFF clears its pin so AI can freely manage it again
        vm.toggleBassBoost()
        assertFalse(vm.uiState.value.profile.bassBoost)
        assertFalse(vm.uiState.value.userPinnedBassBoost)
    }

    @Test
    fun phoneSpeakerManifold5M_mapsUnder2Mb_andEngagesAutomaticallyOnPhoneSpeaker() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "phone_manifold_5m_${System.nanoTime()}")
        try {
            assertTrue(
                "5M Phone Speaker Manifold mapped file must stay < 2 MB RAM (was ${PhoneSpeakerManifold5M.EXPECTED_FILE_BYTES} bytes)",
                PhoneSpeakerManifold5M.EXPECTED_FILE_BYTES < 2 * 1024 * 1024
            )
            PhoneSpeakerManifold5M(dir).use { manifold ->
                manifold.ensureInitialized()
                assertTrue("PhoneSpeakerManifold5M must initialize zero-heap MappedByteBuffer", manifold.isReady)
                val cal = manifold.lookupCalibration(
                    fft7 = floatArrayOf(1.2f, 1.3f, 1.1f, 1.0f, 1.35f, 1.25f, 1.1f),
                    trackFlavor = "Symphonic 3D"
                )
                assertTrue("Manifold preset ID must address 5M space", cal.manifoldPresetId in 0 until PhoneSpeakerManifold5M.MANIFOLD_STATE_COUNT)
                assertTrue("400-900 Hz micro-driver resonance control must cut (-3.5..-0.5 dB)", cal.resonanceCut400To900Db in -3.5f..-0.5f)
                assertTrue("2.5-6.5 kHz upper-mid de-harshing must cut (-3.5..-0.4 dB)", cal.upperMidDeHarshDb in -3.5f..-0.4f)
                assertTrue("Mono sub anchor must stay strictly <= 140 Hz", cal.subMonoCutoffHz in 120..140)
                assertTrue("Anti-comb-filtering micro-Haas delay must stay bounded", cal.microHaasDelayMs in 0.35f..1.15f)
            }

            // ViewModel automatically engages 5M Phone-360 on Phone Speaker route and disengages on Bluetooth
            val vm = StudioEqViewModel(app)
            vm.selectTarget(AudioTarget.PHONE_SPEAKER)
            StudioAudioRuntime.updateTrack(MediaTrackInfo(title = "Cinema Orchestra 360", artist = "Hans", isPlaying = true))
            vm.applySmartAuto()
            assertTrue("5M Phone-360 must engage automatically on Phone Speaker route", vm.uiState.value.phoneManifold5MActive)
            assertNotNull("5M Phone-360 preset ID must be populated", vm.uiState.value.profile.phoneManifold5MPresetId)
            assertTrue(vm.uiState.value.phoneManifold5MSummary.contains("5M Phone-360"))

            vm.selectTarget(AudioTarget.BLUETOOTH)
            vm.applySmartAuto()
            assertFalse("5M Phone-360 must disengage on non-phone Bluetooth route", vm.uiState.value.phoneManifold5MActive)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun flowSpeakerMap_dynamicallyConnectsAndDisconnectsNodesWithLivePercentages() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "flow_dynamic_${System.nanoTime()}")
        try {
            CentroidBankEngine(dir).use { bank ->
                PhoneSpeakerManifold5M(dir).use { manifold ->
                    val iq = SongIqEngine(bank, phoneManifold = manifold)
                    val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH)

                    // 1. Vocal / Acoustic track on Phone Speaker -> keeps ALL 13 connected, attenuating rear/side clutter & SUB to 0%
                    val vocalPhoneFlow = iq.evaluateFlowSpeakerLayout(
                        fft7 = floatArrayOf(0.5f, 0.6f, 0.9f, 1.35f, 1.25f, 1.1f, 0.8f),
                        trackFlavor = "Crystal Acoustic",
                        effectiveTarget = AudioTarget.PHONE_SPEAKER,
                        spatialWidth = 1.12f,
                        spatialDepth = 0.32f,
                        vocalFocus = 0.86f,
                        currentProfile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER),
                        isMidShift = false,
                        trackTitle = "Acoustic Vocal Podcast"
                    )
                    assertEquals("Vocal phone route must keep ALL 13 speakers connected", 13, vocalPhoneFlow.customRoute.size)
                    assertTrue("SL, BL, BR, SR must NEVER be disconnected by AI", vocalPhoneFlow.customRoute.containsAll(listOf("SL", "BL", "BR", "SR", "SUB")))
                    assertEquals(0, vocalPhoneFlow.speakerNodePercentages["BL"])
                    assertEquals(0, vocalPhoneFlow.speakerNodePercentages["BR"])
                    assertEquals(0, vocalPhoneFlow.speakerNodePercentages["SL"])
                    assertEquals(0, vocalPhoneFlow.speakerNodePercentages["SR"])
                    assertEquals(0, vocalPhoneFlow.speakerNodePercentages["SUB"])
                    assertEquals(0f, vocalPhoneFlow.speakerNodeGains["BL"] ?: -1f, 0.001f)
                    assertTrue("Center C must have strong live %", (vocalPhoneFlow.speakerNodePercentages["C"] ?: 0) >= 70)

                    // 2. Cinematic / Electronic track on Bluetooth -> connects ALL 13 with active SL/SR, BL/BR, and SUB %
                    val cinemaBtFlow = iq.evaluateFlowSpeakerLayout(
                        fft7 = floatArrayOf(1.6f, 1.5f, 0.9f, 1.0f, 1.0f, 1.2f, 1.3f),
                        trackFlavor = "Symphonic 3D",
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        spatialWidth = 1.34f,
                        spatialDepth = 0.60f,
                        vocalFocus = 0.72f,
                        currentProfile = baseProfile,
                        isMidShift = false,
                        trackTitle = "Epic Cinema Surround Score"
                    )
                    assertEquals(13, cinemaBtFlow.customRoute.size)
                    assertTrue(cinemaBtFlow.customRoute.containsAll(listOf("C", "FL", "FR", "SL", "SR", "BL", "BR", "SUB")))
                    assertTrue((cinemaBtFlow.speakerNodePercentages["SL"] ?: 0) in 40..100)
                    assertTrue((cinemaBtFlow.speakerNodePercentages["BL"] ?: 0) in 35..100)
                    assertTrue((cinemaBtFlow.speakerNodePercentages["SUB"] ?: 0) in 50..100)

                    // 3. HardwareDspController + CoreTenBandDspEngine apply exact per-channel weights
                    val vocalProfile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER).copy(
                        customRoute = vocalPhoneFlow.customRoute,
                        speakerNodePercentages = vocalPhoneFlow.speakerNodePercentages
                    )
                    val cinemaProfile = baseProfile.copy(
                        customRoute = cinemaBtFlow.customRoute,
                        speakerNodePercentages = cinemaBtFlow.speakerNodePercentages
                    )
                    val dsp = HardwareDspController()
                    val vocalWeights = dsp.computeFlowChannelMixWeights(vocalProfile)
                    val cinemaWeights = dsp.computeFlowChannelMixWeights(cinemaProfile)
                    assertEquals("0% attenuated surround nodes must yield 0 surroundWeight", 0f, vocalWeights.surroundWeight, 0.001f)
                    assertTrue("Center C must carry strong vocal weight", vocalWeights.centerWeight >= 0.70f)
                    assertTrue("Cinematic 360 route must drive surroundWeight > 0.35", cinemaWeights.surroundWeight > 0.35f)
                    assertTrue("Cinematic 360 route must drive subWeight >= 0.50", cinemaWeights.subWeight >= 0.50f)
                    dsp.release()

                    val geo = CoreTenBandDspEngine.computeSpatialGeometry(
                        positions = vocalPhoneFlow.speakerPositions,
                        customRoute = vocalPhoneFlow.customRoute,
                        nodeGains = vocalPhoneFlow.speakerNodeGains,
                        nodePercentages = vocalPhoneFlow.speakerNodePercentages
                    )
                    // computeSpatialGeometry counts non-zero active satellite speakers (excluding MASTER & 0% attenuated nodes)
                    assertEquals(5, geo.activeNodeCount)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aiMasterDsp_switchesAcrossAll7Modes_andIndustryRackRulesAndMsImagerModulateSliders() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "master_dsp_rack_${System.nanoTime()}")
        try {
            CentroidBankEngine(dir).use { bank ->
                PhoneSpeakerManifold5M(dir).use { manifold ->
                    val iq = SongIqEngine(bank, phoneManifold = manifold)

                    // 1. Verify ALL 7 Master DSP Modes are actively classified across songs & MID_SHIFT
                    val chosenModes = mutableSetOf<MasterDspMode>()
                    chosenModes += iq.classifyMasterDspMode("Studio Groove Session", "Warm Groove", floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f), AudioTarget.BLUETOOTH)
                    chosenModes += iq.classifyMasterDspMode("Club Bass 808 Drop", "Sub-Bass Punch", floatArrayOf(1.7f, 1.6f, 0.9f, 0.8f, 0.8f, 1.1f, 1.2f), AudioTarget.BLUETOOTH)
                    chosenModes += iq.classifyMasterDspMode("Live Arena Concert Hall", "Synth Horizon", floatArrayOf(1.1f, 1.1f, 1.0f, 1.0f, 1.0f, 1.2f, 1.3f), AudioTarget.BLUETOOTH)
                    chosenModes += iq.classifyMasterDspMode("Acoustic Vocal Podcast", "Crystal Acoustic", floatArrayOf(0.6f, 0.7f, 0.9f, 1.3f, 1.2f, 1.1f, 0.9f), AudioTarget.BLUETOOTH)
                    chosenModes += iq.classifyMasterDspMode("Audiophile Reference Monitor", "Balanced Studio", floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f), AudioTarget.WIRED_USB)
                    chosenModes += iq.classifyMasterDspMode("Epic Cinema Atmos Trailer", "Symphonic 3D", floatArrayOf(1.4f, 1.3f, 1.0f, 1.0f, 1.0f, 1.1f, 1.2f), AudioTarget.BLUETOOTH)
                    chosenModes += iq.classifyMasterDspMode("Late Night Chill Lullaby", "Smooth Groove", floatArrayOf(0.4f, 0.4f, 0.4f, 0.4f, 0.4f, 0.4f, 0.4f), AudioTarget.BLUETOOTH)
                    assertEquals("AI classifier must actively switch across all 7 Master DSP Modes", MasterDspMode.entries.toSet(), chosenModes)

                    // Also verify MID_SHIFT dynamic mode switch on sudden bass drop
                    val midShiftMode = iq.classifyMasterDspMode(
                        trackTitle = "Progressive Track",
                        trackFlavor = "Warm Groove",
                        fft7 = floatArrayOf(1.65f, 1.55f, 0.9f, 0.8f, 0.8f, 1.1f, 1.2f),
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        isMidShift = true,
                        spectralDelta = floatArrayOf(0.70f, 0.65f, 0.1f, 0.0f, 0.0f, 0.2f, 0.2f)
                    )
                    assertEquals(MasterDspMode.CLUB_PUNCH, midShiftMode)

                    // 2. Verify Industry Rack AI Training Rules across the 3 musical categories
                    val edmRack = iq.balanceHarmonicAndDynamics(
                        rawExciter = 0.60f,
                        rawGlue = 0.44f,
                        rawPunch = 0.62f,
                        masterDsp = MasterDspMode.CLUB_PUNCH,
                        trackFlavor = "Sub-Bass Punch",
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        vocalEnergy = 0.85f,
                        bassEnergy = 1.55f,
                        crestRatio = 1.15f,
                        trackTitle = "EDM Hip-Hop Bass Drop"
                    )
                    assertTrue("EDM Exciter must be 48-68% (was ${edmRack.subExciterAmt})", edmRack.subExciterAmt in 0.48f..0.68f)
                    assertTrue("EDM Glue must be 35-50% (was ${edmRack.multibandGlueAmt})", edmRack.multibandGlueAmt in 0.35f..0.50f)
                    assertTrue("EDM Punch must be 52-68% (was ${edmRack.transientPunchAmt})", edmRack.transientPunchAmt in 0.52f..0.68f)
                    assertEquals(-0.5f, edmRack.limiterCeilingDb, 0.01f)

                    val vocalRack = iq.balanceHarmonicAndDynamics(
                        rawExciter = 0.24f,
                        rawGlue = 0.34f,
                        rawPunch = 0.30f,
                        masterDsp = MasterDspMode.VOCAL_CLARITY,
                        trackFlavor = "Crystal Acoustic",
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        vocalEnergy = 1.30f,
                        bassEnergy = 0.65f,
                        crestRatio = 1.25f,
                        trackTitle = "Acoustic Vocal Podcast"
                    )
                    assertTrue("Vocal Exciter must be 15-30% (was ${vocalRack.subExciterAmt})", vocalRack.subExciterAmt in 0.15f..0.30f)
                    assertTrue("Vocal Glue must be 25-40% (was ${vocalRack.multibandGlueAmt})", vocalRack.multibandGlueAmt in 0.25f..0.40f)
                    assertTrue("Vocal Punch must be 25-38% (was ${vocalRack.transientPunchAmt})", vocalRack.transientPunchAmt in 0.25f..0.38f)
                    assertEquals(-0.3f, vocalRack.limiterCeilingDb, 0.01f)

                    val rockRack = iq.balanceHarmonicAndDynamics(
                        rawExciter = 0.45f,
                        rawGlue = 0.50f,
                        rawPunch = 0.54f,
                        masterDsp = MasterDspMode.CINEMA_SURROUND,
                        trackFlavor = "Rock Dynamics",
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        vocalEnergy = 1.0f,
                        bassEnergy = 1.15f,
                        crestRatio = 1.20f,
                        trackTitle = "Cinematic Rock Anthem"
                    )
                    assertTrue("Rock/Cinema Exciter must be 35-55% (was ${rockRack.subExciterAmt})", rockRack.subExciterAmt in 0.35f..0.55f)
                    assertTrue("Rock/Cinema Glue must be 42-58% (was ${rockRack.multibandGlueAmt})", rockRack.multibandGlueAmt in 0.42f..0.58f)
                    assertTrue("Rock/Cinema Punch must be 45-60% (was ${rockRack.transientPunchAmt})", rockRack.transientPunchAmt in 0.45f..0.60f)
                    assertEquals(-0.5f, rockRack.limiterCeilingDb, 0.01f)

                    // 3. ViewModel [M/S] Imager (0.6x..1.5x, default 1.0x), AI toggle, lock & slider movement
                    val vm = StudioEqViewModel(app)
                    assertEquals(1.00f, DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).msImagerWidth, 0.001f)
                    assertTrue(vm.uiState.value.aiMsImagerEnabled)

                    vm.setMsImagerWidth(2.4f) // must clamp at 1.5x
                    assertEquals(1.50f, vm.uiState.value.profile.msImagerWidth, 0.001f)
                    assertTrue(vm.uiState.value.userOverrodeMsImager)

                    vm.setMsImagerWidth(0.2f) // must clamp at 0.6x
                    assertEquals(0.60f, vm.uiState.value.profile.msImagerWidth, 0.001f)

                    // Locked [M/S] Imager does not snap back during Smart Auto
                    StudioAudioRuntime.updateTrack(MediaTrackInfo("Epic Symphonic 3D", "Orchestra", isPlaying = true))
                    vm.applySmartAuto()
                    assertEquals(0.60f, vm.uiState.value.profile.msImagerWidth, 0.001f)

                    // Unlocking allows AI to modulate [M/S] Imager & Industry Rack sliders actively
                    vm.unlockMsImagerOverride()
                    vm.unlockIndustryRackOverride()
                    vm.applySmartAuto()
                    assertTrue("Unlocked AI must move [M/S] Imager into 0.6..1.5x", vm.uiState.value.profile.msImagerWidth > 0.80f)
                    assertTrue(vm.uiState.value.profile.msImagerWidth in 0.60f..1.50f)

                    vm.resetMsImagerWidth()
                    assertEquals(1.00f, vm.uiState.value.profile.msImagerWidth, 0.001f)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun spatialEngine_supportsBinauralXtcAndSimultaneousHybridHrtfXtc() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "spatial_dual_${System.nanoTime()}")
        try {
            CentroidBankEngine(dir).use { bank ->
                PhoneSpeakerManifold5M(dir).use { manifold ->
                    val iq = SongIqEngine(bank, phoneManifold = manifold)
                    val stereoMatch = bank.searchStereoPreLayoutBank(floatArrayOf(1f, 1f, 1f, 1f, 1f, 1f, 1f), AudioTarget.BLUETOOTH.devCode)

                    val binaural = iq.evaluateSpatialAndStereoJudge(
                        fft7 = floatArrayOf(0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.3f, 1.4f),
                        trackFlavor = "FPS Esports",
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        stereoMatch = stereoMatch,
                        trackTitle = "Valorant Footsteps"
                    )
                    assertEquals(SpatialRenderMode.BINAURAL, binaural.spatialMode)
                    assertTrue(binaural.spatialMode.usesBinauralHrtf)
                    assertFalse(binaural.spatialMode.usesSpeakerXtc)

                    val xtc = iq.evaluateSpatialAndStereoJudge(
                        fft7 = floatArrayOf(0.9f, 0.9f, 1.0f, 1.0f, 1.0f, 1.0f, 0.9f),
                        trackFlavor = "Warm Groove",
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        stereoMatch = stereoMatch,
                        trackTitle = "Nearfield Soundbar Monitor Live"
                    )
                    assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, xtc.spatialMode)
                    assertFalse(xtc.spatialMode.usesBinauralHrtf)
                    assertTrue(xtc.spatialMode.usesSpeakerXtc)

                    val hybrid = iq.evaluateSpatialAndStereoJudge(
                        fft7 = floatArrayOf(1.3f, 1.2f, 1.0f, 1.0f, 1.0f, 1.2f, 1.3f),
                        trackFlavor = "Symphonic 3D",
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        stereoMatch = stereoMatch,
                        trackTitle = "Atmos 360 Symphonic Cinema"
                    )
                    assertEquals(SpatialRenderMode.HYBRID_HRTF_XTC, hybrid.spatialMode)
                    assertTrue(hybrid.spatialMode.usesBinauralHrtf)
                    assertTrue(hybrid.spatialMode.usesSpeakerXtc)

                    // ViewModel dual layer toggles enable simultaneous Hybrid HRTF+XTC
                    val vm = StudioEqViewModel(app)
                    vm.setSpatialMode(SpatialRenderMode.BINAURAL)
                    assertEquals(SpatialRenderMode.BINAURAL, vm.uiState.value.profile.spatialMode)
                    vm.toggleSpatialXtcLayer(true)
                    assertEquals(SpatialRenderMode.HYBRID_HRTF_XTC, vm.uiState.value.profile.spatialMode)
                    assertTrue(vm.uiState.value.userOverrodeSpatial)

                    vm.toggleSpatialHrtfLayer(false)
                    assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, vm.uiState.value.profile.spatialMode)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun userPresetDelete_removesOnlyUserPresetAndKeepsBuiltInCatalogIntact() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        val builtInCountBefore = IndustryPresetCatalog.builtInPresets.size

        vm.setBandGain(2, 3.0f)
        vm.saveCurrentAsUserPreset("My Midnight Mix")
        val saved = vm.uiState.value.userPresets.first { it.title == "My Midnight Mix" }
        vm.applyPreset(saved)
        assertEquals("My Midnight Mix", vm.uiState.value.activeMatchedPresetTitle)

        // Attempting to delete a built-in Industry preset must be ignored cleanly
        vm.deleteUserPreset("harman_2020")
        assertEquals(builtInCountBefore, IndustryPresetCatalog.builtInPresets.size)
        assertTrue(vm.uiState.value.userPresets.any { it.id == saved.id })

        // Deleting the User Preset removes it and clears activeMatchedPresetTitle
        vm.deleteUserPreset(saved.id)
        assertTrue(vm.uiState.value.userPresets.none { it.id == saved.id })
        assertNotEquals("My Midnight Mix", vm.uiState.value.activeMatchedPresetTitle)
    }

    @Test
    fun securityAndPower_zeroBootReceiverOrTrayKeepAliveReferences() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pkgInfo = app.packageManager.getPackageInfo(
            app.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS or android.content.pm.PackageManager.GET_RECEIVERS
        )
        val perms = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertTrue(
            "App must NOT declare RECEIVE_BOOT_COMPLETED",
            perms.none { it.contains("BOOT_COMPLETED", ignoreCase = true) }
        )
        val receivers = pkgInfo.receivers?.map { it.name }.orEmpty()
        assertTrue(
            "App must NOT declare any boot auto-start receiver",
            receivers.none { it.contains("Boot", ignoreCase = true) }
        )
    }

    @Test
    fun industryAndUserPresets_longPressReorderAndDeletePersistence() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        val builtInCountBefore = IndustryPresetCatalog.builtInPresets.size

        // 1. Save a User Preset -> appears at front of unified INDUSTRY & USER PRESETS list
        vm.setBandGain(3, 2.5f)
        vm.saveCurrentAsUserPreset("Custom Rearrange Preset")
        val savedUser = vm.uiState.value.userPresets.first { it.title == "Custom Rearrange Preset" }
        val initialOrdered = vm.uiState.value.orderedVisiblePresets()
        assertEquals(savedUser.id, initialOrdered.first().id)
        assertTrue("Unified list must contain both User and Industry presets", initialOrdered.size > 5)

        // 2. Drag User Preset anywhere into the middle of Industry Presets (e.g. slot 4)
        val targetSlotPreset = initialOrdered[4]
        vm.reorderPreset(savedUser.id, targetSlotPreset.id)
        val afterUserMove = vm.uiState.value.orderedVisiblePresets()
        assertEquals(
            "User preset must land at the exact target index inside INDUSTRY & USER PRESETS",
            4,
            afterUserMove.indexOfFirst { it.id == savedUser.id }
        )

        // 3. Drag an Industry Preset to the very first slot (index 0)
        val industryToTop = afterUserMove.last()
        vm.reorderPreset(industryToTop.id, afterUserMove.first().id)
        val afterIndustryMove = vm.uiState.value.orderedVisiblePresets()
        assertEquals(industryToTop.id, afterIndustryMove.first().id)

        // 4. Long-press Delete on a Built-in Industry Preset hides it cleanly (catalog stays immutable) & Restore brings it back
        val builtInToRemove = afterIndustryMove.first { !it.isUserPreset }
        vm.removePresetFromLibrary(builtInToRemove.id)
        assertTrue(vm.uiState.value.hiddenBuiltInPresetIds.contains(builtInToRemove.id))
        assertTrue(vm.uiState.value.orderedVisiblePresets().none { it.id == builtInToRemove.id })
        assertEquals(builtInCountBefore, IndustryPresetCatalog.builtInPresets.size)

        vm.restoreHiddenBuiltInPresets()
        assertTrue(vm.uiState.value.hiddenBuiltInPresetIds.isEmpty())
        assertTrue(vm.uiState.value.orderedVisiblePresets().any { it.id == builtInToRemove.id })

        // 5. Long-press Delete on User Preset permanently removes it
        vm.removePresetFromLibrary(savedUser.id)
        assertTrue(vm.uiState.value.userPresets.none { it.id == savedUser.id })
        assertTrue(vm.uiState.value.orderedVisiblePresets().none { it.id == savedUser.id })

        // 6. Verify StudioStorageRepository persists presetOrderIds and hiddenBuiltInPresetIds cleanly
        val dir = File(app.cacheDir, "preset_order_persist_${System.nanoTime()}")
        try {
            val repo = StudioStorageRepository(dir)
            val customOrder = listOf("harman_2020", "atmos_3d", "club_punch")
            val hidden = setOf("studio_flat")
            repo.saveSettings(
                repo.loadSettings().copy(
                    presetOrderIds = customOrder,
                    hiddenBuiltInPresetIds = hidden
                )
            )
            val reloaded = repo.loadSettings()
            assertEquals(customOrder, reloaded.presetOrderIds)
            assertEquals(hidden, reloaded.hiddenBuiltInPresetIds)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun master360SurroundMotion_movesAllAroundStageComputesHrtfCuesAndPersists() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val anchor = SpeakerCoordinate(0.50f, 0.50f)

        // 1. Verify ORBIT_360 sweeps smoothly across all 4 cardinal quadrants (Front, Right, Rear, Left)
        val frontPos = Master360MotionEngine.computePosition(0f, MasterOrbitMode.ORBIT_360, 0.24f, anchor)
        val rightPos = Master360MotionEngine.computePosition((PI / 2.0).toFloat(), MasterOrbitMode.ORBIT_360, 0.24f, anchor)
        val rearPos = Master360MotionEngine.computePosition(PI.toFloat(), MasterOrbitMode.ORBIT_360, 0.24f, anchor)
        val leftPos = Master360MotionEngine.computePosition((1.5 * PI).toFloat(), MasterOrbitMode.ORBIT_360, 0.24f, anchor)

        assertTrue("0 rad must place MASTER in Front (y < 0.35)", frontPos.y < 0.35f)
        assertTrue("pi/2 rad must place MASTER on Right (x > 0.65)", rightPos.x > 0.65f)
        assertTrue("pi rad must place MASTER in Rear (y > 0.65)", rearPos.y > 0.65f)
        assertTrue("3pi/2 rad must place MASTER on Left (x < 0.35)", leftPos.x < 0.35f)

        // 2. Verify FIGURE_8 sweeps both sides and front/rear, while STATIC_CENTER stays anchored
        val fig8RightFront = Master360MotionEngine.computePosition((PI / 4.0).toFloat(), MasterOrbitMode.FIGURE_8, 0.26f, anchor)
        val fig8LeftRear = Master360MotionEngine.computePosition((5.0 * PI / 4.0).toFloat(), MasterOrbitMode.FIGURE_8, 0.26f, anchor)
        assertTrue("Figure-8 must sweep Right-Front", fig8RightFront.x > 0.62f && fig8RightFront.y < 0.40f)
        assertTrue("Figure-8 must sweep Left-Front/Rear across opposite side", fig8LeftRear.x < 0.38f)

        val staticPos = Master360MotionEngine.computePosition(1.7f, MasterOrbitMode.STATIC_CENTER, 0.26f, anchor)
        assertEquals(anchor.x, staticPos.x, 0.001f)
        assertEquals(anchor.y, staticPos.y, 0.001f)

        // 3. Verify 360° surround psychoacoustic cues (L/R ILD + Front/Rear Pinna HRTF)
        val frontCues = Master360MotionEngine.computeSurroundCues(frontPos.x, frontPos.y, anchor)
        val rearCues = Master360MotionEngine.computeSurroundCues(rearPos.x, rearPos.y, anchor)
        val rightCues = Master360MotionEngine.computeSurroundCues(rightPos.x, rightPos.y, anchor)
        val leftCues = Master360MotionEngine.computeSurroundCues(leftPos.x, leftPos.y, anchor)

        assertTrue("Right position must bias ILD positively", rightCues.lrPanOffset > 0.25f)
        assertTrue("Left position must bias ILD negatively", leftCues.lrPanOffset < -0.25f)
        assertTrue("Front position must have positive presence pinna cue", frontCues.rearPinnaShadeDb > 0.3f)
        assertTrue("Rear position must apply posterior head-shadowing", rearCues.rearPinnaShadeDb < -0.8f)
        assertTrue("Rear position must add warm rear wrap", rearCues.rearWarmthDb > 0.4f)

        // 4. Verify speaker proximity excitation peaks on the nearest speaker
        val defaults = SpeakerNode.defaultNormalizedPositions()
        val frontCenter = defaults[SpeakerNode.C.key]!!
        val rearLeft = defaults[SpeakerNode.BL.key]!!
        val proxFrontToC = Master360MotionEngine.speakerProximityBoost(frontPos.x, frontPos.y, frontCenter.x, frontCenter.y)
        val proxFrontToBL = Master360MotionEngine.speakerProximityBoost(frontPos.x, frontPos.y, rearLeft.x, rearLeft.y)
        assertTrue("Front MASTER must excite Front Center C much more than Rear BL", proxFrontToC > proxFrontToBL + 0.35f)

        // 5. Verify ViewModel orbit controls, clamping, manual MASTER drag pausing orbit, and persistence
        val vm = StudioEqViewModel(app)
        assertTrue("360° Master Surround Orbit must default ON", vm.uiState.value.master360OrbitEnabled)
        assertEquals(MasterOrbitMode.AI_SMART, vm.uiState.value.masterOrbitMode)

        vm.setMasterOrbitMode(MasterOrbitMode.FIGURE_8)
        assertEquals(MasterOrbitMode.FIGURE_8, vm.uiState.value.masterOrbitMode)
        assertTrue(vm.uiState.value.master360OrbitEnabled)

        vm.setMasterOrbitSpeed(3.0f) // clamps to 1.50f
        assertEquals(1.50f, vm.uiState.value.masterOrbitSpeed, 0.001f)
        vm.setMasterOrbitRadius(0.90f) // clamps to 0.34f
        assertEquals(0.34f, vm.uiState.value.masterOrbitRadius, 0.001f)

        // Manually dragging MASTER pauses auto-orbit cleanly to STATIC_CENTER
        vm.updateSpeakerPosition(SpeakerNode.MASTER.key, 0.62f, 0.44f)
        assertFalse(vm.uiState.value.master360OrbitEnabled)
        assertEquals(MasterOrbitMode.STATIC_CENTER, vm.uiState.value.masterOrbitMode)
        assertEquals(0.62f, vm.uiState.value.profile.speakerPositions[SpeakerNode.MASTER.key]!!.x, 0.001f)

        // Re-enabling orbit from STATIC_CENTER automatically resumes AI_SMART
        vm.setMaster360OrbitEnabled(true)
        assertTrue(vm.uiState.value.master360OrbitEnabled)
        assertEquals(MasterOrbitMode.AI_SMART, vm.uiState.value.masterOrbitMode)

        // Storage repository round-trip persistence
        val dir = File(app.cacheDir, "master_orbit_persist_${System.nanoTime()}")
        try {
            val repo = StudioStorageRepository(dir)
            repo.saveSettings(
                repo.loadSettings().copy(
                    master360OrbitEnabled = true,
                    masterOrbitMode = MasterOrbitMode.AUDIO_DRIFT,
                    masterOrbitSpeed = 0.85f,
                    masterOrbitRadius = 0.28f
                )
            )
            val reloaded = repo.loadSettings()
            assertTrue(reloaded.master360OrbitEnabled)
            assertEquals(MasterOrbitMode.AUDIO_DRIFT, reloaded.masterOrbitMode)
            assertEquals(0.85f, reloaded.masterOrbitSpeed, 0.001f)
            assertEquals(0.28f, reloaded.masterOrbitRadius, 0.001f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun master360Motion_neverRotatesWhenPaused_andAiChoreographsHoldOrbitAndTeleport() {
        val anchor = SpeakerCoordinate(0.50f, 0.50f)

        // 1. Strict Playback Gate: when music is NOT playing, motion MUST be completely off
        StudioAudioRuntime.configureMaster360Orbit(
            enabled = true,
            mode = MasterOrbitMode.ORBIT_360,
            speed = 0.60f,
            radius = 0.24f
        )
        StudioAudioRuntime.updateAudioActive(false)
        assertFalse(
            "MASTER must NEVER rotate when no song is playing",
            StudioAudioRuntime.resolveActiveMotionParameters(musicPlaying = false).shouldMove
        )
        assertTrue(StudioAudioRuntime.masterMotionDirective.value.contains("PAUSED"))

        // 2. Trained AI Choreography — Vocal / Podcast / Esports -> AI HOLD (no dizzy spinning)
        val podcastDecision = Master360MotionEngine.evaluateAiChoreography(
            trackTitle = "Daily Tech Podcast Acoustic Vocal",
            trackFlavor = "Crystal Acoustic",
            fft7 = floatArrayOf(0.5f, 0.6f, 0.9f, 1.3f, 1.2f, 0.9f, 0.7f),
            effectiveTarget = AudioTarget.BLUETOOTH,
            anchor = anchor
        )
        assertFalse("Podcast/Vocal must hold rock-solid center", podcastDecision.shouldRotate)
        assertEquals(MasterOrbitMode.STATIC_CENTER, podcastDecision.effectivePattern)
        assertFalse(podcastDecision.shouldTeleport)
        assertTrue(podcastDecision.directiveLabel.contains("AI HOLD"))

        // 3. Symphonic 3D Cinema -> smooth 360° Orbit
        val cinemaDecision = Master360MotionEngine.evaluateAiChoreography(
            trackTitle = "Epic Orchestra Atmos Cinema Score",
            trackFlavor = "Symphonic 3D",
            fft7 = floatArrayOf(1.1f, 1.0f, 0.9f, 0.9f, 1.0f, 1.1f, 1.2f),
            effectiveTarget = AudioTarget.BLUETOOTH,
            anchor = anchor
        )
        assertTrue("Symphonic Cinema track should orbit smoothly", cinemaDecision.shouldRotate)
        assertEquals(MasterOrbitMode.ORBIT_360, cinemaDecision.effectivePattern)

        // 4. Synthwave / Trance -> 8D Figure-8 Sweep
        val synthDecision = Master360MotionEngine.evaluateAiChoreography(
            trackTitle = "Cyberpunk Neon Trance Synthwave",
            trackFlavor = "Synth Horizon",
            fft7 = floatArrayOf(1.3f, 1.2f, 0.9f, 0.8f, 1.0f, 1.2f, 1.3f),
            effectiveTarget = AudioTarget.BLUETOOTH,
            anchor = anchor
        )
        assertTrue(synthDecision.shouldRotate)
        assertEquals(MasterOrbitMode.FIGURE_8, synthDecision.effectivePattern)

        // 5. Mid-Song Bass Drop -> Instantaneous AI TELEPORT jump!
        val dropDecision = Master360MotionEngine.evaluateAiChoreography(
            trackTitle = "Club EDM Bass Drop Remix",
            trackFlavor = "Sub-Bass Punch",
            fft7 = floatArrayOf(1.85f, 1.75f, 0.9f, 0.8f, 0.9f, 1.1f, 1.2f),
            spectralDelta = floatArrayOf(0.65f, 0.58f, 0.05f, 0.0f, 0.0f, 0.12f, 0.15f),
            isMidShift = true,
            shiftDelta = 0.42f,
            effectiveTarget = AudioTarget.BLUETOOTH,
            anchor = anchor,
            teleportStep = 0
        )
        assertTrue("Bass drop must trigger AI TELEPORT", dropDecision.shouldTeleport)
        assertNotNull("Teleport target coordinate must be computed", dropDecision.teleportTarget)
        assertTrue(dropDecision.directiveLabel.contains("AI TELEPORT"))

        // 6. Live transient spike evaluator triggers instant teleport on sudden high riser
        val riserTeleport = Master360MotionEngine.evaluateLiveTransientTeleport(
            currentFft7 = floatArrayOf(0.8f, 0.9f, 0.9f, 0.9f, 1.0f, 1.55f, 1.65f),
            previousFft7 = floatArrayOf(0.8f, 0.8f, 0.8f, 0.8f, 0.8f, 0.80f, 0.85f),
            trackTitle = "Progressive Electro Anthem",
            trackFlavor = "Synth Horizon",
            effectiveTarget = AudioTarget.BLUETOOTH,
            anchor = anchor,
            radius = 0.25f,
            teleportStep = 0
        )
        assertNotNull("Sudden treble riser must trigger live transient teleport", riserTeleport)
        assertTrue(riserTeleport!!.shouldTeleport)

        // 7. Applying AI Teleport in StudioAudioRuntime only fires while music IS playing
        StudioAudioRuntime.configureMaster360Orbit(
            enabled = true,
            mode = MasterOrbitMode.AI_SMART,
            speed = 0.55f,
            radius = 0.24f
        )
        val nonceBefore = StudioAudioRuntime.masterTeleportNonce.value
        StudioAudioRuntime.applyAiMasterChoreography(dropDecision, isAudioActive = false)
        assertEquals("Paused playback must NOT trigger teleport", nonceBefore, StudioAudioRuntime.masterTeleportNonce.value)

        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.applyAiMasterChoreography(dropDecision, isAudioActive = true)
        assertEquals(nonceBefore + 1L, StudioAudioRuntime.masterTeleportNonce.value)
        assertNotNull(StudioAudioRuntime.masterTeleportOrigin.value)
        val landedTarget = dropDecision.teleportTarget!!
        assertEquals(landedTarget.x, StudioAudioRuntime.liveMasterPosition.value.x, 0.001f)
        assertEquals(landedTarget.y, StudioAudioRuntime.liveMasterPosition.value.y, 0.001f)

        // Pausing immediately stops movement & resets directive cleanly
        StudioAudioRuntime.updateAudioActive(false)
        assertFalse(StudioAudioRuntime.resolveActiveMotionParameters(musicPlaying = false).shouldMove)
    }

    @Test
    fun aiControls_orbitSpeedAnd360SweepRadius_andDefaultAll13SpeakersConnected() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        // Default profile must keep ALL 13 speakers connected including SL, BL, BR, SR with active non-zero %
        for (target in AudioTarget.entries) {
            val route = DeviceProfile.defaultFor(target).customRoute
            assertEquals("Default route for $target must have all 13 nodes connected", 13, route.size)
            assertTrue(route.containsAll(listOf("SL", "BL", "BR", "SR", "SUB", "MASTER")))
        }
        assertEquals(13, vm.uiState.value.profile.customRoute.size)
        for (key in listOf("SL", "SR", "BL", "BR")) {
            val startupPct = vm.uiState.value.profile.speakerNodePercentages[key] ?: 0
            assertTrue("Startup percentage for $key must be actively driven >= 42% (was $startupPct%)", startupPct >= 42)
        }
        assertTrue(vm.uiState.value.aiOrbitSpeedEnabled)
        assertTrue(vm.uiState.value.aiOrbitRadiusEnabled)

        // Regular music track on Phone Speaker ("Sheher") must actively use SL, SR, BL, BR (>= 42%) without manual toggling
        vm.selectTarget(AudioTarget.PHONE_SPEAKER)
        StudioAudioRuntime.updateTrack(MediaTrackInfo(title = "Sheher", artist = "Gaurav", isPlaying = true))
        vm.applySmartAuto()
        for (key in listOf("SL", "SR", "BL", "BR")) {
            val phonePct = vm.uiState.value.profile.speakerNodePercentages[key] ?: 0
            assertTrue("Phone Speaker song must actively drive $key >= 42% (was $phonePct%)", phonePct >= 42)
        }

        // Turning BR OFF manually and then tapping Unlock for AI must immediately restore active AI % (>= 42%)
        vm.toggleCustomRouteNode("BR")
        assertEquals(0, vm.uiState.value.profile.speakerNodePercentages["BR"])
        vm.unlockFlowMapOverride()
        assertTrue(vm.uiState.value.profile.customRoute.contains("BR"))
        assertTrue((vm.uiState.value.profile.speakerNodePercentages["BR"] ?: 0) >= 42)

        // AI updates Orbit Speed & Sweep Radius according to high-energy EDM song
        vm.selectTarget(AudioTarget.BLUETOOTH)
        StudioAudioRuntime.updateTrack(MediaTrackInfo(title = "Festival EDM Club Bass Drop", artist = "DJ Pulse", isPlaying = true))
        vm.applySmartAuto()
        val edmSpeed = vm.uiState.value.masterOrbitSpeed
        val edmRadius = vm.uiState.value.masterOrbitRadius
        assertTrue("EDM AI Orbit Speed should elevate above 0.70x (was $edmSpeed)", edmSpeed > 0.70f)
        assertTrue("EDM AI Sweep Radius should expand above 0.24f on Bluetooth (was $edmRadius)", edmRadius > 0.24f)

        // Manual drag locks Orbit Speed & Sweep Radius against AI snap-back
        vm.setMasterOrbitSpeed(0.32f)
        vm.setMasterOrbitRadius(0.14f)
        assertTrue(vm.uiState.value.userOverrodeOrbitSpeed)
        assertTrue(vm.uiState.value.userOverrodeOrbitRadius)

        StudioAudioRuntime.updateTrack(MediaTrackInfo(title = "Cyberpunk Neon Synthwave Trance", artist = "Synth", isPlaying = true))
        vm.applySmartAuto()
        assertEquals(0.32f, vm.uiState.value.masterOrbitSpeed, 0.001f)
        assertEquals(0.14f, vm.uiState.value.masterOrbitRadius, 0.001f)

        // Turning AI Orbit Speed / Radius OFF stops AI control; unlocking restores AI updates
        vm.setAiOrbitSpeedEnabled(false)
        vm.unlockOrbitSpeedOverride()
        vm.unlockOrbitRadiusOverride()
        vm.applySmartAuto()
        assertEquals(0.32f, vm.uiState.value.masterOrbitSpeed, 0.001f) // AI Speed switch still OFF
        assertTrue("Unlocked AI Radius should adapt again (was ${vm.uiState.value.masterOrbitRadius})", vm.uiState.value.masterOrbitRadius > 0.20f)

        vm.setAiOrbitSpeedEnabled(true)
        vm.applySmartAuto()
        assertTrue("Re-enabled AI Orbit Speed should adapt again (was ${vm.uiState.value.masterOrbitSpeed})", vm.uiState.value.masterOrbitSpeed > 0.55f)
    }

    @Test
    fun aiHasAccessToAll20BuiltInPresetsAndUserPresets_switchesBySong() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "all_20_presets_${System.nanoTime()}")
        try {
            CentroidBankEngine(dir).use { bank ->
                val iq = SongIqEngine(bank)
                val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH)
                val builtInById = IndustryPresetCatalog.builtInPresets.filter { it.id != "auto" }.associateBy { it.id }
                assertTrue("Expected at least 20 built-in presets, got ${builtInById.size}", builtInById.size >= 20)

                // Probe diverse song scenarios targeting all 20 built-in presets
                val probes = listOf(
                    Triple("Reference Linear Flat Mix", "Balanced Studio", floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f)),
                    Triple("Cinema Immersion 3D Blockbuster", "Symphonic 3D", floatArrayOf(1.45f, 1.35f, 1.0f, 1.0f, 1.05f, 1.2f, 1.3f)),
                    Triple("FPS Esports Footsteps Radar", "FPS Esports", floatArrayOf(0.55f, 0.65f, 0.9f, 1.2f, 1.3f, 1.45f, 1.4f)),
                    Triple("Crystal Speech Talk Podcast", "Crystal Acoustic", floatArrayOf(0.55f, 0.6f, 0.9f, 1.4f, 1.3f, 1.05f, 0.8f)),
                    Triple("Boult BassBox Q60 Party Boom", "Sub-Bass Punch", floatArrayOf(1.85f, 1.7f, 0.9f, 0.85f, 0.9f, 1.25f, 1.3f)),
                    Triple("Psychoacoustic Deep Sub Boom", "Sub-Bass Punch", floatArrayOf(1.9f, 1.75f, 0.85f, 0.8f, 0.85f, 1.15f, 1.2f)),
                    Triple("Harman Target 2020 Audiophile", "Warm Groove", floatArrayOf(1.1f, 1.05f, 0.95f, 1.0f, 1.05f, 1.1f, 1.15f)),
                    Triple("Atmos Ultra 3D Dome Soundstage", "Synth Horizon", floatArrayOf(1.3f, 1.25f, 0.95f, 1.0f, 1.15f, 1.35f, 1.4f)),
                    Triple("Master Studio Glue Warm Analog", "Warm Groove", floatArrayOf(1.1f, 1.05f, 1.0f, 1.0f, 0.95f, 0.95f, 0.9f)),
                    Triple("Master Club Punch 808 Drop", "Sub-Bass Punch", floatArrayOf(1.65f, 1.55f, 0.95f, 0.85f, 0.85f, 1.2f, 1.25f)),
                    Triple("Master Concert Hall Orchestra", "Symphonic 3D", floatArrayOf(1.15f, 1.1f, 1.0f, 1.05f, 1.1f, 1.25f, 1.3f)),
                    Triple("Master Vocal Clarity Ballad", "Crystal Acoustic", floatArrayOf(0.65f, 0.7f, 0.95f, 1.35f, 1.25f, 1.1f, 0.95f)),
                    Triple("Master Cinema Surround Film", "Symphonic 3D", floatArrayOf(1.4f, 1.3f, 0.95f, 1.05f, 1.0f, 1.1f, 1.15f)),
                    Triple("Master Late Night Quiet Midnight", "Smooth Groove", floatArrayOf(0.45f, 0.45f, 0.45f, 0.45f, 0.45f, 0.4f, 0.4f)),
                    Triple("1M Stereo Club Sub Coherent", "Sub-Bass Punch", floatArrayOf(1.75f, 1.6f, 0.95f, 0.9f, 0.9f, 1.15f, 1.2f)),
                    Triple("1M Stereo Holographic 360 Stage", "Synth Horizon", floatArrayOf(1.15f, 1.1f, 0.95f, 1.0f, 1.1f, 1.25f, 1.3f)),
                    Triple("1M Stereo Speaker XTC Nearfield", "Warm Groove", floatArrayOf(1.0f, 1.0f, 1.0f, 1.05f, 1.05f, 1.1f, 1.1f)),
                    Triple("1M Stereo Vocal Center Lock", "Crystal Acoustic", floatArrayOf(0.75f, 0.8f, 1.0f, 1.35f, 1.25f, 1.05f, 0.95f)),
                    Triple("1M Stereo Binaural Velour 360", "Smooth Groove", floatArrayOf(1.1f, 1.05f, 0.95f, 1.0f, 1.05f, 1.1f, 1.05f)),
                    Triple("1M Stereo Warm Analog Wide", "Warm Groove", floatArrayOf(1.15f, 1.15f, 1.05f, 1.05f, 1.0f, 1.0f, 0.9f))
                )

                val matchedTitles = mutableSetOf<String>()
                probes.forEachIndexed { idx, (title, _, fft) ->
                    val target = if (idx == 16) AudioTarget.PHONE_SPEAKER else AudioTarget.BLUETOOTH
                    val res = iq.synthesizeForTrack(
                        track = MediaTrackInfo(title = title, artist = "Studio Probe", isPlaying = true),
                        effectiveTarget = target,
                        currentProfile = baseProfile,
                        fft7 = fft,
                        userOverrodeMaster = false,
                        userOverrodeBeta = false
                    )
                    res.matchedPresetTitle?.let { matchedTitles.add(it) }
                }

                // AI must select a rich, diverse set of presets across Built-in categories (Master, 1M Stereo, Harman, Atmos, FPS, etc.)
                assertTrue("AI should actively switch across >= 10 distinct presets across diverse tracks (got ${matchedTitles.size}: $matchedTitles)", matchedTitles.size >= 10)

                // Explicitly verify scoring engine sees all 20 built-in presets + user presets
                val topAtmos = iq.scoreCatalogAndUserPresets(
                    trackTitle = "Atmos Ultra 3D Spatial",
                    trackFlavor = "Synth Horizon",
                    classifiedMaster = MasterDspMode.CINEMA_SURROUND,
                    fft7 = floatArrayOf(1.3f, 1.2f, 1.0f, 1.0f, 1.1f, 1.3f, 1.4f),
                    crestRatio = 1.3f,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    userPresets = emptyList(),
                    hiddenBuiltInPresetIds = emptySet()
                )
                assertEquals("Atmos Ultra 3D", topAtmos?.first?.title)

                // Hiding a built-in preset excludes it from AI selection
                val topWithoutAtmos = iq.scoreCatalogAndUserPresets(
                    trackTitle = "Atmos Ultra 3D Spatial",
                    trackFlavor = "Synth Horizon",
                    classifiedMaster = MasterDspMode.CINEMA_SURROUND,
                    fft7 = floatArrayOf(1.3f, 1.2f, 1.0f, 1.0f, 1.1f, 1.3f, 1.4f),
                    crestRatio = 1.3f,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    userPresets = emptyList(),
                    hiddenBuiltInPresetIds = setOf("atmos_3d")
                )
                assertNotEquals("Atmos Ultra 3D", topWithoutAtmos?.first?.title)

                // Custom User Preset is eligible & selected when it matches a song's contour & keywords
                val customUser = StudioPreset(
                    id = "user_custom_jazz",
                    title = "Midnight Jazz Brass Curve",
                    subtitle = "Custom user preset",
                    category = "User",
                    bands = listOf(1.2f, 1.4f, 0.8f, 0.4f, 0.6f, 1.2f, 1.5f, 1.8f, 1.2f, 1.0f),
                    preampDb = -1.0f,
                    masterDsp = MasterDspMode.CONCERT_HALL_3D,
                    betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                    isUserPreset = true
                )
                val userWinner = iq.scoreCatalogAndUserPresets(
                    trackTitle = "Midnight Jazz Brass Solo",
                    trackFlavor = "Warm Groove",
                    classifiedMaster = MasterDspMode.CONCERT_HALL_3D,
                    fft7 = floatArrayOf(1.1f, 1.1f, 1.0f, 1.1f, 1.2f, 1.25f, 1.15f),
                    crestRatio = 1.4f,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    userPresets = listOf(customUser),
                    hiddenBuiltInPresetIds = emptySet()
                )
                assertEquals("Midnight Jazz Brass Curve", userWinner?.first?.title)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun masterAudioEngineUpdate_beatSyncedRamp_loudnessMatching_4sSilenceHold_andDolbyAtmosSynergy() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "master_engine_update_${System.nanoTime()}")
        try {
            CentroidBankEngine(dir).use { bank ->
                val iq = SongIqEngine(bank)

                // 1. Beat & Tempo-Synced Shift Speed:
                // High-BPM (> 120 BPM) selects faster ramp times (150-250 ms) than mid-tempo (300-500 ms) and slow/quiet (600-1200 ms)
                val fastRamp = iq.computeBeatSyncedRampMs(
                    bpm = 138f,
                    rmsEnergy = 0.85f,
                    onsetFlux = 0.52f,
                    sensitivity = MidShiftSensitivity.AUTO_BEAT,
                    userLockedSensitivity = false
                )
                val midRamp = iq.computeBeatSyncedRampMs(
                    bpm = 102f,
                    rmsEnergy = 0.60f,
                    onsetFlux = 0.15f,
                    sensitivity = MidShiftSensitivity.AUTO_BEAT,
                    userLockedSensitivity = false
                )
                val slowRamp = iq.computeBeatSyncedRampMs(
                    bpm = 72f,
                    rmsEnergy = 0.22f,
                    onsetFlux = 0.05f,
                    sensitivity = MidShiftSensitivity.AUTO_BEAT,
                    userLockedSensitivity = false
                )
                assertTrue("Fast beat ramp must be 150..250 ms (was $fastRamp)", fastRamp in 150..250)
                assertTrue("Mid-tempo ramp must be 300..500 ms (was $midRamp)", midRamp in 300..500)
                assertTrue("Slow/quiet ramp must be 600..1200 ms (was $slowRamp)", slowRamp in 600..1200)
                assertTrue("High-BPM ramp ($fastRamp) must be faster than mid ($midRamp) and slow ($slowRamp)", fastRamp < midRamp && midRamp < slowRamp)

                // 2. Perceptual Loudness-Matched Fast Shifts & No Preamp Ducking + In-Place Updates Only:
                val currentBands = listOf(2.0f, 2.5f, 1.2f, 1.5f, 1.8f, 2.2f, 2.4f, 1.9f, 1.0f, 1.2f)
                val currentPreamp = -0.6f
                val dippedTargetBands = listOf(1.5f, 2.0f, 0.4f, -1.8f, -2.0f, -1.4f, -1.2f, -1.0f, 0.5f, 0.8f)
                val dippedTargetPreamp = -1.9f // Would drop preamp by 1.3 dB without clamp

                val (matchedBands, matchedPreamp) = iq.matchPerceptualLoudnessAndClampPreamp(
                    currentBands = currentBands,
                    targetBands = dippedTargetBands,
                    currentPreampDb = currentPreamp,
                    targetPreampDb = dippedTargetPreamp,
                    rampMs = 190,
                    dolbySynergyActive = false
                )
                val preampDrop = currentPreamp - matchedPreamp
                assertTrue("Fast shift preamp drop must be <= 0.4 dB (was $preampDrop)", preampDrop <= 0.401f)
                val curPerceived = iq.computePerceptualLoudnessDb(currentBands, currentPreamp)
                val matchedPerceived = iq.computePerceptualLoudnessDb(matchedBands, matchedPreamp)
                assertTrue(
                    "Fast MID_SHIFT perceived loudness delta must stay within ±0.3 dB (was ${kotlin.math.abs(matchedPerceived - curPerceived)})",
                    kotlin.math.abs(matchedPerceived - curPerceived) <= 0.301f
                )

                // Verify HardwareDspController updates in-place without recreating DynamicsProcessing
                val hw = StudioAudioRuntime.hardwareDsp
                hw.attach(0)
                val attachesBefore = hw.dynamicsAttachCount
                val inPlaceBefore = hw.inPlaceUpdateCount
                hw.applyProfile(
                    profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(bands = matchedBands, preampDb = matchedPreamp),
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    bypass = false,
                    clippingGuard = true,
                    audioSessionId = 0
                )
                assertEquals("DynamicsProcessing must NEVER be recreated during mid-shift applyProfile", attachesBefore, hw.dynamicsAttachCount)
                assertTrue("In-place update counter must increment", hw.inPlaceUpdateCount > inPlaceBefore)

                // 3. 4.0s Quiet-Passage Hold (< 4s silence never triggers silence sleep):
                assertTrue(StudioAudioRuntime.evaluateQuietPassageHold(rawAudioActive = true, nowMs = 10_000L))
                assertTrue("Silence at 1.5s must hold active", StudioAudioRuntime.evaluateQuietPassageHold(rawAudioActive = false, nowMs = 11_500L))
                assertTrue("Silence at 3.8s (< 4.0s) must still hold active", StudioAudioRuntime.evaluateQuietPassageHold(rawAudioActive = false, nowMs = 13_800L))
                assertTrue(StudioAudioRuntime.isAudioActive.value)
                assertFalse("Silence >= 4.0s must enter idle sleep", StudioAudioRuntime.evaluateQuietPassageHold(rawAudioActive = false, nowMs = 14_100L))
                assertFalse(StudioAudioRuntime.isAudioActive.value)

                // 4. Dolby Atmos & OEM Spatializer Cooperative Synergy:
                hw.simulatedDolbyAtmosOverride = true
                hw.dolbySynergyAutoEnabled = true
                val (detected, _) = StudioAudioRuntime.refreshDolbyAtmosState(app)
                assertTrue(detected)
                assertTrue(hw.isDolbySynergyActive)

                val synergyRes = iq.synthesizeForTrack(
                    track = MediaTrackInfo("Dolby Atmos EDM Club Banger", "Artist", isPlaying = true),
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    currentProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH),
                    fft7 = floatArrayOf(1.65f, 1.55f, 1.0f, 0.9f, 1.1f, 1.3f, 1.35f),
                    userOverrodeMaster = false,
                    userOverrodeBeta = false,
                    dolbySynergyActive = true
                )
                assertTrue("Synergy mode must cap all 10 EQ bands to ±3.5 dB (got ${synergyRes.bands})", synergyRes.bands.all { it in -3.5f..3.5f })
                assertTrue("Synergy mode must keep 3D spatialWidth <= 1.08x (got ${synergyRes.spatialWidth})", synergyRes.spatialWidth <= 1.08f)
                assertTrue("Synergy mode must keep hall reflections <= 12% (got ${synergyRes.spatialRoomSize})", synergyRes.spatialRoomSize <= 0.12f)
                assertTrue("Synergy mode must keep mono sub-bass anchor <= 140 Hz", synergyRes.subMonoCutoffHz <= 140)

                val fullRangeRes = iq.synthesizeForTrack(
                    track = MediaTrackInfo("Dolby Atmos EDM Club Banger", "Artist", isPlaying = true),
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    currentProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH),
                    fft7 = floatArrayOf(1.65f, 1.55f, 1.0f, 0.9f, 1.1f, 1.3f, 1.35f),
                    userOverrodeMaster = false,
                    userOverrodeBeta = false,
                    dolbySynergyActive = false
                )
                assertTrue("Dolby Synergy must dial back 3D width vs full range", synergyRes.spatialWidth < fullRangeRes.spatialWidth)
                assertTrue("Dolby Synergy must scale back Sub-Bass Exciter (~65%)", synergyRes.subExciterAmt < fullRangeRes.subExciterAmt)
                assertTrue("Dolby Synergy must scale back Multiband Glue (~65%)", synergyRes.multibandGlueAmt < fullRangeRes.multibandGlueAmt)

                hw.simulatedDolbyAtmosOverride = null
                StudioAudioRuntime.refreshDolbyAtmosState(app)
            }
        } finally {
            StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
            dir.deleteRecursively()
        }
    }

    @Test
    fun smartAuto_unsticksFromVocalClarity_andSwitchesLiveOnUnknownSongTitle() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "studio_smart_auto_unstick_test_${System.nanoTime()}")
        try {
            val vm = StudioEqViewModel(app)
            val iq = StudioAudioRuntime.getSongIqEngine(app)
            val hw = StudioAudioRuntime.hardwareDsp

            // 1. Unknown/regional YouTube title with "(OFFICIAL LYRIC VIDEO)" boilerplate:
            // Must NOT falsely trigger "lyric" keyword bonus onto Master: Vocal Clarity.
            val ytTrack = MediaTrackInfo(
                title = "Riha - Dynaxty | Prod by Momin (OFFICIAL LYRIC VIDEO)",
                artist = "DYNAXTYOFFICIAL",
                isPlaying = true
            )
            StudioAudioRuntime.updateTrack(ytTrack)

            // Default live envelope (balanced pop/beat) -> Smart Auto should pick a balanced or punch preset, NOT Vocal Clarity
            vm.applySmartAuto()
            val initialPreset = vm.uiState.value.activeMatchedPresetTitle
            assertNotNull(initialPreset)
            assertNotEquals(
                "YouTube title with 'OFFICIAL LYRIC VIDEO' must not force Master: Vocal Clarity by default",
                "Master: Vocal Clarity",
                initialPreset
            )

            // 2. Simulate pure solo vocal intro (low sub-bass, high 1-3kHz vocal ratio, low flux):
            // Here Vocal Clarity or Crystal Speech is genuinely appropriate.
            val pureVocalFft = floatArrayOf(0.42f, 0.48f, 0.92f, 1.45f, 1.38f, 1.02f, 0.78f)
            val vocalIntroRes = iq.synthesizeForTrack(
                track = ytTrack,
                effectiveTarget = AudioTarget.PHONE_SPEAKER,
                currentProfile = vm.uiState.value.profile,
                fft7 = pureVocalFft,
                userOverrodeMaster = false,
                userOverrodeBeta = false,
                userOverrodePresets = false
            )
            assertTrue(
                "Pure solo vocal intro should select Vocal Clarity or Crystal Speech (got ${vocalIntroRes.matchedPresetTitle})",
                vocalIntroRes.matchedPresetTitle in setOf("Master: Vocal Clarity", "Crystal Speech")
            )

            // 3. Simulate the user manually tapping "Master: Vocal Clarity" (putting Presets into Manual Lock),
            // while the song drops a heavy bass beat, and then tapping "Unlock for AI":
            val vocalPreset = IndustryPresetCatalog.builtInPresets.first { it.title == "Master: Vocal Clarity" }
            vm.applyPreset(vocalPreset)
            assertTrue(vm.uiState.value.userOverrodePresets)
            assertFalse(vm.uiState.value.smartAutoActive)
            assertEquals("Master: Vocal Clarity", vm.uiState.value.activeMatchedPresetTitle)

            // Feed live beat-drop FFT frames (strong 31-125 Hz sub-bass + beat flux)
            val bassDropFft = floatArrayOf(1.75f, 1.62f, 0.96f, 0.92f, 0.98f, 1.24f, 1.26f)
            StudioAudioRuntime.onLiveSpectrumFrame?.invoke(bassDropFft)

            val updatesBeforeUnlock = hw.inPlaceUpdateCount
            // Tapping "Unlock for AI" must immediately re-enable Smart Auto, re-score against live FFT,
            // switch away from Master: Vocal Clarity to a bass/punch preset, and push to HardwareDspController!
            vm.unlockPresetsOverride()

            val stateAfterUnlock = vm.uiState.value
            assertFalse("userOverrodePresets must be cleared", stateAfterUnlock.userOverrodePresets)
            assertTrue("Smart Auto must immediately re-activate on Unlock for AI", stateAfterUnlock.smartAutoActive)
            assertNotEquals(
                "Unlock for AI during bass drop must immediately unstick from Master: Vocal Clarity",
                "Master: Vocal Clarity",
                stateAfterUnlock.activeMatchedPresetTitle
            )
            val expectedBassPresets = setOf(
                "Master: Club Punch",
                "Psychoacoustic Bass",
                "1M Stereo: Club Sub-Coherent",
                "Boult BassBox Q60"
            )
            assertTrue(
                "Live bass drop should switch Smart Auto to a bass/punch preset (got ${stateAfterUnlock.activeMatchedPresetTitle})",
                stateAfterUnlock.activeMatchedPresetTitle in expectedBassPresets
            )
            assertEquals(MasterDspMode.CLUB_PUNCH, stateAfterUnlock.profile.masterDsp)
            assertTrue(
                "Sub-bass bands (31Hz/62Hz) must be boosted for bass drop (got ${stateAfterUnlock.profile.bands.take(2)})",
                stateAfterUnlock.profile.bands[0] > 1.5f && stateAfterUnlock.profile.bands[1] > 1.2f
            )
            assertTrue(
                "Unlock for AI must immediately push updated EQ & dynamics to HardwareDspController",
                hw.inPlaceUpdateCount > updatesBeforeUnlock
            )

            // 4. Verify live mid-song stream transition from soft vocal passage -> heavy beat drop
            // automatically switches activeMatchedPresetTitle without requiring user interaction:
            for (i in 0..3) {
                iq.onAudioSpectrumFrame(
                    fft7 = pureVocalFft,
                    nowMs = 10_000L + i * 900L,
                    sensitivity = MidShiftSensitivity.FAST,
                    currentProfile = vm.uiState.value.profile,
                    effectiveTarget = AudioTarget.PHONE_SPEAKER,
                    track = ytTrack,
                    userOverrodeMaster = false,
                    userOverrodeBeta = false
                )
            }
            var liveShiftRes: SongIqEngine.AdaptationResult? = null
            for (i in 0..4) {
                val r = iq.onAudioSpectrumFrame(
                    fft7 = bassDropFft,
                    nowMs = 15_000L + i * 700L,
                    sensitivity = MidShiftSensitivity.FAST,
                    currentProfile = vm.uiState.value.profile,
                    effectiveTarget = AudioTarget.PHONE_SPEAKER,
                    track = ytTrack,
                    userOverrodeMaster = false,
                    userOverrodeBeta = false
                )
                if (r != null) liveShiftRes = r
            }
            assertNotNull("Mid-song transition from soft vocal to heavy bass drop must trigger live adaptation", liveShiftRes)
            assertTrue(
                "Live mid-song bass drop must switch matchedPresetTitle to a bass/punch preset (got ${liveShiftRes!!.matchedPresetTitle})",
                liveShiftRes.matchedPresetTitle in expectedBassPresets
            )
            assertEquals(MasterDspMode.CLUB_PUNCH, liveShiftRes.masterDsp)
        } finally {
            StudioAudioRuntime.updateTrack(MediaTrackInfo())
            StudioAudioRuntime.updateAudioActive(false)
            dir.deleteRecursively()
        }
    }

    @Test
    fun realTimeOutputDeviceDetection_andAutoApplyBestDspPerConnectedDevice() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "studio_realtime_device_route_${System.nanoTime()}")
        try {
            StudioAudioRuntime.bluetoothConnectGrantedOverride = true
            val vm = StudioEqViewModel(app)
            val hw = StudioAudioRuntime.hardwareDsp

            assertEquals(AudioTarget.AUTO, vm.uiState.value.activeTarget)
            assertEquals(MidShiftSensitivity.AUTO_BEAT, vm.uiState.value.midShiftSensitivity)

            // 0. Verify exact 4-tier priority order when multiple output devices are present:
            // USB-C / USB DAC > Wired Headphones > Bluetooth > Phone Speaker
            val multiWithUsb = StudioAudioRuntime.resolvePrimaryOutputFromDescriptors(
                listOf(
                    StudioAudioRuntime.RawOutputDescriptor(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"),
                    StudioAudioRuntime.RawOutputDescriptor(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony WH-1000XM5"),
                    StudioAudioRuntime.RawOutputDescriptor(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, "Sennheiser HD 600"),
                    StudioAudioRuntime.RawOutputDescriptor(android.media.AudioDeviceInfo.TYPE_USB_HEADSET, "FiiO KA13 USB DAC")
                ),
                app
            )
            assertEquals(AudioTarget.WIRED_USB, multiWithUsb.target)
            assertEquals(com.example.model.ConnectedOutputKind.USB_DAC, multiWithUsb.kind)
            assertEquals("FiiO KA13 USB DAC", multiWithUsb.deviceName)

            val multiWithoutUsb = StudioAudioRuntime.resolvePrimaryOutputFromDescriptors(
                listOf(
                    StudioAudioRuntime.RawOutputDescriptor(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"),
                    StudioAudioRuntime.RawOutputDescriptor(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony WH-1000XM5"),
                    StudioAudioRuntime.RawOutputDescriptor(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, "Sennheiser HD 600")
                ),
                app
            )
            assertEquals(AudioTarget.WIRED_USB, multiWithoutUsb.target)
            assertEquals(com.example.model.ConnectedOutputKind.WIRED_HEADPHONES, multiWithoutUsb.kind)
            assertEquals("Sennheiser HD 600", multiWithoutUsb.deviceName)

            // 1. Switch to BLUETOOTH_A2DP Headphones ("Sony WH-1000XM5"):
            // Should display real device name when BLUETOOTH_CONNECT is granted, switch to Binaural HRTF, wider imaging, and push to HardwareDspController
            val updatesBeforeBtHeadphones = hw.inPlaceUpdateCount
            StudioAudioRuntime.simulateOutputRoute(
                type = android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                productName = "Sony WH-1000XM5",
                context = app
            )
            val btHeadphoneState = vm.uiState.value
            assertEquals(AudioTarget.BLUETOOTH, btHeadphoneState.liveDetectedTarget)
            assertEquals(com.example.model.ConnectedOutputKind.BLUETOOTH_HEADPHONES, btHeadphoneState.liveOutputKind)
            assertEquals("Sony WH-1000XM5", btHeadphoneState.liveDeviceName)
            assertEquals(SpatialRenderMode.BINAURAL, btHeadphoneState.profile.spatialMode)
            assertTrue("BT Headphones should engage wider stereo imaging (>= 1.16x)", btHeadphoneState.profile.spatialWidth >= 1.16f)
            assertFalse("BT Headphones should not force PhoneSpeakerManifold5M active", btHeadphoneState.phoneManifold5MActive)
            assertTrue("Switching to BT Headphones must push profile to HardwareDspController in-place", hw.inPlaceUpdateCount > updatesBeforeBtHeadphones)

            // 2. Switch to Bluetooth Speaker ("Boult BassBox Q60"):
            // Should distinguish BT Speaker from BT Headphones, engage Speaker XTC Wide, 50-65% Sub-Bass Exciter, tight transient punch, and -0.5 dBTP limiter
            val updatesBeforeBtSpeaker = hw.inPlaceUpdateCount
            StudioAudioRuntime.simulateOutputRoute(
                type = android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                productName = "Boult BassBox Q60",
                context = app
            )
            val btSpeakerState = vm.uiState.value
            assertEquals(AudioTarget.BLUETOOTH, btSpeakerState.liveDetectedTarget)
            assertEquals(com.example.model.ConnectedOutputKind.BLUETOOTH_SPEAKER, btSpeakerState.liveOutputKind)
            assertEquals("Boult BassBox Q60", btSpeakerState.liveDeviceName)
            assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, btSpeakerState.profile.spatialMode)
            assertTrue(
                "BT Speaker must set Sub-Bass Exciter between 50% and 65% (got ${btSpeakerState.profile.subExciterAmount})",
                btSpeakerState.profile.subExciterAmount in 0.50f..0.65f
            )
            assertTrue("BT Speaker must enable True-Peak Limiter", btSpeakerState.profile.truePeakLimiterEnabled)
            assertEquals(-0.5f, btSpeakerState.profile.limiterCeilingDb, 0.05f)
            assertTrue("Switching to BT Speaker must push profile to HardwareDspController in-place", hw.inPlaceUpdateCount > updatesBeforeBtSpeaker)

            // Verify graceful BLUETOOTH_CONNECT denied fallback to "Bluetooth Audio" without crashing
            StudioAudioRuntime.bluetoothConnectGrantedOverride = false
            val btDenied = StudioAudioRuntime.resolvePrimaryOutputFromDescriptors(
                listOf(StudioAudioRuntime.RawOutputDescriptor(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony WH-1000XM5")),
                app
            )
            assertEquals("Bluetooth Audio", btDenied.deviceName)
            StudioAudioRuntime.bluetoothConnectGrantedOverride = true

            // 3. Switch to Wired Headphones ("Audio-Technica ATH-M50x"):
            // Should switch to WIRED_USB + WIRED_HEADPHONES + Binaural HRTF
            val updatesBeforeWired = hw.inPlaceUpdateCount
            StudioAudioRuntime.simulateOutputRoute(
                type = android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                productName = "Audio-Technica ATH-M50x",
                context = app
            )
            val wiredState = vm.uiState.value
            assertEquals(AudioTarget.WIRED_USB, wiredState.liveDetectedTarget)
            assertEquals(com.example.model.ConnectedOutputKind.WIRED_HEADPHONES, wiredState.liveOutputKind)
            assertEquals("Audio-Technica ATH-M50x", wiredState.liveDeviceName)
            assertEquals(SpatialRenderMode.BINAURAL, wiredState.profile.spatialMode)
            assertTrue("Switching to Wired Headphones must push profile to HardwareDspController in-place", hw.inPlaceUpdateCount > updatesBeforeWired)

            // 4. Switch to USB-C DAC ("FiiO KA13 USB DAC"):
            // Should use Binaural HRTF with minimal artificial room reflections (<= 0.16f)
            val updatesBeforeUsb = hw.inPlaceUpdateCount
            StudioAudioRuntime.simulateOutputRoute(
                type = android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
                productName = "FiiO KA13 USB DAC",
                context = app
            )
            val usbState = vm.uiState.value
            assertEquals(AudioTarget.WIRED_USB, usbState.liveDetectedTarget)
            assertEquals(com.example.model.ConnectedOutputKind.USB_DAC, usbState.liveOutputKind)
            assertEquals("FiiO KA13 USB DAC", usbState.liveDeviceName)
            assertEquals(SpatialRenderMode.BINAURAL, usbState.profile.spatialMode)
            assertTrue(
                "USB DAC must keep artificial room reflections minimal <= 16% (got ${usbState.profile.spatialRoomSize})",
                usbState.profile.spatialRoomSize <= 0.16f
            )
            assertTrue("Switching to USB DAC must push profile to HardwareDspController in-place", hw.inPlaceUpdateCount > updatesBeforeUsb)

            // 5. Switch back to Phone Internal Speaker (BUILTIN_SPEAKER):
            // Should engage PhoneSpeakerManifold5M, Speaker XTC Wide, < 140 Hz mono sub anchor, and Spk Protect
            val updatesBeforePhone = hw.inPlaceUpdateCount
            StudioAudioRuntime.simulateOutputRoute(
                type = android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                productName = "",
                context = app
            )
            val phoneState = vm.uiState.value
            assertEquals(AudioTarget.PHONE_SPEAKER, phoneState.liveDetectedTarget)
            assertEquals(com.example.model.ConnectedOutputKind.PHONE_SPEAKER, phoneState.liveOutputKind)
            assertEquals("Phone Internal Speaker", phoneState.liveDeviceName)
            assertTrue("Phone Internal Speaker must engage PhoneSpeakerManifold5M", phoneState.phoneManifold5MActive)
            assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, phoneState.profile.spatialMode)
            assertTrue("Phone Internal Speaker must enforce <= 140 Hz mono sub anchor", phoneState.profile.subMonoCutoffHz <= 140)
            assertTrue("Phone Internal Speaker must engage Spk Protect headroom", phoneState.profile.speakerProtection)
            assertEquals(MidShiftSensitivity.AUTO_BEAT, phoneState.midShiftSensitivity)
            assertTrue("Switching to Phone Speaker must push profile to HardwareDspController in-place", hw.inPlaceUpdateCount > updatesBeforePhone)
        } finally {
            StudioAudioRuntime.bluetoothConnectGrantedOverride = null
            StudioAudioRuntime.simulateOutputRoute(
                type = android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                productName = "",
                context = app
            )
            StudioAudioRuntime.updateTrack(MediaTrackInfo())
            StudioAudioRuntime.updateAudioActive(false)
            dir.deleteRecursively()
        }
    }
}


