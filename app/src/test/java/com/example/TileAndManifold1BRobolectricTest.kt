package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.service.quicksettings.Tile
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioAudioService
import com.example.audio.StudioEqPipeline
import com.example.audio.StudioEqTileService
import com.example.audio.TileStartTrampolineActivity
import com.example.data.StudioStorageRepository
import com.example.dsp.AbsoluteSoundManifold1B
import com.example.dsp.AllGenreMusicManifold100M
import com.example.dsp.CentroidBankEngine
import com.example.dsp.DeviceAcousticManifold100M
import com.example.dsp.DeviceCalibrationEngine
import com.example.dsp.HardwareDspController
import com.example.dsp.InstrumentPositionDecoder
import com.example.dsp.PahariMusicManifold100M
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.EqBandHelper
import com.example.model.EqMode
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.model.SoundSeparationMode
import com.example.model.SpeakerNode
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TileAndManifold1BRobolectricTest {

    private lateinit var context: Context

    @Before
    fun resetRuntime() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "studio_eq_data").deleteRecursively()
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.bluetoothConnectGrantedOverride = null
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.updateServiceRunning(false)
        StudioAudioRuntime.aiAutoEqActive = false
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker"
        )
    }

    @Test
    fun qsTile_formatsCleanSubtitles_withoutMidWordClipping_andPreservesAiPrefix() {
        assertEquals(
            "Off",
            StudioEqTileService.formatTileSubtitle(
                serviceRunning = false,
                profileName = "Master: Club Punch",
                liveDeviceName = "Boult BassBox Q60",
                aiActive = true
            )
        )

        val aiPunch = StudioEqTileService.formatTileSubtitle(
            serviceRunning = true,
            profileName = "Smart Auto: Master: Club Punch (BT)",
            liveDeviceName = "Boult BassBox Q60",
            aiActive = true
        )
        assertEquals("AI • Club Punch", aiPunch)
        assertTrue(aiPunch.length <= StudioEqTileService.MAX_SUBTITLE_LENGTH)

        val aiTruncated = StudioEqTileService.formatTileSubtitle(
            serviceRunning = true,
            profileName = "Cinema Surround",
            liveDeviceName = "Sony",
            aiActive = true
        )
        assertEquals("AI • Cinema", aiTruncated)
        assertTrue(aiTruncated.length <= StudioEqTileService.MAX_SUBTITLE_LENGTH)

        val longTitle = StudioEqTileService.formatTileSubtitle(
            serviceRunning = true,
            profileName = "Cinema Surround 360 Extreme Mastering",
            liveDeviceName = "Sony",
            aiActive = false
        )
        assertEquals("Cinema Surround", longTitle)
        assertTrue(longTitle.length <= StudioEqTileService.MAX_SUBTITLE_LENGTH)
        assertFalse(longTitle.contains("36"))

        val deviceFallback = StudioEqTileService.formatTileSubtitle(
            serviceRunning = true,
            profileName = "Smart Auto-Routing",
            liveDeviceName = "BassBox Q60",
            aiActive = true
        )
        assertEquals("AI • BassBox Q60", deviceFallback)
        assertTrue(deviceFallback.length <= StudioEqTileService.MAX_SUBTITLE_LENGTH)

        val genericFallback = StudioEqTileService.formatTileSubtitle(
            serviceRunning = true,
            profileName = "Smart Auto-Routing",
            liveDeviceName = "",
            aiActive = false
        )
        assertEquals("Background ON", genericFallback)
    }

    @Test
    fun qsTile_togglesBackgroundService_withoutAlteringBypassOrAiAutoEq_andAnimatesOnlyWhenRunning() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)
        val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val shadowAudioManager = Shadows.shadowOf(audioManager)
        shadowAudioManager.setIsMusicActive(false)

        val storage = StudioStorageRepository(File(context.filesDir, "studio_eq_data"))
        storage.saveSettings(storage.loadSettings().copy(bypass = false))
        StudioAudioRuntime.applyHardwareProfile(
            profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(profileName = "Master: Club Punch"),
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        StudioAudioRuntime.aiAutoEqActive = true
        StudioAudioRuntime.updateServiceRunning(false)

        val renderedFrames = mutableListOf<Triple<Int, String, Boolean>>()
        val controller = Robolectric.buildService(StudioEqTileService::class.java).create()
        val service = controller.get()
        service.onFrameAppliedListener = { res, sub, running ->
            renderedFrames.add(Triple(res, sub, running))
        }

        // Shade opens while service is OFF -> inactive, "Off", no ticker
        service.onStartListening()
        assertFalse("Ticker must NOT run when StudioAudioService is stopped", service.isTickerActive())
        assertEquals("Off", renderedFrames.last().second)
        assertFalse(renderedFrames.last().third)

        // Tap tile while audioManager.isMusicActive == true (no MediaSession metadata needed)
        shadowAudioManager.setIsMusicActive(true)
        service.onClick()
        val startedIntent = shadowApp.nextStartedService
        assertNotNull("Tile tap when stopped must start StudioAudioService", startedIntent)
        assertEquals(StudioAudioService::class.java.name, startedIntent.component?.className)
        assertTrue("Runtime should mark service active", StudioAudioRuntime.isServiceRunning.value)
        assertTrue("Tile tap must NOT alter AI Auto-EQ state", StudioAudioRuntime.aiAutoEqActive)
        assertFalse("Tile tap must NOT alter A/B bypass state", StudioAudioRuntime.activeBypass)
        assertTrue("Ticker should run when shade is open and service is active", service.isTickerActive())
        assertTrue("Tile should detect active system audio via AudioManager.isMusicActive", service.shouldAnimateBars())
        assertTrue(renderedFrames.last().third)
        assertEquals("AI • Club Punch", renderedFrames.last().second)

        val startFrame = service.currentFrameIndex
        Shadows.shadowOf(service.mainLooper).idleFor(260L, TimeUnit.MILLISECONDS)
        assertTrue("Frame should advance after 250 ms when tile is active", service.currentFrameIndex != startFrame)
        assertTrue(renderedFrames.any { it.first in StudioEqTileService.FRAME_DRAWABLES.toList() })

        // Even when AudioManager.isMusicActive returns false (Samsung One UI lag/paused audio),
        // tile MUST keep animating all 6 distinct frames at 250 ms while shade is open & service is active
        shadowAudioManager.setIsMusicActive(false)
        assertTrue("Tile must keep animating while shade is open and service is active even when isMusicActive is false", service.shouldAnimateBars())
        val framesBeforeSilentTicks = renderedFrames.size
        repeat(6) {
            Shadows.shadowOf(service.mainLooper).idleFor(250L, TimeUnit.MILLISECONDS)
        }
        val silentAnimatedFrames = renderedFrames.drop(framesBeforeSilentTicks).map { it.first }
        assertEquals("Every 250 ms tick must redraw past deduplication with the new frame", 6, silentAnimatedFrames.size)
        assertEquals(
            "All 6 distinct monochrome equalizer frames must be rendered",
            StudioEqTileService.FRAME_DRAWABLES.toSet(),
            silentAnimatedFrames.toSet()
        )

        // Close shade -> ticker must immediately cancel (0% CPU / 0% battery)
        service.onStopListening()
        assertFalse("Ticker must cancel immediately in onStopListening()", service.isTickerActive())
        val countAfterStopListening = renderedFrames.size
        Shadows.shadowOf(service.mainLooper).idleFor(600L, TimeUnit.MILLISECONDS)
        assertEquals("No tile frames may be rendered after onStopListening()", countAfterStopListening, renderedFrames.size)

        // Reopen shade and tap again -> stops StudioAudioService via stopService(), never alters bypass/AI
        service.onStartListening()
        assertTrue(service.isTickerActive())
        service.onClick()
        val stoppedIntent = shadowApp.nextStoppedService
        assertNotNull("Tile tap when running must call stopService() for StudioAudioService", stoppedIntent)
        assertEquals(StudioAudioService::class.java.name, stoppedIntent.component?.className)
        assertFalse("Runtime should mark service stopped", StudioAudioRuntime.isServiceRunning.value)
        assertFalse("Ticker must stop when service stops", service.isTickerActive())
        assertEquals("Off", renderedFrames.last().second)
        assertFalse(renderedFrames.last().third)
        assertEquals("Stopped tile must show static base icon", R.drawable.ic_tile_studio_eq, renderedFrames.last().first)
        assertTrue("Tile stop must NOT alter AI Auto-EQ state", StudioAudioRuntime.aiAutoEqActive)
        assertFalse("Tile stop must NOT alter A/B bypass state", StudioAudioRuntime.activeBypass)

        // Also verify onDestroy cancels ticker cleanly if destroyed while listening
        StudioAudioRuntime.updateServiceRunning(true)
        service.onStartListening()
        assertTrue(service.isTickerActive())
        // Robolectric SDK 36 throws ClassCastException inside super.onDestroy() (ShadowTileService -> ShadowService),
        // after StudioEqTileService.onDestroy() has already cancelled its coroutines.
        runCatching { service.onDestroy() }
        assertFalse("Listening state must clear immediately in onDestroy()", service.isListening)
        assertFalse("Ticker must cancel immediately in onDestroy()", service.isTickerActive())
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun bugFixes_serviceStop_12BandPeqEdit_100mSync_andGeminiModelId() {
        // 1. StudioAudioService.stop() uses stopService(), never startService()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)
        StudioAudioService.stop(app)
        assertNull("StudioAudioService.stop() must NOT call startService()", shadowApp.nextStartedService)
        val stopIntent = shadowApp.nextStoppedService
        assertNotNull("StudioAudioService.stop() must call stopService()", stopIntent)
        assertEquals(StudioAudioService::class.java.name, stopIntent.component?.className)

        // 2. Editing band 11 of an imported 12-band Equalizer APO PEQ preset preserves all 12 bands
        val vm = StudioEqViewModel(app)
        ShadowLooper.idleMainLooper()
        val apo12 = buildString {
            appendLine("Preamp: -1.5 dB")
            val freqs = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 12000, 14000, 16000)
            freqs.forEachIndexed { idx, f ->
                appendLine("Filter ${idx + 1}: ON PK Fc $f Hz Gain 1.0 dB Q 1.41")
            }
        }
        assertTrue(vm.importEqualizerApoPreset(apo12, "Imported 12-Band"))
        assertEquals(12, vm.uiState.value.profile.peqBands.size)

        vm.updatePeqBand(11, gainDb = 3.5f)
        val afterEdit = vm.uiState.value.profile.peqBands
        assertEquals("Editing band 11 must preserve all 12 imported PEQ bands", 12, afterEdit.size)
        assertEquals(3.5f, afterEdit[11].gainDb, 0.01f)
        assertEquals(16000, afterEdit[11].centerHz)

        // 4. Applying a 100M device preset syncs both bands15 and peqBands to the new 10-band curve
        val dir = File(context.cacheDir, "m100_sync_test_${System.nanoTime()}")
        try {
            DeviceAcousticManifold100M(dir).use { manifold ->
                val match = manifold.search("Sony WH-1000XM5", limit = 1).first()
                val converted = manifold.toDeviceProfile(match, DeviceProfile.defaultFor(AudioTarget.BLUETOOTH))
                assertEquals(15, converted.bands15.size)
                assertEquals(10, converted.peqBands.size)
                assertEquals(converted.bands[0], converted.peqBands[0].gainDb, 0.01f)
                assertEquals(converted.bands[9], converted.peqBands[9].gainDb, 0.01f)

                vm.applyDevicePreset100M(match)
                ShadowLooper.idleMainLooper()
                val appliedProfile = vm.uiState.value.profile
                assertEquals(15, appliedProfile.bands15.size)
                assertEquals(10, appliedProfile.peqBands.size)
                assertEquals(appliedProfile.bands[0], appliedProfile.peqBands[0].gainDb, 0.01f)
                assertEquals(appliedProfile.bands[9], appliedProfile.peqBands[9].gainDb, 0.01f)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun manifold1B_classifiesApps_resolvesFullVectorsUnder5Ms_andStaysUnder4Mb() {
        assertEquals(
            AbsoluteSoundManifold1B.AppAcousticCategory.PODCAST_SPEECH,
            AbsoluteSoundManifold1B.classifyAppCategory("au.com.shiftyjelly.pocketcasts", "Tech Talk Episode 42")
        )
        assertEquals(
            AbsoluteSoundManifold1B.AppAcousticCategory.GAMING,
            AbsoluteSoundManifold1B.classifyAppCategory("com.pubg.imobile", "BGMI Match")
        )
        assertEquals(
            AbsoluteSoundManifold1B.AppAcousticCategory.VIDEO_YOUTUBE,
            AbsoluteSoundManifold1B.classifyAppCategory("com.google.android.youtube", "Live Video Mix")
        )
        assertEquals(
            AbsoluteSoundManifold1B.AppAcousticCategory.MUSIC,
            AbsoluteSoundManifold1B.classifyAppCategory("com.spotify.music", "Riha - Dynaxty")
        )

        val dir = File(context.cacheDir, "manifold_1b_test_${System.nanoTime()}")
        try {
            AbsoluteSoundManifold1B(dir).use { manifold ->
                manifold.ensureInitialized()
                assertTrue(manifold.isReady)
                assertTrue(
                    "Mapped binary bank must stay strictly < 4 MB (actual=${manifold.mappedBytes})",
                    manifold.mappedBytes in 1_000_000 until 4_000_000
                )

                // Warm up OS page cache, then benchmark 10 lookups (< 5 ms each on warm read)
                val warmFft = floatArrayOf(1.45f, 1.38f, 0.90f, 0.85f, 0.88f, 1.05f, 1.12f)
                manifold.queryUnified(
                    fft7 = warmFft,
                    deviceCategory = DeviceCategory100M.PARTY_SPEAKER,
                    appCategory = AbsoluteSoundManifold1B.AppAcousticCategory.MUSIC,
                    bpm = 128f,
                    onsetFlux = 0.38f,
                    rmsEnergy = 0.95f
                )

                var totalMs = 0f
                repeat(10) {
                    val vec = manifold.queryUnified(
                        fft7 = warmFft,
                        deviceCategory = DeviceCategory100M.PARTY_SPEAKER,
                        appCategory = AbsoluteSoundManifold1B.AppAcousticCategory.MUSIC,
                        bpm = 128f,
                        onsetFlux = 0.38f,
                        rmsEnergy = 0.95f
                    )
                    totalMs += vec.lookupTimeMs
                }
                val avgMs = totalMs / 10f
                assertTrue("1B warm manifold lookup avg=${avgMs}ms should be < 5 ms", avgMs < 5.0f)

                // Scenario 1: Party Speaker + Music + Strong Beat Drop
                val partyVec = manifold.queryUnified(
                    fft7 = floatArrayOf(1.55f, 1.48f, 0.88f, 0.80f, 0.84f, 0.96f, 1.04f),
                    deviceCategory = DeviceCategory100M.PARTY_SPEAKER,
                    appCategory = AbsoluteSoundManifold1B.AppAcousticCategory.MUSIC,
                    bpm = 132f,
                    onsetFlux = 0.45f,
                    rmsEnergy = 1.02f
                )
                assertTrue(partyVec.presetId1B in 1L..AbsoluteSoundManifold1B.MANIFOLD_STATE_COUNT)
                assertEquals(10, partyVec.bands10.size)
                assertEquals(15, partyVec.bands15.size)
                assertEquals(10, partyVec.peqBands.size)
                assertEquals(PeqFilterType.LOW_SHELF, partyVec.peqBands.first().filterType)
                assertEquals(PeqFilterType.HIGH_SHELF, partyVec.peqBands.last().filterType)
                assertEquals(13, partyVec.flowPercentages.size)
                assertTrue(partyVec.preampDb in -2.0f..0.0f)
                assertEquals(MasterDspMode.CLUB_PUNCH, partyVec.masterDsp)
                assertEquals(BetaDspMode.DYNAMIC_PHASE_BASS, partyVec.betaDsp)
                assertTrue(partyVec.recommendedRampMs <= 250)

                // Scenario 2: Over-Ear/IEM + Podcast/Speech
                val podcastVec = manifold.queryUnified(
                    fft7 = floatArrayOf(0.42f, 0.48f, 0.85f, 1.28f, 1.18f, 0.94f, 0.72f),
                    deviceCategory = DeviceCategory100M.OVER_EAR_IEM,
                    appCategory = AbsoluteSoundManifold1B.AppAcousticCategory.PODCAST_SPEECH,
                    bpm = 78f,
                    onsetFlux = 0.05f,
                    rmsEnergy = 0.52f
                )
                assertEquals(MasterDspMode.VOCAL_CLARITY, podcastVec.masterDsp)
                assertEquals(MasterOrbitMode.STATIC_CENTER, podcastVec.recommendedOrbitMode)
                assertTrue(podcastVec.vocalCenterFocus >= 0.85f)
                assertEquals(0, podcastVec.flowPercentages[SpeakerNode.SUB.key])
                assertEquals(0, podcastVec.flowPercentages[SpeakerNode.SL.key])

                // Scenario 3: Dolby Atmos Synergy + Pin-ON Rules
                val dolbyPinnedVec = manifold.queryUnified(
                    fft7 = warmFft,
                    deviceCategory = DeviceCategory100M.TWS_EARBUDS,
                    appCategory = AbsoluteSoundManifold1B.AppAcousticCategory.MUSIC,
                    bpm = 124f,
                    onsetFlux = 0.30f,
                    rmsEnergy = 0.90f,
                    dolbySynergyActive = true,
                    userPinnedBassBoost = true,
                    userPinnedVocalClarity = true,
                    userPinnedTrebleAir = true,
                    userPinnedSpeakerProtection = true
                )
                assertTrue(dolbyPinnedVec.dolbySynergyApplied)
                assertTrue(dolbyPinnedVec.bands10.all { abs(it) <= 3.5f })
                assertTrue(dolbyPinnedVec.peqBands.all { abs(it.gainDb) <= 3.5f })
                assertTrue(dolbyPinnedVec.spatialWidth <= 1.08f)
                assertTrue(dolbyPinnedVec.spatialRoomSize <= 0.12f)
                assertTrue(dolbyPinnedVec.msImagerWidth <= 1.08f)
                assertTrue(dolbyPinnedVec.subMonoCutoffHz <= 140)
                assertTrue(dolbyPinnedVec.bassBoost)
                assertTrue(dolbyPinnedVec.vocalClarity)
                assertTrue(dolbyPinnedVec.trebleAir)
                assertTrue(dolbyPinnedVec.speakerProtection)
                assertTrue(dolbyPinnedVec.preampDb in -2.0f..-0.8f)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun songIqAndViewModel_propagate1BCalibratedPeqAndBands15InPlace() {
        val dir = File(context.cacheDir, "sq_1b_test_${System.nanoTime()}")
        try {
            CentroidBankEngine(dir).use { bank ->
                val iq = SongIqEngine(bank)
                val result = iq.synthesizeForTrack(
                    track = MediaTrackInfo(
                        title = "Stadium Bass Drop",
                        artist = "Live",
                        packageName = "com.spotify.music",
                        isPlaying = true
                    ),
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    currentProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH),
                    fft7 = floatArrayOf(1.50f, 1.42f, 0.85f, 0.82f, 0.85f, 1.05f, 1.15f),
                    sensitivity = MidShiftSensitivity.AUTO_BEAT,
                    userOverrodeMaster = false,
                    userOverrodeBeta = false,
                    outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                    deviceCategory100M = DeviceCategory100M.PARTY_SPEAKER
                )
                assertNotNull(result.presetId1B)
                assertTrue(result.presetId1B!! in 1L..AbsoluteSoundManifold1B.MANIFOLD_STATE_COUNT)
                assertEquals(15, result.bands15?.size)
                assertEquals(10, result.peqBands?.size)
                assertTrue(result.preampDb in -2.0f..0.0f)
            }

            val app = ApplicationProvider.getApplicationContext<Application>()
            val vm = StudioEqViewModel(app)
            ShadowLooper.idleMainLooper()
            StudioAudioRuntime.updateTrack(
                MediaTrackInfo(
                    title = "Midnight Groove",
                    artist = "Synth",
                    packageName = "com.spotify.music",
                    isPlaying = true
                )
            )
            ShadowLooper.idleMainLooper()
            vm.applySmartAuto()
            ShadowLooper.idleMainLooper()

            val state = vm.uiState.value
            assertEquals(15, state.profile.bands15.size)
            assertEquals(10, state.profile.peqBands.size)
            assertTrue(state.profile.preampDb in -2.0f..0.0f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aiPeq_liveTrackAndDeviceChanges_updateUnlockedPeqAndPushToHardware() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        ShadowLooper.idleMainLooper()

        vm.setEqMode(EqMode.PARAMETRIC)
        ShadowLooper.idleMainLooper()
        assertTrue(vm.uiState.value.aiAccessEnabled)
        assertTrue(vm.uiState.value.aiPeqEnabled)

        // Track 1: Club bass drop on Bluetooth Party Speaker
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "JBL PartyBox 310",
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER
        )
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Club Sub Bass Drop",
                artist = "DJ Pulse",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        ShadowLooper.idleMainLooper()
        vm.applySmartAuto()
        ShadowLooper.idleMainLooper()

        val peqClub = vm.uiState.value.profile.peqBands
        assertEquals(10, peqClub.size)
        assertEquals(PeqFilterType.LOW_SHELF, peqClub.first().filterType)
        assertEquals(PeqFilterType.HIGH_SHELF, peqClub.last().filterType)
        for (i in 1 until peqClub.lastIndex) {
            assertEquals(PeqFilterType.PEAK, peqClub[i].filterType)
        }
        for (i in 0 until peqClub.lastIndex) {
            assertTrue("Expected ascending Hz at $i: ${peqClub[i].centerHz} < ${peqClub[i + 1].centerHz}", peqClub[i].centerHz < peqClub[i + 1].centerHz)
        }
        assertEquals(peqClub, StudioAudioRuntime.activeProfileSnapshot.peqBands)

        // Track 2: Podcast speech on Phone Internal Speaker
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker",
            kind = ConnectedOutputKind.PHONE_SPEAKER
        )
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Tech News Podcast Episode 42",
                artist = "Daily Talk",
                packageName = "com.google.android.apps.podcasts",
                isPlaying = true
            )
        )
        ShadowLooper.idleMainLooper()
        vm.applySmartAuto()
        ShadowLooper.idleMainLooper()

        val peqPodcast = vm.uiState.value.profile.peqBands
        assertEquals(10, peqPodcast.size)
        assertTrue("Expected PEQ bands to adapt across device/track change", peqPodcast != peqClub)
        assertTrue(
            "Expected frequency, gain, Q, or enabled state to adapt",
            peqPodcast.indices.any { idx ->
                peqPodcast[idx].centerHz != peqClub[idx].centerHz ||
                    abs(peqPodcast[idx].gainDb - peqClub[idx].gainDb) >= 0.2f ||
                    abs(peqPodcast[idx].q - peqClub[idx].q) >= 0.05f ||
                    peqPodcast[idx].enabled != peqClub[idx].enabled
            }
        )
        for (i in 0 until peqPodcast.lastIndex) {
            assertTrue(peqPodcast[i].centerHz < peqPodcast[i + 1].centerHz)
        }
        assertEquals(peqPodcast, StudioAudioRuntime.activeProfileSnapshot.peqBands)

        // Disabling aiPeqEnabled freezes PEQ bands against subsequent AI updates
        vm.setSectionAiPeq(false)
        ShadowLooper.idleMainLooper()
        val frozenPeq = vm.uiState.value.profile.peqBands
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Heavy Trap 808 Anthem",
                artist = "SubZero",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        ShadowLooper.idleMainLooper()
        vm.applySmartAuto()
        ShadowLooper.idleMainLooper()
        assertEquals(frozenPeq, vm.uiState.value.profile.peqBands)
    }

    @Test
    fun aiPeq_manualEditLocksSingleBand_andUnlockResumesAi() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        ShadowLooper.idleMainLooper()

        vm.setEqMode(EqMode.PARAMETRIC)
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "Sony WH-1000XM5",
            kind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
        )
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Acoustic Ballad",
                artist = "Strings",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        ShadowLooper.idleMainLooper()
        vm.applySmartAuto()
        ShadowLooper.idleMainLooper()

        // Manually edit B1 (index 0) -> locks ONLY B1
        vm.updatePeqBand(
            bandIndex = 0,
            centerHz = 45,
            gainDb = 4.2f,
            q = 2.50f,
            filterType = PeqFilterType.PEAK,
            enabled = true
        )
        ShadowLooper.idleMainLooper()
        assertTrue(0 in vm.uiState.value.userLockedPeqBands)
        assertFalse(1 in vm.uiState.value.userLockedPeqBands)
        val beforeShift = vm.uiState.value.profile.peqBands

        // Change track + device -> B1 must stay locked verbatim while B2..B10 adapt
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker",
            kind = ConnectedOutputKind.PHONE_SPEAKER
        )
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Daily Podcast Interview",
                artist = "Host",
                packageName = "com.google.android.apps.podcasts",
                isPlaying = true
            )
        )
        ShadowLooper.idleMainLooper()
        vm.applySmartAuto()
        ShadowLooper.idleMainLooper()

        val afterShift = vm.uiState.value.profile.peqBands
        assertEquals(45, afterShift[0].centerHz)
        assertEquals(4.2f, afterShift[0].gainDb, 0.01f)
        assertEquals(2.50f, afterShift[0].q, 0.01f)
        assertEquals(PeqFilterType.PEAK, afterShift[0].filterType)
        assertTrue(afterShift[0].enabled)
        assertTrue(
            "Expected unlocked bands B2..B10 to continue adapting",
            (1 until afterShift.size).any { i -> afterShift[i] != beforeShift[i] }
        )
        assertEquals(afterShift, StudioAudioRuntime.activeProfileSnapshot.peqBands)

        // Unlock all PEQ overrides -> B1 immediately resumes AI tuning and pushes to hardware
        vm.unlockAllPeqOverrides()
        ShadowLooper.idleMainLooper()
        assertTrue(vm.uiState.value.userLockedPeqBands.isEmpty())
        val unlockedB1 = vm.uiState.value.profile.peqBands[0]
        assertEquals(PeqFilterType.LOW_SHELF, unlockedB1.filterType)
        assertTrue(unlockedB1.centerHz != 45 || abs(unlockedB1.gainDb - 4.2f) > 0.2f || abs(unlockedB1.q - 2.50f) > 0.2f)
        assertEquals(vm.uiState.value.profile.peqBands, StudioAudioRuntime.activeProfileSnapshot.peqBands)

        // Editing B3 locks B3, and tapping Reset on B3 unlocks it and resumes AI tuning
        vm.updatePeqBand(bandIndex = 2, centerHz = 160, gainDb = -5.5f, q = 4.20f)
        ShadowLooper.idleMainLooper()
        assertTrue(2 in vm.uiState.value.userLockedPeqBands)
        vm.resetPeqBand(2)
        ShadowLooper.idleMainLooper()
        assertFalse(2 in vm.uiState.value.userLockedPeqBands)
        assertTrue(abs(vm.uiState.value.profile.peqBands[2].gainDb - (-5.5f)) > 0.2f)
    }

    @Test
    fun aiPeq_strictlyAscendingFrequencies_qBounds_andDolbyClampingAcrossAllCategories() {
        // Direct guard verification for inverted frequency pairs like B1 76 Hz / B2 72 Hz & B9 7.8k / B10 7.6k
        val inverted = listOf(
            PeqBand(76, 2.0f, 0.72f, PeqFilterType.LOW_SHELF, true),
            PeqBand(72, 1.5f, 1.40f, PeqFilterType.PEAK, true),
            PeqBand(140, 0.5f, 1.40f, PeqFilterType.PEAK, true),
            PeqBand(310, -1.0f, 2.00f, PeqFilterType.PEAK, true),
            PeqBand(650, 0.0f, 1.50f, PeqFilterType.PEAK, true),
            PeqBand(1400, 1.0f, 1.60f, PeqFilterType.PEAK, true),
            PeqBand(3100, 1.8f, 1.80f, PeqFilterType.PEAK, true),
            PeqBand(5200, -0.5f, 2.10f, PeqFilterType.PEAK, true),
            PeqBand(7800, 1.2f, 1.50f, PeqFilterType.PEAK, true),
            PeqBand(7600, 2.2f, 0.75f, PeqFilterType.HIGH_SHELF, true)
        )
        val ordered = EqBandHelper.enforceAscendingFrequencies(inverted)
        for (i in 0 until ordered.lastIndex) {
            assertTrue("Expected strictly ascending at $i: ${ordered[i].centerHz} < ${ordered[i + 1].centerHz}", ordered[i].centerHz < ordered[i + 1].centerHz)
        }

        val dir = File(context.cacheDir, "peq_sweep_1b_${System.nanoTime()}")
        try {
            AbsoluteSoundManifold1B(dir).use { manifold ->
                val fftCases = listOf(
                    floatArrayOf(1.65f, 1.55f, 0.75f, 0.70f, 0.80f, 0.90f, 1.05f),
                    floatArrayOf(0.55f, 0.65f, 1.45f, 1.55f, 1.40f, 1.35f, 1.50f)
                )
                for (category in DeviceCategory100M.entries) {
                    val target = when (category) {
                        DeviceCategory100M.PHONE_SPEAKER -> AudioTarget.PHONE_SPEAKER
                        DeviceCategory100M.OVER_EAR_IEM -> AudioTarget.WIRED_USB
                        else -> AudioTarget.BLUETOOTH
                    }
                    for (appCat in AbsoluteSoundManifold1B.AppAcousticCategory.entries) {
                        for (fft in fftCases) {
                            for (dolby in listOf(false, true)) {
                                val vec = manifold.queryUnified(
                                    fft7 = fft,
                                    deviceCategory = category,
                                    appCategory = appCat,
                                    bpm = if (appCat == AbsoluteSoundManifold1B.AppAcousticCategory.PODCAST_SPEECH) 88f else 128f,
                                    onsetFlux = 0.28f,
                                    rmsEnergy = 0.85f,
                                    dolbySynergyActive = dolby
                                )
                                val peq = vec.peqBands
                                assertEquals(10, peq.size)
                                assertEquals(PeqFilterType.LOW_SHELF, peq.first().filterType)
                                assertEquals(PeqFilterType.HIGH_SHELF, peq.last().filterType)
                                for (i in 0 until peq.lastIndex) {
                                    assertTrue(
                                        "Non-ascending PEQ for $category/$appCat/dolby=$dolby at $i: ${peq[i].centerHz} vs ${peq[i + 1].centerHz}",
                                        peq[i].centerHz < peq[i + 1].centerHz
                                    )
                                }
                                peq.forEach { b ->
                                    assertTrue("Q out of bounds: ${b.q}", b.q in 0.30f..8.0f)
                                    val maxGain = if (dolby) 3.51f else 12.01f
                                    assertTrue("Gain out of bounds (dolby=$dolby): ${b.gainDb}", abs(b.gainDb) <= maxGain)
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pahariManifold100M_mapsUnder2MB_resolvesSubGenresUnder5ms_andClosesInReleaseHardwareAndBanks() {
        val dir = File(context.cacheDir, "pahari_100m_test_${System.nanoTime()}")
        try {
            PahariMusicManifold100M(dir).use { pahari ->
                pahari.ensureInitialized()
                assertEquals(100_000_000L, PahariMusicManifold100M.MANIFOLD_STATE_COUNT)
                assertTrue(
                    "Mapped Pahari 100M bank must use < 2 MB (${pahari.mappedBytes} bytes)",
                    pahari.mappedBytes in 1024..(2 * 1024 * 1024)
                )

                val natiFft = floatArrayOf(1.15f, 1.52f, 0.90f, 1.25f, 1.48f, 1.20f, 1.28f)
                val queries = listOf(
                    Triple("Himachali Fast Nati Nonstop", "Kullu Folk Crew", PahariMusicManifold100M.PahariSubGenre.FAST_NATI_DANCE),
                    Triple("Pahari Mujra Classical", "Chamba Heritage", PahariMusicManifold100M.PahariSubGenre.PAHARI_MUJRA_BALLAD),
                    Triple("Pahadi Trap Remix", "Shimla 808", PahariMusicManifold100M.PahariSubGenre.MODERN_PAHADI_TRAP),
                    Triple("Bansuri Folk Mountain Flute", "Kinnaur Instrumental", PahariMusicManifold100M.PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL)
                )

                // Warm up once before timing
                pahari.matchTrackIfPahari("Himachali Fast Nati", "Test", natiFft, AudioTarget.BLUETOOTH)

                val profiles = queries.map { (title, artist, expectedGenre) ->
                    val t0 = System.nanoTime()
                    val profile = pahari.matchTrackIfPahari(
                        trackTitle = title,
                        artist = artist,
                        fft7 = natiFft,
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        dolbySynergyActive = false
                    )
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                    assertNotNull("Expected Pahari match for '$title'", profile)
                    val match = profile!!
                    assertTrue("Expected < 5 ms lookup for '$title', took ${elapsedMs}ms", elapsedMs < 5.0)
                    assertEquals(expectedGenre, match.subGenre)
                    assertTrue(match.presetId100M in 0 until PahariMusicManifold100M.MANIFOLD_STATE_COUNT)
                    assertEquals(10, match.bands10.size)
                    assertEquals(15, match.bands15.size)
                    assertEquals(10, match.peqBands.size)
                    assertEquals(13, match.flowPercentages.size)
                    match
                }

                // Verify distinct sub-genre profiles
                val distinctGenres = profiles.map { it.subGenre }.toSet()
                assertEquals(4, distinctGenres.size)
                assertTrue(
                    "Fast Nati and Pahari Mujra must produce distinct EQ curves",
                    (0 until 10).any { i -> abs(profiles[0].bands10[i] - profiles[1].bands10[i]) > 0.25f }
                )
                assertTrue(
                    "Pahadi Trap and Bansuri Folk must produce distinct EQ curves",
                    (0 until 10).any { i -> abs(profiles[2].bands10[i] - profiles[3].bands10[i]) > 0.25f }
                )

                // Verify FFT-only Pahari acoustic signature detection (dholak 75-130 Hz + bansuri/vocal 1.5-4.5 kHz)
                val detectedFromFft = PahariMusicManifold100M.detectPahariSignature(
                    trackTitle = "",
                    artist = "",
                    fft7 = floatArrayOf(1.05f, 1.55f, 0.85f, 1.18f, 1.50f, 1.25f, 1.15f)
                )
                assertNotNull("Expected live FFT Pahari dholak+bansuri signature to be recognized", detectedFromFft)
            }

            // Verify StudioAudioRuntime singleton lifecycle and clean closure in releaseHardwareAndBanks()
            val runtimePahari = StudioAudioRuntime.getPahariManifold100M(context)
            assertNotNull(runtimePahari)
            val songIq = StudioAudioRuntime.getSongIqEngine(context)
            val result = songIq.synthesizeForTrack(
                track = MediaTrackInfo(title = "Kulluvi Fast Nati DJ", artist = "Himachal Folk", isPlaying = true),
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH),
                fft7 = floatArrayOf(1.1f, 1.5f, 0.9f, 1.2f, 1.45f, 1.2f, 1.25f),
                userOverrodeMaster = false,
                userOverrodeBeta = false
            )
            assertEquals(PahariMusicManifold100M.PahariSubGenre.FAST_NATI_DANCE, result.pahariSubGenre)
            assertNotNull(result.pahariPresetId100M)
            assertTrue(result.pahariPresetId100M!! >= 0L)

            StudioAudioRuntime.releaseHardwareAndBanks()
            val afterRelease = StudioAudioRuntime.getPahariManifold100M(context)
            assertTrue("Expected fresh instance after releaseHardwareAndBanks()", afterRelease !== runtimePahari)
            StudioAudioRuntime.releaseHardwareAndBanks()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun multiBandSoundSeparation_splitsVocalBassInstAirAcrossFlowPositions_andHonorsDolbyCap() {
        val dsp = StudioAudioRuntime.hardwareDsp
        dsp.simulatedDolbyAtmosOverride = false

        val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            spatialWidth = 1.35f,
            spatialDepth = 1.20f
        )

        // 1. Move MASTER toward Right-Front (FR/R: x = +0.75f, y = 0.25f) with Sound Separation ON
        dsp.applyProfile(
            profile = baseProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        dsp.applyMaster360Position(
            masterX = 0.75f,
            masterY = 0.25f,
            profile = baseProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )

        val rightFocusLeftEq = dsp.lastAppliedPostEqLeft.clone()
        val rightFocusRightEq = dsp.lastAppliedPostEqRight.clone()

        // Zone 1 (Vocal -> C) & Zone 2 (Bass -> SUB) remain phase-locked and anchored
        assertTrue("Expected positive C vocal center anchor dB", dsp.lastAppliedVocalCenterAnchorDb > 0.15f)
        assertTrue("Expected positive SUB bass anchor dB", dsp.lastAppliedBassSubAnchorDb > 0.15f)
        assertEquals(
            "SUB low-end band 0 (20-180 Hz) must stay phase-locked across L and R",
            rightFocusLeftEq[0],
            rightFocusRightEq[0],
            0.001f
        )

        // Zone 3 (Inst -> FL/FR/L/R, Band 4 = 1100–2800 Hz & Band 5 = 2800–5500 Hz) pan in SAME direction toward Right;
        // Zone 4 (Air -> SL/SR, Band 6 = 5500–10000 Hz & Band 7 = 10000–20000 Hz) tilt opposite
        assertTrue(
            "Expected positive R-L instrument pan when MASTER moves right, got ${dsp.lastAppliedInstLrPanDb}",
            dsp.lastAppliedInstLrPanDb > 0.20f
        )
        assertTrue(
            "Right channel lead melody band (Band 4: 1100–2800 Hz) must exceed Left channel when MASTER is on the right",
            rightFocusRightEq[4] > rightFocusLeftEq[4] + 0.20f
        )
        assertTrue(
            "Right channel upper melody band (Band 5: 2800–5500 Hz) must pan in SAME direction as Band 4",
            rightFocusRightEq[5] > rightFocusLeftEq[5] + 0.20f
        )
        assertTrue(
            "Left channel air/shimmer band (Band 7: 10–20 kHz) must tilt opposite melody when MASTER moves right",
            rightFocusLeftEq[7] > rightFocusRightEq[7] + 0.10f
        )

        // 2. Move MASTER toward Left-Front (FL/L: x = 0.25f, y = 0.25f) -> asymmetry flips cleanly to Left
        for (tick in 0 until 4) {
            dsp.applyMaster360Position(
                masterX = 0.25f,
                masterY = 0.25f,
                profile = baseProfile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true
            )
        }
        val leftFocusLeftEq = dsp.lastAppliedPostEqLeft.clone()
        val leftFocusRightEq = dsp.lastAppliedPostEqRight.clone()

        assertTrue(
            "Expected negative R-L instrument pan when MASTER moves left, got ${dsp.lastAppliedInstLrPanDb}",
            dsp.lastAppliedInstLrPanDb < -0.20f
        )
        assertTrue(
            "Left channel lead melody band (Band 4: 1100–2800 Hz) must exceed Right channel when MASTER is on the left",
            leftFocusLeftEq[4] > leftFocusRightEq[4] + 0.20f
        )
        assertEquals(
            "SUB low-end band 0 must remain phase-locked when MASTER moves left",
            leftFocusLeftEq[0],
            leftFocusRightEq[0],
            0.001f
        )

        // 3. Verify Dolby Atmos Synergy strictly clamps all 8 separated per-channel bands within ±3.5 dB when user turns toggle ON
        dsp.dolbySynergyAutoEnabled = true
        dsp.simulatedDolbyAtmosOverride = true
        val hotProfile = baseProfile.copy(
            bassBoost = true,
            trebleAir = true,
            bands = List(10) { 8.0f }
        )
        dsp.applyProfile(
            profile = hotProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        dsp.applyMaster360Position(
            masterX = 0.80f,
            masterY = 0.20f,
            profile = hotProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        for (i in 0 until 8) {
            assertTrue("Left Post-EQ[$i] exceeded Dolby ±3.5 dB cap: ${dsp.lastAppliedPostEqLeft[i]}", abs(dsp.lastAppliedPostEqLeft[i]) <= 3.51f)
            assertTrue("Right Post-EQ[$i] exceeded Dolby ±3.5 dB cap: ${dsp.lastAppliedPostEqRight[i]}", abs(dsp.lastAppliedPostEqRight[i]) <= 3.51f)
        }
        for (i in 0 until 10) {
            assertTrue("Left Pre-EQ[$i] exceeded Dolby ±3.5 dB cap: ${dsp.lastAppliedPreEqLeft[i]}", abs(dsp.lastAppliedPreEqLeft[i]) <= 3.51f)
            assertTrue("Right Pre-EQ[$i] exceeded Dolby ±3.5 dB cap: ${dsp.lastAppliedPreEqRight[i]}", abs(dsp.lastAppliedPreEqRight[i]) <= 3.51f)
        }
        dsp.dolbySynergyAutoEnabled = false
        dsp.simulatedDolbyAtmosOverride = null
    }

    @Test
    fun instrumentPositionDecoder_decodesAllFourSyntheticSourcesOver80Pct_preventsNoiseJitter_andModulatesDsp() {
        val decoder = InstrumentPositionDecoder()
        val scratchFft = ByteArray(512)
        var tMs = 1_000L

        // (a) Dhol / Sub-Bass (80 Hz transient) -> SUB / BL / BR with confidence >= 0.80f
        InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 80f,
            primaryAmplitude = 118,
            bandSpreadBins = 1,
            noiseFloorAmplitude = 1,
            outBytes = scratchFft
        )
        repeat(4) {
            tMs += 90L
            decoder.decodeRawFftZeroAlloc(
                fft = scratchFft,
                samplingRate = 48_000,
                nowMs = tMs,
                trackTitle = "Himachali Fast Nati",
                pahariSubGenre = PahariMusicManifold100M.PahariSubGenre.FAST_NATI_DANCE
            )
        }
        val dholEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB)
        assertTrue("Expected Dhol/Sub-Bass (80 Hz) confidence >= 0.80f, got ${dholEst.confidence}", dholEst.confidence >= 0.80f)
        assertTrue(dholEst.isGateActive)
        assertEquals(SpeakerNode.SUB, dholEst.primaryNode)
        assertTrue(dholEst.targetNodes.containsAll(listOf(SpeakerNode.SUB, SpeakerNode.BL, SpeakerNode.BR)))
        assertTrue(decoder.getNodePercentageDelta(SpeakerNode.SUB) > 0)

        // (b) Lead Vocal (800 Hz + 1.6 kHz harmonic) -> strictly C (Center) with confidence >= 0.80f
        decoder.reset()
        InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 800f,
            primaryAmplitude = 115,
            secondaryFreqHz = 1600f,
            secondaryAmplitude = 96,
            bandSpreadBins = 1,
            noiseFloorAmplitude = 1,
            outBytes = scratchFft
        )
        repeat(4) {
            tMs += 90L
            decoder.decodeRawFftZeroAlloc(
                fft = scratchFft,
                samplingRate = 48_000,
                nowMs = tMs,
                trackTitle = "Pahari Mujra Ballad",
                pahariSubGenre = PahariMusicManifold100M.PahariSubGenre.PAHARI_MUJRA_BALLAD
            )
        }
        val vocalEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.LEAD_VOCALS)
        assertTrue("Expected Lead Vocal (800 Hz + 1.6 kHz) confidence >= 0.80f, got ${vocalEst.confidence}", vocalEst.confidence >= 0.80f)
        assertTrue(vocalEst.isGateActive)
        assertEquals(SpeakerNode.C, vocalEst.primaryNode)
        assertEquals(0.50f, vocalEst.estimatedX, 0.02f)
        assertEquals(0.14f, vocalEst.estimatedY, 0.02f)
        assertTrue(decoder.getNodePercentageDelta(SpeakerNode.C) > 0)

        // (c) Bansuri / Lead Melody (2.8 kHz tonal) -> FL / FR / L / R with confidence >= 0.80f
        decoder.reset()
        InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 2800f,
            primaryAmplitude = 120,
            bandSpreadBins = 1,
            noiseFloorAmplitude = 1,
            outBytes = scratchFft
        )
        repeat(4) {
            tMs += 90L
            decoder.decodeRawFftZeroAlloc(
                fft = scratchFft,
                samplingRate = 48_000,
                nowMs = tMs,
                trackTitle = "Bansuri Folk Mountain Flute",
                pahariSubGenre = PahariMusicManifold100M.PahariSubGenre.BANSURI_FOLK_INSTRUMENTAL
            )
        }
        val bansuriEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY)
        assertTrue("Expected Bansuri/Lead (2.8 kHz) confidence >= 0.80f, got ${bansuriEst.confidence}", bansuriEst.confidence >= 0.80f)
        assertTrue(bansuriEst.isGateActive)
        assertTrue(
            "Expected Bansuri primary node in FL/FR/L/R, got ${bansuriEst.primaryNode}",
            bansuriEst.primaryNode in setOf(SpeakerNode.FL, SpeakerNode.FR, SpeakerNode.L, SpeakerNode.R)
        )
        val lockedBansuriX = bansuriEst.estimatedX
        val lockedBansuriY = bansuriEst.estimatedY
        val lockedBansuriNode = bansuriEst.primaryNode

        // Verify low-confidence noise frames do NOT cause jittery position jumps
        for (k in 1 until 256) {
            scratchFft[2 * k] = 4
            scratchFft[2 * k + 1] = 0
        }
        repeat(5) {
            tMs += 90L
            decoder.decodeRawFftZeroAlloc(
                fft = scratchFft,
                samplingRate = 48_000,
                nowMs = tMs,
                trackTitle = "Noise Frame"
            )
        }
        val afterNoiseEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY)
        assertTrue("Low-confidence noise frame must drop below 0.78f gate, got ${afterNoiseEst.confidence}", afterNoiseEst.confidence < InstrumentPositionDecoder.CONFIDENCE_GATE)
        assertFalse(afterNoiseEst.isGateActive)
        assertEquals("Noise frame must NOT jump smoothed X coordinate", lockedBansuriX, afterNoiseEst.estimatedX, 0.0001f)
        assertEquals("Noise frame must NOT jump smoothed Y coordinate", lockedBansuriY, afterNoiseEst.estimatedY, 0.0001f)
        assertEquals("Noise frame must NOT jump primary node", lockedBansuriNode, afterNoiseEst.primaryNode)

        // (d) Jhanjhar / Hi-Hat (10 kHz burst) -> SL / SR with confidence >= 0.80f
        decoder.reset()
        InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 10_000f,
            primaryAmplitude = 116,
            bandSpreadBins = 4,
            noiseFloorAmplitude = 1,
            outBytes = scratchFft
        )
        repeat(4) {
            tMs += 90L
            decoder.decodeRawFftZeroAlloc(
                fft = scratchFft,
                samplingRate = 48_000,
                nowMs = tMs,
                trackTitle = "Jhanjhar Nati Percussion"
            )
        }
        val jhanjharEst = decoder.getEstimate(InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR)
        assertTrue("Expected Jhanjhar/Hi-Hat (10 kHz) confidence >= 0.80f, got ${jhanjharEst.confidence}", jhanjharEst.confidence >= 0.80f)
        assertTrue(jhanjharEst.isGateActive)
        assertTrue(
            "Expected Jhanjhar primary node in SL/SR, got ${jhanjharEst.primaryNode}",
            jhanjharEst.primaryNode in setOf(SpeakerNode.SL, SpeakerNode.SR)
        )
        assertTrue(decoder.getNodePercentageDelta(SpeakerNode.SL) > 0)
        assertTrue(decoder.getNodePercentageDelta(SpeakerNode.SR) > 0)

        // Verify HardwareDspController modulation & Dolby Atmos Synergy ±3.5 dB / <= 1.08x M/S cap
        val dsp = StudioAudioRuntime.hardwareDsp
        dsp.dolbySynergyAutoEnabled = true
        dsp.simulatedDolbyAtmosOverride = true
        val profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            msImagerWidth = 1.05f
        )
        dsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = decoder,
            aiAccessEnabled = true,
            soundSeparationEnabled = true
        )
        dsp.applyProfile(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        dsp.applyMaster360Position(
            masterX = 0.65f,
            masterY = 0.35f,
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        assertTrue(dsp.decodedPercussionAirWeight >= 0.80f)
        assertTrue("Expected Dolby M/S width <= 1.08f, got ${dsp.lastAppliedEffectiveMsWidth}", dsp.lastAppliedEffectiveMsWidth <= 1.081f)
        for (i in 0 until 8) {
            assertTrue(abs(dsp.lastAppliedPostEqLeft[i]) <= 3.51f)
            assertTrue(abs(dsp.lastAppliedPostEqRight[i]) <= 3.51f)
        }
        dsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = decoder,
            aiAccessEnabled = false,
            soundSeparationEnabled = false
        )
        dsp.dolbySynergyAutoEnabled = false
        dsp.simulatedDolbyAtmosOverride = null
    }

    @Test
    fun allGenreManifold100M_initializesUnder2Mb_resolvesDistinctGenresUnder5Ms_andClosesCleanly() {
        val dir = File(context.cacheDir, "all_genre_100m_test_${System.nanoTime()}")
        try {
            AllGenreMusicManifold100M(dir).use { manifold ->
                manifold.ensureInitialized()
                assertTrue(manifold.isReady)
                assertTrue(
                    "AllGenreMusicManifold100M mapped bank must stay strictly < 2 MB (actual=${manifold.mappedBytes})",
                    manifold.mappedBytes in 100_000 until (2 * 1024 * 1024)
                )

                val edmVec = manifold.resolveGenreManifold(
                    title = "Martin Garrix - Animals Festival Drop",
                    artist = "Martin Garrix",
                    packageName = "com.spotify.music",
                    fft7 = floatArrayOf(1.62f, 1.54f, 0.86f, 0.80f, 0.88f, 1.15f, 1.24f),
                    deviceCategory = DeviceCategory100M.PARTY_SPEAKER,
                    bpmEstimate = 128f,
                    transientCrestDb = 11.5f
                )
                assertEquals(AllGenreMusicManifold100M.MusicGenreFamily.ELECTRONIC_EDM, edmVec.genreFamily)
                assertEquals(SoundSeparationMode.ELECTRONIC_EDM, edmVec.recommendedSeparationMode)
                assertEquals(MasterDspMode.CLUB_PUNCH, edmVec.masterDsp)
                assertTrue(edmVec.presetId100M in 0L until AllGenreMusicManifold100M.MANIFOLD_STATE_COUNT)
                assertTrue(edmVec.lookupTimeMs < 5.0f)

                val hipHopVec = manifold.resolveGenreManifold(
                    title = "Travis Scott - 808 Trap Drill Beat",
                    artist = "Travis Scott",
                    packageName = "com.spotify.music",
                    fft7 = floatArrayOf(1.68f, 1.48f, 0.82f, 1.15f, 1.08f, 0.95f, 1.02f),
                    deviceCategory = DeviceCategory100M.TWS_EARBUDS,
                    bpmEstimate = 140f,
                    transientCrestDb = 10.5f
                )
                assertEquals(AllGenreMusicManifold100M.MusicGenreFamily.HIP_HOP_TRAP, hipHopVec.genreFamily)
                assertEquals(SoundSeparationMode.HIP_HOP_POP, hipHopVec.recommendedSeparationMode)
                assertEquals(BetaDspMode.DYNAMIC_PHASE_BASS, hipHopVec.betaDsp)
                assertTrue(hipHopVec.lookupTimeMs < 5.0f)

                val rockVec = manifold.resolveGenreManifold(
                    title = "Metallica - Master of Puppets Live Rock",
                    artist = "Metallica",
                    packageName = "com.spotify.music",
                    fft7 = floatArrayOf(1.22f, 1.28f, 1.12f, 1.18f, 1.24f, 1.10f, 1.06f),
                    deviceCategory = DeviceCategory100M.OVER_EAR_IEM,
                    bpmEstimate = 152f,
                    transientCrestDb = 12.2f
                )
                assertEquals(AllGenreMusicManifold100M.MusicGenreFamily.ROCK_METAL_LIVE, rockVec.genreFamily)
                assertEquals(SoundSeparationMode.ROCK_LIVE, rockVec.recommendedSeparationMode)
                assertTrue(rockVec.transientPunchDrive >= 0.45f)
                assertTrue(rockVec.lookupTimeMs < 5.0f)

                val classicalVec = manifold.resolveGenreManifold(
                    title = "Hans Zimmer - Acoustic Symphony Unplugged Piano",
                    artist = "Orchestra",
                    packageName = "com.spotify.music",
                    fft7 = floatArrayOf(0.84f, 0.90f, 1.02f, 1.14f, 1.12f, 1.08f, 1.15f),
                    deviceCategory = DeviceCategory100M.OVER_EAR_IEM,
                    bpmEstimate = 84f,
                    transientCrestDb = 7.2f
                )
                assertEquals(AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ, classicalVec.genreFamily)
                assertEquals(SoundSeparationMode.CINEMA_SPATIAL, classicalVec.recommendedSeparationMode)
                assertEquals(BetaDspMode.BINAURAL_HRTF_3D, classicalVec.betaDsp)
                assertTrue(classicalVec.lookupTimeMs < 5.0f)

                val gamingVec = manifold.resolveGenreManifold(
                    title = "BGMI Footsteps & Tactical Arena",
                    artist = "Krafton",
                    packageName = "com.pubg.imobile",
                    fft7 = floatArrayOf(0.95f, 0.92f, 1.05f, 1.22f, 1.28f, 1.18f, 1.12f),
                    deviceCategory = DeviceCategory100M.TWS_EARBUDS,
                    bpmEstimate = 110f,
                    transientCrestDb = 9.5f
                )
                assertEquals(AllGenreMusicManifold100M.MusicGenreFamily.GAMING_CINEMA_PODCAST, gamingVec.genreFamily)
                assertEquals(SoundSeparationMode.CINEMA_SPATIAL, gamingVec.recommendedSeparationMode)
                assertEquals(MasterDspMode.CINEMA_SURROUND, gamingVec.masterDsp)
                assertTrue(gamingVec.lookupTimeMs < 5.0f)

                // Verify distinct profiles across genres
                assertTrue(edmVec.presetId100M != hipHopVec.presetId100M)
                assertTrue(hipHopVec.presetId100M != rockVec.presetId100M)
                assertTrue(rockVec.presetId100M != classicalVec.presetId100M)
                assertTrue(classicalVec.presetId100M != gamingVec.presetId100M)
                assertTrue(edmVec.band10GainsDb != classicalVec.band10GainsDb)
            }

            // Verify StudioAudioRuntime.releaseHardwareAndBanks() closes and nulls the singleton cleanly
            val runtimeManifold = StudioAudioRuntime.getAllGenreManifold100M(context)
            runtimeManifold.ensureInitialized()
            assertTrue(runtimeManifold.isReady)
            StudioAudioRuntime.releaseHardwareAndBanks()
            assertFalse("releaseHardwareAndBanks() must close AllGenreMusicManifold100M", runtimeManifold.isReady)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun soundSeparationModes_produceDistinctFlowWeights_andEnforceDolbyAtmosCapsInHardwareDsp() {
        val basePercentages = SpeakerNode.defaultNodePercentages()
        val edmWeights = HardwareDspController.computeModeDirectionalPercentages(
            mode = SoundSeparationMode.ELECTRONIC_EDM,
            currentPercentages = basePercentages,
            lockedNodes = emptySet(),
            dolbySynergyActive = false
        )
        val pahariWeights = HardwareDspController.computeModeDirectionalPercentages(
            mode = SoundSeparationMode.PAHARI_FOLK,
            currentPercentages = basePercentages,
            lockedNodes = emptySet(),
            dolbySynergyActive = false
        )
        val hipHopWeights = HardwareDspController.computeModeDirectionalPercentages(
            mode = SoundSeparationMode.HIP_HOP_POP,
            currentPercentages = basePercentages,
            lockedNodes = emptySet(),
            dolbySynergyActive = false
        )
        val rockWeights = HardwareDspController.computeModeDirectionalPercentages(
            mode = SoundSeparationMode.ROCK_LIVE,
            currentPercentages = basePercentages,
            lockedNodes = emptySet(),
            dolbySynergyActive = false
        )
        val cinemaWeights = HardwareDspController.computeModeDirectionalPercentages(
            mode = SoundSeparationMode.CINEMA_SPATIAL,
            currentPercentages = basePercentages,
            lockedNodes = emptySet(),
            dolbySynergyActive = false
        )

        // Verify distinct directional node weights per genre mode
        assertTrue(edmWeights != pahariWeights)
        assertTrue(pahariWeights != hipHopWeights)
        assertTrue(hipHopWeights != rockWeights)
        assertTrue(rockWeights != cinemaWeights)
        assertTrue((edmWeights[SpeakerNode.SUB.key] ?: 0) >= 94)
        assertTrue((pahariWeights[SpeakerNode.C.key] ?: 0) >= 94)
        assertTrue((rockWeights[SpeakerNode.L.key] ?: 0) >= 90)
        assertTrue((cinemaWeights[SpeakerNode.SL.key] ?: 0) >= 90)

        // Verify HardwareDspController applies each mode cleanly and enforces Dolby Atmos Synergy ±3.5 dB caps
        val dsp = StudioAudioRuntime.hardwareDsp
        dsp.dolbySynergyAutoEnabled = true
        dsp.simulatedDolbyAtmosOverride = true
        for (mode in SoundSeparationMode.entries) {
            val profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
                soundSeparationEnabled = true,
                soundSeparationMode = mode,
                resolvedAutoSeparationMode = SoundSeparationMode.ELECTRONIC_EDM,
                speakerNodePercentages = HardwareDspController.computeModeDirectionalPercentages(
                    mode = if (mode == SoundSeparationMode.AUTO_AI) SoundSeparationMode.ELECTRONIC_EDM else mode,
                    currentPercentages = basePercentages,
                    lockedNodes = emptySet(),
                    dolbySynergyActive = true
                ),
                bands = List(10) { 6.0f }
            )
            dsp.applyProfile(
                profile = profile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true
            )
            dsp.applyMaster360Position(
                masterX = 0.72f,
                masterY = 0.28f,
                profile = profile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true
            )
            for (i in 0 until 8) {
                assertTrue("Mode ${mode.id} Left Post-EQ[$i] exceeded ±3.5 dB cap", abs(dsp.lastAppliedPostEqLeft[i]) <= 3.51f)
                assertTrue("Mode ${mode.id} Right Post-EQ[$i] exceeded ±3.5 dB cap", abs(dsp.lastAppliedPostEqRight[i]) <= 3.51f)
            }
            for (i in 0 until 10) {
                assertTrue("Mode ${mode.id} Left Pre-EQ[$i] exceeded ±3.5 dB cap", abs(dsp.lastAppliedPreEqLeft[i]) <= 3.51f)
                assertTrue("Mode ${mode.id} Right Pre-EQ[$i] exceeded ±3.5 dB cap", abs(dsp.lastAppliedPreEqRight[i]) <= 3.51f)
            }
            assertTrue("Mode ${mode.id} M/S width exceeded 1.08x Dolby cap", dsp.lastAppliedEffectiveMsWidth <= 1.081f)
        }
        dsp.dolbySynergyAutoEnabled = false
        dsp.simulatedDolbyAtmosOverride = null
    }

    @Test
    fun totalAiAccess_freezesAllModulesWhenOff_andRespectsPinOnAndManualLocksWhenOn() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        ShadowLooper.idleMainLooper()

        // 1. Set manual locks & Pin-ON toggles while AI Access is ON
        vm.setAiAccessEnabled(true)
        vm.toggleBassBoost() // Pin-ON
        assertTrue(vm.uiState.value.userPinnedBassBoost)
        vm.updatePeqBand(2, centerHz = 250, gainDb = 4.2f, q = 1.8f)
        assertTrue(2 in vm.uiState.value.userLockedPeqBands)
        vm.setSoundSeparationMode(SoundSeparationMode.ROCK_LIVE)
        assertTrue(vm.uiState.value.userOverrodeSoundSeparationMode)
        assertEquals(SoundSeparationMode.ROCK_LIVE, vm.uiState.value.soundSeparationMode)
        vm.toggleCustomRouteNode(SpeakerNode.SR.key) // Mute SR to 0% & lock FLOW map
        assertEquals(0, vm.uiState.value.profile.speakerNodePercentages[SpeakerNode.SR.key])

        // Trigger AI synthesis while AI Access is ON -> unlocked parameters update, locked/pinned stay untouched
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Martin Garrix - Festival EDM Drop",
                artist = "Martin Garrix",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        ShadowLooper.idleMainLooper()
        vm.generateSongIqEq(silentSnackbar = true)
        ShadowLooper.idleMainLooper()

        val afterAiOn = vm.uiState.value
        assertTrue("Pinned Bass Boost must remain ON", afterAiOn.profile.bassBoost)
        assertEquals("Locked PEQ Band 2 gain must not be overwritten by AI", 4.2f, afterAiOn.profile.peqBands[2].gainDb, 0.01f)
        assertEquals("Manual SoundSeparationMode must not be overwritten by AI", SoundSeparationMode.ROCK_LIVE, afterAiOn.soundSeparationMode)
        assertEquals("Muted SR node (0%) must remain 0%", 0, afterAiOn.profile.speakerNodePercentages[SpeakerNode.SR.key])

        // 2. Turn master AI Access OFF -> all automated updates across every module freeze immediately
        vm.setAiAccessEnabled(false)
        ShadowLooper.idleMainLooper()
        val frozenBands = vm.uiState.value.profile.bands.toList()
        val frozenPeq = vm.uiState.value.profile.peqBands.toList()
        val frozenMasterDsp = vm.uiState.value.profile.masterDsp
        val frozenSepMode = vm.uiState.value.soundSeparationMode

        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Hans Zimmer - Symphony Classical",
                artist = "Orchestra",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        ShadowLooper.idleMainLooper()
        vm.generateSongIqEq(silentSnackbar = true)
        ShadowLooper.idleMainLooper()

        val afterAiOff = vm.uiState.value
        assertFalse(afterAiOff.aiAccessEnabled)
        assertFalse(afterAiOff.aiAutoEqEnabled)
        assertEquals("Bands must stay frozen when AI Access is OFF", frozenBands, afterAiOff.profile.bands)
        assertEquals("PEQ must stay frozen when AI Access is OFF", frozenPeq, afterAiOff.profile.peqBands)
        assertEquals("Master DSP must stay frozen when AI Access is OFF", frozenMasterDsp, afterAiOff.profile.masterDsp)
        assertEquals("Sound Separation Mode must stay frozen when AI Access is OFF", frozenSepMode, afterAiOff.soundSeparationMode)
    }

    @Test
    fun pipelineAnd7ClassDeviceCalibration_wiresAllFourLayersCleanly() {
        // 1. Verify all 7 hardware classes in DeviceCalibrationEngine
        val phoneSpec = DeviceCalibrationEngine.getCalibrationSpec(
            category = DeviceCategory100M.PHONE_SPEAKER,
            outputKind = ConnectedOutputKind.PHONE_SPEAKER,
            effectiveTarget = AudioTarget.PHONE_SPEAKER
        )
        assertEquals(DeviceCalibrationEngine.HardwareClass.PHONE_SPEAKER, phoneSpec.hardwareClass)
        assertEquals(1.2f, phoneSpec.flowLrDeltaCapDb, 0.01f)
        assertTrue(phoneSpec.speakerProtectionRequired)

        val partySpec = DeviceCalibrationEngine.getCalibrationSpec(
            category = DeviceCategory100M.PARTY_SPEAKER,
            outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
            effectiveTarget = AudioTarget.BLUETOOTH
        )
        assertEquals(DeviceCalibrationEngine.HardwareClass.PARTY_SPEAKER, partySpec.hardwareClass)
        assertEquals(com.example.model.SpatialRenderMode.CROSSTALK_CANCEL, partySpec.recommendedSpatialMode)
        assertEquals(1.8f, partySpec.flowLrDeltaCapDb, 0.01f)

        val earbudsSpec = DeviceCalibrationEngine.getCalibrationSpec(
            category = DeviceCategory100M.TWS_EARBUDS,
            outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES,
            effectiveTarget = AudioTarget.BLUETOOTH
        )
        assertEquals(DeviceCalibrationEngine.HardwareClass.BLUETOOTH_EARBUDS, earbudsSpec.hardwareClass)
        assertEquals(com.example.model.SpatialRenderMode.BINAURAL, earbudsSpec.recommendedSpatialMode)
        assertEquals(2.6f, earbudsSpec.flowLrDeltaCapDb, 0.01f)

        val headphonesSpec = DeviceCalibrationEngine.getCalibrationSpec(
            category = DeviceCategory100M.OVER_EAR_IEM,
            outputKind = ConnectedOutputKind.WIRED_HEADPHONES,
            effectiveTarget = AudioTarget.WIRED_USB
        )
        assertEquals(DeviceCalibrationEngine.HardwareClass.HEADPHONES, headphonesSpec.hardwareClass)

        val usbDacSpec = DeviceCalibrationEngine.getCalibrationSpec(
            category = DeviceCategory100M.OVER_EAR_IEM,
            outputKind = ConnectedOutputKind.USB_DAC,
            effectiveTarget = AudioTarget.WIRED_USB
        )
        assertEquals(DeviceCalibrationEngine.HardwareClass.USB_DAC, usbDacSpec.hardwareClass)
        assertEquals(MasterDspMode.REFERENCE_LINEAR, usbDacSpec.recommendedMasterDsp)

        val carSpec = DeviceCalibrationEngine.getCalibrationSpec(
            category = DeviceCategory100M.CAR_AUDIO,
            outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
            effectiveTarget = AudioTarget.BLUETOOTH
        )
        assertEquals(DeviceCalibrationEngine.HardwareClass.CAR_AUDIO, carSpec.hardwareClass)
        assertEquals(2.0f, carSpec.flowLrDeltaCapDb, 0.01f)

        val theaterSpec = DeviceCalibrationEngine.getCalibrationSpec(
            category = DeviceCategory100M.HOME_THEATER,
            outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
            effectiveTarget = AudioTarget.BLUETOOTH
        )
        assertEquals(DeviceCalibrationEngine.HardwareClass.HOME_THEATER_PA, theaterSpec.hardwareClass)
        assertEquals(com.example.model.SpatialRenderMode.HYBRID_HRTF_XTC, theaterSpec.recommendedSpatialMode)

        // 2. Verify StudioEqPipeline unified snapshot updates when Layer 1->2->3 applyHardwareProfile runs
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "Boult BassBox Q60",
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER
        )
        StudioAudioRuntime.updateServiceRunning(true)
        StudioAudioRuntime.aiAutoEqActive = true
        StudioAudioRuntime.applyHardwareProfile(
            profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
                profileName = "Master: Club Punch",
                soundSeparationEnabled = true,
                soundSeparationMode = SoundSeparationMode.ELECTRONIC_EDM
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )

        val snap = StudioEqPipeline.snapshot.value
        assertEquals(AudioTarget.BLUETOOTH, snap.effectiveTarget)
        assertEquals(ConnectedOutputKind.BLUETOOTH_SPEAKER, snap.outputKind)
        assertEquals("Boult BassBox Q60", snap.deviceName)
        assertEquals(DeviceCalibrationEngine.HardwareClass.PARTY_SPEAKER, snap.hardwareClass)
        assertEquals(SoundSeparationMode.ELECTRONIC_EDM, snap.effectiveSoundSeparationMode)
        assertEquals("AI • Club Punch", snap.tileSubtitle)
    }

    @Test
    fun acousticRefinement_independentLeftRightPostEq_andConstantPowerChannelInputGains() {
        val dsp = HardwareDspController()
        dsp.simulatedDolbyAtmosOverride = false

        val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.ELECTRONIC_EDM,
            spatializerEnabled = true
        )

        // 1. MASTER shifted strongly to Right (x = 0.84, y = 0.50)
        dsp.applyProfile(
            profile = baseProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        for (tick in 0 until 12) {
            dsp.applyMaster360Position(
                masterX = 0.84f,
                masterY = 0.50f,
                profile = baseProfile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true
            )
        }

        val leftPostRightShift = dsp.lastAppliedPostEqLeft
        val rightPostRightShift = dsp.lastAppliedPostEqRight
        assertEquals(8, leftPostRightShift.size)
        assertEquals(8, rightPostRightShift.size)

        // Same-direction L/R instrument panning across Band 4 (1100–2800 Hz) & Band 5 (2800–5500 Hz)
        assertTrue(
            "Expected Right Post-EQ Band 4 (${rightPostRightShift[4]}) > Left (${leftPostRightShift[4]}) when MASTER shifts Right",
            rightPostRightShift[4] > leftPostRightShift[4] + 0.8f
        )
        assertTrue(
            "Expected Right Post-EQ Band 5 (${rightPostRightShift[5]}) > Left (${leftPostRightShift[5]}) in SAME direction as Band 4",
            rightPostRightShift[5] > leftPostRightShift[5] + 0.8f
        )
        // Opposite-side AIR tilt at Band 6 (5500–10000 Hz) & Band 7 (10000–20000 Hz)
        assertTrue(
            "Expected Left Post-EQ Band 6 (${leftPostRightShift[6]}) > Right (${rightPostRightShift[6]}) for opposite-side percussion/air separation",
            leftPostRightShift[6] > rightPostRightShift[6] + 0.8f
        )
        // Vocal core (Band 3: 360–1100 Hz) stays strictly centered across Left and Right (L == R)
        assertEquals(
            "Expected vocal core (Band 3: 360–1100 Hz) to remain centered across Left and Right Post-EQ",
            leftPostRightShift[3],
            rightPostRightShift[3],
            0.05f
        )
        // Constant-power input panning: Right input gain > Left input gain when MASTER is on the Right
        assertTrue(
            "Expected Right channel input gain (${dsp.lastAppliedRightInputGainDb}) > Left (${dsp.lastAppliedLeftInputGainDb})",
            dsp.lastAppliedRightInputGainDb > dsp.lastAppliedLeftInputGainDb + 0.35f
        )

        // 2. Phone Speaker cap check: ±1.5 dB when Sound Separation is OFF, raised to ±2.4 dB when Sound Separation is ON
        val (phoneOffL, phoneOffR) = dsp.computeConstantPowerChannelInputGains(
            baseInputGainDb = -1.0f,
            lrBalance = 1.0f,
            flowLrDelta = 1.0f,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            dolbyActive = false,
            soundSeparationEnabled = false
        )
        assertTrue("Expected Phone Speaker pan spread <= 3.0 dB (±1.5 dB per channel) when separation OFF", abs(phoneOffR - phoneOffL) <= 3.01f)
        val (phoneOnL, phoneOnR) = dsp.computeConstantPowerChannelInputGains(
            baseInputGainDb = -1.0f,
            lrBalance = 1.0f,
            flowLrDelta = 1.0f,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            dolbyActive = false,
            soundSeparationEnabled = true
        )
        assertTrue("Expected Phone Speaker pan spread in [3.8, 4.81] dB (±2.4 dB cap) when separation ON", abs(phoneOnR - phoneOnL) in 3.8f..4.81f)
    }

    @Test
    fun acousticRefinement_frontVsRearPinnaShadowing_andMudPocketSubtractiveCarving() {
        val dsp = HardwareDspController()
        dsp.simulatedDolbyAtmosOverride = false

        val sepProfile = DeviceProfile.defaultFor(AudioTarget.WIRED_USB).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.ROCK_LIVE,
            spatializerEnabled = true
        )

        // Verify subtractive mud-pocket carving (-1.5 to -2.2 dB at 240–340 Hz) when Sound Separation is ON
        dsp.applyProfile(
            profile = sepProfile,
            effectiveTarget = AudioTarget.WIRED_USB,
            bypass = false,
            clippingGuard = true
        )
        assertTrue(
            "Expected subtractive mud-pocket carve in [-2.2, -1.5] dB, got ${dsp.lastAppliedMudCarveDb}",
            dsp.lastAppliedMudCarveDb in -2.25f..-1.45f
        )

        // Move MASTER to Front Center (0.50, 0.14)
        for (tick in 0 until 14) {
            dsp.applyMaster360Position(
                masterX = 0.50f,
                masterY = 0.14f,
                profile = sepProfile,
                effectiveTarget = AudioTarget.WIRED_USB,
                bypass = false,
                clippingGuard = true
            )
        }
        val frontPresence2800 = dsp.lastAppliedPostEqLeft[4]
        val frontAir10k = dsp.lastAppliedPostEqLeft[6]
        val frontAir20k = dsp.lastAppliedPostEqLeft[7]
        val frontWarmth220 = dsp.lastAppliedPostEqLeft[1]

        // Move MASTER to Rear (0.50, 0.88) -> head-shadowing pinna contour
        for (tick in 0 until 20) {
            dsp.applyMaster360Position(
                masterX = 0.50f,
                masterY = 0.88f,
                profile = sepProfile,
                effectiveTarget = AudioTarget.WIRED_USB,
                bypass = false,
                clippingGuard = true
            )
        }
        val rearPresence2800 = dsp.lastAppliedPostEqLeft[4]
        val rearAir10k = dsp.lastAppliedPostEqLeft[6]
        val rearAir20k = dsp.lastAppliedPostEqLeft[7]
        val rearWarmth220 = dsp.lastAppliedPostEqLeft[1]

        assertTrue(
            "Front 1100–2800 Hz presence ($frontPresence2800) must exceed Rear pinna-notched ($rearPresence2800) by >= 1.2 dB",
            frontPresence2800 > rearPresence2800 + 1.2f
        )
        assertTrue(
            "Front 5500–10000 Hz air ($frontAir10k) must exceed Rear head-shadowed ($rearAir10k) by >= 1.5 dB",
            frontAir10k > rearAir10k + 1.5f
        )
        assertTrue(
            "Front 10000–20000 Hz air ($frontAir20k) must exceed Rear head-shadowed ($rearAir20k) by >= 1.5 dB",
            frontAir20k > rearAir20k + 1.5f
        )
        assertTrue(
            "Rear 120–220 Hz warm bass body ($rearWarmth220) must exceed Front ($frontWarmth220)",
            rearWarmth220 > frontWarmth220 + 0.3f
        )
    }

    @Test
    fun instrumentPositionDecoder_rollingAdaptiveLoudnessNormalizer_maintains80PercentConfidenceOnQuietAndLoudInputs() {
        val decoder = com.example.dsp.InstrumentPositionDecoder()

        // 1. Quiet (0.15x) Pahari Bansuri + Vocal frame
        val quietFft7 = floatArrayOf(
            0.15f * 0.42f,
            0.15f * 0.55f,
            0.15f * 0.38f,
            0.15f * 0.88f,
            0.15f * 0.94f,
            0.15f * 0.72f,
            0.15f * 0.46f
        )
        var tMs = 1_000L
        for (frame in 0 until 8) {
            tMs += 60L
            decoder.decodeFft7ZeroAlloc(
                fft7 = quietFft7,
                nowMs = tMs,
                trackTitle = "Kulluvi Nati Bansuri Folk",
                trackArtist = "Himachali Ensemble",
                pahariSubGenre = PahariMusicManifold100M.PahariSubGenre.FAST_NATI_DANCE
            )
        }
        assertTrue(
            "Expected quiet (0.15x) FFT frame to achieve >= 0.80f confidence after adaptive normalization, got ${decoder.dominantInstrumentConfidence}",
            decoder.dominantInstrumentConfidence >= 0.80f
        )
        assertTrue(
            "Expected adaptive normalization gain > 2.0x on quiet 0.15x input, got ${decoder.lastAppliedNormalizationGain}",
            decoder.lastAppliedNormalizationGain > 2.0f
        )

        // 2. Loud (1.0x) EDM Sub + Synth Drop frame
        val loudFft7 = floatArrayOf(0.95f, 0.88f, 0.42f, 0.62f, 0.78f, 0.86f, 0.82f)
        for (frame in 0 until 8) {
            tMs += 60L
            decoder.decodeFft7ZeroAlloc(
                fft7 = loudFft7,
                nowMs = tMs,
                trackTitle = "Festival EDM Club Drop",
                trackArtist = "DJ Pulse",
                pahariSubGenre = null
            )
        }
        assertTrue(
            "Expected loud (1.0x) FFT frame to achieve >= 0.80f confidence, got ${decoder.dominantInstrumentConfidence}",
            decoder.dominantInstrumentConfidence >= 0.80f
        )
    }

    @Test
    fun presetLibraryAndPipelineAudit_synced10B15BPeq_andDolbyAtmos3_5dBClampOnBothChannels() {
        val presets = com.example.model.IndustryPresetCatalog.builtInPresets
        assertTrue("Expected built-in preset catalog to include newly added genre presets", presets.size >= 17)

        val requiredGenreIds = setOf(
            "pahari_folk_nati",
            "electronic_edm_stage",
            "hiphop_trap_808",
            "rock_live_stage",
            "acoustic_vocal_intimate"
        )
        val presentIds = presets.map { it.id }.toSet()
        for (id in requiredGenreIds) {
            assertTrue("Missing required genre preset $id", id in presentIds)
        }

        // Verify every preset has valid 10-band, 15-band, and strictly ascending 10-band PEQ + zero-dip preamp
        for (preset in presets) {
            assertEquals("Preset ${preset.id} must have 10 bands", 10, preset.bands.size)
            assertEquals("Preset ${preset.id} must have 15 effectiveBands15", 15, preset.effectiveBands15.size)
            val peq = preset.effectivePeqBands
            assertEquals("Preset ${preset.id} must have 10 effectivePeqBands", 10, peq.size)
            assertTrue("Preset ${preset.id} preamp must be in [-2.0, 0.0] dB", preset.preampDb in -2.0f..0.0f)
            assertEquals("Preset ${preset.id} limiter ceiling must be <= -0.5 dBTP", -0.5f, preset.limiterCeilingDb, 0.05f)
            for (i in 0 until peq.lastIndex) {
                assertTrue(
                    "Preset ${preset.id} PEQ band $i (${peq[i].centerHz} Hz) must be < band ${i + 1} (${peq[i + 1].centerHz} Hz)",
                    peq[i].centerHz < peq[i + 1].centerHz
                )
            }
        }

        // Verify applying a preset while in 15-Band mode syncs all curves and metadata
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        ShadowLooper.idleMainLooper()

        vm.setEqMode(EqMode.FIFTEEN_BAND)
        val pahariPreset = presets.first { it.id == "pahari_folk_nati" }
        vm.applyPreset(pahariPreset)
        ShadowLooper.idleMainLooper()

        val stateAfterPreset = vm.uiState.value
        assertEquals(EqMode.FIFTEEN_BAND, stateAfterPreset.profile.eqMode)
        assertEquals(pahariPreset.effectiveBands15, stateAfterPreset.profile.bands15)
        assertEquals(pahariPreset.effectivePeqBands, stateAfterPreset.profile.peqBands)
        assertEquals(SoundSeparationMode.PAHARI_FOLK, stateAfterPreset.soundSeparationMode)

        // Verify Dolby Atmos Synergy ±3.5 dB clamp holds across all 8 bands on Left (ch 0) and Right (ch 1) Post-EQ channels
        val dsp = HardwareDspController()
        dsp.dolbySynergyAutoEnabled = true
        dsp.simulatedDolbyAtmosOverride = true
        dsp.applyProfile(
            profile = stateAfterPreset.profile.copy(
                bands = List(10) { 9.5f },
                bassBoost = true,
                vocalClarity = true,
                trebleAir = true,
                soundSeparationEnabled = true,
                soundSeparationMode = SoundSeparationMode.PAHARI_FOLK
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        dsp.applyMaster360Position(
            masterX = 0.85f,
            masterY = 0.15f,
            profile = stateAfterPreset.profile.copy(
                bands = List(10) { 9.5f },
                soundSeparationEnabled = true,
                soundSeparationMode = SoundSeparationMode.PAHARI_FOLK
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        for (i in 0 until 8) {
            val lGain = dsp.lastAppliedPostEqLeft[i]
            val rGain = dsp.lastAppliedPostEqRight[i]
            assertTrue("Dolby Left Post-EQ band $i exceeded ±3.5 dB: $lGain", abs(lGain) <= 3.51f)
            assertTrue("Dolby Right Post-EQ band $i exceeded ±3.5 dB: $rGain", abs(rGain) <= 3.51f)
        }
        dsp.simulatedDolbyAtmosOverride = null
    }

    @Test
    fun quickSettingsTile_api31FgsBlocked_fallsBackToTranslucentTrampolineAndStartsService() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)
        StudioAudioRuntime.updateServiceRunning(false)

        val tileController = Robolectric.buildService(StudioEqTileService::class.java).create()
        val tileService = tileController.get()
        var launchedTrampolineIntent: Intent? = null
        tileService.startForegroundServiceDirect = {
            throw SecurityException("Simulated ForegroundServiceStartNotAllowedException on API 31+")
        }
        tileService.trampolineLauncher = { trampolineIntent ->
            launchedTrampolineIntent = trampolineIntent
            true
        }

        tileService.onStartListening()
        tileService.onClick()

        val capturedTrampoline = launchedTrampolineIntent
        assertNotNull("Tile must launch trampoline fallback when direct FGS start is blocked", capturedTrampoline)
        assertEquals(
            TileStartTrampolineActivity::class.java.name,
            capturedTrampoline?.component?.className
        )
        assertTrue(
            "Trampoline intent must set EXTRA_START_DSP_FROM_TILE = true",
            capturedTrampoline?.getBooleanExtra(MainActivity.EXTRA_START_DSP_FROM_TILE, false) == true
        )
        assertTrue(
            "Runtime should mark StudioAudioService running after trampoline launch",
            StudioAudioRuntime.isServiceRunning.value
        )
        assertTrue(
            "Tile bar animation ticker must run after trampoline fallback start",
            tileService.isTickerActive()
        )
        tileService.onStopListening()

        // Verify TileStartTrampolineActivity starts StudioAudioService and immediately calls finish()
        StudioAudioRuntime.updateServiceRunning(false)
        shadowApp.clearStartedServices()
        val trampolineController = Robolectric.buildActivity(
            TileStartTrampolineActivity::class.java,
            capturedTrampoline
        ).create()
        val trampolineActivity = trampolineController.get()
        val startedByTrampoline = shadowApp.nextStartedService
        assertNotNull("TileStartTrampolineActivity must start StudioAudioService", startedByTrampoline)
        assertEquals(StudioAudioService::class.java.name, startedByTrampoline.component?.className)
        assertTrue("TileStartTrampolineActivity must finish immediately", trampolineActivity.isFinishing)
        assertTrue("Runtime must be active after trampoline starts service", StudioAudioRuntime.isServiceRunning.value)

        // Verify MainActivity also honors EXTRA_START_DSP_FROM_TILE = true and finishes immediately before UI render
        StudioAudioRuntime.updateServiceRunning(false)
        shadowApp.clearStartedServices()
        val mainTrampolineIntent = Intent(app, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_START_DSP_FROM_TILE, true)
        }
        val mainController = Robolectric.buildActivity(MainActivity::class.java, mainTrampolineIntent).create()
        val mainActivity = mainController.get()
        val startedByMain = shadowApp.nextStartedService
        assertNotNull("MainActivity trampoline extra must start StudioAudioService", startedByMain)
        assertEquals(StudioAudioService::class.java.name, startedByMain.component?.className)
        assertTrue("MainActivity must finish immediately when launched with EXTRA_START_DSP_FROM_TILE", mainActivity.isFinishing)
        ShadowLooper.idleMainLooper()
    }
}
