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
import com.example.dsp.InstrumentPositionDecoder.InstrumentRole
import com.example.model.AudioTarget
import com.example.model.EqMode
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import com.example.model.WorldGenrePresetLibrary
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full-App Live Audio & Song Playback End-to-End Test Suite.
 *
 * Synthesizes real 48 kHz multi-instrument PCM audio waveforms (Pahari Folk Nati song,
 * Trap/EDM 808 Bass Drop song, and Netflix IMAX Movie Dialogue + Action Explosion scenes),
 * transforms them via an exact 512-point Cooley-Tukey Radix-2 FFT into Android Visualizer
 * byte frames, and streams them live through the entire Studio EQ app:
 *   AudioTelemetryMonitor -> InstrumentPositionDecoder -> SongIqEngine -> DeviceMediaAgent
 *   -> StudioEqPipeline -> HardwareDspController -> StudioEqViewModel -> All 4 Compose UI Screens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveSongPlaybackWholeAppTest {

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

    /**
     * Synthesizes a 512-sample 48 kHz PCM audio frame from real harmonic tones + drum/transient
     * impulses and computes an exact 512-point Radix-2 FFT packed in Android Visualizer format.
     */
    private fun synthesizePcmToVisualizerFft(
        sampleRateHz: Int = 48_000,
        frameIndex: Int = 0,
        tones: List<Pair<Float, Float>>, // (frequencyHz, linearAmplitude 0..1)
        noiseAmp: Float = 0.01f
    ): ByteArray {
        val n = 512
        val re = FloatArray(n)
        val im = FloatArray(n)
        val t0 = frameIndex * (n.toDouble() / sampleRateHz.toDouble())
        var seed = (frameIndex + 1) * 1103515245 + 12345

        for (i in 0 until n) {
            val t = t0 + i.toDouble() / sampleRateHz.toDouble()
            var sample = 0.0
            for ((freq, amp) in tones) {
                sample += amp * sin(2.0 * PI * freq * t)
            }
            if (noiseAmp > 0f) {
                seed = seed * 1664525 + 1013904223
                val rand = ((seed ushr 16) and 0x7FFF) / 16383.5 - 1.0
                sample += rand * noiseAmp
            }
            // Hann window for clean spectral sidelobes
            val hann = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
            re[i] = (sample * hann).toFloat()
        }

        // In-place Cooley-Tukey Radix-2 FFT (bit-reversal + butterfly)
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenR = cos(ang).toFloat()
            val wLenI = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wr = 1f
                var wi = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val uR = re[i + k]
                    val uI = im[i + k]
                    val vR = re[i + k + half] * wr - im[i + k + half] * wi
                    val vI = re[i + k + half] * wi + im[i + k + half] * wr
                    re[i + k] = uR + vR
                    im[i + k] = uI + vI
                    re[i + k + half] = uR - vR
                    im[i + k + half] = uI - vI
                    val nextWr = wr * wLenR - wi * wLenI
                    wi = wr * wLenI + wi * wLenR
                    wr = nextWr
                }
                i += len
            }
            len = len shl 1
        }

        // Pack into Android Visualizer FFT byte layout (Re[0], Re[N/2], Re[1], Im[1], ...)
        val out = ByteArray(n)
        val gainScale = 1.65f
        out[0] = (re[0] * gainScale).roundToInt().coerceIn(-127, 127).toByte()
        out[1] = (re[n / 2] * gainScale).roundToInt().coerceIn(-127, 127).toByte()
        for (k in 1 until n / 2) {
            out[2 * k] = (re[k] * gainScale).roundToInt().coerceIn(-127, 127).toByte()
            out[2 * k + 1] = (im[k] * gainScale).roundToInt().coerceIn(-127, 127).toByte()
        }
        return out
    }

    @Test
    fun liveSongAndMoviePlayback_endToEndWholeAppAudioVerification() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        val telemetry = AudioTelemetryMonitor(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // =========================================================================
        // STAGE 1: PLAY REAL SYNTHESIZED SONG #1 (Pahari Folk Nati) ON PHONE SPEAKER
        // =========================================================================
        StudioAudioRuntime.updateDetectedOutput(AudioTarget.PHONE_SPEAKER, "Phone Internal Speaker")
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Kullu Nati Folk Song - Himachal Dhol & Bansuri",
                artist = "Pahari Folk Ensemble",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        composeRule.waitForIdle()

        // Stream 16 real 48 kHz PCM->FFT frames simulating Intro -> Vocal Verse -> Dense Nati Chorus
        var clockMs = 50_000L
        for (frame in 0 until 16) {
            val isBeatHit = (frame % 4 == 0)
            val tones = buildList {
                // Dhol sub/kick transient on beat + body resonance
                if (isBeatHit) {
                    add(94f to 0.92f)
                    add(188f to 0.58f)
                } else {
                    add(94f to 0.25f)
                }
                // Centered Lead Folk Vocals (formant fundamentals 420 Hz + 840 Hz)
                add(420f to 0.78f)
                add(840f to 0.48f)
                // Bansuri Flute melody (2100 Hz + harmonic 4200 Hz)
                if (frame >= 4) {
                    add(2100f to 0.74f)
                    add(4200f to 0.32f)
                }
                // Jhanjhar / Chimta metallic percussion (8600 Hz) on off-beats
                if (frame % 2 == 1) {
                    add(8600f to 0.56f)
                }
            }
            val fftBytes = synthesizePcmToVisualizerFft(frameIndex = frame, tones = tones, noiseAmp = 0.012f)
            telemetry.processFftFrameForTest(
                fft = fftBytes,
                samplingRate = 48_000,
                nowMs = clockMs,
                nowUptimeMs = clockMs
            )
            clockMs += 55L
        }
        composeRule.waitForIdle()

        // Assert live 15-band RTA spectrum received real non-zero energy across bass, vocal, melody, and air
        val rta = StudioAudioRuntime.rtaBins.value
        assertEquals(15, rta.size)
        assertTrue("Expected real live bass RTA energy during Song 1", (rta[1] + rta[2] + rta[3]) > 0.10f)
        assertTrue("Expected real live vocal/mid RTA energy during Song 1", (rta[5] + rta[6] + rta[7] + rta[8]) > 0.10f)

        // Assert InstrumentPositionDecoder detected multiple instruments live from real FFT frames
        val decoder = StudioAudioRuntime.instrumentDecoder
        assertFalse("Song 1 on Spotify must be Music mode, not Movie mode", decoder.isMovieContextActive)
        val vocEst = decoder.getEstimate(InstrumentRole.LEAD_VOCALS)
        val melEst = decoder.getEstimate(InstrumentRole.BANSURI_FLUTE_MELODY)
        assertTrue("Lead vocals must be decoded from real song PCM", vocEst.confidence >= 0.45f)
        assertTrue("Bansuri melody must be decoded from real song PCM", melEst.confidence >= 0.40f)
        assertTrue("Vocals must stay anchored near center X", abs(vocEst.estimatedX - 0.5f) <= 0.14f)

        // Assert Phone Speaker Hardware DSP safety: Band 0 sub excursion cut active, finite gains, zero clipping
        val phonePostL = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqLeft
        val phonePostR = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqRight
        assertTrue("Phone speaker Band 0 must protect micro-driver with sub cut", phonePostL[0] <= -1.5f)
        assertEquals("Sub bass Band 0 must remain mono-coherent (L == R)", phonePostL[0], phonePostR[0], 0.05f)
        for (b in 0 until 8) {
            assertTrue("Band $b L must be finite", phonePostL[b].isFinite())
            assertTrue("Band $b R must be finite", phonePostR[b].isFinite())
        }

        // Verify EQ Console UI displays live song & allows 10-Band -> 15-Band -> PEQ -> 10-Band switching mid-song
        composeRule.onNodeWithTag("eq_console_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("eq_console_screen").performScrollToKey("eq_hero_card")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("eq_mode_${EqMode.FIFTEEN_BAND.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(EqMode.FIFTEEN_BAND, vm.uiState.value.profile.eqMode)
        composeRule.onNodeWithTag("eq_mode_${EqMode.PARAMETRIC.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(EqMode.PARAMETRIC, vm.uiState.value.profile.eqMode)
        composeRule.onNodeWithTag("eq_mode_${EqMode.TEN_BAND.id}").performClick()
        composeRule.waitForIdle()
        assertEquals(EqMode.TEN_BAND, vm.uiState.value.profile.eqMode)

        // =========================================================================
        // STAGE 2: HOT-SWAP TO BLUETOOTH HEADPHONES + SONG #2 (TRAP 808 BASS DROP)
        //          + MANUAL BAND LOCK + MASTER AI ACCESS OFF / ON FREEZE VERIFICATION
        // =========================================================================
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony WH-1000XM5", app)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Metro Boomin - Trap 808 Bass Drop Remix",
                artist = "Future",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        // User manually locks Band 0 to +4.0 dB -> AI must preserve Band 0 while freely adapting Bands 1..9!
        vm.setBandGain(0, 4.0f)
        assertTrue(vm.uiState.value.userLockedBands10.contains(0))

        // Stream 12 real 48 kHz PCM->FFT Trap 808 bass-drop frames
        for (frame in 16 until 28) {
            val tones = listOf(
                56f to 0.98f,    // Heavy 808 sub fundamental
                112f to 0.72f,   // 808 harmonic punch
                2600f to 0.54f,  // Trap synth lead
                10500f to 0.62f  // Crisp rolling hi-hats
            )
            val fftBytes = synthesizePcmToVisualizerFft(frameIndex = frame, tones = tones, noiseAmp = 0.015f)
            telemetry.processFftFrameForTest(
                fft = fftBytes,
                samplingRate = 48_000,
                nowMs = clockMs,
                nowUptimeMs = clockMs
            )
            clockMs += 55L
        }
        composeRule.waitForIdle()

        // Verify Band 0 stayed locked to user's +4.0 dB while AI stayed alive on Bluetooth
        assertEquals("User-locked Band 0 must never snap back during AI song switch", 4.0f, vm.uiState.value.profile.bands[0], 0.05f)
        assertEquals(AudioTarget.BLUETOOTH, vm.uiState.value.liveDetectedTarget)
        val kickEst = decoder.getEstimate(InstrumentRole.KICK_DHOL_SUB)
        assertTrue("808 sub bass must be decoded during Trap drop", kickEst.confidence >= 0.45f)

        // Switch to Settings tab -> toggle Master AI Access OFF mid-song -> verify AI freezes -> toggle back ON
        composeRule.onNodeWithTag("nav_tab_pro").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen").performScrollToKey("ai_access_settings")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ai_access_switch").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.aiAccessEnabled)
        assertFalse(StudioEqPipeline.snapshot.value.aiAccessEnabled)

        val frozenBands = vm.uiState.value.profile.bands.toList()
        vm.generateSongIqEq(silentSnackbar = true)
        assertEquals("AI must NOT change EQ mid-song while Master AI Access is OFF", frozenBands, vm.uiState.value.profile.bands)

        composeRule.onNodeWithTag("ai_access_switch").performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.aiAccessEnabled)
        assertTrue(StudioEqPipeline.snapshot.value.aiAccessEnabled)

        // =========================================================================
        // STAGE 3: MOVIE / CINEMA AUDIO ON NETFLIX -> VOCAL PROTECTION & 3D OBJECTS
        // =========================================================================
        composeRule.onNodeWithTag("nav_tab_flow").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("flow_speaker_map_screen").performScrollToKey("flow_canvas_card")
        composeRule.waitForIdle()

        // Select Cinema Spatial separation mode in [FLOW] UI
        composeRule.onNodeWithTag("flow_sound_separation_mode_row")
            .performScrollToKey(SoundSeparationMode.CINEMA_SPATIAL.id)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("flow_sep_mode_${SoundSeparationMode.CINEMA_SPATIAL.id}").performClick()
        composeRule.waitForIdle()

        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Dune Part Two IMAX - Dialogue & Sandworm Action",
                artist = "Cinema",
                packageName = "com.netflix.mediaclient",
                isPlaying = true
            )
        )

        // Scene 3A: Pure Movie Dialogue PCM (380 Hz + 760 Hz speech formants, low sub/SFX)
        decoder.reset()
        for (frame in 28 until 38) {
            val dialogueFft = synthesizePcmToVisualizerFft(
                frameIndex = frame,
                tones = listOf(380f to 0.90f, 760f to 0.65f, 1520f to 0.28f),
                noiseAmp = 0.005f
            )
            telemetry.processFftFrameForTest(
                fft = dialogueFft,
                samplingRate = 48_000,
                nowMs = clockMs,
                nowUptimeMs = clockMs
            )
            clockMs += 55L
        }
        composeRule.waitForIdle()

        assertTrue("Netflix cinema audio must activate Movie 3D mode", decoder.isMovieContextActive)
        assertTrue("Movie Dialogue must lock dead-center", abs(decoder.getEstimate(InstrumentRole.LEAD_VOCALS).estimatedX - 0.5f) <= 0.12f)
        composeRule.onNodeWithTag("flow_map_canvas").assertIsDisplayed()
        composeRule.onNodeWithTag("flow_live_sound_objects_strip").assertIsDisplayed()
        composeRule.onNodeWithText("MOVIE 3D", substring = true).assertIsDisplayed()

        // Verify Vocal Center Protection kept Band 4 near-center during pure dialogue (no sideways vocal tear!)
        StudioEqPipeline.dispatchSynchronizedFlowTick(
            masterX = 0.50f,
            masterY = 0.50f,
            profile = vm.uiState.value.profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        val dlgL = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqLeft
        val dlgR = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqRight
        assertTrue(
            "Pure dialogue Band 4 L/R spread must be softly protected (got ${abs(dlgR[4] - dlgL[4])} dB)",
            abs(dlgR[4] - dlgL[4]) <= 4.2f
        )

        // Scene 3B: Action Explosion + Foley SFX + Atmos Debris PCM
        for (frame in 38 until 48) {
            val isExplosionHit = (frame % 2 == 0)
            val actionFft = synthesizePcmToVisualizerFft(
                frameIndex = frame,
                tones = if (isExplosionHit) {
                    listOf(55f to 0.98f, 2400f to 0.85f, 9200f to 0.72f)
                } else {
                    listOf(55f to 0.75f, 2400f to 0.18f, 9200f to 0.65f)
                },
                noiseAmp = 0.02f
            )
            telemetry.processFftFrameForTest(
                fft = actionFft,
                samplingRate = 48_000,
                nowMs = clockMs,
                nowUptimeMs = clockMs
            )
            clockMs += 55L
        }
        composeRule.waitForIdle()
        assertTrue("Movie LFE explosion must be decoded", decoder.getEstimate(InstrumentRole.KICK_DHOL_SUB).confidence >= 0.45f)
        assertTrue("Movie Atmos debris/air must be decoded", decoder.getEstimate(InstrumentRole.PERCUSSION_JHANJHAR_AIR).confidence >= 0.40f)

        // =========================================================================
        // STAGE 4: SWITCH WORLD GENRE PRESET LIVE DURING PLAYBACK + BYPASS + OFFLINE CHECK
        // =========================================================================
        composeRule.onNodeWithTag("nav_tab_dsp").performClick()
        composeRule.waitForIdle()
        val dspList = composeRule.onNodeWithTag("dsp_studio_screen").onChild()
        dspList.performScrollToKey("dsp_subtab_bar_item")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dsp_subtab_presets").performClick()
        composeRule.waitForIdle()
        dspList.performScrollToKey("presets_library")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preset_library_search_input").performTextInput("IMAX")
        composeRule.waitForIdle()
        dspList.performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_wg_imax_action_movie").assertIsDisplayed()
        composeRule.onNodeWithTag("preset_wg_imax_action_movie").performClick()
        composeRule.waitForIdle()
        assertEquals("IMAX Action Movie", vm.uiState.value.profile.profileName)
        assertEquals(MasterDspMode.CINEMA_SURROUND, vm.uiState.value.profile.masterDsp)
        assertEquals(SoundSeparationMode.CINEMA_SPATIAL, vm.uiState.value.soundSeparationMode)

        // Verify hardware DSP processed all live song + movie updates cleanly and manifest stays hardened
        assertTrue("Hardware DSP must have received live audio/EQ updates", StudioAudioRuntime.hardwareDsp.inPlaceUpdateCount >= 10)
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val perms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        assertFalse(perms.contains("android.permission.INTERNET"))
        assertFalse(perms.contains("android.permission.WAKE_LOCK"))
        assertFalse(perms.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        assertFalse(perms.contains("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"))
        assertTrue(WorldGenrePresetLibrary.allWorldPresets.size >= 200)
    }
}
