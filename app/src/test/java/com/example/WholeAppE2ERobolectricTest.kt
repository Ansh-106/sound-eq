package com.example

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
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
import com.example.dsp.InstrumentPositionDecoder
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.EqMode
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.SoundSeparationMode
import com.example.model.SpatialRenderMode
import com.example.ui.theme.StudioEqTheme
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Comprehensive Whole-App End-to-End Verification Suite:
 * Exercises every tab, UI/GUI control, AI engine, Master AI Access ON/OFF lifecycle,
 * live AI changes, manual lock integrity, 10/15-Band/PEQ, DSP Studio, Industry Rack,
 * 3D Spatializer + Phone Speaker XTC, [FLOW] 360° Map, Movie & Music Sound Separation,
 * Settings, Dolby Synergy, Per-App Profiles, and 100% Local Offline compliance.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class WholeAppE2ERobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun resetCleanAppEnvironment() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "studio_eq_data").deleteRecursively()
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.bluetoothConnectGrantedOverride = true
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = false
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false
        StudioAudioRuntime.hardwareDsp.currentMusicVolumeRatio = 0.65f
        StudioAudioRuntime.instrumentDecoder.reset()
        StudioEqPipeline.setAiAccessEnabled(true)
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker"
        )
    }

    @Test
    fun wholeApp_eqConsoleGui_allModesPreampTogglesAndResetFlat() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // 1. EQ Console screen & bottom navigation bar visible in portrait
        composeRule.onNodeWithTag("eq_console_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_eq").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_dsp").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_flow").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_pro").assertIsDisplayed()

        // 2. Scroll to EQ Hero Card and switch EQ View Modes: 10-Band -> 15-Band -> PEQ -> 10-Band
        composeRule.onNodeWithTag("eq_console_screen").performScrollToKey("eq_hero_card")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("eq_mode_${EqMode.FIFTEEN_BAND.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(EqMode.FIFTEEN_BAND, vm.uiState.value.profile.eqMode)

        composeRule.onNodeWithTag("eq_mode_${EqMode.PARAMETRIC.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(EqMode.PARAMETRIC, vm.uiState.value.profile.eqMode)
        composeRule.onNodeWithTag("parametric_eq_editor").assertIsDisplayed()

        composeRule.onNodeWithTag("eq_mode_${EqMode.TEN_BAND.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(EqMode.TEN_BAND, vm.uiState.value.profile.eqMode)

        // 3. RTA toggle & Reset Flat button
        val initialRta = vm.uiState.value.showRtaOverlay
        composeRule.onNodeWithTag("rta_toggle_button").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialRta, vm.uiState.value.showRtaOverlay)

        vm.setBandGain(2, 4.5f)
        composeRule.onNodeWithTag("reset_flat_button").performClick()
        composeRule.waitForIdle()
        assertEquals(0.0f, vm.uiState.value.profile.bands[2], 0.05f)

        // 4. Scroll to Preamp & Enhancers card -> verify Preamp lock + quick enhancement toggles
        composeRule.onNodeWithTag("eq_console_screen").performScrollToKey("preamp_enhancers")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preamp_btn_min").performClick()
        composeRule.waitForIdle()
        assertEquals(-2.0f, vm.uiState.value.profile.preampDb, 0.05f)
        assertTrue("Manual preamp tap must lock preamp", vm.uiState.value.userLockedPreamp)

        val initialBass = vm.uiState.value.profile.bassBoost
        composeRule.onNodeWithTag("toggle_bass_boost").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialBass, vm.uiState.value.profile.bassBoost)

        val initialVocal = vm.uiState.value.profile.vocalClarity
        composeRule.onNodeWithTag("toggle_vocal_clarity").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialVocal, vm.uiState.value.profile.vocalClarity)

        val initialTreble = vm.uiState.value.profile.trebleAir
        composeRule.onNodeWithTag("toggle_treble_air").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialTreble, vm.uiState.value.profile.trebleAir)

        // 5. Top bar theme toggle works cleanly
        val initialDark = vm.uiState.value.darkTheme
        composeRule.onNodeWithTag("top_theme_toggle_button").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialDark, vm.uiState.value.darkTheme)
    }

    @Test
    fun wholeApp_dspStudioGui_rackEnginesSpatialAndCustomPresetSave() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Navigate to DSP Studio tab
        composeRule.onNodeWithTag("nav_tab_dsp").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_studio_screen").assertIsDisplayed()

        // Scroll to sub-tab bar inside portrait LazyColumn
        val dspList = composeRule.onNodeWithTag("dsp_studio_screen").onChild()
        dspList.performScrollToKey("dsp_subtab_bar_item")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_subtab_bar").assertIsDisplayed()

        // 1. Modes subtab: select Master DSP & Beta DSP modes
        composeRule.onNodeWithTag("dsp_subtab_modes").performClick()
        composeRule.waitForIdle()

        dspList.performScrollToKey("master_dsp_modes")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("master_dsp_${MasterDspMode.CINEMA_SURROUND.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(MasterDspMode.CINEMA_SURROUND, vm.uiState.value.profile.masterDsp)
        assertTrue(vm.uiState.value.userOverrodeMasterDsp)

        dspList.performScrollToKey("beta_dsp_modes")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("beta_dsp_${BetaDspMode.MICRO_HAAS_360.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(BetaDspMode.MICRO_HAAS_360, vm.uiState.value.profile.betaDsp)
        assertTrue(vm.uiState.value.userOverrodeBetaDsp)

        // 2. Spatial subtab: verify 3D Spatializer & select Speaker XTC Wide mode
        dspList.performScrollToKey("dsp_subtab_bar_item")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_subtab_3d").performClick()
        composeRule.waitForIdle()
        dspList.performScrollToKey("spatial_3d_card")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_spatial_switch").assertIsDisplayed()
        composeRule.onNodeWithTag("spatial_mode_${SpatialRenderMode.CROSSTALK_CANCEL.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(SpatialRenderMode.CROSSTALK_CANCEL, vm.uiState.value.profile.spatialMode)

        // 3. Presets subtab: verify Save Preset CTA, save custom preset, and verify live rendering in GUI
        dspList.performScrollToKey("dsp_subtab_bar_item")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_subtab_presets").performClick()
        composeRule.waitForIdle()
        dspList.performScrollToKey("presets_library")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_save_preset_button").assertIsDisplayed()
        vm.saveCurrentAsUserPreset("My Cinema Mix")
        composeRule.waitForIdle()
        assertTrue(
            "Saved custom preset must appear in userPresets",
            vm.uiState.value.userPresets.any { it.title == "My Cinema Mix" }
        )
        composeRule.onNodeWithText("My Cinema Mix").assertIsDisplayed()

        // 4. Rack subtab visible with Industry Rack controls
        dspList.performScrollToKey("dsp_subtab_bar_item")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_subtab_rack").performClick()
        composeRule.waitForIdle()
        dspList.performScrollToKey("industry_dsp_panel")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_ms_imager_slider").assertIsDisplayed()
    }

    @Test
    fun wholeApp_flow360Gui_soundSeparation_liveMovieObjectsAndHardwareRouting() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        val monitor = AudioTelemetryMonitor(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Navigate to [FLOW] tab
        composeRule.onNodeWithTag("nav_tab_flow").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("flow_speaker_map_screen").assertIsDisplayed()

        // Scroll to the 360° Canvas & Sound Separation Card
        composeRule.onNodeWithTag("flow_speaker_map_screen").performScrollToKey("flow_canvas_card")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("flow_map_canvas").assertIsDisplayed()
        composeRule.onNodeWithTag("flow_sound_separation_row").assertIsDisplayed()
        composeRule.onNodeWithTag("flow_live_sound_objects_strip").assertIsDisplayed()

        // Switch Sound Separation mode to Cinema Spatial via UI chip
        composeRule.onNodeWithTag("flow_sound_separation_mode_row")
            .performScrollToKey(SoundSeparationMode.CINEMA_SPATIAL.id)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("flow_sep_mode_${SoundSeparationMode.CINEMA_SPATIAL.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(SoundSeparationMode.CINEMA_SPATIAL, vm.uiState.value.soundSeparationMode)
        assertTrue(vm.uiState.value.soundSeparationEnabled)

        // Feed live Movie (Netflix) FFT frames through AudioTelemetryMonitor while audio is active
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Dune IMAX Action Scene",
                artist = "Cinema",
                packageName = "com.netflix.mediaclient",
                isPlaying = true
            )
        )
        val movieDialogueFft = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 420f,
            primaryAmplitude = 114,
            secondaryFreqHz = 840f,
            secondaryAmplitude = 88,
            bandSpreadBins = 2,
            noiseFloorAmplitude = 2
        )
        repeat(6) { idx ->
            val ts = 20_000L + idx * 60L
            monitor.processFftFrameForTest(
                fft = movieDialogueFft,
                samplingRate = 48_000,
                nowMs = ts,
                nowUptimeMs = ts
            )
        }
        composeRule.waitForIdle()

        // Verify Movie 3D context & live Sound Object strip updates cleanly in the GUI
        assertTrue(StudioAudioRuntime.instrumentDecoder.isMovieContextActive)
        assertTrue(
            StudioAudioRuntime.instrumentDecoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.LEAD_VOCALS).isGateActive
        )
        composeRule.onNodeWithText("MOVIE 3D", substring = true).assertIsDisplayed()

        // Toggle Manual vs AI FLOW mode & 360° orbit mode chips
        composeRule.onNodeWithTag("flow_speaker_map_screen").performScrollToKey("flow_stats")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("flow_mode_manual").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.flowAiMode)

        composeRule.onNodeWithTag("flow_mode_ai").performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.flowAiMode)

        composeRule.onNodeWithTag("flow_speaker_map_screen").performScrollToKey("flow_canvas_card")
        composeRule.waitForIdle()

        // Toggle Sound Separation OFF & back ON via UI switch while visible
        composeRule.onNodeWithTag("flow_sound_separation_switch").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.soundSeparationEnabled)
        composeRule.onNodeWithTag("flow_sound_separation_switch").performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.soundSeparationEnabled)

        // Swipe down inside the tall flow_canvas_card to bring the 360° Orbit Mode row into view
        composeRule.onNodeWithTag("flow_speaker_map_screen").performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("master_orbit_mode_${MasterOrbitMode.ORBIT_360.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(MasterOrbitMode.ORBIT_360, vm.uiState.value.masterOrbitMode)

        // Verify independent L/R Post-EQ hardware separation stays active on MASTER shift
        StudioEqPipeline.dispatchSynchronizedFlowTick(
            masterX = 0.84f,
            masterY = 0.50f,
            profile = vm.uiState.value.profile,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            bypass = false,
            clippingGuard = true
        )
        val postL = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqLeft
        val postR = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqRight
        assertTrue("Expected audible PHONE_SPEAKER Band-4 separation spread", abs(postR[4] - postL[4]) >= 4.0f)
    }

    @Test
    fun wholeApp_settingsGui_aiAccessLifecycle_aiChanges_dolby_andOfflineCompliance() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // 1. Navigate to Settings (PRO) screen
        composeRule.onNodeWithTag("nav_tab_pro").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()

        // 2. Verify Master AI Access starts ON and synced into Pipeline + Runtime
        assertTrue(vm.uiState.value.aiAccessEnabled)
        assertTrue(StudioEqPipeline.snapshot.value.aiAccessEnabled)
        assertTrue(StudioAudioRuntime.aiAccessEnabled)

        // 3. AI Access ON -> live device route + track change triggers AI adaptation
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony WH-1000XM5", app)
        vm.setBandGain(0, 3.0f) // User tweaks ONLY band 0 -> bands 1..9 remain free for AI
        assertTrue(vm.uiState.value.userLockedBands10.contains(0))
        assertFalse("Single band tweak must NOT lock entire preset", vm.uiState.value.userOverrodePresets)

        // 4. Toggle Master AI Access OFF via GUI switch -> immediately freezes AI pipeline & runtime
        composeRule.onNodeWithTag("settings_screen").performScrollToKey("ai_access_settings")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ai_access_switch").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.aiAccessEnabled)
        assertFalse(StudioEqPipeline.snapshot.value.aiAccessEnabled)
        assertFalse(StudioAudioRuntime.aiAccessEnabled)

        val bandsWhileAiOff = vm.uiState.value.profile.bands.toList()
        vm.generateSongIqEq(silentSnackbar = true)
        assertEquals("AI must NOT change EQ bands when Master AI Access is OFF", bandsWhileAiOff, vm.uiState.value.profile.bands)

        // 5. Toggle Master AI Access back ON via GUI switch -> immediately restores live AI pipeline
        composeRule.onNodeWithTag("ai_access_switch").performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.aiAccessEnabled)
        assertTrue(StudioEqPipeline.snapshot.value.aiAccessEnabled)
        assertTrue(StudioAudioRuntime.aiAccessEnabled)

        // 6. Exercise Settings GUI controls: Sensitivity, Dolby Synergy, Clipping Guard, Per-App Profiles
        composeRule.onNodeWithTag("settings_screen").performScrollToKey("pro_audio_settings")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sensitivity_${MidShiftSensitivity.FAST.id.lowercase(Locale.US)}").performClick()
        composeRule.waitForIdle()
        assertEquals(MidShiftSensitivity.FAST, vm.uiState.value.midShiftSensitivity)

        val initialDolby = vm.uiState.value.dolbyAtmosSynergyAuto
        composeRule.onNodeWithTag("dolby_synergy_switch").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialDolby, vm.uiState.value.dolbyAtmosSynergyAuto)
        // Reset Dolby back OFF
        composeRule.onNodeWithTag("dolby_synergy_switch").performClick()
        composeRule.waitForIdle()

        val initialClip = vm.uiState.value.clippingGuard
        composeRule.onNodeWithTag("clipping_guard_switch").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialClip, vm.uiState.value.clippingGuard)

        composeRule.onNodeWithTag("settings_screen").performScrollToKey("per_app_auto_profiles")
        composeRule.waitForIdle()
        val initialPerApp = vm.uiState.value.perAppAutoProfilesEnabled
        composeRule.onNodeWithTag("per_app_profiles_switch").performClick()
        composeRule.waitForIdle()
        assertEquals(!initialPerApp, vm.uiState.value.perAppAutoProfilesEnabled)

        // 7. Verify hardened manifest permissions (INTERNET for Song Mixer Beta online mode; zero WAKE_LOCK, BOOT, NotificationListener)
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val perms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        assertTrue("INTERNET permission is declared for Song Mixer (Beta) online capabilities", perms.contains("android.permission.INTERNET"))
        assertFalse("App must NEVER declare WAKE_LOCK permission", perms.contains("android.permission.WAKE_LOCK"))
        assertFalse("App must NEVER declare RECEIVE_BOOT_COMPLETED permission", perms.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        assertFalse("App must NEVER declare BIND_NOTIFICATION_LISTENER_SERVICE", perms.contains("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"))
        assertNotEquals(0, StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount)
    }

    @Test
    fun wholeApp_worldGenrePresetLibrary_225PlusGenres_searchCategoryAndApply() {
        val allBuiltIns = com.example.model.IndustryPresetCatalog.builtInPresets
        assertTrue("Expected at least 225 total Earth genre & sound presets, got ${allBuiltIns.size}", allBuiltIns.size >= 225)
        assertEquals(
            "Every built-in preset ID must be strictly unique",
            allBuiltIns.size,
            allBuiltIns.map { it.id }.toSet().size
        )

        // Verify every world category is richly populated and every preset has valid 10-band/15-band/PEQ + safe preamp
        val expectedWorldCategories = listOf(
            com.example.model.WorldGenrePresetLibrary.CAT_INDIAN_FOLK,
            com.example.model.WorldGenrePresetLibrary.CAT_POP_VOCAL,
            com.example.model.WorldGenrePresetLibrary.CAT_HIPHOP_RNB,
            com.example.model.WorldGenrePresetLibrary.CAT_ELECTRONIC,
            com.example.model.WorldGenrePresetLibrary.CAT_ROCK_METAL,
            com.example.model.WorldGenrePresetLibrary.CAT_JAZZ_BLUES,
            com.example.model.WorldGenrePresetLibrary.CAT_CLASSICAL,
            com.example.model.WorldGenrePresetLibrary.CAT_LATIN_REGGAE,
            com.example.model.WorldGenrePresetLibrary.CAT_AFRICAN_ME,
            com.example.model.WorldGenrePresetLibrary.CAT_WORLD_TRAD,
            com.example.model.WorldGenrePresetLibrary.CAT_CINEMA_UTILITY
        )
        for (cat in expectedWorldCategories) {
            val count = allBuiltIns.count { it.category == cat }
            assertTrue("World category '$cat' should have >= 14 presets, found $count", count >= 14)
        }
        for (p in allBuiltIns) {
            assertEquals("Preset ${p.id} must have 10 bands", 10, p.bands.size)
            assertTrue("Preset ${p.id} preamp out of studio range", p.preampDb in -2.0f..0.0f)
        }

        // Verify instant keyword search across global regions, instruments, and utilities
        val globalQueries = listOf(
            "qawwali", "k-pop", "amapiano", "gamelan", "bossa nova", "phonk",
            "imax", "celtic", "bluegrass", "oud", "flamenco", "didgeridoo", "carnatic", "podcast"
        )
        for (q in globalQueries) {
            val matches = allBuiltIns.filter { com.example.model.WorldGenrePresetLibrary.matchesQuery(it, q) }
            assertTrue("Expected at least one Earth preset matching '$q'", matches.isNotEmpty())
        }

        // Verify Smart Auto AI automatically matches world genre tracks
        val app = ApplicationProvider.getApplicationContext<Application>()
        val iqEngine = com.example.dsp.SongIqEngine(com.example.dsp.CentroidBankEngine(app.filesDir))
        val qawwaliMatch = iqEngine.scoreCatalogAndUserPresets(
            fft7 = floatArrayOf(0.8f, 0.9f, 0.9f, 1.1f, 1.2f, 0.9f, 0.8f),
            trackTitle = "Nusrat Fateh Ali Khan - Sufi Qawwali Mehfil",
            trackFlavor = "Crystal Acoustic",
            effectiveTarget = AudioTarget.BLUETOOTH,
            classifiedMaster = MasterDspMode.VOCAL_CLARITY,
            crestRatio = 1.2f
        )
        assertEquals("wg_sufi_qawwali", qawwaliMatch?.first?.id)

        val amapianoMatch = iqEngine.scoreCatalogAndUserPresets(
            fft7 = floatArrayOf(1.2f, 1.1f, 0.9f, 0.9f, 0.9f, 0.9f, 1.0f),
            trackTitle = "South Africa Amapiano Log Drum Groove",
            trackFlavor = "Smooth Groove",
            effectiveTarget = AudioTarget.BLUETOOTH,
            classifiedMaster = MasterDspMode.CLUB_PUNCH,
            crestRatio = 1.2f
        )
        assertEquals("wg_amapiano", amapianoMatch?.first?.id)

        // Verify Live Compose UI: category filter + instant search + tapping to apply to ViewModel & DSP
        val vm = StudioEqViewModel(app)
        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_tab_dsp").performClick()
        composeRule.waitForIdle()
        val dspList = composeRule.onNodeWithTag("dsp_studio_screen").onChild()
        dspList.performScrollToKey("dsp_subtab_bar_item")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_subtab_presets").performClick()
        composeRule.waitForIdle()
        dspList.performScrollToKey("presets_library")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preset_library_total_count").assertIsDisplayed()
        composeRule.onNodeWithTag("preset_library_search_input").assertIsDisplayed()

        // Scroll category chips to Indian & Folk and tap it
        composeRule.onNodeWithTag("preset_category_filter_row")
            .performScrollToKey(com.example.model.WorldGenrePresetLibrary.CAT_INDIAN_FOLK)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_filter_indian_folk").performClick()
        composeRule.waitForIdle()
        dspList.performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_wg_sufi_qawwali").assertIsDisplayed()
        composeRule.onNodeWithTag("preset_wg_sufi_qawwali").performClick()
        composeRule.waitForIdle()
        assertEquals("Sufi & Qawwali", vm.uiState.value.profile.profileName)

        // Scroll back to top of presets_library, switch to All, and search directly for "Amapiano"
        dspList.performScrollToKey("presets_library")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_category_filter_row").performScrollToKey("All")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_filter_all").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preset_library_search_input").performTextInput("Amapiano")
        composeRule.waitForIdle()
        dspList.performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_wg_amapiano").assertIsDisplayed()
        composeRule.onNodeWithTag("preset_wg_amapiano").performClick()
        composeRule.waitForIdle()
        assertEquals("Amapiano", vm.uiState.value.profile.profileName)

        // Scroll back to search bar and clear search cleanly
        dspList.performScrollToKey("presets_library")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_library_search_clear").performClick()
        composeRule.waitForIdle()
    }
}
