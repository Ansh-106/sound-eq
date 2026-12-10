package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioAudioService
import com.example.audio.StudioEqTileHelper
import com.example.data.YouTubeAudioTrack
import com.example.model.HybridMixerMode
import com.example.model.SongMixerBetaState
import com.example.ui.SongMixerBetaScreen
import com.example.ui.theme.StudioEqTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Android17CompatibilityTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        StudioAudioRuntime.onBecomingNoisyCallback = null
        StudioAudioRuntime.onServiceStopRequestedCallback = null
        StudioAudioRuntime.onMixerMemoryTrimCallback = null
        StudioAudioRuntime.updateMixerPlaybackState(playing = false, summary = null)
        StudioAudioRuntime.updateUiForeground(true)
    }

    @Test
    @Config(qualifiers = "w360dp-h700dp-port")
    fun songMixerBetaScreen_adaptsToPortraitSplitScreenWhenOrientationLockIgnored() {
        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                // Simulates Android 17 ignoring SCREEN_ORIENTATION_SENSOR_LANDSCAPE on portrait/split-screen
                Box(modifier = Modifier.size(width = 360.dp, height = 700.dp)) {
                    SongMixerBetaScreen(
                        state = SongMixerBetaState(mode = HybridMixerMode.DUAL_DECK),
                        onRequestLoadTrack = {},
                        onTogglePlayPause = {},
                        onSeekMs = { _, _ -> },
                        onSetDeckControlMode = { _, _ -> },
                        onSetStemGain = { _, _, _ -> },
                        onToggleStemMute = { _, _ -> },
                        onToggleStemSolo = { _, _ -> },
                        onSetMuteFxEchoEnabled = { _, _ -> },
                        onSetClassicEqGain = { _, _, _ -> },
                        onSetFilterPosition = { _, _ -> },
                        onResetFilter = {},
                        onSetTempoPercent = { _, _ -> },
                        onResetTempo = {},
                        onSyncDeckBpm = {},
                        onTriggerHotCue = { _, _ -> },
                        onClearHotCue = { _, _ -> },
                        onToggleAutoLoop = { _, _ -> },
                        onSetCrossfader = {},
                        onSetCrossfaderCurve = {},
                        onSetAutomixEnabled = {},
                        onTriggerMixNow = {},
                        onBackToStudio = {},
                        isLandscape = false
                    )
                }
            }
        }

        composeRule.onNodeWithTag("dual_deck_stacked_column").assertIsDisplayed()
        composeRule.onNodeWithTag("turntable_disc_1").assertIsDisplayed()
        composeRule.onNodeWithTag("master_crossfader_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("song_mixer_back_button").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w840dp-h412dp-land")
    fun songMixerBetaScreen_keeps5050LandscapeConsoleOnWideWindows() {
        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                Box(modifier = Modifier.size(width = 840.dp, height = 400.dp)) {
                    SongMixerBetaScreen(
                        state = SongMixerBetaState(mode = HybridMixerMode.DUAL_DECK),
                        onRequestLoadTrack = {},
                        onTogglePlayPause = {},
                        onSeekMs = { _, _ -> },
                        onSetDeckControlMode = { _, _ -> },
                        onSetStemGain = { _, _, _ -> },
                        onToggleStemMute = { _, _ -> },
                        onToggleStemSolo = { _, _ -> },
                        onSetMuteFxEchoEnabled = { _, _ -> },
                        onSetClassicEqGain = { _, _, _ -> },
                        onSetFilterPosition = { _, _ -> },
                        onResetFilter = {},
                        onSetTempoPercent = { _, _ -> },
                        onResetTempo = {},
                        onSyncDeckBpm = {},
                        onTriggerHotCue = { _, _ -> },
                        onClearHotCue = { _, _ -> },
                        onToggleAutoLoop = { _, _ -> },
                        onSetCrossfader = {},
                        onSetCrossfaderCurve = {},
                        onSetAutomixEnabled = {},
                        onTriggerMixNow = {},
                        onBackToStudio = {},
                        isLandscape = true
                    )
                }
            }
        }

        composeRule.onNodeWithTag("dual_deck_landscape_row").assertIsDisplayed()
        composeRule.onNodeWithTag("turntable_disc_1").assertIsDisplayed()
        composeRule.onNodeWithTag("turntable_disc_2").assertIsDisplayed()
        composeRule.onNodeWithTag("master_crossfader_bar").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w420dp-h240dp-land")
    fun songMixerBetaScreen_liveFxRendersSafelyInUltraShortMultiWindow() {
        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                Box(modifier = Modifier.size(width = 420.dp, height = 240.dp)) {
                    SongMixerBetaScreen(
                        state = SongMixerBetaState(mode = HybridMixerMode.LIVE_FX),
                        onRequestLoadTrack = {},
                        onTogglePlayPause = {},
                        onSeekMs = { _, _ -> },
                        onSetDeckControlMode = { _, _ -> },
                        onSetStemGain = { _, _, _ -> },
                        onToggleStemMute = { _, _ -> },
                        onToggleStemSolo = { _, _ -> },
                        onSetMuteFxEchoEnabled = { _, _ -> },
                        onSetClassicEqGain = { _, _, _ -> },
                        onSetFilterPosition = { _, _ -> },
                        onResetFilter = {},
                        onSetTempoPercent = { _, _ -> },
                        onResetTempo = {},
                        onSyncDeckBpm = {},
                        onTriggerHotCue = { _, _ -> },
                        onClearHotCue = { _, _ -> },
                        onToggleAutoLoop = { _, _ -> },
                        onSetCrossfader = {},
                        onSetCrossfaderCurve = {},
                        onSetAutomixEnabled = {},
                        onTriggerMixNow = {},
                        onBackToStudio = {},
                        isLandscape = false
                    )
                }
            }
        }

        composeRule.onNodeWithTag("live_dj_fx_console").assertIsDisplayed()
        composeRule.onNodeWithTag("live_fx_reset_button").assertIsDisplayed()
    }

    @Test
    fun foregroundServiceTeardownAndMemoryTrim_notifyMixerCleanly() {
        var serviceStopTriggered = false
        var lastTrimLevel = -1
        StudioAudioRuntime.onServiceStopRequestedCallback = { serviceStopTriggered = true }
        StudioAudioRuntime.onMixerMemoryTrimCallback = { level -> lastTrimLevel = level }

        StudioAudioRuntime.updateMixerPlaybackState(playing = true, summary = "Deck 1 + Deck 2 Mix")
        assertTrue(StudioAudioRuntime.isMixerPlaybackActive)
        assertEquals("Deck 1 + Deck 2 Mix", StudioAudioRuntime.activeMixerNotificationSummary)

        val controller = Robolectric.buildService(StudioAudioService::class.java).create()
        val app = ApplicationProvider.getApplicationContext<Application>()
        controller.startCommand(0, 0)
        assertTrue(StudioAudioRuntime.isServiceRunning.value)

        // ACTION_STOP must tear down cleanly and signal SongMixerBeta to pause + abandon audio focus
        controller.get().onStartCommand(
            Intent(app, StudioAudioService::class.java).apply {
                action = StudioAudioService.ACTION_STOP
            },
            0,
            1
        )
        assertTrue("Stopping mediaPlayback FGS must notify mixer teardown", serviceStopTriggered)
        assertFalse(StudioAudioRuntime.isServiceRunning.value)

        // TRIM_MEMORY_UI_HIDDEN must propagate immediately to mixer memory trim callback
        StudioAudioRuntime.updateUiForeground(false)
        StudioAudioRuntime.onMemoryPressure(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, lastTrimLevel)

        controller.destroy()
    }

    @Test
    @Config(qualifiers = "w840dp-h412dp-land")
    fun youtubeSearchOverlay_displaysResultsResolvingProgressAndErrorBanner_andTileHelperWorks() {
        assertEquals("Off", StudioEqTileHelper.formatTileSubtitle(false, "Club Punch"))
        assertEquals("AI • Club Punch", StudioEqTileHelper.formatTileSubtitle(true, "Club Punch", aiActive = true))

        val sampleTrack = YouTubeAudioTrack(
            id = "dQw4w9WgXcQ",
            title = "Midnight Synthwave Mix",
            artist = "Studio Beats",
            durationSec = 215,
            thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            videoUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )
        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                Box(modifier = Modifier.size(width = 840.dp, height = 400.dp)) {
                    SongMixerBetaScreen(
                        state = SongMixerBetaState(
                            mode = HybridMixerMode.DUAL_DECK,
                            youtubeQuery = "synthwave",
                            youtubeResults = listOf(sampleTrack),
                            resolvingYouTubeTrackId = sampleTrack.id,
                            youtubeError = "Sample extraction notice"
                        ),
                        onRequestLoadTrack = {},
                        onTogglePlayPause = {},
                        onSeekMs = { _, _ -> },
                        onSetDeckControlMode = { _, _ -> },
                        onSetStemGain = { _, _, _ -> },
                        onToggleStemMute = { _, _ -> },
                        onToggleStemSolo = { _, _ -> },
                        onSetMuteFxEchoEnabled = { _, _ -> },
                        onSetClassicEqGain = { _, _, _ -> },
                        onSetFilterPosition = { _, _ -> },
                        onResetFilter = {},
                        onSetTempoPercent = { _, _ -> },
                        onResetTempo = {},
                        onSyncDeckBpm = {},
                        onTriggerHotCue = { _, _ -> },
                        onClearHotCue = { _, _ -> },
                        onToggleAutoLoop = { _, _ -> },
                        onSetCrossfader = {},
                        onSetCrossfaderCurve = {},
                        onSetAutomixEnabled = {},
                        onTriggerMixNow = {},
                        onBackToStudio = {},
                        isLandscape = true
                    )
                }
            }
        }

        composeRule.onNodeWithTag("open_youtube_search_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("youtube_search_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("youtube_resolving_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("youtube_search_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("youtube_load_deck1_${sampleTrack.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("youtube_load_deck2_${sampleTrack.id}").assertIsDisplayed()
    }
}
