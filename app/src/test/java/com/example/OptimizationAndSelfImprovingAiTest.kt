package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.data.StudioStorageRepository
import com.example.dsp.CentroidBankEngine
import com.example.dsp.HardwareDspController
import com.example.dsp.SelfImprovingAcousticCritic
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.DeviceProfile
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import com.example.model.SpeakerNode
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OptimizationAndSelfImprovingAiTest {

    @Test
    fun selfImprovingCritic_fixesMudHarshnessDarkness_andHonorsSafetyCeilings() {
        val critic = SelfImprovingAcousticCritic()
        val flatBands = List(10) { 0f }

        // 1. Silent frames must be ignored (never corrupt learned calibration)
        val silent = floatArrayOf(0.02f, 0.03f, 0.02f, 0.02f, 0.01f, 0.01f, 0.01f)
        for (i in 0 until 24) {
            assertNull(
                "Silent frames must not trigger self-improvement",
                critic.observeSpectrumFrame(silent, AudioTarget.BLUETOOTH, flatBands, null, emptySet(), nowMs = 1_000L + i * 50L)
            )
        }

        // 2. Muddy low-mid spectrum (250 Hz excess) -> trims Band 3 (250 Hz) smoothly <= 0.12 dB
        val muddy = floatArrayOf(0.55f, 0.60f, 1.55f, 0.58f, 0.55f, 0.55f, 0.50f)
        var mudProposal: SelfImprovingAcousticCritic.SelfRefinementProposal? = null
        for (i in 0 until SelfImprovingAcousticCritic.MIN_FRAMES_PER_WINDOW) {
            mudProposal = critic.observeSpectrumFrame(
                fft7 = muddy,
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfileBands10 = flatBands,
                existingResidual = null,
                lockedBands10 = emptySet(),
                nowMs = 10_000L + i * 50L
            )
        }
        assertNotNull("Muddy active mix should produce a self-refinement proposal", mudProposal)
        val mud = mudProposal!!
        assertTrue("250 Hz band should be trimmed for mud freedom", mud.bandMicroDeltas10[3] < -0.03f)
        assertTrue("Single-cycle micro-delta must never exceed ±0.12 dB", abs(mud.bandMicroDeltas10[3]) <= 0.1201f)

        // 3. Harsh 4-8 kHz spectrum -> smooths Bands 7 & 8 while respecting locked band 7
        val harsh = floatArrayOf(0.55f, 0.58f, 0.55f, 0.62f, 1.65f, 1.45f, 0.70f)
        var harshProposal: SelfImprovingAcousticCritic.SelfRefinementProposal? = null
        for (i in 0 until SelfImprovingAcousticCritic.MIN_FRAMES_PER_WINDOW) {
            harshProposal = critic.observeSpectrumFrame(
                fft7 = harsh,
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfileBands10 = flatBands,
                existingResidual = null,
                lockedBands10 = setOf(7),
                nowMs = 25_000L + i * 50L
            )
        }
        assertNotNull("Harsh mix should produce a de-harshing proposal", harshProposal)
        val harshProp = harshProposal!!
        assertEquals("Locked Band 7 must receive strictly 0.0 dB delta", 0f, harshProp.bandMicroDeltas10[7], 0.0001f)
        assertTrue("Unlocked Band 8 should still be smoothed", harshProp.bandMicroDeltas10[8] < -0.02f)

        // 4. Phone Speaker micro-driver safety: thin spectrum must NEVER boost 31-62 Hz on PHONE_SPEAKER
        val thin = floatArrayOf(0.20f, 0.25f, 0.80f, 0.90f, 0.85f, 0.80f, 0.25f)
        var phoneProposal: SelfImprovingAcousticCritic.SelfRefinementProposal? = null
        for (i in 0 until SelfImprovingAcousticCritic.MIN_FRAMES_PER_WINDOW) {
            phoneProposal = critic.observeSpectrumFrame(
                fft7 = thin,
                effectiveTarget = AudioTarget.PHONE_SPEAKER,
                currentProfileBands10 = flatBands,
                existingResidual = null,
                lockedBands10 = emptySet(),
                nowMs = 45_000L + i * 50L
            )
        }
        assertNotNull("Thin mix on phone speaker should still refine air/balance", phoneProposal)
        val phoneProp = phoneProposal!!
        assertTrue("PHONE_SPEAKER must NEVER autonomously boost 31 Hz", phoneProp.bandMicroDeltas10[0] <= 0f)
        assertTrue("PHONE_SPEAKER must NEVER autonomously boost 62 Hz", phoneProp.bandMicroDeltas10[1] <= 0f)

        // 5. Autonomous ceiling (±1.50 dB) must NEVER be exceeded even after 40 cycles
        var residual: StudioStorageRepository.DeviceTasteResidual? = null
        var clock = 80_000L
        repeat(40) {
            var p: SelfImprovingAcousticCritic.SelfRefinementProposal? = null
            for (f in 0 until SelfImprovingAcousticCritic.MIN_FRAMES_PER_WINDOW) {
                p = critic.observeSpectrumFrame(
                    fft7 = muddy,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    currentProfileBands10 = flatBands,
                    existingResidual = residual,
                    lockedBands10 = emptySet(),
                    nowMs = clock
                )
                clock += 60L
            }
            val emitted = p
            if (emitted != null) {
                residual = SelfImprovingAcousticCritic.foldSelfRefinement(residual, emitted)
            }
            clock += SelfImprovingAcousticCritic.REFINEMENT_COOLDOWN_MS + 500L
        }
        assertNotNull(residual)
        val finalResidual = residual!!
        for (i in 0 until 10) {
            assertTrue(
                "Band $i residual (${finalResidual.bandDeltas[i]} dB) must stay within ±1.50 dB autonomous ceiling",
                abs(finalResidual.bandDeltas[i]) <= SelfImprovingAcousticCritic.AUTONOMOUS_CEILING_DB + 0.005f
            )
        }
    }

    @Test
    fun hardwareDsp_band5VocalConsonantCenterProtection_preventsVocalSplitting() {
        val dsp = HardwareDspController()
        val profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            resolvedAutoSeparationMode = SoundSeparationMode.HIP_HOP_POP
        )

        // Case A: Solo vocal/dialogue dominance -> vocalCenterProtectionScale drops to ~0.32f
        dsp.setDecodedDenseMixStateForTest(
            polyphonicDensity = 0.20f,
            melodyWeight = 0.10f,
            percussionWeight = 0.18f,
            padsWeight = 0.15f,
            vocalWeight = 0.96f,
            kickWeight = 0.10f,
            melodyPanBiasLr = -0.85f,
            percussionPanBiasLr = 0.70f
        )
        val (vocalL, vocalR) = dsp.computeSeparatedChannelPostEq(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.50f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        val vocalBand5Split = abs(vocalL[5] - vocalR[5])

        // Case B: Full instrumental mix (melody strong, vocal quiet) -> full wide L/R Band 5 separation
        dsp.setDecodedDenseMixStateForTest(
            polyphonicDensity = 0.78f,
            melodyWeight = 0.92f,
            percussionWeight = 0.85f,
            padsWeight = 0.80f,
            vocalWeight = 0.22f,
            kickWeight = 0.72f,
            melodyPanBiasLr = -0.85f,
            percussionPanBiasLr = 0.70f
        )
        val (instL, instR) = dsp.computeSeparatedChannelPostEq(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.50f,
            masterY = 0.50f,
            dolbySynergyActive = false
        )
        val instBand5Split = abs(instL[5] - instR[5])

        assertTrue(
            "Instrumental Band 5 L/R separation ($instBand5Split dB) must stay wider than protected vocal Band 5 ($vocalBand5Split dB)",
            instBand5Split > vocalBand5Split + 0.6f
        )
        assertTrue(
            "Solo vocal Band 5 consonant split ($vocalBand5Split dB) must stay tight and centered",
            vocalBand5Split < 2.8f
        )
    }

    @Test
    fun runtimeMemoryPressureAndConcurrentTelemetryPool_areSafeAndLeakFree() {
        val trimHits = AtomicInteger(0)
        val prevCb = StudioAudioRuntime.onMemoryTrimCallback
        try {
            StudioAudioRuntime.onMemoryTrimCallback = { level ->
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                    trimHits.incrementAndGet()
                }
            }
            StudioAudioRuntime.onMemoryPressure(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            assertEquals("Memory trim callback must fire on memory pressure", 1, trimHits.get())

            // Stress concurrent publishTelemetry from 4 threads to verify telemetryPublishLock safety
            StudioAudioRuntime.updateUiForeground(true)
            StudioAudioRuntime.updateScreenInteractive(true)
            StudioAudioRuntime.updateAudioActive(true)
            val nodeCount = SpeakerNode.entries.size
            val threads = 4
            val executor = Executors.newFixedThreadPool(threads)
            val latch = CountDownLatch(threads)
            val errors = AtomicInteger(0)
            for (t in 0 until threads) {
                executor.execute {
                    try {
                        val fft = floatArrayOf(0.8f, 0.9f, 0.7f, 0.85f, 0.75f, 0.65f, 0.55f)
                        val rta = FloatArray(15) { 0.4f + (it % 4) * 0.1f }
                        val levels = FloatArray(nodeCount) { 0.6f }
                        val dbs = FloatArray(nodeCount) { -8f }
                        repeat(120) {
                            StudioAudioRuntime.publishTelemetry(
                                peakDb = -6.0f,
                                levels = levels,
                                dbs = dbs,
                                fft7 = fft,
                                focusX = 0.5f,
                                focusY = 0.5f,
                                rta15 = rta
                            )
                        }
                    } catch (_: Throwable) {
                        errors.incrementAndGet()
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
            executor.shutdownNow()
            assertEquals("Concurrent telemetry publish must have zero races/exceptions", 0, errors.get())
            val latestLevels = StudioAudioRuntime.speakerLevels.value
            assertEquals(nodeCount, latestLevels.size)
            assertTrue("Published speaker levels must remain finite", latestLevels.all { it.isFinite() })
        } finally {
            StudioAudioRuntime.onMemoryTrimCallback = prevCb
        }
    }

    @Test
    fun songIqPreCompiledRegexes_matchKeyGenresAndModesDeterministically() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bank = CentroidBankEngine(app.filesDir)
        val engine = SongIqEngine(bank)
        val clubRes = engine.synthesizeForTrack(
            track = MediaTrackInfo("Club Techno Rave 808 Drop", "DJ Test", "com.spotify.music", true),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH),
            fft7 = floatArrayOf(1.6f, 1.5f, 0.8f, 0.7f, 0.9f, 1.0f, 1.0f),
            userOverrodeMaster = false,
            userOverrodeBeta = false
        )
        val podcastRes = engine.synthesizeForTrack(
            track = MediaTrackInfo("Daily Tech Interview Podcast", "Host", "com.google.android.youtube", true),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH),
            fft7 = floatArrayOf(0.25f, 0.30f, 0.65f, 1.35f, 1.10f, 0.70f, 0.40f),
            userOverrodeMaster = false,
            userOverrodeBeta = false
        )
        assertTrue("Club track should have stronger 62 Hz punch than spoken podcast", clubRes.bands[1] > podcastRes.bands[1])
        assertTrue("Podcast should synthesize valid finite 10-band EQ", podcastRes.bands.size == 10 && podcastRes.bands.all { it.isFinite() })
    }

    @Test
    fun viewModel_masterAiAccessOff_freezesSelfImprovingAiAndPreservesSettings() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        // Disable Master AI Access and snapshot current state
        vm.setAiAccessEnabled(false)
        val before = vm.uiState.value
        val beforeBands = before.profile.bands.toList()
        val beforeCycles = vm.getLatestAcousticQualitySnapshot().selfImprovementCycles

        // Feed active muddy frames via StudioAudioRuntime while Master AI Access is OFF
        val nodeCount = SpeakerNode.entries.size
        val muddy = floatArrayOf(0.6f, 0.65f, 1.65f, 0.6f, 0.55f, 0.5f, 0.45f)
        val rta = FloatArray(15) { 0.6f }
        val levels = FloatArray(nodeCount) { 0.7f }
        val dbs = FloatArray(nodeCount) { -6f }
        StudioAudioRuntime.updateAudioActive(true)
        repeat(20) {
            StudioAudioRuntime.publishTelemetry(
                peakDb = -5.5f,
                levels = levels,
                dbs = dbs,
                fft7 = muddy,
                rta15 = rta
            )
        }

        val after = vm.uiState.value
        assertFalse("Master AI Access must stay OFF", after.aiAccessEnabled)
        assertEquals("EQ bands must remain 100% frozen when Master AI Access is OFF", beforeBands, after.profile.bands)
        assertEquals(
            "Self-improving AI must not run cycles when Master AI Access is OFF",
            beforeCycles,
            vm.getLatestAcousticQualitySnapshot().selfImprovementCycles
        )
    }
}
