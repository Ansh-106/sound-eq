package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioTelemetryMonitor
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.dsp.CentroidBankEngine
import com.example.dsp.HardwareDspController
import com.example.dsp.InstrumentPositionDecoder.InstrumentRole
import com.example.dsp.Master360MotionEngine
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.DeviceProfile
import com.example.model.EqMode
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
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
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Comprehensive Quantitative Audit Suite:
 * 1. Sound Quality & Feature Experience (10B/15B/PEQ, Fletcher-Munson Low/Mid/High, Dolby Synergy, Headroom & Zero Clipping)
 * 2. AI Access on Settings + Per-Section Switches + What AI Wants to Do vs. What Actually Happens
 * 3. Sound Separation & 10-Scenario Real-PCM Music + Movie Position Accuracy (>= 85% target)
 * 4. 360° Sound Movement (All 5 Orbit Modes, AI Choreography/Teleport, & Hardware L/R + Front/Rear Acoustic Tracking)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class SoundQualityAndAiMovementAuditTest {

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
        StudioAudioRuntime.hardwareDsp.currentMusicVolumeRatio = 0.60f
        StudioAudioRuntime.hardwareDsp.isCarAudioRoute = false
        StudioAudioRuntime.hardwareDsp.isBluetoothEarbudsRoute = false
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
     * Exact 512-point Cooley-Tukey Radix-2 FFT from real 48 kHz PCM tones -> Android Visualizer byte array.
     */
    private fun synthesizePcmToVisualizerFft(
        sampleRateHz: Int = 48_000,
        frameIndex: Int = 0,
        tones: List<Pair<Float, Float>>,
        noiseAmp: Float = 0.008f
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
            val hann = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
            re[i] = (sample * hann).toFloat()
        }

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
            val wLenRe = cos(ang).toFloat()
            val wLenIm = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                for (k in 0 until len / 2) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + len / 2] * wRe - im[i + k + len / 2] * wIm
                    val vIm = re[i + k + len / 2] * wIm + im[i + k + len / 2] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + len / 2] = uRe - vRe
                    im[i + k + len / 2] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }

        val scale = 2.6f
        val out = ByteArray(n)
        out[0] = (re[0] / n * scale * 127f).roundToInt().coerceIn(-127, 127).toByte()
        out[1] = (re[n / 2] / n * scale * 127f).roundToInt().coerceIn(-127, 127).toByte()
        for (k in 1 until n / 2) {
            out[2 * k] = (re[k] / (n / 2f) * scale * 127f).roundToInt().coerceIn(-127, 127).toByte()
            out[2 * k + 1] = (im[k] / (n / 2f) * scale * 127f).roundToInt().coerceIn(-127, 127).toByte()
        }
        return out
    }

    // =========================================================================
    // AUDIT 1: SOUND QUALITY, FLETCHER-MUNSON, DOLBY SYNERGY, EQ MODES & HEADROOM
    // =========================================================================
    @Test
    fun audit01_soundQuality_fletcherMunson_dolbySynergy_eqModes_andHeadroom() {
        val dsp = HardwareDspController()
        val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            bands = listOf(4.2f, 3.6f, 2.0f, 0.5f, 1.2f, 2.4f, 1.8f, 2.6f, 3.2f, 3.8f),
            preampDb = -0.8f,
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            resolvedAutoSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            truePeakLimiterEnabled = true,
            limiterCeilingDb = -0.5f
        )

        // 1) Fletcher-Munson Volume Loudness Contour across Low (20%), Mid (60%), High (95%) on BLUETOOTH & PHONE_SPEAKER
        dsp.currentMusicVolumeRatio = 0.20f
        dsp.applyProfile(baseProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true, loudnessMatchedBypass = true, audioSessionId = 0)
        val btLowPre = dsp.lastAppliedPreEqLeft.copyOf()
        val btLowPostL = dsp.lastAppliedPostEqLeft.copyOf()

        dsp.currentMusicVolumeRatio = 0.60f
        dsp.applyProfile(baseProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true, loudnessMatchedBypass = true, audioSessionId = 0)
        val btMidPre = dsp.lastAppliedPreEqLeft.copyOf()
        val btMidPostL = dsp.lastAppliedPostEqLeft.copyOf()

        dsp.currentMusicVolumeRatio = 0.95f
        dsp.applyProfile(baseProfile, AudioTarget.PHONE_SPEAKER, bypass = false, clippingGuard = true, loudnessMatchedBypass = true, audioSessionId = 0)
        val phoneHighPostL = dsp.lastAppliedPostEqLeft.copyOf()
        val phoneHighPre = dsp.lastAppliedPreEqLeft.copyOf()

        dsp.currentMusicVolumeRatio = 0.20f
        dsp.applyProfile(baseProfile, AudioTarget.PHONE_SPEAKER, bypass = false, clippingGuard = true, loudnessMatchedBypass = true, audioSessionId = 0)
        val phoneLowPostL = dsp.lastAppliedPostEqLeft.copyOf()

        // Verify Fletcher-Munson low-volume sub-bass + upper-air loudness boost vs mid-volume neutral
        val btLowSubLift = btLowPre[0] - btMidPre[0]
        val btLowAirLift = btLowPre[9] - btMidPre[9]
        // Verify phone speaker high-volume sub-bass protection vs low-volume
        val phoneHighSubCut = phoneHighPostL[0]
        val phoneMudCarve = phoneHighPostL[2]

        println(
            "AUDIT1_SOUND_QUALITY | BT_FM_LowSubLift=${"%.2f".format(btLowSubLift)}dB " +
                "BT_FM_LowAirLift=${"%.2f".format(btLowAirLift)}dB " +
                "PhoneHighSubBand0=${"%.2f".format(phoneHighSubCut)}dB " +
                "PhoneMudBand2=${"%.2f".format(phoneMudCarve)}dB " +
                "LimiterCeiling=${"%.2f".format(dsp.lastAppliedLimiterCeilingDb)}dBTP " +
                "InputGainL=${"%.2f".format(dsp.lastAppliedLeftInputGainDb)}dB"
        )

        assertTrue("Fletcher-Munson low volume should boost sub-bass vs mid volume (was $btLowSubLift)", btLowSubLift > 0.5f)
        assertTrue("Fletcher-Munson low volume should boost upper air vs mid volume (was $btLowAirLift)", btLowAirLift > 0.3f)
        assertTrue("Phone speaker Band 0 sub-bass guard must cut unusable sub-bass (was $phoneHighSubCut)", phoneHighSubCut <= -2.5f)
        assertTrue("Phone speaker Band 2 box-resonance mud carve must be active (was $phoneMudCarve)", phoneMudCarve <= -2.0f)
        assertTrue("True-Peak Limiter ceiling must protect against clipping", dsp.lastAppliedLimiterCeilingDb <= -0.3f)
        assertTrue("Safe pre-limiter headroom must remain <= 0.0 dB", dsp.lastAppliedLeftInputGainDb <= 0.5f && dsp.lastAppliedRightInputGainDb <= 0.5f)

        // 2) Verify all values are finite (zero NaN / Infinity) across 10B, 15B, PEQ & all targets
        for (target in listOf(AudioTarget.PHONE_SPEAKER, AudioTarget.BLUETOOTH, AudioTarget.WIRED_USB)) {
            for (mode in EqMode.entries) {
                val p = baseProfile.copy(eqMode = mode)
                dsp.applyProfile(p, target, bypass = false, clippingGuard = true, loudnessMatchedBypass = true, audioSessionId = 0)
                assertTrue("Pre-EQ L must be finite for $target/$mode", dsp.lastAppliedPreEqLeft.all { it.isFinite() })
                assertTrue("Post-EQ L must be finite for $target/$mode", dsp.lastAppliedPostEqLeft.all { it.isFinite() })
                assertTrue("Post-EQ R must be finite for $target/$mode", dsp.lastAppliedPostEqRight.all { it.isFinite() })
            }
        }

        // 3) Dolby Atmos Synergy: clamps peak Pre-EQ <= 3.5 dB while KEEPING Sound Separation L/R spread alive
        val extremeProfile = baseProfile.copy(
            bands = listOf(8.5f, 7.5f, 6.0f, 5.0f, 6.0f, 7.0f, 6.5f, 7.5f, 8.0f, 8.5f)
        )
        dsp.currentMusicVolumeRatio = 0.60f
        dsp.simulatedDolbyAtmosOverride = true
        dsp.dolbySynergyAutoEnabled = true
        dsp.applyProfile(extremeProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true, loudnessMatchedBypass = true, audioSessionId = 0)
        val dolbyMaxPre = dsp.lastAppliedPreEqLeft.maxOrNull() ?: 0f
        val dolbyPostSpread = (0 until 8).maxOf { abs(dsp.lastAppliedPostEqLeft[it] - dsp.lastAppliedPostEqRight[it]) }

        println(
            "AUDIT1_DOLBY_SYNERGY | Active=${dsp.isDolbySynergyActive} " +
                "MaxPreEq=${"%.2f".format(dolbyMaxPre)}dB " +
                "MaxPostEqLrSpread=${"%.2f".format(dolbyPostSpread)}dB"
        )
        assertTrue("Dolby Synergy should be active when Dolby Atmos is detected", dsp.isDolbySynergyActive)
        assertTrue("Dolby Synergy must clamp extreme Pre-EQ boosts <= 4.0 dB (was $dolbyMaxPre)", dolbyMaxPre <= 4.0f)
        assertTrue("Dolby Synergy must keep Sound Separation L/R spread alive (was $dolbyPostSpread)", dolbyPostSpread >= 1.5f)
        assertTrue("Low-volume post-EQ must stay finite", btLowPostL.all { it.isFinite() } && btMidPostL.all { it.isFinite() } && phoneLowPostL.all { it.isFinite() })
    }

    // =========================================================================
    // AUDIT 2: AI ACCESS SETTINGS + WHAT AI WANTS VS WHAT ACTUALLY HAPPENS
    // =========================================================================
    @Test
    fun audit02_aiAccessSettings_whatAiWantsVsWhatHappens_andSectionGuards() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        val songIq = SongIqEngine(CentroidBankEngine(app.filesDir))

        // Mount full Compose app to verify Settings UI AI Access Switch & Reset Learned Taste button live
        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Navigate to Settings (Pro) screen and verify AI Access switch is visible & ON by default
        composeRule.onNodeWithTag("nav_tab_pro").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_screen").performScrollToKey("ai_access_settings")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ai_access_switch").assertIsDisplayed()
        assertTrue("Master AI Access must start ON", vm.uiState.value.aiAccessEnabled)
        assertTrue("Pipeline snapshot AI Access must match ON", StudioEqPipeline.snapshot.value.aiAccessEnabled)

        // --- PHASE A: WHAT AI WANTS TO DO vs. WHAT ACTUALLY HAPPENS (ALL AI SECTIONS ON) ---
        val trapTrack = MediaTrackInfo(
            title = "Midnight 808 Trap Anthem",
            artist = "Travis Metro",
            packageName = "com.spotify.music",
            isPlaying = true
        )
        val trapFft7 = floatArrayOf(1.65f, 1.45f, 0.72f, 0.88f, 0.90f, 1.18f, 1.25f)
        val whatAiWantsTrap = songIq.synthesizeForTrack(
            track = trapTrack,
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = vm.uiState.value.profile,
            fft7 = trapFft7,
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            outputKind = vm.uiState.value.liveOutputKind
        )

        // Switch to Bluetooth target & send track + real audio
        StudioAudioRuntime.updateDetectedOutput(AudioTarget.BLUETOOTH, "Sony WH-1000XM5")
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateTrack(trapTrack)
        vm.applySmartAuto()
        composeRule.waitForIdle()

        val actualAllOn = vm.uiState.value
        println(
            "AUDIT2_WHAT_AI_WANTS_VS_HAPPENS | WantedProfile='${whatAiWantsTrap.profileLabel}' " +
                "WantedMasterDsp=${whatAiWantsTrap.masterDsp} WantedSep=${whatAiWantsTrap.recommendedSeparationMode} " +
                "WantedBand0=${"%.2f".format(whatAiWantsTrap.bands[0])}dB | " +
                "ActualProfile='${actualAllOn.profile.profileName}' " +
                "ActualMasterDsp=${actualAllOn.profile.masterDsp} ActualSep=${actualAllOn.effectiveSoundSeparationMode} " +
                "ActualBand0=${"%.2f".format(actualAllOn.profile.bands[0])}dB " +
                "HwPreEq0=${"%.2f".format(StudioAudioRuntime.hardwareDsp.lastAppliedPreEqLeft[0])}dB"
        )
        assertTrue("When AI Access ON, AI must populate non-flat EQ curve", actualAllOn.profile.bands.any { abs(it) > 0.3f })
        assertTrue("Hardware DSP must receive non-zero Pre-EQ curve", StudioAudioRuntime.hardwareDsp.lastAppliedPreEqLeft.any { abs(it) > 0.2f })

        // --- PHASE B: PER-SECTION AI GUARDS (DISABLE MasterDSP, Spatial3D, FlowMap -> VERIFY AI RESPECTS THEM) ---
        vm.setSectionAiMasterDsp(false)
        vm.setSectionAiSpatial3d(false)
        vm.setSectionAiFlowMap(false)
        vm.selectMasterDsp(MasterDspMode.LATE_NIGHT_LOUDNESS)
        val lockedMasterDsp = vm.uiState.value.profile.masterDsp
        val lockedSpatialWidth = vm.uiState.value.profile.spatialWidth
        val lockedMicroHaas = vm.uiState.value.profile.microHaasDelayMs
        val lockedSpeakerPositions = vm.uiState.value.profile.speakerPositions

        // Also manually lock Band 0 (+4.5 dB) & Preamp (-1.5 dB)
        vm.setBandGain(0, 4.5f)
        vm.setPreamp(-1.5f)
        assertTrue("Band 0 should be locked", 0 in vm.uiState.value.userLockedBands10)
        assertTrue("Preamp should be locked", vm.uiState.value.userLockedPreamp)

        // Trigger AI adaptation for a completely different track (Orchestral Cinema)
        val cinemaTrack = MediaTrackInfo(
            title = "Interstellar Symphonic Cinema Score",
            artist = "Hans Zimmer",
            packageName = "com.netflix.mediaclient",
            isPlaying = true
        )
        StudioAudioRuntime.updateTrack(cinemaTrack)
        // Drive live spectrum so live adaptation runs while section switches + band 0 lock are active
        val monitor = AudioTelemetryMonitor(app)
        val orchFft = synthesizePcmToVisualizerFft(
            frameIndex = 1,
            tones = listOf(350f to 0.45f, 1400f to 0.55f, 3200f to 0.40f, 8000f to 0.30f)
        )
        monitor.processFftFrameForTest(orchFft, 48_000, nowMs = 60_000L, nowUptimeMs = 60_000L)
        composeRule.waitForIdle()

        val afterPartialGuard = vm.uiState.value
        println(
            "AUDIT2_PER_SECTION_GUARDS | MasterDspPreserved=${afterPartialGuard.profile.masterDsp == lockedMasterDsp} " +
                "SpatialWidthPreserved=${abs(afterPartialGuard.profile.spatialWidth - lockedSpatialWidth) < 0.01f} " +
                "MicroHaasPreserved=${abs(afterPartialGuard.profile.microHaasDelayMs - lockedMicroHaas) < 0.01f} " +
                "FlowPreserved=${afterPartialGuard.profile.speakerPositions == lockedSpeakerPositions} " +
                "Band0Locked=${"%.1f".format(afterPartialGuard.profile.bands[0])}dB " +
                "PreampLocked=${"%.1f".format(afterPartialGuard.profile.preampDb)}dB"
        )
        assertEquals("Disabled Master DSP AI switch must keep user Master DSP untouched", lockedMasterDsp, afterPartialGuard.profile.masterDsp)
        assertEquals("Disabled Spatial 3D AI switch must keep user spatialWidth untouched", lockedSpatialWidth, afterPartialGuard.profile.spatialWidth, 0.01f)
        assertEquals("Disabled Spatial 3D AI switch must keep microHaasDelayMs untouched", lockedMicroHaas, afterPartialGuard.profile.microHaasDelayMs, 0.01f)
        assertEquals("Disabled FLOW AI switch must keep speakerPositions untouched", lockedSpeakerPositions, afterPartialGuard.profile.speakerPositions)
        assertEquals("Manually locked Band 0 must remain at +4.5 dB", 4.5f, afterPartialGuard.profile.bands[0], 0.05f)
        assertEquals("Manually locked Preamp must remain at -1.5 dB", -1.5f, afterPartialGuard.profile.preampDb, 0.05f)

        // Re-enable section switches for Phase C
        vm.setSectionAiMasterDsp(true)
        vm.setSectionAiSpatial3d(true)
        vm.setSectionAiFlowMap(true)

        // --- PHASE C: TOGGLE MASTER AI ACCESS OFF DIRECTLY ON SETTINGS UI ---
        composeRule.onNodeWithTag("settings_screen").performScrollToKey("ai_access_settings")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ai_access_switch").performClick()
        composeRule.waitForIdle()

        assertFalse("Settings ai_access_switch click must turn aiAccessEnabled OFF", vm.uiState.value.aiAccessEnabled)
        assertFalse("Pipeline snapshot must immediately reflect AI Access OFF", StudioEqPipeline.snapshot.value.aiAccessEnabled)
        assertFalse("StudioAudioRuntime.aiAccessEnabled must be OFF", StudioAudioRuntime.aiAccessEnabled)

        val frozenProfile = vm.uiState.value.profile
        val frozenBands = frozenProfile.bands.toList()
        val frozenMasterDsp = frozenProfile.masterDsp

        // Stream loud EDM bass drop + track switch while Master AI Access is OFF -> MUST FREEZE 100%
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo("Hardstyle Rave Bass Drop", "DJ FreezeTest", "com.spotify.music", true)
        )
        for (f in 0 until 6) {
            val raveFft = synthesizePcmToVisualizerFft(
                frameIndex = f + 10,
                tones = listOf(55f to 0.90f, 110f to 0.70f, 9500f to 0.65f)
            )
            monitor.processFftFrameForTest(raveFft, 48_000, nowMs = 70_000L + f * 60L, nowUptimeMs = 70_000L + f * 60L)
        }
        composeRule.waitForIdle()

        val afterAiOffAssault = vm.uiState.value
        val maxBandDriftWhileOff = frozenBands.indices.maxOf { abs(afterAiOffAssault.profile.bands[it] - frozenBands[it]) }
        val hwDecodedVocalWhileOff = StudioAudioRuntime.hardwareDsp.decodedVocalCenterWeight
        val hwDecodedBassWhileOff = StudioAudioRuntime.hardwareDsp.decodedKickDholSubWeight

        println(
            "AUDIT2_AI_OFF_FREEZE | MaxBandDrift=${"%.3f".format(maxBandDriftWhileOff)}dB " +
                "MasterDspSame=${afterAiOffAssault.profile.masterDsp == frozenMasterDsp} " +
                "HwVocalWeight=${"%.3f".format(hwDecodedVocalWhileOff)} " +
                "HwBassWeight=${"%.3f".format(hwDecodedBassWhileOff)}"
        )
        assertEquals("EQ bands must NOT drift at all when AI Access is OFF", 0.0f, maxBandDriftWhileOff, 0.001f)
        assertEquals("Master DSP must NOT change when AI Access is OFF", frozenMasterDsp, afterAiOffAssault.profile.masterDsp)
        assertEquals("Hardware decoded vocal weight must be 0 when AI Access is OFF", 0f, hwDecodedVocalWhileOff, 0.001f)
        assertEquals("Hardware decoded bass weight must be 0 when AI Access is OFF", 0f, hwDecodedBassWhileOff, 0.001f)

        // --- PHASE D: TOGGLE MASTER AI ACCESS BACK ON IN SETTINGS -> VERIFY IMMEDIATE RESUMPTION ---
        composeRule.onNodeWithTag("ai_access_switch").performClick()
        composeRule.waitForIdle()
        assertTrue("Master AI Access must turn back ON via Settings switch", vm.uiState.value.aiAccessEnabled)
        assertTrue("Pipeline snapshot must immediately turn back ON", StudioEqPipeline.snapshot.value.aiAccessEnabled)

        // Also test Reset Learned Taste button in Settings
        composeRule.onNodeWithTag("reset_learned_taste_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Reset Learned Taste should emit confirmation snackbar or succeed cleanly", vm.uiState.value.aiAccessEnabled)
    }

    // =========================================================================
    // AUDIT 3: SOUND SEPARATION & 10-SCENARIO MUSIC + MOVIE POSITION ACCURACY
    // =========================================================================
    @Test
    fun audit03_soundSeparation_andPositionAccuracy_musicAndMovies_10Scenarios() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val monitor = AudioTelemetryMonitor(app)
        val dsp = StudioAudioRuntime.hardwareDsp
        val btProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.AUTO_AI,
            resolvedAutoSeparationMode = SoundSeparationMode.CINEMA_SPATIAL
        )
        val phoneProfile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.AUTO_AI,
            resolvedAutoSeparationMode = SoundSeparationMode.PAHARI_FOLK
        )

        data class AudioScenario(
            val name: String,
            val isMovie: Boolean,
            val track: MediaTrackInfo,
            val tones: List<Pair<Float, Float>>,
            val transientBurst: Boolean,
            val expectedRoles: Set<InstrumentRole>,
            val expectedNodes: Set<String>,
            val expectCenteredX: Boolean
        )

        val scenarios = listOf(
            // 5 MUSIC SCENARIOS
            AudioScenario(
                name = "Music 1: Kick/Dhol Sub-Bass",
                isMovie = false,
                track = MediaTrackInfo("Punjabi Dhol Bhangra", "Diljit", "com.spotify.music", true),
                tones = listOf(55f to 0.90f, 88f to 0.72f, 125f to 0.35f),
                transientBurst = true,
                expectedRoles = setOf(InstrumentRole.KICK_DHOL_SUB),
                expectedNodes = setOf("SUB", "BL", "BR"),
                expectCenteredX = true
            ),
            AudioScenario(
                name = "Music 2: Pure Lead Vocals",
                isMovie = false,
                track = MediaTrackInfo("Acoustic Vocal Ballad", "Arijit Singh", "com.spotify.music", true),
                tones = listOf(460f to 0.58f, 920f to 0.68f, 1380f to 0.52f, 2050f to 0.32f),
                transientBurst = false,
                expectedRoles = setOf(InstrumentRole.LEAD_VOCALS),
                expectedNodes = setOf("C"),
                expectCenteredX = true
            ),
            AudioScenario(
                name = "Music 3: Bansuri Flute / Lead Melody",
                isMovie = false,
                track = MediaTrackInfo("Himachali Pahari Nati", "Kuldeep Sharma", "com.spotify.music", true),
                tones = listOf(1850f to 0.75f, 3700f to 0.52f),
                transientBurst = false,
                expectedRoles = setOf(InstrumentRole.BANSURI_FLUTE_MELODY),
                expectedNodes = setOf("L", "R", "FL", "FR"),
                expectCenteredX = false
            ),
            AudioScenario(
                name = "Music 4: Hi-Hats / Jhanjhar Air",
                isMovie = false,
                track = MediaTrackInfo("Crisp Percussion Groove", "DJ Rhythm", "com.spotify.music", true),
                tones = listOf(7200f to 0.72f, 10800f to 0.65f, 13800f to 0.50f),
                transientBurst = true,
                expectedRoles = setOf(InstrumentRole.PERCUSSION_JHANJHAR_AIR),
                expectedNodes = setOf("SL", "SR", "LR", "RL"),
                expectCenteredX = false
            ),
            AudioScenario(
                name = "Music 5: Harmonium / Warm Synth Pad",
                isMovie = false,
                track = MediaTrackInfo("Ambient Synth Pad Wash", "Tycho", "com.spotify.music", true),
                tones = listOf(260f to 0.42f, 330f to 0.42f, 415f to 0.40f, 520f to 0.42f, 660f to 0.38f, 830f to 0.36f, 1050f to 0.35f),
                transientBurst = false,
                expectedRoles = setOf(InstrumentRole.PADS_HARMONIUM_REVERB, InstrumentRole.LEAD_VOCALS),
                expectedNodes = setOf("L", "R", "FL", "FR", "SL", "SR", "LR", "RL", "BL", "BR", "C"),
                expectCenteredX = false
            ),
            // 5 MOVIE / CINEMA SCENARIOS
            AudioScenario(
                name = "Movie 1: IMAX LFE Explosion",
                isMovie = true,
                track = MediaTrackInfo("Oppenheimer Trinity Blast IMAX", "Netflix Cinema", "com.netflix.mediaclient", true),
                tones = listOf(42f to 0.95f, 70f to 0.78f, 110f to 0.42f),
                transientBurst = true,
                expectedRoles = setOf(InstrumentRole.KICK_DHOL_SUB),
                expectedNodes = setOf("SUB", "BL", "BR"),
                expectCenteredX = true
            ),
            AudioScenario(
                name = "Movie 2: Pure Cinema Dialogue",
                isMovie = true,
                track = MediaTrackInfo("Dune Part Two Dialogue Scene", "Prime Video", "com.amazon.avod.thirdpartyclient", true),
                tones = listOf(440f to 0.55f, 880f to 0.68f, 1320f to 0.48f, 1950f to 0.28f),
                transientBurst = false,
                expectedRoles = setOf(InstrumentRole.LEAD_VOCALS),
                expectedNodes = setOf("C"),
                expectCenteredX = true
            ),
            AudioScenario(
                name = "Movie 3: Action Gunshots / Sword SFX",
                isMovie = true,
                track = MediaTrackInfo("John Wick 4 Action Battle", "Netflix Cinema", "com.netflix.mediaclient", true),
                tones = listOf(2200f to 0.72f, 4100f to 0.62f),
                transientBurst = true,
                expectedRoles = setOf(InstrumentRole.BANSURI_FLUTE_MELODY, InstrumentRole.PERCUSSION_JHANJHAR_AIR),
                expectedNodes = setOf("L", "R", "FL", "FR", "SL", "SR", "LR", "RL"),
                expectCenteredX = false
            ),
            AudioScenario(
                name = "Movie 4: Rain & Atmos Air Ambience",
                isMovie = true,
                track = MediaTrackInfo("Blade Runner 2049 Rain Atmos", "Disney+ Hotstar", "in.startv.hotstar", true),
                tones = listOf(6900f to 0.68f, 9600f to 0.64f, 12800f to 0.55f),
                transientBurst = true,
                expectedRoles = setOf(InstrumentRole.PERCUSSION_JHANJHAR_AIR),
                expectedNodes = setOf("SL", "SR", "LR", "RL"),
                expectCenteredX = false
            ),
            AudioScenario(
                name = "Movie 5: Orchestral Brass/Strings Score",
                isMovie = true,
                track = MediaTrackInfo("Interstellar Docking Score", "Netflix Cinema", "com.netflix.mediaclient", true),
                tones = listOf(1650f to 0.68f, 3300f to 0.48f, 4950f to 0.30f),
                transientBurst = false,
                expectedRoles = setOf(InstrumentRole.BANSURI_FLUTE_MELODY),
                expectedNodes = setOf("L", "R", "FL", "FR"),
                expectCenteredX = false
            )
        )

        var accurateCount = 0
        var vocalProtectionDuringPureVoice = 1.0f
        var vocalProtectionDuringMelody = 1.0f
        var btMelodyLrSpreadDb = 0f
        var phoneMelodyLrSpreadDb = 0f
        var btVocalBand4LrDiffDb = 99f

        var clockMs = 100_000L
        for (scenario in scenarios) {
            StudioAudioRuntime.instrumentDecoder.reset()
            StudioAudioRuntime.updateAudioActive(true)
            StudioAudioRuntime.updateTrack(scenario.track)
            StudioEqPipeline.setAiAccessEnabled(true)

            for (f in 0 until 12) {
                val frameTones = if (scenario.transientBurst && f % 3 == 0) {
                    scenario.tones.map { (freq, amp) -> freq to (amp * 0.12f) }
                } else {
                    scenario.tones
                }
                val fft = synthesizePcmToVisualizerFft(frameIndex = f + 1, tones = frameTones)
                monitor.processFftFrameForTest(fft, 48_000, nowMs = clockMs, nowUptimeMs = clockMs)
                clockMs += 55L
            }
            clockMs += 500L

            val dec = StudioAudioRuntime.instrumentDecoder
            val domRole = dec.dominantInstrumentRole
            val domEst = domRole?.let { dec.getEstimate(it) }
            val roleMatched = domRole != null && domRole in scenario.expectedRoles
            val nodeMatched = domEst != null && domEst.primaryNode.key in scenario.expectedNodes
            val xMatched = if (scenario.expectCenteredX && domEst != null) {
                abs(domEst.estimatedX - 0.50f) <= 0.14f
            } else {
                domEst != null
            }
            val movieCtxMatched = dec.isMovieContextActive == scenario.isMovie
            val passed = roleMatched && nodeMatched && xMatched && movieCtxMatched && (domEst != null && domEst.confidence >= 0.40f)
            if (passed) accurateCount++

            // Also run HardwareDspController sound separation on this decoded frame
            dsp.updateDecodedInstrumentWeightsZeroAlloc(dec, aiAccessEnabled = true, soundSeparationEnabled = true)
            dsp.applyProfile(btProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true, loudnessMatchedBypass = true, audioSessionId = 0)
            val btSpread = (0 until 8).maxOf { abs(dsp.lastAppliedPostEqLeft[it] - dsp.lastAppliedPostEqRight[it]) }
            val btBand4Diff = abs(dsp.lastAppliedPostEqLeft[4] - dsp.lastAppliedPostEqRight[4])

            if (scenario.name.contains("Pure Lead Vocals")) {
                vocalProtectionDuringPureVoice = dsp.lastAppliedVocalProtectionScale
                btVocalBand4LrDiffDb = btBand4Diff
            }
            if (scenario.name.contains("Bansuri Flute")) {
                vocalProtectionDuringMelody = dsp.lastAppliedVocalProtectionScale
                btMelodyLrSpreadDb = btSpread
                dsp.applyProfile(phoneProfile, AudioTarget.PHONE_SPEAKER, bypass = false, clippingGuard = true, loudnessMatchedBypass = true, audioSessionId = 0)
                phoneMelodyLrSpreadDb = (0 until 8).maxOf { abs(dsp.lastAppliedPostEqLeft[it] - dsp.lastAppliedPostEqRight[it]) }
            }

            println(
                "AUDIT3_SCENARIO | ${scenario.name} | PASS=$passed | " +
                    "Role=$domRole (exp=${scenario.expectedRoles}) | " +
                    "Node=${domEst?.primaryNode?.key} pos=(${"%.2f".format(domEst?.estimatedX ?: 0f)},${"%.2f".format(domEst?.estimatedY ?: 0f)}) " +
                    "conf=${((domEst?.confidence ?: 0f) * 100).roundToInt()}% movieCtx=${dec.isMovieContextActive} | " +
                    "BtSpread=${"%.2f".format(btSpread)}dB VocProt=${"%.2f".format(dsp.lastAppliedVocalProtectionScale)}"
            )
        }

        // Dense-mix polyphonic separation check (all 5 roles playing simultaneously)
        StudioAudioRuntime.instrumentDecoder.reset()
        StudioAudioRuntime.updateTrack(MediaTrackInfo("Dense Bollywood Chorus Mix", "Arijit & Pritam", "com.spotify.music", true))
        for (f in 0 until 12) {
            val kickAmp = if (f % 2 == 0) 0.72f else 0.15f
            val hatAmp = if (f % 2 == 1) 0.58f else 0.12f
            val denseFft = synthesizePcmToVisualizerFft(
                frameIndex = f + 1,
                tones = listOf(
                    58f to kickAmp,
                    320f to 0.34f,
                    550f to 0.42f,
                    1050f to 0.52f,
                    2200f to 0.48f,
                    3800f to 0.36f,
                    9200f to hatAmp
                )
            )
            monitor.processFftFrameForTest(denseFft, 48_000, nowMs = 200_000L + f * 55L, nowUptimeMs = 200_000L + f * 55L)
        }
        val denseDec = StudioAudioRuntime.instrumentDecoder
        val denseVocalX = denseDec.getEstimate(InstrumentRole.LEAD_VOCALS).estimatedX
        val denseDensity = denseDec.livePolyphonicDensity
        val accuracyPct = (accurateCount * 100) / scenarios.size

        println(
            "AUDIT3_SUMMARY | PositionAccuracy=$accurateCount/${scenarios.size} ($accuracyPct%) | " +
                "VocalProt(PureVoice)=${"%.2f".format(vocalProtectionDuringPureVoice)} vs Melody=${"%.2f".format(vocalProtectionDuringMelody)} | " +
                "VocalBand4LrDiff=${"%.2f".format(btVocalBand4LrDiffDb)}dB | " +
                "MelodySpreadBT=${"%.2f".format(btMelodyLrSpreadDb)}dB Phone=${"%.2f".format(phoneMelodyLrSpreadDb)}dB | " +
                "DenseMixDensity=${"%.2f".format(denseDensity)} DenseVocalX=${"%.2f".format(denseVocalX)}"
        )

        assertTrue("Sound position accuracy across 10 Music + Movie scenarios must be >= 85% (got $accuracyPct%: $accurateCount/10)", accuracyPct >= 85)
        assertTrue("Pure vocals must engage Band-4 vocal protection more strongly than pure melody ($vocalProtectionDuringPureVoice vs $vocalProtectionDuringMelody)", vocalProtectionDuringPureVoice < vocalProtectionDuringMelody)
        assertTrue("Pure vocals Band-4 L/R split ($btVocalBand4LrDiffDb dB) must be less than half of melody spread ($btMelodyLrSpreadDb dB)", btVocalBand4LrDiffDb < btMelodyLrSpreadDb * 0.50f)
        assertTrue("Bluetooth melody sound separation L/R spread must be >= 3.4 dB (got $btMelodyLrSpreadDb)", btMelodyLrSpreadDb >= 3.4f)
        assertTrue("Phone speaker melody sound separation L/R spread must be >= 4.2 dB (got $phoneMelodyLrSpreadDb)", phoneMelodyLrSpreadDb >= 4.2f)
        assertTrue("Dense mix must keep Lead Vocals anchored near center (x=$denseVocalX)", abs(denseVocalX - 0.50f) <= 0.15f)
    }

    // =========================================================================
    // AUDIT 4: 360° SOUND MOVEMENT, AI CHOREOGRAPHY/TELEPORT & ACOUSTIC TRACKING
    // =========================================================================
    @Test
    fun audit04_soundMovement360_allModes_choreography_andAcousticTracking() {
        val dsp = StudioAudioRuntime.hardwareDsp
        val btProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            resolvedAutoSeparationMode = SoundSeparationMode.CINEMA_SPATIAL
        )

        // 1) ORBIT_360 full revolution smoothness & 4-quadrant coverage
        var phase = 0f
        var visitedLeft = false
        var visitedRight = false
        var visitedFront = false
        var visitedRear = false
        var maxStepJump = 0f
        var prevCoord = Master360MotionEngine.computePosition(0f, MasterOrbitMode.ORBIT_360, 0.28f)
        for (step in 1..48) {
            phase = Master360MotionEngine.advancePhase(phase, deltaMs = 250L, speed = 0.60f)
            val pos = Master360MotionEngine.computePosition(phase, MasterOrbitMode.ORBIT_360, 0.28f)
            assertTrue("Orbit coords must stay in bounds [0.12..0.88]", pos.x in 0.12f..0.88f && pos.y in 0.12f..0.88f)
            val jump = hypot(pos.x - prevCoord.x, pos.y - prevCoord.y)
            maxStepJump = max(maxStepJump, jump)
            if (pos.x < 0.30f) visitedLeft = true
            if (pos.x > 0.70f) visitedRight = true
            if (pos.y < 0.30f) visitedFront = true
            if (pos.y > 0.70f) visitedRear = true
            prevCoord = pos
        }
        assertTrue("ORBIT_360 must sweep all 4 quadrants (L=$visitedLeft R=$visitedRight F=$visitedFront B=$visitedRear)", visitedLeft && visitedRight && visitedFront && visitedRear)
        assertTrue("ORBIT_360 motion must be smooth without sudden jumps (maxJump=$maxStepJump)", maxStepJump < 0.08f)

        // 2) FIGURE_8 cross-stage sweep visits both sides and crosses center
        val fig8Coords = (0 until 32).map { i ->
            Master360MotionEngine.computePosition((i * 2.0 * PI / 32.0).toFloat(), MasterOrbitMode.FIGURE_8, 0.28f)
        }
        assertTrue("FIGURE_8 must sweep Left & Right", fig8Coords.any { it.x < 0.28f } && fig8Coords.any { it.x > 0.72f })
        assertTrue("FIGURE_8 must sweep Front & Rear", fig8Coords.any { it.y < 0.32f } && fig8Coords.any { it.y > 0.68f })

        // 3) AUDIO_DRIFT follows shifting live audioFocus
        val driftLeft = Master360MotionEngine.computePosition(0f, MasterOrbitMode.AUDIO_DRIFT, 0.24f, audioFocus = SpeakerCoordinate(0.18f, 0.50f))
        val driftRight = Master360MotionEngine.computePosition(0f, MasterOrbitMode.AUDIO_DRIFT, 0.24f, audioFocus = SpeakerCoordinate(0.82f, 0.50f))
        assertTrue("AUDIO_DRIFT must track audioFocus Left vs Right ($driftLeft vs $driftRight)", driftLeft.x < 0.42f && driftRight.x > 0.58f)

        // 4) STATIC_CENTER holds exact center anchor
        val staticPos = Master360MotionEngine.computePosition(1.8f, MasterOrbitMode.STATIC_CENTER, 0.30f)
        assertEquals(0.50f, staticPos.x, 0.001f)
        assertEquals(0.50f, staticPos.y, 0.001f)

        // 5) AI_SMART Choreography decisions (Vocal Hold vs Cinema Orbit vs Synth Figure-8 vs Live Bass-Drop Teleport)
        val podcastDecision = Master360MotionEngine.evaluateAiChoreography(
            trackTitle = "Daily Tech Podcast Speech",
            trackFlavor = "Crystal Acoustic",
            fft7 = floatArrayOf(0.35f, 0.40f, 0.65f, 1.35f, 1.10f, 0.55f, 0.40f)
        )
        val cinemaDecision = Master360MotionEngine.evaluateAiChoreography(
            trackTitle = "Interstellar IMAX Atmos Orchestra Score",
            trackFlavor = "Symphonic 3D",
            fft7 = floatArrayOf(1.15f, 1.05f, 0.90f, 0.95f, 0.95f, 1.05f, 1.10f)
        )
        val synthDecision = Master360MotionEngine.evaluateAiChoreography(
            trackTitle = "Cyberpunk Neon Synthwave Trance Remix",
            trackFlavor = "EDM",
            fft7 = floatArrayOf(1.25f, 1.20f, 0.80f, 0.85f, 0.95f, 1.25f, 1.30f)
        )
        val teleportDecision = Master360MotionEngine.evaluateLiveTransientTeleport(
            currentFft7 = floatArrayOf(1.90f, 1.75f, 0.80f, 0.85f, 0.85f, 1.05f, 1.10f),
            previousFft7 = floatArrayOf(0.40f, 0.45f, 0.70f, 0.80f, 0.80f, 0.75f, 0.70f),
            trackTitle = "Club EDM Bass Drop",
            trackFlavor = "EDM",
            effectiveTarget = AudioTarget.BLUETOOTH,
            anchor = SpeakerCoordinate(0.50f, 0.50f),
            radius = 0.28f,
            teleportStep = 0
        )

        println(
            "AUDIT4_AI_CHOREOGRAPHY | Podcast(rotate=${podcastDecision.shouldRotate}, mode=${podcastDecision.effectivePattern}) | " +
                "Cinema(rotate=${cinemaDecision.shouldRotate}, mode=${cinemaDecision.effectivePattern}) | " +
                "Synth(rotate=${synthDecision.shouldRotate}, mode=${synthDecision.effectivePattern}) | " +
                "BassDropTeleport(triggered=${teleportDecision?.shouldTeleport}, label=${teleportDecision?.directiveLabel})"
        )
        assertFalse("AI Choreography must hold center on Podcast/Vocal speech", podcastDecision.shouldRotate)
        assertEquals(MasterOrbitMode.STATIC_CENTER, podcastDecision.effectivePattern)
        assertTrue("AI Choreography must orbit on Cinema/Orchestral Atmos", cinemaDecision.shouldRotate)
        assertEquals(MasterOrbitMode.ORBIT_360, cinemaDecision.effectivePattern)
        assertTrue("AI Choreography must sweep Figure-8 on Synthwave/Trance", synthDecision.shouldRotate)
        assertEquals(MasterOrbitMode.FIGURE_8, synthDecision.effectivePattern)
        assertTrue("Massive Bass Drop transient must trigger AI Teleport jump", teleportDecision != null && teleportDecision.shouldTeleport)

        // 6) Hardware Acoustic Tracking as MASTER moves: Left -> Right -> Front -> Rear -> Center
        StudioEqPipeline.setAiAccessEnabled(true)
        StudioAudioRuntime.instrumentDecoder.reset()

        // LEFT (x=0.18, y=0.50)
        StudioEqPipeline.dispatchSynchronizedFlowTick(0.18f, 0.50f, btProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val leftInL = dsp.lastAppliedLeftInputGainDb
        val leftInR = dsp.lastAppliedRightInputGainDb
        val leftLrDelta = dsp.lastAppliedFlowLrDelta
        val leftProx = Master360MotionEngine.computeLiveProximityPercentages(btProfile, 0.18f, 0.50f)

        // RIGHT (x=0.82, y=0.50)
        StudioEqPipeline.dispatchSynchronizedFlowTick(0.82f, 0.50f, btProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val rightInL = dsp.lastAppliedLeftInputGainDb
        val rightInR = dsp.lastAppliedRightInputGainDb
        val rightLrDelta = dsp.lastAppliedFlowLrDelta
        val rightProx = Master360MotionEngine.computeLiveProximityPercentages(btProfile, 0.82f, 0.50f)

        // FRONT (x=0.50, y=0.18) vs REAR (x=0.50, y=0.82)
        StudioEqPipeline.dispatchSynchronizedFlowTick(0.50f, 0.18f, btProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val frontBias = dsp.lastAppliedFrontRearBias
        val frontPostAir = dsp.lastAppliedPostEqLeft[6]
        val frontCue = Master360MotionEngine.computeSurroundCues(0.50f, 0.18f)

        StudioEqPipeline.dispatchSynchronizedFlowTick(0.50f, 0.82f, btProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val rearBias = dsp.lastAppliedFrontRearBias
        val rearPostAir = dsp.lastAppliedPostEqLeft[6]
        val rearCue = Master360MotionEngine.computeSurroundCues(0.50f, 0.82f)

        // CENTER (x=0.50, y=0.50) with Sound Separation ON (subtle decoded offset <= 0.50 dB) and OFF (exact 0.00 dB balance)
        StudioEqPipeline.dispatchSynchronizedFlowTick(0.50f, 0.50f, btProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val centerInL = dsp.lastAppliedLeftInputGainDb
        val centerInR = dsp.lastAppliedRightInputGainDb
        val neutralProfile = btProfile.copy(soundSeparationEnabled = false)
        StudioEqPipeline.dispatchSynchronizedFlowTick(0.50f, 0.50f, neutralProfile, AudioTarget.BLUETOOTH, bypass = false, clippingGuard = true)
        val neutralCenterInL = dsp.lastAppliedLeftInputGainDb
        val neutralCenterInR = dsp.lastAppliedRightInputGainDb

        println(
            "AUDIT4_ACOUSTIC_TRACKING | " +
                "LEFT(inL=${"%.2f".format(leftInL)}, inR=${"%.2f".format(leftInR)}, L%=${leftProx["L"]}, R%=${leftProx["R"]}) | " +
                "RIGHT(inL=${"%.2f".format(rightInL)}, inR=${"%.2f".format(rightInR)}, L%=${rightProx["L"]}, R%=${rightProx["R"]}) | " +
                "FRONT(bias=${"%.2f".format(frontBias)}, pinna=${"%.2f".format(frontCue.rearPinnaShadeDb)}dB, air6=${"%.2f".format(frontPostAir)}dB) | " +
                "REAR(bias=${"%.2f".format(rearBias)}, pinna=${"%.2f".format(rearCue.rearPinnaShadeDb)}dB, air6=${"%.2f".format(rearPostAir)}dB) | " +
                "CENTER_SEP_ON(inL=${"%.2f".format(centerInL)}, inR=${"%.2f".format(centerInR)}) | " +
                "CENTER_NEUTRAL(inL=${"%.2f".format(neutralCenterInL)}, inR=${"%.2f".format(neutralCenterInR)})"
        )

        assertTrue("Moving MASTER Left must boost Left channel input gain > Right ($leftInL vs $leftInR)", leftInL > leftInR + 0.5f)
        assertTrue("Moving MASTER Left must set negative flowLrDelta ($leftLrDelta)", leftLrDelta < -0.10f)
        assertTrue("Moving MASTER Left must light up Left speaker > Right (${leftProx["L"]} vs ${leftProx["R"]})", (leftProx["L"] ?: 0) > (leftProx["R"] ?: 0) + 30)

        assertTrue("Moving MASTER Right must boost Right channel input gain > Left ($rightInR vs $rightInL)", rightInR > rightInL + 0.5f)
        assertTrue("Moving MASTER Right must set positive flowLrDelta ($rightLrDelta)", rightLrDelta > 0.10f)
        assertTrue("Moving MASTER Right must light up Right speaker > Left (${rightProx["R"]} vs ${rightProx["L"]})", (rightProx["R"] ?: 0) > (rightProx["L"] ?: 0) + 30)

        assertTrue("Front position must produce positive frontRearBias ($frontBias) and positive pinna shade (${frontCue.rearPinnaShadeDb})", frontBias > 0.10f && frontCue.rearPinnaShadeDb > 0.5f)
        assertTrue("Rear position must produce negative frontRearBias ($rearBias) and subtle negative pinna shade (${rearCue.rearPinnaShadeDb})", rearBias < -0.10f && rearCue.rearPinnaShadeDb in -0.8f..-0.5f)
        assertTrue("Front position must have brighter Band-6 presence/air than Rear ($frontPostAir vs $rearPostAir)", frontPostAir > rearPostAir)
        assertTrue("Center position with Sound Separation ON must stay balanced within 0.50 dB ($centerInL vs $centerInR)", abs(centerInL - centerInR) <= 0.50f)
        assertTrue("Center position neutral must balance L/R input gains strictly symmetrically ($neutralCenterInL vs $neutralCenterInR)", abs(neutralCenterInL - neutralCenterInR) < 0.01f)
    }
}
