package com.example

import com.example.data.AudioStreamCandidate
import com.example.data.YouTubeAudioSearchClient
import com.example.dsp.HardwareDspController
import com.example.dsp.NeuralStemSeparator
import com.example.dsp.SongMixerBetaEngine
import com.example.model.AudioTarget
import com.example.model.CrossfaderCurve
import com.example.model.DeckControlMode
import com.example.model.DeviceProfile
import com.example.model.LiveDjFxState
import com.example.model.LiveStemFocus
import com.example.model.MixerDeckId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import com.example.audio.StudioAudioRuntime
import com.example.model.HybridMixerMode
import com.example.model.SongMixerBetaState
import com.example.viewmodel.SongMixerBetaViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class SongMixerBetaEngineTest {

    private fun synthToneStereoPcm(
        freqHz: Float,
        durationSeconds: Float,
        amplitude: Float = 0.55f,
        sampleRate: Int = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
    ): ShortArray {
        val frames = (durationSeconds * sampleRate).toInt()
        val pcm = ShortArray(frames * 2)
        val twoPiF = 2.0 * PI * freqHz / sampleRate.toDouble()
        for (i in 0 until frames) {
            val s = (sin(twoPiF * i) * amplitude * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[i * 2] = s
            pcm[i * 2 + 1] = s
        }
        return pcm
    }

    private fun synthMultiBandStereoPcm(
        durationSeconds: Float,
        sampleRate: Int = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
    ): ShortArray {
        val frames = (durationSeconds * sampleRate).toInt()
        val pcm = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRate.toDouble()
            // Sub/drum 80 Hz + center vocal 1200 Hz + wide stereo harmonic 5500 Hz (inverted R)
            val sub = 0.30 * sin(2.0 * PI * 80.0 * t)
            val vocal = 0.28 * sin(2.0 * PI * 1200.0 * t)
            val harm = 0.22 * sin(2.0 * PI * 5500.0 * t)
            val l = ((sub + vocal + harm) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            val r = ((sub + vocal - harm) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[i * 2] = l
            pcm[i * 2 + 1] = r
        }
        return pcm
    }

    private fun rmsOfInterleaved(pcm: ShortArray): Float {
        var sumSq = 0.0
        for (i in pcm.indices) {
            val v = pcm[i].toDouble() / 32768.0
            sumSq += v * v
        }
        return sqrt(sumSq / pcm.size.coerceAtLeast(1)).toFloat()
    }

    @Test
    fun crossfaderCurvesAndSanitization_behaveDeterministically() {
        val gains = FloatArray(4)

        // Constant Power at center: gainA == gainB == sqrt(0.5)
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(0f, CrossfaderCurve.CONSTANT_POWER, gains)
        assertEquals(0.7071f, gains[0], 0.002f)
        assertEquals(0.7071f, gains[1], 0.002f)
        assertEquals(1.0f, gains[0] * gains[0] + gains[1] * gains[1], 0.002f)

        // Constant Power at endpoints
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(-1f, CrossfaderCurve.CONSTANT_POWER, gains)
        assertEquals(1.0f, gains[0], 0.001f)
        assertEquals(0.0f, gains[1], 0.001f)
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(1f, CrossfaderCurve.CONSTANT_POWER, gains)
        assertEquals(0.0f, gains[0], 0.001f)
        assertEquals(1.0f, gains[1], 0.001f)

        // Fast Cut: both decks remain full volume in center
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(0f, CrossfaderCurve.FAST_CUT, gains)
        assertEquals(1.0f, gains[0], 0.001f)
        assertEquals(1.0f, gains[1], 0.001f)
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(-1f, CrossfaderCurve.FAST_CUT, gains)
        assertEquals(1.0f, gains[0], 0.001f)
        assertEquals(0.0f, gains[1], 0.001f)

        // Bass-Swap: at center, low gains sum cleanly <= 1.0 without bass doubling, while endpoints stay clean
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(0f, CrossfaderCurve.BASS_SWAP, gains)
        assertTrue("Bass-Swap lowA + lowB at center must avoid bass doubling", gains[2] + gains[3] <= 0.75f)
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(-0.6f, CrossfaderCurve.BASS_SWAP, gains)
        assertEquals(1.0f, gains[2], 0.001f)
        assertEquals(0.0f, gains[3], 0.001f)
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(0.6f, CrossfaderCurve.BASS_SWAP, gains)
        assertEquals(0.0f, gains[2], 0.001f)
        assertEquals(1.0f, gains[3], 0.001f)

        // NaN / Infinity sanitization across all engine setters
        val engine = SongMixerBetaEngine()
        engine.setCrossfader(Float.NaN)
        assertEquals(0f, engine.crossfader, 0.0001f)
        engine.setCrossfader(Float.POSITIVE_INFINITY)
        assertEquals(0f, engine.crossfader, 0.0001f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, Float.NaN)
        assertEquals(1.0f, engine.snapshotState().deckA.vocalsGain, 0.0001f)
        engine.setClassicEqGain(MixerDeckId.DECK_A, SongMixerBetaEngine.EqSlot.LOW, Float.NEGATIVE_INFINITY)
        assertEquals(1.0f, engine.snapshotState().deckA.eqLowGain, 0.0001f)
        engine.setFilterPosition(MixerDeckId.DECK_A, Float.NaN)
        assertEquals(0.0f, engine.snapshotState().deckA.filterPosition, 0.0001f)
        engine.setTempoPercent(MixerDeckId.DECK_A, Float.POSITIVE_INFINITY)
        assertEquals(0.0f, engine.snapshotState().deckA.tempoPercent, 0.0001f)
        engine.release()
    }

    @Test
    fun stemMuteSoloMathAndFilterSweep_areAccurateAndStable() {
        val engine = SongMixerBetaEngine()
        val multiBand = synthMultiBandStereoPcm(durationSeconds = 2.0f)
        engine.loadTestPcm(MixerDeckId.DECK_A, multiBand, "MultiBand", bpm = 124f)
        engine.setCrossfader(-1.0f)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)
        engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, false)

        // Verify effective stem gain math with Mute & Solo
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 1.2f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 0.8f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 1.4f)
        assertEquals(1.2f, engine.deckA.effectiveStemGain(SongMixerBetaEngine.StemSlot.DRUMS), 0.001f)

        // Solo Vocals -> Drums and Harmonics drop to 0
        engine.toggleStemSolo(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS)
        assertEquals(0.0f, engine.deckA.effectiveStemGain(SongMixerBetaEngine.StemSlot.DRUMS), 0.001f)
        assertEquals(0.0f, engine.deckA.effectiveStemGain(SongMixerBetaEngine.StemSlot.HARMONICS), 0.001f)
        assertEquals(1.4f, engine.deckA.effectiveStemGain(SongMixerBetaEngine.StemSlot.VOCALS), 0.001f)

        // Mute overrides Solo
        engine.toggleStemMute(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS)
        assertEquals(0.0f, engine.deckA.effectiveStemGain(SongMixerBetaEngine.StemSlot.VOCALS), 0.001f)

        // Reset Mute/Solo and verify Filter sweep stability & attenuation
        engine.toggleStemSolo(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS)
        engine.toggleStemMute(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 1.0f)

        val highTone = synthToneStereoPcm(freqHz = 6000f, durationSeconds = 1.5f)
        engine.loadTestPcm(MixerDeckId.DECK_A, highTone, "HighTone", bpm = 120f)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)
        val outBlock = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)

        // Bypass filter (0.0) baseline RMS
        engine.setFilterPosition(MixerDeckId.DECK_A, 0.0f)
        repeat(6) { engine.mixBlockZeroAlloc(outBlock) }
        val flatHighRms = rmsOfInterleaved(outBlock)

        // Aggressive LPF (-0.85) must strongly attenuate 6 kHz tone
        engine.setFilterPosition(MixerDeckId.DECK_A, -0.85f)
        repeat(8) { engine.mixBlockZeroAlloc(outBlock) }
        val lpfHighRms = rmsOfInterleaved(outBlock)
        assertTrue("LPF must attenuate 6 kHz tone (flat=$flatHighRms, lpf=$lpfHighRms)", lpfHighRms < flatHighRms * 0.25f)

        // Rapid sweep across full [-1, +1] must remain strictly finite and bounded
        val sweepSteps = floatArrayOf(-1f, -0.7f, -0.3f, 0f, 0.3f, 0.7f, 1f, -0.95f, 0.95f, 0f)
        for (pos in sweepSteps) {
            engine.setFilterPosition(MixerDeckId.DECK_A, pos)
            engine.mixBlockZeroAlloc(outBlock)
            assertTrue("Master peak must stay finite during filter sweep", engine.masterPeakLevel.isFinite())
            assertTrue("Master peak must stay <= 1.0", engine.masterPeakLevel <= 1.0f)
        }
        engine.release()
    }

    @Test
    fun bpmSyncHotCuesLoopsAndAutomixTransition_progressDeterministically() {
        val engine = SongMixerBetaEngine()
        val trackA = synthToneStereoPcm(freqHz = 220f, durationSeconds = 20.0f)
        val trackB = synthToneStereoPcm(freqHz = 330f, durationSeconds = 20.0f)
        engine.loadTestPcm(MixerDeckId.DECK_A, trackA, "Track A", bpm = 128.0f)
        engine.loadTestPcm(MixerDeckId.DECK_B, trackB, "Track B", bpm = 120.0f)

        // BPM Sync: Deck B (120 BPM) synced to Deck A (128 BPM) -> +6.6667%
        val syncedPct = engine.syncDeckBpm(MixerDeckId.DECK_B)
        assertEquals(6.6667f, syncedPct, 0.05f)
        assertEquals(128.0f, engine.snapshotState().deckB.effectiveBpm, 0.1f)
        assertTrue(engine.snapshotState().deckB.isSynced)

        // Half/Double-time folding check: 140 BPM base synced to 70 BPM master folds cleanly to 0%
        val folded = SongMixerBetaEngine.computeSyncTempoPercent(targetBaseBpm = 140f, masterEffectiveBpm = 70f)
        assertEquals(0.0f, folded, 0.01f)
        // Clamping check: extreme mismatch clamps to +16% and -16%
        val clampedHigh = SongMixerBetaEngine.computeSyncTempoPercent(targetBaseBpm = 100f, masterEffectiveBpm = 130f)
        assertEquals(16.0f, clampedHigh, 0.01f)
        val clampedLow = SongMixerBetaEngine.computeSyncTempoPercent(targetBaseBpm = 130f, masterEffectiveBpm = 100f)
        assertEquals(-16.0f, clampedLow, 0.01f)

        // Hot Cues: set at 4000ms, seek away, trigger returns to 4000ms, clear resets to null
        engine.seekToMs(MixerDeckId.DECK_A, 4000L)
        engine.triggerHotCue(MixerDeckId.DECK_A, 0)
        assertEquals(4000L, engine.snapshotState().deckA.hotCuesMs[0])
        engine.seekToMs(MixerDeckId.DECK_A, 9000L)
        engine.triggerHotCue(MixerDeckId.DECK_A, 0)
        assertEquals(4000L, engine.snapshotState().deckA.positionMs)
        engine.clearHotCue(MixerDeckId.DECK_A, 0)
        assertNull(engine.snapshotState().deckA.hotCuesMs[0])

        // Auto-Loop: toggle 4 beats on Deck A and verify toggle-off
        engine.toggleAutoLoop(MixerDeckId.DECK_A, 4)
        assertEquals(4, engine.snapshotState().deckA.activeLoopBeats)
        engine.toggleAutoLoop(MixerDeckId.DECK_A, 4)
        assertNull(engine.snapshotState().deckA.activeLoopBeats)

        // Automix AI automatic outro trigger (last 12s) + 8s smooth crossfade to Deck B
        engine.setCrossfader(-1.0f)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)
        engine.setPlayingForTest(MixerDeckId.DECK_B, false)
        engine.setAutomixEnabled(true)

        // At 5s elapsed (15s remaining > 12s), Automix must NOT trigger yet
        engine.seekToMs(MixerDeckId.DECK_A, 5_000L)
        engine.stepAutomixZeroAlloc(100f, startAudioLoop = false)
        assertFalse("Automix must wait until final 12s outro", engine.isAutomixing)

        // Move into final 10s (10s remaining <= 12s) -> Automix triggers to Deck B
        engine.seekToMs(MixerDeckId.DECK_A, 10_000L)
        engine.stepAutomixZeroAlloc(50f, startAudioLoop = false)
        assertTrue("Automix must auto-trigger inside final 12s", engine.isAutomixing)
        assertEquals(MixerDeckId.DECK_B, engine.automixTargetDeck)
        assertTrue("Incoming Deck B must start playing", engine.snapshotState().deckB.isPlaying)
        assertEquals(CrossfaderCurve.BASS_SWAP, engine.crossfaderCurve)

        // Halfway through 8s transition (4000ms) -> crossfader near 0.0
        engine.stepAutomixZeroAlloc(4000f, startAudioLoop = false)
        assertEquals(0.5f, engine.automixProgress, 0.02f)
        assertTrue("Midpoint crossfader must be near center", abs(engine.crossfader) < 0.08f)

        // Complete transition (another 4100ms) -> crossfader at +1.0, Deck A paused, isAutomixing false
        engine.stepAutomixZeroAlloc(4100f, startAudioLoop = false)
        assertFalse("Automix must finish after 8s", engine.isAutomixing)
        assertEquals(1.0f, engine.crossfader, 0.001f)
        assertFalse("Outgoing Deck A must pause after Automix completes", engine.snapshotState().deckA.isPlaying)
        assertTrue("Incoming Deck B must remain playing", engine.snapshotState().deckB.isPlaying)

        // Manual Mix Now back to Deck A
        assertTrue(engine.triggerMixNow(startAudioLoop = false))
        assertTrue(engine.isAutomixing)
        assertEquals(MixerDeckId.DECK_A, engine.automixTargetDeck)
        engine.release()
    }

    @Test
    fun mixBlockZeroAlloc_hotPath500Blocks_allocatesZeroHeapBytes() {
        val engine = SongMixerBetaEngine()
        val trackA = synthMultiBandStereoPcm(durationSeconds = 12.0f)
        val trackB = synthMultiBandStereoPcm(durationSeconds = 12.0f)
        engine.loadTestPcm(MixerDeckId.DECK_A, trackA, "HotPath A", bpm = 126f)
        engine.loadTestPcm(MixerDeckId.DECK_B, trackB, "HotPath B", bpm = 122f)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)
        engine.setPlayingForTest(MixerDeckId.DECK_B, true)
        engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
        engine.setDeckControlMode(MixerDeckId.DECK_B, DeckControlMode.STEMS)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, true)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_B, true)
        engine.setFilterPosition(MixerDeckId.DECK_A, -0.35f)
        engine.setFilterPosition(MixerDeckId.DECK_B, 0.25f)
        engine.setTempoPercent(MixerDeckId.DECK_B, 3.28f)
        engine.setCrossfader(0.0f)
        engine.setCrossfaderCurve(CrossfaderCurve.BASS_SWAP)
        engine.toggleAutoLoop(MixerDeckId.DECK_A, 4)
        engine.toggleAutoLoop(MixerDeckId.DECK_B, 4)

        val outPcm = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)

        // Warmup outside measurement so JDK JIT settles completely
        for (i in 0 until 600) {
            engine.mixBlockZeroAlloc(outPcm)
        }

        val threadMx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
            if (!threadMx.isThreadAllocatedMemoryEnabled) {
                threadMx.isThreadAllocatedMemoryEnabled = true
            }
            threadMx.currentThreadAllocatedBytes
            var minAllocated = Long.MAX_VALUE
            var pass = 0
            while (pass < 4) {
                val before = threadMx.currentThreadAllocatedBytes
                for (block in 0 until 500) {
                    engine.mixBlockZeroAlloc(outPcm)
                }
                val after = threadMx.currentThreadAllocatedBytes
                val delta = (after - before).coerceAtLeast(0L)
                if (delta < minAllocated) minAllocated = delta
                if (minAllocated == 0L) break
                pass++
            }
            assertEquals(
                "mixBlockZeroAlloc must allocate strictly 0 heap bytes across 500 PCM blocks",
                0L,
                minAllocated
            )
        }
        engine.release()
    }

    @Test
    fun liveDjFxFilterSweepAndSanitization_shapePostEqSafelyAndDeterministically() {
        val dsp = HardwareDspController()
        val profile = DeviceProfile()

        // Baseline neutral state must be inactive and produce identical L/R Post-EQ
        dsp.resetLiveDjFx()
        assertFalse(dsp.isLiveDjFxActive())
        val (neutralL, neutralR) = dsp.computeSeparatedChannelPostEq(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH
        )

        // NaN / Infinity filter sweep must sanitize cleanly to neutral (0.0)
        dsp.updateLiveDjFxZeroAlloc(
            filterSweep = Float.NaN,
            killLow = false,
            killMid = false,
            killHigh = false,
            stemFocus = LiveStemFocus.FULL
        )
        assertEquals(0f, dsp.liveDjFxFilterSweep, 0.0001f)
        assertFalse(dsp.isLiveDjFxActive())

        dsp.updateLiveDjFxZeroAlloc(
            filterSweep = Float.POSITIVE_INFINITY,
            killLow = false,
            killMid = false,
            killHigh = false,
            stemFocus = LiveStemFocus.FULL
        )
        assertEquals(0f, dsp.liveDjFxFilterSweep, 0.0001f)
        assertFalse(dsp.isLiveDjFxActive())

        // Strong LPF (-0.80f): strongly cuts high bands (6 & 7) while keeping low band (0) intact
        dsp.updateLiveDjFxZeroAlloc(
            filterSweep = -0.80f,
            killLow = false,
            killMid = false,
            killHigh = false,
            stemFocus = LiveStemFocus.FULL
        )
        assertTrue(dsp.isLiveDjFxActive())
        val (lpfL, lpfR) = dsp.computeSeparatedChannelPostEq(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH
        )
        assertTrue("LPF must keep band 0 near neutral", abs(lpfL[0] - neutralL[0]) < 2.5f)
        assertTrue("LPF must strongly attenuate band 6 (delta=${lpfL[6] - neutralL[6]})", lpfL[6] <= neutralL[6] - 8.0f)
        assertTrue("LPF must strongly attenuate band 7 (delta=${lpfL[7] - neutralL[7]})", lpfL[7] <= neutralL[7] - 10.0f)
        assertTrue("LPF Post-EQ right channel must remain finite", lpfR.all { it.isFinite() })

        // Strong HPF (+0.80f): strongly cuts low bands (0 & 1) while keeping top band (7) intact
        dsp.updateLiveDjFxZeroAlloc(
            filterSweep = 0.80f,
            killLow = false,
            killMid = false,
            killHigh = false,
            stemFocus = LiveStemFocus.FULL
        )
        assertTrue(dsp.isLiveDjFxActive())
        val (hpfL, hpfR) = dsp.computeSeparatedChannelPostEq(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH
        )
        assertTrue("HPF must strongly attenuate band 0 (delta=${hpfL[0] - neutralL[0]})", hpfL[0] <= neutralL[0] - 10.0f)
        assertTrue("HPF must strongly attenuate band 1 (delta=${hpfL[1] - neutralL[1]})", hpfL[1] <= neutralL[1] - 8.0f)
        assertTrue("HPF must keep band 7 near neutral", abs(hpfL[7] - neutralL[7]) < 2.5f)
        assertTrue("HPF Post-EQ right channel must remain finite", hpfR.all { it.isFinite() })

        // Reset FX returns exact neutral Post-EQ
        dsp.resetLiveDjFx()
        assertFalse(dsp.isLiveDjFxActive())
        val (restoredL, restoredR) = dsp.computeSeparatedChannelPostEq(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH
        )
        for (i in 0 until HardwareDspController.POST_EQ_BAND_COUNT) {
            assertEquals("Restored L[$i] must match neutral", neutralL[i], restoredL[i], 0.001f)
            assertEquals("Restored R[$i] must match neutral", neutralR[i], restoredR[i], 0.001f)
        }
    }

    @Test
    fun liveDjFxThreeBandKillsStemIsolatorsAndReset_areNonDestructiveAndExact() {
        val dsp = HardwareDspController()
        val profile = DeviceProfile()
        val originalBandsSnapshot = profile.bands.toList()

        dsp.resetLiveDjFx()
        val (baseL, baseR) = dsp.computeSeparatedChannelPostEq(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH
        )

        // 1. 3-Band Kill Switches: tap-to-kill (-12 dB core) & momentary press/release via LiveDjFxState
        val lowKillState = LiveDjFxState(killLowMomentary = true)
        assertTrue(lowKillState.effectiveKillLow)
        assertTrue(lowKillState.isActive)
        dsp.updateLiveDjFxZeroAlloc(lowKillState)
        val (lowOffL, _) = dsp.computeLiveDjFxOffsetsSnapshot()
        assertEquals(-12.0f, lowOffL[0], 0.01f)
        assertEquals(-12.0f, lowOffL[1], 0.01f)
        assertEquals(0.0f, lowOffL[6], 0.01f)

        // Momentary release restores instantly to neutral when not latched
        val lowReleasedState = lowKillState.copy(killLowMomentary = false)
        assertFalse(lowReleasedState.effectiveKillLow)
        assertFalse(lowReleasedState.isActive)
        dsp.updateLiveDjFxZeroAlloc(lowReleasedState)
        assertFalse(dsp.isLiveDjFxActive())

        // Mid Kill & High Kill core bands (-12 dB)
        dsp.updateLiveDjFxZeroAlloc(LiveDjFxState(killMidLatched = true))
        val (midOffL, _) = dsp.computeLiveDjFxOffsetsSnapshot()
        assertEquals(-12.0f, midOffL[3], 0.01f)
        assertEquals(-12.0f, midOffL[4], 0.01f)

        dsp.updateLiveDjFxZeroAlloc(LiveDjFxState(killHighLatched = true))
        val (highOffL, _) = dsp.computeLiveDjFxOffsetsSnapshot()
        assertEquals(-12.0f, highOffL[6], 0.01f)
        assertEquals(-12.0f, highOffL[7], 0.01f)

        // 2. Live 3-Stem Isolator Shortcuts: VOCALS, INSTRUMENTS, DRUMS
        dsp.updateLiveDjFxZeroAlloc(LiveDjFxState(stemFocus = LiveStemFocus.VOCALS))
        val (vocalOffL, _) = dsp.computeLiveDjFxOffsetsSnapshot()
        assertTrue("Vocals isolator must boost vocal mid bands", vocalOffL[3] > 2.0f && vocalOffL[4] > 2.0f)
        assertTrue("Vocals isolator must strongly cut sub/bass & air", vocalOffL[0] <= -10.0f && vocalOffL[7] <= -10.0f)

        dsp.updateLiveDjFxZeroAlloc(LiveDjFxState(stemFocus = LiveStemFocus.INSTRUMENTS))
        val (instOffL, _) = dsp.computeLiveDjFxOffsetsSnapshot()
        assertTrue("Instruments isolator must carve center vocal bands", instOffL[3] <= -10.0f && instOffL[4] <= -8.0f)
        assertTrue("Instruments isolator must preserve/lift upper harmonics", instOffL[5] > 0f && instOffL[7] > 0f)

        dsp.updateLiveDjFxZeroAlloc(LiveDjFxState(stemFocus = LiveStemFocus.DRUMS))
        val (drumOffL, _) = dsp.computeLiveDjFxOffsetsSnapshot()
        assertTrue("Drums isolator must lift kick/punch & snap", drumOffL[0] >= 2.0f && drumOffL[1] >= 2.0f && drumOffL[6] >= 1.5f)
        assertTrue("Drums isolator must carve vocal/melody midrange", drumOffL[3] <= -10.0f && drumOffL[4] <= -10.0f)

        // 3. Apply combined FX to Post-EQ and confirm DeviceProfile is never mutated
        dsp.updateLiveDjFxZeroAlloc(
            LiveDjFxState(
                filterSweep = -0.35f,
                killMidLatched = true,
                stemFocus = LiveStemFocus.DRUMS
            )
        )
        val (activeL, activeR) = dsp.computeSeparatedChannelPostEq(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH
        )
        assertTrue("All combined FX Post-EQ gains must stay within hardware bounds [-15, +6]", activeL.all { it in -15.0f..6.0f })
        assertTrue("All combined FX Post-EQ right gains must stay within hardware bounds [-15, +6]", activeR.all { it in -15.0f..6.0f })
        assertEquals("Saved DeviceProfile EQ bands must NEVER be mutated by Live DJ FX", originalBandsSnapshot, profile.bands.toList())

        // 4. 1-Tap Reset FX restores exact baseline Post-EQ
        dsp.resetLiveDjFx()
        val (afterResetL, afterResetR) = dsp.computeSeparatedChannelPostEq(
            profile = profile,
            effectiveTarget = AudioTarget.BLUETOOTH
        )
        for (i in 0 until HardwareDspController.POST_EQ_BAND_COUNT) {
            assertEquals("Post-reset L[$i] must match baseline", baseL[i], afterResetL[i], 0.001f)
            assertEquals("Post-reset R[$i] must match baseline", baseR[i], afterResetR[i], 0.001f)
        }
    }

    @Test
    fun youTubeAudioSearchClient_selectsBestAudioStream_enforcesHttpsSafety_andInitializesIdempotently() {
        // 1. NewPipeExtractor initialization must be idempotent, safe under unsupported device
        // locales like en-GB, and explicitly pinned to Localization("en", "US") + ContentCountry("IN")
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.UK) // en-GB
            YouTubeAudioSearchClient.ensureInitialized()
            YouTubeAudioSearchClient.ensureInitialized()

            assertEquals(Localization("en", "US"), NewPipe.getPreferredLocalization())
            assertEquals(ContentCountry("IN"), NewPipe.getPreferredContentCountry())

            val searchExtractor = ServiceList.YouTube.getSearchExtractor("lofi beats")
            assertNotNull(searchExtractor)
            assertEquals(ContentCountry("IN"), searchExtractor.extractorContentCountry)
            assertTrue(
                "Extractor localization must be in YouTube supported localizations",
                ServiceList.YouTube.supportedLocalizations.contains(searchExtractor.extractorLocalization)
            )
            assertNotNull(
                "TimeAgoParser must resolve for searchExtractor localization",
                ServiceList.YouTube.getTimeAgoParser(searchExtractor.extractorLocalization)
            )
            assertNotNull(
                "TimeAgoParser must resolve for en-US localization",
                ServiceList.YouTube.getTimeAgoParser(Localization("en", "US"))
            )

            val streamExtractor = ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
            assertNotNull(streamExtractor)
            assertEquals(ContentCountry("IN"), streamExtractor.extractorContentCountry)
            assertNotNull(
                "TimeAgoParser must resolve for streamExtractor localization",
                ServiceList.YouTube.getTimeAgoParser(streamExtractor.extractorLocalization)
            )
        } finally {
            Locale.setDefault(previousLocale)
        }

        // 2. Stream selector must prefer highest-bitrate M4A/AAC over WEBM/OPUS for native MediaExtractor/MediaCodec compatibility
        val mixedCandidates = listOf(
            AudioStreamCandidate(
                url = "https://rr1---sn-example.googlevideo.com/videoplayback?itag=251",
                formatKey = "webm WEBMA_OPUS audio/webm",
                bitrateKbps = 160
            ),
            AudioStreamCandidate(
                url = "https://rr1---sn-example.googlevideo.com/videoplayback?itag=140",
                formatKey = "m4a M4A audio/mp4",
                bitrateKbps = 128
            ),
            AudioStreamCandidate(
                url = "https://rr1---sn-example.googlevideo.com/videoplayback?itag=141",
                formatKey = "m4a M4A audio/mp4",
                bitrateKbps = 256
            ),
            AudioStreamCandidate(
                url = "http://insecure.googlevideo.com/videoplayback?itag=999",
                formatKey = "m4a M4A audio/mp4",
                bitrateKbps = 512
            )
        )
        val bestMixed = YouTubeAudioSearchClient.selectBestAudioStream(mixedCandidates)
        assertEquals(
            "https://rr1---sn-example.googlevideo.com/videoplayback?itag=141",
            bestMixed?.url
        )
        assertEquals(256, bestMixed?.bitrateKbps)

        // 3. When no M4A/AAC stream is available, fall back to highest-bitrate WEBM/OPUS
        val opusOnlyCandidates = listOf(
            AudioStreamCandidate(
                url = "https://rr2---sn-example.googlevideo.com/videoplayback?itag=249",
                formatKey = "webm WEBMA_OPUS audio/webm",
                bitrateKbps = 64
            ),
            AudioStreamCandidate(
                url = "https://rr2---sn-example.googlevideo.com/videoplayback?itag=251",
                formatKey = "webm WEBMA_OPUS audio/webm",
                bitrateKbps = 160
            )
        )
        val bestOpus = YouTubeAudioSearchClient.selectBestAudioStream(opusOnlyCandidates)
        assertEquals(
            "https://rr2---sn-example.googlevideo.com/videoplayback?itag=251",
            bestOpus?.url
        )

        // 4. Empty or entirely unsafe candidate lists return null safely
        assertNull(YouTubeAudioSearchClient.selectBestAudioStream(emptyList()))
        assertNull(
            YouTubeAudioSearchClient.selectBestAudioStream(
                listOf(
                    AudioStreamCandidate("http://127.0.0.1/stream.m4a", "m4a", 256),
                    AudioStreamCandidate("https://192.168.1.2/stream.m4a", "m4a", 256)
                )
            )
        )

        // 5. HTTPS SSRF & scheme guard allows valid YouTube/CDN URLs and blocks unsafe targets
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        val blockedUrls = listOf(
            "http://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "https://user:pass@www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://localhost/stream",
            "https://127.0.0.1/stream",
            "https://10.0.0.8/stream",
            "https://192.168.1.5/stream",
            "https://169.254.169.254/latest/meta-data/",
            "https://[::1]/stream"
        )
        for (url in blockedUrls) {
            assertNull("Unsafe URL must be blocked: $url", YouTubeAudioSearchClient.validateSafeHttpsUrl(url))
        }
    }

    @Test
    fun turntableDiscPhysicsAndPlatterHooks_velocityBrakeScrubAndClamping() {
        // 33.3 RPM base velocity = 200 deg/sec
        assertEquals(
            200.0f,
            SongMixerBetaEngine.computeDiscAngularVelocityDegPerSec(tempoPercent = 0f, pitchBendPercent = 0f, brakeFactor = 1f),
            0.05f
        )
        // Tempo scaling (+16% = 232 deg/sec, -16% = 168 deg/sec)
        assertEquals(
            232.0f,
            SongMixerBetaEngine.computeDiscAngularVelocityDegPerSec(tempoPercent = 16f, pitchBendPercent = 0f, brakeFactor = 1f),
            0.05f
        )
        assertEquals(
            168.0f,
            SongMixerBetaEngine.computeDiscAngularVelocityDegPerSec(tempoPercent = -16f, pitchBendPercent = 0f, brakeFactor = 1f),
            0.05f
        )
        // Extreme / NaN / Infinity inputs stay strictly finite and clamped
        val clampedHigh = SongMixerBetaEngine.computeDiscAngularVelocityDegPerSec(
            tempoPercent = 999f,
            pitchBendPercent = 999f,
            brakeFactor = 5f
        )
        assertTrue("Velocity must clamp <= 250 deg/s, got $clampedHigh", clampedHigh in 200f..250f)
        val nanVel = SongMixerBetaEngine.computeDiscAngularVelocityDegPerSec(
            tempoPercent = Float.NaN,
            pitchBendPercent = Float.POSITIVE_INFINITY,
            brakeFactor = Float.NaN
        )
        assertEquals(0f, nanVel, 0.001f)

        // Vinyl-brake deceleration ramp from 1.0 -> 0.0 when braked, and recovery 0.0 -> 1.0 on release
        var brake = 1.0f
        repeat(20) {
            brake = SongMixerBetaEngine.stepVinylBrakeFactor(brake, isBraking = true, isPlaying = true, dtSec = 0.016f)
        }
        assertEquals("Vinyl brake must decelerate smoothly to rest", 0.0f, brake, 0.001f)
        repeat(20) {
            brake = SongMixerBetaEngine.stepVinylBrakeFactor(brake, isBraking = false, isPlaying = true, dtSec = 0.016f)
        }
        assertEquals("Vinyl brake release must recover smoothly to 1.0", 1.0f, brake, 0.001f)

        // Engine platter hooks: pitch-bend clamping, relative scrub bounds, and vinyl-brake freeze
        val engine = SongMixerBetaEngine()
        val track = synthToneStereoPcm(freqHz = 440f, durationSeconds = 10.0f)
        engine.loadTestPcm(MixerDeckId.DECK_A, track, "Platter Test", bpm = 124f)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)

        engine.nudgePitchBend(MixerDeckId.DECK_A, 99f)
        assertEquals(SongMixerBetaEngine.MAX_PITCH_BEND_PERCENT, engine.snapshotState().deckA.pitchBendPercent, 0.001f)
        engine.nudgePitchBend(MixerDeckId.DECK_A, Float.NaN)
        assertEquals(0f, engine.snapshotState().deckA.pitchBendPercent, 0.001f)

        engine.seekToMs(MixerDeckId.DECK_A, 3000L)
        engine.scrubRelativeMs(MixerDeckId.DECK_A, 500L)
        assertEquals(3500L, engine.snapshotState().deckA.positionMs)
        engine.scrubRelativeMs(MixerDeckId.DECK_A, -50_000L)
        assertEquals(0L, engine.snapshotState().deckA.positionMs)

        // Engaging vinyl brake stops playhead advancement after deceleration
        engine.setVinylBrake(MixerDeckId.DECK_A, true)
        val out = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
        repeat(30) { engine.mixBlockZeroAlloc(out) }
        val posStopped1 = engine.deckA.playheadFrame
        repeat(5) { engine.mixBlockZeroAlloc(out) }
        val posStopped2 = engine.deckA.playheadFrame
        assertEquals("Playhead must stay frozen while vinyl brake is held", posStopped1, posStopped2, 0.001)
        engine.setVinylBrake(MixerDeckId.DECK_A, false)
        repeat(10) { engine.mixBlockZeroAlloc(out) }
        assertTrue("Playhead must resume advancing after releasing vinyl brake", engine.deckA.playheadFrame > posStopped2 + 100.0)
        engine.release()
    }

    @Test
    fun android17DuckGainPauseAndStaleCachePruning_workCleanlyAndSafely() {
        val tempDir = java.nio.file.Files.createTempDirectory("song_mixer_android17_test").toFile()
        try {
            val staleFile = java.io.File(tempDir, "mixer_deck_a_stale.pcm").apply { writeBytes(ByteArray(128)) }
            val keepFile = java.io.File(tempDir, "other_user_file.txt").apply { writeText("keep") }
            assertTrue(staleFile.exists())

            val engine = SongMixerBetaEngine(cacheDir = tempDir)
            assertFalse("Stale mixer PCM file must be pruned on engine init", staleFile.exists())
            assertTrue("Non-mixer files must remain untouched", keepFile.exists())

            val tone = synthToneStereoPcm(freqHz = 440f, durationSeconds = 2.0f, amplitude = 0.6f)
            engine.loadTestPcm(MixerDeckId.DECK_A, tone, "Focus Test", bpm = 120f)
            engine.setCrossfader(-1.0f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            assertTrue(engine.hasAnyDeckPlaying())

            val out = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            engine.setDuckGain(1.0f)
            repeat(4) { engine.mixBlockZeroAlloc(out) }
            val fullRms = rmsOfInterleaved(out)

            engine.setDuckGain(0.25f)
            repeat(4) { engine.mixBlockZeroAlloc(out) }
            val duckedRms = rmsOfInterleaved(out)
            assertTrue("Ducked RMS ($duckedRms) must be < 35% of full RMS ($fullRms)", duckedRms < fullRms * 0.35f)

            // NaN/out-of-range duckGain sanitizes safely
            engine.setDuckGain(Float.NaN)
            assertEquals(1.0f, engine.duckGain, 0.001f)
            engine.setDuckGain(-5.0f)
            assertEquals(0.15f, engine.duckGain, 0.001f)

            engine.pauseAllDecks()
            assertFalse("pauseAllDecks must stop playback on both decks", engine.hasAnyDeckPlaying())
            assertTrue("Loaded track must stay loaded for transient focus resume", engine.snapshotState().deckA.isLoaded)
            engine.release()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun stftStemSeparator_attenuatesCenteredVocalByAtLeast18DbAndPreservesStereoHarmonics() {
        val sampleRate = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
        val durationSec = 2.0f
        val frames = (durationSec * sampleRate).toInt()
        val outBlock = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)

        // 1. Centered 1 kHz vocal-band sine wave (L == R) must attenuate >= 18 dB when VOC is muted
        val centeredVocalPcm = synthToneStereoPcm(freqHz = 1000f, durationSeconds = durationSec, amplitude = 0.55f)
        val engine = SongMixerBetaEngine()
        engine.loadTestPcm(MixerDeckId.DECK_A, centeredVocalPcm, "Centered 1kHz Vocal", bpm = 120f)
        engine.setCrossfader(-1.0f)
        engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, false)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)

        // Unity stems (1.0 / 1.0 / 1.0) -> COLA STFT must reconstruct within ~0.5 dB of input RMS
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 1.0f)
        repeat(8) { engine.mixBlockZeroAlloc(outBlock) }
        val vocalUnityRms = rmsOfInterleaved(outBlock)
        val expectedInputRms = 0.55f / sqrt(2.0f)
        val unityErrDb = abs(20f * log10((vocalUnityRms / expectedInputRms).coerceAtLeast(1e-6f)))
        assertTrue(
            "Unity STFT stem sum must match input RMS cleanly (errDb=$unityErrDb dB)",
            unityErrDb < 0.75f
        )

        // Mute VOC (DRM=1.0, HRM=1.0, VOC=0.0)
        engine.toggleStemMute(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS)
        repeat(12) { engine.mixBlockZeroAlloc(outBlock) }
        val vocalMutedRms = rmsOfInterleaved(outBlock)
        val attenuationDb = 20f * log10((vocalMutedRms / vocalUnityRms.coerceAtLeast(1e-6f)).coerceAtLeast(1e-6f))
        assertTrue(
            "Centered 1 kHz vocal must be attenuated >= 18 dB when VOC is muted (measured=$attenuationDb dB)",
            attenuationDb <= -18.0f
        )
        engine.release()

        // 2. Hard-panned stereo harmonic signal (L = -R at 1.2 kHz + 4.5 kHz) must remain preserved when VOC is muted
        val sideHarmonicPcm = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRate.toDouble()
            val sig = 0.30 * sin(2.0 * PI * 1200.0 * t) + 0.25 * sin(2.0 * PI * 4500.0 * t)
            val sL = (sig * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            val sR = (-sig * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            sideHarmonicPcm[i * 2] = sL
            sideHarmonicPcm[i * 2 + 1] = sR
        }
        val harmEngine = SongMixerBetaEngine()
        harmEngine.loadTestPcm(MixerDeckId.DECK_A, sideHarmonicPcm, "Stereo Side Harmonics", bpm = 120f)
        harmEngine.setCrossfader(-1.0f)
        harmEngine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
        harmEngine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, false)
        harmEngine.setPlayingForTest(MixerDeckId.DECK_A, true)

        repeat(8) { harmEngine.mixBlockZeroAlloc(outBlock) }
        val harmUnityRms = rmsOfInterleaved(outBlock)

        harmEngine.toggleStemMute(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS)
        repeat(12) { harmEngine.mixBlockZeroAlloc(outBlock) }
        val harmVocMutedRms = rmsOfInterleaved(outBlock)
        val harmDiffDb = 20f * log10((harmVocMutedRms / harmUnityRms.coerceAtLeast(1e-6f)).coerceAtLeast(1e-6f))
        assertTrue(
            "Hard-panned L=-R stereo harmonics must remain preserved when VOC is muted (delta=$harmDiffDb dB)",
            harmDiffDb >= -1.5f
        )

        // Solo Harmonics (DRM=0, VOC=0, HRM=1) -> L=-R stereo harmonic stays preserved
        harmEngine.toggleStemMute(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS)
        repeat(12) { harmEngine.mixBlockZeroAlloc(outBlock) }
        val harmSoloRms = rmsOfInterleaved(outBlock)
        val harmSoloDiffDb = 20f * log10((harmSoloRms / harmUnityRms.coerceAtLeast(1e-6f)).coerceAtLeast(1e-6f))
        assertTrue(
            "Hard-panned L=-R stereo harmonics must remain preserved when only HRM is active (delta=$harmSoloDiffDb dB)",
            harmSoloDiffDb >= -1.5f
        )
        harmEngine.release()
    }

    @Test
    fun stftStemSeparator_hotPathAllocatesZeroHeapBytesWithMuteFxAndAllStemsActive() {
        val engine = SongMixerBetaEngine()
        val trackA = synthMultiBandStereoPcm(durationSeconds = 12.0f)
        val trackB = synthMultiBandStereoPcm(durationSeconds = 12.0f)
        engine.loadTestPcm(MixerDeckId.DECK_A, trackA, "STFT HotPath A", bpm = 126f)
        engine.loadTestPcm(MixerDeckId.DECK_B, trackB, "STFT HotPath B", bpm = 122f)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)
        engine.setPlayingForTest(MixerDeckId.DECK_B, true)
        engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
        engine.setDeckControlMode(MixerDeckId.DECK_B, DeckControlMode.STEMS)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, true)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_B, true)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 0.0f)
        engine.setStemGain(MixerDeckId.DECK_B, SongMixerBetaEngine.StemSlot.DRUMS, 0.85f)
        engine.setCrossfader(0.0f)

        val outPcm = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
        for (i in 0 until 600) {
            engine.mixBlockZeroAlloc(outPcm)
        }

        val threadMx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
            if (!threadMx.isThreadAllocatedMemoryEnabled) {
                threadMx.isThreadAllocatedMemoryEnabled = true
            }
            threadMx.currentThreadAllocatedBytes
            var minAllocated = Long.MAX_VALUE
            var pass = 0
            while (pass < 4) {
                val before = threadMx.currentThreadAllocatedBytes
                for (block in 0 until 500) {
                    engine.mixBlockZeroAlloc(outPcm)
                }
                val after = threadMx.currentThreadAllocatedBytes
                val delta = (after - before).coerceAtLeast(0L)
                if (delta < minAllocated) minAllocated = delta
                if (minAllocated == 0L) break
                pass++
            }
            assertEquals(
                "STFT stem-mixing hot path must allocate 0 heap bytes across 500 blocks, but measured $minAllocated bytes",
                0L,
                minAllocated
            )
        }
        engine.release()
    }

    private fun synthRealisticVocalSignalPcm(
        durationSeconds: Float = 1.0f,
        sampleRate: Int = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
    ): ShortArray {
        val frames = (durationSeconds * sampleRate).toInt()
        val pcm = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRate.toDouble()
            // 4 Hz amplitude-modulated vocal syllables
            val syllableEnv = 0.25 + 0.75 * (0.5 * (1.0 - kotlin.math.cos(2.0 * PI * 4.0 * t)))
            val formants = (
                0.35 * sin(2.0 * PI * 300.0 * t) +
                    0.30 * sin(2.0 * PI * 900.0 * t) +
                    0.22 * sin(2.0 * PI * 2200.0 * t) +
                    0.13 * sin(2.0 * PI * 3600.0 * t)
                ) * syllableEnv
            // Sharp centered consonant bursts (4.5 kHz, 12 ms bursts at 4 Hz)
            val cyclePos = t % 0.25
            val consonant = if (cyclePos in 0.020..0.032) {
                val u = (cyclePos - 0.020) / 0.012
                val win = sin(PI * u)
                0.22 * win * sin(2.0 * PI * 4500.0 * t)
            } else {
                0.0
            }
            val midVocal = (formants + consonant) * 0.55
            // ~15% stereo chorus/reverb side energy (|S|^2 / (|M|^2 + |S|^2) ~= 0.15 -> |S| ~= 0.42 * |M|)
            val chorusSide = (
                0.35 * sin(2.0 * PI * 303.0 * t + 0.7) +
                    0.30 * sin(2.0 * PI * 907.0 * t + 1.3) +
                    0.22 * sin(2.0 * PI * 2211.0 * t + 2.1) +
                    0.13 * sin(2.0 * PI * 3615.0 * t + 0.4)
                ) * syllableEnv * 0.21
            val l = ((midVocal + chorusSide) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            val r = ((midVocal - chorusSide) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[i * 2] = l
            pcm[i * 2 + 1] = r
        }
        return pcm
    }

    private fun synthRealisticDrumSignalPcm(
        durationSeconds: Float = 1.0f,
        sampleRate: Int = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
    ): ShortArray {
        val frames = (durationSeconds * sampleRate).toInt()
        val pcm = ShortArray(frames * 2)
        val rng = java.util.Random(42L)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRate.toDouble()
            // 60 Hz sub-bass kick hits at 0.0s, 0.5s
            val kickCycle = t % 0.50
            val kick = if (kickCycle < 0.18) {
                0.65 * kotlin.math.exp(-kickCycle / 0.070) * sin(2.0 * PI * 60.0 * kickCycle)
            } else {
                0.0
            }
            // Wideband noise snare transients (< 20 ms) at 0.25s, 0.75s
            val snare = if ((t in 0.250..0.268) || (t in 0.750..0.768)) {
                (rng.nextDouble() * 2.0 - 1.0) * 0.55
            } else {
                0.0
            }
            val sample = ((kick + snare) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[i * 2] = sample
            pcm[i * 2 + 1] = sample
        }
        return pcm
    }

    private fun synthRealisticHarmonicPadPcm(
        durationSeconds: Float = 1.0f,
        sampleRate: Int = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
    ): ShortArray {
        val frames = (durationSeconds * sampleRate).toInt()
        val pcm = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRate.toDouble()
            val sigL = 0.28 * sin(2.0 * PI * 220.0 * t) +
                0.22 * sin(2.0 * PI * 440.0 * t) +
                0.16 * sin(2.0 * PI * 660.0 * t)
            val sigR = 0.28 * sin(2.0 * PI * 220.0 * t + PI * 0.5) +
                0.22 * sin(2.0 * PI * 440.0 * t + (2.0 * PI / 3.0)) +
                0.16 * sin(2.0 * PI * 660.0 * t + PI * 0.5)
            pcm[i * 2] = (sigL * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[i * 2 + 1] = (sigR * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        return pcm
    }

    private fun measureDeckRmsAcrossBlocks(
        pcm: ShortArray,
        drumsGain: Float,
        harmGain: Float,
        vocalsGain: Float,
        warmupBlocks: Int = 10,
        measureBlocks: Int = 80
    ): Float {
        val engine = SongMixerBetaEngine()
        engine.loadTestPcm(MixerDeckId.DECK_A, pcm, "Bleed Measure", bpm = 120f)
        engine.setCrossfader(-1.0f)
        engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, false)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, drumsGain)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, harmGain)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, vocalsGain)
        // Pre-snap smoothed gains via initial silent/muted setup? Wait: let warmupBlocks run settle
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)

        val outBlock = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
        for (b in 0 until warmupBlocks) {
            engine.mixBlockZeroAlloc(outBlock)
        }
        var sumSq = 0.0
        var totalSamples = 0L
        for (b in 0 until measureBlocks) {
            engine.mixBlockZeroAlloc(outBlock)
            for (s in outBlock.indices) {
                val v = outBlock[s].toDouble() / 32768.0
                sumSq += v * v
                totalSamples++
            }
        }
        engine.release()
        return sqrt(sumSq / totalSamples.coerceAtLeast(1L)).toFloat()
    }

    @Test
    fun realisticVocalBleedElimination_meetsStrictDbTargetsAcrossVocMutedHrmSoloAndDrmSolo() {
        val vocalPcm = synthRealisticVocalSignalPcm(durationSeconds = 1.0f)
        val drumPcm = synthRealisticDrumSignalPcm(durationSeconds = 1.0f)
        val harmPcm = synthRealisticHarmonicPadPcm(durationSeconds = 1.0f)

        val vocalUnityRms = measureDeckRmsAcrossBlocks(vocalPcm, drumsGain = 1.0f, harmGain = 1.0f, vocalsGain = 1.0f)
        val drumUnityRms = measureDeckRmsAcrossBlocks(drumPcm, drumsGain = 1.0f, harmGain = 1.0f, vocalsGain = 1.0f)
        val harmUnityRms = measureDeckRmsAcrossBlocks(harmPcm, drumsGain = 1.0f, harmGain = 1.0f, vocalsGain = 1.0f)

        // 1. VOC Muted (DRM=1, HRM=1, VOC=0): Vocal attenuated >= -24 dB (<= 6.3% RMS)
        val vocalMutedRms = measureDeckRmsAcrossBlocks(vocalPcm, drumsGain = 1.0f, harmGain = 1.0f, vocalsGain = 0.0f)
        val vocMutedDb = 20f * log10((vocalMutedRms / vocalUnityRms.coerceAtLeast(1e-7f)).coerceAtLeast(1e-7f))
        println("STFT_BLEED_METRICS: VOC_MUTED=${vocMutedDb}dB (ratio=${vocalMutedRms / vocalUnityRms})")
        assertTrue(
            "VOC Muted (DRM=1,HRM=1,VOC=0) must attenuate Vocal Signal >= 24 dB (measured=$vocMutedDb dB)",
            vocMutedDb <= -24.0f
        )

        // 2. HRM Solo (DRM=0, HRM=1, VOC=0): Vocal attenuated >= -24 dB, Harmonic Pad retains >= 55% RMS
        val vocalInHrmSoloRms = measureDeckRmsAcrossBlocks(vocalPcm, drumsGain = 0.0f, harmGain = 1.0f, vocalsGain = 0.0f)
        val hrmSoloVocDb = 20f * log10((vocalInHrmSoloRms / vocalUnityRms.coerceAtLeast(1e-7f)).coerceAtLeast(1e-7f))
        val harmInHrmSoloRms = measureDeckRmsAcrossBlocks(harmPcm, drumsGain = 0.0f, harmGain = 1.0f, vocalsGain = 0.0f)
        val harmRetention = harmInHrmSoloRms / harmUnityRms.coerceAtLeast(1e-7f)
        println("STFT_BLEED_METRICS: HRM_SOLO_VOC=${hrmSoloVocDb}dB, HARM_RETENTION=${harmRetention * 100f}%")
        assertTrue(
            "HRM Solo (DRM=0,HRM=1,VOC=0) must attenuate Vocal Signal >= 24 dB (measured=$hrmSoloVocDb dB)",
            hrmSoloVocDb <= -24.0f
        )
        assertTrue(
            "HRM Solo (DRM=0,HRM=1,VOC=0) must retain >= 55% Harmonic Instrument RMS (measured=${harmRetention * 100f}%)",
            harmRetention >= 0.55f
        )

        // 3. DRM Solo (DRM=1, HRM=0, VOC=0): Vocal attenuated >= -22 dB, Drum Signal retains >= 55% RMS
        val vocalInDrmSoloRms = measureDeckRmsAcrossBlocks(vocalPcm, drumsGain = 1.0f, harmGain = 0.0f, vocalsGain = 0.0f)
        val drmSoloVocDb = 20f * log10((vocalInDrmSoloRms / vocalUnityRms.coerceAtLeast(1e-7f)).coerceAtLeast(1e-7f))
        val drumInDrmSoloRms = measureDeckRmsAcrossBlocks(drumPcm, drumsGain = 1.0f, harmGain = 0.0f, vocalsGain = 0.0f)
        val drumRetention = drumInDrmSoloRms / drumUnityRms.coerceAtLeast(1e-7f)
        println("STFT_BLEED_METRICS: DRM_SOLO_VOC=${drmSoloVocDb}dB, DRUM_RETENTION=${drumRetention * 100f}%")
        assertTrue(
            "DRM Solo (DRM=1,HRM=0,VOC=0) must attenuate Vocal Signal >= 22 dB (measured=$drmSoloVocDb dB)",
            drmSoloVocDb <= -22.0f
        )
        assertTrue(
            "DRM Solo (DRM=1,HRM=0,VOC=0) must retain >= 55% Drum Signal RMS (measured=${drumRetention * 100f}%)",
            drumRetention >= 0.55f
        )
    }

    @Test
    fun realisticVocalBleedElimination_stftHotPath0ByteAllocation() {
        val engine = SongMixerBetaEngine()
        val vocalPcm = synthRealisticVocalSignalPcm(durationSeconds = 2.0f)
        val drumPcm = synthRealisticDrumSignalPcm(durationSeconds = 2.0f)
        engine.loadTestPcm(MixerDeckId.DECK_A, vocalPcm, "Vocal HotPath", bpm = 120f)
        engine.loadTestPcm(MixerDeckId.DECK_B, drumPcm, "Drum HotPath", bpm = 120f)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)
        engine.setPlayingForTest(MixerDeckId.DECK_B, true)
        engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
        engine.setDeckControlMode(MixerDeckId.DECK_B, DeckControlMode.STEMS)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 0.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 0.0f)
        engine.setStemGain(MixerDeckId.DECK_B, SongMixerBetaEngine.StemSlot.DRUMS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_B, SongMixerBetaEngine.StemSlot.HARMONICS, 0.0f)
        engine.setStemGain(MixerDeckId.DECK_B, SongMixerBetaEngine.StemSlot.VOCALS, 0.0f)

        val outPcm = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
        for (i in 0 until 600) {
            engine.mixBlockZeroAlloc(outPcm)
        }

        val threadMx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
            if (!threadMx.isThreadAllocatedMemoryEnabled) {
                threadMx.isThreadAllocatedMemoryEnabled = true
            }
            threadMx.currentThreadAllocatedBytes
            var minAllocated = Long.MAX_VALUE
            var pass = 0
            while (pass < 4) {
                val before = threadMx.currentThreadAllocatedBytes
                for (block in 0 until 500) {
                    engine.mixBlockZeroAlloc(outPcm)
                }
                val after = threadMx.currentThreadAllocatedBytes
                val delta = (after - before).coerceAtLeast(0L)
                if (delta < minAllocated) minAllocated = delta
                if (minAllocated == 0L) break
                pass++
            }
            assertEquals(
                "STFT HPSS + Mid-suppressed hot path must allocate 0 heap bytes across 500 blocks, but measured $minAllocated bytes",
                0L,
                minAllocated
            )
        }
        engine.release()
    }

    @Test
    fun threeStemLockstepPlayback_isolatesVocDrmHrmCleanly_andAllocatesZeroHeapBytes() {
        val durationSec = 2.0f
        val voc = synthToneStereoPcm(freqHz = 1100f, durationSeconds = durationSec, amplitude = 0.30f)
        val drm = synthRealisticDrumSignalPcm(durationSeconds = durationSec)
        val hrm = synthRealisticHarmonicPadPcm(durationSeconds = durationSec)

        // 1. Measure baseline vocal RMS vs muted-VOC, DRM-solo, and HRM-solo on 3-stem lockstep engine
        val engine = SongMixerBetaEngine()
        engine.loadTestThreeStemsPcm(
            deck = MixerDeckId.DECK_A,
            vocInterleaved = voc,
            drmInterleaved = drm,
            hrmInterleaved = hrm,
            title = "Neural 3-Stem A",
            bpm = 124f
        )
        engine.setCrossfader(-1.0f)
        engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, false)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)
        assertTrue(engine.snapshotState().deckA.neuralStemsReady)

        val outBlock = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)

        // Isolate VOC only -> verify strong vocal output, then mute VOC on VOC-only stems -> >= 40 dB cut
        val zeroStem = ShortArray(voc.size)
        val vocOnlyEngine = SongMixerBetaEngine()
        vocOnlyEngine.loadTestThreeStemsPcm(MixerDeckId.DECK_A, voc, zeroStem, zeroStem, "VOC Isolation", 124f)
        vocOnlyEngine.setCrossfader(-1.0f)
        vocOnlyEngine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
        vocOnlyEngine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, false)
        vocOnlyEngine.setPlayingForTest(MixerDeckId.DECK_A, true)

        repeat(6) { vocOnlyEngine.mixBlockZeroAlloc(outBlock) }
        val vocSoloRms = rmsOfInterleaved(outBlock)
        assertTrue("3-stem VOC solo must output strong vocal signal", vocSoloRms > 0.10f)

        vocOnlyEngine.toggleStemMute(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS)
        repeat(16) { vocOnlyEngine.mixBlockZeroAlloc(outBlock) }
        val vocMutedOnVocStemRms = rmsOfInterleaved(outBlock)
        val vocAttenDb = 20f * log10((vocMutedOnVocStemRms / vocSoloRms.coerceAtLeast(1e-7f)).coerceAtLeast(1e-7f))
        assertTrue(
            "3-stem lockstep VOC mute must eliminate vocal >= 40 dB (measured=$vocAttenDb dB)",
            vocAttenDb <= -40.0f
        )
        vocOnlyEngine.release()

        // Verify DRM solo retains DRM and drops VOC/HRM completely on 3-stem path
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 0.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 0.0f)
        repeat(16) { engine.mixBlockZeroAlloc(outBlock) }
        val drmOnlyRms = rmsOfInterleaved(outBlock)
        assertTrue("3-stem DRM solo must output drum energy cleanly ($drmOnlyRms)", drmOnlyRms > 0.01f)

        // Verify HRM solo retains HRM cleanly
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 0.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 0.0f)
        repeat(16) { engine.mixBlockZeroAlloc(outBlock) }
        val hrmOnlyRms = rmsOfInterleaved(outBlock)
        assertTrue("3-stem HRM solo must match harmonic pad RMS ($hrmOnlyRms)", abs(hrmOnlyRms - rmsOfInterleaved(hrm)) < 0.03f)

        // 2. Verify strictly 0-byte heap allocation across 500 blocks with 3-stem lockstep + MuteFX + tempo pitch shift
        engine.loadTestThreeStemsPcm(MixerDeckId.DECK_B, voc, drm, hrm, "Neural 3-Stem B", 122f)
        engine.setPlayingForTest(MixerDeckId.DECK_A, true)
        engine.setPlayingForTest(MixerDeckId.DECK_B, true)
        engine.setDeckControlMode(MixerDeckId.DECK_B, DeckControlMode.STEMS)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, true)
        engine.setMuteFxEchoEnabled(MixerDeckId.DECK_B, true)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 1.0f)
        engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 0.0f)
        engine.setTempoPercent(MixerDeckId.DECK_B, 4.0f)
        engine.setCrossfader(0.0f)
        engine.setCrossfaderCurve(CrossfaderCurve.BASS_SWAP)

        for (i in 0 until 600) {
            engine.mixBlockZeroAlloc(outBlock)
        }

        val threadMx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
            if (!threadMx.isThreadAllocatedMemoryEnabled) {
                threadMx.isThreadAllocatedMemoryEnabled = true
            }
            threadMx.currentThreadAllocatedBytes
            var minAllocated = Long.MAX_VALUE
            var pass = 0
            while (pass < 4) {
                val before = threadMx.currentThreadAllocatedBytes
                for (block in 0 until 500) {
                    engine.mixBlockZeroAlloc(outBlock)
                }
                val after = threadMx.currentThreadAllocatedBytes
                val delta = (after - before).coerceAtLeast(0L)
                if (delta < minAllocated) minAllocated = delta
                if (minAllocated == 0L) break
                pass++
            }
            assertEquals(
                "3-stem lockstep hot path must allocate 0 heap bytes across 500 blocks, but measured $minAllocated bytes",
                0L,
                minAllocated
            )
        }
        engine.release()
    }

    @Test
    fun releaseAndWipeAllMemory_deletesAllDeckStemAndMixerTempFiles_andResetsState() {
        val tempRoot = java.nio.file.Files.createTempDirectory("mixer_wipe_test").toFile()
        val subDir = java.io.File(tempRoot, "song_mixer_beta").apply { mkdirs() }
        try {
            val tempFiles = listOf(
                java.io.File(tempRoot, "deck_a_voc.pcm"),
                java.io.File(tempRoot, "deck_a_drm.pcm"),
                java.io.File(tempRoot, "deck_a_hrm.pcm"),
                java.io.File(tempRoot, "deck_b_voc.pcm"),
                java.io.File(tempRoot, "mixer_deck_a_999.pcm"),
                java.io.File(subDir, "mixer_deck_b.m4a"),
                java.io.File(subDir, "deck_b_hrm.pcm")
            )
            tempFiles.forEach { it.writeBytes(ByteArray(256)) }
            val keepFile = java.io.File(tempRoot, "keep_user_file.txt").apply { writeText("preserve") }

            val engine = SongMixerBetaEngine(cacheDir = subDir)
            engine.loadTestPcm(MixerDeckId.DECK_A, synthToneStereoPcm(440f, 1.0f), "Wipe Track", bpm = 128f)
            engine.setCrossfader(0.65f)
            engine.setAutomixEnabled(true)
            engine.setDuckGain(0.35f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)

            engine.releaseAndWipeAllMemory(extraCacheRoot = tempRoot)

            for (f in tempFiles) {
                assertFalse("Temporary mixer/stem file must be deleted on exit wipe: ${f.name}", f.exists())
            }
            assertTrue("Unrelated non-mixer file must stay intact", keepFile.exists())
            assertFalse(engine.hasAnyOpenPcmStreamsForTest())
            assertFalse(engine.snapshotState().deckA.isLoaded)
            assertFalse(engine.snapshotState().deckB.isLoaded)
            assertFalse(engine.hasAnyDeckPlaying())
            assertEquals(0.0f, engine.crossfader, 0.0001f)
            assertFalse(engine.automixEnabled)
            assertEquals(1.0f, engine.duckGain, 0.0001f)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun neuralStemSeparator_mixedRadix7680FftAndInstrumentalSplitter_andHeaderValidation() {
        // 1. MixedRadix7680Fft exact forward + inverse roundtrip
        val n = NeuralStemSeparator.MDX_N_FFT
        val fft = NeuralStemSeparator.MixedRadix7680Fft()
        val origRe = FloatArray(n) { i ->
            (0.45 * sin(2.0 * PI * 440.0 * i / 48000.0) + 0.30 * kotlin.math.cos(2.0 * PI * 3120.0 * i / 48000.0)).toFloat()
        }
        val re = origRe.copyOf()
        val im = FloatArray(n)
        fft.forwardInPlace(re, im)
        fft.inverseInPlace(re, im)
        var maxErr = 0f
        for (i in 0 until n) {
            val err = abs(re[i] - origRe[i])
            if (err > maxErr) maxErr = err
            assertTrue("Inverse FFT imaginary residual must stay near 0 (err=${abs(im[i])})", abs(im[i]) < 1e-3f)
        }
        assertTrue("MixedRadix7680Fft forward->inverse maxError must be < 1e-3f (measured=$maxErr)", maxErr < 1e-3f)

        // 2. InstrumentalSplitter conservation: drm + hrm == inst on synthetic drum + harmonic signal
        val frames = 8192
        val drumPcm = synthRealisticDrumSignalPcm(durationSeconds = frames.toFloat() / 48000f)
        val harmPcm = synthRealisticHarmonicPadPcm(durationSeconds = frames.toFloat() / 48000f)
        val instL = FloatArray(frames)
        val instR = FloatArray(frames)
        for (i in 0 until frames) {
            instL[i] = ((drumPcm[i * 2].toInt() + harmPcm[i * 2].toInt()) / 32768.0f).coerceIn(-1f, 1f)
            instR[i] = ((drumPcm[i * 2 + 1].toInt() + harmPcm[i * 2 + 1].toInt()) / 32768.0f).coerceIn(-1f, 1f)
        }
        val drmL = FloatArray(frames)
        val drmR = FloatArray(frames)
        val hrmL = FloatArray(frames)
        val hrmR = FloatArray(frames)
        val splitter = NeuralStemSeparator.InstrumentalSplitter(48_000)
        splitter.splitChunk(instL, instR, frames, drmL, drmR, hrmL, hrmR)

        var maxReconErr = 0f
        for (i in 512 until frames - 512) {
            val errL = abs((drmL[i] + hrmL[i]) - instL[i])
            val errR = abs((drmR[i] + hrmR[i]) - instR[i])
            if (errL > maxReconErr) maxReconErr = errL
            if (errR > maxReconErr) maxReconErr = errR
        }
        assertTrue("InstrumentalSplitter drm + hrm must reconstruct inst cleanly (maxErr=$maxReconErr)", maxReconErr < 1e-3f)

        // 3. ONNX header validation rejects HTML/JSON error pages and accepts valid binary ModelProto prefix
        val tempDir = java.nio.file.Files.createTempDirectory("onnx_header_test").toFile()
        try {
            val htmlFile = java.io.File(tempDir, "err.onnx").apply {
                writeBytes(("<html><body>404 Not Found</body></html>" + " ".repeat(64)).toByteArray())
            }
            val jsonFile = java.io.File(tempDir, "json.onnx").apply {
                writeBytes(("{\"error\":\"rate limited\"}" + " ".repeat(64)).toByteArray())
            }
            val validFile = java.io.File(tempDir, "valid.onnx").apply {
                val bytes = ByteArray(128)
                bytes[0] = 0x08
                bytes[1] = 0x08
                bytes[2] = 0x12
                writeBytes(bytes)
            }
            assertFalse(NeuralStemSeparator.hasValidOnnxHeader(htmlFile))
            assertFalse(NeuralStemSeparator.hasValidOnnxHeader(jsonFile))
            assertTrue(NeuralStemSeparator.hasValidOnnxHeader(validFile))
        } finally {
            tempDir.deleteRecursively()
        }

        // 4. In-place InstrumentalSplitter buffer reuse (outHrmL === instL, outHrmR === instR) matches separate-buffer split
        val inPlaceL = instL.copyOf()
        val inPlaceR = instR.copyOf()
        val drmInPlaceL = FloatArray(frames)
        val drmInPlaceR = FloatArray(frames)
        splitter.splitChunk(inPlaceL, inPlaceR, frames, drmInPlaceL, drmInPlaceR, inPlaceL, inPlaceR)
        var maxInPlaceErr = 0f
        for (i in 0 until frames) {
            val eDrmL = abs(drmInPlaceL[i] - drmL[i])
            val eDrmR = abs(drmInPlaceR[i] - drmR[i])
            val eHrmL = abs(inPlaceL[i] - hrmL[i])
            val eHrmR = abs(inPlaceR[i] - hrmR[i])
            maxInPlaceErr = maxOf(maxInPlaceErr, eDrmL, eDrmR, eHrmL, eHrmR)
        }
        assertTrue("In-place InstrumentalSplitter reuse must match separate-buffer output (maxErr=$maxInPlaceErr)", maxInPlaceErr < 1e-6f)
    }

    @Test
    fun progressiveReadyNeuralFrames_readsNeuralBelowWatermark_fallsBackAboveWatermark_andAllocatesZeroHeapBytes() {
        val tempDir = java.nio.file.Files.createTempDirectory("progressive_neural_test").toFile()
        val engine = SongMixerBetaEngine(cacheDir = tempDir)
        try {
            val sampleRate = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
            val totalFrames = sampleRate * 2 // 2.0 seconds = 96,000 frames
            val watermarkFrames = sampleRate // 1.0 second = 48,000 frames

            // Source mix PCM: 80 Hz sub-bass tone across full 2.0s
            val sourcePcm = synthToneStereoPcm(freqHz = 80f, durationSeconds = 2.0f, amplitude = 0.50f)
            val sourceFile = java.io.File(tempDir, "source_mix.pcm")
            java.io.FileOutputStream(sourceFile).use { fos ->
                val bb = java.nio.ByteBuffer.allocate(sourcePcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                bb.asShortBuffer().put(sourcePcm)
                fos.write(bb.array())
            }

            engine.deckA.attachMappedFile(sourceFile, totalFrames, "Progressive Neural", 124f, onlineSource = false)
            val (_, _, expectedGen) = engine.getDeckSourcePcmSnapshot(MixerDeckId.DECK_A)

            // Pre-allocate 3 stem files at totalFrames * 4 bytes, write only chunk 1 [0..watermarkFrames)
            val vocFile = java.io.File(tempDir, "deck_a_voc.pcm")
            val drmFile = java.io.File(tempDir, "deck_a_drm.pcm")
            val hrmFile = java.io.File(tempDir, "deck_a_hrm.pcm")
            val totalBytes = totalFrames.toLong() * 4L

            val chunkHrmPcm = ShortArray(watermarkFrames * 2)
            for (i in 0 until watermarkFrames) {
                val t = i.toDouble() / sampleRate.toDouble()
                val s = (0.45 * sin(2.0 * PI * 2400.0 * t) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
                chunkHrmPcm[i * 2] = s
                chunkHrmPcm[i * 2 + 1] = (-s.toInt()).coerceIn(-32768, 32767).toShort()
            }
            val chunkHrmBytes = ByteArray(chunkHrmPcm.size * 2).also { arr ->
                java.nio.ByteBuffer.wrap(arr).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(chunkHrmPcm)
            }

            java.io.RandomAccessFile(vocFile, "rw").use { it.setLength(totalBytes) }
            java.io.RandomAccessFile(drmFile, "rw").use { it.setLength(totalBytes) }
            java.io.RandomAccessFile(hrmFile, "rw").use { raf ->
                raf.setLength(totalBytes)
                raf.seek(0L)
                raf.write(chunkHrmBytes)
            }

            assertTrue(
                "Progressive attach must succeed at watermark",
                engine.attachNeuralThreeStems(
                    deck = MixerDeckId.DECK_A,
                    vocFile = vocFile,
                    drmFile = drmFile,
                    hrmFile = hrmFile,
                    frames = totalFrames,
                    expectedGeneration = expectedGen,
                    initialReadyFrames = watermarkFrames
                )
            )
            assertTrue("neuralStemsReady must flip true immediately after initial chunks", engine.snapshotState().deckA.neuralStemsReady)

            engine.setCrossfader(-1.0f)
            engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
            engine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, false)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)

            val outBlock = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)

            // 1. Below watermark (0..0.5s), HRM solo reads 2400 Hz neural stem directly
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 0.0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 1.0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 0.0f)
            engine.seekToMs(MixerDeckId.DECK_A, 100L)
            repeat(8) { engine.mixBlockZeroAlloc(outBlock) }
            val belowNeuralHrmRms = rmsOfInterleaved(outBlock)
            assertTrue("Below watermark must read neural HRM stem cleanly (rms=$belowNeuralHrmRms)", belowNeuralHrmRms > 0.22f)

            // 2. Scrub past watermark (1250 ms >= 1000 ms): unwritten neural file region has 0s,
            //    so engine MUST fall back to source mix / STFT (not read unwritten zeros!)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 1.0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 1.0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 1.0f)
            engine.seekToMs(MixerDeckId.DECK_A, 1250L)
            repeat(10) { engine.mixBlockZeroAlloc(outBlock) }
            val aboveFallbackFullRms = rmsOfInterleaved(outBlock)
            assertTrue(
                "Above watermark must fall back to full source mix instead of reading unwritten stem zeros (rms=$aboveFallbackFullRms)",
                aboveFallbackFullRms > 0.22f
            )

            // Above watermark with HRM solo (source is 80 Hz sub-bass -> STFT routes <160 Hz to DRM, not HRM)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 0.0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 1.0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 0.0f)
            engine.seekToMs(MixerDeckId.DECK_A, 1250L)
            repeat(10) { engine.mixBlockZeroAlloc(outBlock) }
            val aboveFallbackHrmSoloRms = rmsOfInterleaved(outBlock)
            assertTrue(
                "Above watermark HRM solo falls back to STFT on 80 Hz sub-bass (rms=$aboveFallbackHrmSoloRms)",
                aboveFallbackHrmSoloRms < 0.06f
            )

            // 3. Write chunk 2 [watermarkFrames..totalFrames) to offset and advance readyNeuralFrames
            java.io.RandomAccessFile(hrmFile, "rw").use { raf ->
                raf.seek(watermarkFrames.toLong() * 4L)
                raf.write(chunkHrmBytes)
            }
            assertTrue(engine.updateNeuralReadyFrames(MixerDeckId.DECK_A, totalFrames, expectedGen))
            engine.seekToMs(MixerDeckId.DECK_A, 1250L)
            repeat(12) { engine.mixBlockZeroAlloc(outBlock) }
            val updatedNeuralHrmRms = rmsOfInterleaved(outBlock)
            assertTrue(
                "After updating readyNeuralFrames, region >= 1000ms must immediately play neural HRM stem (rms=$updatedNeuralHrmRms)",
                updatedNeuralHrmRms > 0.22f
            )

            // 4. Verify 0-byte hot-path allocation across watermark transition (neural -> STFT fallback)
            engine.setTestNeuralReadyFrames(MixerDeckId.DECK_A, watermarkFrames)
            engine.toggleAutoLoop(MixerDeckId.DECK_A, 4)
            engine.seekToMs(MixerDeckId.DECK_A, 980L)
            for (i in 0 until 600) {
                if (engine.deckA.playheadFrame >= totalFrames - 2048) {
                    engine.seekToMs(MixerDeckId.DECK_A, 950L)
                }
                engine.mixBlockZeroAlloc(outBlock)
            }

            val threadMx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
            if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
                if (!threadMx.isThreadAllocatedMemoryEnabled) {
                    threadMx.isThreadAllocatedMemoryEnabled = true
                }
                threadMx.currentThreadAllocatedBytes
                var minAllocated = Long.MAX_VALUE
                var pass = 0
                while (pass < 4) {
                    engine.seekToMs(MixerDeckId.DECK_A, 980L)
                    val before = threadMx.currentThreadAllocatedBytes
                    for (block in 0 until 500) {
                        if (engine.deckA.playheadFrame >= totalFrames - 2048) {
                            engine.seekToMs(MixerDeckId.DECK_A, 980L)
                        }
                        engine.mixBlockZeroAlloc(outBlock)
                    }
                    val after = threadMx.currentThreadAllocatedBytes
                    val delta = (after - before).coerceAtLeast(0L)
                    if (delta < minAllocated) minAllocated = delta
                    if (minAllocated == 0L) break
                    pass++
                }
                assertEquals(
                    "Progressive readyNeuralFrames playback + watermark fallback must allocate 0 heap bytes, measured $minAllocated",
                    0L,
                    minAllocated
                )
            }
        } finally {
            engine.releaseAndWipeAllMemory(extraCacheRoot = tempDir)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun diskPcmChunkStream_mixBlockZeroAlloc_streamsAcrossMultiple16KbChunksWithZeroHeapBytesAndClosesHandles() {
        assertTrue(
            "Per-stream buffer must be <= 16 KB",
            SongMixerBetaEngine.PcmChunkStream.STREAM_CHUNK_BYTES <= 16_384
        )
        val tempDir = java.nio.file.Files.createTempDirectory("pcm_chunk_stream_test").toFile()
        val engine = SongMixerBetaEngine(cacheDir = tempDir)
        try {
            val sampleRate = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
            val durationSec = 2.0f
            val totalFrames = (sampleRate * durationSec).toInt() // 96,000 frames >> 4,096 chunk frames

            fun writePcmFile(name: String, samples: ShortArray): java.io.File {
                val f = java.io.File(tempDir, name)
                java.io.FileOutputStream(f).use { fos ->
                    val bb = java.nio.ByteBuffer.allocate(samples.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    bb.asShortBuffer().put(samples)
                    fos.write(bb.array())
                }
                return f
            }

            val mixA = synthMultiBandStereoPcm(durationSeconds = durationSec)
            val mixB = synthMultiBandStereoPcm(durationSeconds = durationSec)
            val vocA = synthToneStereoPcm(freqHz = 1100f, durationSeconds = durationSec, amplitude = 0.25f)
            val drmA = synthRealisticDrumSignalPcm(durationSeconds = durationSec)
            val hrmA = synthRealisticHarmonicPadPcm(durationSeconds = durationSec)

            val srcA = writePcmFile("deck_a_mix.pcm", mixA)
            val srcB = writePcmFile("deck_b_mix.pcm", mixB)
            val vocFile = writePcmFile("deck_a_voc.pcm", vocA)
            val drmFile = writePcmFile("deck_a_drm.pcm", drmA)
            val hrmFile = writePcmFile("deck_a_hrm.pcm", hrmA)

            val bars = FloatArray(com.example.model.DeckUiState.MAX_WAVEFORM_BARS) { 0.5f }
            engine.deckA.attachMappedFile(srcA, totalFrames, "Disk A", 124f, onlineSource = false, waveformBars = bars)
            val (_, _, genA) = engine.getDeckSourcePcmSnapshot(MixerDeckId.DECK_A)
            assertTrue(engine.attachNeuralThreeStems(MixerDeckId.DECK_A, vocFile, drmFile, hrmFile, totalFrames, genA, totalFrames))
            engine.deckB.attachMappedFile(srcB, totalFrames, "Disk B", 122f, onlineSource = false, waveformBars = bars)

            assertTrue("Attached disk PcmChunkStreams must report open", engine.hasAnyOpenPcmStreamsForTest())

            engine.setCrossfader(0.0f)
            engine.setCrossfaderCurve(CrossfaderCurve.BASS_SWAP)
            engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
            engine.setDeckControlMode(MixerDeckId.DECK_B, DeckControlMode.STEMS)
            engine.setMuteFxEchoEnabled(MixerDeckId.DECK_A, true)
            engine.setMuteFxEchoEnabled(MixerDeckId.DECK_B, true)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)

            val outBlock = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            // Warm up across multiple 16 KB chunk boundaries (500 * 512 = 256,000 frames > 96,000)
            for (i in 0 until 600) {
                engine.mixBlockZeroAlloc(outBlock)
            }

            val threadMx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
            if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
                if (!threadMx.isThreadAllocatedMemoryEnabled) {
                    threadMx.isThreadAllocatedMemoryEnabled = true
                }
                threadMx.currentThreadAllocatedBytes
                var minAllocated = Long.MAX_VALUE
                var pass = 0
                while (pass < 4) {
                    val before = threadMx.currentThreadAllocatedBytes
                    for (block in 0 until 500) {
                        engine.mixBlockZeroAlloc(outBlock)
                    }
                    val after = threadMx.currentThreadAllocatedBytes
                    val delta = (after - before).coerceAtLeast(0L)
                    if (delta < minAllocated) minAllocated = delta
                    if (minAllocated == 0L) break
                    pass++
                }
                assertEquals(
                    "Disk-backed 3-stem + STFT mixing across 16 KB chunks must allocate 0 heap bytes, measured $minAllocated",
                    0L,
                    minAllocated
                )
            }

            engine.releaseAndWipeAllMemory(extraCacheRoot = tempDir)
            assertFalse("All PcmChunkStream handles must close after releaseAndWipeAllMemory", engine.hasAnyOpenPcmStreamsForTest())
            assertFalse("Temp stem file must be deleted on wipe", vocFile.exists())
            assertFalse("Temp stem file must be deleted on wipe", drmFile.exists())
            assertFalse("Temp stem file must be deleted on wipe", hrmFile.exists())
        } finally {
            engine.releaseAndWipeAllMemory(extraCacheRoot = tempDir)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downsampleCappedWaveformBars_capsAt96BarsAndNormalizesSafely() {
        assertEquals(0, SongMixerBetaEngine.downsampleCappedWaveformBars(FloatArray(0), 0).size)

        val shortPeaks = FloatArray(24) { (it + 1) * 0.1f }
        val shortBars = SongMixerBetaEngine.downsampleCappedWaveformBars(shortPeaks, 24)
        assertEquals(24, shortBars.size)
        assertEquals(1.0f, shortBars[23], 0.001f)
        assertTrue(shortBars.all { it in 0f..1f && it.isFinite() })

        val longPeaks = FloatArray(SongMixerBetaEngine.MAX_TRACK_SECONDS) { idx ->
            when (idx) {
                10 -> Float.NaN
                20 -> Float.POSITIVE_INFINITY
                240 -> 2.0f
                else -> 0.5f
            }
        }
        val capped = SongMixerBetaEngine.downsampleCappedWaveformBars(longPeaks, longPeaks.size)
        assertEquals(com.example.model.DeckUiState.MAX_WAVEFORM_BARS, capped.size)
        assertTrue("All capped waveform bars must be finite and in 0..1", capped.all { it in 0f..1f && it.isFinite() })
    }

    @Test
    fun roundRobinSchedulerPolicy_prioritizesWaitingDeckUntilNeuralThresholdThenAlternates() {
        val totalFrames = 48_000 * 120 // 2 minutes
        val chunkFrames = 258_048 // ~5.38s per chunk; 1 chunk >= 48_000 * 5 threshold

        var aFrames = chunkFrames * 3 // ~16.1s -> NEURAL active
        var aChunks = 3
        var aNeural = true

        var bFrames = 0
        var bChunks = 0
        var bNeural = false

        var lastDeck: MixerDeckId? = MixerDeckId.DECK_A
        val order = mutableListOf<MixerDeckId>()

        for (step in 0 until 8) {
            val picked = NeuralStemSeparator.selectNextDeckRoundRobin(
                taskA = NeuralStemSeparator.DeckChunkProgressState(
                    deck = MixerDeckId.DECK_A,
                    totalFrames = totalFrames,
                    readyNeuralFrames = aFrames,
                    chunksCompleted = aChunks,
                    neuralActive = aNeural
                ),
                taskB = NeuralStemSeparator.DeckChunkProgressState(
                    deck = MixerDeckId.DECK_B,
                    totalFrames = totalFrames,
                    readyNeuralFrames = bFrames,
                    chunksCompleted = bChunks,
                    neuralActive = bNeural
                ),
                lastExecutedDeck = lastDeck
            )!!
            order.add(picked)
            lastDeck = picked
            if (picked == MixerDeckId.DECK_A) {
                aFrames += chunkFrames
                aChunks++
            } else {
                bFrames += chunkFrames
                bChunks++
                if (bChunks >= 1 && bFrames >= 48_000 * 5) {
                    bNeural = true
                }
            }
        }

        // First chunk MUST prioritize DECK_B so it activates NEURAL in 1 chunk (~5.4 s),
        // then alternate DECK_A <-> DECK_B cleanly.
        assertEquals(
            listOf(
                MixerDeckId.DECK_B,
                MixerDeckId.DECK_A,
                MixerDeckId.DECK_B,
                MixerDeckId.DECK_A,
                MixerDeckId.DECK_B,
                MixerDeckId.DECK_A,
                MixerDeckId.DECK_B,
                MixerDeckId.DECK_A
            ),
            order
        )
    }

    @Test
    fun mixedRadix7680Fft_pfa3x5_matchesDirectDftAndRoundTripWithinTolerance() {
        val n = NeuralStemSeparator.MDX_N_FFT
        assertEquals(7680, n)
        val re = FloatArray(n)
        val im = FloatArray(n)
        val orig = FloatArray(n)
        // Multi-tone signal hitting arbitrary prime-factor bins (bin 1, 7, 15, 257, 1023, 3071)
        val bins = intArrayOf(1, 7, 15, 257, 1023, 3071)
        val amps = floatArrayOf(0.35f, -0.25f, 0.42f, 0.18f, -0.31f, 0.22f)
        for (i in 0 until n) {
            var v = 0.0
            for (b in bins.indices) {
                v += amps[b] * kotlin.math.cos(2.0 * kotlin.math.PI * bins[b] * i / n.toDouble())
            }
            orig[i] = v.toFloat()
            re[i] = orig[i]
            im[i] = 0f
        }

        val fft = NeuralStemSeparator.MixedRadix7680Fft()
        fft.forwardInPlace(re, im)

        // Spot-check forward bins against exact O(N) direct DFT formula
        val testBins = intArrayOf(0, 1, 7, 15, 19, 257, 1023, 3071)
        var maxDftErr = 0f
        for (k in testBins) {
            var refRe = 0.0
            var refIm = 0.0
            val wStep = -2.0 * kotlin.math.PI * k / n.toDouble()
            for (i in 0 until n) {
                val angle = wStep * i
                refRe += orig[i] * kotlin.math.cos(angle)
                refIm += orig[i] * kotlin.math.sin(angle)
            }
            val errRe = kotlin.math.abs(re[k] - refRe.toFloat()) / n.toFloat()
            val errIm = kotlin.math.abs(im[k] - refIm.toFloat()) / n.toFloat()
            val err = maxOf(errRe, errIm)
            if (err > maxDftErr) maxDftErr = err
        }
        assertTrue(
            "3x5 PFA MixedRadix7680Fft normalized direct DFT error ($maxDftErr) must be < 1e-3f",
            maxDftErr < 1e-3f
        )

        // Inverse round-trip verification
        fft.inverseInPlace(re, im)
        var maxRoundTripErr = 0f
        for (i in 0 until n) {
            val err = kotlin.math.abs(re[i] - orig[i])
            if (err > maxRoundTripErr) maxRoundTripErr = err
            assertTrue("Inverse FFT output must be finite", re[i].isFinite() && im[i].isFinite())
        }
        assertTrue(
            "3x5 PFA MixedRadix7680Fft round-trip max error ($maxRoundTripErr) must be < 1e-3f",
            maxRoundTripErr < 1e-3f
        )
    }

    @Test
    fun songMixerAudioSmoothing_eliminatesCracklingSteps_andStaysZeroAllocInHotPath() {
        val engine = SongMixerBetaEngine()
        try {
            val totalFrames = 48_000 * 4
            val pcm = ShortArray(totalFrames * 2)
            // Pure 440 Hz stereo tone at ~0.43 amplitude so sample-to-sample derivative is bounded
            for (i in 0 until totalFrames) {
                val s = (kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / 48_000.0) * 14_000.0).toInt().toShort()
                pcm[i * 2] = s
                pcm[i * 2 + 1] = s
            }
            engine.loadTestPcm(MixerDeckId.DECK_A, pcm, "Smooth Tone A")
            engine.loadTestPcm(MixerDeckId.DECK_B, pcm, "Smooth Tone B")
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)
            engine.setCrossfader(-1.0f)

            val blockFrames = SongMixerBetaEngine.BLOCK_FRAMES
            val out = ShortArray(blockFrames * 2)
            // Settle initial playhead micro-fade and filter states
            repeat(6) { engine.mixBlockZeroAlloc(out) }

            fun maxStepDelta(prevSample: Short, buf: ShortArray, frames: Int): Int {
                var maxDelta = 0
                var prev = prevSample.toInt()
                for (f in 0 until frames) {
                    val cur = buf[f * 2].toInt()
                    val d = kotlin.math.abs(cur - prev)
                    if (d > maxDelta) maxDelta = d
                    prev = cur
                }
                return maxDelta
            }

            // 1. Sudden stem mute -> unmute (0 -> 1)
            engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 0f)
            repeat(4) { engine.mixBlockZeroAlloc(out) }
            val beforeUnmute = out[(blockFrames - 1) * 2]
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 1f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 1f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 1f)
            engine.mixBlockZeroAlloc(out)
            val unmuteDelta = maxStepDelta(beforeUnmute, out, blockFrames)
            assertTrue("Stem unmute must ramp smoothly without step pop (maxDelta=$unmuteDelta)", unmuteDelta < 4500)

            // 2. Sudden Filter Sweep jump (0.0 -> -0.85 low-pass) + Classic 3-Band EQ jump
            val beforeFilter = out[(blockFrames - 1) * 2]
            engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.CLASSIC_EQ)
            engine.setClassicEqGain(MixerDeckId.DECK_A, SongMixerBetaEngine.EqSlot.LOW, 1.6f)
            engine.setClassicEqGain(MixerDeckId.DECK_A, SongMixerBetaEngine.EqSlot.MID, 0.5f)
            engine.setClassicEqGain(MixerDeckId.DECK_A, SongMixerBetaEngine.EqSlot.HIGH, 1.5f)
            engine.setFilterPosition(MixerDeckId.DECK_A, -0.85f)
            engine.mixBlockZeroAlloc(out)
            val filterDelta = maxStepDelta(beforeFilter, out, blockFrames)
            assertTrue("Filter sweep + EQ jump must remain click-free (maxDelta=$filterDelta)", filterDelta < 4500)

            // 3. Sudden Crossfader slam (-1.0 -> +1.0)
            val beforeXfader = out[(blockFrames - 1) * 2]
            engine.setCrossfader(1.0f)
            engine.mixBlockZeroAlloc(out)
            val xfaderDelta = maxStepDelta(beforeXfader, out, blockFrames)
            assertTrue("Crossfader slam must ramp smoothly without discontinuity (maxDelta=$xfaderDelta)", xfaderDelta < 4500)

            // 4. Seek jump triggers 5ms click-free micro-fade instead of harsh phase discontinuity
            val beforeSeek = out[(blockFrames - 1) * 2]
            engine.seekToMs(MixerDeckId.DECK_B, 2_123L)
            engine.mixBlockZeroAlloc(out)
            val seekDelta = maxStepDelta(beforeSeek, out, blockFrames)
            assertTrue("Seek must apply anti-pop micro-fade (maxDelta=$seekDelta)", seekDelta < 5500)

            // 5. Measure strict 0-byte allocation in mixBlockZeroAlloc hot path via ThreadMXBean
            val threadMx = java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
            if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
                if (!threadMx.isThreadAllocatedMemoryEnabled) {
                    threadMx.isThreadAllocatedMemoryEnabled = true
                }
                // Warmup JIT across 300 blocks
                repeat(300) {
                    engine.mixBlockZeroAlloc(out)
                }
                threadMx.currentThreadAllocatedBytes
                var minAlloc = Long.MAX_VALUE
                for (pass in 0 until 3) {
                    val beforeBytes = threadMx.currentThreadAllocatedBytes
                    repeat(100) {
                        engine.mixBlockZeroAlloc(out)
                    }
                    val afterBytes = threadMx.currentThreadAllocatedBytes
                    val deltaBytes = (afterBytes - beforeBytes).coerceAtLeast(0L)
                    if (deltaBytes < minAlloc) minAlloc = deltaBytes
                    if (minAlloc == 0L) break
                }
                assertEquals(
                    "SongMixerBetaEngine.mixBlockZeroAlloc allocated $minAlloc bytes over 100 blocks (must be 0 bytes)",
                    0L,
                    minAlloc
                )
            }
        } finally {
            engine.release()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SongMixerBetaViewModelLifecycleTest {

    @Test
    fun lazyInitialization_zeroMemoryBeforeOpen_andFullRamAndTempWipeOnExit() {
        val app = RuntimeEnvironment.getApplication()
        val prevCallback = StudioAudioRuntime.onMixerMemoryTrimCallback
        StudioAudioRuntime.onMixerMemoryTrimCallback = null
        StudioAudioRuntime.updateUiForeground(true)

        val mixerSubDir = File(app.cacheDir, "song_mixer_beta").apply { mkdirs() }
        val vocFile = File(app.cacheDir, "deck_a_voc.pcm").apply { writeBytes(ByteArray(128)) }
        val mixFile = File(app.cacheDir, "mixer_deck_a_123.pcm").apply { writeBytes(ByteArray(128)) }
        val subMixFile = File(mixerSubDir, "deck_b_hrm.pcm").apply { writeBytes(ByteArray(128)) }

        val modelDir = File(app.filesDir, NeuralStemSeparator.MODEL_DIR_NAME).apply { mkdirs() }
        val onnxModelFile = File(modelDir, NeuralStemSeparator.MODEL_FILE_NAME).apply {
            writeBytes(ByteArray(1024) { 0x08.toByte() })
        }

        val vm = SongMixerBetaViewModel(app)
        try {
            // 1. Fresh ViewModel before onMixerOpened(): zero engine / separator allocations
            assertFalse(
                "SongMixerBetaEngine must not be allocated before onMixerOpened()",
                vm.hasActiveEngine()
            )
            assertFalse(
                "NeuralStemSeparator must not be allocated before onMixerOpened()",
                vm.hasActiveNeuralSeparator()
            )
            assertEquals(SongMixerBetaState(), vm.state.value)
            assertNull(
                "Memory trim callback must not be registered before onMixerOpened()",
                StudioAudioRuntime.onMixerMemoryTrimCallback
            )

            // 2. Opening Song Mixer lazily allocates engine & separator and registers callbacks
            vm.onMixerOpened()
            assertTrue("SongMixerBetaEngine must exist after onMixerOpened()", vm.hasActiveEngine())
            assertTrue(
                "NeuralStemSeparator must exist after onMixerOpened()",
                vm.hasActiveNeuralSeparator()
            )
            assertNotNull(
                "Memory trim callback must be registered after onMixerOpened()",
                StudioAudioRuntime.onMixerMemoryTrimCallback
            )

            // Mutate ViewModel state away from default
            vm.setHybridMode(HybridMixerMode.LIVE_FX)
            vm.updateYouTubeQuery("test track")
            vm.setCrossfader(0.4f)
            vm.setAutomixEnabled(true)
            assertFalse(
                "State should reflect active mutations before exit",
                vm.state.value == SongMixerBetaState()
            )

            // 3. Exiting wipes engine, separator, temp PCM files, callbacks, and state, keeping .onnx
            vm.exitAndEraseAllRam()
            assertFalse(
                "SongMixerBetaEngine must be nullified on exitAndEraseAllRam()",
                vm.hasActiveEngine()
            )
            assertFalse(
                "NeuralStemSeparator must be nullified on exitAndEraseAllRam()",
                vm.hasActiveNeuralSeparator()
            )
            assertEquals(SongMixerBetaState(), vm.state.value)
            assertNull(
                "onMixerMemoryTrimCallback must be cleared on exitAndEraseAllRam()",
                StudioAudioRuntime.onMixerMemoryTrimCallback
            )
            assertFalse(
                "StudioAudioRuntime.isMixerPlaybackActive must be false after exit",
                StudioAudioRuntime.isMixerPlaybackActive
            )
            assertFalse("Temp stem file deck_a_voc.pcm must be deleted", vocFile.exists())
            assertFalse("Temp mixer file mixer_deck_a_123.pcm must be deleted", mixFile.exists())
            assertFalse("Temp subfolder stem file deck_b_hrm.pcm must be deleted", subMixFile.exists())
            assertTrue(
                "Downloaded .onnx model in filesDir/ai_models/ must be preserved across exit",
                onnxModelFile.exists()
            )
        } finally {
            vm.exitAndEraseAllRam()
            vocFile.delete()
            mixFile.delete()
            subMixFile.delete()
            onnxModelFile.delete()
            StudioAudioRuntime.onMixerMemoryTrimCallback = prevCallback
            StudioAudioRuntime.updateUiForeground(false)
        }
    }

    @Test
    fun roundRobinChunkScheduler_prioritizesDeck2Startup_alternates_cancelsIndependently_andWipesOnExit() = runBlocking {
        kotlinx.coroutines.withTimeout(30_000L) {
            val app = RuntimeEnvironment.getApplication()
            val prevCallback = StudioAudioRuntime.onMixerMemoryTrimCallback
            StudioAudioRuntime.updateUiForeground(true)

            val cacheSubDir = File(app.cacheDir, "song_mixer_beta").apply { mkdirs() }
            // 32 seconds at 48 kHz = 1,536,000 frames (~6 chunks of 258,048 frames each)
            val totalFrames = 48_000 * 32
            val pcmBytes = ByteArray(totalFrames * 4)
            for (i in 0 until totalFrames) {
                val s = ((i % 200) * 60).toShort()
                val off = i * 4
                pcmBytes[off] = (s.toInt() and 0xFF).toByte()
                pcmBytes[off + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
                pcmBytes[off + 2] = pcmBytes[off]
                pcmBytes[off + 3] = pcmBytes[off + 1]
            }
            val srcA = File(cacheSubDir, "test_src_a.pcm").apply { writeBytes(pcmBytes) }
            val srcB = File(cacheSubDir, "test_src_b.pcm").apply { writeBytes(pcmBytes) }

            val vm = SongMixerBetaViewModel(app)
            try {
                vm.onMixerOpened()
                val sep = vm.getNeuralSeparatorForTest()!!
                val engine = vm.getEngineForTest()!!
                sep.testSkipModelValidation = true

                val chunkOrder = Collections.synchronizedList(mutableListOf<MixerDeckId>())
                val deckANeuralActiveGate = CompletableDeferred<Unit>()
                val deckBStartedGate = CompletableDeferred<Unit>()
                val deckBCancelObserveGate = CompletableDeferred<Unit>()
                var deckBChunksCompleted = 0

                engine.loadTestPcm(MixerDeckId.DECK_A, ShortArray(totalFrames * 2), "Deck A")
                engine.loadTestPcm(MixerDeckId.DECK_B, ShortArray(totalFrames * 2), "Deck B")

                sep.testChunkRunner = NeuralStemSeparator.ChunkModelRunner { deck, _, inputBuf, dimF, dimT, onOutput ->
                    chunkOrder.add(deck)
                    // Verify parallel Forward STFT wrote finite values into inputBuf
                    assertTrue("Forward STFT input buffer must have 4*dimF*dimT floats", inputBuf.capacity() >= 4 * dimF * dimT)
                    assertTrue("STFT DC bin must be finite", inputBuf.get(0).isFinite())

                    // Echo 50% of input spectrum back so parallel Inverse STFT + InstrumentalSplitter run end-to-end
                    val outBuf = ByteBuffer.allocateDirect(4 * dimF * dimT * 4)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer()
                    val dup = inputBuf.duplicate().apply { clear() }
                    var idx = 0
                    val totalFloats = 4 * dimF * dimT
                    while (idx < totalFloats) {
                        outBuf.put(idx, dup.get(idx) * 0.5f)
                        idx++
                    }
                    outBuf.rewind()
                    onOutput(outBuf)

                    if (deck == MixerDeckId.DECK_A && chunkOrder.count { it == MixerDeckId.DECK_A } == 2) {
                        deckANeuralActiveGate.complete(Unit)
                        runBlocking { deckBStartedGate.await() }
                    } else if (deck == MixerDeckId.DECK_B) {
                        deckBChunksCompleted++
                        if (deckBChunksCompleted >= 3) {
                            deckBCancelObserveGate.complete(Unit)
                        }
                    }
                }

                // Start Deck A first
                val jobA = async {
                    val res = sep.separatePcmFileToStems(
                        deck = MixerDeckId.DECK_A,
                        sourcePcmFile = srcA,
                        totalFrames = totalFrames,
                        outputCacheDir = cacheSubDir,
                        onProgressiveReady = { readyFrames, v, d, h ->
                            if (engine.getReadyNeuralFrames(MixerDeckId.DECK_A) == 0) {
                                engine.attachNeuralThreeStems(MixerDeckId.DECK_A, v, d, h, totalFrames, 1L, readyFrames)
                            } else {
                                engine.updateNeuralReadyFrames(MixerDeckId.DECK_A, readyFrames, 1L)
                            }
                        },
                        onProgress = {}
                    )
                    if (res.isFailure) {
                        deckANeuralActiveGate.completeExceptionally(res.exceptionOrNull()!!)
                    }
                    res
                }

                // Wait until Deck A has completed 1 chunk (NEURAL active) and entered chunk 2
                deckANeuralActiveGate.await()

                // Launch Deck B at 0% while Deck A is mid-song
                val jobB = async {
                    sep.separatePcmFileToStems(
                        deck = MixerDeckId.DECK_B,
                        sourcePcmFile = srcB,
                        totalFrames = totalFrames,
                        outputCacheDir = cacheSubDir,
                        onProgressiveReady = { readyFrames, v, d, h ->
                            if (engine.getReadyNeuralFrames(MixerDeckId.DECK_B) == 0) {
                                engine.attachNeuralThreeStems(MixerDeckId.DECK_B, v, d, h, totalFrames, 1L, readyFrames)
                            } else {
                                engine.updateNeuralReadyFrames(MixerDeckId.DECK_B, readyFrames, 1L)
                            }
                        },
                        onProgress = {}
                    )
                }
                // Wait deterministically until Deck B is registered in scheduler activeTasks before releasing Deck A
                var waitSteps = 0
                while (!sep.hasActiveTaskForTest(MixerDeckId.DECK_B) && waitSteps < 200) {
                    kotlinx.coroutines.delay(10)
                    waitSteps++
                }
                assertTrue("Deck B must register in scheduler immediately", sep.hasActiveTaskForTest(MixerDeckId.DECK_B))
                deckBStartedGate.complete(Unit)

                // Wait until Deck B has completed at least 3 chunks (startup priority + alternation observed)
                deckBCancelObserveGate.await()

                // Cancel ONLY Deck A mid-separation; Deck B MUST continue to 100% completion
                jobA.cancel()
                val resultB = jobB.await()
                assertTrue("Deck B must succeed even after Deck A is cancelled", resultB.isSuccess)
                val stemsB = resultB.getOrThrow()
                assertTrue(stemsB.vocalsFile.exists())
                assertTrue(stemsB.drumsFile.exists())
                assertTrue(stemsB.harmonicsFile.exists())

                // Verify chunk order: first 2 chunks are DECK_A, then DECK_B's 1st startup chunk preempts Deck A
                // to activate NEURAL in 1 chunk (~5.4s), followed by balanced DECK_A <-> DECK_B alternation!
                assertEquals(MixerDeckId.DECK_A, chunkOrder[0])
                assertEquals(MixerDeckId.DECK_A, chunkOrder[1])
                assertEquals("Deck B startup chunk 1 must preempt Deck A", MixerDeckId.DECK_B, chunkOrder[2])
                assertEquals("After Deck B activates NEURAL in 1 chunk, Deck A alternates next", MixerDeckId.DECK_A, chunkOrder[3])
                assertEquals("After Deck A chunk, Deck B alternates next", MixerDeckId.DECK_B, chunkOrder[4])

                // Verify full wipe on exit cleans up everything
                vm.exitAndEraseAllRam()
                assertFalse(vm.hasActiveEngine())
                assertFalse(vm.hasActiveNeuralSeparator())
                assertFalse(sep.hasActiveOrPendingTasks())
                assertFalse(sep.hasActiveNativeSession())
                assertFalse("Deck B vocals temp file must be erased on exit", stemsB.vocalsFile.exists())
                assertFalse("Deck B drums temp file must be erased on exit", stemsB.drumsFile.exists())
                assertFalse("Deck B harmonics temp file must be erased on exit", stemsB.harmonicsFile.exists())
            } finally {
                vm.exitAndEraseAllRam()
                srcA.delete()
                srcB.delete()
                StudioAudioRuntime.onMixerMemoryTrimCallback = prevCallback
                StudioAudioRuntime.updateUiForeground(false)
            }
        }
    }

    @Test
    fun progressiveNeural_activatesOnOneChunk_andPrioritizesSeekPlayheadChunkOutOfOrder() = runBlocking {
        kotlinx.coroutines.withTimeout(30_000L) {
            val app = RuntimeEnvironment.getApplication()
            val prevCallback = StudioAudioRuntime.onMixerMemoryTrimCallback
            StudioAudioRuntime.updateUiForeground(true)

            val cacheSubDir = File(app.cacheDir, "song_mixer_beta").apply { mkdirs() }
            // 35 seconds at 48 kHz = 1,680,000 frames (~7 chunks of 258,048 frames)
            val totalFrames = 48_000 * 35
            val pcmBytes = ByteArray(totalFrames * 4)
            for (i in 0 until totalFrames) {
                val s = (kotlin.math.sin(2.0 * kotlin.math.PI * 520.0 * i / 48_000.0) * 16_000.0).toInt().toShort()
                val off = i * 4
                pcmBytes[off] = (s.toInt() and 0xFF).toByte()
                pcmBytes[off + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
                pcmBytes[off + 2] = pcmBytes[off]
                pcmBytes[off + 3] = pcmBytes[off + 1]
            }
            val srcA = File(cacheSubDir, "test_seek_priority_a.pcm").apply { writeBytes(pcmBytes) }

            val vm = SongMixerBetaViewModel(app)
            try {
                vm.onMixerOpened()
                val sep = vm.getNeuralSeparatorForTest()!!
                val engine = vm.getEngineForTest()!!
                sep.testSkipModelValidation = true
                engine.loadTestPcm(MixerDeckId.DECK_A, ShortArray(totalFrames * 2) { 4000 }, "Seek Priority Track")

                val completedChunks = Collections.synchronizedList(mutableListOf<Int>())
                val targetSeekChunkIndex = 4
                val seekTargetFrame = targetSeekChunkIndex * 258_048 + 4_096
                var stepFramesObserved = 0
                var firstProgressiveActivationFrames = 0
                var runnerCallCount = 0

                sep.testChunkRunner = NeuralStemSeparator.ChunkModelRunner { deck, _, inputBuf, dimF, dimT, onOutput ->
                    runnerCallCount++
                    val outBuf = ByteBuffer.allocateDirect(4 * dimF * dimT * 4)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer()
                    val dup = inputBuf.duplicate().apply { clear() }
                    var idx = 0
                    val totalFloats = 4 * dimF * dimT
                    while (idx < totalFloats) {
                        outBuf.put(idx, dup.get(idx) * 0.5f)
                        idx++
                    }
                    outBuf.rewind()
                    onOutput(outBuf)

                    // While chunk 0 is finishing, user seeks ahead to chunk 4 -> scheduler must pick chunk 4 next!
                    if (runnerCallCount == 1) {
                        sep.prioritizePlayheadFrame(deck, seekTargetFrame)
                    }
                }

                val job = async {
                    sep.separatePcmFileToStems(
                        deck = MixerDeckId.DECK_A,
                        sourcePcmFile = srcA,
                        totalFrames = totalFrames,
                        outputCacheDir = cacheSubDir,
                        onProgressiveReady = { readyFrames, v, d, h ->
                            if (firstProgressiveActivationFrames == 0) {
                                firstProgressiveActivationFrames = readyFrames
                            }
                            if (engine.getReadyNeuralFrames(MixerDeckId.DECK_A) == 0) {
                                engine.attachNeuralThreeStems(MixerDeckId.DECK_A, v, d, h, totalFrames, 1L, readyFrames)
                            } else {
                                engine.updateNeuralReadyFrames(MixerDeckId.DECK_A, readyFrames, 1L)
                            }
                        },
                        onChunkRangeReady = { completedChunkIndex, stepFrames, totalChunks, contiguousReadyFrames ->
                            stepFramesObserved = stepFrames
                            completedChunks.add(completedChunkIndex)
                            engine.markNeuralChunkReady(
                                deck = MixerDeckId.DECK_A,
                                chunkIndex = completedChunkIndex,
                                stepFrames = stepFrames,
                                totalChunks = totalChunks,
                                contiguousReadyFrames = contiguousReadyFrames,
                                expectedGeneration = 1L
                            )
                        },
                        onProgress = {}
                    )
                }

                val res = job.await()
                assertTrue("Full out-of-order separation must complete cleanly", res.isSuccess)
                assertTrue(stepFramesObserved > 0)
                assertEquals("Initial chunk must be chunk 0", 0, completedChunks[0])
                assertEquals(
                    "Seeking ahead must immediately prioritize chunk $targetSeekChunkIndex as the very next chunk",
                    targetSeekChunkIndex,
                    completedChunks[1]
                )
                assertTrue(
                    "NEURAL must activate immediately after 1 chunk (~5.4s), got $firstProgressiveActivationFrames frames",
                    firstProgressiveActivationFrames in (48_000 * 5)..(48_000 * 6)
                )
                assertEquals(
                    "All chunks (0..6) must be completed without skipping any chunk",
                    (0..6).toSet(),
                    completedChunks.toSet()
                )
            } finally {
                vm.exitAndEraseAllRam()
                srcA.delete()
                StudioAudioRuntime.onMixerMemoryTrimCallback = prevCallback
                StudioAudioRuntime.updateUiForeground(false)
            }
        }
    }
}
