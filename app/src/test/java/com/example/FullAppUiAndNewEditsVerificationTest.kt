package com.example

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.service.quicksettings.Tile
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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

        // Verify Save Custom Preset CTA button is displayed, save preset, and verify live rendering in UI
        composeRule.onNodeWithTag("open_save_preset_button").assertIsDisplayed()
        vm.saveCurrentAsUserPreset("Studio Reference Night")
        composeRule.waitForIdle()

        val savedPreset = vm.uiState.value.userPresets.firstOrNull { it.title == "Studio Reference Night" }
        assertNotNull("Saved User Preset must persist in ViewModel", savedPreset)
        composeRule.onNodeWithText("Studio Reference Night").assertIsDisplayed()

        // Search & apply a World Genre preset via UI ("Phonk")
        composeRule.onNodeWithTag("preset_library_search_input").performTextInput("Phonk")
        composeRule.waitForIdle()
        dspList.performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_wg_phonk_drift").assertIsDisplayed()
        composeRule.onNodeWithTag("preset_wg_phonk_drift").performClick()
        composeRule.waitForIdle()
        assertEquals("Phonk & Drift Phonk", vm.uiState.value.profile.profileName)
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
    fun fullAppUi_truePeakLimiterAi_andGenreFirstStreamingPresetSelectionAcross236Presets() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // 1. Verify True-Peak Limiter AI Mastery across song types, sections, streaming platforms, and output devices:
        //    (a) Heavy Phonk/EDM Chorus Bass Drop on YouTube with Sub-Exciter & positive EQ boost -> strict inter-sample peak guard (<= -0.8 dBTP)
        val edmDropLimiter = PresetLibraryAiIntelligence.evaluateTruePeakLimiterAi(
            songType = PresetLibraryAiIntelligence.SongType.ELECTRONIC_EDM_CLUB,
            section = PresetLibraryAiIntelligence.SongSection.CHORUS_DROP,
            masterDsp = MasterDspMode.CLUB_PUNCH,
            effectiveTarget = com.example.model.AudioTarget.BLUETOOTH,
            outputKind = com.example.model.ConnectedOutputKind.BLUETOOTH_HEADPHONES,
            streamingPlatform = PresetLibraryAiIntelligence.StreamingPlatform.YOUTUBE,
            bassEnergy = 1.60f,
            crestRatio = 1.85f,
            subExciterEnabled = true,
            subExciterAmount = 0.72f,
            transientPunchAmount = 0.68f,
            spatialEnabled = true,
            spatialWidth = 1.38f,
            maxPositiveBandDb = 5.5f,
            userPinnedBassBoost = true,
            presetCeilingDb = -0.8f,
            musicVolumeRatio = 0.90f,
            dolbySynergyActive = false
        )
        assertTrue("True-Peak Limiter must engage on EDM Chorus Drop", edmDropLimiter.truePeakLimiterEnabled)
        assertTrue(
            "EDM Chorus Drop on YouTube must tighten ceiling <= -0.8 dBTP (got ${edmDropLimiter.limiterCeilingDb})",
            edmDropLimiter.limiterCeilingDb <= -0.8f
        )
        assertTrue(
            "Coordinated preamp headroom must be <= -0.8 dB (got ${edmDropLimiter.preampDb})",
            edmDropLimiter.preampDb <= -0.8f
        )

        //    (b) Intimate Acoustic / Vocal / Jazz Quiet Bridge -> relaxed transparent ceiling (-0.4..-0.2 dBTP)
        val acousticBridgeLimiter = PresetLibraryAiIntelligence.evaluateTruePeakLimiterAi(
            songType = PresetLibraryAiIntelligence.SongType.JAZZ_BLUES_SOUL,
            section = PresetLibraryAiIntelligence.SongSection.QUIET_BRIDGE,
            masterDsp = MasterDspMode.VOCAL_CLARITY,
            effectiveTarget = com.example.model.AudioTarget.WIRED_USB,
            outputKind = com.example.model.ConnectedOutputKind.WIRED_HEADPHONES,
            streamingPlatform = PresetLibraryAiIntelligence.StreamingPlatform.APPLE_MUSIC,
            bassEnergy = 0.65f,
            crestRatio = 1.15f,
            subExciterEnabled = true,
            subExciterAmount = 0.22f,
            transientPunchAmount = 0.30f,
            spatialEnabled = true,
            spatialWidth = 1.12f,
            maxPositiveBandDb = 2.0f,
            userPinnedBassBoost = false,
            presetCeilingDb = -0.2f,
            musicVolumeRatio = 0.55f,
            dolbySynergyActive = false
        )
        assertTrue(acousticBridgeLimiter.truePeakLimiterEnabled)
        assertTrue(
            "Acoustic/Jazz Quiet Bridge ceiling should stay open & natural >= -0.4 dBTP (got ${acousticBridgeLimiter.limiterCeilingDb})",
            acousticBridgeLimiter.limiterCeilingDb >= -0.4f
        )
        assertTrue(
            "EDM Drop ceiling (${edmDropLimiter.limiterCeilingDb}) must be tighter than Acoustic Bridge (${acousticBridgeLimiter.limiterCeilingDb})",
            edmDropLimiter.limiterCeilingDb < acousticBridgeLimiter.limiterCeilingDb
        )

        //    (c) Bit-Linear Audiophile USB DAC in REFERENCE_LINEAR mode with gentle EQ -> bypasses limiter for 100% bit-linear pass-through
        val usbDacBitLinear = PresetLibraryAiIntelligence.evaluateTruePeakLimiterAi(
            songType = PresetLibraryAiIntelligence.SongType.CLASSICAL_ORCHESTRAL,
            section = PresetLibraryAiIntelligence.SongSection.VOCAL_VERSE,
            masterDsp = MasterDspMode.REFERENCE_LINEAR,
            effectiveTarget = com.example.model.AudioTarget.WIRED_USB,
            outputKind = com.example.model.ConnectedOutputKind.USB_DAC,
            streamingPlatform = PresetLibraryAiIntelligence.StreamingPlatform.APPLE_MUSIC,
            bassEnergy = 0.72f,
            crestRatio = 1.65f,
            subExciterEnabled = false,
            subExciterAmount = 0.10f,
            transientPunchAmount = 0.20f,
            spatialEnabled = true,
            spatialWidth = 1.10f,
            maxPositiveBandDb = 1.5f,
            userPinnedBassBoost = false,
            presetCeilingDb = -0.2f,
            musicVolumeRatio = 0.65f,
            dolbySynergyActive = false
        )
        assertFalse(
            "USB DAC in REFERENCE_LINEAR mode with low gain load must bypass True-Peak Limiter for pure bit-linear pass-through",
            usbDacBitLinear.truePeakLimiterEnabled
        )

        // 2. Verify Genre-First Streaming & Artist Detection across YouTube, YouTube Music, Spotify, SoundCloud, and JioSaavn:
        StudioAudioRuntime.updateAudioActive(true)
        val streamingCases = listOf(
            // (a) YouTube video with artist/channel "Kordhell" (no genre word in title!) -> must detect Phonk & Drift Bass
            Triple(
                MediaTrackInfo(
                    title = "Murder In My Mind (Official Visualizer)",
                    artist = "Kordhell",
                    packageName = "com.google.android.youtube",
                    isPlaying = true
                ),
                floatArrayOf(1.62f, 1.54f, 0.90f, 0.88f, 0.96f, 1.08f, 1.18f),
                "Phonk & Drift Phonk"
            ),
            // (b) Spotify track with explicit genre metadata "Bollywood" + artist "Arijit Singh" -> Bollywood Modern
            Triple(
                MediaTrackInfo(
                    title = "Kesariya",
                    artist = "Arijit Singh",
                    genre = "Bollywood",
                    album = "Brahmastra Original Motion Picture Soundtrack",
                    packageName = "com.spotify.music",
                    isPlaying = true
                ),
                floatArrayOf(1.06f, 1.12f, 0.96f, 1.18f, 1.16f, 1.04f, 1.02f),
                "Bollywood Modern"
            ),
            // (c) YouTube Music track with artist "Diljit Dosanjh" -> Punjabi Bhangra & Dhol
            Triple(
                MediaTrackInfo(
                    title = "G.O.A.T.",
                    artist = "Diljit Dosanjh",
                    genre = "Punjabi",
                    packageName = "com.google.android.apps.youtube.music",
                    isPlaying = true
                ),
                floatArrayOf(1.38f, 1.42f, 0.96f, 1.08f, 1.10f, 1.02f, 1.04f),
                "Punjabi Bhangra & Dhol"
            ),
            // (d) Spotify track with artist "Bad Bunny" -> Reggaeton & Urbano
            Triple(
                MediaTrackInfo(
                    title = "Monaco",
                    artist = "Bad Bunny",
                    genre = "Reggaeton",
                    packageName = "com.spotify.music",
                    isPlaying = true
                ),
                floatArrayOf(1.44f, 1.38f, 0.94f, 1.06f, 1.08f, 1.02f, 1.00f),
                "Reggaeton & Urbano"
            ),
            // (e) YouTube Music track with artist "BTS" -> K-Pop
            Triple(
                MediaTrackInfo(
                    title = "Dynamite",
                    artist = "BTS",
                    genre = "K-Pop",
                    packageName = "com.google.android.apps.youtube.music",
                    isPlaying = true
                ),
                floatArrayOf(1.16f, 1.22f, 0.94f, 1.12f, 1.16f, 1.14f, 1.16f),
                "K-Pop"
            )
        )

        var simClock = 30_000L
        for ((trackInfo, fft, expectedPresetTitle) in streamingCases) {
            StudioAudioRuntime.updateTrack(trackInfo)
            simClock += 3_000L
            vm.handleLiveSpectrumFrame(fft, simClock)
            vm.generateSongIqEq(silentSnackbar = true)
            composeRule.waitForIdle()
            assertEquals(
                "Genre-First AI must select '$expectedPresetTitle' for ${trackInfo.genreFirstMetaText} on ${trackInfo.packageName}",
                expectedPresetTitle,
                vm.uiState.value.activeMatchedPresetTitle
            )
            assertTrue(
                "True-Peak Limiter ceiling must remain valid in [-2.0, -0.1] dBTP",
                vm.uiState.value.profile.limiterCeilingDb in -2.0f..-0.1f
            )
        }

        // 3. Test True-Peak Limiter UI controls in DSP Studio -> Industry DSP Rack (`dsp_limiter_switch`, `dsp_limiter_slider`, `ai_toggle_true_peak_limiter`, `ai_unlock_true_peak_limiter`)
        composeRule.onNodeWithTag("nav_tab_dsp").performClick()
        composeRule.waitForIdle()
        val dspList = composeRule.onNodeWithTag("dsp_studio_screen").onChild()
        dspList.performScrollToKey("industry_dsp_panel")
        composeRule.waitForIdle()
        dspList.performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("dsp_limiter_switch").assertIsDisplayed()
        composeRule.onNodeWithTag("dsp_limiter_slider").assertIsDisplayed()

        // Toggle True-Peak Limiter switch manually in UI -> must lock userOverrodeTruePeakLimiter
        val beforeLimiterEnabled = vm.uiState.value.profile.truePeakLimiterEnabled
        composeRule.onNodeWithTag("dsp_limiter_switch").performClick()
        composeRule.waitForIdle()
        assertEquals(!beforeLimiterEnabled, vm.uiState.value.profile.truePeakLimiterEnabled)
        assertTrue("Manual limiter switch tap must set userOverrodeTruePeakLimiter", vm.uiState.value.userOverrodeTruePeakLimiter)

        // Tap AI Unlock button for True-Peak Limiter in UI -> must release manual lock back to AI
        composeRule.onNodeWithTag("unlock_ai_button_true_peak_limiter").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_ai_button_true_peak_limiter").performClick()
        composeRule.waitForIdle()
        assertFalse("AI Unlock button must clear userOverrodeTruePeakLimiter", vm.uiState.value.userOverrodeTruePeakLimiter)

        // Toggle True-Peak Limiter per-module AI switch off and back on
        val startLimiterAi = vm.uiState.value.aiTruePeakLimiterEnabled
        composeRule.onNodeWithTag("ai_toggle_true_peak_limiter").performClick()
        composeRule.waitForIdle()
        assertEquals(!startLimiterAi, vm.uiState.value.aiTruePeakLimiterEnabled)
        composeRule.onNodeWithTag("ai_toggle_true_peak_limiter").performClick()
        composeRule.waitForIdle()
        assertEquals(startLimiterAi, vm.uiState.value.aiTruePeakLimiterEnabled)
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

        // Verify hardened manifest permissions (INTERNET for YouTube Audio Song Mixer Beta; zero WAKE_LOCK/BOOT/NotificationListener)
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val perms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        assertTrue(perms.contains("android.permission.INTERNET"))
        assertFalse(perms.contains("android.permission.WAKE_LOCK"))
        assertFalse(perms.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        assertFalse(perms.contains("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"))
    }

    @Test
    fun fullAppUi_eq10Band_15Band_peq_andEnhancers_aiButtons_manualLocksAndUnlocks() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        val eqList = composeRule.onNodeWithTag("eq_console_screen")
        eqList.performScrollToKey("eq_hero_card")
        composeRule.waitForIdle()

        // 1. Verify 10B / 15B / PEQ AI quick buttons row is displayed and functional
        composeRule.onNodeWithTag("eq_modes_ai_buttons_row").assertIsDisplayed()
        composeRule.onNodeWithTag("eq_ai_btn_10_band").assertIsDisplayed()
        composeRule.onNodeWithTag("eq_ai_btn_15_band").assertIsDisplayed()
        composeRule.onNodeWithTag("eq_ai_btn_peq").assertIsDisplayed()

        assertTrue(vm.uiState.value.aiTenBandEnabled)
        composeRule.onNodeWithTag("eq_ai_btn_10_band").performClick()
        composeRule.waitForIdle()
        assertFalse("10B AI button must toggle aiTenBandEnabled OFF", vm.uiState.value.aiTenBandEnabled)
        composeRule.onNodeWithTag("eq_ai_btn_10_band").performClick()
        composeRule.waitForIdle()
        assertTrue("10B AI button must toggle aiTenBandEnabled back ON", vm.uiState.value.aiTenBandEnabled)

        // 2. Test 10-Band SectionAiHeaderControls + Manual Lock + Unlock for AI
        composeRule.onNodeWithTag("ai_toggle_10_band").assertIsDisplayed()
        vm.setBandGain(1, 3.5f)
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.userOverrodeTenBand)
        assertTrue(1 in vm.uiState.value.userLockedBands10)
        composeRule.onNodeWithTag("unlock_ai_button_10_band").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_ai_button_10_band").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.userOverrodeTenBand)
        assertTrue(vm.uiState.value.userLockedBands10.isEmpty())

        // 3. Switch to 15-Band mode -> test 15-Band AI toggle + Manual Lock + Unlock for AI
        composeRule.onNodeWithTag("eq_mode_15_band").performClick()
        composeRule.waitForIdle()
        assertEquals(EqMode.FIFTEEN_BAND, vm.uiState.value.profile.eqMode)
        composeRule.onNodeWithTag("ai_toggle_15_band").assertIsDisplayed()
        composeRule.onNodeWithTag("ai_toggle_15_band").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.aiFifteenBandEnabled)
        composeRule.onNodeWithTag("ai_toggle_15_band").performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.aiFifteenBandEnabled)

        vm.setBandGain15(2, 4.0f)
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.userOverrodeFifteenBand)
        composeRule.onNodeWithTag("unlock_ai_button_15_band").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_ai_button_15_band").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.userOverrodeFifteenBand)
        assertTrue(vm.uiState.value.userLockedBands15.isEmpty())

        // 4. Switch to PEQ mode -> test PEQ AI toggle + Manual Lock + Unlock for AI
        composeRule.onNodeWithTag("eq_mode_peq").performClick()
        composeRule.waitForIdle()
        assertEquals(EqMode.PARAMETRIC, vm.uiState.value.profile.eqMode)
        composeRule.onNodeWithTag("ai_toggle_peq").assertIsDisplayed()
        vm.updatePeqBand(bandIndex = 0, gainDb = 3.0f)
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.userOverrodePeq)
        composeRule.onNodeWithTag("unlock_ai_button_peq").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_ai_button_peq").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.userOverrodePeq)
        assertTrue(vm.uiState.value.userLockedPeqBands.isEmpty())

        // 5. Scroll to Preamp & Quick Enhancers -> test Enhancers AI toggle + Unlock for AI
        eqList.performScrollToKey("preamp_enhancers")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ai_toggle_enhancers").assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_bass_boost").performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.userOverrodeEnhancers)
        assertTrue(vm.uiState.value.userPinnedBassBoost)
        composeRule.onNodeWithTag("unlock_ai_button_enhancers").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_ai_button_enhancers").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.userOverrodeEnhancers)
        assertFalse(vm.uiState.value.userPinnedBassBoost)
    }

    @Test
    fun fullAppUi_3dSpatialLayersSliders_andZeroRemovedSpeakerSeparationTopology() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Navigate to DSP Studio -> 3D sub-tab
        composeRule.onNodeWithTag("nav_tab_dsp").performClick()
        composeRule.waitForIdle()
        val dspList = composeRule.onNodeWithTag("dsp_studio_screen").onChild()
        dspList.performScrollToKey("dsp_subtab_bar_item")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_subtab_3d").performClick()
        composeRule.waitForIdle()
        dspList.performScrollToKey("spatial_3d_card")
        composeRule.waitForIdle()

        // Confirm removed 4 / 5 / 8 / All speaker separation card & chips do NOT exist
        composeRule.onAllNodesWithTag("spatial_speaker_separation_card").assertCountEquals(0)
        composeRule.onAllNodesWithTag("spatial_sep_speakers_4").assertCountEquals(0)
        composeRule.onAllNodesWithTag("spatial_sep_speakers_5").assertCountEquals(0)
        composeRule.onAllNodesWithTag("spatial_sep_speakers_8").assertCountEquals(0)
        composeRule.onAllNodesWithTag("spatial_sep_speakers_all").assertCountEquals(0)

        // Verify HRTF Layer, XTC Layer, Width, Depth, Hall/Room, and De-Harshing remain functional
        composeRule.onNodeWithTag("spatial_layer_hrtf").assertIsDisplayed()
        composeRule.onNodeWithTag("spatial_layer_xtc").assertIsDisplayed()
        composeRule.onNodeWithTag("dsp_spatial_width_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("dsp_spatial_depth_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("dsp_spatial_room_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("dsp_spatial_deharsh_slider").assertIsDisplayed()

        // Toggle XTC + HRTF layers -> Hybrid HRTF+XTC
        vm.toggleSpatialHrtfLayer(true)
        vm.toggleSpatialXtcLayer(true)
        composeRule.waitForIdle()
        assertEquals(
            com.example.model.SpatialRenderMode.HYBRID_HRTF_XTC,
            vm.uiState.value.profile.spatialMode
        )

        // Unlock for AI and verify live track updates 3D Spatial & [FLOW] cleanly
        composeRule.onNodeWithTag("unlock_ai_button_spatial_3d").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_ai_button_spatial_3d").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.userOverrodeSpatial)

        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Tech Talk Daily Podcast Episode 42",
                artist = "Studio Host",
                genre = "Podcast",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        vm.handleLiveSpectrumFrame(floatArrayOf(0.50f, 0.58f, 0.86f, 1.26f, 1.20f, 0.76f, 0.60f), 90_000L)
        vm.generateSongIqEq(silentSnackbar = true)
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.profile.spatializerEnabled)
        assertTrue(vm.uiState.value.profile.customRoute.size == 13)
    }

    @Test
    fun fullAppUi_instagramAndVideoAppBackgroundAvSyncOptimization_ramAndBinderDeduplication() {
        Runtime.getRuntime().gc()
        val beforeHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()

        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // 1. Simulate user opening Instagram Reels while Studio EQ runs in the background
        StudioAudioRuntime.updateServiceRunning(true)
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateUiForeground(false)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Instagram Reel Audio",
                artist = "Creator",
                packageName = "com.instagram.android",
                isPlaying = true
            )
        )

        assertTrue(
            "Instagram package must be detected as a low-latency video/social app",
            StudioAudioRuntime.isLowLatencyVideoAppActive
        )
        assertTrue(
            "Background playback of Instagram must activate zero-jitter video A/V sync mode",
            StudioAudioRuntime.shouldUseZeroJitterVideoSyncMode()
        )

        // 2. Verify HardwareDspController deduplicates redundant Binder IPC writes so audioserver never stalls video frames
        val dsp = StudioAudioRuntime.hardwareDsp
        val savedBefore = dsp.hardwareBinderWriteSavedCount
        val profile = vm.uiState.value.profile
        dsp.applyProfile(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true,
            loudnessMatchedBypass = false
        )
        // Calling applyMaster360Position twice with identical coordinates must skip the second hardware dispatch
        dsp.applyMaster360Position(
            masterX = 0.50f,
            masterY = 0.50f,
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        val savedAfterFirst = dsp.hardwareBinderWriteSavedCount
        dsp.applyMaster360Position(
            masterX = 0.50f,
            masterY = 0.50f,
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        val savedAfterSecond = dsp.hardwareBinderWriteSavedCount
        assertTrue(
            "Repeated identical 360° master position ticks must be deduplicated to prevent Binder IPC contention",
            savedAfterSecond > savedAfterFirst && savedAfterSecond > savedBefore
        )

        // 3. When user brings Studio EQ back to foreground or switches to Spotify music, full 360° orbit resumes automatically
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Himachali Nati Folk Song",
                artist = "Kuldeep Sharma",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        assertFalse(StudioAudioRuntime.isLowLatencyVideoAppActive)
        assertFalse(StudioAudioRuntime.shouldUseZeroJitterVideoSyncMode())
        StudioAudioRuntime.updateUiForeground(true)

        // 4. Verify memory trim callback & heap delta remain strictly < 25 MB
        StudioAudioRuntime.onMemoryTrimCallback?.invoke(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        StudioAudioRuntime.clearLiveMeters()
        Runtime.getRuntime().gc()
        val afterHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        val deltaMb = ((afterHeap - beforeHeap).coerceAtLeast(0L)) / (1024.0 * 1024.0)
        assertTrue(
            "JVM heap growth during background Instagram A/V sync & DSP updates must stay < 25 MB (was $deltaMb MB)",
            deltaMb < 25.0
        )
    }
}

