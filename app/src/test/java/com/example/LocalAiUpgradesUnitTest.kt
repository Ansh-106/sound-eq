package com.example

import com.example.data.StudioStorageRepository
import com.example.dsp.AbsoluteSoundManifold1B
import com.example.dsp.AllGenreMusicManifold100M
import com.example.dsp.AllGenreMusicManifold100M.MusicGenreFamily
import com.example.dsp.CentroidBankEngine
import com.example.dsp.DeviceAcousticManifold100M
import com.example.dsp.HardwareDspController
import com.example.dsp.InstrumentPositionDecoder
import com.example.dsp.InstrumentPositionDecoder.InstrumentRole
import com.example.dsp.PahariMusicManifold100M
import com.example.dsp.PhoneSpeakerManifold5M
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.MediaTrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalAiUpgradesUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun fletcherMunsonLoudnessContour_boostsQuiet_neutralMid_protectsHighVolumeMicroDriver() {
        // 1. HardwareDspController direct contour helper verification
        val quietSub = HardwareDspController.computeFletcherMunsonOffsetDb(31f, 0.15f, isMicroDriver = true)
        val quietAir = HardwareDspController.computeFletcherMunsonOffsetDb(16000f, 0.15f, isMicroDriver = true)
        val midSub = HardwareDspController.computeFletcherMunsonOffsetDb(31f, 0.60f, isMicroDriver = true)
        val midAir = HardwareDspController.computeFletcherMunsonOffsetDb(16000f, 0.60f, isMicroDriver = true)
        val loudPhoneSub = HardwareDspController.computeFletcherMunsonOffsetDb(31f, 0.96f, isMicroDriver = true)
        val loudStudioSub = HardwareDspController.computeFletcherMunsonOffsetDb(31f, 0.96f, isMicroDriver = false)

        assertTrue("Quiet listening should boost 31 Hz sub-bass (got $quietSub)", quietSub in 1.0f..2.2f)
        assertTrue("Quiet listening should boost 16 kHz air (got $quietAir)", quietAir in 0.6f..1.4f)
        assertEquals("Mid volume (60%) should be strictly 0.0 dB neutral", 0.0f, midSub, 0.001f)
        assertEquals("Mid volume (60%) upper air should be 0.0 dB neutral", 0.0f, midAir, 0.001f)
        assertTrue("High volume (>85%) on micro-driver should pull back sub-bass (got $loudPhoneSub)", loudPhoneSub <= -0.8f)
        assertTrue("Micro-driver high-volume excursion pull-back should be stronger than studio monitor", loudPhoneSub < loudStudioSub)

        // 2. AbsoluteSoundManifold1B end-to-end volume-aware synthesis
        val manifold = AbsoluteSoundManifold1B(tempFolder.newFolder("manifold_1b_vol"))
        try {
            manifold.ensureInitialized()
            assertTrue(manifold.mappedBytes > 0)
            val fft = floatArrayOf(0.95f, 0.90f, 0.85f, 0.92f, 0.88f, 0.85f, 0.80f)
            val quietVec = manifold.queryUnified(
                fft7 = fft,
                deviceCategory = DeviceCategory100M.TWS_EARBUDS,
                appCategory = AbsoluteSoundManifold1B.AppAcousticCategory.MUSIC,
                musicVolumeRatio = 0.12f
            )
            val midVec = manifold.queryUnified(
                fft7 = fft,
                deviceCategory = DeviceCategory100M.TWS_EARBUDS,
                appCategory = AbsoluteSoundManifold1B.AppAcousticCategory.MUSIC,
                musicVolumeRatio = 0.60f
            )
            val loudVec = manifold.queryUnified(
                fft7 = fft,
                deviceCategory = DeviceCategory100M.TWS_EARBUDS,
                appCategory = AbsoluteSoundManifold1B.AppAcousticCategory.MUSIC,
                musicVolumeRatio = 0.96f
            )

            assertTrue("Quiet sub-bass should exceed mid-volume sub-bass", quietVec.bands10[0] > midVec.bands10[0] + 0.8f)
            assertTrue("Quiet 16k air should exceed mid-volume 16k air", quietVec.bands10[9] > midVec.bands10[9] + 0.5f)
            assertTrue("High volume on TWS should pull back sub-bass vs mid volume", loudVec.bands10[0] < midVec.bands10[0] - 0.5f)
            assertTrue("High volume on TWS micro-driver should enable speakerProtection", loudVec.speakerProtection)
            assertTrue("High volume limiter ceiling should be tighter or equal to mid volume", loudVec.limiterCeilingDb <= midVec.limiterCeilingDb)
        } finally {
            manifold.close()
        }
    }

    @Test
    fun deviceAcousticManifold96Seeds_mapsUnder1Mb_andFuzzyMatchesNoisyOemNames() {
        val manifold = DeviceAcousticManifold100M(tempFolder.newFolder("device_100m_v2"))
        try {
            manifold.ensureInitialized()
            assertEquals("DeviceAcousticManifold100M must have exactly 96 measured seeds", 96, DeviceAcousticManifold100M.NUM_SEEDS)
            assertTrue(
                "Mapped bank must stay strictly under 1 MB (got ${manifold.mappedBytes} bytes)",
                manifold.mappedBytes in 500_000 until (1024 * 1024)
            )
            assertEquals("Expected DM11 bank file size", DeviceAcousticManifold100M.EXPECTED_FILE_BYTES, manifold.mappedBytes)

            // Fuzzy/Levenshtein match on noisy/typo OEM Bluetooth device names
            val boultTypo = manifold.matchOnConnect(
                productName = "B0ult BassB0x Q6O",
                outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER
            )
            assertEquals(DeviceCategory100M.PARTY_SPEAKER, boultTypo.category)
            assertTrue(
                "Expected fuzzy match to Boult BassBox Q60 (got ${boultTypo.deviceName})",
                boultTypo.deviceName.contains("Boult", ignoreCase = true) || boultTypo.deviceName.contains("BassBox", ignoreCase = true)
            )

            val moondropTypo = manifold.matchOnConnect(
                productName = "Moondrp Chu 2",
                outputKind = ConnectedOutputKind.WIRED_HEADPHONES
            )
            assertEquals(DeviceCategory100M.OVER_EAR_IEM, moondropTypo.category)
            assertTrue(
                "Expected fuzzy match to Moondrop Chu II (got ${moondropTypo.deviceName})",
                moondropTypo.deviceName.contains("Moondrop", ignoreCase = true)
            )

            val jblTypo = manifold.matchOnConnect(
                productName = "JBL PrtyBox 310",
                outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER
            )
            assertEquals(DeviceCategory100M.PARTY_SPEAKER, jblTypo.category)
            assertTrue(
                "Expected fuzzy match to JBL PartyBox (got ${jblTypo.deviceName})",
                jblTypo.deviceName.contains("JBL", ignoreCase = true)
            )
        } finally {
            manifold.close()
        }
    }

    @Test
    fun allGenreManifold12Families_streamsUnder1Mb_andClassifiesExpandedGenresAndCentroids() {
        val manifold = AllGenreMusicManifold100M(tempFolder.newFolder("all_genre_12"))
        try {
            assertTrue(manifold.ensureInitialized())
            assertEquals("AllGenreMusicManifold100M must expose 12 genre families", 12, MusicGenreFamily.entries.size)
            assertTrue(
                "Streamed AGM2 bank must stay under 1 MB (got ${manifold.mappedBytes} bytes)",
                manifold.mappedBytes in 500_000 until (1024 * 1024)
            )

            // Verify all 6 new explicit genre families route deterministically
            assertEquals(
                MusicGenreFamily.PUNJABI_BHANGRA,
                manifold.resolveGenreManifold(title = "Born to Shine Dhol Mix", artist = "Diljit Dosanjh").genreFamily
            )
            assertEquals(
                MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL,
                manifold.resolveGenreManifold(title = "Hothon Se Chhoo Lo Tum Ghazal", artist = "Jagjit Singh").genreFamily
            )
            assertEquals(
                MusicGenreFamily.JAZZ_SOUL,
                manifold.resolveGenreManifold(title = "So What Saxophone Jazz", artist = "Miles Davis").genreFamily
            )
            assertEquals(
                MusicGenreFamily.LOFI_AMBIENT,
                manifold.resolveGenreManifold(title = "Midnight Rain Beats Study Lo-Fi", artist = "Chillhop").genreFamily
            )
            assertEquals(
                MusicGenreFamily.PODCAST_GAMING_SPEECH,
                manifold.resolveGenreManifold(title = "Episode 42 Engineering Interview Podcast", artist = "Daily Talk Show").genreFamily
            )
            assertEquals(
                MusicGenreFamily.DEVOTIONAL_SUFI_FOLK,
                manifold.resolveGenreManifold(title = "Dam Mast Qalandar Sufi Qawwali", artist = "Nusrat Fateh Ali Khan").genreFamily
            )

            // Metadata-free spectral centroid classification (speech & lo-fi without keywords)
            val speechFft = floatArrayOf(0.06f, 0.14f, 0.58f, 0.92f, 0.62f, 0.18f, 0.08f)
            val speechRes = manifold.resolveGenreManifold(
                title = "Track 09",
                artist = "Unknown",
                bpmEstimate = 90f,
                fft7 = speechFft,
                transientCrestDb = 8.2f
            )
            assertEquals(
                "Metadata-free speech spectrum should classify to PODCAST_GAMING_SPEECH",
                MusicGenreFamily.PODCAST_GAMING_SPEECH,
                speechRes.genreFamily
            )

            val lofiFft = floatArrayOf(0.82f, 0.86f, 0.78f, 0.62f, 0.42f, 0.20f, 0.12f)
            val lofiRes = manifold.resolveGenreManifold(
                title = "Untitled Tape 03",
                artist = "Unknown",
                bpmEstimate = 76f,
                fft7 = lofiFft,
                transientCrestDb = 6.4f
            )
            assertEquals(
                "Metadata-free warm rolled-off spectrum should classify to LOFI_AMBIENT",
                MusicGenreFamily.LOFI_AMBIENT,
                lofiRes.genreFamily
            )
        } finally {
            manifold.close()
        }
    }

    @Test
    fun pitchTrajectorySpatializerAndPerDeviceTasteResidual_glidesAnchorsBlendsAndResets() {
        // Part A: InstrumentPositionDecoder pitch-trajectory glide vs steady-note anchor
        val decoder = InstrumentPositionDecoder()
        val lowMelodyFrame = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 1650f,
            primaryAmplitude = 114,
            bandSpreadBins = 1,
            noiseFloorAmplitude = 1
        )
        var t = 1_000L
        repeat(10) {
            decoder.decodeRawFftZeroAlloc(lowMelodyFrame, 48_000, nowMs = t)
            t += 45L
        }
        assertTrue(
            "Lead melody gate should open on clean 1.65 kHz tone",
            decoder.isRoleGateActive(InstrumentRole.BANSURI_FLUTE_MELODY)
        )
        val anchoredPanBefore = decoder.liveBansuriPanBiasLr
        val anchoredPosBefore = decoder.getEstimatedPosition(InstrumentRole.BANSURI_FLUTE_MELODY)

        // Hold the exact same note for 10 more frames -> must remain strictly anchored (no blind sine-wave drift)
        repeat(10) {
            decoder.decodeRawFftZeroAlloc(lowMelodyFrame, 48_000, nowMs = t)
            t += 45L
        }
        val anchoredPanAfter = decoder.liveBansuriPanBiasLr
        val anchoredPosAfter = decoder.getEstimatedPosition(InstrumentRole.BANSURI_FLUTE_MELODY)
        assertEquals("Steady sustained melody note must not drift", anchoredPanBefore, anchoredPanAfter, 0.02f)
        assertEquals("Steady sustained melody X coordinate must stay anchored", anchoredPosBefore.x, anchoredPosAfter.x, 0.01f)

        // Now move pitch sharply upward to 4.4 kHz -> trajectory should glide smoothly rightward
        val highMelodyFrame = InstrumentPositionDecoder.buildSyntheticVisualizerFftFrame(
            primaryFreqHz = 4400f,
            primaryAmplitude = 116,
            bandSpreadBins = 1,
            noiseFloorAmplitude = 1
        )
        repeat(8) {
            decoder.decodeRawFftZeroAlloc(highMelodyFrame, 48_000, nowMs = t)
            t += 45L
        }
        assertTrue(
            "Upward pitch movement (1.65 -> 4.4 kHz) must glide pan rightward (before=$anchoredPanAfter, after=${decoder.liveBansuriPanBiasLr})",
            decoder.liveBansuriPanBiasLr > anchoredPanAfter + 0.35f
        )

        // Part B: Per-Device Preference Residual Adapter (< 8 KB JSON, clamped EMA, +30% blend, one-tap reset)
        val repo = StudioStorageRepository(tempFolder.newFolder("taste_repo"))
        var res: StudioStorageRepository.DeviceTasteResidual? = null
        // Repeatedly push +5.0 dB sub-bass and +0.80 spatial width to verify strict EMA clamping
        repeat(25) {
            res = StudioStorageRepository.updateResidualEma(
                existing = res,
                bandDiffs = listOf(5.0f, 4.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 2.0f),
                spatialWidthDiff = 0.80f
            )
        }
        val learned = res!!
        assertTrue("Band residual must be clamped <= 2.5 dB", learned.bandDeltas[0] <= StudioStorageRepository.TASTE_BAND_DELTA_MAX_DB + 0.001f)
        assertTrue("Band residual should learn strong positive sub-bass preference", learned.bandDeltas[0] >= 2.0f)
        assertTrue("Spatial width residual must be clamped <= 0.25f", learned.spatialWidthDelta <= StudioStorageRepository.TASTE_WIDTH_DELTA_MAX + 0.001f)
        assertTrue("Spatial width residual should learn positive preference", learned.spatialWidthDelta >= 0.20f)

        repo.saveTasteResiduals(mapOf("sony wf-1000xm5" to learned))
        assertTrue("Persisted taste JSON must stay strictly < 8 KB", repo.tasteResidualsFileBytes() in 1L..StudioStorageRepository.MAX_TASTE_RESIDUAL_BYTES.toLong())
        val reloaded = repo.loadTasteResiduals()["sony wf-1000xm5"]!!
        assertEquals(learned.sampleCount, reloaded.sampleCount)
        assertEquals(learned.bandDeltas[0], reloaded.bandDeltas[0], 0.02f)

        // Verify +30% blend inside SongIqEngine and zero effect after reset (null)
        val bankEngine = CentroidBankEngine(tempFolder.newFolder("taste_banks"))
        val phoneManifold = PhoneSpeakerManifold5M(tempFolder.newFolder("taste_phone"))
        val absoluteManifold = AbsoluteSoundManifold1B(tempFolder.newFolder("taste_1b"))
        val pahariManifold = PahariMusicManifold100M(tempFolder.newFolder("taste_pahari"))
        val allGenreManifold = AllGenreMusicManifold100M(tempFolder.newFolder("taste_genre"))
        try {
            val engine = SongIqEngine(bankEngine, phoneManifold, pahariManifold, allGenreManifold, absoluteManifold)
            val track = MediaTrackInfo(title = "Studio Reference Track", artist = "Test Artist", isPlaying = true)
            val profile = DeviceProfile.defaultForKind(ConnectedOutputKind.BLUETOOTH_HEADPHONES, "Sony WF-1000XM5")
            val fft = floatArrayOf(0.9f, 0.9f, 0.85f, 0.95f, 0.9f, 0.85f, 0.8f)

            val baseline = engine.synthesizeForTrack(
                track = track,
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = profile,
                fft7 = fft,
                userOverrodeMaster = false,
                userOverrodeBeta = false,
                learnedTasteResidual = null
            )
            val personalized = engine.synthesizeForTrack(
                track = track,
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = profile,
                fft7 = fft,
                userOverrodeMaster = false,
                userOverrodeBeta = false,
                learnedTasteResidual = reloaded
            )

            assertTrue(
                "Learned sub-bass residual (+30% blend) should lift 31 Hz recommendation (base=${baseline.bands[0]}, personalized=${personalized.bands[0]})",
                personalized.bands[0] > baseline.bands[0] + 0.4f
            )
            assertTrue(
                "Learned spatial width residual (+30% blend) should widen stage (base=${baseline.spatialWidth}, personalized=${personalized.spatialWidth})",
                personalized.spatialWidth > baseline.spatialWidth + 0.03f
            )

            // Verify reset (empty map saved) removes learned taste cleanly
            repo.saveTasteResiduals(emptyMap())
            assertFalse(repo.loadTasteResiduals().containsKey("sony wf-1000xm5"))
        } finally {
            bankEngine.close()
            phoneManifold.close()
            absoluteManifold.close()
            pahariManifold.close()
            allGenreManifold.close()
        }
    }
}
