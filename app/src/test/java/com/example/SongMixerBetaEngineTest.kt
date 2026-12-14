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
import okhttp3.MediaType.Companion.toMediaType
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
            // 65 seconds at 48 kHz = 3,120,000 frames (~7 chunks of 516,096 frames each)
            val totalFrames = 48_000 * 65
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

                val sharedOut = FloatArray(2 * NeuralStemSeparator.SPLEETER_DIM_F * NeuralStemSeparator.SPLEETER_DIM_T)
                val sharedOutBuf = ByteBuffer.allocateDirect(sharedOut.size * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()

                sep.testChunkRunner = NeuralStemSeparator.ChunkModelRunner { deck, _, inputBuf, dimF, dimT, onOutput ->
                    chunkOrder.add(deck)
                    // Verify parallel Forward STFT wrote finite Spleeter magnitude values into inputBuf [2, 1, dimT, dimF]
                    val totalFloats = 2 * dimF * dimT
                    assertTrue("Forward STFT input buffer must have 2*dimF*dimT floats", inputBuf.capacity() >= totalFloats)
                    assertTrue("STFT DC bin must be finite", inputBuf.get(0).isFinite())

                    // Echo 50% of input magnitude back via bulk buffer copy so parallel Inverse STFT + InstrumentalSplitter run end-to-end
                    val dup = inputBuf.duplicate().apply { clear() }
                    dup.get(sharedOut, 0, totalFloats)
                    var idx = 0
                    while (idx < totalFloats) {
                        sharedOut[idx] *= 0.5f
                        idx++
                    }
                    sharedOutBuf.clear()
                    sharedOutBuf.put(sharedOut, 0, totalFloats)
                    sharedOutBuf.rewind()
                    onOutput(sharedOutBuf)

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
                // to activate NEURAL in 1 chunk (~10.75s), followed by balanced DECK_A <-> DECK_B alternation!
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
            // 70 seconds at 48 kHz = 3,360,000 frames (7 chunks of 516,096 frames each)
            val totalFrames = 48_000 * 70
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
                val seekTargetFrame = targetSeekChunkIndex * NeuralStemSeparator.SPLEETER_STEP_SAMPLES + 4_096
                var stepFramesObserved = 0
                var firstProgressiveActivationFrames = 0
                var runnerCallCount = 0

                val sharedOut = FloatArray(2 * NeuralStemSeparator.SPLEETER_DIM_F * NeuralStemSeparator.SPLEETER_DIM_T)
                val sharedOutBuf = ByteBuffer.allocateDirect(sharedOut.size * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()

                sep.testChunkRunner = NeuralStemSeparator.ChunkModelRunner { deck, _, inputBuf, dimF, dimT, onOutput ->
                    runnerCallCount++
                    val totalFloats = 2 * dimF * dimT
                    val dup = inputBuf.duplicate().apply { clear() }
                    dup.get(sharedOut, 0, totalFloats)
                    var idx = 0
                    while (idx < totalFloats) {
                        sharedOut[idx] *= 0.5f
                        idx++
                    }
                    sharedOutBuf.clear()
                    sharedOutBuf.put(sharedOut, 0, totalFloats)
                    sharedOutBuf.rewind()
                    onOutput(sharedOutBuf)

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
                    "NEURAL must activate immediately after 1 chunk (~10.75s), got $firstProgressiveActivationFrames frames",
                    firstProgressiveActivationFrames in (48_000 * 10)..(48_000 * 11)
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

    @Test
    fun radix2Fft4096_andTwoForOneStereoStft_reconstructDistinctStereoChannelsExactly() = runBlocking {
        // 1. Verify exact Radix2Fft4096 forward -> inverse round-trip
        val n = NeuralStemSeparator.SPLEETER_N_FFT
        val fft = NeuralStemSeparator.Radix2Fft4096()
        val origRe = FloatArray(n) { i -> kotlin.math.sin(2.0 * kotlin.math.PI * 19.0 * i / n).toFloat() * 0.7f }
        val origIm = FloatArray(n) { i -> kotlin.math.cos(2.0 * kotlin.math.PI * 43.0 * i / n).toFloat() * 0.5f }
        val re = origRe.copyOf()
        val im = origIm.copyOf()
        fft.forwardInPlace(re, im)
        fft.inverseInPlace(re, im)
        var maxErr = 0f
        for (i in 0 until n) {
            maxErr = kotlin.math.max(maxErr, kotlin.math.abs(re[i] - origRe[i]))
            maxErr = kotlin.math.max(maxErr, kotlin.math.abs(im[i] - origIm[i]))
        }
        assertTrue("Radix2Fft4096 roundtrip maxErr=$maxErr must be < 1e-4f", maxErr < 1e-4f)

        // 2. Verify ultra-low-RAM 2-for-1 stereo Forward STFT -> in-place 100% pass-through mask ->
        //    2-for-1 Inverse STFT + exact Hann COLA + seam-only merge reconstructs distinct L (440 Hz)
        //    and R (880 Hz) signals cleanly with zero cross-channel bleed or inter-worker seam clicks!
        val app = RuntimeEnvironment.getApplication()
        val sep = NeuralStemSeparator(app)
        val scratch = NeuralStemSeparator.ChunkScratchBuffers(
            dimF = NeuralStemSeparator.SPLEETER_DIM_F,
            dimT = NeuralStemSeparator.SPLEETER_DIM_T,
            workerCount = 4
        )
        val sr = 48_000.0
        for (i in 0 until scratch.readSamples) {
            scratch.mixPcmL[i] = (kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / sr) * 0.65 * 32767.0)
                .toInt().coerceIn(-32768, 32767).toShort()
            scratch.mixPcmR[i] = (kotlin.math.sin(2.0 * kotlin.math.PI * 880.0 * i / sr) * 0.50 * 32767.0)
                .toInt().coerceIn(-32768, 32767).toShort()
        }
        sep.parallelForwardStft(scratch)
        // Simulate 100% vocal pass-through mask (vocMagOut == mixMagIn) directly in-place
        scratch.buildMaskInPlaceFrom(scratch.inputDirectBuffer)
        val validStart = scratch.marginSamples
        val validEnd = validStart + scratch.stepSamples
        sep.parallelInverseStft(scratch, validStart, validEnd)

        var maxErrL = 0f
        var maxErrR = 0f
        val invShort = 1.0f / 32768.0f
        for (idx in 0 until scratch.stepSamples) {
            val expectedL = scratch.mixPcmL[validStart + idx] * invShort
            val expectedR = scratch.mixPcmR[validStart + idx] * invShort
            maxErrL = kotlin.math.max(maxErrL, kotlin.math.abs(scratch.vocL[idx] - expectedL))
            maxErrR = kotlin.math.max(maxErrR, kotlin.math.abs(scratch.vocR[idx] - expectedR))
        }
        assertTrue("2-for-1 stereo L reconstruction maxErr=$maxErrL must be < 5e-3f", maxErrL < 5e-3f)
        assertTrue("2-for-1 stereo R reconstruction maxErr=$maxErrR must be < 5e-3f", maxErrR < 5e-3f)
    }

    @Test
    fun ultraLowRamNeuralConfig_enforcesCompactScratchHeapAndZeroIdleSessionOnOpen() {
        val scratch = NeuralStemSeparator.ChunkScratchBuffers(
            dimF = NeuralStemSeparator.SPLEETER_DIM_F,
            dimT = NeuralStemSeparator.SPLEETER_DIM_T,
            workerCount = 4
        )
        val heapBytes = scratch.estimateHeapBytes()
        val directBytes = scratch.estimateDirectBytes()
        val totalBytes = heapBytes + directBytes

        // Ultra-low-RAM guarantee: JVM heap scratch cut from 34.0 MB -> ~6.54 MB (<= 7.5 MB cap)
        // and total JVM + DirectByteBuffer scratch <= 12 MB!
        assertTrue(
            "ChunkScratchBuffers JVM heap=${heapBytes / 1024} KB must stay <= 7.5 MB",
            heapBytes <= 7_500_000L
        )
        assertTrue(
            "ChunkScratchBuffers direct=${directBytes / 1024} KB must stay <= 4.5 MB",
            directBytes <= 4_500_000L
        )
        assertTrue(
            "ChunkScratchBuffers total=${totalBytes / 1024} KB must stay <= 12 MB",
            totalBytes <= 12_000_000L
        )
        assertEquals(
            "Default model must use full studio-grade FP32 Spleeter weights (zero quantization loss)",
            "spleeter_vocals.onnx",
            NeuralStemSeparator.MODEL_FILE_NAME
        )
        assertTrue(
            "Low-RAM guard must safely allow 3-4 GB phones (<= 512 MB free required)",
            NeuralStemSeparator.MIN_REQUIRED_AVAIL_RAM_BYTES <= 512L * 1024L * 1024L
        )

        // Opening Song Mixer must NOT eagerly load ONNX native session (0 MB ONNX RAM when idle)
        val app = RuntimeEnvironment.getApplication()
        val vm = SongMixerBetaViewModel(app)
        try {
            vm.onMixerOpened()
            val sep = vm.getNeuralSeparatorForTest()
            assertNotNull("NeuralStemSeparator should be initialized lazily on open", sep)
            assertFalse(
                "Idle Song Mixer must keep 0 MB ONNX native RAM until separation starts",
                sep!!.hasActiveNativeSession()
            )
        } finally {
            vm.exitAndEraseAllRam()
        }
    }

    @Test
    fun wienerSoftMask_hfAirExtension_andChunkBoundaryContinuity_preserveStudioAudioFidelity() = runBlocking {
        // 1. Verify Spleeter Power-2 Wiener Soft Masking: stronger bleed rejection at low ratio
        //    and fuller vocal clarity at high ratio (zero compromise vs linear masking)
        val scratch = NeuralStemSeparator.ChunkScratchBuffers(
            dimF = NeuralStemSeparator.SPLEETER_DIM_F,
            dimT = NeuralStemSeparator.SPLEETER_DIM_T,
            workerCount = 4
        )
        val n = scratch.tensorElementCount
        val mockOut = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        scratch.inputDirectBuffer.clear()
        mockOut.clear()
        // Populate first 4 bins with mixMag = 10.0 and vocMag = [1.0, 5.0, 9.0, 10.0]
        scratch.inputDirectBuffer.put(0, 10.0f)
        scratch.inputDirectBuffer.put(1, 10.0f)
        scratch.inputDirectBuffer.put(2, 10.0f)
        scratch.inputDirectBuffer.put(3, 10.0f)
        mockOut.put(0, 1.0f)  // 10% vocal -> Wiener ~0.0122
        mockOut.put(1, 5.0f)  // 50% vocal -> Wiener  0.5000
        mockOut.put(2, 9.0f)  // 90% vocal -> Wiener ~0.9878
        mockOut.put(3, 10.0f) // 100% vocal -> Wiener 1.0000
        scratch.buildMaskInPlaceFrom(mockOut)

        assertTrue("10% bleed must be suppressed below 0.02 by Wiener mask", scratch.inputDirectBuffer.get(0) < 0.02f)
        assertEquals(0.5f, scratch.inputDirectBuffer.get(1), 1e-4f)
        assertTrue("90% vocal must stay > 0.98 for full vocal clarity", scratch.inputDirectBuffer.get(2) > 0.98f)
        assertEquals(1.0f, scratch.inputDirectBuffer.get(3), 1e-4f)

        // 2. Verify continuous 2-chunk separation has ZERO click/pop at the exact 10.75s chunk boundary,
        //    exact 3-stem sum conservation (voc + drm + hrm == mix), and 13.5 kHz vocal air preservation!
        val app = RuntimeEnvironment.getApplication()
        val cacheSubDir = File(app.cacheDir, "song_mixer_beta").apply { mkdirs() }
        val step = NeuralStemSeparator.SPLEETER_STEP_SAMPLES // 516,096 frames
        val totalFrames = step + 48_000 // ~11.75 seconds (spans chunk 0 -> chunk 1 boundary)
        val srcFile = File(cacheSubDir, "test_seam_fidelity.pcm")
        val sr = 48_000.0
        val pcmChunk = ByteArray(16_384 * 4)
        srcFile.outputStream().use { fos ->
            var frame = 0
            while (frame < totalFrames) {
                val batch = kotlin.math.min(16_384, totalFrames - frame)
                var i = 0
                while (i < batch) {
                    val f = frame + i
                    // Continuous 80 Hz sub-bass (DRM) + 1.2 kHz vocal fundamental + 13.5 kHz vocal air
                    val sig = 0.50 * kotlin.math.sin(2.0 * kotlin.math.PI * 80.0 * f / sr) +
                        0.25 * kotlin.math.sin(2.0 * kotlin.math.PI * 1200.0 * f / sr) +
                        0.15 * kotlin.math.sin(2.0 * kotlin.math.PI * 13_500.0 * f / sr)
                    val s = (sig * 32767.0).toInt().coerceIn(-32768, 32767)
                    val off = i * 4
                    pcmChunk[off] = (s and 0xFF).toByte()
                    pcmChunk[off + 1] = ((s shr 8) and 0xFF).toByte()
                    pcmChunk[off + 2] = (s and 0xFF).toByte()
                    pcmChunk[off + 3] = ((s shr 8) and 0xFF).toByte()
                    i++
                }
                fos.write(pcmChunk, 0, batch * 4)
                frame += batch
            }
        }

        val sep = NeuralStemSeparator(app)
        try {
            sep.testSkipModelValidation = true
            val tmpArr = FloatArray(n)
            sep.testChunkRunner = NeuralStemSeparator.ChunkModelRunner { _, _, inputBuf, dimF, dimT, onOutput ->
                val count = 2 * dimF * dimT
                val dup = inputBuf.duplicate().apply { clear() }
                dup.get(tmpArr, 0, count)
                // Pass 0% below 200 Hz (keep 80 Hz sub-bass 100% in instrumental/DRM) and 100% above 200 Hz (VOC)
                val cutoffBin = (200.0 * NeuralStemSeparator.SPLEETER_N_FFT / sr).toInt()
                for (c in 0 until 2) {
                    val cOff = c * dimT * dimF
                    for (t in 0 until dimT) {
                        val rowOff = cOff + t * dimF
                        for (k in 0 until cutoffBin) {
                            tmpArr[rowOff + k] = 0f
                        }
                    }
                }
                mockOut.clear()
                mockOut.put(tmpArr, 0, count)
                mockOut.rewind()
                onOutput(mockOut)
            }

            val result = sep.separatePcmFileToStems(
                deck = MixerDeckId.DECK_A,
                sourcePcmFile = srcFile,
                totalFrames = totalFrames,
                outputCacheDir = cacheSubDir,
                onProgress = {}
            )
            assertTrue("2-chunk studio fidelity separation must succeed", result.isSuccess)
            val stems = result.getOrThrow()

            // Helper to read left-channel float samples around the exact chunk 0 -> chunk 1 boundary
            fun readLeftFloat(file: File, frameIdx: Int): Float {
                java.io.RandomAccessFile(file, "r").use { raf ->
                    raf.seek(frameIdx.toLong() * 4L)
                    val lo = raf.read() and 0xFF
                    val hi = raf.read()
                    return ((hi shl 8) or lo).toShort().toFloat() / 32768f
                }
            }

            // A. Verify ZERO click/pop at exact chunk boundary (frame step-1 -> step) on 80 Hz bass DRM stem
            val drmBefore = readLeftFloat(stems.drumsFile, step - 1)
            val drmAtSeam = readLeftFloat(stems.drumsFile, step)
            val drmAfter = readLeftFloat(stems.drumsFile, step + 1)
            val seamJump = kotlin.math.abs(drmAtSeam - drmBefore)
            val normalSlope = kotlin.math.abs(drmAfter - drmAtSeam)
            assertTrue(
                "DRM chunk boundary jump=$seamJump must be smooth & click-free (normalSlope=$normalSlope)",
                seamJump < 0.025f
            )

            // B. Verify exact full-spectrum conservation: voc + drm + hrm == mix within 16-bit rounding
            var maxSumErr = 0f
            for (probe in listOf(48_000, step - 10, step, step + 10, step + 24_000)) {
                val mixVal = readLeftFloat(srcFile, probe)
                val sumVal = readLeftFloat(stems.vocalsFile, probe) +
                    readLeftFloat(stems.drumsFile, probe) +
                    readLeftFloat(stems.harmonicsFile, probe)
                maxSumErr = kotlin.math.max(maxSumErr, kotlin.math.abs(sumVal - mixVal))
            }
            assertTrue(
                "3-stem sum must reconstruct original mix bit-faithfully (maxSumErr=$maxSumErr)",
                maxSumErr < 0.002f
            )

            // C. Verify 13.5 kHz vocal air energy is preserved cleanly inside VOC (not brick-wall cut at 12 kHz!)
            val winLen = 2048
            var cosSum = 0.0
            var sinSum = 0.0
            java.io.RandomAccessFile(stems.vocalsFile, "r").use { raf ->
                raf.seek(48_000L * 4L)
                val buf = ByteArray(winLen * 4)
                raf.readFully(buf)
                for (i in 0 until winLen) {
                    val s = ((buf[i * 4 + 1].toInt() shl 8) or (buf[i * 4].toInt() and 0xFF)).toShort() / 32768.0
                    val phase = 2.0 * kotlin.math.PI * 13_500.0 * (48_000 + i) / sr
                    cosSum += s * kotlin.math.cos(phase)
                    sinSum += s * kotlin.math.sin(phase)
                }
            }
            val airAmp = 2.0 * kotlin.math.hypot(cosSum, sinSum) / winLen
            assertTrue(
                "13.5 kHz vocal air amplitude=$airAmp must be preserved smoothly above 12 kHz (expected > 0.05)",
                airAmp > 0.05
            )
        } finally {
            sep.closeNativeHandles()
            srcFile.delete()
            NeuralStemSeparator.wipeAllMixerTempCacheFiles(cacheSubDir)
        }
    }

    @Test
    fun fullThreeMinuteSong_neuralPipeline_completesWellInside10To30SecondBudget() = runBlocking {
        kotlinx.coroutines.withTimeout(30_000L) {
            val app = RuntimeEnvironment.getApplication()
            val cacheSubDir = File(app.cacheDir, "song_mixer_beta").apply { mkdirs() }
            // Full 3-minute song (180 seconds at 48 kHz = 8,640,000 stereo frames = 17 chunks)
            val totalFrames = 48_000 * 180
            val srcFile = File(cacheSubDir, "test_3min_bench.pcm")
            val oneSecBytes = ByteArray(48_000 * 4)
            for (i in 0 until 48_000) {
                val l = (kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / 48_000.0) * 14_000.0).toInt().toShort()
                val r = (kotlin.math.sin(2.0 * kotlin.math.PI * 660.0 * i / 48_000.0) * 12_000.0).toInt().toShort()
                val off = i * 4
                oneSecBytes[off] = (l.toInt() and 0xFF).toByte()
                oneSecBytes[off + 1] = ((l.toInt() shr 8) and 0xFF).toByte()
                oneSecBytes[off + 2] = (r.toInt() and 0xFF).toByte()
                oneSecBytes[off + 3] = ((r.toInt() shr 8) and 0xFF).toByte()
            }
            srcFile.outputStream().use { fos ->
                repeat(180) { fos.write(oneSecBytes) }
            }

            val sep = NeuralStemSeparator(app)
            try {
                sep.testSkipModelValidation = true
                val totalFloats = 2 * NeuralStemSeparator.SPLEETER_DIM_F * NeuralStemSeparator.SPLEETER_DIM_T
                val mockBuf = ByteBuffer.allocateDirect(totalFloats * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                val tmpArr = FloatArray(totalFloats)
                var chunksRun = 0
                var firstChunkElapsedMs = -1L
                val startNs = System.nanoTime()

                sep.testChunkRunner = NeuralStemSeparator.ChunkModelRunner { _, _, inputBuf, dimF, dimT, onOutput ->
                    chunksRun++
                    val n = 2 * dimF * dimT
                    val dup = inputBuf.duplicate().apply { clear() }
                    dup.get(tmpArr, 0, n)
                    var i = 0
                    while (i < n) {
                        tmpArr[i] *= 0.6f
                        i++
                    }
                    mockBuf.clear()
                    mockBuf.put(tmpArr, 0, n)
                    mockBuf.rewind()
                    onOutput(mockBuf)
                }

                val result = sep.separatePcmFileToStems(
                    deck = MixerDeckId.DECK_A,
                    sourcePcmFile = srcFile,
                    totalFrames = totalFrames,
                    outputCacheDir = cacheSubDir,
                    onProgressiveReady = { _, _, _, _ ->
                        if (firstChunkElapsedMs < 0L) {
                            firstChunkElapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        }
                    },
                    onProgress = {}
                )
                val totalElapsedMs = (System.nanoTime() - startNs) / 1_000_000L

                assertTrue("Full 3-minute neural separation pipeline must succeed", result.isSuccess)
                val stems = result.getOrThrow()
                assertEquals("3-minute song must be divided into exactly 17 Spleeter chunks", 17, chunksRun)
                assertEquals(totalFrames.toLong() * 4L, stems.vocalsFile.length())
                assertEquals(totalFrames.toLong() * 4L, stems.drumsFile.length())
                assertEquals(totalFrames.toLong() * 4L, stems.harmonicsFile.length())
                assertTrue(
                    "First chunk progressive NEURAL activation took ${firstChunkElapsedMs}ms (must be < 3000ms)",
                    firstChunkElapsedMs in 0..3_000L
                )
                assertTrue(
                    "Full 3-minute song DSP + STFT/iSTFT + disk pipeline took ${totalElapsedMs}ms (must be < 12000ms)",
                    totalElapsedMs < 12_000L
                )
            } finally {
                sep.closeNativeHandles()
                srcFile.delete()
                NeuralStemSeparator.wipeAllMixerTempCacheFiles(cacheSubDir)
            }
        }
    }

    @Test
    fun fastCutCurve_automixCompletesRapidly_andStatusShowsDeck1AndDeck2() {
        // 1. Verify FAST_CUT sharp cut curve at extreme ends (< 0.12 / > 0.88) and full gain across center
        val gains = FloatArray(4)
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(-0.90f, CrossfaderCurve.FAST_CUT, gains)
        assertEquals(1.0f, gains[0], 1e-4f)
        assertEquals(0.0f, gains[1], 1e-4f)

        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(0.0f, CrossfaderCurve.FAST_CUT, gains)
        assertEquals(1.0f, gains[0], 1e-4f)
        assertEquals(1.0f, gains[1], 1e-4f)

        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(0.90f, CrossfaderCurve.FAST_CUT, gains)
        assertEquals(0.0f, gains[0], 1e-4f)
        assertEquals(1.0f, gains[1], 1e-4f)

        // 2. Verify FAST_CUT selection is respected by Automix/Mix Now (completes <= 150ms, never overwritten by BASS_SWAP)
        val engine = SongMixerBetaEngine()
        try {
            val pcmA = synthSimpleToneStereo(440f, durationSeconds = 4.0f, amplitude = 0.5f)
            val pcmB = synthSimpleToneStereo(660f, durationSeconds = 4.0f, amplitude = 0.5f)
            engine.loadTestPcm(MixerDeckId.DECK_A, pcmA, "Track 1", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, pcmB, "Track 2", bpm = 124f)

            engine.setCrossfader(-1.0f)
            engine.setCrossfaderCurve(CrossfaderCurve.FAST_CUT)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)

            assertTrue("Mix Now must start transition toward Deck 2", engine.triggerMixNow(startAudioLoop = false))
            assertEquals(CrossfaderCurve.FAST_CUT, engine.crossfaderCurve)
            assertEquals("Automix AI transitioning to Deck 2", engine.snapshotState().statusMessage)
            assertTrue(engine.isAutomixing)

            // Cut must finish in <= 120ms (well under 150ms) and pause outgoing Deck 1
            engine.stepAutomixZeroAlloc(120f, startAudioLoop = false)
            assertFalse("FAST_CUT Automix must complete within 120ms", engine.isAutomixing)
            assertEquals(1.0f, engine.crossfader, 1e-4f)
            assertTrue(engine.snapshotState().deckB.isPlaying)
            assertFalse(engine.snapshotState().deckA.isPlaying)

            // Transition back from Deck 2 -> Deck 1 must display "Deck 1"
            assertTrue("Mix Now must start transition toward Deck 1", engine.triggerMixNow(startAudioLoop = false))
            assertEquals("Automix AI transitioning to Deck 1", engine.snapshotState().statusMessage)
            engine.stepAutomixZeroAlloc(120f, startAudioLoop = false)
            assertFalse(engine.isAutomixing)
            assertEquals(-1.0f, engine.crossfader, 1e-4f)
            assertTrue(engine.snapshotState().deckA.isPlaying)
            assertFalse(engine.snapshotState().deckB.isPlaying)
        } finally {
            engine.release()
        }
    }

    @Test
    fun bassSwapCurve_swapsSub200HzLowsCleanlyAcrossCenterWithZeroOverlap() {
        assertEquals(200.0f, SongMixerBetaEngine.CROSSOVER_LOW_HZ, 0.01f)
        val gains = FloatArray(4)

        // Just before swap window (t = 0.45 -> cf = -0.10): full Deck 1 bass, zero Deck 2 bass
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(-0.10f, CrossfaderCurve.BASS_SWAP, gains)
        assertEquals(1.0f, gains[2], 1e-4f)
        assertEquals(0.0f, gains[3], 1e-4f)

        // Exact center (t = 0.50 -> cf = 0.0): zero bass overlap, smooth constant-power mid/high
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(0.0f, CrossfaderCurve.BASS_SWAP, gains)
        assertEquals(0.0f, gains[2], 1e-4f)
        assertEquals(0.0f, gains[3], 1e-4f)
        assertTrue("Mid/High A stays smooth at center", gains[0] > 0.70f)
        assertTrue("Mid/High B stays smooth at center", gains[1] > 0.70f)

        // Just after swap window (t = 0.55 -> cf = +0.10): zero Deck 1 bass, full Deck 2 bass
        SongMixerBetaEngine.computeCrossfaderGainsZeroAlloc(0.10f, CrossfaderCurve.BASS_SWAP, gains)
        assertEquals(0.0f, gains[2], 1e-4f)
        assertEquals(1.0f, gains[3], 1e-4f)
    }

    @Test
    fun leadingSilenceSkip_cuesIdleIncomingDeckPastDeadAirOnAutomixAndPlay() {
        val sr = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
        val silenceFrames = sr * 3 // 3.0 seconds of dead silence
        val audibleFrames = sr * 2 // 2.0 seconds of 440 Hz tone
        val pcmWithSilence = ShortArray((silenceFrames + audibleFrames) * 2)
        for (i in 0 until audibleFrames) {
            val s = (0.55 * sin(2.0 * PI * 440.0 * i / sr.toDouble()) * 32767.0)
                .toInt().coerceIn(-32768, 32767).toShort()
            val idx = (silenceFrames + i) * 2
            pcmWithSilence[idx] = s
            pcmWithSilence[idx + 1] = s
        }

        val engine = SongMixerBetaEngine()
        try {
            val pcmA = synthSimpleToneStereo(330f, durationSeconds = 4.0f, amplitude = 0.5f)
            engine.loadTestPcm(MixerDeckId.DECK_A, pcmA, "Deck 1", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, pcmWithSilence, "Silent Intro Track", bpm = 124f)

            val firstAudible = engine.getFirstAudibleFrame(MixerDeckId.DECK_B)
            assertTrue(
                "firstAudibleFrame ($firstAudible) must skip 3 seconds of leading silence (>= $silenceFrames)",
                firstAudible >= silenceFrames
            )

            // 1. Automix / Mix Now cues idle incoming Deck 2 directly past leading silence
            engine.setCrossfader(-1.0f)
            engine.setCrossfaderCurve(CrossfaderCurve.FAST_CUT)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            assertTrue(engine.triggerMixNow(startAudioLoop = false))
            assertTrue(
                "Automix must cue Deck 2 past 3s silence (playhead=${engine.getDeckPlayheadFrame(MixerDeckId.DECK_B)})",
                engine.getDeckPlayheadFrame(MixerDeckId.DECK_B) >= silenceFrames
            )

            // Complete cut to Deck 2 and verify immediate audible energy (no dead air)
            engine.stepAutomixZeroAlloc(120f, startAudioLoop = false)
            val block = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            repeat(4) { engine.mixBlockZeroAlloc(block) }
            val rms = computeRms(block)
            assertTrue("Deck 2 must produce audible audio immediately after cut (rms=$rms)", rms > 0.15f)

            // 2. Manual Play from frame 0 on an idle deck also skips leading silence
            engine.setPlayingForTest(MixerDeckId.DECK_B, false)
            engine.seekToMs(MixerDeckId.DECK_B, 0L)
            assertEquals(0, engine.getDeckPlayheadFrame(MixerDeckId.DECK_B))
            engine.togglePlayPause(MixerDeckId.DECK_B)
            assertTrue(
                "Pressing Play at 0ms must cue past leading silence (playhead=${engine.getDeckPlayheadFrame(MixerDeckId.DECK_B)})",
                engine.getDeckPlayheadFrame(MixerDeckId.DECK_B) >= silenceFrames
            )
            engine.pauseAllDecks()
        } finally {
            engine.release()
        }
    }

    @Test
    fun youtubeSearchTabsBookmarksPreviewAndExitRamWipe_workEndToEnd() {
        val app = RuntimeEnvironment.getApplication()
        val thumb1 = "https://i.ytimg.com/vi/yt_rec_001/mqdefault.jpg"
        val track1 = com.example.data.YouTubeAudioTrack(
            id = "yt_rec_001",
            title = "Midnight Club Mix",
            artist = "DJ Studio",
            durationSec = 215,
            videoUrl = "https://www.youtube.com/watch?v=yt_rec_001",
            thumbnailUrl = thumb1
        )
        val track2 = com.example.data.YouTubeAudioTrack(
            id = "yt_rec_002",
            title = "Deep House Sunset",
            artist = "Bassline Lab",
            durationSec = 198,
            videoUrl = "https://www.youtube.com/watch?v=yt_rec_002",
            thumbnailUrl = "https://i.ytimg.com/vi/yt_rec_002/mqdefault.jpg"
        )
        val trendingTrack = com.example.data.YouTubeAudioTrack(
            id = "yt_trd_001",
            title = "Peak Hour Anthem",
            artist = "Chart Runner",
            durationSec = 240,
            videoUrl = "https://www.youtube.com/watch?v=yt_trd_001",
            thumbnailUrl = "https://i.ytimg.com/vi/yt_trd_001/mqdefault.jpg"
        )

        val savedFile = File(app.filesDir, "youtube_saved_tracks.json")
        val recentFile = File(app.filesDir, "youtube_recent_tracks.json")
        val previewCacheFile = File(app.cacheDir, "mixer_preview.m4a")
        savedFile.delete()
        recentFile.delete()

        YouTubeAudioSearchClient.testRecommendationOverride = { tab ->
            when (tab) {
                com.example.model.YouTubeSearchTab.FOR_YOU -> Result.success(listOf(track1, track2))
                com.example.model.YouTubeSearchTab.TRENDING -> Result.success(listOf(trendingTrack))
                else -> Result.success(emptyList())
            }
        }

        val vm = com.example.viewmodel.SongMixerBetaViewModel(app)
        try {
            vm.onMixerOpened()

            // 1. Opening overlay with empty query auto-loads FOR_YOU recommendations
            vm.onYouTubeSearchOpened()
            waitUntil(timeoutMs = 3_000L) { vm.state.value.youtubeResults.size == 2 }
            assertEquals(com.example.model.YouTubeSearchTab.FOR_YOU, vm.state.value.youtubeActiveTab)
            assertEquals(listOf(track1, track2), vm.state.value.youtubeResults)

            // 2. Switching to TRENDING loads trending picks
            vm.selectYouTubeTab(com.example.model.YouTubeSearchTab.TRENDING)
            waitUntil(timeoutMs = 3_000L) {
                vm.state.value.youtubeActiveTab == com.example.model.YouTubeSearchTab.TRENDING &&
                    vm.state.value.youtubeResults == listOf(trendingTrack)
            }

            // 3. Bookmark toggle persists and shows up under SAVED tab
            vm.toggleSaveYouTubeTrack(track1)
            waitUntil(timeoutMs = 3_000L) { vm.state.value.youtubeSavedIds.contains(track1.id) }
            assertTrue(vm.state.value.youtubeSavedIds.contains(track1.id))
            vm.selectYouTubeTab(com.example.model.YouTubeSearchTab.SAVED)
            waitUntil(timeoutMs = 3_000L) {
                vm.state.value.youtubeActiveTab == com.example.model.YouTubeSearchTab.SAVED &&
                    vm.state.value.youtubeResults == listOf(track1)
            }
            assertEquals(listOf(track1), vm.state.value.youtubeResults)

            // 4. Populate bounded 4 MB thumbnail LruCache + active preview MediaPlayer + preview temp file
            val bmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.RGB_565)
            YouTubeAudioSearchClient.putThumbnailForTest(thumb1, bmp)
            assertTrue(
                "Thumbnail cache must record inserted bitmap bytes",
                YouTubeAudioSearchClient.getThumbnailCacheSizeBytes() > 0
            )
            previewCacheFile.writeBytes(ByteArray(128))
            vm.attachTestPreviewPlayerForTest(android.media.MediaPlayer(), track1)
            assertTrue(vm.hasActivePreviewPlayerForTest())
            assertEquals(track1, vm.state.value.youtubePreviewTrack)

            // 5. exitAndEraseAllRam() must wipe thumbnail LruCache, preview MediaPlayer, preview cache file, and engine
            vm.exitAndEraseAllRam()
            assertEquals(
                "Thumbnail LruCache must be completely evicted on mixer exit",
                0,
                YouTubeAudioSearchClient.getThumbnailCacheSizeBytes()
            )
            assertFalse("Preview MediaPlayer must be released on mixer exit", vm.hasActivePreviewPlayerForTest())
            assertFalse("Temp preview audio file must be deleted on mixer exit", previewCacheFile.exists())
            assertEquals(null, vm.state.value.youtubePreviewTrack)
            assertEquals(null, vm.getEngineForTest())
        } finally {
            YouTubeAudioSearchClient.testRecommendationOverride = null
            YouTubeAudioSearchClient.evictThumbnailCache()
            vm.exitAndEraseAllRam()
            savedFile.delete()
            recentFile.delete()
            previewCacheFile.delete()
        }
    }

    private fun synthSimpleToneStereo(freqHz: Float, durationSeconds: Float, amplitude: Float): ShortArray {
        val frames = (SongMixerBetaEngine.OUTPUT_SAMPLE_RATE * durationSeconds).toInt()
        val pcm = ShortArray(frames * 2)
        val w = 2.0 * PI * freqHz / SongMixerBetaEngine.OUTPUT_SAMPLE_RATE.toDouble()
        for (i in 0 until frames) {
            val s = (sin(w * i) * amplitude * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            pcm[i * 2] = s
            pcm[i * 2 + 1] = s
        }
        return pcm
    }

    private fun computeRms(pcm: ShortArray): Float {
        if (pcm.isEmpty()) return 0f
        var sumSq = 0.0
        for (s in pcm) {
            val v = s / 32768.0
            sumSq += v * v
        }
        return kotlin.math.sqrt(sumSq / pcm.size).toFloat()
    }

    @Test
    fun remixCopilotManifold100T_initializesUnder1Mb_preventsBassAndVocalClash_andParsesChatOffline() {
        val app = RuntimeEnvironment.getApplication()
        val testDir = File(app.filesDir, "dsp_banks_test_100t").apply {
            deleteRecursively()
            mkdirs()
        }
        val manifold = com.example.dsp.RemixCopilotManifold100T(testDir)
        try {
            assertEquals(100_000_000_000_000L, com.example.dsp.RemixCopilotManifold100T.MANIFOLD_STATE_COUNT)
            assertTrue("100T manifold bank must initialize cleanly", manifold.ensureInitialized())
            assertTrue(manifold.isReady)
            assertTrue(
                "Mapped bank must stay strictly < 1 MB (actual=${manifold.mappedBytes} bytes)",
                manifold.mappedBytes in 100_000 until 1_048_576
            )
            assertEquals(manifold.mappedBytes.toLong(), manifold.allocatedBankBytes())

            val deckA = com.example.model.DeckUiState(
                deckId = MixerDeckId.DECK_A,
                trackTitle = "Club Vocal Anthem",
                isLoaded = true,
                isPlaying = true,
                detectedBpm = 126f,
                vocalsGain = 1.15f,
                drumsGain = 1.10f,
                harmonicsGain = 1.00f
            )
            val deckB = com.example.model.DeckUiState(
                deckId = MixerDeckId.DECK_B,
                trackTitle = "Deep House Groove",
                isLoaded = true,
                isPlaying = true,
                detectedBpm = 124f,
                vocalsGain = 1.00f,
                drumsGain = 1.05f,
                harmonicsGain = 0.95f
            )

            // Deterministic 100T lookup + bass & vocal clash guard when both decks are active
            val plan1 = manifold.solveRemixPlan(deckA, deckB, crossfader = 0.0f)
            val plan2 = manifold.solveRemixPlan(deckA, deckB, crossfader = 0.0f)
            assertEquals("100T preset ID must be deterministic", plan1.presetId100T, plan2.presetId100T)
            assertTrue(plan1.presetId100T in 0L until com.example.dsp.RemixCopilotManifold100T.MANIFOLD_STATE_COUNT)
            assertTrue(
                "Simultaneous active DRMs must carve Deck 2 LOW EQ to prevent sub-bass phase clash (actual=${plan1.deckBTarget.eqLowGain})",
                plan1.deckBTarget.eqLowGain <= 0.70f
            )
            assertTrue(
                "Simultaneous active DRMs must engage gentle HPF on Deck 2 (actual=${plan1.deckBTarget.filterPosition})",
                plan1.deckBTarget.filterPosition >= 0.14f
            )
            assertTrue(
                "Simultaneous active VOCs must duck Deck 2 vocal / carve MID pocket (voc=${plan1.deckBTarget.vocalsGain}, mid=${plan1.deckBTarget.eqMidGain})",
                plan1.deckBTarget.vocalsGain <= 0.35f && plan1.deckBTarget.eqMidGain <= 0.80f
            )
            assertTrue("Plan must provide quick-apply chips", plan1.quickActions.size >= 4)

            // Offline natural-language chat parser checks
            val mashup = manifold.parseRemixChatPrompt("Deck 1 vocals with Deck 2 beat", deckA, deckB, 0f)
            assertTrue(mashup.plan.deckATarget.vocalsGain >= 1.10f)
            assertTrue(mashup.plan.deckATarget.drumsMuted)
            assertTrue(mashup.plan.deckBTarget.vocalsMuted)
            assertTrue(mashup.plan.deckBTarget.drumsGain >= 1.10f)

            val bassSwap = manifold.parseRemixChatPrompt("smooth bass swap", deckA, deckB, 0f)
            assertTrue("Smooth bass swap must stay >= 0.70f (no walkie-talkie)", bassSwap.plan.deckATarget.eqLowGain in 0.70f..0.78f)
            assertTrue("Routine bass swap HPF must stay <= 0.14f", bassSwap.plan.deckATarget.filterPosition in 0.10f..0.14f)
            assertTrue(bassSwap.plan.deckBTarget.eqLowGain >= 1.05f)

            val buildUp = manifold.parseRemixChatPrompt("build up tension", deckA, deckB, 0f)
            assertTrue(buildUp.plan.deckATarget.filterPosition >= 0.30f)

            val reset = manifold.parseRemixChatPrompt("reset everything", deckA, deckB, 0f)
            assertEquals(1.0f, reset.plan.deckATarget.vocalsGain, 1e-4f)
            assertEquals(1.0f, reset.plan.deckATarget.eqLowGain, 1e-4f)
            assertEquals(0.0f, reset.plan.deckATarget.filterPosition, 1e-4f)
            assertEquals(0.0f, reset.plan.crossfaderTarget ?: -1f, 1e-4f)
        } finally {
            manifold.close()
            assertFalse(manifold.isReady)
            assertEquals(0, manifold.mappedBytes)
            testDir.deleteRecursively()
        }
    }

    @Test
    fun aiRemixCopilot100T_masterAccessGate_liveEqFilterSync_chat_andRamWipe() {
        val app = RuntimeEnvironment.getApplication()
        val vm = com.example.viewmodel.SongMixerBetaViewModel(app)
        try {
            // 0 MB while closed: manifold must remain null until onMixerOpened()
            assertEquals(null, vm.getRemixCopilotManifoldForTest())

            vm.onMixerOpened()
            val engine = vm.getEngineForTest()!!
            val manifold = vm.getRemixCopilotManifoldForTest()
            assertNotNull("100T manifold must be created lazily on mixer open", manifold)

            // Wait for background IO bank initialization (< 1 MB mapped file)
            waitUntil(timeoutMs = 5_000L) { vm.state.value.aiCopilot.isManifoldReady }
            assertTrue(
                "Mapped 100T bank must stay strictly < 1 MB",
                vm.state.value.aiCopilot.manifoldMappedBytes in 100_000 until 1_048_576
            )

            engine.loadTestPcm(MixerDeckId.DECK_A, synthSimpleToneStereo(80f, 3.0f, 0.5f), "Lead Vocal Track", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, synthSimpleToneStereo(80f, 3.0f, 0.5f), "Club Groove Track", bpm = 128f)

            // 1. Master AI Access defaults to OFF: changing VOC/DRM/HRM must generate suggestion WITHOUT mutating Deck B EQ/Filter
            assertFalse("Master AI Access must default OFF", vm.state.value.aiCopilot.aiFullAccessEnabled)
            val initialDeckBLow = vm.state.value.deckB.eqLowGain
            val initialDeckBFilter = vm.state.value.deckB.filterPosition

            vm.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 1.32f)
            assertEquals("When AI Access OFF, Deck 2 LOW EQ must NOT be mutated", initialDeckBLow, vm.state.value.deckB.eqLowGain, 1e-4f)
            assertEquals("When AI Access OFF, Deck 2 Filter must NOT be mutated", initialDeckBFilter, vm.state.value.deckB.filterPosition, 1e-4f)
            assertNotNull("Floating box must still generate an active 100T suggestion", vm.state.value.aiCopilot.activeSuggestion)

            // Chat when AI Access OFF: attaches plan without auto-mutating decks
            vm.sendCopilotChatMessage("Deck 1 vocals with Deck 2 beat")
            assertEquals(2, vm.state.value.aiCopilot.chatHistory.size)
            val replyOff = vm.state.value.aiCopilot.chatHistory.last()
            assertFalse(replyOff.isFromUser)
            assertFalse("Chat must NOT auto-apply when AI Access is OFF", replyOff.autoApplied)
            assertFalse("Deck 1 drums must remain unmuted while AI Access is OFF", vm.state.value.deckA.drumsMuted)

            // Explicit 1-tap quick-apply chip works even when Master AI Access is OFF
            val chip = vm.state.value.aiCopilot.activeSuggestion!!.quickActions
                .first { it.id == "vocals_1_beat_2" }
            vm.applyCopilotQuickAction(chip)
            assertTrue(vm.state.value.deckA.drumsMuted)
            assertTrue(vm.state.value.deckB.vocalsMuted)
            assertTrue(vm.state.value.deckA.filterPosition in 0.10f..0.14f)

            // Reset stems back to active on both decks before enabling Master AI Access
            vm.applyCopilotPlan(
                com.example.model.RemixSuggestionPlan(
                    deckATarget = com.example.model.RemixDeckSettings(),
                    deckBTarget = com.example.model.RemixDeckSettings()
                )
            )
            assertEquals(1.0f, vm.state.value.deckB.eqLowGain, 1e-4f)
            assertEquals(0.0f, vm.state.value.deckB.filterPosition, 1e-4f)

            // 2. Enable Master AI Access ON: changing DRM/VOC automatically syncs complementary EQ + LPF/HPF
            vm.setAiFullAccessEnabled(true)
            assertTrue(vm.state.value.aiCopilot.aiFullAccessEnabled)

            vm.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 1.30f)
            assertTrue(
                "AI Access ON + Deck 1 DRM boost must carve Deck 2 LOW EQ safely >= 0.70f (measured=${vm.state.value.deckB.eqLowGain})",
                vm.state.value.deckB.eqLowGain in 0.70f..0.80f
            )
            assertTrue(
                "AI Access ON + Deck 1 DRM boost must engage gentle Deck 2 HPF <= 0.14f (measured=${vm.state.value.deckB.filterPosition})",
                vm.state.value.deckB.filterPosition in 0.10f..0.14f
            )

            // Verify Engine applies 3-band EQ smoothly even in STEMS mode (no audio clipping, gentle non-walkie-talkie low-band trim)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)
            engine.setCrossfader(1.0f) // Full Deck B
            val carvedOut = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            repeat(10) { engine.mixBlockZeroAlloc(carvedOut) }
            val carvedRms = computeRms(carvedOut)
            engine.applyDeckEqAndFilter(MixerDeckId.DECK_B, 1.0f, 1.0f, 1.0f, 0.0f)
            val flatOut = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            repeat(10) { engine.mixBlockZeroAlloc(flatOut) }
            val flatRms = computeRms(flatOut)
            assertTrue(
                "Carved LOW EQ + HPF in STEMS mode must gently trim 80 Hz sub-bass without walkie-talkie collapse (carved=$carvedRms vs flat=$flatRms)",
                carvedRms < flatRms * 0.96f
            )

            // Chat when AI Access ON: auto-applies directly to mixer settings
            vm.sendCopilotChatMessage("smooth bass swap")
            val replyOn = vm.state.value.aiCopilot.chatHistory.last()
            assertTrue("Chat must auto-apply when AI Access is ON", replyOn.autoApplied)
            assertTrue(vm.state.value.deckA.eqLowGain in 0.70f..0.78f)
            assertTrue(vm.state.value.deckB.drumsGain >= 1.15f)

            // 3. exitAndEraseAllRam() closes 100T manifold and wipes chat, suggestions, and access state
            vm.exitAndEraseAllRam()
            assertEquals(null, vm.getRemixCopilotManifoldForTest())
            assertFalse("Manifold reader must be closed on mixer exit", manifold!!.isReady)
            assertFalse(vm.state.value.aiCopilot.aiFullAccessEnabled)
            assertEquals(null, vm.state.value.aiCopilot.activeSuggestion)
            assertTrue(vm.state.value.aiCopilot.chatHistory.isEmpty())
        } finally {
            vm.exitAndEraseAllRam()
        }
    }

    @Test
    fun mixerAiRemixRepository_returnsCleanLocal100tRepliesWithNoFirebasePlaceholderText() = kotlinx.coroutines.runBlocking {
        val tempDir = java.nio.file.Files.createTempDirectory("mixer_repo_close_test").toFile()
        try {
            // 1. Fresh repository must NOT eagerly instantiate a java.io.tmpdir manifold in its constructor
            val lazyRepo = com.example.data.PlaceholderMixerAiRemixRepository()
            assertFalse(
                "Repository constructor must not eagerly open a tmpdir manifold",
                lazyRepo.isManifoldOpen
            )
            lazyRepo.close()
            assertFalse(lazyRepo.isManifoldOpen)

            // 2. Explicit open(tempDir) + Closeable.use() cleanly closes underlying 100T manifold
            val openedManifold: com.example.dsp.RemixCopilotManifold100T
            com.example.data.PlaceholderMixerAiRemixRepository().use { repo ->
                assertFalse(repo.isManifoldOpen)
                openedManifold = repo.open(tempDir)
                assertTrue(openedManifold.ensureInitialized())
                assertTrue(repo.isManifoldOpen)

                val state = com.example.model.SongMixerBetaState(
                    deckA = com.example.model.DeckUiState(
                        deckId = MixerDeckId.DECK_A,
                        trackTitle = "Track One",
                        isLoaded = true,
                        detectedBpm = 124f
                    ),
                    deckB = com.example.model.DeckUiState(
                        deckId = MixerDeckId.DECK_B,
                        trackTitle = "Track Two",
                        isLoaded = true,
                        detectedBpm = 124f
                    )
                )
                val suggestion = repo.suggestRemixAdjustments(state, MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS)
                assertFalse("Suggestion must not be flagged as sample placeholder", suggestion.isSamplePlaceholder)
                assertFalse("Suggestion headline must not reference Firebase", suggestion.headline.contains("Firebase", ignoreCase = true))
                assertFalse("Suggestion reason must not reference Firebase", suggestion.reason.contains("Firebase", ignoreCase = true))

                val reply = repo.sendChatMessage("Deck 1 vocals with Deck 2 beat", state, emptyList())
                assertFalse("Chat reply must not be flagged as sample placeholder", reply.isSamplePlaceholder)
                assertFalse("Chat reply must not contain '[Sample AI'", reply.text.contains("Sample AI", ignoreCase = true))
                assertFalse("Chat reply must not mention Firebase", reply.text.contains("Firebase", ignoreCase = true))
                assertTrue("Chat reply must contain actionable local remix guidance", reply.text.isNotBlank())
                assertNotNull("Chat reply must attach a concrete quick action", reply.suggestedAction)
                assertTrue("Opened manifold should be active before close()", openedManifold.isReady)
            }
            assertFalse("Repository close() must cleanly close underlying manifold reader", openedManifold.isReady)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun leakProofVocalRefinement_power3Wiener_temporalMedian_andSortingNetworks_rejectBleedCleanly() {
        // 1. Exact median5 & median9 sorting networks on unsorted permutations & ties
        assertEquals(3.0f, NeuralStemSeparator.median5(5f, 1f, 4f, 2f, 3f), 1e-6f)
        assertEquals(2.0f, NeuralStemSeparator.median5(2f, 2f, 9f, 0f, 2f), 1e-6f)
        assertEquals(5.0f, NeuralStemSeparator.median9(9f, 1f, 7f, 3f, 8f, 2f, 6f, 4f, 5f), 1e-6f)
        assertEquals(5.0f, NeuralStemSeparator.median9(9f, 8f, 7f, 6f, 5f, 4f, 3f, 2f, 1f), 1e-6f)
        assertEquals(4.0f, NeuralStemSeparator.median9(4f, 4f, 4f, 1f, 9f, 4f, 0f, 8f, 2f), 1e-6f)

        // 2. 3-frame temporal refinement crushes 1-frame snare/hi-hat transient bleed into VOC
        //    and bridges 1-frame vocal dropouts so held vocals don't glitch into DRM/HRM.
        val crushedSpike = NeuralStemSeparator.temporalRefineVocalMask(0.02f, 0.72f, 0.03f)
        assertTrue("1-frame percussive spike must be crushed below 0.16 (measured=$crushedSpike)", crushedSpike < 0.16f)

        val bridgedDropout = NeuralStemSeparator.temporalRefineVocalMask(0.90f, 0.08f, 0.88f)
        assertTrue("1-frame vocal dropout must be bridged above 0.70 (measured=$bridgedDropout)", bridgedDropout > 0.70f)

        val steadyVocal = NeuralStemSeparator.temporalRefineVocalMask(0.92f, 0.94f, 0.91f)
        assertTrue("Steady vocal mask must stay preserved above 0.92 (measured=$steadyVocal)", steadyVocal > 0.92f)

        // 3. Smooth Power-1.8 Soft Wiener suppresses 20% bleed cleanly (~0.076) without walkie-talkie gating,
        //    preserves 0.50 mid-point, and retains > 0.92 vocal clarity at 80%
        val scratch = NeuralStemSeparator.ChunkScratchBuffers(
            dimF = NeuralStemSeparator.SPLEETER_DIM_F,
            dimT = NeuralStemSeparator.SPLEETER_DIM_T,
            workerCount = 4
        )
        val n = scratch.tensorElementCount
        val mockOut = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        scratch.inputDirectBuffer.clear()
        mockOut.clear()
        scratch.inputDirectBuffer.put(0, 10.0f)
        scratch.inputDirectBuffer.put(1, 10.0f)
        scratch.inputDirectBuffer.put(2, 10.0f)
        scratch.inputDirectBuffer.put(3, 10.0f)
        mockOut.put(0, 2.0f) // 20% bleed -> Power-1.8 Soft Wiener ~0.0762
        mockOut.put(1, 5.0f) // 50% -> exact 0.50
        mockOut.put(2, 8.0f) // 80% vocal -> Power-1.8 Soft Wiener ~0.9238
        mockOut.put(3, 10.0f)
        scratch.buildMaskInPlaceFrom(mockOut)

        val bleed20 = scratch.inputDirectBuffer.get(0)
        val mid50 = scratch.inputDirectBuffer.get(1)
        val voc80 = scratch.inputDirectBuffer.get(2)
        val voc100 = scratch.inputDirectBuffer.get(3)
        assertTrue("20% instrumental bleed must be smoothly suppressed < 0.085 (measured=$bleed20)", bleed20 < 0.085f && bleed20 >= NeuralStemSeparator.MIN_SOFT_MASK_FLOOR)
        assertEquals(0.50f, mid50, 1e-4f)
        assertTrue("80% vocal must stay > 0.92 for natural warmth without metallic pinching (measured=$voc80)", voc80 > 0.92f)
        assertEquals(1.0f, voc100, 1e-4f)
    }

    @Test
    fun leakProof2dStftHpss_separatesHarmonicsDrumsAndSubBassVocalsWithMinimalCrossBleed() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val cacheSubDir = File(app.cacheDir, "song_mixer_beta").apply { mkdirs() }
        val sr = 48_000
        val totalFrames = sr * 4 // 4 seconds = 192,000 stereo frames
        val srcFile = File(cacheSubDir, "test_hpss_isolation.pcm")

        // Deterministic PRNG for realistic broadband snare/hi-hat impulses (no flaky randomness)
        var rngState = 0x5A17C3D1L
        fun nextSignedNoise(): Double {
            rngState = (rngState * 6364136223846793005L + 1442695040888963407L)
            val bits = ((rngState ushr 33) and 0x7FFFFFFFL).toDouble() / 2147483647.0
            return bits * 2.0 - 1.0
        }

        val hitCenters = listOf(24_000, 72_000, 120_000, 168_000) // Snare/hi-hat hits every 1.0s (at 0.5s, 1.5s, 2.5s, 3.5s)
        val hitHalfLen = 220 // ~9 ms crisp transient burst
        val rawBytes = ByteArray(totalFrames * 4)
        for (f in 0 until totalFrames) {
            val t = f.toDouble() / sr.toDouble()
            // 1. Sub-50 Hz kick/sub-bass (42 Hz mono) — must NEVER leak into VOC
            val subBass = 0.22 * kotlin.math.sin(2.0 * kotlin.math.PI * 42.0 * t)
            // 2. Sustained wide stereo harmonic triad (440 Hz + 554.37 Hz + 659.25 Hz) — must stay in HRM, not DRM/VOC
            val hrmL = 0.14 * kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * t) +
                0.11 * kotlin.math.sin(2.0 * kotlin.math.PI * 554.37 * t) +
                0.09 * kotlin.math.sin(2.0 * kotlin.math.PI * 659.25 * t)
            val hrmR = -0.12 * kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * t + 0.8) +
                0.11 * kotlin.math.sin(2.0 * kotlin.math.PI * 554.37 * t + 1.4) -
                0.09 * kotlin.math.sin(2.0 * kotlin.math.PI * 659.25 * t + 0.5)
            // 3. Center lead vocal tone (900 Hz mono) — must stay cleanly in VOC
            val voc = 0.20 * kotlin.math.sin(2.0 * kotlin.math.PI * 900.0 * t)
            // 4. Crisp broadband percussive snare/hi-hat burst — must route cleanly to DRM
            var hitEnv = 0.0
            for (hc in hitCenters) {
                val d = kotlin.math.abs(f - hc)
                if (d < hitHalfLen) {
                    hitEnv = 0.5 * (1.0 + kotlin.math.cos(kotlin.math.PI * d / hitHalfLen.toDouble()))
                    break
                }
            }
            val snare = if (hitEnv > 0.0) hitEnv * 0.42 * nextSignedNoise() else 0.0

            val l = ((subBass + hrmL + voc + snare).coerceIn(-0.98, 0.98) * 32767.0).toInt()
            val r = ((subBass + hrmR + voc + snare).coerceIn(-0.98, 0.98) * 32767.0).toInt()
            val off = f * 4
            rawBytes[off] = (l and 0xFF).toByte()
            rawBytes[off + 1] = ((l shr 8) and 0xFF).toByte()
            rawBytes[off + 2] = (r and 0xFF).toByte()
            rawBytes[off + 3] = ((r shr 8) and 0xFF).toByte()
        }
        srcFile.writeBytes(rawBytes)

        val sep = NeuralStemSeparator(app)
        try {
            sep.testSkipModelValidation = true
            val n = 2 * NeuralStemSeparator.SPLEETER_DIM_F * NeuralStemSeparator.SPLEETER_DIM_T
            val mockOut = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            val tmpArr = FloatArray(n)

            // Realistic imperfect neural model output with deliberate bleed to prove post-masking rejects it:
            // - 92% vocal confidence around 900 Hz vocal fundamental (bins 72..82)
            // - 25% sub-bass leak below 60 Hz (bins 0..5) -> MUST be eliminated by sub-80 Hz vocal cut
            // - 22% wide-synth bleed around chord bins (440/554/659 Hz) -> MUST be crushed by Power-3 + Mid-Side gate
            sep.testChunkRunner = NeuralStemSeparator.ChunkModelRunner { _, _, inputBuf, dimF, dimT, onOutput ->
                val count = 2 * dimF * dimT
                val dup = inputBuf.duplicate().apply { clear() }
                dup.get(tmpArr, 0, count)
                for (c in 0 until 2) {
                    val cOff = c * dimT * dimF
                    for (t in 0 until dimT) {
                        val rowOff = cOff + t * dimF
                        for (k in 0 until dimF) {
                            val ratio = when {
                                k in 72..82 -> 0.92f // 900 Hz center vocal
                                k <= 5 -> 0.25f      // Simulated sub-50 Hz kick leak in raw neural output
                                k in 34..60 -> 0.22f // Simulated wide harmonic synth leak
                                else -> 0.0f
                            }
                            tmpArr[rowOff + k] *= ratio
                        }
                    }
                }
                mockOut.clear()
                mockOut.put(tmpArr, 0, count)
                mockOut.rewind()
                onOutput(mockOut)
            }

            val result = sep.separatePcmFileToStems(
                deck = MixerDeckId.DECK_A,
                sourcePcmFile = srcFile,
                totalFrames = totalFrames,
                outputCacheDir = cacheSubDir,
                onProgress = {}
            )
            assertTrue("Isolation test separation must succeed", result.isSuccess)
            val stems = result.getOrThrow()

            fun loadLeftFloats(file: File): FloatArray {
                val bytes = file.readBytes()
                val out = FloatArray(bytes.size / 4)
                for (i in out.indices) {
                    val off = i * 4
                    val s = ((bytes[off + 1].toInt() shl 8) or (bytes[off].toInt() and 0xFF)).toShort()
                    out[i] = s / 32768f
                }
                return out
            }

            fun dftAmp(samples: FloatArray, start: Int, len: Int, freqHz: Double): Double {
                var c = 0.0
                var s = 0.0
                for (i in 0 until len) {
                    val x = samples[start + i].toDouble()
                    val ph = 2.0 * kotlin.math.PI * freqHz * (start + i) / sr.toDouble()
                    c += x * kotlin.math.cos(ph)
                    s += x * kotlin.math.sin(ph)
                }
                return 2.0 * kotlin.math.hypot(c, s) / len.toDouble()
            }

            fun windowRms(samples: FloatArray, start: Int, len: Int): Double {
                var sumSq = 0.0
                for (i in 0 until len) {
                    val v = samples[start + i].toDouble()
                    sumSq += v * v
                }
                return kotlin.math.sqrt(sumSq / len.toDouble())
            }

            val mixL = loadLeftFloats(srcFile)
            val vocL = loadLeftFloats(stems.vocalsFile)
            val drmL = loadLeftFloats(stems.drumsFile)
            val hrmL = loadLeftFloats(stems.harmonicsFile)

            // Steady window at 2.0s (frames 96,000..104,192 — well away from snare hits at 1.5s & 2.5s)
            val steadyStart = 96_000
            val steadyLen = 8_192

            // A. Sub-50 Hz kick/sub-bass MUST NOT leak into VOC
            val vocSub42 = dftAmp(vocL, steadyStart, steadyLen, 42.0)
            assertTrue("42 Hz sub-bass must be 100% excluded from VOC (measured=$vocSub42)", vocSub42 < 0.005)

            // B. Sustained harmonic triad (440 + 554 + 659 Hz) MUST stay cleanly in HRM with minimal DRM/VOC bleed
            val hrmChordAmp = dftAmp(hrmL, steadyStart, steadyLen, 440.0) +
                dftAmp(hrmL, steadyStart, steadyLen, 554.37) +
                dftAmp(hrmL, steadyStart, steadyLen, 659.25)
            val drmChordAmp = dftAmp(drmL, steadyStart, steadyLen, 440.0) +
                dftAmp(drmL, steadyStart, steadyLen, 554.37) +
                dftAmp(drmL, steadyStart, steadyLen, 659.25)
            val vocChordAmp = dftAmp(vocL, steadyStart, steadyLen, 440.0) +
                dftAmp(vocL, steadyStart, steadyLen, 554.37) +
                dftAmp(vocL, steadyStart, steadyLen, 659.25)
            assertTrue(
                "Sustained chord must stay overwhelmingly in HRM vs DRM (hrm=$hrmChordAmp vs drm=$drmChordAmp)",
                hrmChordAmp > drmChordAmp * 6.0 && hrmChordAmp > 0.25
            )
            assertTrue(
                "Wide stereo chord must be rejected from VOC (hrm=$hrmChordAmp vs voc=$vocChordAmp)",
                hrmChordAmp > vocChordAmp * 10.0
            )

            // C. Center 900 Hz vocal MUST stay cleanly in VOC with minimal HRM/DRM bleed
            val vocTone = dftAmp(vocL, steadyStart, steadyLen, 900.0)
            val hrmTone = dftAmp(hrmL, steadyStart, steadyLen, 900.0)
            val drmTone = dftAmp(drmL, steadyStart, steadyLen, 900.0)
            assertTrue(
                "900 Hz center vocal must stay overwhelmingly in VOC (voc=$vocTone, hrm=$hrmTone, drm=$drmTone)",
                vocTone > 0.16 && vocTone > hrmTone * 10.0 && vocTone > drmTone * 10.0
            )

            // D. Crisp percussive snare/hi-hat burst at 1.5s (frame 72,000) MUST route cleanly into DRM vs HRM
            // Measure high-passed energy (> 2 kHz, simple 2nd difference) inside the snare hit window
            fun highBandRms(samples: FloatArray, start: Int, len: Int): Double {
                var sumSq = 0.0
                for (i in 2 until len) {
                    val hp = samples[start + i] - 2f * samples[start + i - 1] + samples[start + i - 2]
                    sumSq += hp * hp
                }
                return kotlin.math.sqrt(sumSq / (len - 2).toDouble())
            }
            val hitStart = 72_000 - 180
            val hitLen = 360
            val drmHitHpRms = highBandRms(drmL, hitStart, hitLen)
            val hrmHitHpRms = highBandRms(hrmL, hitStart, hitLen)
            val vocHitHpRms = highBandRms(vocL, hitStart, hitLen)
            assertTrue(
                "Percussive snare/hi-hat transient must isolate into DRM vs HRM (drm=$drmHitHpRms, hrm=$hrmHitHpRms)",
                drmHitHpRms > hrmHitHpRms * 2.5 && drmHitHpRms > 0.12
            )
            assertTrue(
                "Percussive snare/hi-hat transient must NOT leak into VOC (drm=$drmHitHpRms, voc=$vocHitHpRms)",
                vocHitHpRms < drmHitHpRms * 0.10
            )

            // E. Bit-faithful 3-stem sum conservation across both steady harmonic frames and snare hits
            var maxSumErr = 0f
            for (idx in listOf(48_000, 72_000, 72_040, 96_500, 120_000, 144_000)) {
                val err = kotlin.math.abs((vocL[idx] + drmL[idx] + hrmL[idx]) - mixL[idx])
                if (err > maxSumErr) maxSumErr = err
            }
            assertTrue("Exact 3-stem conservation voc + drm + hrm == mix (maxErr=$maxSumErr)", maxSumErr < 0.002f)

            // Sanity: steady window RMS in DRM should be tiny when no drum is playing
            val drmSteadyRms = windowRms(drmL, steadyStart, steadyLen)
            val hrmSteadyRms = windowRms(hrmL, steadyStart, steadyLen)
            assertTrue(
                "During drum-free harmonic section, DRM bleed must stay minimal (drmRms=$drmSteadyRms vs hrmRms=$hrmSteadyRms)",
                drmSteadyRms < hrmSteadyRms * 0.25
            )
        } finally {
            sep.closeNativeHandles()
            srcFile.delete()
            NeuralStemSeparator.wipeAllMixerTempCacheFiles(cacheSubDir)
        }
    }

    @Test
    fun audioEarsTelemetry_detectsBassAndVocalClash_andAllocatesZeroBytesOnHotPath() {
        val engine = SongMixerBetaEngine()
        try {
            // 1. Sub-bass clash test: 80 Hz on both Deck 1 and Deck 2 playing simultaneously
            engine.loadTestPcm(MixerDeckId.DECK_A, synthSimpleToneStereo(80f, 3.0f, 0.55f), "Sub Bass A", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, synthSimpleToneStereo(80f, 3.0f, 0.55f), "Sub Bass B", bpm = 124f)
            engine.setCrossfader(0.0f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)

            val out = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            repeat(12) { engine.mixBlockZeroAlloc(out) } // > 2400 frames (~50ms ears window)
            val bassEars = engine.snapshotAudioEarsTelemetry()
            assertTrue("AudioEarsAnalyzer must publish snapshots (updateCounter=${bassEars.updateCounter})", bassEars.updateCounter > 0L)
            assertTrue("Deck 1 80 Hz bass RMS must be detected (measured=${bassEars.deckABassRms})", bassEars.deckABassRms > 0.08f)
            assertTrue("Deck 2 80 Hz bass RMS must be detected (measured=${bassEars.deckBBassRms})", bassEars.deckBBassRms > 0.08f)
            assertTrue("Dual 80 Hz sub-bass must trigger high bassClashScore (measured=${bassEars.bassClashScore})", bassEars.bassClashScore > 0.50f)

            // 2. Vocal-band clash test: 1000 Hz on both Deck 1 and Deck 2
            engine.loadTestPcm(MixerDeckId.DECK_A, synthSimpleToneStereo(1000f, 3.0f, 0.50f), "Vocal Lead A", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, synthSimpleToneStereo(1000f, 3.0f, 0.50f), "Vocal Lead B", bpm = 124f)
            engine.setCrossfader(0.0f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)
            repeat(12) { engine.mixBlockZeroAlloc(out) }
            val vocalEars = engine.snapshotAudioEarsTelemetry()
            assertTrue("Dual 1 kHz vocals must trigger high vocalClashScore (measured=${vocalEars.vocalClashScore})", vocalEars.vocalClashScore > 0.50f)
            assertTrue("Master peak must be finite and > 0 (measured=${vocalEars.masterPeak})", vocalEars.masterPeak.isFinite() && vocalEars.masterPeak > 0.05f)

            // 3. Strictly 0-byte heap allocation inside mixBlockZeroAlloc (with AudioEarsAnalyzer active)
            val threadBean = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
            val tid = Thread.currentThread().id
            // Bounded JIT warmup
            repeat(200) { engine.mixBlockZeroAlloc(out) }
            val bytesBefore = threadBean.getThreadAllocatedBytes(tid)
            repeat(400) { engine.mixBlockZeroAlloc(out) }
            val bytesAfter = threadBean.getThreadAllocatedBytes(tid)
            val deltaBytes = bytesAfter - bytesBefore
            assertEquals(
                "mixBlockZeroAlloc + AudioEarsAnalyzer must allocate strictly 0 bytes on hot path (measured=$deltaBytes bytes over 400 blocks)",
                0L,
                deltaBytes
            )
        } finally {
            engine.releaseAndWipeAllMemory()
        }
    }

    @Test
    fun lr4Crossover_vocalBleedSuppressor_andMutedStemFilterReset_preserveWarmNaturalAudio() {
        val sampleRate = 48_000
        val count = 16_384
        val instL = FloatArray(count)
        val instR = FloatArray(count)
        val twoPi = (2.0 * Math.PI)
        // 160 Hz tone right at crossover frequency to expose any resonant peak
        for (i in 0 until count) {
            val s = (0.45 * kotlin.math.sin(twoPi * 160.0 * i / sampleRate)).toFloat()
            instL[i] = s
            instR[i] = s
        }

        // 1. Causal LR4 processFrame must have flat magnitude at 160 Hz (no +3.5 dB resonant peak)
        val splitter = NeuralStemSeparator.InstrumentalSplitter(sampleRate)
        val sumFrame = FloatArray(count)
        for (i in 0 until count) {
            splitter.processFrame(instL[i], instR[i])
            val sumL = splitter.lastDrmL + splitter.lastHrmL
            assertTrue("LR4 causal sample must be finite", sumL.isFinite())
            sumFrame[i] = sumL
        }
        val steadyStart = 4_096
        val steadyLen = 8_192
        fun rmsRange(arr: FloatArray, start: Int, len: Int): Double {
            var acc = 0.0
            for (i in start until start + len) acc += arr[i].toDouble() * arr[i].toDouble()
            return kotlin.math.sqrt(acc / len)
        }
        val inRms = rmsRange(instL, steadyStart, steadyLen)
        val causalRms = rmsRange(sumFrame, steadyStart, steadyLen)
        val causalDiffDb = 20.0 * kotlin.math.log10((causalRms + 1e-12) / (inRms + 1e-12))
        assertTrue(
            "LR4 causal crossover must reconstruct 160 Hz with flat magnitude within +-0.5 dB (measured=${causalDiffDb} dB)",
            kotlin.math.abs(causalDiffDb) <= 0.5
        )

        // 2. Zero-phase LR4 splitChunk must reconstruct exactly drm + hrm == inst with zero ringing/NaN
        val outDrmL = FloatArray(count)
        val outDrmR = FloatArray(count)
        val outHrmL = FloatArray(count)
        val outHrmR = FloatArray(count)
        splitter.splitChunk(instL, instR, count, outDrmL, outDrmR, outHrmL, outHrmR)
        var maxReconErr = 0f
        for (i in 0 until count) {
            assertTrue(outDrmL[i].isFinite() && outHrmL[i].isFinite())
            val err = kotlin.math.abs((outDrmL[i] + outHrmL[i]) - instL[i])
            if (err > maxReconErr) maxReconErr = err
        }
        assertTrue("Zero-phase LR4 splitChunk must conserve drm + hrm == inst (maxErr=$maxReconErr)", maxReconErr < 1e-5f)

        // 3. Band-limited 250 Hz - 4.5 kHz Wiener vocal bleed suppressor reduces 1 kHz bleed while keeping 80 Hz bass warm
        val vocL = FloatArray(count)
        val vocR = FloatArray(count)
        val bleedInstL = FloatArray(count)
        val bleedInstR = FloatArray(count)
        for (i in 0 until count) {
            val voc1k = (0.50 * kotlin.math.sin(twoPi * 1000.0 * i / sampleRate)).toFloat()
            val bass80 = (0.40 * kotlin.math.sin(twoPi * 80.0 * i / sampleRate)).toFloat()
            vocL[i] = voc1k
            vocR[i] = voc1k
            // Instrumental contains 80 Hz bass + 15% leaked 1 kHz vocal
            bleedInstL[i] = bass80 + 0.15f * voc1k
            bleedInstR[i] = bass80 + 0.15f * voc1k
        }
        fun dftAmp(arr: FloatArray, start: Int, len: Int, freqHz: Double): Double {
            var re = 0.0
            var im = 0.0
            val w = 2.0 * Math.PI * freqHz / sampleRate
            for (i in 0 until len) {
                val x = arr[start + i].toDouble()
                val a = w * i
                re += x * kotlin.math.cos(a)
                im -= x * kotlin.math.sin(a)
            }
            return 2.0 * kotlin.math.hypot(re, im) / len
        }
        val bleed1kBefore = dftAmp(bleedInstL, steadyStart, steadyLen, 1000.0)
        val bass80Before = dftAmp(bleedInstL, steadyStart, steadyLen, 80.0)

        NeuralStemSeparator.suppressVocalBleedInInstrumentalBand(vocL, vocR, bleedInstL, bleedInstR, count, sampleRate)
        for (i in 0 until count) {
            assertTrue("Bleed-suppressed sample must be finite", bleedInstL[i].isFinite() && bleedInstR[i].isFinite())
        }
        val bleed1kAfter = dftAmp(bleedInstL, steadyStart, steadyLen, 1000.0)
        val bass80After = dftAmp(bleedInstL, steadyStart, steadyLen, 80.0)
        assertTrue(
            "Wiener suppressor must cut 1 kHz vocal bleed in HRM (before=$bleed1kBefore, after=$bleed1kAfter)",
            bleed1kAfter < bleed1kBefore * 0.55
        )
        assertTrue(
            "Wiener suppressor must preserve 80 Hz bass untouched (before=$bass80Before, after=$bass80After)",
            kotlin.math.abs(bass80After - bass80Before) < 0.02
        )

        // 4. RemixCopilotManifold100T auto-resets unused HPF/LPF to 0.0f when a stem is muted without active dual-deck bass clash
        val app = RuntimeEnvironment.getApplication()
        val testDir = File(app.filesDir, "dsp_banks_test_filter_reset").apply {
            deleteRecursively()
            mkdirs()
        }
        val manifold = com.example.dsp.RemixCopilotManifold100T(testDir)
        try {
            assertTrue(manifold.ensureInitialized())
            val deckAMutedVoc = com.example.model.DeckUiState(
                deckId = MixerDeckId.DECK_A,
                trackTitle = "Instrumental Bed",
                isLoaded = true,
                isPlaying = true,
                detectedBpm = 124f,
                vocalsMuted = true,
                drumsGain = 1.0f,
                harmonicsGain = 1.0f,
                filterPosition = 0.28f // previously stuck HPF
            )
            val deckBNoDrums = com.example.model.DeckUiState(
                deckId = MixerDeckId.DECK_B,
                trackTitle = "Acapella Lead",
                isLoaded = true,
                isPlaying = true,
                detectedBpm = 124f,
                vocalsGain = 1.0f,
                drumsMuted = true,
                harmonicsGain = 0.9f
            )
            val plan = manifold.solveRemixPlan(
                deckA = deckAMutedVoc,
                deckB = deckBNoDrums,
                crossfader = 0.0f,
                changedDeck = MixerDeckId.DECK_A,
                changedSlot = SongMixerBetaEngine.StemSlot.VOCALS
            )
            assertEquals(
                "Muting VOC without dual-deck bass clash must reset Deck 1 filter cleanly to 0.0f (actual=${plan.deckATarget.filterPosition})",
                0.0f,
                plan.deckATarget.filterPosition,
                1e-4f
            )
        } finally {
            manifold.close()
            testDir.deleteRecursively()
        }
    }

    @Test
    fun remixMixCritic_scoresMixQuality_boundsWeights_persistsUnder8Kb_andResetsOnClose() {
        val app = RuntimeEnvironment.getApplication()
        val testDir = File(app.filesDir, "dsp_banks_test_critic").apply {
            deleteRecursively()
            mkdirs()
        }
        val manifold = com.example.dsp.RemixCopilotManifold100T(testDir)
        try {
            assertTrue(manifold.ensureInitialized())
            val critic = manifold.critic
            val heavyClash = com.example.model.MixerAudioEarsTelemetry(
                deckABassRms = 0.35f,
                deckBBassRms = 0.34f,
                deckAVocalRms = 0.28f,
                deckBVocalRms = 0.27f,
                masterBassRms = 0.42f,
                masterVocalRms = 0.30f,
                masterPeak = 0.99f,
                bassClashScore = 0.92f,
                vocalClashScore = 0.88f,
                mudScore = 0.78f,
                clipRiskScore = 0.95f,
                updateCounter = 5L
            )
            val cleanAfter = com.example.model.MixerAudioEarsTelemetry(
                deckABassRms = 0.28f,
                deckBBassRms = 0.04f,
                deckAVocalRms = 0.03f,
                deckBVocalRms = 0.24f,
                masterBassRms = 0.26f,
                masterVocalRms = 0.22f,
                masterPeak = 0.68f,
                beatOnsetEnergy = 0.60f,
                bassClashScore = 0.08f,
                vocalClashScore = 0.09f,
                mudScore = 0.14f,
                clipRiskScore = 0.0f,
                updateCounter = 12L
            )

            val qClean = critic.evaluateAndTrain(heavyClash, cleanAfter)
            assertTrue("Clean post-adjustment mix must score high (measured=$qClean)", qClean in 0.65f..1.0f)

            // Hammer critic with extreme clashes to verify strict weight clamping in [0.75f..1.30f]
            repeat(50) {
                val qBad = critic.evaluateAndTrain(cleanAfter, heavyClash)
                assertTrue("Quality score must remain in 0..1 (measured=$qBad)", qBad in 0f..1f)
            }
            val bounds = com.example.dsp.RemixCopilotManifold100T.MIN_CRITIC_WEIGHT..com.example.dsp.RemixCopilotManifold100T.MAX_CRITIC_WEIGHT
            assertTrue(critic.bassCarveWeight in bounds)
            assertTrue(critic.vocalDuckWeight in bounds)
            assertTrue(critic.midPocketWeight in bounds)
            assertTrue(critic.hpfDepthWeight in bounds)
            assertTrue(critic.lpfWarmthWeight in bounds)
            assertTrue(critic.crossfadeSmoothWeight in bounds)
            assertEquals(51, critic.trainingEpisodes)

            assertTrue("Critic weights JSON must persist to disk", critic.saveToDisk())
            val weightsFile = critic.weightsFile()
            assertTrue("Persisted weights file must exist", weightsFile.exists())
            assertTrue(
                "Persisted weights file must stay strictly < 8 KB (actual=${weightsFile.length()} bytes)",
                weightsFile.length() in 10L until 8_192L
            )

            val savedBassWeight = critic.bassCarveWeight
            val savedHpfWeight = critic.hpfDepthWeight

            // Close manifold -> RAM weights reset cleanly
            manifold.close()
            assertEquals(0, critic.trainingEpisodes)
            assertEquals(1.0f, critic.bassCarveWeight, 1e-5f)
            assertEquals(1.0f, critic.hpfDepthWeight, 1e-5f)

            // Re-open -> persisted weights reload seamlessly
            val reloaded = com.example.dsp.RemixCopilotManifold100T(testDir)
            try {
                assertTrue(reloaded.ensureInitialized())
                assertEquals(51, reloaded.critic.trainingEpisodes)
                assertEquals(savedBassWeight, reloaded.critic.bassCarveWeight, 1e-4f)
                assertEquals(savedHpfWeight, reloaded.critic.hpfDepthWeight, 1e-4f)
            } finally {
                reloaded.close()
            }
        } finally {
            manifold.close()
            testDir.deleteRecursively()
        }
    }

    @Test
    fun autonomousAiDj100T_triggersHotCuesAndLoops_stopsImmediatelyOnOff_andWipesRamOnExit() {
        val app = RuntimeEnvironment.getApplication()
        val vm = com.example.viewmodel.SongMixerBetaViewModel(app)
        try {
            vm.onMixerOpened()
            val engine = vm.getEngineForTest()!!
            waitUntil(timeoutMs = 5_000L) { vm.state.value.aiCopilot.isManifoldReady }

            engine.loadTestPcm(MixerDeckId.DECK_A, synthSimpleToneStereo(90f, 30.0f, 0.50f), "Peak Anthem", bpm = 126f)
            engine.loadTestPcm(MixerDeckId.DECK_B, synthSimpleToneStereo(110f, 30.0f, 0.50f), "Club Drop", bpm = 128f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)

            val out = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            repeat(12) { engine.mixBlockZeroAlloc(out) }

            // 1. Turning AI DJ ON enables Master AI Access and populates smart C1-C4 cues on both decks
            vm.setAiDjAutonomousEnabled(true)
            assertTrue("AI DJ toggle must be ON", vm.state.value.aiCopilot.aiDjAutonomousEnabled)
            assertTrue("Turning AI DJ ON must automatically enable Master AI Access", vm.state.value.aiCopilot.aiFullAccessEnabled)
            assertTrue("Deck 1 smart hot cues C1-C4 must be populated", vm.state.value.deckA.hotCuesMs.all { it != null })
            assertTrue("Deck 2 smart hot cues C1-C4 must be populated", vm.state.value.deckB.hotCuesMs.all { it != null })

            // 2. Drive through a Tension Build & Drop mashup cycle so 4B -> 2B -> Drop release & critic training all run
            vm.sendCopilotChatMessage("build up tension")
            val t0 = System.currentTimeMillis()
            vm.stepAutonomousAiDjTick(forceCriticEval = false, nowMs = t0 + 100L)
            // Advance past Lead Groove (32s) into Creative Mashup (Tension Build & Drop)
            vm.stepAutonomousAiDjTick(forceCriticEval = false, nowMs = t0 + 33_000L)
            repeat(4) { engine.mixBlockZeroAlloc(out) }
            vm.stepAutonomousAiDjTick(forceCriticEval = true, nowMs = t0 + 33_500L) // enters TENSION_BUILD_DROP (4B loop)
            val after4B = vm.state.value
            assertTrue("Tension Build must engage timed 4B loop", after4B.deckA.activeLoopBeats == 4 || after4B.deckB.activeLoopBeats == 4)

            repeat(4) { engine.mixBlockZeroAlloc(out) }
            vm.stepAutonomousAiDjTick(forceCriticEval = true, nowMs = t0 + 35_500L) // tightens to 2B roll
            val after2B = vm.state.value
            assertTrue("Tension Build must tighten to timed 2B roll", after2B.deckA.activeLoopBeats == 2 || after2B.deckB.activeLoopBeats == 2)

            repeat(4) { engine.mixBlockZeroAlloc(out) }
            vm.stepAutonomousAiDjTick(forceCriticEval = true, nowMs = t0 + 37_500L) // 3.8s+ elapsed -> releases loop + resets HPF to 0.0f
            val afterDrop = vm.state.value
            assertEquals("Drop must release Deck 1 loop cleanly", null, afterDrop.deckA.activeLoopBeats)
            assertEquals("Drop must release Deck 2 loop cleanly", null, afterDrop.deckB.activeLoopBeats)
            assertEquals("Drop must reset Deck 1 filter to 0.0f", 0.0f, afterDrop.deckA.filterPosition, 1e-4f)
            assertEquals("Drop must reset Deck 2 filter to 0.0f", 0.0f, afterDrop.deckB.filterPosition, 1e-4f)
            assertTrue(
                "On-device RemixMixCritic must train and increment episodes (actual=${afterDrop.aiCopilot.trainingEpisodes})",
                afterDrop.aiCopilot.trainingEpisodes > 0
            )

            // 3. Turning AI DJ OFF immediately stops touching controls
            vm.setAiDjAutonomousEnabled(false)
            assertFalse(vm.state.value.aiCopilot.aiDjAutonomousEnabled)
            val snapAfterOff = vm.state.value
            vm.stepAutonomousAiDjTick(forceCriticEval = true, nowMs = t0 + 30_000L)
            val snapAfterTick = vm.state.value
            assertEquals(snapAfterOff.crossfader, snapAfterTick.crossfader, 1e-5f)
            assertEquals(snapAfterOff.deckA.eqLowGain, snapAfterTick.deckA.eqLowGain, 1e-5f)
            assertEquals(snapAfterOff.deckB.eqLowGain, snapAfterTick.deckB.eqLowGain, 1e-5f)
            assertEquals(snapAfterOff.deckA.filterPosition, snapAfterTick.deckA.filterPosition, 1e-5f)
            assertEquals(snapAfterOff.deckB.activeLoopBeats, snapAfterTick.deckB.activeLoopBeats)

            // 4. Turning Master AI Access OFF also immediately turns AI DJ OFF
            vm.setAiDjAutonomousEnabled(true)
            assertTrue(vm.state.value.aiCopilot.aiDjAutonomousEnabled)
            vm.setAiFullAccessEnabled(false)
            assertFalse("Turning Master AI Access OFF must immediately turn AI DJ OFF", vm.state.value.aiCopilot.aiDjAutonomousEnabled)

            // 5. Full RAM wipe on exit resets AI DJ, manifold, ears, critic RAM state, and thinking line
            vm.exitAndEraseAllRam()
            assertFalse(vm.state.value.aiCopilot.aiDjAutonomousEnabled)
            assertFalse(vm.state.value.aiCopilot.aiFullAccessEnabled)
            assertEquals(null, vm.getRemixCopilotManifoldForTest())
            assertEquals(0L, vm.state.value.aiCopilot.earsTelemetry.updateCounter)
            assertEquals(0, vm.state.value.aiCopilot.trainingEpisodes)
            assertEquals("", vm.state.value.aiCopilot.aiThinkingLine)
        } finally {
            vm.exitAndEraseAllRam()
        }
    }

    @Test
    fun aiDjTimedLoopBudget_autoReleases4BLoopAfterMaxDuration_andEnforces12SecCooldown() {
        val app = RuntimeEnvironment.getApplication()
        val vm = com.example.viewmodel.SongMixerBetaViewModel(app)
        try {
            vm.onMixerOpened()
            val engine = vm.getEngineForTest()!!
            waitUntil(timeoutMs = 5_000L) { vm.state.value.aiCopilot.isManifoldReady }

            engine.loadTestPcm(MixerDeckId.DECK_A, synthSimpleToneStereo(120f, 30.0f, 0.45f), "Track A", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, synthSimpleToneStereo(220f, 30.0f, 0.45f), "Track B", bpm = 124f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)

            vm.setAiDjAutonomousEnabled(true)
            val t0 = System.currentTimeMillis()
            // Move past LEAD_GROOVE (32s) into CREATIVE_MASHUP so LEAD_GROOVE doesn't strip loops early
            vm.stepAutonomousAiDjTick(nowMs = t0 + 100L)
            assertEquals(com.example.model.AiDjPhase.LEAD_GROOVE, vm.state.value.aiCopilot.aiDjPhase)
            vm.stepAutonomousAiDjTick(nowMs = t0 + 33_000L)
            assertEquals(com.example.model.AiDjPhase.CREATIVE_MASHUP, vm.state.value.aiCopilot.aiDjPhase)

            // 1. Engage 4B loop at tLoop -> must stay active within budget, then auto-release after 8s max duration
            val tLoop = t0 + 33_500L
            assertTrue("Initial 4B loop must engage cleanly", vm.engageTimedAiLoop(MixerDeckId.DECK_A, 4, nowMs = tLoop))
            assertEquals(4, engine.snapshotState().deckA.activeLoopBeats)

            vm.stepAutonomousAiDjTick(nowMs = tLoop + 4_000L)
            assertEquals("4B loop may remain active mid-phrase (4s < 8s)", 4, vm.state.value.deckA.activeLoopBeats)

            vm.stepAutonomousAiDjTick(nowMs = tLoop + com.example.viewmodel.SongMixerBetaViewModel.AI_DJ_MAX_PHRASE_LOOP_MS + 100L)
            assertEquals(
                "4B loop MUST auto-release after max duration so the song is never trapped",
                null,
                vm.state.value.deckA.activeLoopBeats
            )

            // 2. Enforce 12-second per-deck cooldown immediately after loop release
            val tReleased = tLoop + com.example.viewmodel.SongMixerBetaViewModel.AI_DJ_MAX_PHRASE_LOOP_MS + 100L
            assertFalse(
                "AI DJ must NOT re-lock a loop during the 12-second cooldown",
                vm.engageTimedAiLoop(MixerDeckId.DECK_A, 4, nowMs = tReleased + 5_000L)
            )
            assertEquals(null, engine.snapshotState().deckA.activeLoopBeats)

            // 3. After 12-second cooldown expires, loop can engage again (and 2B roll expires in <= 3s)
            val tAfterCooldown = tReleased + com.example.viewmodel.SongMixerBetaViewModel.AI_DJ_LOOP_COOLDOWN_MS + 200L
            assertTrue(
                "Deck A loop must be allowed again after 12s cooldown expires",
                vm.engageTimedAiLoop(MixerDeckId.DECK_A, 2, nowMs = tAfterCooldown)
            )
            assertEquals(2, engine.snapshotState().deckA.activeLoopBeats)
            // Watchdog enforces 2B/1B max roll duration (3s)
            vm.stepAutonomousAiDjTick(nowMs = tAfterCooldown + com.example.viewmodel.SongMixerBetaViewModel.AI_DJ_MAX_ROLL_LOOP_MS + 100L)
            assertEquals("2B buildup roll MUST auto-release after max 3s budget", null, vm.state.value.deckA.activeLoopBeats)
        } finally {
            vm.exitAndEraseAllRam()
        }
    }

    @Test
    fun aiDjFourPhaseStateMachine_progressesLeadGrooveToMashupToHandoffAndSwapsDecksWithNonRepeatingStyles() {
        val app = RuntimeEnvironment.getApplication()
        val vm = com.example.viewmodel.SongMixerBetaViewModel(app)
        try {
            vm.onMixerOpened()
            val engine = vm.getEngineForTest()!!
            waitUntil(timeoutMs = 5_000L) { vm.state.value.aiCopilot.isManifoldReady }

            engine.loadTestPcm(MixerDeckId.DECK_A, synthSimpleToneStereo(110f, 60.0f, 0.40f), "Groove One", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, synthSimpleToneStereo(165f, 60.0f, 0.40f), "Groove Two", bpm = 124f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)
            engine.setCrossfader(0.0f)

            vm.setAiDjAutonomousEnabled(true)
            var clockMs = System.currentTimeMillis()

            // Phase 1: LEAD_GROOVE (Deck 1 lead, 0 loops, crossfader glides firmly to Deck 1 <= -0.75f)
            repeat(6) {
                clockMs += 500L
                vm.stepAutonomousAiDjTick(nowMs = clockMs)
            }
            val leadSnap = vm.state.value
            assertEquals(com.example.model.AiDjPhase.LEAD_GROOVE, leadSnap.aiCopilot.aiDjPhase)
            assertEquals("LEAD_GROOVE must have 0 loops on Deck 1", null, leadSnap.deckA.activeLoopBeats)
            assertEquals("LEAD_GROOVE must have 0 loops on Deck 2", null, leadSnap.deckB.activeLoopBeats)
            assertTrue(
                "LEAD_GROOVE must place crossfader firmly on Deck 1 (actual=${leadSnap.crossfader})",
                leadSnap.crossfader <= -0.75f
            )

            // Phase 2: CREATIVE_MASHUP (after 30-45s Lead Groove -> glides toward center ~0.0f & picks Style #1)
            clockMs += 30_000L
            vm.stepAutonomousAiDjTick(nowMs = clockMs) // transitions LEAD_GROOVE -> CREATIVE_MASHUP
            assertEquals(com.example.model.AiDjPhase.CREATIVE_MASHUP, vm.state.value.aiCopilot.aiDjPhase)
            repeat(8) {
                clockMs += 500L
                vm.stepAutonomousAiDjTick(nowMs = clockMs)
            }
            val mashupSnap1 = vm.state.value
            val style1 = mashupSnap1.aiCopilot.aiDjStyle
            assertTrue(
                "CREATIVE_MASHUP must move crossfader toward center blend (actual=${mashupSnap1.crossfader})",
                kotlin.math.abs(mashupSnap1.crossfader) <= 0.35f
            )

            // Phase 3: HANDOFF_TRANSITION (glides crossfader all the way to Deck 2 >= +0.75f, clears Deck 2 filters/loops)
            clockMs += 13_000L
            vm.stepAutonomousAiDjTick(nowMs = clockMs) // transitions CREATIVE_MASHUP -> HANDOFF_TRANSITION
            assertEquals(com.example.model.AiDjPhase.HANDOFF_TRANSITION, vm.state.value.aiCopilot.aiDjPhase)
            repeat(8) {
                clockMs += 900L
                vm.stepAutonomousAiDjTick(nowMs = clockMs)
            }
            val handoffSnap = vm.state.value
            assertTrue(
                "HANDOFF_TRANSITION must glide crossfader across to Deck 2 (actual=${handoffSnap.crossfader})",
                handoffSnap.crossfader >= 0.65f
            )
            assertEquals("New lead Deck 2 must have 0 loops during handoff", null, handoffSnap.deckB.activeLoopBeats)
            assertEquals("New lead Deck 2 must have neutral 0.0f filter", 0.0f, handoffSnap.deckB.filterPosition, 1e-4f)

            // Phase 4: COMPLETE_AND_SWAP -> promotes Deck 2 to new LEAD_GROOVE, pauses finished Deck 1
            clockMs += 3_000L
            vm.stepAutonomousAiDjTick(nowMs = clockMs) // enters COMPLETE_AND_SWAP
            clockMs += 500L
            vm.stepAutonomousAiDjTick(nowMs = clockMs) // executes swap -> new LEAD_GROOVE on Deck 2
            val swappedSnap = vm.state.value
            assertEquals(com.example.model.AiDjPhase.LEAD_GROOVE, swappedSnap.aiCopilot.aiDjPhase)
            assertFalse("Outgoing finished Deck 1 must be paused cleanly after handoff", swappedSnap.deckA.isPlaying)
            assertTrue("Promoted Deck 2 must stay playing as new lead", swappedSnap.deckB.isPlaying)
            assertTrue(
                "Crossfader must sit firmly on promoted Deck 2 lead (actual=${swappedSnap.crossfader})",
                swappedSnap.crossfader >= 0.80f
            )

            // Cycle 2 CREATIVE_MASHUP: must choose a DIFFERENT creative style (never repeating twice in a row)
            clockMs += 36_000L
            vm.stepAutonomousAiDjTick(nowMs = clockMs) // enters Cycle 2 CREATIVE_MASHUP
            clockMs += 500L
            vm.stepAutonomousAiDjTick(nowMs = clockMs) // applies Cycle 2 style
            val style2 = vm.state.value.aiCopilot.aiDjStyle
            assertTrue(
                "Consecutive CREATIVE_MASHUP cycles must NOT repeat the same style (cycle1=$style1, cycle2=$style2)",
                style2 != style1
            )
        } finally {
            vm.exitAndEraseAllRam()
        }
    }

    @Test
    fun chatChangeTheVibe_rotatesToDifferentStyleEveryTime_releasesStuckLoops_andNeverRepeatsPopVocalMashup() {
        val app = RuntimeEnvironment.getApplication()
        val vm = com.example.viewmodel.SongMixerBetaViewModel(app)
        try {
            vm.onMixerOpened()
            val engine = vm.getEngineForTest()!!
            waitUntil(timeoutMs = 5_000L) { vm.state.value.aiCopilot.isManifoldReady }

            engine.loadTestPcm(MixerDeckId.DECK_A, synthSimpleToneStereo(140f, 30.0f, 0.45f), "Pop Anthem", bpm = 122f)
            engine.loadTestPcm(MixerDeckId.DECK_B, synthSimpleToneStereo(210f, 30.0f, 0.45f), "Club Groove", bpm = 122f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)

            vm.setAiDjAutonomousEnabled(true)
            // Lock a 4B loop on Deck 1 to verify chat vibe switching releases stuck loops immediately
            engine.setAutoLoopBeats(MixerDeckId.DECK_A, 4)
            assertEquals(4, engine.snapshotState().deckA.activeLoopBeats)

            val initialStyle = vm.state.value.aiCopilot.aiDjStyle
            assertEquals(com.example.model.AiDjStyle.VOCAL_MASHUP, initialStyle)

            // 1. "change the vibe" -> MUST rotate away from VOCAL_MASHUP, release loop, and NOT say Pop Vocal Mashup
            vm.sendCopilotChatMessage("change the vibe")
            val after1 = vm.state.value
            val style1 = after1.aiCopilot.aiDjStyle
            val reply1 = after1.aiCopilot.chatHistory.last()
            assertTrue("First 'change the vibe' must switch away from $initialStyle (actual=$style1)", style1 != initialStyle)
            assertEquals("Switching vibe must release any stuck Deck 1 loop immediately", null, after1.deckA.activeLoopBeats)
            assertFalse("Reply must not repeat 'Pop Vocal Mashup' (reply=${reply1.text})", reply1.text.contains("Pop Vocal Mashup", ignoreCase = true))
            assertTrue("Reply must confirm the exact new vibe '${style1.label}' (reply=${reply1.text})", reply1.text.contains(style1.label, ignoreCase = true))
            assertTrue("Vibe change must auto-apply when AI DJ is ON", reply1.autoApplied)

            // 2. Repeated vibe-change prompts rotate through distinct styles cleanly
            vm.sendCopilotChatMessage("try something else")
            val style2 = vm.state.value.aiCopilot.aiDjStyle
            assertTrue("'try something else' must rotate to a new style (prev=$style1, next=$style2)", style2 != style1)

            vm.sendCopilotChatMessage("switch style")
            val style3 = vm.state.value.aiCopilot.aiDjStyle
            assertTrue("'switch style' must rotate to a new style (prev=$style2, next=$style3)", style3 != style2)

            // 3. Direct vibe prompts ("more energy" -> CLUB_DROP, then "chill" -> DEEP_FILTER_GROOVE)
            vm.sendCopilotChatMessage("more energy")
            assertEquals(com.example.model.AiDjStyle.CLUB_DROP, vm.state.value.aiCopilot.aiDjStyle)

            vm.sendCopilotChatMessage("chill")
            assertEquals(com.example.model.AiDjStyle.DEEP_FILTER_GROOVE, vm.state.value.aiCopilot.aiDjStyle)
        } finally {
            vm.exitAndEraseAllRam()
        }
    }

    @Test
    fun engineReuseAfterRelease_automixStartFade_andAtomicCriticSave_workCleanly() {
        val tempDir = java.nio.file.Files.createTempDirectory("mixer_reopen_critic_test").toFile()
        val engine = SongMixerBetaEngine(File(tempDir, "cache"))
        try {
            val toneA = synthSimpleToneStereo(220f, 3.0f, 0.50f)
            val toneB = synthSimpleToneStereo(330f, 3.0f, 0.50f)

            // 1. releaseAndWipeAllMemory() marks released; prepareForSession() and loadTestPcm() cleanly re-arm
            engine.loadTestPcm(MixerDeckId.DECK_A, toneA, "Initial Track", bpm = 124f)
            engine.releaseAndWipeAllMemory()
            assertTrue("releaseAndWipeAllMemory() must mark engine released", engine.isReleasedForTest())

            engine.prepareForSession()
            assertFalse("prepareForSession() must clear isReleased", engine.isReleasedForTest())

            // Releasing again and directly loading via loadTestPcm() must also reset isReleased and render audio
            engine.releaseAndWipeAllMemory()
            assertTrue(engine.isReleasedForTest())
            engine.loadTestPcm(MixerDeckId.DECK_A, toneA, "Reopened Deck A", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, toneB, "Reopened Deck B", bpm = 124f)
            assertFalse("loadTestPcm() must clear isReleased for reuse", engine.isReleasedForTest())
            assertTrue(engine.snapshotState().deckA.isLoaded)
            assertTrue(engine.snapshotState().deckB.isLoaded)

            // 2. Starting Automix into an idle incoming deck arms the start micro-fade before playback
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, false)
            engine.setCrossfader(-1.0f)
            assertTrue(engine.triggerMixNow(startAudioLoop = false))
            assertTrue("Automix must start incoming Deck B", engine.snapshotState().deckB.isPlaying)
            assertTrue(
                "Automix must arm playStartFadeRemaining on idle incoming deck to prevent entry clicks",
                engine.getPlayStartFadeRemainingForTest(MixerDeckId.DECK_B) > 0
            )

            val out = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            engine.mixBlockZeroAlloc(out, SongMixerBetaEngine.BLOCK_FRAMES)
            assertEquals(
                "Start micro-fade must drain cleanly within one render block",
                0,
                engine.getPlayStartFadeRemainingForTest(MixerDeckId.DECK_B)
            )
            var peak = 0
            repeat(4) {
                engine.mixBlockZeroAlloc(out, SongMixerBetaEngine.BLOCK_FRAMES)
                for (s in out) {
                    val a = kotlin.math.abs(s.toInt())
                    if (a > peak) peak = a
                }
            }
            assertTrue("Reopened engine must render audible signal (peak=$peak)", peak > 500)

            // 3. RemixMixCritic.saveToDisk() persists atomically (no leftover .tmp) and reloads accurately
            val weightsFile = File(tempDir, "critic/remix_critic_weights.json")
            val criticA = com.example.dsp.RemixCopilotManifold100T.RemixMixCritic(weightsFile)
            val beforeTelemetry = com.example.model.MixerAudioEarsTelemetry(
                masterHeadroomDb = 1.2f,
                bassClashScore = 0.82f,
                vocalClashScore = 0.76f,
                mudScore = 0.65f
            )
            val afterTelemetry = com.example.model.MixerAudioEarsTelemetry(
                masterHeadroomDb = 3.6f,
                bassClashScore = 0.18f,
                vocalClashScore = 0.22f,
                mudScore = 0.15f
            )
            criticA.evaluateAndTrain(beforeTelemetry, afterTelemetry)
            assertTrue("Atomic saveToDisk() must succeed", criticA.saveToDisk())
            assertTrue("Weights file must exist after saveToDisk()", weightsFile.exists())
            assertFalse(
                "Temporary atomic staging file must not remain on disk",
                File(weightsFile.parentFile, "${weightsFile.name}.tmp").exists()
            )

            val criticB = com.example.dsp.RemixCopilotManifold100T.RemixMixCritic(weightsFile)
            criticB.loadFromDisk()
            assertEquals(criticA.trainingEpisodes, criticB.trainingEpisodes)
            assertEquals(criticA.bassCarveWeight, criticB.bassCarveWeight, 1e-4f)
            assertEquals(criticA.vocalDuckWeight, criticB.vocalDuckWeight, 1e-4f)
            assertEquals(criticA.midPocketWeight, criticB.midPocketWeight, 1e-4f)
            assertEquals(criticA.hpfDepthWeight, criticB.hpfDepthWeight, 1e-4f)
            assertEquals(criticA.lpfWarmthWeight, criticB.lpfWarmthWeight, 1e-4f)
            assertEquals(criticA.crossfadeSmoothWeight, criticB.crossfadeSmoothWeight, 1e-4f)
            assertEquals(criticA.lastQualityScore, criticB.lastQualityScore, 1e-4f)
        } finally {
            engine.releaseAndWipeAllMemory()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun neuralStemUpgrade_softWienerMask_lowCutPreservesChestWarmth_andDualTierSelection() {
        // 1. Dual-tier ONNX selection: >= 600 MB free & non-lowMem picks MDX_NET_HQ; low-RAM picks SPLEETER_LITE
        assertEquals(
            NeuralStemSeparator.StemModelTier.MDX_NET_HQ,
            NeuralStemSeparator.selectRecommendedModelTier(750L * 1024L * 1024L, isLowMem = false)
        )
        assertEquals(
            NeuralStemSeparator.StemModelTier.SPLEETER_LITE,
            NeuralStemSeparator.selectRecommendedModelTier(480L * 1024L * 1024L, isLowMem = false)
        )
        assertEquals(
            NeuralStemSeparator.StemModelTier.SPLEETER_LITE,
            NeuralStemSeparator.selectRecommendedModelTier(950L * 1024L * 1024L, isLowMem = true)
        )

        // 2. Smooth Power-1.8 Soft Wiener Mask zeros silent vocal bins (< 5% mix), keeps active low-level floor >= 0.015f, smooth 0.5 mid, strong vocal, NaN-safe
        assertEquals(0f, NeuralStemSeparator.computeSoftWienerMask(0f, 0f), 1e-6f)
        assertEquals(0f, NeuralStemSeparator.computeSoftWienerMask(Float.NaN, Float.POSITIVE_INFINITY), 1e-6f)
        assertEquals(0f, NeuralStemSeparator.computeSoftWienerMask(0.01f, 10.0f), 1e-6f)
        assertEquals(
            NeuralStemSeparator.MIN_SOFT_MASK_FLOOR,
            NeuralStemSeparator.computeSoftWienerMask(0.60f, 10.0f),
            1e-4f
        )
        assertEquals(0.5f, NeuralStemSeparator.computeSoftWienerMask(5.0f, 10.0f), 1e-4f)
        assertTrue(NeuralStemSeparator.computeSoftWienerMask(9.2f, 10.0f) > 0.985f)

        // 3. Multi-frame temporal-frequency Wiener residual mask suppresses isolated 1-frame transient spikes
        val transientMask = NeuralStemSeparator.computeTemporalFrequencyWienerResidualMask(
            prevM = 0.08f,
            curM = 0.85f,
            nextM = 0.08f,
            leftBinM = 0.12f,
            rightBinM = 0.10f
        )
        assertTrue("Isolated transient spike must be suppressed cleanly (mask=$transientMask)", transientMask < 0.25f)

        val sustainedFormantMask = NeuralStemSeparator.computeTemporalFrequencyWienerResidualMask(
            prevM = 0.88f,
            curM = 0.90f,
            nextM = 0.87f,
            leftBinM = 0.84f,
            rightBinM = 0.82f
        )
        assertTrue("Sustained vocal formant must stay open cleanly (mask=$sustainedFormantMask)", sustainedFormantMask > 0.85f)

        // 4. Low-cut starts cleanly below ~65 Hz (bin 6 @ 48k/4096 = 70.3 Hz), HF taper widens to ~16.9 kHz,
        //    gentle 0.35f vocal-band blend avoids hollow/phasey audio, and Power-2.5 HPSS separates HRM vs DRM
        assertEquals(6, NeuralStemSeparator.VOCAL_LOW_CUT_BINS)
        assertTrue(NeuralStemSeparator.SPLEETER_HF_TAPER_BINS >= 400)
        // At m = 0.70, wiener = 0.49/(0.49+0.09) = 0.8448 -> 0.35f blend gives ~0.7507 (gentler than 0.62f -> 0.790)
        assertEquals(0.7507f, NeuralStemSeparator.refineVocalBandWienerMask(0.70f), 0.005f)

        // Power-2.5 HPSS: steady harmonic (hMed=1.0, pVal=0.5, pBias=0.86) stays in HRM (dm < 0.12)
        val hrmDomMask = NeuralStemSeparator.computeDrumHpssPower25Mask(pVal = 0.5f, pBias = 0.86f, hMed = 1.0f)
        assertTrue("Steady harmonic instrument must stay cleanly in HRM (dm=$hrmDomMask)", hrmDomMask < 0.12f)
        // Percussive drum hit (pVal=1.0, pBias=1.08, hMed=0.3) stays punchy in DRM (dm > 0.95)
        val drmDomMask = NeuralStemSeparator.computeDrumHpssPower25Mask(pVal = 1.0f, pBias = 1.08f, hMed = 0.3f)
        assertTrue("Percussive drum transient must stay punchy in DRM (dm=$drmDomMask)", drmDomMask > 0.95f)
    }

    @Test
    fun aiDjAntiWalkieTalkieCaps_oneVocalRule_andCriticSelfCalibration() {
        val tempDir = java.nio.file.Files.createTempDirectory("ai_dj_anti_walkie_test").toFile()
        val manifold = com.example.dsp.RemixCopilotManifold100T(tempDir)
        try {
            manifold.ensureInitialized()
            val deckA = com.example.model.DeckUiState(
                deckId = MixerDeckId.DECK_A,
                isLoaded = true,
                trackTitle = "Dance Anthem",
                detectedBpm = 126f
            )
            val deckB = com.example.model.DeckUiState(
                deckId = MixerDeckId.DECK_B,
                isLoaded = true,
                trackTitle = "Vocal Club Mix",
                detectedBpm = 126f
            )
            val hotEars = com.example.model.MixerAudioEarsTelemetry(
                masterHeadroomDb = 2.0f,
                bassClashScore = 0.92f,
                vocalClashScore = 0.88f,
                mudScore = 0.78f
            )

            // 1. Live solver respects LOW >= 0.70f and routine HPF <= 0.14f even under heavy clash
            val solved = manifold.solveRemixPlan(deckA, deckB, crossfader = 0.0f, ears = hotEars)
            assertTrue("Deck A LOW must stay >= 0.70f (actual=${solved.deckATarget.eqLowGain})", solved.deckATarget.eqLowGain >= 0.70f)
            assertTrue("Deck B LOW must stay >= 0.70f (actual=${solved.deckBTarget.eqLowGain})", solved.deckBTarget.eqLowGain >= 0.70f)
            assertTrue("Deck A HPF must stay <= 0.14f (actual=${solved.deckATarget.filterPosition})", solved.deckATarget.filterPosition <= 0.14f)
            assertTrue("Deck B HPF must stay <= 0.14f (actual=${solved.deckBTarget.filterPosition})", solved.deckBTarget.filterPosition <= 0.14f)

            // 2. Style presets follow 1-Vocal Rule (never vocals on both decks) & routine HPF/LOW guard
            for (style in com.example.model.AiDjStyle.entries) {
                val stylePlan = manifold.buildStylePresetPlan(style, deckA, deckB, MixerDeckId.DECK_A, 0.0f)
                val vocAActive = !stylePlan.deckATarget.vocalsMuted && stylePlan.deckATarget.vocalsGain >= 0.35f
                val vocBActive = !stylePlan.deckBTarget.vocalsMuted && stylePlan.deckBTarget.vocalsGain >= 0.35f
                assertFalse("1-Vocal Rule violated on style=$style", vocAActive && vocBActive)
                assertTrue("Style $style Deck A LOW >= 0.70", stylePlan.deckATarget.eqLowGain >= 0.70f)
                assertTrue("Style $style Deck B LOW >= 0.70", stylePlan.deckBTarget.eqLowGain >= 0.70f)
                if (style != com.example.model.AiDjStyle.TENSION_BUILD_DROP) {
                    assertTrue("Routine style $style HPF <= 0.14", stylePlan.deckATarget.filterPosition <= 0.14f)
                    assertTrue("Routine style $style HPF <= 0.14", stylePlan.deckBTarget.filterPosition <= 0.14f)
                } else {
                    assertTrue("Riser style HPF <= 0.34", stylePlan.deckATarget.filterPosition <= 0.34f)
                }
            }

            // 3. Sanitize helper rejects NaN, clamps LOW >= 0.70f, distinguishes routine vs riser HPF
            val badRoutine = manifold.sanitizeRoutineRemixSettings(
                com.example.model.RemixDeckSettings(eqLowGain = 0.12f, filterPosition = 0.85f),
                allowRiserHpf = false
            )
            assertEquals(0.70f, badRoutine.eqLowGain, 1e-4f)
            assertEquals(0.14f, badRoutine.filterPosition, 1e-4f)

            val safeRiser = manifold.sanitizeRoutineRemixSettings(
                com.example.model.RemixDeckSettings(eqLowGain = 0.25f, filterPosition = 0.85f),
                allowRiserHpf = true
            )
            assertEquals(0.70f, safeRiser.eqLowGain, 1e-4f)
            assertEquals(0.34f, safeRiser.filterPosition, 1e-4f)

            // 4. Critic penalizes bass thinness collapse & calibrates/resets weights cleanly
            val beforeFull = com.example.model.MixerAudioEarsTelemetry(
                masterBassRms = 0.18f,
                masterVocalRms = 0.12f,
                bassClashScore = 0.12f
            )
            val afterCollapsed = com.example.model.MixerAudioEarsTelemetry(
                masterBassRms = 0.02f,
                masterVocalRms = 0.12f,
                bassClashScore = 0.08f
            )
            val preHpf = manifold.critic.hpfDepthWeight
            manifold.critic.evaluateAndTrain(beforeFull, afterCollapsed)
            assertTrue("Bass thinness collapse must reduce hpfDepthWeight", manifold.critic.hpfDepthWeight < preHpf)

            val calScore = manifold.critic.calibrateWeightsFromEars(afterCollapsed)
            assertTrue(calScore in 0f..1f)
            assertTrue(manifold.critic.trainingEpisodes >= 2)
            assertTrue(manifold.critic.resetWeightsAndSave())
            assertEquals(0, manifold.critic.trainingEpisodes)
            assertEquals(1.0f, manifold.critic.hpfDepthWeight, 1e-4f)
        } finally {
            manifold.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun byokCloudAiBrain_persistsMaskedConfig_blocksSsrfAndClampsAdversarialJson_withLocalFallbackAndRamWipe() {
        val app = RuntimeEnvironment.getApplication()
        val dataDir = File(app.filesDir, "studio_eq_data")
        val repo = com.example.data.StudioStorageRepository(dataDir)
        repo.clearByokCloudAiConfig()

        // 1. Key masking + atomic save/load + private/HTTP endpoint rejection
        assertEquals("AIza••••9xyz", com.example.data.StudioStorageRepository.maskApiKey("AIzaTestSecretKey9xyz"))
        val savedCfg = repo.saveByokCloudAiConfig(
            com.example.data.StudioStorageRepository.ByokCloudAiConfig(
                provider = com.example.data.StudioStorageRepository.ByokCloudAiProvider.OPENAI_COMPATIBLE,
                apiKey = "sk-test-secret-1234",
                modelName = "gpt-4o-mini",
                customEndpointUrl = "https://192.168.1.50/v1/chat/completions" // SSRF private IPv4 must be stripped
            )
        )
        assertEquals("", savedCfg.customEndpointUrl)
        assertEquals("sk-t••••1234", savedCfg.maskedKey)
        val reloaded = repo.loadByokCloudAiConfig()
        assertEquals("sk-test-secret-1234", reloaded.apiKey)
        assertEquals("", reloaded.customEndpointUrl)

        // 1b. Single-source invariant: app_settings.json must NOT duplicate customAiApiKey; saveSettings() never resurrects cleared keys
        val settingsFile = File(dataDir, "app_settings.json")
        repo.saveSettings(com.example.data.StudioStorageRepository.PersistedSettings(bypass = false))
        assertTrue(settingsFile.exists())
        val settingsJsonAfterSave = settingsFile.readText()
        assertFalse(
            "app_settings.json must NOT duplicate customAiApiKey from byok_cloud_ai.json",
            settingsJsonAfterSave.contains("sk-test-secret-1234") || settingsJsonAfterSave.contains("customAiApiKey")
        )
        assertEquals("sk-test-secret-1234", repo.loadByokCloudAiConfig().apiKey)

        // Even if legacy app_settings.json had customAiApiKey, clearByokCloudAiConfig() wipes both and saveSettings() never resurrects it
        val legacyObj = org.json.JSONObject(settingsJsonAfterSave).apply {
            put("customAiApiKey", "legacy-stale-key-999")
            put("customAiModel", "gemini-2.5-flash")
        }
        settingsFile.writeText(legacyObj.toString())
        assertTrue(repo.clearByokCloudAiConfig())
        assertFalse("clearByokCloudAiConfig() must strip legacy customAiApiKey from app_settings.json", settingsFile.readText().contains("legacy-stale-key-999"))
        assertFalse("clearByokCloudAiConfig() must remove customAiApiKey field", settingsFile.readText().contains("customAiApiKey"))
        repo.saveSettings(com.example.data.StudioStorageRepository.PersistedSettings(bypass = true))
        val afterClearAndSave = repo.loadByokCloudAiConfig()
        assertFalse("saveSettings() after clear must never resurrect a cleared BYOK key", afterClearAndSave.hasApiKey)
        assertEquals("", afterClearAndSave.apiKey)

        // 2. Adversarial LLM JSON output must be safety-clamped & obey 1-Vocal Rule
        val tempManifoldDir = java.nio.file.Files.createTempDirectory("cloud_clamp_test").toFile()
        val manifold = com.example.dsp.RemixCopilotManifold100T(tempManifoldDir)
        val vm = com.example.viewmodel.SongMixerBetaViewModel(app)
        try {
            manifold.ensureInitialized()
            val deckA = com.example.model.DeckUiState(deckId = MixerDeckId.DECK_A, isLoaded = true, trackTitle = "Song 1", detectedBpm = 124f)
            val deckB = com.example.model.DeckUiState(deckId = MixerDeckId.DECK_B, isLoaded = true, trackTitle = "Song 2", detectedBpm = 124f)
            val adversarialJson = """
                {
                  "replyText": "Heavy cut blend",
                  "archetypeLabel": "Adversarial",
                  "crossfaderTarget": 0.0,
                  "releaseLoops": true,
                  "deckATarget": {"vocalsGain": 1.0, "vocalsMuted": false, "eqLowGain": 0.05, "filterPosition": 0.92},
                  "deckBTarget": {"vocalsGain": 0.95, "vocalsMuted": false, "eqLowGain": 0.15, "filterPosition": 0.75}
                }
            """.trimIndent()
            val clamped = manifold.parseAndClampCloudAiRemixJson(
                rawJson = adversarialJson,
                deckA = deckA,
                deckB = deckB,
                crossfader = 0.0f,
                leadDeck = MixerDeckId.DECK_A,
                allowRiserHpf = false
            )!!
            assertEquals(0.70f, clamped.plan.deckATarget.eqLowGain, 1e-4f)
            assertEquals(0.70f, clamped.plan.deckBTarget.eqLowGain, 1e-4f)
            assertEquals(0.14f, clamped.plan.deckATarget.filterPosition, 1e-4f)
            assertEquals(0.14f, clamped.plan.deckBTarget.filterPosition, 1e-4f)
            assertTrue("1-Vocal Rule must mute secondary Deck B vocals", clamped.plan.deckBTarget.vocalsMuted)
            assertEquals(0.0f, clamped.plan.deckBTarget.vocalsGain, 1e-4f)

            // 3. ViewModel BYOK Gemini header dispatch, HTTP 500 fallback, and full RAM wipe on exit
            repo.clearByokCloudAiConfig()
            vm.onMixerOpened()
            val engine = vm.getEngineForTest()!!
            waitUntil(timeoutMs = 5_000L) { vm.state.value.aiCopilot.isManifoldReady }
            engine.loadTestPcm(MixerDeckId.DECK_A, synthSimpleToneStereo(110f, 8.0f, 0.45f), "Track A", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, synthSimpleToneStereo(220f, 8.0f, 0.45f), "Track B", bpm = 124f)
            vm.setAiFullAccessEnabled(true)

            // Blocked endpoint check in ViewModel
            vm.saveByokCloudAiConfig(
                providerId = "openai_compat",
                apiKey = "sk-test-9999",
                modelName = "gpt-4o-mini",
                endpointUrl = "http://localhost:8080/v1/chat/completions"
            )
            assertTrue(
                "Blocked HTTP/localhost endpoint must surface validation error",
                vm.state.value.aiCopilot.cloudReplyError?.contains("Blocked", ignoreCase = true) == true
            )

            // Valid Gemini BYOK config
            vm.saveByokCloudAiConfig(
                providerId = "gemini",
                apiKey = "AIzaTestGeminiKey1234",
                modelName = "gemini-2.5-flash"
            )
            assertTrue(vm.state.value.aiCopilot.hasByokKey)
            assertEquals("AIza••••1234", vm.state.value.aiCopilot.byokMaskedKey)

            var capturedHeaderKey: String? = null
            var capturedUrl = ""
            var returnError500 = false
            val mockClient = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    capturedHeaderKey = req.header("x-goog-api-key")
                    capturedUrl = req.url.toString()
                    val code = if (returnError500) 500 else 200
                    val bodyStr = if (returnError500) {
                        """{"error":{"message":"server error"}}"""
                    } else {
                        val innerJson = """{"replyText":"Smooth bass swap ready","archetypeLabel":"Cloud Warm Blend","crossfaderTarget":0.15,"releaseLoops":true,"deckATarget":{"vocalsGain":1.0,"vocalsMuted":false,"eqLowGain":0.20,"filterPosition":0.60},"deckBTarget":{"vocalsGain":0.9,"vocalsMuted":false,"eqLowGain":0.78,"filterPosition":0.0}}"""
                        org.json.JSONObject().put(
                            "candidates",
                            org.json.JSONArray().put(
                                org.json.JSONObject().put(
                                    "content",
                                    org.json.JSONObject().put(
                                        "parts",
                                        org.json.JSONArray().put(
                                            org.json.JSONObject().put("text", innerJson)
                                        )
                                    )
                                )
                            )
                        ).toString()
                    }
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (returnError500) "Server Error" else "OK")
                        .body(
                            with(okhttp3.ResponseBody.Companion) {
                                bodyStr.toResponseBody("application/json; charset=utf-8".toMediaType())
                            }
                        )
                        .build()
                }
                .build()

            vm.testCloudAiClientOverride = mockClient
            vm.testCloudAiBypassNetworkCheck = true

            // Case A: Gemini HTTP 200 succeeds, passes key ONLY in header, clamps output cleanly
            vm.sendCopilotChatMessage("smooth bass swap blend")
            waitUntil(timeoutMs = 5_000L) {
                !vm.state.value.aiCopilot.isCloudReplyLoading &&
                    vm.state.value.aiCopilot.chatHistory.any { !it.isFromUser && it.text.contains("Cloud (Gemini):") }
            }
            assertEquals("AIzaTestGeminiKey1234", capturedHeaderKey)
            assertFalse("API key must NEVER appear in URL query string", capturedUrl.contains("AIzaTestGeminiKey1234"))
            assertTrue("Deck A LOW must stay clamped >= 0.70f", vm.state.value.deckA.eqLowGain >= 0.70f)
            assertTrue("Deck A HPF must stay clamped <= 0.14f", vm.state.value.deckA.filterPosition <= 0.14f)
            assertTrue("1-Vocal Rule must mute Deck B vocals", vm.state.value.deckB.vocalsMuted)

            // Case B: HTTP 500 falls back cleanly to Local 100T engine
            val prevCount = vm.state.value.aiCopilot.chatHistory.size
            returnError500 = true
            vm.sendCopilotChatMessage("more energy")
            waitUntil(timeoutMs = 5_000L) {
                !vm.state.value.aiCopilot.isCloudReplyLoading &&
                    vm.state.value.aiCopilot.chatHistory.size >= prevCount + 2
            }
            assertTrue(
                "HTTP error must surface fallback note while returning local 100T reply",
                vm.state.value.aiCopilot.cloudReplyError?.contains("Local 100T", ignoreCase = true) == true
            )

            // Case C: Full RAM wipe clears BYOK state in memory on exit (and clearByokCloudAiConfig wipes disk)
            vm.exitAndEraseAllRam()
            assertFalse(vm.state.value.aiCopilot.hasByokKey)
            assertEquals("", vm.state.value.aiCopilot.byokMaskedKey)
        } finally {
            vm.testCloudAiClientOverride = null
            vm.testCloudAiBypassNetworkCheck = false
            vm.exitAndEraseAllRam()
            repo.clearByokCloudAiConfig()
            manifold.close()
            tempManifoldDir.deleteRecursively()
        }
    }

    @Test
    fun byokCloudAi_autoTestsAllAvailableModels_picksBestWorkingModel_andParsesThinkingPartsWithoutLocalFallback() {
        val app = RuntimeEnvironment.getApplication()
        val repo = com.example.data.StudioStorageRepository(File(app.filesDir, "studio_eq_data"))
        val vm = SongMixerBetaViewModel(app)
        try {
            repo.clearByokCloudAiConfig()
            vm.onMixerOpened()
            val engine = vm.getEngineForTest()!!
            waitUntil(timeoutMs = 5_000L) { vm.state.value.aiCopilot.isManifoldReady }
            engine.loadTestPcm(MixerDeckId.DECK_A, synthSimpleToneStereo(110f, 8.0f, 0.45f), "Track A", bpm = 124f)
            engine.loadTestPcm(MixerDeckId.DECK_B, synthSimpleToneStereo(220f, 8.0f, 0.45f), "Track B", bpm = 124f)
            vm.setAiFullAccessEnabled(true)

            val attemptedModels = java.util.Collections.synchronizedList(ArrayList<String>())
            var failFlashLiteWith429 = false
            val mockClient = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val url = req.url.toString()
                    val (code, bodyStr) = when {
                        // 1. Live /models discovery returns a realistic mix including embedding/audio models to filter out
                        url.contains("/v1beta/models?") && req.method == "GET" -> {
                            val listJson = """
                                {
                                  "models": [
                                    {"name": "models/text-embedding-004", "supportedGenerationMethods": ["embedContent"]},
                                    {"name": "models/gemini-2.5-flash-native-audio", "supportedGenerationMethods": ["generateContent"]},
                                    {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
                                    {"name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"]},
                                    {"name": "models/gemini-2.5-flash-lite", "supportedGenerationMethods": ["generateContent"]},
                                    {"name": "models/gemini-2.0-flash", "supportedGenerationMethods": ["generateContent"]}
                                  ]
                                }
                            """.trimIndent()
                            200 to listJson
                        }
                        // 2. Simulate gemini-2.5-flash hitting 429 quota and gemini-2.5-pro returning 404
                        url.contains("/models/gemini-2.5-flash:") -> {
                            attemptedModels.add("gemini-2.5-flash")
                            429 to """{"error":{"code":429,"message":"quota exceeded"}}"""
                        }
                        url.contains("/models/gemini-2.5-pro:") -> {
                            attemptedModels.add("gemini-2.5-pro")
                            404 to """{"error":{"code":404,"message":"not found"}}"""
                        }
                        // 3. gemini-2.5-flash-lite works during save-time probe, then fails with 429 on chat to test mid-session cascade!
                        url.contains("/models/gemini-2.5-flash-lite:") -> {
                            attemptedModels.add("gemini-2.5-flash-lite")
                            if (failFlashLiteWith429) {
                                429 to """{"error":{"code":429,"message":"quota exceeded"}}"""
                            } else {
                                val okJson = org.json.JSONObject().put(
                                    "candidates",
                                    org.json.JSONArray().put(
                                        org.json.JSONObject().put(
                                            "content",
                                            org.json.JSONObject().put(
                                                "parts",
                                                org.json.JSONArray().put(
                                                    org.json.JSONObject().put("text", """{"ok":true}""")
                                                )
                                            )
                                        )
                                    )
                                ).toString()
                                200 to okJson
                            }
                        }
                        // 4. gemini-2.0-flash returns a Gemini-2.5-style thinking response: parts[0] has thought=true, parts[1] has fenced JSON!
                        url.contains("/models/gemini-2.0-flash:") -> {
                            attemptedModels.add("gemini-2.0-flash")
                            val fencedReply = "```json\n{\"replyText\":\"Auto-cascaded cloud blend ready\",\"archetypeLabel\":\"Cloud Cascade\",\"crossfader\":0.10,\"releaseLoops\":false,\"deckA\":{\"vocalsGain\":1.0,\"vocalsMuted\":false,\"eqLowGain\":0.85,\"filterPosition\":0.0},\"deckB\":{\"vocalsGain\":0.0,\"vocalsMuted\":true,\"eqLowGain\":0.80,\"filterPosition\":0.0}}\n```"
                            val multiPart = org.json.JSONObject().put(
                                "candidates",
                                org.json.JSONArray().put(
                                    org.json.JSONObject().put(
                                        "content",
                                        org.json.JSONObject().put(
                                            "parts",
                                            org.json.JSONArray()
                                                .put(org.json.JSONObject().put("thought", true).put("text", "Thinking about DJ blend..."))
                                                .put(org.json.JSONObject().put("text", fencedReply))
                                        )
                                    )
                                )
                            ).toString()
                            200 to multiPart
                        }
                        else -> 404 to """{"error":{"message":"unknown model"}}"""
                    }
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (code == 200) "OK" else "Error")
                        .body(
                            with(okhttp3.ResponseBody.Companion) {
                                bodyStr.toResponseBody("application/json; charset=utf-8".toMediaType())
                            }
                        )
                        .build()
                }
                .build()

            vm.testCloudAiClientOverride = mockClient
            vm.testCloudAiBypassNetworkCheck = true

            // Step A: Saving API key automatically discovers available models, tests in best-first order,
            // skips non-chat models, skips 429/404 models, and locks onto gemini-2.5-flash-lite!
            vm.saveByokCloudAiConfig(
                providerId = "gemini",
                apiKey = "AIzaAutoProbeKey9999",
                modelName = "gemini-2.5-flash"
            )
            waitUntil(timeoutMs = 5_000L) {
                !vm.state.value.aiCopilot.isProbingCloudModels &&
                    vm.state.value.aiCopilot.byokModelName == "gemini-2.5-flash-lite"
            }
            assertEquals("gemini-2.5-flash-lite", vm.state.value.aiCopilot.byokModelName)
            assertEquals("gemini-2.5-flash-lite", repo.loadByokCloudAiConfig().effectiveModelName)
            assertTrue(
                "Probe status should confirm verified best model",
                vm.state.value.aiCopilot.cloudModelStatus?.contains("gemini-2.5-flash-lite") == true
            )
            assertFalse("Non-chat embedding/audio models must never be probed", attemptedModels.any { it.contains("embedding") || it.contains("audio") })

            // Step B: If the verified model hits 429 mid-session, chat cascades automatically to gemini-2.0-flash,
            // extracts non-thought JSON cleanly, replies via Cloud AI (NO local fallback!), and persists gemini-2.0-flash!
            failFlashLiteWith429 = true
            vm.sendCopilotChatMessage("smooth vocal mashup transition")
            waitUntil(timeoutMs = 5_000L) {
                !vm.state.value.aiCopilot.isCloudReplyLoading &&
                    vm.state.value.aiCopilot.chatHistory.any { !it.isFromUser && it.text.contains("Cloud (Gemini):") }
            }
            assertTrue(
                "Cloud reply must succeed via cascaded model instead of falling back to local",
                vm.state.value.aiCopilot.chatHistory.any { !it.isFromUser && it.text.contains("Auto-cascaded cloud blend ready") }
            )
            assertNull("Successful cascaded Cloud reply must clear cloudReplyError", vm.state.value.aiCopilot.cloudReplyError)
            assertEquals("gemini-2.0-flash", vm.state.value.aiCopilot.byokModelName)
            assertEquals("gemini-2.0-flash", repo.loadByokCloudAiConfig().effectiveModelName)
        } finally {
            vm.testCloudAiClientOverride = null
            vm.testCloudAiBypassNetworkCheck = false
            vm.exitAndEraseAllRam()
            repo.clearByokCloudAiConfig()
        }
    }

    @Test
    fun mdxNetComplexStft_dualGeometryDetection_andMixedRadix7680Roundtrip() = runBlocking {
        // 1. Verify verified public Kim_Vocal_2 HuggingFace ONNX URLs
        assertEquals(
            "https://huggingface.co/seanghay/uvr_models/resolve/main/Kim_Vocal_2.onnx",
            NeuralStemSeparator.MDX_PRIMARY_MODEL_URL
        )
        assertEquals(
            "https://huggingface.co/Politrees/UVR_resources/resolve/main/models/MDXNet/Kim_Vocal_2.onnx",
            NeuralStemSeparator.MDX_MIRROR_MODEL_URL
        )

        // 2. Verify dual tensor geometry detection: [1, 4, 3072, 256] -> MDX_COMPLEX_STFT vs [2, 1, 512, 1024] -> SPLEETER_MAGNITUDE
        val mdxGeom = NeuralStemSeparator.detectModelGeometryFromShape(longArrayOf(1L, 4L, 3072L, 256L))
        assertEquals(NeuralStemSeparator.Companion.ModelMode.MDX_COMPLEX_STFT, mdxGeom.mode)
        assertEquals(7680, mdxGeom.nFft)
        assertEquals(1024, mdxGeom.hopSize)
        assertEquals(3072, mdxGeom.dimF)
        assertEquals(256, mdxGeom.dimT)

        val spleeterGeom = NeuralStemSeparator.detectModelGeometryFromShape(longArrayOf(2L, 1L, 512L, 1024L))
        assertEquals(NeuralStemSeparator.Companion.ModelMode.SPLEETER_MAGNITUDE, spleeterGeom.mode)
        assertEquals(4096, spleeterGeom.nFft)
        assertEquals(1024, spleeterGeom.hopSize)
        assertEquals(1024, spleeterGeom.dimF)
        assertEquals(512, spleeterGeom.dimT)

        // 3. MixedRadix7680Fft 2-for-1 stereo forward -> [1, 4, 3072, 256] complex pack -> inverse Hann OLA round-trip
        val app = RuntimeEnvironment.getApplication()
        val sep = NeuralStemSeparator(app)
        val scratch = NeuralStemSeparator.ChunkScratchBuffers(
            dimF = NeuralStemSeparator.MDX_DIM_F,
            dimT = NeuralStemSeparator.MDX_DIM_T,
            workerCount = 4,
            isMdxComplex = true
        )
        assertTrue(scratch.isMdxComplex)
        org.junit.Assert.assertArrayEquals(longArrayOf(1L, 4L, 3072L, 256L), scratch.inputShape)
        assertEquals(4 * 3072 * 256, scratch.tensorElementCount)
        assertEquals(8 * NeuralStemSeparator.MDX_HOP_SIZE, scratch.marginSamples)
        assertTrue(
            "MDX marginSamples (${scratch.marginSamples}) must exceed nFft - hop (${NeuralStemSeparator.MDX_N_FFT - NeuralStemSeparator.MDX_HOP_SIZE})",
            scratch.marginSamples > (NeuralStemSeparator.MDX_N_FFT - NeuralStemSeparator.MDX_HOP_SIZE)
        )
        assertEquals(1.009f, NeuralStemSeparator.MDX_KIM_VOCAL_COMPENSATE, 1e-6f)

        val sr = 48_000.0
        for (i in 0 until scratch.readSamples) {
            // 440 Hz on Left, 880 Hz + 15 kHz air on Right (all within dimF=3072 -> 19.2 kHz!)
            scratch.mixPcmL[i] = (kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / sr) * 0.60 * 32767.0)
                .toInt().coerceIn(-32768, 32767).toShort()
            scratch.mixPcmR[i] = ((0.45 * kotlin.math.sin(2.0 * kotlin.math.PI * 880.0 * i / sr) +
                0.20 * kotlin.math.sin(2.0 * kotlin.math.PI * 15_000.0 * i / sr)) * 32767.0)
                .toInt().coerceIn(-32768, 32767).toShort()
        }

        sep.parallelForwardStft(scratch)
        scratch.copyOutputDirectInPlaceFrom(scratch.inputDirectBuffer)
        val validStart = scratch.marginSamples
        val validEnd = validStart + scratch.stepSamples
        sep.parallelInverseStft(scratch, validStart, validEnd)

        var maxErrL = 0f
        var maxErrR = 0f
        val invShort = 1.0f / 32768.0f
        for (idx in 0 until scratch.stepSamples) {
            val expectedL = scratch.mixPcmL[validStart + idx] * invShort * NeuralStemSeparator.MDX_KIM_VOCAL_COMPENSATE
            val expectedR = scratch.mixPcmR[validStart + idx] * invShort * NeuralStemSeparator.MDX_KIM_VOCAL_COMPENSATE
            maxErrL = kotlin.math.max(maxErrL, kotlin.math.abs(scratch.vocL[idx] - expectedL))
            maxErrR = kotlin.math.max(maxErrR, kotlin.math.abs(scratch.vocR[idx] - expectedR))
        }
        assertTrue("MDX-Net 7680-pt stereo L reconstruction maxErr=$maxErrL must be < 5e-3f", maxErrL < 5e-3f)
        assertTrue("MDX-Net 7680-pt stereo R reconstruction maxErr=$maxErrR must be < 5e-3f", maxErrR < 5e-3f)
        assertTrue(
            "MDX ChunkScratchBuffers heap must stay <= 12 MB (actual=${scratch.estimateHeapBytes()})",
            scratch.estimateHeapBytes() <= 12L * 1024L * 1024L
        )

        // 3a. Non-multiple-of-16 dimT (140 -> 35 frames/worker -> 16+16+3 partial tile blocks) stays exact
        val partialScratch = NeuralStemSeparator.ChunkScratchBuffers(
            dimF = NeuralStemSeparator.MDX_DIM_F,
            dimT = 140,
            workerCount = 4,
            isMdxComplex = true
        )
        for (i in 0 until partialScratch.readSamples) {
            partialScratch.mixPcmL[i] = (kotlin.math.sin(2.0 * kotlin.math.PI * 520.0 * i / sr) * 0.55 * 32767.0)
                .toInt().coerceIn(-32768, 32767).toShort()
            partialScratch.mixPcmR[i] = (kotlin.math.sin(2.0 * kotlin.math.PI * 1040.0 * i / sr) * 0.45 * 32767.0)
                .toInt().coerceIn(-32768, 32767).toShort()
        }
        sep.parallelForwardStft(partialScratch)
        partialScratch.copyOutputDirectInPlaceFrom(partialScratch.inputDirectBuffer)
        val pStart = partialScratch.marginSamples
        sep.parallelInverseStft(partialScratch, pStart, pStart + partialScratch.stepSamples)
        var partialMaxErr = 0f
        for (idx in 0 until partialScratch.stepSamples) {
            val expectedL = partialScratch.mixPcmL[pStart + idx] * invShort * NeuralStemSeparator.MDX_KIM_VOCAL_COMPENSATE
            val expectedR = partialScratch.mixPcmR[pStart + idx] * invShort * NeuralStemSeparator.MDX_KIM_VOCAL_COMPENSATE
            partialMaxErr = kotlin.math.max(partialMaxErr, kotlin.math.abs(partialScratch.vocL[idx] - expectedL))
            partialMaxErr = kotlin.math.max(partialMaxErr, kotlin.math.abs(partialScratch.vocR[idx] - expectedR))
        }
        assertTrue("MDX partial 16-frame tile roundtrip maxErr=$partialMaxErr must be < 5e-3f", partialMaxErr < 5e-3f)

        // 3b. Fast (default Spleeter) vs HQ (MDX-Net) preference & auto-upgrade detection
        assertFalse("preferHqMdxModel must default to false (Fast Spleeter mode)", sep.preferHqMdxModel)
        assertEquals(900L, NeuralStemSeparator.NNAPI_SLOW_CHUNK_THRESHOLD_MS)

        val modelDir = sep.getModelDirectory().apply { mkdirs() }
        val spleeterFile = sep.getModelFile()
        val mdxFile = sep.getMdxModelFile()
        try {
            spleeterFile.writeBytes(ByteArray(11 * 1024 * 1024) { 0x08 })
            mdxFile.delete()
            assertEquals(NeuralStemSeparator.StemModelTier.SPLEETER_LITE, sep.getRecommendedModelTier())
            assertTrue("Fast mode must accept cached Spleeter", sep.isRecommendedModelDownloaded())

            sep.preferHqMdxModel = true
            if (sep.getRecommendedModelTier() == NeuralStemSeparator.StemModelTier.MDX_NET_HQ) {
                assertTrue(sep.isModelDownloaded())
                assertFalse("HQ mode must detect missing MDX-Net even when Spleeter is cached", sep.isRecommendedModelDownloaded())
                mdxFile.writeBytes(ByteArray(11 * 1024 * 1024) { 0x08 })
                assertTrue(sep.isRecommendedModelDownloaded())
            }
        } finally {
            sep.preferHqMdxModel = false
            spleeterFile.delete()
            mdxFile.delete()
        }

        // 3c. ViewModel Fast / HQ toggle wires through to state & NeuralStemSeparator
        val vm = com.example.viewmodel.SongMixerBetaViewModel(app)
        try {
            vm.onMixerOpened()
            assertFalse(vm.state.value.preferHqMdxModel)
            vm.setPreferHqMdxModel(true)
            assertTrue(vm.state.value.preferHqMdxModel)
            vm.setPreferHqMdxModel(false)
            assertFalse(vm.state.value.preferHqMdxModel)
        } finally {
            vm.exitAndEraseAllRam()
        }

        // 4. End-to-end separatePcmFileToStems in MDX_COMPLEX_STFT mode preserves exact 3-stem conservation
        val cacheSubDir = File(app.cacheDir, "song_mixer_beta_mdx_test").apply { mkdirs() }
        val totalFrames = 48_000 * 3 // 3 seconds
        val srcFile = File(cacheSubDir, "mdx_roundtrip.pcm")
        try {
            val pcmBytes = ByteArray(totalFrames * 4)
            for (f in 0 until totalFrames) {
                val t = f.toDouble() / sr
                val l = ((0.35 * kotlin.math.sin(2.0 * kotlin.math.PI * 60.0 * t) +
                    0.25 * kotlin.math.sin(2.0 * kotlin.math.PI * 1000.0 * t)) * 32767.0).toInt().coerceIn(-32768, 32767)
                val r = ((0.35 * kotlin.math.sin(2.0 * kotlin.math.PI * 60.0 * t) +
                    0.25 * kotlin.math.sin(2.0 * kotlin.math.PI * 1000.0 * t)) * 32767.0).toInt().coerceIn(-32768, 32767)
                val off = f * 4
                pcmBytes[off] = (l and 0xFF).toByte()
                pcmBytes[off + 1] = ((l shr 8) and 0xFF).toByte()
                pcmBytes[off + 2] = (r and 0xFF).toByte()
                pcmBytes[off + 3] = ((r shr 8) and 0xFF).toByte()
            }
            srcFile.writeBytes(pcmBytes)

            sep.testSkipModelValidation = true
            sep.testModelGeometry = mdxGeom
            val tmpOut = FloatArray(scratch.tensorElementCount)
            val mockMdxOut = ByteBuffer.allocateDirect(scratch.tensorElementCount * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            sep.testChunkRunner = NeuralStemSeparator.ChunkModelRunner { _, _, inputBuf, dimF, dimT, onOutput ->
                val count = 4 * dimF * dimT
                val dup = inputBuf.duplicate().apply { clear() }
                dup.get(tmpOut, 0, count)
                // Zero out < 200 Hz (~bin 32 at 6.25 Hz/bin) in predicted complex vocals so 60 Hz stays in DRM/HRM
                val cutoffBin = (200.0 * NeuralStemSeparator.MDX_N_FFT / sr).toInt()
                for (c in 0 until 4) {
                    val cOff = c * dimF * dimT
                    for (k in 0 until cutoffBin) {
                        val kOff = cOff + k * dimT
                        for (t in 0 until dimT) {
                            tmpOut[kOff + t] = 0f
                        }
                    }
                }
                mockMdxOut.clear()
                mockMdxOut.put(tmpOut, 0, count)
                mockMdxOut.rewind()
                onOutput(mockMdxOut)
            }

            val res = sep.separatePcmFileToStems(
                deck = MixerDeckId.DECK_A,
                sourcePcmFile = srcFile,
                totalFrames = totalFrames,
                outputCacheDir = cacheSubDir,
                onProgress = {}
            )
            assertTrue("MDX complex separation must succeed", res.isSuccess)
            val stems = res.getOrThrow()
            assertEquals(totalFrames, stems.totalFrames)
            assertTrue(stems.usedNeuralOnnx)

            // Verify bit-faithful 3-stem sum (voc + drm + hrm == mix)
            val vocBytes = stems.vocalsFile.readBytes()
            val drmBytes = stems.drumsFile.readBytes()
            val hrmBytes = stems.harmonicsFile.readBytes()
            assertEquals(totalFrames * 4, vocBytes.size)
            assertEquals(totalFrames * 4, drmBytes.size)
            assertEquals(totalFrames * 4, hrmBytes.size)
            var drmEnergySum = 0L
            for (f in 0 until totalFrames step 97) {
                val off = f * 4
                val mixL = ((pcmBytes[off + 1].toInt() shl 8) or (pcmBytes[off].toInt() and 0xFF)).toShort().toInt()
                val vL = ((vocBytes[off + 1].toInt() shl 8) or (vocBytes[off].toInt() and 0xFF)).toShort().toInt()
                val dL = ((drmBytes[off + 1].toInt() shl 8) or (drmBytes[off].toInt() and 0xFF)).toShort().toInt()
                val hL = ((hrmBytes[off + 1].toInt() shl 8) or (hrmBytes[off].toInt() and 0xFF)).toShort().toInt()
                drmEnergySum += kotlin.math.abs(dL)
                assertEquals("MDX 3-stem sum must equal original mix at frame=$f", mixL, vL + dL + hL)
            }
            assertTrue("MDX InstrumentalSplitter must route 60 Hz sub-bass into DRM", drmEnergySum > 0L)
        } finally {
            sep.closeNativeHandles()
            cacheSubDir.deleteRecursively()
        }
    }

    @Test
    fun singleStemSeparation_eliminatesLoFiArtifacts_preservesWarmLowEndAndVocalAir_andZeroAlloc() {
        val sr = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
        // 1. Zero-phase LR4 InstrumentalSplitter: sustained 90 Hz bass stays warm in HRM (>25% RMS)
        //    with exact drm + hrm == inst conservation and zero 160 Hz phase-comb cancellation.
        val frames = sr // 1 second
        val mixL = ShortArray(frames)
        val mixR = ShortArray(frames)
        val vocL = FloatArray(frames)
        val vocR = FloatArray(frames)
        for (i in 0 until frames) {
            val t = i.toDouble() / sr
            val bass = 0.45 * sin(2.0 * PI * 90.0 * t)
            val chord = 0.25 * sin(2.0 * PI * 330.0 * t)
            val s = ((bass + chord) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            mixL[i] = s
            mixR[i] = s
        }
        val splitter = NeuralStemSeparator.InstrumentalSplitter(sr)
        val scratchBuf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val tileTmpL = FloatArray(4096)
        val tileTmpR = FloatArray(4096)
        splitter.splitFromMixAndVocZeroPhaseInPlace(
            mixPcmL = mixL,
            mixPcmR = mixR,
            mixOffset = 0,
            vocInDrmOutL = vocL,
            vocInDrmOutR = vocR,
            frameCount = frames,
            scratchFloatBuf = scratchBuf,
            tileTmpL = tileTmpL,
            tileTmpR = tileTmpR
        )
        var instSq = 0.0
        var hrmSq = 0.0
        val invShort = 1.0f / 32768.0f
        for (i in 4000 until frames - 4000) {
            val instL = mixL[i] * invShort
            val drmL = vocL[i]
            val hrmL = instL - drmL
            assertTrue("Split samples must be finite", drmL.isFinite() && hrmL.isFinite())
            instSq += (instL * instL).toDouble()
            hrmSq += (hrmL * hrmL).toDouble()
        }
        val instRms = sqrt(instSq / (frames - 8000)).toFloat()
        val hrmRms = sqrt(hrmSq / (frames - 8000)).toFloat()
        assertTrue(
            "Zero-phase InstrumentalSplitter must retain warm low-end body in soloed HRM (hrmRms=$hrmRms, instRms=$instRms)",
            hrmRms > instRms * 0.40f
        )

        // 2. Real-time STFT VOC solo preserves full-bandwidth 9 kHz vocal air (previously brickwalled at 6.5 kHz)
        //    and mixBlockZeroAlloc remains strictly 0-byte heap allocated.
        val engine = SongMixerBetaEngine()
        try {
            val durFrames = sr * 2
            val airVocalPcm = ShortArray(durFrames * 2)
            for (i in 0 until durFrames) {
                val t = i.toDouble() / sr
                val v = 0.35 * sin(2.0 * PI * 1400.0 * t) + 0.30 * sin(2.0 * PI * 9000.0 * t)
                val s = (v * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
                airVocalPcm[i * 2] = s
                airVocalPcm[i * 2 + 1] = s
            }
            engine.loadTestPcm(MixerDeckId.DECK_A, airVocalPcm, "Hi-Fi Air Vocal")
            engine.setCrossfader(-1.0f)
            engine.setDeckControlMode(MixerDeckId.DECK_A, DeckControlMode.STEMS)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.DRUMS, 0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.HARMONICS, 0f)
            engine.setStemGain(MixerDeckId.DECK_A, SongMixerBetaEngine.StemSlot.VOCALS, 1f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)

            val out = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            repeat(12) { engine.mixBlockZeroAlloc(out) }
            // Measure 9 kHz Goertzel magnitude in output block to verify vocal air > 6.5 kHz is preserved
            val n = SongMixerBetaEngine.BLOCK_FRAMES
            var cosSum = 0.0
            var sinSum = 0.0
            val w = 2.0 * PI * 9000.0 / sr
            for (i in 0 until n) {
                val x = out[i * 2] / 32768.0
                cosSum += x * kotlin.math.cos(w * i)
                sinSum += x * sin(w * i)
            }
            val airAmp = (2.0 * sqrt(cosSum * cosSum + sinSum * sinSum) / n).toFloat()
            assertTrue("Soloed VOC stem must retain crisp 9 kHz vocal air (airAmp=$airAmp)", airAmp > 0.08f)

            val threadMx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
            if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
                if (!threadMx.isThreadAllocatedMemoryEnabled) threadMx.isThreadAllocatedMemoryEnabled = true
                repeat(200) { engine.mixBlockZeroAlloc(out) }
                var minAlloc = Long.MAX_VALUE
                for (p in 0 until 4) {
                    val before = threadMx.currentThreadAllocatedBytes
                    repeat(100) { engine.mixBlockZeroAlloc(out) }
                    val delta = (threadMx.currentThreadAllocatedBytes - before).coerceAtLeast(0L)
                    if (delta < minAlloc) minAlloc = delta
                    if (minAlloc == 0L) break
                }
                assertEquals("Upgraded STFT single-stem hot path allocated $minAlloc bytes (must be 0)", 0L, minAlloc)
            }
        } finally {
            engine.release()
        }
    }

    @Test
    fun proDjFeatures_beatFxSlipModeCamelotKeyAndMasterBus_workAndStayZeroAlloc() {
        val sr = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
        val engine = SongMixerBetaEngine()
        try {
            // Synthesize a clean A-minor stereo triad (220 Hz, 261.63 Hz, 329.63 Hz) with stereo width
            val durFrames = sr * 4
            val pcmA = ShortArray(durFrames * 2)
            for (i in 0 until durFrames) {
                val t = i.toDouble() / sr
                val base = 0.25 * sin(2.0 * PI * 220.0 * t) + 0.22 * sin(2.0 * PI * 261.63 * t) + 0.20 * sin(2.0 * PI * 329.63 * t)
                val side = 0.14 * sin(2.0 * PI * 660.0 * t)
                pcmA[i * 2] = ((base + side) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
                pcmA[i * 2 + 1] = ((base - side) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            }
            engine.loadTestPcm(MixerDeckId.DECK_A, pcmA, "A-Minor Chord")
            engine.loadTestPcm(MixerDeckId.DECK_B, pcmA, "A-Minor Match")

            // 1. Auto Camelot Key detection + Harmonic Key Match
            val keyA = engine.snapshotState().deckA.detectedCamelotKey
            assertTrue("Camelot key must match 1A..12B format, got '$keyA'", Regex("^([1-9]|1[0-2])[AB]$").matches(keyA))
            assertTrue("Identical tracks must report harmonicKeyMatch=true", engine.snapshotState().harmonicKeyMatch)
            assertTrue(SongMixerBetaEngine.areCamelotKeysCompatible("8A", "8B"))
            assertTrue(SongMixerBetaEngine.areCamelotKeysCompatible("12A", "1A"))
            assertFalse(SongMixerBetaEngine.areCamelotKeysCompatible("8A", "3B"))

            // 2. CDJ Slip Mode: playhead advances onto ghost timeline when loop is turned OFF
            engine.setCrossfader(-1.0f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setDeckSlipMode(MixerDeckId.DECK_A, true)
            engine.seekToMs(MixerDeckId.DECK_A, 500L)
            engine.toggleAutoLoop(MixerDeckId.DECK_A, 1) // 1-beat loop
            val out = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            repeat(120) { engine.mixBlockZeroAlloc(out) } // ~1.28 s elapsed (> 1 beat even at 65 BPM)
            val loopedFrame = engine.deckA.playheadFrame
            engine.toggleAutoLoop(MixerDeckId.DECK_A, 1) // Release loop -> snap to slipGhostFrame
            val snappedFrame = engine.deckA.playheadFrame
            assertTrue(
                "Slip Mode must jump ahead to ghost timeline on loop release (snapped=$snappedFrame, looped=$loopedFrame)",
                snappedFrame > loopedFrame + 4_000
            )

            // 3. Master Stereo Width & Club Maximizer
            engine.setDeckSlipMode(MixerDeckId.DECK_A, false)
            engine.setDeckBeatFx(MixerDeckId.DECK_A, com.example.model.DeckBeatFxType.OFF, 0f, com.example.model.BeatFxDivision.HALF)
            engine.setMasterStereoWidth(1.0f)
            engine.setMasterClubBoost(0.0f)
            repeat(8) { engine.mixBlockZeroAlloc(out) }
            var sideNormal = 0.0
            for (i in 0 until SongMixerBetaEngine.BLOCK_FRAMES) {
                val d = (out[i * 2] - out[i * 2 + 1]) / 65536.0
                sideNormal += d * d
            }
            engine.setMasterStereoWidth(1.45f)
            repeat(8) { engine.mixBlockZeroAlloc(out) }
            var sideWide = 0.0
            for (i in 0 until SongMixerBetaEngine.BLOCK_FRAMES) {
                val d = (out[i * 2] - out[i * 2 + 1]) / 65536.0
                sideWide += d * d
            }
            assertTrue("Master Stereo Width 1.45x must increase side energy ($sideWide > $sideNormal)", sideWide > sideNormal * 1.4)

            engine.setMasterClubBoost(0.85f)
            repeat(6) { engine.mixBlockZeroAlloc(out) }
            assertTrue("Club Maximizer output must remain finite and safe", out.all { it in Short.MIN_VALUE..Short.MAX_VALUE })

            // 4. All 4 Beat FX modes produce valid audio and strictly 0-byte hot-path allocations
            val allFx = listOf(
                com.example.model.DeckBeatFxType.DUB_ECHO,
                com.example.model.DeckBeatFxType.BEAT_REPEAT,
                com.example.model.DeckBeatFxType.HALL_REVERB,
                com.example.model.DeckBeatFxType.JET_FLANGER
            )
            val threadMx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
            if (threadMx != null && threadMx.isThreadAllocatedMemorySupported && !threadMx.isThreadAllocatedMemoryEnabled) {
                threadMx.isThreadAllocatedMemoryEnabled = true
            }
            for (fx in allFx) {
                engine.setDeckBeatFx(MixerDeckId.DECK_A, fx, 0.65f, com.example.model.BeatFxDivision.HALF)
                repeat(40) { engine.mixBlockZeroAlloc(out) }
                var energy = 0.0
                for (s in out) energy += (s.toDouble() / 32768.0) * (s.toDouble() / 32768.0)
                assertTrue("Beat FX $fx must emit audible finite signal (energy=$energy)", energy > 0.001)
            }
            if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
                engine.setDeckBeatFx(MixerDeckId.DECK_A, com.example.model.DeckBeatFxType.HALL_REVERB, 0.70f, com.example.model.BeatFxDivision.HALF)
                repeat(150) { engine.mixBlockZeroAlloc(out) }
                var minAlloc = Long.MAX_VALUE
                for (p in 0 until 4) {
                    val before = threadMx.currentThreadAllocatedBytes
                    repeat(100) { engine.mixBlockZeroAlloc(out) }
                    val delta = (threadMx.currentThreadAllocatedBytes - before).coerceAtLeast(0L)
                    if (delta < minAlloc) minAlloc = delta
                    if (minAlloc == 0L) break
                }
                assertEquals(
                    "Pro DJ Beat FX + Slip Mode + Master Width/Maximizer hot path allocated $minAlloc bytes (must be 0)",
                    0L,
                    minAlloc
                )
            }
        } finally {
            engine.release()
        }
    }

    @Test
    fun cloudAiActive_autoGrantsFullMixerAccess_routesQuickActionsAndAutonomousDj_andControlsNewProFeatures() {
        val app = RuntimeEnvironment.getApplication()
        val repo = com.example.data.StudioStorageRepository(File(app.filesDir, "studio_eq_data"))
        val vm = SongMixerBetaViewModel(app)
        try {
            repo.clearByokCloudAiConfig()
            vm.onMixerOpened()
            val engine = vm.getEngineForTest()!!
            val sr = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
            val pcm = ShortArray(sr * 6 * 2) { idx -> (sin(idx * 0.04) * 14_000.0).toInt().toShort() }
            engine.loadTestPcm(MixerDeckId.DECK_A, pcm, "Cloud Deck A")
            engine.loadTestPcm(MixerDeckId.DECK_B, pcm, "Cloud Deck B")
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)
            engine.setPlayingForTest(MixerDeckId.DECK_B, true)

            // 1. Parser test: Cloud AI JSON supports & safely clamps all new Pro DJ fields
            val tempManifoldDir = java.nio.file.Files.createTempDirectory("cloud_full_access_test").toFile()
            val manifold = com.example.dsp.RemixCopilotManifold100T(tempManifoldDir)
            try {
                val snap = engine.snapshotState()
                val parsed = manifold.parseAndClampCloudAiRemixJson(
                    rawJson = """
                    {
                      "reply": "Cloud Pro FX drop ready",
                      "deckA": {
                        "vocals": 1.0, "harmonics": 0.9, "drums": 0.95,
                        "beatFxType": "dub_echo", "beatFxWet": 1.8, "beatFxDivision": "3/4",
                        "slipMode": true, "loopBeats": 4, "tempoPercent": 22.0
                      },
                      "deckB": {
                        "vocals": 1.0, "harmonics": 0.85, "drums": 0.6,
                        "beatFxType": "hall_reverb", "beatFxWet": 0.5, "beatFxDivision": "1/2"
                      },
                      "crossfader": 0.0,
                      "crossfaderCurve": "bass_swap",
                      "masterStereoWidth": 2.4,
                      "masterClubBoost": 1.5
                    }
                    """.trimIndent(),
                    deckA = snap.deckA,
                    deckB = snap.deckB,
                    crossfader = snap.crossfader
                )
                assertNotNull("Cloud AI Pro DJ JSON must parse cleanly", parsed)
                assertEquals(com.example.model.DeckBeatFxType.DUB_ECHO, parsed!!.plan.deckATarget.beatFxType)
                assertEquals(1.0f, parsed.plan.deckATarget.beatFxWet!!, 0.001f)
                assertEquals(com.example.model.BeatFxDivision.THREE_QUARTER, parsed.plan.deckATarget.beatFxDivision)
                assertEquals(true, parsed.plan.deckATarget.slipModeEnabled)
                assertEquals(4, parsed.plan.deckATarget.loopBeats)
                assertEquals(SongMixerBetaEngine.MAX_TEMPO_PERCENT, parsed.plan.deckATarget.tempoPercent!!, 0.01f)
                assertEquals(CrossfaderCurve.BASS_SWAP, parsed.plan.crossfaderCurveTarget)
                assertEquals(1.50f, parsed.plan.masterStereoWidthTarget!!, 0.001f)
                assertEquals(1.0f, parsed.plan.masterClubBoostTarget!!, 0.001f)
                // 1-Vocal rule must still enforce muting secondary vocals
                assertEquals(0.0f, parsed.plan.deckBTarget.vocalsGain, 0.001f)
            } finally {
                manifold.close()
                tempManifoldDir.deleteRecursively()
            }

            // 2. Mock Cloud AI server returning Pro DJ controls for Quick Actions & Autonomous AI DJ
            var cloudRequestCount = 0
            val mockClient = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val bodyStr = if (req.method == "GET") {
                        """{"models":[{"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}]}"""
                    } else {
                        cloudRequestCount++
                        org.json.JSONObject().put(
                            "candidates",
                            org.json.JSONArray().put(
                                org.json.JSONObject().put(
                                    "content",
                                    org.json.JSONObject().put(
                                        "parts",
                                        org.json.JSONArray().put(
                                            org.json.JSONObject().put(
                                                "text",
                                                """{"reply":"Cloud DJ applied Dub Echo, Slip Mode, and Wide Club Master.","deckA":{"vocals":1.0,"harmonics":0.95,"drums":1.0,"beatFxType":"dub_echo","beatFxWet":0.55,"beatFxDivision":"3/4","slipMode":true},"deckB":{"vocals":0.0,"harmonics":0.85,"drums":0.35,"beatFxType":"hall_reverb","beatFxWet":0.40,"beatFxDivision":"1/2"},"crossfader":-0.15,"crossfaderCurve":"bass_swap","masterStereoWidth":1.35,"masterClubBoost":0.65}"""
                                            )
                                        )
                                    )
                                )
                            )
                        ).toString()
                    }
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            with(okhttp3.ResponseBody.Companion) {
                                bodyStr.toResponseBody("application/json; charset=utf-8".toMediaType())
                            }
                        )
                        .build()
                }
                .build()

            vm.testCloudAiClientOverride = mockClient
            vm.testCloudAiBypassNetworkCheck = true

            // Saving a Cloud AI key automatically grants FULL mixer access from Local AI to Cloud AI
            vm.saveByokCloudAiConfig(
                providerId = com.example.data.StudioStorageRepository.ByokCloudAiProvider.GEMINI.id,
                apiKey = "AIzaFullControlKey9999",
                modelName = "gemini-2.5-flash",
                endpointUrl = ""
            )
            assertTrue("Saving Cloud AI key must auto-grant aiFullAccessEnabled", vm.state.value.aiCopilot.aiFullAccessEnabled)
            assertTrue("Saving Cloud AI key must activate isCloudAiControlling", vm.state.value.aiCopilot.isCloudAiControlling)

            // Wait for initial auto-probe to settle before firing quick action
            waitUntil(timeoutMs = 5_000L) { !vm.state.value.aiCopilot.isProbingCloudModels }

            // Quick Action routes to Cloud AI and applies Beat FX, Slip Mode, Crossfader Curve & Master Bus
            val beforeCalls = cloudRequestCount
            vm.applyCopilotQuickAction(
                com.example.model.RemixQuickAction(
                    id = "bass_drop_build",
                    label = "Bass Drop Build",
                    shortSummary = "Dub Echo + Bass Swap drop",
                    deckATarget = com.example.model.RemixDeckSettings(),
                    deckBTarget = com.example.model.RemixDeckSettings()
                )
            )
            waitUntil(timeoutMs = 5_000L) {
                cloudRequestCount > beforeCalls &&
                    !vm.state.value.aiCopilot.isCloudReplyLoading &&
                    vm.state.value.deckA.beatFxType == com.example.model.DeckBeatFxType.DUB_ECHO
            }
            assertEquals(com.example.model.DeckBeatFxType.DUB_ECHO, vm.state.value.deckA.beatFxType)
            assertEquals(com.example.model.BeatFxDivision.THREE_QUARTER, vm.state.value.deckA.beatFxDivision)
            assertTrue("Cloud AI must control Slip Mode", vm.state.value.deckA.slipModeEnabled)
            assertEquals(com.example.model.DeckBeatFxType.HALL_REVERB, vm.state.value.deckB.beatFxType)
            assertEquals(CrossfaderCurve.BASS_SWAP, vm.state.value.crossfaderCurve)
            assertEquals(1.35f, vm.state.value.masterStereoWidth, 0.02f)
            assertEquals(0.65f, vm.state.value.masterClubBoost, 0.02f)

            // Autonomous AI DJ also routes to Cloud AI when enabled
            val beforeDjCalls = cloudRequestCount
            vm.setAiDjAutonomousEnabled(true)
            waitUntil(timeoutMs = 5_000L) { cloudRequestCount > beforeDjCalls }
            assertTrue("Autonomous AI DJ must invoke Cloud AI when active", cloudRequestCount > beforeDjCalls)

            // Clearing Cloud AI key returns control cleanly
            vm.clearByokCloudAiConfig()
            assertFalse("Clearing Cloud AI key must clear isCloudAiControlling", vm.state.value.aiCopilot.isCloudAiControlling)
        } finally {
            vm.testCloudAiClientOverride = null
            vm.testCloudAiBypassNetworkCheck = false
            vm.exitAndEraseAllRam()
            repo.clearByokCloudAiConfig()
        }
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(20L)
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("Condition did not become true within ${timeoutMs}ms", predicate())
    }
}

