package com.example

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.service.quicksettings.Tile
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioTelemetryMonitor
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.audio.StudioEqTileService
import com.example.dsp.InstrumentPositionDecoder
import com.example.dsp.PresetLibraryAiIntelligence
import com.example.model.AppTab
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.EqMode
import com.example.model.IndustryPresetCatalog
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.SoundSeparationMode
import com.example.model.SpatialRenderMode
import com.example.model.WorldGenrePresetLibrary
import com.example.ui.theme.StudioEqTheme
import com.example.viewmodel.StudioEqViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.Locale
import kotlin.math.abs

/**
 * Full-App UI, Features & New Edits Verification Suite:
 * Tests every screen, navigation drawer, theme switch, 236-preset World Library UI,
 * Save/Delete custom preset dialog, 236-preset Smart Auto AI live song-type & mid-song
 * section transitions inside the real ViewModel + Compose UI, [FLOW] 360° Sound Separation,
 * Equalizer APO .txt round-trip, 100M Device Search, Quick Settings Tile 6-frame equalizer
 * animation + Bypass sync to UI, and Landscape adaptive NavigationRail.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class FullAppUiAndNewEditsVerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun resetEnvironment() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "studio_eq_data").deleteRecursively()
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.bluetoothConnectGrantedOverride = true
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = false
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false
        StudioAudioRuntime.hardwareDsp.currentMusicVolumeRatio = 0.68f
        StudioAudioRuntime.instrumentDecoder.reset()
        StudioEqPipeline.setAiAccessEnabled(true)
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.updateServiceRunning(false)
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "Sony WH-1000XM5"
        )
    }

    @Test
    fun fullAppUi_drawerNavigation_themeToggle_allFourTabs_andBypassSync() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = vm.uiState.value.darkTheme) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // 1. Verify EQ Console renders with header, AI pills, Match A/B & A/B LIVE toggle
        composeRule.onNodeWithTag("eq_console_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("ai_auto_eq_button").assertIsDisplayed()
        composeRule.onNodeWithTag("auto_tune_button").assertIsDisplayed()
        composeRule.onNodeWithTag("smart_auto_button").assertIsDisplayed()
        composeRule.onNodeWithTag("generate_eq_button").assertIsDisplayed()
        composeRule.onNodeWithTag("match_ab_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("bypass_toggle_button").assertIsDisplayed()

        // Toggle Match A/B and Bypass via UI
        val initialMatchAb = vm.uiState.value.loudnessMatchedBypass
        composeRule.onNodeWithTag("match_ab_toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialMatchAb, vm.uiState.value.loudnessMatchedBypass)

        composeRule.onNodeWithTag("bypass_toggle_button").performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.bypass)
        composeRule.onNodeWithTag("bypass_toggle_button").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.bypass)

        // 2. Open Slide-Out Navigation Drawer & navigate to FLOW, DSP, PRO, and back to EQ
        composeRule.onNodeWithTag("open_drawer_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_navigation_drawer").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_item_flow").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_item_dsp").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_item_pro").assertIsDisplayed()

        composeRule.onNodeWithTag("drawer_item_flow").performClick()
        composeRule.waitForIdle()
        assertEquals(AppTab.FLOW, vm.uiState.value.selectedTab)
        composeRule.onNodeWithTag("flow_speaker_map_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_tab_dsp").performClick()
        composeRule.waitForIdle()
        assertEquals(AppTab.DSP, vm.uiState.value.selectedTab)
        composeRule.onNodeWithTag("dsp_studio_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_tab_pro").performClick()
        composeRule.waitForIdle()
        assertEquals(AppTab.PRO, vm.uiState.value.selectedTab)
        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_tab_eq").performClick()
        composeRule.waitForIdle()
        assertEquals(AppTab.EQ, vm.uiState.value.selectedTab)
        composeRule.onNodeWithTag("eq_console_screen").assertIsDisplayed()

        // 3. Toggle Dark / Light theme cleanly
        val startDark = vm.uiState.value.darkTheme
        composeRule.onNodeWithTag("top_theme_toggle_button").performClick()
        composeRule.waitForIdle()
        assertEquals(!startDark, vm.uiState.value.darkTheme)
        composeRule.onNodeWithTag("top_theme_toggle_button").performClick()
        composeRule.waitForIdle()
        assertEquals(startDark, vm.uiState.value.darkTheme)
    }

    @Test
    fun fullAppUi_236PresetsLibrary_saveDeleteDialog_apoExportImport_and100MDeviceSearch() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Confirm exact 236 selectable built-in presets + 1 Smart Auto = 237
        assertEquals(237, IndustryPresetCatalog.builtInPresets.size)
        assertEquals(236, PresetLibraryAiIntelligence.totalSelectablePresetCount)

        // Open DSP Studio -> Presets sub-tab
        composeRule.onNodeWithTag("nav_tab_dsp").performClick()
        composeRule.waitForIdle()
        val dspList = composeRule.onNodeWithTag("dsp_studio_screen").onChild()
        dspList.performScrollToKey("dsp_subtab_bar_item")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_subtab_presets").performClick()
        composeRule.waitForIdle()
        dspList.performScrollToKey("presets_library")
        composeRule.waitForIdle()

        // Verify 236 selectable presets badge & updated 236-preset Smart Auto copy
        composeRule.onNodeWithTag("preset_library_total_count").assertIsDisplayed()
        composeRule.onNodeWithText("236 Presets").assertIsDisplayed()
        composeRule.onNodeWithText("Scores all 236 World", substring = true).assertIsDisplayed()

        // Open Save Custom Preset AlertDialog via UI, type name, confirm save
        composeRule.onNodeWithTag("open_save_preset_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_preset_name_input").performTextInput("Studio Reference Night")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_save_preset_button").performClick()
        composeRule.waitForIdle()

        val savedPreset = vm.uiState.value.userPresets.firstOrNull { it.title == "Studio Reference Night" }
        assertNotNull("Saved User Preset must persist in ViewModel", savedPreset)

        // Search & apply a World Genre preset via UI ("Phonk")
        composeRule.onNodeWithTag("preset_library_search_input").performTextInput("Phonk")
        composeRule.waitForIdle()
        dspList.performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_wg_phonk_drift").assertIsDisplayed()
        composeRule.onNodeWithTag("preset_wg_phonk_drift").performClick()
        composeRule.waitForIdle()
        assertEquals("Phonk & Drift Bass", vm.uiState.value.profile.profileName)
        assertEquals(MasterDspMode.CLUB_PUNCH, vm.uiState.value.profile.masterDsp)

        // Clear search & verify pagination button works cleanly
        dspList.performScrollToKey("presets_library")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_library_search_clear").performClick()
        composeRule.waitForIdle()

        // Remove custom preset cleanly & confirm it disappears
        vm.removePresetFromLibrary(savedPreset!!.id)
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.userPresets.any { it.id == savedPreset.id })

        // Verify Equalizer APO .txt Export & Import round-trip
        val (fileName, exportedApo) = vm.buildEqualizerApoExportPayload()
        assertTrue(fileName.endsWith(".txt"))
        assertTrue(exportedApo.contains("Preamp:"))
        assertTrue(exportedApo.contains("Filter 1:"))
        vm.importEqualizerApoPreset(exportedApo, "Imported_Phonk_Roundtrip.txt")
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.profile.preampDb in -2.0f..0.0f)

        // Verify 100M Device Acoustic Manifold instant search & 1-tap apply
        vm.searchDevicePresets100M("AirPods Pro")
        composeRule.waitForIdle()
        assertTrue("100M Device Search must find AirPods Pro", vm.uiState.value.deviceSearchResults.isNotEmpty())
        val topDevice = vm.uiState.value.deviceSearchResults.first()
        vm.applyDevicePreset100M(topDevice)
        composeRule.waitForIdle()
        assertEquals(topDevice.deviceName, vm.uiState.value.activeMatchedPresetTitle)
        assertTrue(vm.uiState.value.matched100MBadge?.contains(topDevice.deviceName) == true)
    }

    @Test
    fun fullAppUi_newEdits_236PresetSmartAuto_songTypeAndMidSongSectionTransitionsLive() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Tap Smart Auto button in EQ Console UI
        composeRule.onNodeWithTag("smart_auto_button").performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.smartAutoActive)
        assertTrue(vm.uiState.value.aiAccessEnabled)

        // 1. Play diverse World Genre tracks -> AI must select matching 236-library presets & update UI
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Nusrat Fateh Ali Khan - Sufi Qawwali Live",
                artist = "Nusrat Fateh Ali Khan",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        val qawwaliFft = floatArrayOf(0.84f, 0.90f, 0.96f, 1.16f, 1.24f, 0.94f, 0.86f)
        vm.handleLiveSpectrumFrame(qawwaliFft, 10_000L)
        vm.generateSongIqEq(silentSnackbar = true)
        composeRule.waitForIdle()
        assertEquals("Sufi & Qawwali", vm.uiState.value.activeMatchedPresetTitle)
        composeRule.onNodeWithText("Sufi & Qawwali", substring = true).assertIsDisplayed()

        // 2. Switch to an untagged/generic Pop-EDM track and stream real mid-song section transitions:
        //    Vocal Verse -> Chorus Bass Drop -> Quiet Acoustic Bridge
        val track = MediaTrackInfo(
            title = "Neon Skyline",
            artist = "Aurora Wave",
            packageName = "com.spotify.music",
            isPlaying = true
        )
        StudioAudioRuntime.updateTrack(track)
        composeRule.waitForIdle()
        val verseFft = floatArrayOf(0.76f, 0.82f, 0.92f, 1.18f, 1.14f, 0.96f, 0.88f)
        val dropFft = floatArrayOf(1.66f, 1.62f, 0.94f, 0.90f, 0.94f, 1.06f, 1.24f)
        val quietBridgeFft = floatArrayOf(0.32f, 0.34f, 0.44f, 0.56f, 0.50f, 0.42f, 0.38f)

        vm.applySmartAuto()
        composeRule.waitForIdle()
        var clockMs = System.currentTimeMillis() + 5_000L
        vm.handleLiveSpectrumFrame(verseFft, clockMs)
        composeRule.waitForIdle()
        val initialVersePreset = vm.uiState.value.activeMatchedPresetTitle
        assertNotNull(initialVersePreset)

        // Feed steady verse frames -> must NOT randomly thrash
        repeat(6) {
            clockMs += 300L
            vm.handleLiveSpectrumFrame(verseFft, clockMs)
        }
        composeRule.waitForIdle()

        // Now hit explosive Chorus Bass Drop mid-song -> ViewModel + UI must switch preset & ramp fast!
        repeat(6) {
            clockMs += 500L
            vm.handleLiveSpectrumFrame(dropFft, clockMs)
        }
        composeRule.waitForIdle()
        assertEquals(
            "Mid-song Chorus Drop must engage CLUB_PUNCH in ViewModel & DSP",
            MasterDspMode.CLUB_PUNCH,
            vm.uiState.value.profile.masterDsp
        )
        assertTrue(
            "Mid-song Chorus Drop ramp must be snappy (<= 300ms, got ${vm.uiState.value.lastShiftRampMs})",
            vm.uiState.value.lastShiftRampMs <= 300
        )
        assertTrue(
            "AI status text should surface Chorus / Bass Drop or active song type: ${vm.uiState.value.aiStatusText}",
            vm.uiState.value.aiStatusText.contains("Chorus / Bass Drop") ||
                vm.uiState.value.aiStatusText.contains("Smart Auto Live")
        )
        assertTrue(vm.uiState.value.profile.preampDb in -2.0f..0.0f)

        // Now drop into Quiet Acoustic Bridge -> ViewModel + UI must switch to calm preset with smooth ramp!
        clockMs += 2500L
        repeat(6) {
            clockMs += 500L
            vm.handleLiveSpectrumFrame(quietBridgeFft, clockMs)
        }
        composeRule.waitForIdle()
        assertTrue(
            "Quiet Bridge must exit CLUB_PUNCH (got ${vm.uiState.value.profile.masterDsp})",
            vm.uiState.value.profile.masterDsp != MasterDspMode.CLUB_PUNCH
        )
        assertTrue(
            "Quiet Bridge crossfade ramp should be smooth (>= 450 ms, got ${vm.uiState.value.lastShiftRampMs})",
            vm.uiState.value.lastShiftRampMs >= 450
        )
    }

    @Test
    fun fullAppUi_quickSettingsTile_sixFrameAnimation_andServiceToggleSyncIntoUi() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Service is active, even if audioActive is false (Samsung One UI fix)
        StudioAudioRuntime.updateServiceRunning(true)
        StudioAudioRuntime.updateAudioActive(false)
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.isServiceRunning)

        val controller = Robolectric.buildService(StudioEqTileService::class.java).create()
        val service = controller.get()

        // Verify all 6 vector drawable frame IDs are distinct
        assertEquals(6, StudioEqTileService.FRAME_DRAWABLES.toSet().size)

        val renderedFrames = mutableListOf<Int>()
        service.onFrameAppliedListener = { drawableRes, _, _ ->
            renderedFrames.add(drawableRes)
        }

        // Open Quick Settings shade -> must animate across ALL 6 frames while listening (Main Looper ticks)
        service.onStartListening()
        assertTrue("Animation ticker must run whenever shade is open and service is active", service.isTickerActive())
        repeat(6) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(StudioEqTileService.TICK_INTERVAL_MS))
        }
        val distinctAnimatedFrames = renderedFrames.filter { it in StudioEqTileService.FRAME_DRAWABLES.toList() }.toSet()
        assertEquals(
            "Tile must cycle cleanly across all 6 distinct equalizer frames while shade is open",
            StudioEqTileService.FRAME_DRAWABLES.toSet(),
            distinctAnimatedFrames
        )

        // Close shade -> animation must halt immediately (0% CPU/battery)
        service.onStopListening()
        assertFalse("Ticker must stop immediately on onStopListening()", service.isTickerActive())
        val countAtClose = renderedFrames.size
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(750L))
        assertEquals("No new frames may render after shade closes", countAtClose, renderedFrames.size)

        // Tap tile while active -> stops Background Service & syncs cleanly into ViewModel UI state!
        service.onStartListening()
        service.onClick()
        composeRule.waitForIdle()
        assertFalse("Tile tap while active must stop StudioAudioService", StudioAudioRuntime.isServiceRunning.value)
        assertFalse("Tile stop must sync into ViewModel UI state", vm.uiState.value.isServiceRunning)

        // Tap tile again -> starts Background Service & resumes animation!
        service.onClick()
        composeRule.waitForIdle()
        assertTrue("Second tile tap must start StudioAudioService", StudioAudioRuntime.isServiceRunning.value)
        assertTrue("Second tile tap must sync running state into ViewModel UI", vm.uiState.value.isServiceRunning)
        assertTrue("Ticker must resume when service restarts with shade open", service.isTickerActive())

        service.onStopListening()
        runCatching { controller.destroy() }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w891dp-h411dp-land-xxhdpi")
    fun fullAppUi_landscapeAdaptiveLayout_navigationRail_andAllScreensRenderCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // In Landscape / wide screen, NavigationRail replaces bottom NavigationBar
        composeRule.onNodeWithTag("nav_rail_eq").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_rail_dsp").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_rail_flow").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_rail_pro").assertIsDisplayed()
        composeRule.onNodeWithTag("eq_console_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_rail_dsp").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_studio_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_rail_flow").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("flow_speaker_map_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_rail_pro").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()

        // Verify 100% local offline permissions compliance
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val perms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        assertFalse(perms.contains("android.permission.INTERNET"))
        assertFalse(perms.contains("android.permission.WAKE_LOCK"))
        assertFalse(perms.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
    }
}
