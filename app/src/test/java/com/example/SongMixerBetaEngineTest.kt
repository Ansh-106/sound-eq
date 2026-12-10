package com.example

import com.example.audio.SongMixerOnlineClient
import com.example.dsp.SongMixerBetaEngine
import com.example.model.CrossfaderCurve
import com.example.model.DeckControlMode
import com.example.model.MixerDeckId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    fun onlineUrlValidation_allowsPublicHttpsAndBlocksUnsafeSchemesAndPrivateHosts() {
        // Valid public HTTPS audio/API URLs pass syntactic validation
        assertNotNull(
            SongMixerOnlineClient.validateSafeHttpsUrl(
                "https://cdns-preview-d.dzcdn.net/stream/c-sample-preview.mp3",
                resolveDns = false
            )
        )
        assertNotNull(
            SongMixerOnlineClient.validateSafeHttpsUrl(
                "https://api.deezer.com/search?q=daft+punk&limit=8",
                resolveDns = false
            )
        )

        // Unsafe schemes, userinfo credentials, loopback, LAN, and cloud metadata IPs are strictly blocked
        val blockedUrls = listOf(
            "",
            "   ",
            "http://example.com/track.mp3",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "https://user:pass@example.com/track.mp3",
            "https://localhost/audio.mp3",
            "https://127.0.0.1/audio.mp3",
            "https://10.0.0.5/audio.mp3",
            "https://192.168.1.10/audio.mp3",
            "https://172.16.0.2/audio.mp3",
            "https://169.254.169.254/latest/meta-data/",
            "https://[::1]/audio.mp3",
            "https://printer.local/stream.mp3"
        )
        for (url in blockedUrls) {
            assertNull("Expected URL to be rejected: $url", SongMixerOnlineClient.validateSafeHttpsUrl(url, resolveDns = false))
        }
    }

    @Test
    fun onlineJsonParsingAndMixHelper_sanitizesInvalidFieldsAndFallsBackCleanly() {
        val sampleJson = """
            {
              "data": [
                {
                  "id": 1001,
                  "title_short": "Midnight Groove",
                  "duration": 215,
                  "preview": "https://cdns-preview-1.dzcdn.net/stream/c-valid.mp3",
                  "artist": { "name": "Studio Collective" }
                },
                {
                  "id": 1002,
                  "title_short": "Cleartext Should Drop",
                  "duration": 180,
                  "preview": "http://insecure.example.com/bad.mp3",
                  "artist": { "name": "Blocked" }
                },
                {
                  "id": 1003,
                  "title_short": "Localhost Should Drop",
                  "duration": 180,
                  "preview": "https://127.0.0.1/private.mp3",
                  "artist": { "name": "Blocked" }
                }
              ]
            }
        """.trimIndent()

        val parsed = SongMixerOnlineClient.parseDeezerSearchJson(sampleJson)
        assertEquals(1, parsed.size)
        assertEquals(1001L, parsed[0].id)
        assertEquals("Midnight Groove", parsed[0].title)
        assertEquals("Studio Collective", parsed[0].artist)

        assertEquals(124.5f, SongMixerOnlineClient.parseDeezerTrackBpm("""{"bpm": 124.5}""") ?: -1f, 0.01f)
        assertNull(SongMixerOnlineClient.parseDeezerTrackBpm("""{"bpm": 0}"""))
        assertNull(SongMixerOnlineClient.parseDeezerTrackBpm("""{"bpm": 999}"""))
        assertNull(SongMixerOnlineClient.parseDeezerTrackBpm("not-json"))

        // Close BPM -> BASS_SWAP (8s), online enriched label
        val closeOnline = SongMixerOnlineClient.buildMixSuggestionDeterministic(
            deckABpm = 124f,
            deckBBpm = 126f,
            deckALoaded = true,
            deckBLoaded = true,
            isOnlineEnriched = true
        )
        assertEquals(CrossfaderCurve.BASS_SWAP, closeOnline.recommendedCurve)
        assertEquals(8, closeOnline.recommendedTransitionSec)
        assertTrue(closeOnline.isOnlineEnriched)
        assertEquals("Online Mix Helper", closeOnline.sourceLabel)
        assertTrue(closeOnline.bpmCompatibilityScore >= 90)

        // Medium BPM gap -> CONSTANT_POWER (10s), offline fallback label
        val mediumOffline = SongMixerOnlineClient.buildMixSuggestionDeterministic(
            deckABpm = 120f,
            deckBBpm = 130f,
            deckALoaded = true,
            deckBLoaded = true,
            isOnlineEnriched = false
        )
        assertEquals(CrossfaderCurve.CONSTANT_POWER, mediumOffline.recommendedCurve)
        assertEquals(10, mediumOffline.recommendedTransitionSec)
        assertFalse(mediumOffline.isOnlineEnriched)
        assertEquals("Local Offline Fallback", mediumOffline.sourceLabel)

        // NaN / Infinity inputs stay finite and clamped safely
        val nanFallback = SongMixerOnlineClient.buildMixSuggestionDeterministic(
            deckABpm = Float.NaN,
            deckBBpm = Float.POSITIVE_INFINITY,
            deckALoaded = true,
            deckBLoaded = true,
            isOnlineEnriched = false
        )
        assertTrue(nanFallback.suggestedTempoSyncPercent.isFinite())
        assertTrue(nanFallback.bpmCompatibilityScore in 25..100)

        // Engine applies suggested curve & duration cleanly
        val engine = SongMixerBetaEngine()
        val trackA = synthToneStereoPcm(freqHz = 220f, durationSeconds = 15.0f)
        val trackB = synthToneStereoPcm(freqHz = 330f, durationSeconds = 15.0f)
        engine.loadTestPcm(MixerDeckId.DECK_A, trackA, "A", bpm = 120f)
        engine.loadTestPcm(MixerDeckId.DECK_B, trackB, "B", bpm = 128f)
        engine.setCrossfader(-1.0f)
        engine.configureAutomixFromSuggestion(CrossfaderCurve.CONSTANT_POWER, durationSec = 10)
        assertTrue(engine.triggerMixNow(startAudioLoop = false))
        assertEquals(CrossfaderCurve.CONSTANT_POWER, engine.crossfaderCurve)
        engine.stepAutomixZeroAlloc(5000f, startAudioLoop = false)
        assertEquals(0.5f, engine.automixProgress, 0.02f)
        engine.stepAutomixZeroAlloc(5100f, startAudioLoop = false)
        assertFalse(engine.isAutomixing)
        assertEquals(1.0f, engine.crossfader, 0.001f)
        engine.release()
    }
}
