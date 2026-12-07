package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioTelemetryMonitor
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.dsp.Master360MotionEngine
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import com.example.ui.theme.StudioEqTheme
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full-Song Live Playback & Sound Experience Evaluation:
 * Mounts the real Compose app shell ([StudioEqAppShell]), streams a complete 6-section 48 kHz
 * synthesized song through the entire audio/AI/DSP pipeline (Intro -> Vocal Verse -> Full Chorus Drop
 * -> Lead Melody Solo -> Quiet Acoustic Bridge -> Final Loud Chorus) on Bluetooth Headphones AND
 * Phone Speaker, and audits every acoustic quality metric in real time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveSongPlaybackExperienceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "studio_eq_data").deleteRecursively()
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.bluetoothConnectGrantedOverride = true
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = false
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false
        StudioAudioRuntime.hardwareDsp.currentMusicVolumeRatio = 0.65f
        StudioAudioRuntime.hardwareDsp.isCarAudioRoute = false
        StudioAudioRuntime.hardwareDsp.isBluetoothEarbudsRoute = false
        StudioAudioRuntime.instrumentDecoder.reset()
        StudioEqPipeline.setAiAccessEnabled(true)
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "Sony WH-1000XM5",
            kind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
        )
    }

    private fun synth48kFft(frameIndex: Int, tones: List<Pair<Float, Float>>, noiseAmp: Float = 0.008f): ByteArray {
        val n = 512
        val re = FloatArray(n)
        val im = FloatArray(n)
        val t0 = frameIndex * (n.toDouble() / 48_000.0)
        var seed = (frameIndex + 7) * 1103515245 + 12345
        for (i in 0 until n) {
            val t = t0 + i.toDouble() / 48_000.0
            var s = 0.0
            for ((f, a) in tones) s += a * sin(2.0 * PI * f * t)
            if (noiseAmp > 0f) {
                seed = seed * 1664525 + 1013904223
                s += (((seed ushr 16) and 0x7FFF) / 16383.5 - 1.0) * noiseAmp
            }
            val hann = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
            re[i] = (s * hann).toFloat()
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
                    val nw = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nw
                }
                i += len
            }
            len = len shl 1
        }
        val out = ByteArray(n)
        val scale = 2.6f
        out[0] = (re[0] / n * scale * 127f).roundToInt().coerceIn(-127, 127).toByte()
        out[1] = (re[n / 2] / n * scale * 127f).roundToInt().coerceIn(-127, 127).toByte()
        for (k in 1 until n / 2) {
            out[2 * k] = (re[k] / (n / 2f) * scale * 127f).roundToInt().coerceIn(-127, 127).toByte()
            out[2 * k + 1] = (im[k] / (n / 2f) * scale * 127f).roundToInt().coerceIn(-127, 127).toByte()
        }
        return out
    }

    private data class SongSection(
        val name: String,
        val frames: Int,
        val tones: List<Pair<Float, Float>>
    )

    @Test
    fun runCompleteMultiSectionSongInLiveApp_andEvaluateSoundExperience() {
        val vm = StudioEqViewModel(app)
        val monitor = AudioTelemetryMonitor(app)

        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                StudioEqAppShell(viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Configure typical listener session: AI Access ON, Sound Separation ON, 360 Orbit ACTIVE
        vm.setAiAccessEnabled(true)
        vm.setSoundSeparationEnabled(true)
        vm.selectTarget(AudioTarget.BLUETOOTH)
        vm.setMasterOrbitMode(MasterOrbitMode.ORBIT_360)
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Midnight Skyline (Bollywood Pop Club Mix)",
                artist = "Arijit & Pritam",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()

        val sections = listOf(
            SongSection(
                name = "1. INTRO (Warm Pad + Soft Sub)",
                frames = 6,
                tones = listOf(70f to 0.35f, 340f to 0.40f, 680f to 0.38f, 1500f to 0.25f)
            ),
            SongSection(
                name = "2. VERSE (Solo Lead Vocal Focus)",
                frames = 8,
                tones = listOf(220f to 0.22f, 680f to 0.80f, 1300f to 0.88f, 2200f to 0.36f)
            ),
            SongSection(
                name = "3. CHORUS DROP (808 Sub + Dhol + Vocal + Lead Synth + Hi-Hat)",
                frames = 10,
                tones = listOf(55f to 0.88f, 110f to 0.72f, 920f to 0.65f, 2600f to 0.74f, 4400f to 0.55f, 9500f to 0.62f)
            ),
            SongSection(
                name = "4. MELODY SOLO (Flute/Lead Guitar + Crisp Percussion)",
                frames = 8,
                tones = listOf(85f to 0.45f, 1850f to 0.82f, 3600f to 0.78f, 8800f to 0.68f, 13500f to 0.52f)
            ),
            SongSection(
                name = "5. QUIET BRIDGE (Soft Acoustic Vocal)",
                frames = 6,
                tones = listOf(280f to 0.18f, 760f to 0.42f, 1450f to 0.44f, 4200f to 0.20f)
            ),
            SongSection(
                name = "6. FINAL LOUD CHORUS (Dense Full Mix)",
                frames = 10,
                tones = listOf(52f to 0.92f, 125f to 0.78f, 310f to 0.55f, 940f to 0.72f, 2500f to 0.78f, 4800f to 0.65f, 10200f to 0.68f)
            )
        )

        var frameIdx = 0
        var clockMs = 100_000L
        var maxMeasuredClipViolation = 0f
        var maxVocalCenterErrorDb = 0f
        var maxMelodySplitDb = 0f
        var maxAirSplitDb = 0f
        var totalOrbitTravel = 0f
        var prevX = StudioAudioRuntime.liveMasterX
        var prevY = StudioAudioRuntime.liveMasterY

        var orbitPhaseRad = 0f
        val reportLines = mutableListOf<String>()
        for (sec in sections) {
            repeat(sec.frames) {
                // Step 360° Orbit engine at exact 12.5 Hz (0.08 s) cadence just like StudioAudioService
                val motion = StudioAudioRuntime.resolveActiveMotionParameters(musicPlaying = true)
                if (motion.shouldMove) {
                    val anchor = vm.uiState.value.profile.speakerPositions[SpeakerNode.MASTER.key]
                        ?: SpeakerCoordinate(0.50f, 0.50f)
                    orbitPhaseRad = Master360MotionEngine.advancePhase(orbitPhaseRad, 80L, motion.speed)
                    val nextPos = Master360MotionEngine.computePosition(
                        phaseRad = orbitPhaseRad,
                        mode = motion.pattern,
                        orbitRadius = motion.radius,
                        anchor = anchor
                    )
                    StudioAudioRuntime.updateLiveMasterPosition(nextPos.x, nextPos.y, applyHardwareDsp = true)
                }
                monitor.processFftFrameForTest(
                    synth48kFft(frameIdx, sec.tones),
                    48_000,
                    nowMs = clockMs,
                    nowUptimeMs = clockMs
                )
                shadowOf(Looper.getMainLooper()).idle()
                val curX = StudioAudioRuntime.liveMasterX
                val curY = StudioAudioRuntime.liveMasterY
                totalOrbitTravel += hypot(curX - prevX, curY - prevY)
                prevX = curX
                prevY = curY
                frameIdx++
                clockMs += 80L
            }
            val dsp = StudioAudioRuntime.hardwareDsp
            val st = vm.uiState.value
            val postL = dsp.lastAppliedPostEqLeft
            val postR = dsp.lastAppliedPostEqRight
            val vocalDiff = abs(postL[3] - postR[3])
            val melodySplit = abs(postL[4] - postR[4])
            val upperSplit = abs(postL[5] - postR[5])
            val airSplit = abs(postL[6] - postR[6])
            val subGain = postL[0]
            val mudCut = postL[2]
            val inL = dsp.lastAppliedLeftInputGainDb
            val inR = dsp.lastAppliedRightInputGainDb
            val limCeil = dsp.lastAppliedLimiterCeilingDb
            val peakChannelIn = max(inL, inR)
            if (peakChannelIn > 2.0f) maxMeasuredClipViolation = max(maxMeasuredClipViolation, peakChannelIn - 2.0f)
            maxVocalCenterErrorDb = max(maxVocalCenterErrorDb, vocalDiff)
            maxMelodySplitDb = max(maxMelodySplitDb, melodySplit)
            maxAirSplitDb = max(maxAirSplitDb, airSplit)

            val quality = vm.getLatestAcousticQualitySnapshot()
            val stage = StudioAudioRuntime.instrumentDecoder.buildStageSnapshot()

            val line = String.format(
                Locale.US,
                "SECTION [%s] | Mode=%s | Sep=%s | Headroom(L/R)=%.2f/%.2f dB | Lim=%.2f dB | Sub=%.2f dB | Mud=%.2f dB | VocalLR=%.2f dB | MelodyLR=%.2f dB | UpperLR=%.2f dB | AirLR=%.2f dB | Pos=(%.2f,%.2f) | Stage=%s | Quality=%d/100",
                sec.name,
                st.profile.masterDsp.label,
                st.effectiveSoundSeparationMode.label,
                inL, inR, limCeil, subGain, mudCut, vocalDiff, melodySplit, upperSplit, airSplit,
                prevX, prevY, stage.activeRoleSummary, quality.qualityScore
            )
            reportLines.add(line)
            println(line)
        }

        // Now switch mid-song to PHONE_SPEAKER and play 8 frames of the Chorus to evaluate phone speaker experience
        vm.selectTarget(AudioTarget.PHONE_SPEAKER)
        shadowOf(Looper.getMainLooper()).idle()
        repeat(8) {
            monitor.processFftFrameForTest(
                synth48kFft(frameIdx, sections[2].tones),
                48_000,
                nowMs = clockMs,
                nowUptimeMs = clockMs
            )
            shadowOf(Looper.getMainLooper()).idle()
            frameIdx++
            clockMs += 80L
        }
        val phoneDsp = StudioAudioRuntime.hardwareDsp
        val pL = phoneDsp.lastAppliedPostEqLeft
        val pR = phoneDsp.lastAppliedPostEqRight
        val phoneLine = String.format(
            Locale.US,
            "PHONE_SPEAKER CHORUS | Spatial=%s | SubCut(B0)=%.2f dB | KickPunch(B1)=%.2f dB | BoxMudCut(B2)=%.2f dB | VocalCore(B3)=%.2f dB (LR=%.2f) | MelodyXTC(B4)=%.2f dB | AirXTC(B6)=%.2f dB",
            phoneDsp.lastAppliedSpatialMode.label,
            pL[0], pL[1], pL[2], pL[3], abs(pL[3] - pR[3]),
            abs(pL[4] - pR[4]), abs(pL[6] - pR[6])
        )
        println(phoneLine)

        val summaryLine = String.format(
            Locale.US,
            "SONG_EXPERIENCE_SUMMARY | Frames=%d | ClipViolation=%.3f dB | MaxVocalCenterErr=%.3f dB | MaxMelodySplit=%.2f dB | MaxAirSplit=%.2f dB | 360OrbitTravel=%.2f | Quality=%d/100 | SelfImproveCycles=%d",
            frameIdx, maxMeasuredClipViolation, maxVocalCenterErrorDb, maxMelodySplitDb, maxAirSplitDb,
            totalOrbitTravel, vm.getLatestAcousticQualitySnapshot().qualityScore,
            vm.getLatestAcousticQualitySnapshot().selfImprovementCycles
        )
        println(summaryLine)

        // Strict Sound Experience Assertions
        assertTrue("Zero input clipping across entire song", maxMeasuredClipViolation == 0f)
        assertTrue("Lead vocals must stay locked dead-center across all 6 song sections (err=$maxVocalCenterErrorDb dB)", maxVocalCenterErrorDb < 0.05f)
        assertTrue("Melody separation must open wide on Bluetooth chorus/solo ($maxMelodySplitDb dB)", maxMelodySplitDb > 2.0f)
        assertTrue("Percussion/Air surround must separate cleanly ($maxAirSplitDb dB)", maxAirSplitDb > 1.5f)
        assertTrue("360° Smooth Orbit must actively move soundstage while song plays (travel=$totalOrbitTravel)", totalOrbitTravel > 0.15f)
        assertTrue("Phone speaker must cut unusable sub excursion (B0=${pL[0]} dB)", pL[0] < -1.5f)
        assertTrue("Phone speaker must punch clean mid-bass (B1=${pL[1]} dB)", pL[1] > 1.0f)
        assertTrue("Phone speaker must carve box mud (B2=${pL[2]} dB)", pL[2] < -2.5f)
        assertTrue("Phone speaker melody XTC separation must be wide (${abs(pL[4] - pR[4])} dB)", abs(pL[4] - pR[4]) > 2.5f)
    }
}
