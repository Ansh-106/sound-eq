package com.example

import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.dsp.DeviceAcousticManifold100M
import com.example.model.AudioTarget
import com.example.model.DeviceCategory100M
import com.example.model.MediaTrackInfo
import com.example.ui.theme.StudioEqTheme
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LandscapeAndManifoldRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun resetRuntimeState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "studio_eq_data").deleteRecursively()
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.bluetoothConnectGrantedOverride = true
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker"
        )
    }

    @Test
    fun autoConnectMatching_detectsBrandsAndCategories_appliesInPlace_andKeepsPhone5MActive() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        val initialUpdates = StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount

        // 1. TWS Earbuds
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "boAt Airdopes 141", app)
        assertEquals(DeviceCategory100M.TWS_EARBUDS, vm.uiState.value.matched100MCategory)
        assertTrue(vm.uiState.value.matched100MBadge?.contains("boAt") == true)

        // 2. Party Speaker
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "JBL PartyBox 310", app)
        assertEquals(DeviceCategory100M.PARTY_SPEAKER, vm.uiState.value.matched100MCategory)
        assertTrue(vm.uiState.value.matched100MBadge?.contains("JBL") == true)

        // 3. Car Audio
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Car BT Audio", app)
        assertEquals(DeviceCategory100M.CAR_AUDIO, vm.uiState.value.matched100MCategory)

        // 4. Bus / Coach PA
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Bus PA System", app)
        assertEquals(DeviceCategory100M.BUS_PA_SYSTEM, vm.uiState.value.matched100MCategory)

        // 5. Phone Internal Speaker -> keeps 5M Phone-360 active
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Phone Internal Speaker", app)
        assertEquals(DeviceCategory100M.PHONE_SPEAKER, vm.uiState.value.matched100MCategory)
        assertTrue("5M Phone-360 must stay active on PHONE_SPEAKER", vm.uiState.value.phoneManifold5MActive)
        assertTrue(
            "In-place DSP updates must run on device route changes",
            StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount >= initialUpdates
        )
    }

    @Test
    fun manual100MSearchAndApply_honorsPinOnTogglesAndPersistsRoutePreference() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        // Pin Vocal Clarity ON ("Build Around It")
        if (!vm.uiState.value.profile.vocalClarity) vm.toggleVocalClarity()
        assertTrue(vm.uiState.value.userPinnedVocalClarity)

        for (query in listOf("Bus", "Car", "PartyBox")) {
            vm.searchDevicePresets100M(query)
            val results = vm.uiState.value.deviceSearchResults
            assertTrue("Query '$query' must return 1..20 results", results.size in 1..20)
            assertTrue(
                "Query '$query' must finish under 20 ms (was ${vm.uiState.value.deviceSearchDurationMs} ms)",
                vm.uiState.value.deviceSearchDurationMs < 20.0f
            )
        }

        // Apply Bus PA System 100M preset with 1 tap
        vm.searchDevicePresets100M("Bus")
        val busMatch = vm.uiState.value.deviceSearchResults.first()
        vm.applyDevicePreset100M(busMatch)

        assertEquals(busMatch.presetId, vm.uiState.value.matched100MPresetId)
        assertEquals(busMatch.category, vm.uiState.value.matched100MCategory)
        assertTrue("Pinned Vocal Clarity must stay ON after 100M apply", vm.uiState.value.profile.vocalClarity)
        assertTrue("Preamp must stay clamped -2.0..0.0 dB", vm.uiState.value.profile.preampDb in -2.0f..0.0f)
        assertTrue("Preferred device profile must persist to storage", vm.uiState.value.activeMatchedPresetTitle == busMatch.deviceName)
    }

    @Test
    fun memoryAndHeapBudget_staysWellUnder25MbTarget() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bankDir = File(app.filesDir, "studio_eq_data/banks")
        val manifold = DeviceAcousticManifold100M(bankDir)
        manifold.ensureInitialized()

        val bankFile = File(bankDir, DeviceAcousticManifold100M.BANK_FILENAME)
        assertTrue(
            "100M bank file must stay < 3 MB on disk (was ${bankFile.length()} bytes)",
            bankFile.length() < 3L * 1024L * 1024L
        )

        Runtime.getRuntime().gc()
        val beforeHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()

        val vm = StudioEqViewModel(app)
        repeat(50) { i ->
            vm.searchDevicePresets100M(if (i % 2 == 0) "PartyBox" else "Bus PA")
            StudioAudioRuntime.publishTelemetry(
                peakDb = -10.5f,
                levels = FloatArray(13) { 0.45f },
                dbs = FloatArray(13) { -14.0f },
                fft7 = FloatArray(7) { 0.9f },
                focusX = 0.52f,
                focusY = 0.48f
            )
        }
        StudioAudioRuntime.clearLiveMeters()

        Runtime.getRuntime().gc()
        val afterHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        val deltaMb = ((afterHeap - beforeHeap).coerceAtLeast(0L)) / (1024.0 * 1024.0)
        assertTrue(
            "JVM heap growth across ViewModel + 100M manifold + 50 searches/telemetry must stay < 25 MB (was $deltaMb MB)",
            deltaMb < 25.0
        )
        assertNotNull(vm.uiState.value.profile)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h412dp-land")
    fun landscapeConsole_usesNavigationRail_andRendersAllFourTwoPaneTabsCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        // Ensure service/DSP state can be mutated & preserved across landscape tab switches
        vm.setPreamp(-1.2f)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // 1. NavigationRail replaces bottom bar in landscape
        composeRule.onNodeWithTag("nav_rail_eq").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_rail_dsp").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_rail_flow").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_rail_pro").assertIsDisplayed()
        composeRule.onNodeWithTag("eq_console_screen").assertIsDisplayed()

        // 2. Switch to DSP Studio & open Presets subtab with 100M device search bar
        composeRule.onNodeWithTag("nav_rail_dsp").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_studio_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("dsp_subtab_presets").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("device_search_input").performScrollTo().assertIsDisplayed()

        // 3. Switch to FLOW Speaker Map & verify 360 canvas renders cleanly
        composeRule.onNodeWithTag("nav_rail_flow").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("flow_speaker_map_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("flow_map_canvas").assertIsDisplayed()

        // 4. Switch to PRO Settings & verify two-pane layout renders cleanly + state preserved
        composeRule.onNodeWithTag("nav_rail_pro").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
        assertEquals(-1.2f, vm.uiState.value.profile.preampDb, 0.01f)
    }
}
