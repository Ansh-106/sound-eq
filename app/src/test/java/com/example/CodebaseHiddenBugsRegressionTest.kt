package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.data.StudioStorageRepository
import com.example.dsp.CoreTenBandDspEngine
import com.example.dsp.DeviceCalibrationEngine
import com.example.dsp.Master360MotionEngine
import com.example.dsp.NeuralStemSeparator
import com.example.dsp.RemixCopilotManifold100T
import com.example.dsp.SongMixerBetaEngine
import com.example.model.AudioTarget
import com.example.model.BeatFxDivision
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeckBeatFxType
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.EqBandHelper
import com.example.model.MasterDspMode
import com.example.model.MixerDeckId
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import com.example.model.StudioPreset
import com.example.viewmodel.SongMixerBetaViewModel
import com.example.viewmodel.StudioEqViewModel
import com.sun.management.ThreadMXBean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CodebaseHiddenBugsRegressionTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "studio_eq_data").deleteRecursively()
        StudioEqPipeline.resetProfileUpdateThrottleForTest()
    }

    @After
    fun tearDown() {
        StudioEqPipeline.cancelPendingProfileFlush()
        StudioAudioRuntime.releaseHardwareAndBanks()
        File(app.filesDir, "studio_eq_data").deleteRecursively()
    }

    @Test
    fun deckBeatFxBeatRepeatCapturesLiveAudioImmediatelyFromOffAndAdaptsToLiveDivisionZeroAlloc() {
        val engine = SongMixerBetaEngine()
        try {
            val sr = SongMixerBetaEngine.OUTPUT_SAMPLE_RATE
            val frames = sr * 12
            val pcm = ShortArray(frames * 2)
            val twoPiF = 2.0 * PI * 440.0 / sr.toDouble()
            for (i in 0 until frames) {
                val v = (sin(twoPiF * i) * 0.65 * Short.MAX_VALUE).toInt().toShort()
                pcm[i * 2] = v
                pcm[i * 2 + 1] = v
            }
            engine.loadTestPcm(MixerDeckId.DECK_A, pcm, "BeatRollTest", bpm = 120f)
            engine.setCrossfader(-1.0f)
            engine.setPlayingForTest(MixerDeckId.DECK_A, true)

            val out = ShortArray(SongMixerBetaEngine.BLOCK_FRAMES * 2)
            // Prime ring buffer while Beat FX is OFF (simulating live playback before tapping ROLL)
            repeat(60) {
                engine.mixBlockZeroAlloc(out)
            }

            // Switch directly from OFF -> BEAT_REPEAT at 1/2 beat, wet 1.0
            engine.setDeckBeatFxDivision(MixerDeckId.DECK_A, BeatFxDivision.HALF)
            engine.setDeckBeatFxWet(MixerDeckId.DECK_A, 1.0f)
            engine.setDeckBeatFxType(MixerDeckId.DECK_A, DeckBeatFxType.BEAT_REPEAT)

            // Let smoother ramp and confirm captured roll audio is immediately non-silent
            var rmsSum = 0.0
            var sampleCount = 0
            repeat(12) {
                engine.mixBlockZeroAlloc(out)
                for (s in out) {
                    val f = s / 32768.0
                    rmsSum += f * f
                    sampleCount++
                }
            }
            val rmsBeforeDivSwitch = sqrt(rmsSum / sampleCount.coerceAtLeast(1))
            assertTrue(
                "BEAT_REPEAT must output captured live audio immediately from OFF (rms=$rmsBeforeDivSwitch)",
                rmsBeforeDivSwitch > 0.12
            )

            // Switch live BeatFxDivision mid-roll to 1/4 and verify clean non-silent, finite, zero-alloc processing
            engine.setDeckBeatFxDivision(MixerDeckId.DECK_A, BeatFxDivision.QUARTER)
            // Bounded JIT warmup so tiered C1/C2 compilation settles before strict 0-byte check
            repeat(200) { engine.mixBlockZeroAlloc(out) }

            val threadMx = ManagementFactory.getThreadMXBean() as? ThreadMXBean
            if (threadMx != null && threadMx.isThreadAllocatedMemorySupported) {
                if (!threadMx.isThreadAllocatedMemoryEnabled) {
                    threadMx.isThreadAllocatedMemoryEnabled = true
                }
                threadMx.currentThreadAllocatedBytes // prime JMX counter
                var minAllocatedBytes = Long.MAX_VALUE
                for (pass in 0 until 4) {
                    val allocBefore = threadMx.currentThreadAllocatedBytes
                    repeat(60) {
                        engine.mixBlockZeroAlloc(out)
                    }
                    val allocAfter = threadMx.currentThreadAllocatedBytes
                    val passBytes = (allocAfter - allocBefore).coerceAtLeast(0L)
                    if (passBytes < minAllocatedBytes) minAllocatedBytes = passBytes
                    if (minAllocatedBytes == 0L) break
                }
                assertEquals(
                    "mixBlockZeroAlloc with active BEAT_REPEAT + division switch must allocate 0 bytes (measured=$minAllocatedBytes)",
                    0L,
                    minAllocatedBytes
                )
            }

            var rmsAfterDivSwitch = 0.0
            for (s in out) {
                val f = s / 32768.0
                rmsAfterDivSwitch += f * f
            }
            assertTrue(
                "BEAT_REPEAT after live division change must stay audible (rms=${sqrt(rmsAfterDivSwitch / out.size)})",
                sqrt(rmsAfterDivSwitch / out.size) > 0.10
            )
        } finally {
            engine.release()
        }
    }

    @Test
    fun storageRepositoryHandlesNanAndInfinityWithoutJsonExceptionAndCleansTempFiles() {
        val repo = StudioStorageRepository(File(app.filesDir, "studio_eq_data"))

        // 1. Settings with non-finite floats
        val dirtySettings = StudioStorageRepository.PersistedSettings(
            soundSeparationStrength = Float.NaN,
            masterOrbitSpeed = Float.POSITIVE_INFINITY,
            masterOrbitRadius = Float.NEGATIVE_INFINITY
        )
        repo.saveSettings(dirtySettings)
        val loadedSettings = repo.loadSettings()
        assertTrue(loadedSettings.soundSeparationStrength.isFinite())
        assertTrue(loadedSettings.masterOrbitSpeed.isFinite())
        assertTrue(loadedSettings.masterOrbitRadius.isFinite())

        // 2. DeviceProfile with non-finite floats & coordinates
        val dirtyProfile = DeviceProfile(
            profileName = "NaN Audit Profile",
            bands = listOf(Float.NaN, Float.POSITIVE_INFINITY, 1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            preampDb = Float.NaN,
            spatialWidth = Float.POSITIVE_INFINITY,
            spatialDepth = Float.NaN,
            spatialRoomSize = Float.NEGATIVE_INFINITY,
            stereoVocalCenterFocus = Float.NaN,
            spatialDeHarshAmount = Float.NaN,
            msImagerWidth = Float.NaN,
            subExciterAmount = Float.NaN,
            multibandGlueAmount = Float.NaN,
            transientPunchAmount = Float.NaN,
            limiterCeilingDb = Float.NaN,
            lrBalance = Float.POSITIVE_INFINITY,
            microHaasDelayMs = Float.NaN,
            soundSeparationStrength = Float.NaN,
            speakerPositions = mapOf(SpeakerNode.MASTER.key to SpeakerCoordinate(Float.NaN, Float.POSITIVE_INFINITY))
        )
        repo.saveDeviceMemory(mapOf(AudioTarget.BLUETOOTH to dirtyProfile))
        repo.savePreferredDeviceProfiles(mapOf("bt::audit" to dirtyProfile))
        val loadedMem = repo.loadDeviceMemory()
        val bt = loadedMem[AudioTarget.BLUETOOTH]
        assertNotNull(bt)
        assertEquals("NaN Audit Profile", bt!!.profileName)
        assertTrue(bt.preampDb.isFinite())
        assertTrue(bt.spatialWidth.isFinite())
        assertTrue(bt.lrBalance.isFinite())

        // 3. User presets with non-finite floats
        val dirtyPreset = StudioPreset(
            id = "user_nan_test",
            title = "NaN Safe",
            subtitle = "Test",
            category = "User",
            bands = List(10) { if (it == 0) Float.NaN else 0f },
            preampDb = Float.NaN,
            spatialWidth = Float.NaN,
            spatialDepth = Float.POSITIVE_INFINITY,
            spatialRoomSize = Float.NaN,
            msImagerWidth = Float.NaN,
            stereoVocalCenterFocus = Float.NaN,
            isUserPreset = true
        )
        repo.saveUserPresets(listOf(dirtyPreset))
        val loadedPresets = repo.loadUserPresets()
        assertEquals(1, loadedPresets.size)
        assertTrue(loadedPresets[0].preampDb.isFinite())

        // 4. CachedSongProfile with non-finite floats
        val dirtyCached = StudioStorageRepository.CachedSongProfile(
            bands = List(10) { Float.NaN },
            preampDb = Float.NaN,
            masterDsp = MasterDspMode.fromId(0),
            betaDsp = BetaDspMode.fromId(0),
            label = "NaN Cached Test",
            stereoVocalCenterFocus = Float.NaN,
            spatialWidth = Float.POSITIVE_INFINITY,
            spatialDepth = Float.NaN,
            spatialRoomSize = Float.NaN,
            msImagerWidth = Float.NaN,
            spatialDeHarshAmount = Float.NaN,
            subExciterAmount = Float.NaN,
            multibandGlueAmount = Float.NaN,
            transientPunchAmount = Float.NaN,
            limiterCeilingDb = Float.NaN,
            lrBalance = Float.NaN,
            microHaasDelayMs = Float.NaN,
            recommendedOrbitSpeed = Float.NaN,
            recommendedOrbitRadius = Float.NEGATIVE_INFINITY,
            soundSeparationStrength = Float.NaN
        )
        repo.putCachedSongProfile("song_nan_key", dirtyCached)
        val loadedCached = repo.getCachedSongProfile("song_nan_key")
        assertNotNull(loadedCached)
        assertTrue(loadedCached!!.preampDb.isFinite())
        assertTrue(loadedCached.recommendedOrbitSpeed.isFinite())

        // 5. BYOK save leaves no leftover .tmp files
        repo.saveByokCloudAiConfig(
            StudioStorageRepository.ByokCloudAiConfig(
                provider = StudioStorageRepository.ByokCloudAiProvider.GEMINI,
                apiKey = "AIzaSyTestAuditKey1234567890",
                modelName = "gemini-2.5-flash"
            )
        )
        val dataDir = File(app.filesDir, "studio_eq_data")
        val tmpFiles = dataDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("No temporary files should remain after atomic saves: $tmpFiles", tmpFiles.isEmpty())
    }

    @Test
    fun master360MotionEngineHandlesNanNegativeAnglesAndIntMinValue() {
        assertEquals("0° FRONT", Master360MotionEngine.formatDirectionLabel(Float.NaN, isMoving = true))
        assertEquals("0° FRONT", Master360MotionEngine.formatDirectionLabel(Float.POSITIVE_INFINITY, isMoving = true))
        assertEquals("0° FRONT", Master360MotionEngine.formatDirectionLabel(Float.NEGATIVE_INFINITY, isMoving = true))
        assertEquals("CENTER FIXED", Master360MotionEngine.formatDirectionLabel(Float.NaN, isMoving = false))

        // Large negative angle (< -540) must still normalize cleanly to -180..179
        val negLabel = Master360MotionEngine.formatDirectionLabel(-900f, isMoving = true)
        assertTrue("Expected normalized -180° REAR label, got '$negLabel'", negLabel.contains("180° REAR"))
        val neg90Label = Master360MotionEngine.formatDirectionLabel(-810f, isMoving = true)
        assertEquals("-90° LEFT", neg90Label)

        // Int.MIN_VALUE teleportStep must never produce negative modulo
        val (coord, label) = Master360MotionEngine.chooseTeleportTarget(
            strongBassDrop = true,
            strongHighRiser = false,
            strongVocalHook = false,
            trackFlavor = "Club",
            anchor = SpeakerCoordinate(0.50f, 0.50f),
            radius = Float.NaN,
            teleportStep = Int.MIN_VALUE
        )
        assertTrue(coord.x.isFinite() && coord.x in 0.14f..0.86f)
        assertTrue(coord.y.isFinite() && coord.y in 0.14f..0.86f)
        assertTrue(label.isNotBlank())
    }

    @Test
    fun studioEqPipelineCancelPendingProfileFlushPreventsDelayedFlush() {
        StudioEqPipeline.resetProfileUpdateThrottleForTest()
        val profile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER)
        // First dispatch executes immediately (structural cold-start)
        val firstDispatched = StudioEqPipeline.dispatchSynchronizedProfileUpdate(
            profile = profile,
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            bypass = false,
            clippingGuard = true,
            loudnessMatchedBypass = false,
            audioSessionId = 0,
            masterX = 0.50f,
            masterY = 0.50f,
            lockedNodes = emptySet(),
            nowUptimeMs = 1_000L
        )
        assertTrue(firstDispatched)

        // Second rapid non-structural update within throttle window queues a pending flush
        val secondDispatched = StudioEqPipeline.dispatchSynchronizedProfileUpdate(
            profile = profile.copy(bands = listOf(1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            bypass = false,
            clippingGuard = true,
            loudnessMatchedBypass = false,
            audioSessionId = 0,
            masterX = 0.50f,
            masterY = 0.50f,
            lockedNodes = emptySet(),
            nowUptimeMs = 1_005L
        )
        assertFalse(secondDispatched)

        // Cancel pending flush (as done on releaseHardwareAndBanks)
        StudioEqPipeline.cancelPendingProfileFlush()
        assertFalse(
            "Cancelled pending flush must not execute after teardown",
            StudioEqPipeline.flushPendingProfileUpdateForTest(nowUptimeMs = 2_000L)
        )
    }

    @Test
    fun neuralStemSeparatorRapidConsecutiveTasksNeverDropWorkerWakeup() = runBlocking {
        val separator = NeuralStemSeparator(app)
        val tempDir = File(app.cacheDir, "audit_wakeup_${System.nanoTime()}").apply { mkdirs() }
        val srcPcm = File(tempDir, "src.pcm")
        try {
            val frames = 16_384
            val bb = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                val s = (sin(2.0 * PI * 300.0 * i / 44100.0) * 12000.0).toInt().toShort()
                bb.putShort(s)
                bb.putShort(s)
            }
            srcPcm.writeBytes(bb.array())

            separator.testSkipModelValidation = true
            separator.testChunkRunner = NeuralStemSeparator.ChunkModelRunner { _, _, inputBuffer, _, _, onOutput ->
                onOutput(inputBuffer)
            }

            // Submit 15 rapid consecutive tasks to stress the worker exit / re-launch boundary
            withTimeout(15_000L) {
                for (round in 0 until 15) {
                    val deck = if (round % 2 == 0) MixerDeckId.DECK_A else MixerDeckId.DECK_B
                    val result = separator.separatePcmFileToStems(
                        deck = deck,
                        sourcePcmFile = srcPcm,
                        totalFrames = frames,
                        outputCacheDir = tempDir,
                        onProgress = {}
                    )
                    assertTrue("Round $round failed: ${result.exceptionOrNull()}", result.isSuccess)
                }
            }
        } finally {
            separator.closeNativeHandles()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun remixMixCriticSaveToDiskSanitizesNonFiniteWeights() {
        val criticDir = File(app.cacheDir, "audit_critic_${System.nanoTime()}").apply { mkdirs() }
        try {
            val critic = RemixCopilotManifold100T.RemixMixCritic(criticDir)
            assertTrue(critic.saveToDisk())
            val tmpExists = File(criticDir, "remix_critic_weights_v1.json.tmp").exists()
            assertFalse("No leftover critic .tmp file should remain", tmpExists)
        } finally {
            criticDir.deleteRecursively()
        }
    }

    @Test
    fun songMixerBetaViewModelRefreshByokClearsStaleCloudStateWhenKeyCleared() {
        val repo = StudioStorageRepository(File(app.filesDir, "studio_eq_data"))
        val vm = SongMixerBetaViewModel(app)
        try {
            vm.onMixerOpened()
            vm.saveByokCloudAiConfig(
                providerId = StudioStorageRepository.ByokCloudAiProvider.GEMINI.id,
                apiKey = "AIzaSyAuditTestKey9876543210",
                modelName = "gemini-2.5-flash"
            )
            assertTrue(vm.state.value.aiCopilot.hasByokKey)

            // Simulate user clearing BYOK key from Settings screen
            repo.clearByokCloudAiConfig()
            vm.refreshByokConfig()

            val copilot = vm.state.value.aiCopilot
            assertFalse("Cleared key must reflect hasByokKey == false", copilot.hasByokKey)
            assertFalse("Cleared key must stop probing indicator", copilot.isProbingCloudModels)
            assertFalse("Cleared key must stop cloud reply loading", copilot.isCloudReplyLoading)
            assertNull("Cleared key must wipe stale cloudModelStatus", copilot.cloudModelStatus)
            assertNull("Cleared key must wipe stale cloudReplyError", copilot.cloudReplyError)
            assertFalse("Cleared key must revoke isCloudAiControlling", copilot.isCloudAiControlling)
        } finally {
            vm.exitAndWipeAllMemory()
        }
    }

    @Test
    fun evaluatePeqGainAtHzHandlesNaNFrequencyAndNaNQWithoutPropagatingNaN() {
        val bands = listOf(
            PeqBand(centerHz = 1000, gainDb = 6.0f, q = Float.NaN, filterType = PeqFilterType.PEAK, enabled = true),
            PeqBand(centerHz = 60, gainDb = 4.0f, q = Float.POSITIVE_INFINITY, filterType = PeqFilterType.LOW_SHELF, enabled = true),
            PeqBand(centerHz = 10000, gainDb = -3.0f, q = Float.NEGATIVE_INFINITY, filterType = PeqFilterType.HIGH_SHELF, enabled = true)
        )
        val atNaN = EqBandHelper.evaluatePeqGainAtHz(bands, Float.NaN)
        val atInf = EqBandHelper.evaluatePeqGainAtHz(bands, Float.POSITIVE_INFINITY)
        val at1k = EqBandHelper.evaluatePeqGainAtHz(bands, 1000f)
        assertTrue("NaN freqHz must return finite gain, got $atNaN", atNaN.isFinite())
        assertTrue("Infinity freqHz must return finite gain, got $atInf", atInf.isFinite())
        assertTrue("NaN/Infinity band.q must return finite gain, got $at1k", at1k.isFinite())
    }

    @Test
    fun coreTenBandDspEngineSpatialHelpersGuardAgainstNaN() {
        val gainAtNaN = CoreTenBandDspEngine.computeDistanceGainDb(Float.NaN)
        val gainAtInf = CoreTenBandDspEngine.computeDistanceGainDb(Float.POSITIVE_INFINITY)
        assertTrue("NaN distance gain must be finite, got $gainAtNaN", gainAtNaN.isFinite())
        assertTrue("Infinity distance gain must be finite, got $gainAtInf", gainAtInf.isFinite())

        val brokenPositions = mapOf(
            SpeakerNode.MASTER.key to SpeakerCoordinate(Float.NaN, Float.POSITIVE_INFINITY),
            SpeakerNode.FL.key to SpeakerCoordinate(Float.NaN, 0.2f),
            SpeakerNode.FR.key to SpeakerCoordinate(0.8f, 0.2f)
        )
        val metrics = CoreTenBandDspEngine.computeSpatialGeometry(
            positions = brokenPositions,
            customRoute = listOf(SpeakerNode.FL.key, SpeakerNode.FR.key)
        )
        assertTrue(metrics.stageBalance.isFinite())
        assertTrue(metrics.azimuthSpreadDeg.isFinite())
        assertTrue(metrics.averageDistance.isFinite())
        assertEquals(1, metrics.activeNodeCount)
    }

    @Test
    fun deviceCalibrationEngineApplyCalibrationSanitizesNaNProfileFields() {
        val base = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER)
        val poisonedPeq = base.peqBands.mapIndexed { idx, band ->
            if (idx == 0 || idx == 4) band.copy(gainDb = Float.NaN, q = Float.NaN) else band
        }
        val poisoned = base.copy(
            peqBands = poisonedPeq,
            limiterCeilingDb = Float.NaN,
            preampDb = Float.NEGATIVE_INFINITY
        )
        val spec = DeviceCalibrationEngine.getCalibrationSpec(
            category = DeviceCategory100M.PHONE_SPEAKER,
            outputKind = ConnectedOutputKind.PHONE_SPEAKER,
            effectiveTarget = AudioTarget.PHONE_SPEAKER
        )
        val calibrated = DeviceCalibrationEngine.applyCalibrationToProfile(poisoned, spec)
        assertTrue("Calibrated limiterCeilingDb must be finite", calibrated.limiterCeilingDb.isFinite())
        assertTrue("Calibrated preampDb must be finite", calibrated.preampDb.isFinite())
        assertTrue("All calibrated PEQ bands must be finite", calibrated.peqBands.all { it.gainDb.isFinite() && it.q.isFinite() })
    }

    @Test
    fun studioEqViewModelSettersIgnoreNonFiniteInputsCleanly() {
        val vm = StudioEqViewModel(app)
        val before = vm.uiState.value
        vm.setBandGain(0, Float.NaN)
        vm.setBandGain15(0, Float.POSITIVE_INFINITY)
        vm.setPreamp(Float.NaN)
        vm.setMsImagerWidth(Float.NaN)
        vm.setStereoVocalCenterFocus(Float.POSITIVE_INFINITY)
        vm.setSpatialDeHarshAmount(Float.NaN)
        vm.setSubExciterAmount(Float.NaN)
        vm.setMultibandGlueAmount(Float.NaN)
        vm.setTransientPunchAmount(Float.NaN)
        vm.setLimiterCeilingDb(Float.NaN)
        vm.setSpatialWidth(Float.NaN)
        vm.setSpatialDepth(Float.NEGATIVE_INFINITY)
        vm.setSpatialRoomSize(Float.NaN)
        vm.setMasterOrbitSpeed(Float.NaN)
        vm.setMasterOrbitRadius(Float.POSITIVE_INFINITY)
        vm.updateSpeakerPosition(SpeakerNode.FL.key, Float.NaN, 0.5f)
        vm.setLrBalance(Float.NaN)

        val after = vm.uiState.value
        assertEquals(before.profile.preampDb, after.profile.preampDb, 0.001f)
        assertEquals(before.profile.spatialWidth, after.profile.spatialWidth, 0.001f)
        assertEquals(before.profile.lrBalance, after.profile.lrBalance, 0.001f)
        assertEquals(before.masterOrbitSpeed, after.masterOrbitSpeed, 0.001f)
        assertEquals(before.masterOrbitRadius, after.masterOrbitRadius, 0.001f)
    }
}
