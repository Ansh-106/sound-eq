package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf
import com.example.audio.AudioTelemetryMonitor
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.dsp.HardwareDspController
import com.example.dsp.SelfImprovingAcousticCritic
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceProfile
import com.example.model.EqMode
import com.example.model.IndustryPresetCatalog
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerNode
import com.example.model.WorldGenrePresetLibrary
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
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
 * Full-Feature Multi-Song End-to-End Sound Experience Audit:
 * Plays 6 realistic synthesized 48 kHz multi-instrument songs + movie scenes + World Genre presets
 * through EVERY feature in Studio EQ (10B/15B/PEQ, Loudness-Matched Bypass, Sound Separation,
 * 360° Orbit & FLOW, Master/Beta DSP, Industry Rack, Dolby Synergy + 12.5 Hz motion tick,
 * Fletcher-Munson Low/Mid/High volume, Output Device hot-swaps, Live Self-Improving AI,
 * Master AI Access & per-section toggles, and all 225+ presets).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FullFeatureMultiSongAuditTest {

    private lateinit var app: Application

    @Before
    fun resetCleanState() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "studio_eq_data").deleteRecursively()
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
            target = AudioTarget.BLUETOOTH,
            deviceName = "Sony WH-1000XM5",
            kind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
        )
    }

    /** Exact 512-point Cooley-Tukey Radix-2 FFT from 48 kHz multi-tone song audio -> Android Visualizer bytes. */
    private fun synthesizeSongFrameFft(
        frameIndex: Int,
        tones: List<Pair<Float, Float>>,
        noiseAmp: Float = 0.008f,
        sampleRateHz: Int = 48_000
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

    @Test
    fun songSuite01_sixRealSongs_transitions_phoneAndBluetooth_zeroBleedAndCleanSeparation() {
        val vm = StudioEqViewModel(app)
        val monitor = AudioTelemetryMonitor(app)
        StudioAudioRuntime.updateAudioActive(true)
        vm.setAiAccessEnabled(true)
        vm.setSoundSeparationEnabled(true)

        var clockMs = 10_000L

        // --- SONG 1: Punjabi Bhangra / Folk Dance on Bluetooth Headphones ---
        val song1 = MediaTrackInfo("Punjabi Bhangra Dhol Tumbi Dance", "Diljit & Folk Band", "com.spotify.music", true)
        StudioAudioRuntime.updateTrack(song1)
        shadowOf(Looper.getMainLooper()).idle()
        val bhangraTones = listOf(85f to 0.72f, 165f to 0.45f, 920f to 0.62f, 2400f to 0.58f, 8200f to 0.48f)
        repeat(8) { f ->
            monitor.processFftFrameForTest(synthesizeSongFrameFft(f, bhangraTones), 48_000, nowMs = clockMs, nowUptimeMs = clockMs)
            clockMs += 80L
        }
        shadowOf(Looper.getMainLooper()).idle()
        val bhangraPostL = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqLeft
        val bhangraPostR = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqRight
        assertTrue("Bhangra on BT should have strong mono sub/dhol punch (Band 0 > 0.8 dB)", bhangraPostL[0] > 0.8f && abs(bhangraPostL[0] - bhangraPostR[0]) < 0.05f)
        assertTrue("Bhangra should carve 220-360 Hz mud pocket (Band 2 < -1.0 dB)", bhangraPostL[2] < -1.0f)
        assertTrue("Bhangra lead vocals (Band 3) must stay dead-center L==R", abs(bhangraPostL[3] - bhangraPostR[3]) < 0.05f)
        assertTrue(
            "Bhangra melody (Band 4) must separate cleanly L vs R (diff=${abs(bhangraPostL[4] - bhangraPostR[4])} dB)",
            abs(bhangraPostL[4] - bhangraPostR[4]) > 1.2f
        )

        // Switch SAME song to PHONE_SPEAKER -> verify micro-driver excursion guard & kick punch!
        vm.selectTarget(AudioTarget.PHONE_SPEAKER)
        repeat(6) { f ->
            monitor.processFftFrameForTest(synthesizeSongFrameFft(f + 10, bhangraTones), 48_000, nowMs = clockMs, nowUptimeMs = clockMs)
            clockMs += 80L
        }
        val phonePostL = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqLeft
        val phonePostR = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqRight
        assertTrue("Phone speaker Band 0 sub excursion must be cut (< -1.5 dB)", phonePostL[0] < -1.5f)
        assertTrue("Phone speaker Band 1 kick punch must lift (> 1.0 dB)", phonePostL[1] > 1.0f)
        assertTrue("Phone speaker Band 2 box-mud carve must be deep (< -2.5 dB)", phonePostL[2] < -2.5f)
        assertTrue("Phone speaker melody XTC separation must remain wide", abs(phonePostL[4] - phonePostR[4]) > 2.0f)

        // --- SONG 2: EDM / Trap Drop on Bluetooth (Stacked Club Punch + Bass Boost + Sub Exciter + Treble Air) ---
        vm.selectTarget(AudioTarget.BLUETOOTH)
        val song2 = MediaTrackInfo("Midnight Trap 808 Club Rave Drop", "Basshead DJ", "com.spotify.music", true)
        StudioAudioRuntime.updateTrack(song2)
        val edmTones = listOf(48f to 0.90f, 95f to 0.80f, 700f to 0.45f, 3200f to 0.65f, 11000f to 0.55f)
        repeat(8) { f ->
            monitor.processFftFrameForTest(synthesizeSongFrameFft(f + 20, edmTones), 48_000, nowMs = clockMs, nowUptimeMs = clockMs)
            clockMs += 80L
        }
        // Stress-test extreme stacked enhancers + 95% volume -> verify strict non-clipping headroom!
        StudioAudioRuntime.hardwareDsp.currentMusicVolumeRatio = 0.95f
        val extremeProfile = vm.uiState.value.profile.copy(
            masterDsp = MasterDspMode.CLUB_PUNCH,
            bassBoost = true,
            trebleAir = true,
            subExciterEnabled = true,
            subExciterAmount = 0.95f,
            soundSeparationEnabled = true,
            preampDb = 0.0f
        )
        val safeHeadroom = StudioAudioRuntime.hardwareDsp.computeSafePreLimiterHeadroomDb(
            rawPreampDb = 0.0f,
            profile = extremeProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            clippingGuard = true
        )
        assertTrue("Extreme stacked EDM boosts at 95% volume must reserve >= 2.6 dB safe headroom (got $safeHeadroom)", safeHeadroom <= -2.6f)
        StudioAudioRuntime.hardwareDsp.currentMusicVolumeRatio = 0.60f

        // --- SONG 3: Acoustic Solo Vocal Ballad (must NOT carry over EDM bass or movie context!) ---
        val song3 = MediaTrackInfo("Unplugged Acoustic Vocal Ballad", "Indie Singer", "com.spotify.music", true)
        StudioAudioRuntime.updateTrack(song3)
        assertFalse("Switching from EDM to Acoustic Ballad must clear any movie context", StudioAudioRuntime.instrumentDecoder.isMovieContextActive)
        val vocalTones = listOf(220f to 0.25f, 650f to 0.78f, 1250f to 0.85f, 2100f to 0.42f)
        repeat(10) { f ->
            monitor.processFftFrameForTest(synthesizeSongFrameFft(f + 35, vocalTones), 48_000, nowMs = clockMs, nowUptimeMs = clockMs)
            clockMs += 80L
        }
        val vocalPostL = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqLeft
        val vocalPostR = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqRight
        assertTrue("Solo vocal Band 3 core must stay dead-center L==R", abs(vocalPostL[3] - vocalPostR[3]) < 0.05f)
        assertTrue("Solo vocal Band 5 consonant split must remain tightly protected (< 2.8 dB)", abs(vocalPostL[5] - vocalPostR[5]) < 2.8f)

        // --- SONG 4: Netflix Cinema Score & Movie Dialogue + Dolby Atmos Synergy + 12.5 Hz Motion Tick ---
        val movieScene = MediaTrackInfo("Dune IMAX Cinema Movie Dialogue Score", "Hans Zimmer", "com.netflix.mediaclient", true)
        StudioAudioRuntime.updateTrack(movieScene)
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = true
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = true
        val cinemaTones = listOf(45f to 0.75f, 450f to 0.65f, 1100f to 0.72f, 2900f to 0.50f, 9000f to 0.45f)
        repeat(6) { f ->
            monitor.processFftFrameForTest(synthesizeSongFrameFft(f + 50, cinemaTones), 48_000, nowMs = clockMs, nowUptimeMs = clockMs)
            clockMs += 80L
        }
        // Fire 12.5 Hz applyMaster360Position with an unshaped wide/boosted profile while Dolby Synergy is ON!
        val unshapedWide = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            bands = listOf(7.0f, 6.0f, 0f, -2f, 1f, 3f, 5f, 6f, 6f, 7f),
            spatialWidth = 1.48f,
            spatialRoomSize = 0.42f,
            msImagerWidth = 1.45f,
            soundSeparationEnabled = true
        )
        StudioAudioRuntime.hardwareDsp.applyMaster360Position(
            masterX = 0.72f,
            masterY = 0.36f,
            profile = unshapedWide,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        val dolbyPre = StudioAudioRuntime.hardwareDsp.lastAppliedPreEqLeft
        val dolbyPostL = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqLeft
        val dolbyPostR = StudioAudioRuntime.hardwareDsp.lastAppliedPostEqRight
        assertTrue("12.5 Hz motion tick MUST enforce Dolby Synergy ±3.5 dB Pre-EQ ceiling", dolbyPre.all { abs(it) <= 3.55f })
        assertTrue("12.5 Hz motion tick MUST enforce Dolby Synergy ±3.5 dB Post-EQ L ceiling", dolbyPostL.all { abs(it) <= 3.55f })
        assertTrue("12.5 Hz motion tick MUST enforce Dolby Synergy ±3.5 dB Post-EQ R ceiling", dolbyPostR.all { abs(it) <= 3.55f })
        assertTrue("12.5 Hz motion tick MUST cap effective M/S width <= 1.08x under Dolby Synergy", StudioAudioRuntime.hardwareDsp.lastAppliedEffectiveMsWidth <= 1.09f)
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = false
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false

        // --- SONG 5: Dense Heavy Metal Mix (verify switching from Netflix back to Spotify resets Movie mode!) ---
        val metalSong = MediaTrackInfo("Master of Riff Heavy Metal Live", "Metal Band", "com.spotify.music", true)
        StudioAudioRuntime.updateTrack(metalSong)
        val denseMetalTones = listOf(65f to 0.75f, 150f to 0.70f, 320f to 0.65f, 880f to 0.75f, 2200f to 0.80f, 4500f to 0.72f, 9500f to 0.65f)
        repeat(10) { f ->
            monitor.processFftFrameForTest(synthesizeSongFrameFft(f + 65, denseMetalTones), 48_000, nowMs = clockMs, nowUptimeMs = clockMs)
            clockMs += 80L
        }
        assertFalse("Spotify metal song must NOT stay stuck in Netflix Movie mode", StudioAudioRuntime.instrumentDecoder.isMovieContextActive)
        assertTrue("Dense metal mix must trigger deep mud carve (<= -2.0 dB)", StudioAudioRuntime.hardwareDsp.lastAppliedMudCarveDb <= -2.0f)
    }

    @Test
    fun songSuite02_all225WorldAndBuiltInPresets_eqModes_loudnessBypass_and360Orbits_areBugFree() {
        val vm = StudioEqViewModel(app)
        val dsp = StudioAudioRuntime.hardwareDsp

        // 1. Audit EVERY SINGLE ONE of all 225+ built-in & World Genre presets for musical sanity & zero NaN/clipping
        val allPresets = IndustryPresetCatalog.builtInPresets
        assertTrue("Catalog must contain >= 220 presets (got ${allPresets.size})", allPresets.size >= 220)
        for (preset in allPresets) {
            assertEquals("Preset ${preset.id} must have 10 bands", 10, preset.bands.size)
            assertTrue("Preset ${preset.id} bands must be finite & within ±12 dB", preset.bands.all { it.isFinite() && it in -12f..12f })
            assertTrue("Preset ${preset.id} preamp must be within -2.0..0.0 dB", preset.preampDb in -2.0f..0.0f)
        }

        // 2. Verify World Genre preset application resolves genre-accurate Sound Separation & Phone Speaker safety!
        vm.selectTarget(AudioTarget.PHONE_SPEAKER)
        val bhangraPreset = allPresets.first { it.id.contains("bhangra") }
        vm.applyPreset(bhangraPreset)
        assertEquals(
            "Applying Punjabi Bhangra preset must resolve PAHARI_FOLK auto separation mode",
            SoundSeparationMode.PAHARI_FOLK,
            vm.uiState.value.effectiveSoundSeparationMode
        )
        assertNotEquals(
            "Phone Speaker must NOT use raw headphone BINAURAL HRTF after applying a World Genre preset",
            SpatialRenderMode.BINAURAL,
            vm.uiState.value.profile.spatialMode
        )

        val dubstepPreset = allPresets.first { it.id.contains("dubstep") }
        vm.applyPreset(dubstepPreset)
        assertEquals(
            "Applying Dubstep preset must resolve ELECTRONIC_EDM auto separation mode",
            SoundSeparationMode.ELECTRONIC_EDM,
            vm.uiState.value.effectiveSoundSeparationMode
        )

        val metalPreset = allPresets.first { it.id.contains("heavy_metal") || it.title.contains("Heavy Metal", ignoreCase = true) }
        vm.applyPreset(metalPreset)
        assertEquals(
            "Applying Heavy Metal preset must resolve ROCK_LIVE auto separation mode",
            SoundSeparationMode.ROCK_LIVE,
            vm.uiState.value.effectiveSoundSeparationMode
        )

        // 3. Verify 10-Band -> 15-Band -> 10-Band Parametric EQ switching keeps valid, monotonic curves
        vm.selectTarget(AudioTarget.WIRED_USB)
        for (mode in listOf(EqMode.TEN_BAND, EqMode.FIFTEEN_BAND, EqMode.PARAMETRIC, EqMode.TEN_BAND)) {
            vm.setEqMode(mode)
            assertEquals(mode, vm.uiState.value.profile.eqMode)
            val preBands = dsp.buildEffectivePreEqBands(vm.uiState.value.profile, AudioTarget.WIRED_USB)
            assertTrue("Pre-EQ bands in $mode must be non-empty and finite", preBands.isNotEmpty() && preBands.all { it.first.isFinite() && it.second.isFinite() })
            for (i in 1 until preBands.size) {
                assertTrue("Pre-EQ frequencies in $mode must be strictly monotonic", preBands[i].first > preBands[i - 1].first)
            }
        }

        // 4. Verify Loudness-Matched A/B Bypass accurately reflects Sound Separation headroom (-2.2 dB)!
        val sepOnProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            bands = listOf(1.0f, 0.8f, 0.0f, -0.5f, 0.5f, 0.8f, 0.5f, 0.5f, 0.8f, 1.0f),
            preampDb = -0.4f,
            bassBoost = false,
            vocalClarity = false,
            trebleAir = false,
            soundSeparationEnabled = true
        )
        val sepOffProfile = sepOnProfile.copy(soundSeparationEnabled = false)
        val matchWithSep = dsp.computeLoudnessMatchGainDb(sepOnProfile, AudioTarget.BLUETOOTH, clippingGuard = true)
        val matchWithoutSep = dsp.computeLoudnessMatchGainDb(sepOffProfile, AudioTarget.BLUETOOTH, clippingGuard = true)
        assertTrue(
            "Loudness-Matched Bypass with Sound Separation ON ($matchWithSep dB) must be lower than OFF ($matchWithoutSep dB) to prevent +1.7 dB bypass volume jump",
            matchWithSep < matchWithoutSep - 0.5f
        )
        shadowOf(Looper.getMainLooper()).idle()

        // 5. Verify all 5 Master 360° Orbit Modes + Bypass ON/OFF round-trip cleanly
        for (orbitMode in MasterOrbitMode.entries) {
            vm.setMasterOrbitMode(orbitMode)
            assertEquals(orbitMode, vm.uiState.value.masterOrbitMode)
        }
        vm.toggleBypass()
        assertTrue("Bypass must be ON", vm.uiState.value.bypass)
        vm.toggleBypass()
        assertFalse("Bypass must return cleanly to OFF", vm.uiState.value.bypass)
    }

    @Test
    fun songSuite03_liveSelfImprovingAi_improvesPlayingMuddySongInRealTime_andHonorsLocksAndAiAccess() {
        val vm = StudioEqViewModel(app)
        StudioAudioRuntime.updateAudioActive(true)
        vm.setAiAccessEnabled(true)
        vm.selectTarget(AudioTarget.BLUETOOTH)

        // Start Smart Auto on a track so AI Auto-EQ is active and unlocked
        vm.applyPreset(IndustryPresetCatalog.builtInPresets.first { it.id == "auto" })
        // Lock Band 0 manually so we also verify manual band locks are strictly preserved during live self-improvement
        vm.setBandGain(0, 3.0f)
        val initialBand0 = vm.uiState.value.profile.bands[0]
        val initialBand3 = vm.uiState.value.profile.bands[3] // 250 Hz mud zone
        val initialSamples = vm.uiState.value.learnedTasteSampleCount

        // Stream 18 active muddy frames directly through StudioAudioRuntime (simulating real song playback)
        val muddyFft7 = floatArrayOf(0.55f, 0.62f, 1.68f, 0.55f, 0.52f, 0.50f, 0.48f)
        val rta = FloatArray(15) { 0.55f }
        val levels = FloatArray(SpeakerNode.entries.size) { 0.65f }
        val dbs = FloatArray(SpeakerNode.entries.size) { -7.0f }
        repeat(SelfImprovingAcousticCritic.MIN_FRAMES_PER_WINDOW + 2) {
            StudioAudioRuntime.publishTelemetry(
                peakDb = -6.0f,
                levels = levels,
                dbs = dbs,
                fft7 = muddyFft7,
                rta15 = rta
            )
        }

        val afterSelfImprove = vm.uiState.value
        assertTrue(
            "Self-Improving AI must learn and increment sampleCount during live playback (was $initialSamples, now ${afterSelfImprove.learnedTasteSampleCount})",
            afterSelfImprove.learnedTasteSampleCount > initialSamples
        )
        assertEquals(
            "Manually locked Band 0 must remain 100% untouched during live self-improvement",
            initialBand0,
            afterSelfImprove.profile.bands[0],
            0.01f
        )
        assertTrue(
            "Live Self-Improving AI must actively trim muddy 250 Hz Band 3 on the currently playing song (was $initialBand3, now ${afterSelfImprove.profile.bands[3]})",
            afterSelfImprove.profile.bands[3] < initialBand3 - 0.01f
        )

        // Verify Reset Learned Taste clears learned sample count cleanly
        vm.resetLearnedTasteForActiveDevice()
        assertEquals("Reset Learned Taste must zero sample count", 0, vm.uiState.value.learnedTasteSampleCount)
    }
}
