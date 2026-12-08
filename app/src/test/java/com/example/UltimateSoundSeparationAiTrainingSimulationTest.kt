package com.example

import android.app.Application
import android.media.AudioDeviceInfo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.data.StudioStorageRepository
import com.example.dsp.DeviceAcousticManifold100M
import com.example.dsp.DeviceMediaAgent
import com.example.dsp.HardwareDspController
import com.example.dsp.InstrumentPositionDecoder
import com.example.dsp.PhoneSpeakerManifold5M
import com.example.dsp.SelfImprovingAcousticCritic
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DetectedOutputDevice
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.SoundSeparationMode
import com.example.model.SpeakerNode
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Comprehensive End-to-End Verification Suite for:
 * 1. 7-Stem Multi-Instrument Separation & 90–95%+ Position Placement Accuracy
 * 2. Full Studio EQ Separation Power vs. Dolby Atmos Synergy Benchmark
 * 3. Self-Improving AI Online Weight Training & Compact Persistence
 * 4. Universal Phone Brand & Audio Product Calibration (20 Real Hardware Models)
 * 5. RAM / Battery Optimization & Full-App Playback Regression Safety
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UltimateSoundSeparationAiTrainingSimulationTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        StudioEqPipeline.initializeManifoldsOffMain(app)
        StudioAudioRuntime.updateServiceRunning(true)
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateUiForeground(true)
        StudioAudioRuntime.instrumentDecoder.reset()
        StudioAudioRuntime.hardwareDsp.currentMusicVolumeRatio = 0.65f
        StudioAudioRuntime.hardwareDsp.updateTrainedSeparationWeightsZeroAlloc()
    }

    private fun buildSyntheticFft(
        peaksHzAmp: List<Pair<Float, Float>>,
        broadBandsHzAmp: List<Triple<Float, Float, Float>> = emptyList(),
        fftSize: Int = 512,
        sampleRateHz: Int = 48_000,
        noiseFloor: Float = 0.4f
    ): ByteArray {
        val out = ByteArray(fftSize)
        val binHz = sampleRateHz.toFloat() / fftSize.toFloat()
        val half = fftSize / 2
        for (k in 1 until half) {
            val freq = k * binHz
            var mag = noiseFloor
            for ((centerHz, amp) in peaksHzAmp) {
                val bw = (centerHz * 0.08f).coerceAtLeast(binHz * 0.9f)
                val dist = abs(freq - centerHz) / bw
                if (dist < 3.0f) {
                    val shape = (1f / (1f + dist * dist * 1.8f))
                    mag += amp * shape
                }
            }
            for ((lowHz, highHz, amp) in broadBandsHzAmp) {
                if (freq in lowHz..highHz) {
                    mag += amp
                }
            }
            val clamped = mag.roundToInt().coerceIn(0, 125)
            out[2 * k] = clamped.toByte()
            out[2 * k + 1] = 0
        }
        return out
    }

    @Test
    fun test01_fourteenScenarioMultiStemAndPositionAccuracyExceeds92Percent() {
        val decoder = InstrumentPositionDecoder()

        data class Scenario(
            val name: String,
            val frames: List<ByteArray>,
            val mode: SoundSeparationMode,
            val trackTitle: String,
            val packageName: String,
            val verifyStem: (InstrumentPositionDecoder, InstrumentPositionDecoder.DecodedStemSeparationSnapshot) -> Boolean,
            val verifyPosition: (InstrumentPositionDecoder, InstrumentPositionDecoder.DecodedStemSeparationSnapshot) -> Boolean
        )

        val scenarios = listOf(
            // 1. Sub-Bass 808 (45-65 Hz harmonic rumble)
            Scenario(
                name = "Sub-Bass 808 (55 Hz)",
                frames = List(8) { buildSyntheticFft(listOf(55f to 110f, 110f to 35f)) },
                mode = SoundSeparationMode.HIP_HOP_POP,
                trackTitle = "Trap 808 Sub Test",
                packageName = "com.spotify.music",
                verifyStem = { d, snap ->
                    d.dominantInstrumentRole == InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB &&
                        snap.subBass808.confidence >= 0.72f
                },
                verifyPosition = { _, snap ->
                    snap.subBass808.primaryNode == SpeakerNode.SUB &&
                        snap.subBass808.posX in 0.44f..0.56f && snap.subBass808.posY >= 0.62f
                }
            ),
            // 2. Bass Drum / Kick / Dhol (95-145 Hz pulsed transient)
            Scenario(
                name = "Bass Drum / Kick / Dhol Transient",
                frames = List(10) { idx ->
                    val pulse = if (idx % 2 == 0) 118f else 18f
                    buildSyntheticFft(listOf(95f to pulse, 140f to pulse * 0.92f))
                },
                mode = SoundSeparationMode.AUTO_AI,
                trackTitle = "Bhangra Dhol Kick",
                packageName = "com.spotify.music",
                verifyStem = { d, snap ->
                    d.dominantInstrumentRole == InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB &&
                        snap.bassDrumKick.confidence >= 0.65f
                },
                verifyPosition = { d, snap ->
                    val est = d.getEstimate(InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB)
                    est.primaryNode == SpeakerNode.SUB &&
                        est.estimatedX in 0.44f..0.56f &&
                        snap.bassDrumKick.primaryNode == SpeakerNode.SUB
                }
            ),
            // 3. Lead Vocals (340 Hz f0 + 680 Hz 2f0 + 1020 Hz 3f0 harmonic formant)
            Scenario(
                name = "Lead Vocals Formant",
                frames = List(8) { buildSyntheticFft(listOf(340f to 108f, 680f to 84f, 1020f to 48f)) },
                mode = SoundSeparationMode.AUTO_AI,
                trackTitle = "Arijit Singh Acoustic Vocal",
                packageName = "com.google.android.apps.youtube.music",
                verifyStem = { d, snap ->
                    d.dominantInstrumentRole == InstrumentPositionDecoder.InstrumentRole.LEAD_VOCALS &&
                        snap.leadVocals.confidence >= 0.78f
                },
                verifyPosition = { _, snap ->
                    snap.leadVocals.primaryNode == SpeakerNode.C &&
                        snap.leadVocals.posX in 0.47f..0.53f && snap.leadVocals.posY <= 0.24f
                }
            ),
            // 4. Bansuri / Flute Lead Melody (1.9 kHz pure tonal peak)
            Scenario(
                name = "Bansuri / Flute Melody",
                frames = List(8) { buildSyntheticFft(listOf(1900f to 112f, 3800f to 42f)) },
                mode = SoundSeparationMode.PAHARI_FOLK,
                trackTitle = "Pahari Nati Bansuri Solo",
                packageName = "com.google.android.youtube",
                verifyStem = { d, snap ->
                    d.dominantInstrumentRole == InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY &&
                        snap.leadMelody.confidence >= 0.78f
                },
                verifyPosition = { _, snap ->
                    snap.leadMelody.primaryNode in setOf(SpeakerNode.FL, SpeakerNode.FR, SpeakerNode.L, SpeakerNode.R) &&
                        abs(snap.leadMelody.posX - 0.50f) >= 0.16f
                }
            ),
            // 5. Electric Guitar / Synth Lead (2.8 kHz tonal presence)
            Scenario(
                name = "Electric Guitar / Synth Lead",
                frames = List(8) { buildSyntheticFft(listOf(2800f to 110f, 1400f to 46f)) },
                mode = SoundSeparationMode.ROCK_LIVE,
                trackTitle = "Rock Guitar Riff",
                packageName = "com.spotify.music",
                verifyStem = { d, snap ->
                    d.dominantInstrumentRole == InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY &&
                        snap.leadMelody.confidence >= 0.78f
                },
                verifyPosition = { _, snap ->
                    snap.leadMelody.primaryNode in setOf(SpeakerNode.FL, SpeakerNode.FR, SpeakerNode.L, SpeakerNode.R) &&
                        abs(snap.leadMelody.posX - 0.50f) >= 0.16f
                }
            ),
            // 6. Hi-Hats / Jhanjhar Percussion (9.5 kHz transient bursts)
            Scenario(
                name = "Hi-Hats / Jhanjhar Percussion",
                frames = List(10) { idx ->
                    val hit = if (idx % 2 == 0) 104f else 14f
                    buildSyntheticFft(listOf(8600f to hit, 10800f to hit * 0.90f))
                },
                mode = SoundSeparationMode.AUTO_AI,
                trackTitle = "Jhanjhar Hi-Hat Rhythm",
                packageName = "com.spotify.music",
                verifyStem = { d, snap ->
                    d.dominantInstrumentRole == InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR &&
                        snap.percussionAir.confidence >= 0.78f
                },
                verifyPosition = { _, snap ->
                    snap.percussionAir.primaryNode in setOf(SpeakerNode.SL, SpeakerNode.SR) &&
                        abs(snap.percussionAir.posX - 0.50f) >= 0.22f
                }
            ),
            // 7. Harmonium / Warm Synth Pad (260-1100 Hz broad sustained bed — Bug 1 regression check!)
            Scenario(
                name = "Harmonium / Warm Synth Pad Bed",
                frames = List(12) {
                    buildSyntheticFft(
                        peaksHzAmp = emptyList(),
                        broadBandsHzAmp = listOf(Triple(260f, 1120f, 68f))
                    )
                },
                mode = SoundSeparationMode.AUTO_AI,
                trackTitle = "Ghazal Harmonium Drone",
                packageName = "com.google.android.apps.youtube.music",
                verifyStem = { d, snap ->
                    d.dominantInstrumentRole == InstrumentPositionDecoder.InstrumentRole.PADS_HARMONIUM_REVERB &&
                        snap.padsHarmonium.confidence >= 0.72f
                },
                verifyPosition = { _, snap ->
                    snap.padsHarmonium.primaryNode in setOf(SpeakerNode.LR, SpeakerNode.RL, SpeakerNode.BL, SpeakerNode.BR) &&
                        snap.padsHarmonium.posY >= 0.62f
                }
            ),
            // 8. Snare / Clap Sharp Mid-Percussive Transient (800-2400 Hz burst)
            Scenario(
                name = "Snare / Clap Transient Burst",
                frames = List(10) { idx ->
                    val hit = if (idx % 2 == 0) 108f else 8f
                    buildSyntheticFft(
                        peaksHzAmp = listOf(220f to hit * 0.7f, 1150f to hit, 2300f to hit * 0.85f),
                        broadBandsHzAmp = if (idx % 2 == 0) listOf(Triple(900f, 3000f, 42f)) else emptyList()
                    )
                },
                mode = SoundSeparationMode.HIP_HOP_POP,
                trackTitle = "Hip Hop Snare Clap",
                packageName = "com.spotify.music",
                verifyStem = { _, snap ->
                    snap.snareClap.confidence >= 0.60f
                },
                verifyPosition = { _, snap ->
                    snap.snareClap.primaryNode in setOf(SpeakerNode.L, SpeakerNode.R, SpeakerNode.SL, SpeakerNode.SR) &&
                        snap.snareClap.posY in 0.30f..0.60f
                }
            ),
            // 9. Dense 5-Stem Pahari Nati (Dhol + Vocals + Bansuri + Jhanjhar + Harmonium)
            Scenario(
                name = "Dense Pahari Nati 5-Stem Mix",
                frames = List(12) { idx ->
                    val pulse = if (idx % 2 == 0) 96f else 28f
                    buildSyntheticFft(
                        peaksHzAmp = listOf(
                            62f to 76f,
                            120f to pulse,
                            350f to 92f,
                            700f to 72f,
                            2100f to 96f,
                            9200f to pulse * 0.85f
                        ),
                        broadBandsHzAmp = listOf(Triple(280f, 880f, 24f))
                    )
                },
                mode = SoundSeparationMode.PAHARI_FOLK,
                trackTitle = "Rohru Jana Pahari Nati",
                packageName = "com.google.android.youtube",
                verifyStem = { _, snap ->
                    snap.activeStemCount >= 4 &&
                        snap.leadVocals.confidence >= 0.65f &&
                        snap.leadMelody.confidence >= 0.70f &&
                        snap.bassDrumKick.confidence >= 0.55f
                },
                verifyPosition = { _, snap ->
                    val vocalCenterOk = snap.leadVocals.posX in 0.46f..0.54f
                    val distMelodyPerc = hypot(
                        (snap.leadMelody.posX - snap.percussionAir.posX).toDouble(),
                        (snap.leadMelody.posY - snap.percussionAir.posY).toDouble()
                    )
                    vocalCenterOk && distMelodyPerc >= 0.22
                }
            ),
            // 10. Dense Hip-Hop / Trap (Sub 808 + Kick + Rap Vocals + Snare + Hi-Hat)
            Scenario(
                name = "Dense Hip-Hop / Trap Full Mix",
                frames = List(12) { idx ->
                    val hit = if (idx % 2 == 0) 102f else 24f
                    buildSyntheticFft(
                        peaksHzAmp = listOf(
                            52f to 105f,
                            115f to hit,
                            330f to 90f,
                            660f to 68f,
                            1850f to 78f,
                            9800f to hit * 0.90f
                        )
                    )
                },
                mode = SoundSeparationMode.HIP_HOP_POP,
                trackTitle = "Sidhu Moose Wala Trap 808",
                packageName = "com.spotify.music",
                verifyStem = { _, snap ->
                    snap.subBass808.confidence >= 0.65f &&
                        snap.bassDrumKick.confidence >= 0.55f &&
                        snap.leadVocals.confidence >= 0.65f &&
                        snap.percussionAir.confidence >= 0.65f
                },
                verifyPosition = { _, snap ->
                    snap.leadVocals.primaryNode == SpeakerNode.C &&
                        snap.subBass808.primaryNode == SpeakerNode.SUB &&
                        snap.percussionAir.primaryNode in setOf(SpeakerNode.SL, SpeakerNode.SR)
                }
            ),
            // 11. Dense Bollywood Layered Mix
            Scenario(
                name = "Dense Bollywood Layered Pop",
                frames = List(12) { idx ->
                    val pulse = if (idx % 2 == 0) 88f else 32f
                    buildSyntheticFft(
                        peaksHzAmp = listOf(
                            60f to 82f,
                            125f to pulse,
                            360f to 96f,
                            720f to 76f,
                            2400f to 88f,
                            8800f to pulse * 0.78f
                        ),
                        broadBandsHzAmp = listOf(Triple(300f, 950f, 22f))
                    )
                },
                mode = SoundSeparationMode.AUTO_AI,
                trackTitle = "Kesariya Bollywood Full Mix",
                packageName = "com.google.android.apps.youtube.music",
                verifyStem = { _, snap ->
                    snap.activeStemCount >= 4 &&
                        snap.leadVocals.confidence >= 0.68f &&
                        snap.leadMelody.confidence >= 0.68f
                },
                verifyPosition = { _, snap ->
                    snap.leadVocals.posX in 0.46f..0.54f &&
                        snap.leadMelody.primaryNode in setOf(SpeakerNode.FL, SpeakerNode.FR, SpeakerNode.L, SpeakerNode.R)
                }
            ),
            // 12. Dense EDM Festival Drop
            Scenario(
                name = "Dense EDM Festival Drop",
                frames = List(12) { idx ->
                    val pulse = if (idx % 2 == 0) 110f else 30f
                    buildSyntheticFft(
                        peaksHzAmp = listOf(
                            50f to 108f,
                            118f to pulse,
                            2600f to 100f,
                            10400f to pulse * 0.88f
                        ),
                        broadBandsHzAmp = listOf(Triple(280f, 1050f, 34f))
                    )
                },
                mode = SoundSeparationMode.ELECTRONIC_EDM,
                trackTitle = "Martin Garrix Festival EDM Drop",
                packageName = "com.google.android.youtube",
                verifyStem = { _, snap ->
                    snap.subBass808.confidence >= 0.65f &&
                        snap.leadMelody.confidence >= 0.72f &&
                        snap.percussionAir.confidence >= 0.68f
                },
                verifyPosition = { _, snap ->
                    snap.subBass808.primaryNode == SpeakerNode.SUB &&
                        snap.leadMelody.primaryNode in setOf(SpeakerNode.FL, SpeakerNode.FR, SpeakerNode.L, SpeakerNode.R) &&
                        snap.percussionAir.primaryNode in setOf(SpeakerNode.SL, SpeakerNode.SR)
                }
            ),
            // 13. IMAX Movie Dialogue + LFE Rumble
            Scenario(
                name = "IMAX Movie Dialogue + LFE",
                frames = List(10) {
                    buildSyntheticFft(listOf(48f to 96f, 340f to 102f, 680f to 76f))
                },
                mode = SoundSeparationMode.CINEMA_SPATIAL,
                trackTitle = "Dune Part Two IMAX Trailer",
                packageName = "com.netflix.mediaclient",
                verifyStem = { d, snap ->
                    d.isMovieContextActive &&
                        snap.leadVocals.confidence >= 0.74f &&
                        snap.subBass808.confidence >= 0.65f
                },
                verifyPosition = { _, snap ->
                    snap.leadVocals.primaryNode == SpeakerNode.C &&
                        snap.leadVocals.posX in 0.47f..0.53f &&
                        snap.subBass808.primaryNode == SpeakerNode.SUB
                }
            ),
            // 14. Movie Action SFX + Rain Surround Atmos
            Scenario(
                name = "Movie Action SFX + Rain Atmos",
                frames = List(10) { idx ->
                    val rain = if (idx % 2 == 0) 98f else 36f
                    buildSyntheticFft(listOf(2300f to 96f, 9400f to rain, 11200f to rain * 0.85f))
                },
                mode = SoundSeparationMode.CINEMA_SPATIAL,
                trackTitle = "Blade Runner Action Rain Scene",
                packageName = "com.amazon.avod.thirdpartyclient",
                verifyStem = { d, snap ->
                    d.isMovieContextActive &&
                        snap.leadMelody.confidence >= 0.72f &&
                        snap.percussionAir.confidence >= 0.70f
                },
                verifyPosition = { _, snap ->
                    snap.leadMelody.primaryNode in setOf(SpeakerNode.FL, SpeakerNode.FR, SpeakerNode.L, SpeakerNode.R) &&
                        snap.percussionAir.primaryNode in setOf(SpeakerNode.SL, SpeakerNode.SR) &&
                        hypot(
                            (snap.leadMelody.posX - snap.percussionAir.posX).toDouble(),
                            (snap.leadMelody.posY - snap.percussionAir.posY).toDouble()
                        ) >= 0.22
                }
            )
        )

        var stemPasses = 0
        var posPasses = 0
        val failedDetails = mutableListOf<String>()

        for (sc in scenarios) {
            decoder.reset()
            var clock = 10_000L
            for (frame in sc.frames) {
                decoder.decodeRawFftZeroAlloc(
                    fft = frame,
                    samplingRate = 48_000,
                    nowMs = clock,
                    trackTitle = sc.trackTitle,
                    soundSeparationMode = sc.mode,
                    masterX = 0.50f,
                    masterY = 0.50f,
                    trackPackageName = sc.packageName
                )
                clock += 45L
            }
            val snap = decoder.buildStemSeparationSnapshot()
            val stemOk = sc.verifyStem(decoder, snap)
            val posOk = sc.verifyPosition(decoder, snap)
            if (stemOk) stemPasses++ else failedDetails.add("STEM FAIL [${sc.name}]: dom=${decoder.dominantInstrumentRole} sub=${snap.subBass808.confidence} kick=${snap.bassDrumKick.confidence} voc=${snap.leadVocals.confidence} mel=${snap.leadMelody.confidence} air=${snap.percussionAir.confidence} pad=${snap.padsHarmonium.confidence} snr=${snap.snareClap.confidence}")
            if (posOk) posPasses++ else failedDetails.add("POS FAIL [${sc.name}]: voc=(${snap.leadVocals.primaryNode},${snap.leadVocals.posX},${snap.leadVocals.posY}) mel=(${snap.leadMelody.primaryNode},${snap.leadMelody.posX},${snap.leadMelody.posY}) air=(${snap.percussionAir.primaryNode},${snap.percussionAir.posX},${snap.percussionAir.posY}) pad=(${snap.padsHarmonium.primaryNode},${snap.padsHarmonium.posX},${snap.padsHarmonium.posY})")
        }

        val stemAccPct = stemPasses * 100.0 / scenarios.size
        val posAccPct = posPasses * 100.0 / scenarios.size
        assertTrue(
            "Multi-stem separation accuracy must be >= 92% (actual=${"%.1f".format(stemAccPct)}%). Failures: $failedDetails",
            stemAccPct >= 92.0
        )
        assertTrue(
            "360° sound position accuracy must be >= 92% (actual=${"%.1f".format(posAccPct)}%). Failures: $failedDetails",
            posAccPct >= 92.0
        )
    }

    @Test
    fun test02_fullStudioEqOutperformsDolbySynergyWithZeroClippingAndDeadCenterVocals() {
        val dsp = HardwareDspController()
        val decoder = InstrumentPositionDecoder()

        // Feed dense multi-stem song frame (Sub 808 + Kick + Vocals + Bansuri + Hi-Hats + Snare)
        var clock = 10_000L
        repeat(10) { idx ->
            val hit = if (idx % 2 == 0) 104f else 22f
            val fft = buildSyntheticFft(
                peaksHzAmp = listOf(
                    54f to 100f,
                    120f to hit,
                    340f to 96f,
                    680f to 76f,
                    2200f to 102f,
                    9600f to hit * 0.90f
                ),
                broadBandsHzAmp = listOf(Triple(260f, 880f, 26f))
            )
            decoder.decodeRawFftZeroAlloc(
                fft = fft,
                samplingRate = 48_000,
                nowMs = clock,
                trackTitle = "Pahari Nati Full Studio Master",
                soundSeparationMode = SoundSeparationMode.AUTO_AI,
                masterX = 0.50f,
                masterY = 0.50f,
                trackPackageName = "com.spotify.music"
            )
            clock += 45L
        }

        dsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = decoder,
            aiAccessEnabled = true,
            soundSeparationEnabled = true
        )
        dsp.updateTrainedSeparationWeightsZeroAlloc(
            vocal = 1.15f,
            subBass = 1.12f,
            bassDrum = 1.16f,
            melody = 1.18f,
            airPercussion = 1.15f
        )

        val targets = listOf(
            AudioTarget.BLUETOOTH to DeviceProfile.defaultForKind(ConnectedOutputKind.BLUETOOTH_HEADPHONES, "Sony WH-1000XM5"),
            AudioTarget.BLUETOOTH to DeviceProfile.defaultForKind(ConnectedOutputKind.BLUETOOTH_SPEAKER, "Boult BassBox Q60"),
            AudioTarget.PHONE_SPEAKER to DeviceProfile.defaultForKind(ConnectedOutputKind.PHONE_SPEAKER, "Phone Internal Speaker")
        )

        for ((target, baseProfile) in targets) {
            val profile = baseProfile.copy(
                soundSeparationEnabled = true,
                soundSeparationMode = SoundSeparationMode.AUTO_AI,
                spatializerEnabled = true,
                spatialWidth = 1.25f,
                truePeakLimiterEnabled = true
            )

            // A) Full Studio EQ mode (Dolby Synergy OFF)
            val (fullL, fullR) = dsp.computeSeparatedChannelPostEq(
                profile = profile,
                effectiveTarget = target,
                masterX = 0.50f,
                masterY = 0.50f,
                dolbySynergyActive = false
            )
            val bassDrumPunchDb = dsp.lastAppliedBassDrumPunchDb
            val limiterCeilingDb = dsp.lastAppliedLimiterCeilingDb

            // B) Dolby Atmos Synergy cooperative mode (Dolby Synergy ON)
            val (dolbyL, dolbyR) = dsp.computeSeparatedChannelPostEq(
                profile = profile,
                effectiveTarget = target,
                masterX = 0.50f,
                masterY = 0.50f,
                dolbySynergyActive = true
            )

            // Zero NaN/Infinity across every band
            for (b in 0 until 8) {
                assertTrue("Full L[$b] finite", fullL[b].isFinite())
                assertTrue("Full R[$b] finite", fullR[b].isFinite())
                assertTrue("Dolby L[$b] finite", dolbyL[b].isFinite())
                assertTrue("Dolby R[$b] finite", dolbyR[b].isFinite())
            }

            // Dead-center vocal lock (Band 3: 360-1100 Hz)
            assertEquals("Vocals must stay dead-center (L == R) on $target", fullL[3], fullR[3], 0.001f)
            assertEquals("Dolby Synergy vocals must stay dead-center", dolbyL[3], dolbyR[3], 0.001f)

            // Mud pocket carved cleanly (Band 2: 220-360 Hz)
            assertTrue("Mud carve must be <= -2.0 dB on $target (got ${fullL[2]})", fullL[2] <= -2.0f)
            assertTrue("Independent Bass Drum / Kick punch must be finite & positive (got $bassDrumPunchDb)", bassDrumPunchDb.isFinite() && bassDrumPunchDb >= 0.4f)
            if (target == AudioTarget.PHONE_SPEAKER) {
                assertTrue("Phone speaker sub excursion guard Band 0 <= -3.0 dB", fullL[0] <= -3.0f)
                assertTrue("Phone speaker mud carve <= -3.0 dB", fullL[2] <= -3.0f)
            } else {
                assertTrue("Non-phone sub-bass anchor Band 0 >= +1.5 dB", fullL[0] >= 1.5f)
            }

            // Full Studio EQ delivers strictly stronger stereo separation than Dolby Synergy cooperative cap
            val fullMelodySpread = abs(fullL[4] - fullR[4])
            val dolbyMelodySpread = abs(dolbyL[4] - dolbyR[4])
            val fullAirSpread = abs(fullL[6] - fullR[6])
            val dolbyAirSpread = abs(dolbyL[6] - dolbyR[6])

            assertTrue(
                "Full Studio EQ melody separation (${"%.2f".format(fullMelodySpread)} dB) must outperform Dolby Synergy (${"%.2f".format(dolbyMelodySpread)} dB) on $target",
                fullMelodySpread > dolbyMelodySpread + 1.2f
            )
            assertTrue(
                "Full Studio EQ air/percussion separation (${"%.2f".format(fullAirSpread)} dB) must outperform Dolby Synergy (${"%.2f".format(dolbyAirSpread)} dB) on $target",
                fullAirSpread > dolbyAirSpread + 0.6f
            )
            assertTrue("Full Studio EQ melody spread >= 5.5 dB on $target (got $fullMelodySpread)", fullMelodySpread >= 5.5f)
            assertTrue("True-Peak Limiter ceiling safe (<= -0.3 dBTP) on $target (got $limiterCeilingDb)", limiterCeilingDb.isFinite() && limiterCeilingDb <= -0.3f)
        }
    }

    @Test
    fun test03_selfImprovingAiTrainsWeightsPersistsAndImprovesDspSeparation() {
        val critic = SelfImprovingAcousticCritic()
        val storageDir = File(app.filesDir, "ultimate_ai_training_storage").apply { mkdirs() }
        val storage = StudioStorageRepository(storageDir)

        // Diverse problematic mixes to teach the offline AI critic:
        // muddy low-mids, harsh 4-6 kHz treble, recessed vocals, dark highs, thin sub-bass
        val trainingSpectra = listOf(
            floatArrayOf(0.82f, 1.35f, 1.42f, 0.55f, 0.62f, 0.70f, 0.64f), // Muddy + recessed vocals
            floatArrayOf(0.88f, 0.90f, 0.72f, 0.78f, 1.38f, 1.48f, 0.72f), // Harsh upper-mids
            floatArrayOf(0.42f, 0.64f, 0.80f, 0.92f, 0.84f, 0.68f, 0.34f), // Thin sub + dark air
            floatArrayOf(0.96f, 1.28f, 1.34f, 0.58f, 1.26f, 1.30f, 0.45f)  // Dense muddy + harsh + dark
        )

        var residual = StudioStorageRepository.DeviceTasteResidual()
        var trained = critic.currentTrainedWeights()
        var clock = 20_000L
        repeat(3) {
            val (nextRes, nextWeights) = critic.runSelfTrainingEpoch(
                trainingSpectra7 = trainingSpectra,
                effectiveTarget = AudioTarget.BLUETOOTH,
                initialProfileBands10 = List(10) { 0f },
                initialResidual = residual,
                lockedBands10 = setOf(0), // Keep Band 0 locked to verify lock compliance!
                startTimeMs = clock
            )
            residual = nextRes
            trained = nextWeights
            clock += 200_000L
        }

        assertTrue("AI training epochs must advance (>= 4)", trained.trainingEpochs >= 4)
        assertEquals("Locked Band 0 delta must remain 0.0 dB", 0f, residual.bandDeltas[0], 0.0001f)
        assertEquals("Trained residual must persist 5 separation weights", 5, residual.trainedSepWeights.size)

        // All trained weights strictly bounded within [0.85..1.25]
        for (w in residual.trainedSepWeights) {
            assertTrue("Trained weight $w must stay inside [0.85..1.25]", w in 0.85f..1.25f)
        }
        assertTrue(
            "Self-training must actively adapt at least one separation weight away from 1.0f",
            residual.trainedSepWeights.any { abs(it - 1.0f) >= 0.015f }
        )

        // Verify compact JSON persistence & reload under 8 KB budget
        val key = "sony wh-1000xm5"
        storage.saveTasteResiduals(mapOf(key to residual))
        val reloaded = storage.loadTasteResiduals()[key]
        assertTrue("Reloaded taste residual must exist", reloaded != null)
        assertEquals("Reloaded trained weights count == 5", 5, reloaded!!.trainedSepWeights.size)
        for (i in 0 until 5) {
            assertEquals("Weight[$i] round-trip exact", residual.trainedSepWeights[i], reloaded.trainedSepWeights[i], 0.011f)
        }

        // Verify resetTrainedWeights restores neutral 1.0f
        critic.resetTrainedWeights()
        val resetW = critic.currentTrainedWeights()
        assertEquals(0, resetW.trainingEpochs)
        assertEquals(1.0f, resetW.vocalWeight, 0.0001f)
        assertEquals(1.0f, resetW.melodyWeight, 0.0001f)
    }

    @Test
    fun test04_universalCalibrationAcrossTwentyPhoneBrandsAndAudioProducts() {
        val bankDir = File(app.filesDir, "ultimate_device_test_bank")
        val manifold = DeviceAcousticManifold100M(bankDir)
        val phoneManifold = PhoneSpeakerManifold5M(bankDir)
        val songIq = StudioAudioRuntime.getSongIqEngine(app)
        val agent = DeviceMediaAgent(manifold, phoneManifold, songIq)

        try {
            manifold.ensureInitialized()
            assertEquals("Must preserve exact 96 measured seeds", 96, DeviceAcousticManifold100M.NUM_SEEDS)
            assertTrue("100M manifold file must stay < 1 MB", manifold.mappedBytes in 1 until 1_000_000)

            // 1. Universal Phone Brand Auto-Calibration via phoneHardwareHint (12 phone brands)
            val phoneModels = listOf(
                "Samsung SM-S938B Galaxy S25 Ultra" to "Galaxy Ultra",
                "Samsung Galaxy A55" to "Galaxy Ultra",
                "Google Pixel 9 Pro" to "Pixel Dual",
                "OnePlus 13" to "OnePlus Dual",
                "OPPO Find X8 Pro" to "OnePlus Dual",
                "Xiaomi 15 Ultra" to "Xiaomi Dual",
                "Redmi Note 14 Pro" to "Xiaomi Dual",
                "ASUS ROG Phone 9" to "Gaming Phone",
                "Sony Xperia 1 VI" to "Gaming Phone",
                "Vivo X100 Pro" to "Vivo / Nothing",
                "Nothing Phone 2" to "Vivo / Nothing",
                "Infinix Note 40 Pro" to "Vivo / Nothing"
            )
            for ((hwHint, expectedBrandTag) in phoneModels) {
                val match = manifold.matchOnConnect(
                    productName = "Phone Internal Speaker",
                    rawDeviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                    outputKind = ConnectedOutputKind.PHONE_SPEAKER,
                    preferredCategory = DeviceCategory100M.PHONE_SPEAKER,
                    phoneHardwareHint = hwHint
                )
                assertEquals("Phone '$hwHint' must match category PHONE_SPEAKER", DeviceCategory100M.PHONE_SPEAKER, match.category)
                assertEquals("Phone '$hwHint' must match calibrated brand family '$expectedBrandTag'", expectedBrandTag, match.brandTag)
                assertTrue("Phone '$hwHint' must achieve Tier 1 or Tier 2 match (got ${match.matchTier})", match.matchTier <= 2)
                assertTrue("Phone '$hwHint' must have speaker protection enabled", match.speakerProtection)
            }

            // 2. Universal External Audio Products (8 categories/products)
            val products = listOf(
                DetectedOutputDevice(AudioTarget.BLUETOOTH, "Apple AirPods Pro 3", ConnectedOutputKind.BLUETOOTH_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) to DeviceCategory100M.TWS_EARBUDS,
                DetectedOutputDevice(AudioTarget.BLUETOOTH, "Galaxy Buds3 Pro", ConnectedOutputKind.BLUETOOTH_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) to DeviceCategory100M.TWS_EARBUDS,
                DetectedOutputDevice(AudioTarget.BLUETOOTH, "Sony WH-1000XM5", ConnectedOutputKind.BLUETOOTH_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) to DeviceCategory100M.OVER_EAR_IEM,
                DetectedOutputDevice(AudioTarget.WIRED_USB, "FiiO KA13 USB DAC", ConnectedOutputKind.USB_DAC, AudioDeviceInfo.TYPE_USB_HEADSET) to DeviceCategory100M.OVER_EAR_IEM,
                DetectedOutputDevice(AudioTarget.BLUETOOTH, "Boult BassBox Q60", ConnectedOutputKind.BLUETOOTH_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) to DeviceCategory100M.PARTY_SPEAKER,
                DetectedOutputDevice(AudioTarget.BLUETOOTH, "JBL PartyBox 320", ConnectedOutputKind.BLUETOOTH_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) to DeviceCategory100M.PARTY_SPEAKER,
                DetectedOutputDevice(AudioTarget.BLUETOOTH, "Maruti Suzuki Car Audio", ConnectedOutputKind.BLUETOOTH_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) to DeviceCategory100M.CAR_AUDIO,
                DetectedOutputDevice(AudioTarget.BLUETOOTH, "Denon Home Theater", ConnectedOutputKind.BLUETOOTH_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) to DeviceCategory100M.HOME_THEATER
            )
            val neutralFft = floatArrayOf(0.8f, 0.9f, 0.7f, 0.85f, 0.85f, 0.75f, 0.7f)
            for ((dev, expectedCategory) in products) {
                val decision = agent.resolveForDeviceAndContent(
                    detected = dev,
                    manualOverrides = emptyMap(),
                    savedPreferredProfile = null,
                    seedMemoryProfile = null,
                    track = MediaTrackInfo(title = "Test Song", artist = "Artist", packageName = "com.spotify.music"),
                    fft7 = neutralFft,
                    sensitivity = MidShiftSensitivity.NORMAL,
                    aiAccessEnabled = true,
                    aiAutoEqEnabled = true,
                    smartAutoActive = false,
                    aiPresetsEnabled = true,
                    aiMasterDspEnabled = true,
                    aiIndustryRackEnabled = true,
                    aiMsImagerEnabled = true,
                    aiSubExciterEnabled = true,
                    aiMultibandGlueEnabled = true,
                    aiTruePeakLimiterEnabled = true,
                    aiLrBalanceEnabled = true,
                    aiBetaDspEnabled = true,
                    aiSpatial3dEnabled = true,
                    allowFlowAi = true,
                    userOverrodeMaster = false,
                    userOverrodeBeta = false,
                    userOverrodeSpatial = false,
                    userOverrodeStereo = false,
                    userOverrodePresets = false,
                    userOverrodeIndustryRack = false,
                    userOverrodeMsImager = false,
                    userOverrodeSubExciter = false,
                    userOverrodeMultibandGlue = false,
                    userOverrodeTruePeakLimiter = false,
                    userOverrodeLrBalance = false,
                    userOverrodeFlowMap = false,
                    lockedFlowNodes = emptySet(),
                    userPresets = emptyList(),
                    hiddenBuiltInPresetIds = emptySet(),
                    userPinnedBassBoost = false,
                    userPinnedVocalClarity = false,
                    userPinnedTrebleAir = false,
                    userPinnedSpeakerProtection = false,
                    dolbySynergyActive = false
                )
                assertEquals("Product '${dev.deviceName}' must classify as $expectedCategory", expectedCategory, decision.classification.category)
                assertEquals("Product '${dev.deviceName}' 100M match must share category", expectedCategory, decision.match100M.category)
                assertTrue("Product '${dev.deviceName}' bands must be finite", decision.baseProfile.bands.all { it.isFinite() })
            }
        } finally {
            manifold.close()
            phoneManifold.close()
        }
    }

    @Test
    fun test05_ramBatteryOptimizationAndFullViewModelSongPlaybackVerification() {
        val decoder = InstrumentPositionDecoder()
        val critic = SelfImprovingAcousticCritic()
        val fft = buildSyntheticFft(
            peaksHzAmp = listOf(55f to 92f, 125f to 88f, 350f to 94f, 700f to 74f, 2100f to 96f, 9400f to 84f)
        )
        val fft7 = floatArrayOf(0.95f, 1.10f, 0.85f, 1.05f, 1.02f, 0.92f, 0.86f)
        val flatBands = List(10) { 0f }

        // Run 500 rapid frames and verify strict RAM ceiling (< 12 MB delta) and zero errors
        System.gc()
        val memBefore = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        var t = 10_000L
        repeat(500) {
            decoder.decodeRawFftZeroAlloc(
                fft = fft,
                samplingRate = 48_000,
                nowMs = t,
                trackTitle = "Stress Frame Song",
                soundSeparationMode = SoundSeparationMode.AUTO_AI,
                masterX = 0.50f,
                masterY = 0.50f,
                trackPackageName = "com.spotify.music"
            )
            critic.observeSpectrumFrame(
                fft7 = fft7,
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfileBands10 = flatBands,
                existingResidual = null,
                lockedBands10 = emptySet(),
                nowMs = t
            )
            t += 35L
        }
        System.gc()
        val memAfter = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        val deltaMb = (memAfter - memBefore).coerceAtLeast(0L) / (1024.0 * 1024.0)
        assertTrue("500-frame DSP+AI loop heap growth must stay < 12 MB (actual=${"%.2f".format(deltaMb)} MB)", deltaMb < 12.0)

        // End-to-end ViewModel playback check: Master AI Access ON vs OFF + zero-alloc Pipeline snapshot
        val vm = StudioEqViewModel(app)
        vm.setAiAccessEnabled(true)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Rohru Jana Pahari Nati",
                artist = "Kuldeep Sharma",
                packageName = "com.google.android.youtube",
                isPlaying = true
            )
        )
        vm.handleLiveSpectrumFrame(fft7, 100_000L)
        val onState = vm.uiState.value
        assertTrue("AI Access ON keeps valid 10-band EQ", onState.profile.bands.size == 10 && onState.profile.bands.all { it.isFinite() })
        assertTrue("AI Access ON keeps valid 15-band EQ", onState.profile.bands15.size == 15 && onState.profile.bands15.all { it.isFinite() })
        assertTrue("AI Access ON keeps True-Peak Limiter enabled", onState.profile.truePeakLimiterEnabled)

        // Verify Pipeline snapshot refresh uses zero-alloc confidence getters cleanly
        StudioEqPipeline.refreshSnapshotFromRuntime(
            profile = onState.profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = onState.bypass,
            aiAccessEnabled = onState.aiAccessEnabled
        )
        val snap = StudioEqPipeline.snapshot.value
        assertTrue("Pipeline snapshot vocal confidence valid", snap.decodedVocalConfidence in 0f..1f)

        // Master AI Access = OFF freezes automated changes immediately
        vm.setAiAccessEnabled(false)
        val frozenBands = vm.uiState.value.profile.bands.toList()
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Skrillex Bangarang EDM",
                artist = "Skrillex",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        vm.handleLiveSpectrumFrame(floatArrayOf(1.35f, 1.30f, 0.70f, 0.80f, 1.15f, 1.25f, 1.20f), 115_000L)
        assertEquals("Turning Master AI Access OFF must immediately freeze EQ bands", frozenBands, vm.uiState.value.profile.bands)
        assertFalse("Master AI Access must stay OFF", vm.uiState.value.aiAccessEnabled)
    }
}
