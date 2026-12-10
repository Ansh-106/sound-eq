package com.example

import com.example.dsp.HardwareDspController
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import kotlin.math.PI
import kotlin.math.abs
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
}
