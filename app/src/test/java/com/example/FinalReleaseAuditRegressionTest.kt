package com.example

import android.app.Application
import android.bluetooth.BluetoothClass
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioTelemetryMonitor
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.data.StudioStorageRepository
import com.example.dsp.AbsoluteSoundManifold1B
import com.example.dsp.AllGenreMusicManifold100M
import com.example.dsp.CentroidBankEngine
import com.example.dsp.PahariMusicManifold100M
import com.example.dsp.PhoneSpeakerManifold5M
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class FinalReleaseAuditRegressionTest {

    private lateinit var app: Application
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        tempDir = File(app.filesDir, "final_release_audit_test_${System.nanoTime()}").apply { mkdirs() }
        resetRuntimeState()
    }

    @After
    fun tearDown() {
        resetRuntimeState()
        tempDir.deleteRecursively()
    }

    private fun resetRuntimeState() {
        StudioAudioRuntime.bluetoothConnectGrantedOverride = true
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.updateUiForeground(true)
        StudioAudioRuntime.updateScreenInteractive(true)
        StudioAudioRuntime.aiAccessEnabled = true
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false
        StudioAudioRuntime.hardwareDsp.isCarAudioRoute = false
        StudioAudioRuntime.hardwareDsp.release()
        StudioAudioRuntime.instrumentDecoder.reset()
        StudioEqPipeline.resetBluetoothFlowThrottleForTest()
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker",
            kind = ConnectedOutputKind.PHONE_SPEAKER
        )
        StudioEqPipeline.refreshSnapshotFromRuntime(
            profile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER),
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            bypass = false,
            aiAccessEnabled = true,
            deviceCategoryOverride = DeviceCategory100M.PHONE_SPEAKER
        )
    }

    @Test
    fun nonCarDeviceNamesWithCarOrAutoSubstring_neverTriggerCarAudioRoute() {
        val nonCarNames = listOf("AutoEQ Speaker", "Oscar Boombox", "Scarlett Studio Speaker")
        val btProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH)

        for (name in nonCarNames) {
            StudioAudioRuntime.updateDetectedOutput(
                target = AudioTarget.BLUETOOTH,
                deviceName = name,
                kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                bluetoothDeviceClass = BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER
            )
            StudioEqPipeline.refreshSnapshotFromRuntime(
                profile = btProfile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                aiAccessEnabled = true
            )
            StudioEqPipeline.dispatchSynchronizedProfileUpdate(
                profile = btProfile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true,
                loudnessMatchedBypass = true,
                audioSessionId = 0,
                masterX = 0.50f,
                masterY = 0.50f,
                lockedNodes = emptySet()
            )
            assertFalse(
                "Device '$name' must NOT trigger isCarAudioRoute",
                StudioAudioRuntime.hardwareDsp.isCarAudioRoute
            )
        }

        // Genuine car audio head unit MUST still trigger isCarAudioRoute
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "Honda Civic Car Audio",
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
            bluetoothDeviceClass = BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
        )
        StudioEqPipeline.refreshSnapshotFromRuntime(
            profile = btProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            aiAccessEnabled = true
        )
        StudioEqPipeline.dispatchSynchronizedProfileUpdate(
            profile = btProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true,
            loudnessMatchedBypass = true,
            audioSessionId = 0,
            masterX = 0.50f,
            masterY = 0.50f,
            lockedNodes = emptySet()
        )
        assertTrue(
            "Genuine car head unit must trigger isCarAudioRoute",
            StudioAudioRuntime.hardwareDsp.isCarAudioRoute
        )
    }

    @Test
    fun refreshSnapshotFromRuntime_preservesActiveDeviceCategoryOverride_untilDeviceChanges() {
        val btProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH)
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "Custom Cabin Amp",
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER
        )
        StudioEqPipeline.refreshSnapshotFromRuntime(
            profile = btProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            aiAccessEnabled = true,
            deviceCategoryOverride = DeviceCategory100M.BUS_PA_SYSTEM
        )
        assertEquals(DeviceCategory100M.BUS_PA_SYSTEM, StudioEqPipeline.snapshot.value.deviceCategory100M)

        // Calling refresh without deviceCategoryOverride on the same connected device must preserve BUS_PA_SYSTEM
        StudioEqPipeline.refreshSnapshotFromRuntime(
            profile = btProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            aiAccessEnabled = true,
            deviceCategoryOverride = null
        )
        assertEquals(DeviceCategory100M.BUS_PA_SYSTEM, StudioEqPipeline.snapshot.value.deviceCategory100M)

        // Switching to a different Bluetooth speaker must re-infer PARTY_SPEAKER
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "JBL Charge 5",
            kind = ConnectedOutputKind.BLUETOOTH_SPEAKER
        )
        StudioEqPipeline.refreshSnapshotFromRuntime(
            profile = btProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            aiAccessEnabled = true,
            deviceCategoryOverride = null
        )
        assertEquals(DeviceCategory100M.PARTY_SPEAKER, StudioEqPipeline.snapshot.value.deviceCategory100M)
    }

    @Test
    fun bluetoothFlowTick_dispatchesImmediatelyOn6ZoneModeOrStrengthChange() {
        StudioEqPipeline.resetBluetoothFlowThrottleForTest()
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "Sony WH-1000XM5",
            kind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
        )
        val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.ELECTRONIC_EDM,
            soundSeparationStrength = 1.00f
        )

        assertTrue(
            StudioEqPipeline.dispatchSynchronizedFlowTick(
                masterX = 0.50f,
                masterY = 0.50f,
                profile = baseProfile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true,
                nowUptimeMs = 1_000L
            )
        )

        // Routine tick 50 ms later with identical separation settings is throttled
        assertFalse(
            StudioEqPipeline.dispatchSynchronizedFlowTick(
                masterX = 0.51f,
                masterY = 0.50f,
                profile = baseProfile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true,
                nowUptimeMs = 1_050L
            )
        )

        // Changing 6-zone separation strength by >= 0.02f within the 220 ms window MUST dispatch immediately
        val ultraProfile = baseProfile.copy(soundSeparationStrength = 1.30f)
        assertTrue(
            "Separation strength change must bypass routine BT throttle",
            StudioEqPipeline.dispatchSynchronizedFlowTick(
                masterX = 0.51f,
                masterY = 0.50f,
                profile = ultraProfile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true,
                nowUptimeMs = 1_080L
            )
        )

        // Changing 6-zone separation mode within the 220 ms window MUST dispatch immediately
        val rockProfile = ultraProfile.copy(soundSeparationMode = SoundSeparationMode.ROCK_LIVE)
        assertTrue(
            "Separation mode change must bypass routine BT throttle",
            StudioEqPipeline.dispatchSynchronizedFlowTick(
                masterX = 0.51f,
                masterY = 0.50f,
                profile = rockProfile,
                effectiveTarget = AudioTarget.BLUETOOTH,
                bypass = false,
                clippingGuard = true,
                nowUptimeMs = 1_110L
            )
        )
    }

    @Test
    fun bluetoothVideoSync_clearsStaleDecodedWeights_andBackwardClockJumpNeverFreezesTelemetry() {
        val monitor = AudioTelemetryMonitor(app)
        val btProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.ELECTRONIC_EDM
        )
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.BLUETOOTH,
            deviceName = "AirPods Pro",
            kind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
        )
        StudioAudioRuntime.applyHardwareProfile(
            profile = btProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateScreenInteractive(true)
        StudioAudioRuntime.updateUiForeground(true)
        StudioAudioRuntime.aiAccessEnabled = true
        StudioEqPipeline.refreshSnapshotFromRuntime(
            profile = btProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            aiAccessEnabled = true
        )

        val loudFft = ByteArray(1024)
        for (k in 2..180) {
            loudFft[2 * k] = 90
            loudFft[2 * k + 1] = 45
        }

        var emittedFrames = 0
        StudioAudioRuntime.onLiveSpectrumFrame = { _ -> emittedFrames++ }

        // Frame 1 at t=10_000 ms (music app -> decoder active -> decoded weights populated)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(title = "Club Track", artist = "DJ", packageName = "com.spotify.music")
        )
        monitor.processFftFrameForTest(
            fft = loudFft,
            nowMs = 10_000L,
            nowUptimeMs = 10_000L,
            allowZeroJitterVideoSync = true
        )
        assertEquals(1, emittedFrames)

        // Frame 2 with backward wall-clock jump (t=5_000 ms < 10_000 ms) must NOT freeze telemetry
        monitor.processFftFrameForTest(
            fft = loudFft,
            nowMs = 5_000L,
            nowUptimeMs = 10_100L,
            allowZeroJitterVideoSync = true
        )
        assertEquals("Backward wall-clock jump must not freeze telemetry", 2, emittedFrames)

        // Seed non-zero decoded weights in hardwareDsp while decoder has live weights
        StudioAudioRuntime.hardwareDsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = StudioAudioRuntime.instrumentDecoder,
            aiAccessEnabled = true,
            soundSeparationEnabled = true
        )
        val activeSumBefore = StudioAudioRuntime.hardwareDsp.decodedVocalCenterWeight +
            StudioAudioRuntime.hardwareDsp.decodedKickDholSubWeight +
            StudioAudioRuntime.hardwareDsp.decodedBansuriMelodyWeight +
            StudioAudioRuntime.hardwareDsp.decodedPercussionAirWeight
        assertTrue("Decoded weights should be populated during Spotify playback", activeSumBefore > 0f)

        // Switch to Bluetooth video app (YouTube -> zeroJitterVideoSync == true)
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(title = "Live Stream", artist = "Creator", packageName = "com.google.android.youtube")
        )
        assertTrue(StudioAudioRuntime.shouldUseZeroJitterVideoSyncMode())

        monitor.processFftFrameForTest(
            fft = loudFft,
            nowMs = 5_200L,
            nowUptimeMs = 10_300L,
            allowZeroJitterVideoSync = true
        )
        val activeSumAfter = StudioAudioRuntime.hardwareDsp.decodedVocalCenterWeight +
            StudioAudioRuntime.hardwareDsp.decodedKickDholSubWeight +
            StudioAudioRuntime.hardwareDsp.decodedBansuriMelodyWeight +
            StudioAudioRuntime.hardwareDsp.decodedPercussionAirWeight
        assertEquals(
            "Zero-jitter Bluetooth video sync must clear stale decoded instrument weights",
            0f,
            activeSumAfter,
            0.0001f
        )
    }

    @Test
    fun criticTrainedSepWeights_persistWithZeroManualEdits_andCachedSongProfileRoundTripsSeparation() {
        val repo = StudioStorageRepository(tempDir)

        // 1. Critic-trained separation weights with sampleCount == 0 (zero prior manual edits)
        val criticOnlyResidual = StudioStorageRepository.DeviceTasteResidual(
            bandDeltas = List(10) { 0f },
            spatialWidthDelta = 0f,
            sampleCount = 0,
            trainedSepWeights = listOf(1.12f, 1.08f, 1.15f, 0.94f, 1.05f)
        )
        assertTrue(criticOnlyResidual.hasLearnedTaste)
        repo.saveTasteResiduals(mapOf("sony_wh1000xm5" to criticOnlyResidual))

        val reloadedResiduals = StudioStorageRepository(tempDir).loadTasteResiduals()
        val restored = reloadedResiduals["sony_wh1000xm5"]
        assertNotNull("Critic-trained separation weights must survive restart even with 0 manual edits", restored)
        assertEquals(5, restored!!.trainedSepWeights.size)
        assertEquals(1.12f, restored.trainedSepWeights[0], 0.02f)
        assertEquals(1.15f, restored.trainedSepWeights[2], 0.02f)
        assertEquals(0.94f, restored.trainedSepWeights[3], 0.02f)

        // 2. CachedSongProfile round-trips soundSeparationMode & soundSeparationStrength
        val cacheKey = "bluetooth::Test Cached Song"
        repo.putCachedSongProfile(
            cacheKey,
            StudioStorageRepository.CachedSongProfile(
                bands = List(10) { 0.5f },
                preampDb = -0.8f,
                masterDsp = MasterDspMode.VOCAL_CLARITY,
                betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                label = "Song IQ: Test",
                soundSeparationMode = SoundSeparationMode.ROCK_LIVE,
                soundSeparationStrength = 1.24f
            )
        )

        val reloadedCache = StudioStorageRepository(tempDir).getCachedSongProfile(cacheKey)
        assertNotNull(reloadedCache)
        assertEquals(SoundSeparationMode.ROCK_LIVE, reloadedCache!!.soundSeparationMode)
        assertEquals(1.24f, reloadedCache.soundSeparationStrength ?: 0f, 0.01f)
    }

    @Test
    fun highConfidenceAcousticGenreGuess_influences1BManifoldAnd236PresetSelectionWithoutMetadata() {
        val bank = CentroidBankEngine(tempDir)
        val phone5M = PhoneSpeakerManifold5M(tempDir)
        val pahari100M = PahariMusicManifold100M(tempDir)
        val allGenre100M = AllGenreMusicManifold100M(tempDir)
        val manifold1B = AbsoluteSoundManifold1B(tempDir, pahari100M, allGenre100M)
        val engine = SongIqEngine(bank, phone5M, pahari100M, allGenre100M, manifold1B)

        // Metadata-free EDM/Club acoustic FFT fingerprint (heavy sub+bass, energetic highs, 128 BPM)
        val edmFft7 = floatArrayOf(1.65f, 1.50f, 0.72f, 0.85f, 0.92f, 1.28f, 1.35f)
        val genreMatch = allGenre100M.resolveGenreManifold(
            title = "",
            artist = "",
            album = "",
            packageName = "",
            bpmEstimate = 128f,
            target = AudioTarget.WIRED_USB,
            deviceCategory = DeviceCategory100M.OVER_EAR_IEM,
            fft7 = edmFft7,
            transientCrestDb = 11.5f,
            dolbyAtmosSynergyEnabled = false
        )
        assertFalse("Metadata-free track must not be marked explicit genre match", genreMatch.isExplicitGenreMatch)
        assertTrue(
            "Strong acoustic signature should produce high confidence >= 0.78f (was ${genreMatch.matchConfidence})",
            genreMatch.matchConfidence >= 0.78f
        )

        // Verify AbsoluteSoundManifold1B blends high-confidence guessed genre into EQ & PEQ
        val withoutGuess = manifold1B.queryUnified(
            fft7 = edmFft7,
            deviceCategory = DeviceCategory100M.OVER_EAR_IEM,
            bpm = 128f,
            onsetFlux = 0.52f,
            precomputedAllGenreMatch = null,
            hasPrecomputedGenreMatches = true
        )
        val withGuess = manifold1B.queryUnified(
            fft7 = edmFft7,
            deviceCategory = DeviceCategory100M.OVER_EAR_IEM,
            bpm = 128f,
            onsetFlux = 0.52f,
            precomputedAllGenreMatch = genreMatch,
            hasPrecomputedGenreMatches = true
        )
        val eqDiff = (0 until 10).sumOf { abs(withGuess.bands10[it] - withoutGuess.bands10[it]).toDouble() }
        assertTrue(
            "High-confidence acoustic genre guess must blend into 1B manifold EQ (eqDiff=$eqDiff)",
            eqDiff > 0.25
        )

        // Verify SongIqEngine routes high-confidence metadata-free guess into 100M Genre & 236-preset ranking
        val result = engine.synthesizeForTrack(
            track = MediaTrackInfo(title = "", artist = "", album = "", genre = "", packageName = ""),
            effectiveTarget = AudioTarget.WIRED_USB,
            currentProfile = DeviceProfile.defaultFor(AudioTarget.WIRED_USB),
            fft7 = edmFft7,
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            outputKind = ConnectedOutputKind.WIRED_HEADPHONES,
            deviceCategory100M = DeviceCategory100M.OVER_EAR_IEM
        )
        assertNotNull("SongIqEngine should select a 236-library preset for metadata-free audio", result.matchedPresetId)
        assertTrue(
            "SongIqEngine status/genre should reflect high-confidence 100M Genre match: ${result.statusMessage}",
            result.statusMessage.contains("100M Genre") || result.allGenreFamily == genreMatch.genreFamily
        )
    }
}
