package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.data.StudioStorageRepository
import com.example.dsp.HardwareDspController
import com.example.dsp.InstrumentPositionDecoder
import com.example.dsp.SelfImprovingAcousticCritic
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceProfile
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.SoundSeparationMode
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SoundSeparationSelfImprovingAiOptimizationTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        StudioAudioRuntime.releaseHardwareAndBanks()
    }

    @Test
    fun verifyFiveStemSeparationSelfImprovingAiGenrePresetsAndRamCpuOptimizations() {
        // 1. 5-Stem Sound Separation & 360° Positioning Accuracy
        val decoder = InstrumentPositionDecoder()
        val dsp = HardwareDspController()
        val sampleRate = 48_000

        // Stem 1 & 2: Sub-Bass 808 (55 Hz) + Bass Drum Kick/Dhol transient (115 Hz)
        val quietFloor = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 200f,
            primaryAmplitude = 10,
            noiseFloorAmplitude = 2
        )
        val subKickBurst = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 55f,
            primaryAmplitude = 122,
            secondaryFreqHz = 115f,
            secondaryAmplitude = 116,
            bandSpreadBins = 2,
            noiseFloorAmplitude = 2
        )
        for (tick in 0 until 8) {
            val frame = if (tick % 2 == 0) quietFloor else subKickBurst
            decoder.decodeRawFftZeroAlloc(
                fft = frame,
                samplingRate = sampleRate,
                nowMs = 10_000L + tick * 60L,
                trackTitle = "Kullu Manali Pahari Nati",
                trackArtist = "Kuldeep Sharma",
                soundSeparationMode = SoundSeparationMode.PAHARI_FOLK
            )
            dsp.updateDecodedInstrumentWeightsZeroAlloc(
                decoder = decoder,
                aiAccessEnabled = true,
                soundSeparationEnabled = true
            )
        }
        val sub808Weight = dsp.decodedSubBass808Weight
        val kickDholWeight = dsp.decodedKickDholSubWeight
        assertTrue("Sub-bass 808 stem must be separated (> 0.15, got $sub808Weight)", sub808Weight > 0.15f)
        assertTrue("Kick/Dhol stem must be separated (> 0.20, got $kickDholWeight)", kickDholWeight > 0.20f)

        // Stem 3: Lead Vocals (480 Hz fundamental + 960 Hz 2f0 harmonic)
        val vocalFrame = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 480f,
            primaryAmplitude = 122,
            secondaryFreqHz = 960f,
            secondaryAmplitude = 96,
            bandSpreadBins = 2,
            noiseFloorAmplitude = 2
        )
        for (tick in 0 until 6) {
            decoder.decodeRawFftZeroAlloc(
                fft = vocalFrame,
                samplingRate = sampleRate,
                nowMs = 12_000L + tick * 60L,
                trackTitle = "Kullu Manali Pahari Nati",
                trackArtist = "Kuldeep Sharma",
                soundSeparationMode = SoundSeparationMode.PAHARI_FOLK
            )
            dsp.updateDecodedInstrumentWeightsZeroAlloc(decoder, aiAccessEnabled = true, soundSeparationEnabled = true)
        }
        val vocalWeight = dsp.decodedVocalCenterWeight
        assertTrue("Lead vocal stem must be separated (> 0.25, got $vocalWeight)", vocalWeight > 0.25f)

        // Stem 4 & 5: Melody/Bansuri (2.2 kHz) + Percussion/Air (9.5 kHz)
        val melodyAirFrame = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 2200f,
            primaryAmplitude = 116,
            secondaryFreqHz = 9500f,
            secondaryAmplitude = 106,
            bandSpreadBins = 6,
            noiseFloorAmplitude = 2
        )
        for (tick in 0 until 6) {
            decoder.decodeRawFftZeroAlloc(
                fft = melodyAirFrame,
                samplingRate = sampleRate,
                nowMs = 14_000L + tick * 60L,
                trackTitle = "Kullu Manali Pahari Nati",
                trackArtist = "Kuldeep Sharma",
                soundSeparationMode = SoundSeparationMode.PAHARI_FOLK
            )
            dsp.updateDecodedInstrumentWeightsZeroAlloc(decoder, aiAccessEnabled = true, soundSeparationEnabled = true)
        }
        val melodyWeight = dsp.decodedBansuriMelodyWeight
        val airWeight = dsp.decodedPercussionAirWeight
        assertTrue("Melody stem must be separated (> 0.20, got $melodyWeight)", melodyWeight > 0.20f)
        assertTrue("Percussion/Air stem must be separated (> 0.15, got $airWeight)", airWeight > 0.15f)

        val sepProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            profileName = "Separation Verification",
            bands = listOf(3.0f, 2.5f, 1.0f, -0.5f, 0.5f, 1.5f, 2.2f, 2.5f, 2.0f, 1.8f),
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.PAHARI_FOLK,
            truePeakLimiterEnabled = true,
            limiterCeilingDb = -0.5f
        )
        val (leftPost, rightPost) = dsp.computeSeparatedChannelPostEq(
            profile = sepProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.65f,
            masterY = 0.35f,
            dolbySynergyActive = false
        )
        assertEquals("Sub-bass Band 0 must stay phase-locked (L == R)", leftPost[0], rightPost[0], 0.001f)
        assertEquals("Lead vocal Band 3 must stay centered (0.0 dB L/R drift)", leftPost[3], rightPost[3], 0.001f)
        assertTrue("Low-mid Band 2 mud carve must be active (< -1.2 dB, got ${dsp.lastAppliedMudCarveDb})", dsp.lastAppliedMudCarveDb <= -1.2f)
        val melodyDelta = leftPost[4] - rightPost[4]
        val airDelta = leftPost[6] - rightPost[6]
        assertTrue(
            "Melody Band 4/5 and Percussion/Air Band 6/7 must pan to opposite stereo quadrants (melodyDelta=$melodyDelta, airDelta=$airDelta)",
            melodyDelta * airDelta <= 0f && abs(melodyDelta - airDelta) > 0.5f
        )
        assertTrue(
            "All 8 Post-EQ bands must stay finite and within safe ±6.0 dB ceiling",
            leftPost.all { it.isFinite() && it in -6.0f..6.0f } && rightPost.all { it.isFinite() && it in -6.0f..6.0f }
        )

        // 2. Self-Improving Sound-Engineering AI & Persistent Weight Training (< 8 KB JSON)
        val critic = SelfImprovingAcousticCritic()
        val stressedFft7 = floatArrayOf(0.88f, 0.92f, 1.45f, 0.42f, 1.42f, 1.38f, 0.35f)
        val initialBands = listOf(4.5f, 4.2f, 3.2f, 0.5f, 0.5f, -2.2f, -2.2f, 3.8f, 3.6f, 0.5f)
        val workingBands = initialBands.toMutableList()
        var currentResidual = StudioStorageRepository.DeviceTasteResidual()
        var firstQualityScore = -1
        var finalQualityScore = -1
        var firstEmaScore = 0f
        var finalEmaScore = 0f

        var simNowMs = 100_000L
        for (cycle in 0 until 6) {
            var proposal: SelfImprovingAcousticCritic.SelfRefinementProposal? = null
            for (frame in 0 until SelfImprovingAcousticCritic.MIN_FRAMES_PER_WINDOW) {
                simNowMs += 40L
                val p = critic.observeSpectrumFrame(
                    fft7 = stressedFft7,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    currentProfileBands10 = workingBands,
                    existingResidual = currentResidual,
                    lockedBands10 = emptySet(),
                    nowMs = simNowMs
                )
                if (p != null) {
                    proposal = p
                }
            }
            simNowMs += SelfImprovingAcousticCritic.REFINEMENT_COOLDOWN_MS + 100L
            if (proposal != null) {
                if (firstQualityScore < 0) {
                    firstQualityScore = proposal.qualitySnapshot.qualityScore
                    firstEmaScore = proposal.qualitySnapshot.emaRewardScore
                }
                for (i in 0 until 10) {
                    workingBands[i] = (workingBands[i] + proposal.bandMicroDeltas10[i]).coerceIn(-9f, 9f)
                }
                for (w in proposal.trainedSepWeights5) {
                    assertTrue(
                        "Trained separation weight=$w must stay bounded in [0.85..1.25]",
                        w in 0.85f..1.25f
                    )
                }
                currentResidual = StudioStorageRepository.DeviceTasteResidual(
                    bandDeltas = List(10) { i -> workingBands[i] - initialBands[i] },
                    spatialWidthDelta = currentResidual.spatialWidthDelta + proposal.spatialWidthMicroDelta,
                    trainedSepWeights = proposal.trainedSepWeights5,
                    sampleCount = proposal.qualitySnapshot.trainingEpochs
                )
                // Simulate acoustic response improving as EQ cuts mud/harshness and boosts vocal/air
                stressedFft7[2] = (stressedFft7[2] * 0.90f).coerceAtLeast(0.45f)
                stressedFft7[4] = (stressedFft7[4] * 0.91f).coerceAtLeast(0.55f)
                stressedFft7[5] = (stressedFft7[5] * 0.91f).coerceAtLeast(0.55f)
                stressedFft7[3] = (stressedFft7[3] * 1.08f).coerceAtMost(0.92f)
                stressedFft7[6] = (stressedFft7[6] * 1.10f).coerceAtMost(0.85f)
                finalQualityScore = proposal.qualitySnapshot.qualityScore
                finalEmaScore = proposal.qualitySnapshot.emaRewardScore
            }
        }
        assertTrue(
            "Self-Improving Critic quality score must improve across epochs (before=$firstQualityScore, after=$finalQualityScore)",
            finalQualityScore > firstQualityScore
        )

        val tempDir = File(app.cacheDir, "self_improving_taste_test").apply { deleteRecursively(); mkdirs() }
        val repo = StudioStorageRepository(tempDir)
        repo.saveTasteResiduals(mapOf("BLUETOOTH_SPEAKER:boult_bassbox" to currentResidual))
        val residualFile = File(tempDir, "device_taste_residuals.json")
        assertTrue("Persisted taste residual file must exist and stay < 8 KB", residualFile.exists() && residualFile.length() in 1..8192)
        val reloaded = repo.loadTasteResiduals()["BLUETOOTH_SPEAKER:boult_bassbox"]!!
        assertEquals(5, reloaded.trainedSepWeights.size)
        for (i in 0 until 5) {
            assertEquals(currentResidual.trainedSepWeights[i], reloaded.trainedSepWeights[i], 0.01f)
        }

        // Verify learnedTasteResidual.trainedSepWeights feeds back into SongIqEngine synthesis
        StudioEqPipeline.initializeManifoldsOffMain(app)
        val songIq = StudioAudioRuntime.getSongIqEngine(app)
        fun synthesize(
            track: MediaTrackInfo,
            target: AudioTarget,
            kind: ConnectedOutputKind,
            profile: DeviceProfile,
            fft7: FloatArray,
            tasteResidual: StudioStorageRepository.DeviceTasteResidual? = null
        ) = songIq.synthesizeForTrack(
            track = track,
            effectiveTarget = target,
            currentProfile = profile,
            fft7 = fft7,
            sensitivity = MidShiftSensitivity.NORMAL,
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
            aiAllowsPresets = true,
            aiAllowsMaster = true,
            aiAllowsIndustryRack = true,
            aiAllowsMsImager = true,
            aiAllowsSubExciter = true,
            aiAllowsMultibandGlue = true,
            aiAllowsTruePeakLimiter = true,
            aiAllowsLrBalance = true,
            aiAllowsBeta = true,
            aiAllowsSpatial = true,
            aiAllowsFlowMap = true,
            userPresets = emptyList(),
            outputKind = kind,
            learnedTasteResidual = tasteResidual
        )

        val baseSynthesis = synthesize(
            track = MediaTrackInfo(
                title = "Studio Reference Track",
                artist = "Test Artist",
                genre = "Pop",
                packageName = "com.spotify.music",
                isPlaying = true
            ),
            target = AudioTarget.BLUETOOTH,
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
            profile = sepProfile,
            fft7 = floatArrayOf(0.62f, 0.65f, 0.50f, 0.68f, 0.66f, 0.64f, 0.58f),
            tasteResidual = null
        )
        val boostedSepResidual = StudioStorageRepository.DeviceTasteResidual(
            bandDeltas = List(10) { 0f },
            spatialWidthDelta = 0f,
            trainedSepWeights = listOf(1.22f, 1.20f, 1.20f, 1.18f, 1.18f),
            sampleCount = 6
        )
        val trainedSynthesis = synthesize(
            track = MediaTrackInfo(
                title = "Studio Reference Track",
                artist = "Test Artist",
                genre = "Pop",
                packageName = "com.spotify.music",
                isPlaying = true
            ),
            target = AudioTarget.BLUETOOTH,
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
            profile = sepProfile,
            fft7 = floatArrayOf(0.62f, 0.65f, 0.50f, 0.68f, 0.66f, 0.64f, 0.58f),
            tasteResidual = boostedSepResidual
        )
        assertTrue(
            "Critic trainedSepWeights must boost synthesized vocal focus & sub/punch clarity",
            trainedSynthesis.stereoVocalCenterFocus > baseSynthesis.stereoVocalCenterFocus &&
                trainedSynthesis.subExciterAmt > baseSynthesis.subExciterAmt
        )

        // 3. Explicit Genre Data & Multi-Signal Genre Guess -> Best 236 Industry Preset Selection
        val pahariDecision = synthesize(
            track = MediaTrackInfo(
                title = "Shimla Pahari Nati Nonstop",
                artist = "Kuldeep Sharma",
                genre = "Pahari Folk",
                packageName = "com.google.android.apps.youtube.music",
                isPlaying = true
            ),
            target = AudioTarget.BLUETOOTH,
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
            profile = sepProfile,
            fft7 = floatArrayOf(0.68f, 0.86f, 0.52f, 0.78f, 0.76f, 0.72f, 0.65f)
        )
        val edmGuessedDecision = synthesize(
            track = MediaTrackInfo(
                title = "Festival Mainstage Drop (Official Audio)",
                artist = "Martin Garrix",
                genre = "", // Blank explicit genre -> guessed from title/artist/FFT/BPM
                packageName = "com.google.android.youtube",
                isPlaying = true
            ),
            target = AudioTarget.BLUETOOTH,
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
            profile = sepProfile,
            fft7 = floatArrayOf(0.95f, 0.92f, 0.46f, 0.58f, 0.66f, 0.84f, 0.88f)
        )
        val podcastDecision = synthesize(
            track = MediaTrackInfo(
                title = "Episode #412: Deep Tech Interview",
                artist = "Lex Podcast",
                genre = "Podcast",
                packageName = "com.spotify.music",
                isPlaying = true
            ),
            target = AudioTarget.PHONE_SPEAKER,
            kind = ConnectedOutputKind.PHONE_SPEAKER,
            profile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER),
            fft7 = floatArrayOf(0.22f, 0.28f, 0.45f, 0.88f, 0.84f, 0.62f, 0.35f)
        )
        assertTrue("Pahari track must select a matched preset from the 236 catalog", !pahariDecision.matchedPresetTitle.isNullOrBlank())
        assertTrue("Guessed EDM track must select a matched preset from the 236 catalog", !edmGuessedDecision.matchedPresetTitle.isNullOrBlank())
        assertEquals("Podcast track must select VOCAL_CLARITY Master DSP mode", MasterDspMode.VOCAL_CLARITY, podcastDecision.masterDsp)

        // 4. RAM, CPU & Battery Optimization Checks
        // 4a. Lazy CoreTenBandDspEngine on startup
        StudioAudioRuntime.releaseHardwareAndBanks()
        StudioEqPipeline.initializeManifoldsOffMain(app)
        assertFalse(
            "CoreTenBandDspEngine must stay uninitialized (lazy) after initializeManifoldsOffMain",
            StudioAudioRuntime.isCoreDspEngineInitializedForTest()
        )
        val vm = StudioEqViewModel(app)
        vm.resetLearnedTasteForActiveDevice()
        // 4b. Cached Dolby Synergy profile shaping (O(1) identity reuse)
        val shaped1 = dsp.shapeProfileForDolbySynergy(sepProfile, synergyActive = true)
        val shaped2 = dsp.shapeProfileForDolbySynergy(sepProfile, synergyActive = true)
        assertSame(
            "shapeProfileForDolbySynergy must return cached instance with 0 allocations when input profile is unchanged",
            shaped1,
            shaped2
        )

        println("=== STUDIO EQ OPTIMIZATION & SELF-IMPROVING AI VERIFICATION REPORT ===")
        println("[PASS] 5-Stem Separation: sub808=$sub808Weight, kick=$kickDholWeight, vocal=$vocalWeight, melody=$melodyWeight, air=$airWeight")
        println("[PASS] 360° Post-EQ: Vocal L/R drift=${abs(leftPost[3] - rightPost[3])} dB, MudCarve=${dsp.lastAppliedMudCarveDb} dB, MelodyDelta=$melodyDelta dB vs AirDelta=$airDelta dB")
        println("[PASS] Self-Improving Critic Quality Score: Before=$firstQualityScore (EMA=$firstEmaScore) -> After=$finalQualityScore (EMA=$finalEmaScore) (Persisted JSON=${residualFile.length()} bytes < 8 KB)")
        println("[PASS] Genre -> 236 Preset Auto-Selection: Pahari='${pahariDecision.matchedPresetTitle}', EDM='${edmGuessedDecision.matchedPresetTitle}', Podcast='${podcastDecision.matchedPresetTitle}'")
        println("[PASS] RAM/CPU Optimizations: Lazy CoreTenBandDspEngine=true, Dolby Profile Cache Identity Reuse=true")
    }
}
