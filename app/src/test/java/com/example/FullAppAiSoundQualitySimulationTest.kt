package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.dsp.AllGenreMusicManifold100M
import com.example.dsp.DeviceMediaAgent
import com.example.dsp.HardwareDspController
import com.example.dsp.InstrumentPositionDecoder
import com.example.dsp.PresetLibraryAiIntelligence
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DetectedOutputDevice
import com.example.model.EqMode
import com.example.model.IndustryPresetCatalog
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import com.example.model.SpeakerNode
import com.example.model.WorldGenrePresetLibrary
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.math.abs

/**
 * End-to-End 10-Song Multi-App AI & Sound Quality Simulation Suite.
 *
 * Simulates playing 10 diverse songs across YouTube, YouTube Music, Spotify, and Local Media Player,
 * verifying:
 * 1. Genre detection & anti-flicker hysteresis ([AllGenreMusicManifold100M.GenreHysteresisTracker]) +
 *    236-preset intelligent selection ([PresetLibraryAiIntelligence]).
 * 2. Full app AI adaptation across 10-Band, 15-Band, PEQ, Master/Beta DSP, Industry Rack,
 *    3D Spatial (HRTF, XTC, Width, Depth, Room, De-Harsh), [FLOW] 360° motion, and Sound Separation.
 * 3. Lock & safety integrity (locked 10-band, locked 15-band, locked PEQ band, locked Preamp,
 *    Pin-ON enhancers, muted 0% [FLOW] node, and Master AI Access = OFF freeze).
 * 4. Acoustic quality & safety across BLUETOOTH_EARBUDS, BLUETOOTH_SPEAKER ("Boult BassBox Q60"),
 *    PHONE_SPEAKER, and CAR_AUDIO at 20% (Low), 60% (Mid), and 95% (High) volume.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FullAppAiSoundQualitySimulationTest {

    data class SimulatedSongSpec(
        val index: Int,
        val label: String,
        val packageName: String,
        val title: String,
        val artist: String,
        val album: String,
        val explicitGenreTag: String,
        val fft7: FloatArray,
        val bpm: Float,
        val denseMix: Boolean,
        val expectedSongTypes: Set<PresetLibraryAiIntelligence.SongType>
    )

    private val tenSongs = listOf(
        SimulatedSongSpec(
            index = 1,
            label = "1. Pahari Nati (YouTube, blank genre)",
            packageName = "com.google.android.youtube",
            title = "Rohru Jana Meri Aamiye Pahari Nati",
            artist = "Kuldeep Sharma",
            album = "Himachali Folk Hits",
            explicitGenreTag = "",
            fft7 = floatArrayOf(1.12f, 1.34f, 0.92f, 1.24f, 1.28f, 1.18f, 1.10f),
            bpm = 114f,
            denseMix = true,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.INDIAN_FOLK_PAHARI,
                PresetLibraryAiIntelligence.SongType.WORLD_TRADITIONAL
            )
        ),
        SimulatedSongSpec(
            index = 2,
            label = "2. Punjabi / Bhangra (Spotify, blank genre)",
            packageName = "com.spotify.music",
            title = "Bhangra Dhol Tumbi Beats",
            artist = "Diljit Dosanjh",
            album = "Punjabi Anthems",
            explicitGenreTag = "",
            fft7 = floatArrayOf(1.36f, 1.48f, 0.90f, 1.16f, 1.14f, 1.12f, 1.05f),
            bpm = 106f,
            denseMix = true,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.BOLLYWOOD_DESI_POP,
                PresetLibraryAiIntelligence.SongType.INDIAN_FOLK_PAHARI,
                PresetLibraryAiIntelligence.SongType.HIPHOP_TRAP_RNB
            )
        ),
        SimulatedSongSpec(
            index = 3,
            label = "3. Bollywood / Indian Pop (YouTube Music, blank genre)",
            packageName = "com.google.android.apps.youtube.music",
            title = "Kesariya Bollywood Romantic Mix",
            artist = "Arijit Singh",
            album = "Hindi Pop Classics",
            explicitGenreTag = "",
            fft7 = floatArrayOf(1.06f, 1.12f, 0.96f, 1.28f, 1.24f, 1.10f, 1.08f),
            bpm = 112f,
            denseMix = false,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.BOLLYWOOD_DESI_POP,
                PresetLibraryAiIntelligence.SongType.POP_MODERN_VOCAL
            )
        ),
        SimulatedSongSpec(
            index = 4,
            label = "4. Hip-Hop / Trap (Spotify, blank genre)",
            packageName = "com.spotify.music",
            title = "808 Trap Sub Bass Cypher",
            artist = "Metro Boomin",
            album = "Trap Vault",
            explicitGenreTag = "",
            fft7 = floatArrayOf(1.62f, 1.44f, 0.84f, 1.14f, 1.12f, 1.16f, 1.18f),
            bpm = 140f,
            denseMix = false,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.HIPHOP_TRAP_RNB,
                PresetLibraryAiIntelligence.SongType.ELECTRONIC_EDM_CLUB
            )
        ),
        SimulatedSongSpec(
            index = 5,
            label = "5. EDM / Electronic (YouTube, blank genre)",
            packageName = "com.google.android.youtube",
            title = "Mainstage EDM Festival Synth Drop",
            artist = "Martin Garrix",
            album = "Club Electronic",
            explicitGenreTag = "",
            fft7 = floatArrayOf(1.58f, 1.50f, 0.88f, 1.04f, 1.18f, 1.32f, 1.36f),
            bpm = 128f,
            denseMix = true,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.ELECTRONIC_EDM_CLUB
            )
        ),
        SimulatedSongSpec(
            index = 6,
            label = "6. Rock / Metal (Local Player, explicit Rock genre)",
            packageName = "com.maxmpz.audioplayer",
            title = "Master Of Riff Live Stage",
            artist = "Arena Band",
            album = "Stadium Tour",
            explicitGenreTag = "Rock",
            fft7 = floatArrayOf(1.14f, 1.26f, 1.04f, 1.22f, 1.34f, 1.24f, 1.12f),
            bpm = 134f,
            denseMix = true,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.ROCK_METAL_PUNK
            )
        ),
        SimulatedSongSpec(
            index = 7,
            label = "7. Indian Classical / Ghazal (YouTube Music)",
            packageName = "com.google.android.apps.youtube.music",
            title = "Raag Yaman Sitar Tabla Ghazal Mehfil",
            artist = "Ustad Zakir Hussain",
            album = "Classical Darbar",
            explicitGenreTag = "",
            fft7 = floatArrayOf(0.78f, 0.92f, 1.02f, 1.26f, 1.22f, 1.14f, 1.16f),
            bpm = 86f,
            denseMix = false,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.CLASSICAL_ORCHESTRAL,
                PresetLibraryAiIntelligence.SongType.WORLD_TRADITIONAL,
                PresetLibraryAiIntelligence.SongType.INDIAN_FOLK_PAHARI,
                PresetLibraryAiIntelligence.SongType.ACOUSTIC_BALLAD_CHILL
            )
        ),
        SimulatedSongSpec(
            index = 8,
            label = "8. Lo-Fi / Ambient (Spotify)",
            packageName = "com.spotify.music",
            title = "Late Night Lo-Fi Chillhop Study Beats",
            artist = "ChilledCow",
            album = "Ambient Tape",
            explicitGenreTag = "",
            fft7 = floatArrayOf(1.10f, 1.16f, 1.12f, 0.96f, 0.84f, 0.72f, 0.66f),
            bpm = 78f,
            denseMix = false,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.ACOUSTIC_BALLAD_CHILL,
                PresetLibraryAiIntelligence.SongType.HIPHOP_TRAP_RNB,
                PresetLibraryAiIntelligence.SongType.JAZZ_BLUES_SOUL
            )
        ),
        SimulatedSongSpec(
            index = 9,
            label = "9. Jazz / Acoustic Live (Local Player, explicit Jazz genre)",
            packageName = "com.maxmpz.audioplayer",
            title = "Blue Note Quartet Upright Bass Sax",
            artist = "Miles Trio",
            album = "Live At Village Vanguard",
            explicitGenreTag = "Jazz",
            fft7 = floatArrayOf(0.92f, 1.08f, 1.06f, 1.20f, 1.16f, 1.10f, 1.14f),
            bpm = 96f,
            denseMix = false,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.JAZZ_BLUES_SOUL,
                PresetLibraryAiIntelligence.SongType.ACOUSTIC_BALLAD_CHILL
            )
        ),
        SimulatedSongSpec(
            index = 10,
            label = "10. Podcast / Gaming Speech (YouTube)",
            packageName = "com.google.android.youtube",
            title = "Tech Talk Daily Podcast Interview Episode 108",
            artist = "Lex & Host",
            album = "Spoken Dialogue Series",
            explicitGenreTag = "",
            fft7 = floatArrayOf(0.42f, 0.48f, 0.88f, 1.32f, 1.26f, 0.74f, 0.56f),
            bpm = 90f,
            denseMix = false,
            expectedSongTypes = setOf(
                PresetLibraryAiIntelligence.SongType.SPEECH_PODCAST
            )
        )
    )

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        StudioEqPipeline.initializeManifoldsOffMain(app)
        StudioAudioRuntime.updateServiceRunning(true)
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateUiForeground(true)
        StudioAudioRuntime.hardwareDsp.currentMusicVolumeRatio = 0.60f
    }

    @Test
    fun simulate10DiverseSongs_verifyAllAiSettingsPresetSelectionAndHysteresis() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        val songIq = StudioAudioRuntime.getSongIqEngine(app)
        val all236Ids = IndustryPresetCatalog.builtInPresets.filter { it.id != "auto" }.map { it.id }.toSet()
        assertEquals("Catalog must contain all 236 selectable presets", 236, all236Ids.size)

        vm.setAiAccessEnabled(true)
        vm.selectTarget(AudioTarget.BLUETOOTH)

        val chosenPresetTitles = mutableSetOf<String>()
        val chosenGenreFamilies = mutableSetOf<String>()
        val summaryRows = mutableListOf<String>()

        var simClockMs = 100_000L
        for (song in tenSongs) {
            val track = MediaTrackInfo(
                title = song.title,
                artist = song.artist,
                album = song.album,
                genre = song.explicitGenreTag,
                packageName = song.packageName,
                isPlaying = true
            )

            // 1. Verify GenreHysteresisTracker locks cleanly without flickering even if 1 transient noisy FFT frame arrives
            val genreEnrichedTitle = buildString {
                if (track.genre.isNotBlank()) append(track.genre).append(' ')
                if (track.title.isNotBlank()) append(track.title).append(' ')
                if (track.album.isNotBlank()) append(track.album)
            }.trim()
            songIq.allGenreManifold.resetGenreHysteresis("$genreEnrichedTitle|${track.artist}")

            val firstLock = songIq.allGenreManifold.resolveGenreManifold(
                title = genreEnrichedTitle,
                artist = track.artist,
                album = track.album,
                packageName = track.packageName,
                bpmEstimate = song.bpm,
                target = AudioTarget.BLUETOOTH,
                fft7 = song.fft7,
                useHysteresis = true,
                nowMs = simClockMs
            )
            // Feed a momentary noisy frame 800 ms later on the same track (within 6000 ms hold cooldown) -> must NOT flicker
            val noisyCandidate = if (firstLock.genreFamily == AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ) {
                AllGenreMusicManifold100M.MusicGenreFamily.ELECTRONIC_EDM
            } else {
                AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ
            }
            val afterNoisyFrame = songIq.allGenreManifold.genreHysteresis.observe(
                candidate = noisyCandidate,
                confidence = 0.79f,
                isExplicit = false,
                nowMs = simClockMs + 800L,
                trackKey = "$genreEnrichedTitle|${track.artist}"
            )
            assertEquals(
                "GenreHysteresisTracker must hold locked genre without flickering on song ${song.label}",
                firstLock.genreFamily,
                afterNoisyFrame.first
            )

            // 2. Synthesize full AI adaptation via SongIqEngine & apply through ViewModel
            StudioAudioRuntime.updateTrack(track)
            vm.handleLiveSpectrumFrame(song.fft7, simClockMs + 1_500L)
            val adaptation = songIq.synthesizeForTrack(
                track = track,
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = vm.uiState.value.profile,
                fft7 = song.fft7,
                sensitivity = vm.uiState.value.midShiftSensitivity,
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
                aiAllowsPeq = true,
                userPresets = emptyList(),
                outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
            )
            vm.applySmartAuto()

            assertNotNull("Matched preset ID must be non-null for ${song.label}", adaptation.matchedPresetId)
            assertTrue(
                "Matched preset '${adaptation.matchedPresetId}' must belong to the 236-preset catalog for ${song.label}",
                all236Ids.contains(adaptation.matchedPresetId)
            )
            assertTrue(
                "Detected SongType ${adaptation.detectedSongType} must match expected family for ${song.label}",
                song.expectedSongTypes.contains(adaptation.detectedSongType)
            )

            // Verify 10-band, 15-band, and PEQ curves are finite, bounded, and ascending
            assertEquals(10, adaptation.bands.size)
            assertTrue(adaptation.bands.all { it.isFinite() && it in -12.0f..12.0f })
            val bands15 = adaptation.bands15 ?: emptyList()
            assertEquals(15, bands15.size)
            assertTrue(bands15.all { it.isFinite() && it in -12.0f..12.0f })
            val peq = adaptation.peqBands ?: emptyList()
            assertTrue(peq.size in 10..15)
            for (i in 1 until peq.size) {
                assertTrue(
                    "PEQ center frequencies must be strictly ascending on ${song.label}",
                    peq[i].centerHz > peq[i - 1].centerHz
                )
            }

            // Verify True-Peak Limiter & Preamp safety
            assertTrue(adaptation.truePeakLimiterEnabled)
            assertTrue(adaptation.limiterCeilingDb in -2.0f..-0.1f)
            assertTrue(adaptation.preampDb in -2.0f..0.0f)

            // Verify [FLOW] 13 speakers remain connected with active percentages
            assertEquals(13, adaptation.customRoute.size)
            assertTrue(adaptation.speakerNodePercentages.values.all { it in 0..100 })

            val detectedGenreLabel = adaptation.pahariSubGenre?.label
                ?: adaptation.allGenreFamily?.displayName
                ?: adaptation.detectedSongType.label
            chosenPresetTitles.add(adaptation.matchedPresetTitle ?: "Unknown")
            chosenGenreFamilies.add(detectedGenreLabel)

            summaryRows.add(
                String.format(
                    Locale.US,
                    "| %2d | %-42s | %-28s | %-32s | %-18s | %-16s |",
                    song.index,
                    song.label.take(42),
                    detectedGenreLabel.take(28),
                    (adaptation.matchedPresetTitle ?: "-").take(32),
                    adaptation.masterDsp.label.take(18),
                    adaptation.recommendedSeparationMode.label.take(16)
                )
            )
            simClockMs += 15_000L
        }

        println("\n=== 10-SONG AI SIMULATION SUMMARY TABLE ===")
        println("| #  | Simulated Song & App                       | Detected Genre               | Chosen 236 Preset                | Master DSP         | Separation Mode  |")
        println("|----|--------------------------------------------|------------------------------|----------------------------------|--------------------|------------------|")
        summaryRows.forEach { println(it) }
        println("===========================================\n")

        assertTrue(
            "AI must select diverse presets across the 10 distinct songs (selected ${chosenPresetTitles.size}: $chosenPresetTitles)",
            chosenPresetTitles.size >= 6
        )
        assertTrue(
            "AI must detect diverse genre families across the 10 distinct songs (detected ${chosenGenreFamilies.size}: $chosenGenreFamilies)",
            chosenGenreFamilies.size >= 6
        )
    }

    @Test
    fun simulate10Songs_verifyManualLocksPinOnMutedFlowNodeAndMasterAiOffFreeze() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)

        vm.setAiAccessEnabled(true)
        vm.selectTarget(AudioTarget.BLUETOOTH)

        // 1. Lock 10-band index 3 = -4.5 dB, 15-band index 4 = -3.8 dB, Preamp = -1.7 dB
        vm.setEqMode(EqMode.TEN_BAND)
        vm.setBandGain(3, -4.5f)
        vm.setEqMode(EqMode.FIFTEEN_BAND)
        vm.setBandGain15(4, -3.8f)
        vm.setPreamp(-1.7f)

        // 2. Lock 1 PEQ band (bandIndex 2: centerHz = 160 Hz, gainDb = +4.1 dB, Q = 2.40)
        vm.setEqMode(EqMode.PARAMETRIC)
        vm.updatePeqBand(bandIndex = 2, centerHz = 160, gainDb = 4.1f, q = 2.40f)

        // 3. Pin-ON Bass Boost enhancer & mute [FLOW] SR node to 0%
        if (vm.uiState.value.profile.bassBoost && !vm.uiState.value.userPinnedBassBoost) {
            vm.toggleBassBoost() // Turn OFF first so next toggle pins it ON explicitly
        }
        if (!vm.uiState.value.profile.bassBoost) {
            vm.toggleBassBoost()
        }
        assertTrue(vm.uiState.value.userPinnedBassBoost)
        if (vm.uiState.value.profile.customRoute.contains(SpeakerNode.SR.key)) {
            vm.toggleCustomRouteNode(SpeakerNode.SR.key) // Turns SR OFF (0% and locked)
        }
        assertEquals(0, vm.uiState.value.profile.speakerNodePercentages[SpeakerNode.SR.key])
        assertTrue(vm.uiState.value.lockedFlowNodes.contains(SpeakerNode.SR.key))

        // 4. Switch through all 10 songs with live AI adaptation active (keeping manual locks in place)
        var clockMs = 200_000L
        for (song in tenSongs) {
            val track = MediaTrackInfo(
                title = song.title,
                artist = song.artist,
                album = song.album,
                genre = song.explicitGenreTag,
                packageName = song.packageName,
                isPlaying = true
            )
            StudioAudioRuntime.updateTrack(track)
            vm.handleLiveSpectrumFrame(song.fft7, clockMs)
            vm.generateSongIqEq(silentSnackbar = true)

            val p = vm.uiState.value.profile
            // Verify locked 10-band index 3, locked 15-band index 4, locked PEQ band 2, locked Preamp, Pin-ON BassBoost, and muted SR (0%) NEVER get overwritten
            val peqBand2 = p.peqBands[2]
            assertEquals("Locked PEQ band 2 centerHz must remain 160 Hz on ${song.label}", 160, peqBand2.centerHz)
            assertEquals("Locked PEQ band 2 gainDb must remain +4.1 dB on ${song.label}", 4.1f, peqBand2.gainDb, 0.05f)
            assertEquals("Locked PEQ band 2 Q must remain 2.40 on ${song.label}", 2.40f, peqBand2.q, 0.05f)
            assertEquals("Locked Preamp must remain -1.7 dB on ${song.label}", -1.7f, p.preampDb, 0.01f)
            assertTrue("Pin-ON Bass Boost must remain ON on ${song.label}", p.bassBoost)
            assertEquals("Muted SR node must remain 0% on ${song.label}", 0, p.speakerNodePercentages[SpeakerNode.SR.key])

            // Also verify in TEN_BAND mode that locked 10-band index 3 (-4.5 dB) is preserved
            vm.setEqMode(EqMode.TEN_BAND)
            vm.generateSongIqEq(silentSnackbar = true)
            assertEquals(
                "Locked 10-band index 3 must remain -4.5 dB on ${song.label}",
                -4.5f,
                vm.uiState.value.profile.bands[3],
                0.05f
            )
            vm.setEqMode(EqMode.PARAMETRIC)
            clockMs += 10_000L
        }

        // 5. Turn Master AI Access = OFF -> verify all EQ, DSP, [FLOW], preset, and decoded instrument weights freeze immediately
        vm.setAiAccessEnabled(false)
        assertFalse(vm.uiState.value.aiAccessEnabled)

        val frozenProfile = vm.uiState.value.profile
        val frozenPreset = vm.uiState.value.activeMatchedPresetTitle
        val dsp = StudioAudioRuntime.hardwareDsp
        dsp.updateDecodedInstrumentWeightsZeroAlloc(
            decoder = StudioAudioRuntime.instrumentDecoder,
            aiAccessEnabled = false,
            soundSeparationEnabled = true
        )

        for (song in tenSongs) {
            StudioAudioRuntime.updateTrack(
                MediaTrackInfo(
                    title = song.title,
                    artist = song.artist,
                    album = song.album,
                    genre = song.explicitGenreTag,
                    packageName = song.packageName,
                    isPlaying = true
                )
            )
            vm.handleLiveSpectrumFrame(song.fft7, clockMs)
            vm.generateSongIqEq(silentSnackbar = true)
            assertEquals("Master AI OFF must freeze EQ bands", frozenProfile.bands, vm.uiState.value.profile.bands)
            assertEquals("Master AI OFF must freeze Master DSP", frozenProfile.masterDsp, vm.uiState.value.profile.masterDsp)
            assertEquals("Master AI OFF must freeze active preset", frozenPreset, vm.uiState.value.activeMatchedPresetTitle)
            clockMs += 5_000L
        }
    }

    @Test
    fun simulate10Songs_across4OutputDevicesAnd3Volumes_verifyZeroClippingSoundSeparationAndFletcherMunson() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val songIq = StudioAudioRuntime.getSongIqEngine(app)
        val dsp = HardwareDspController()

        data class DeviceSimConfig(
            val label: String,
            val target: AudioTarget,
            val kind: ConnectedOutputKind,
            val deviceName: String,
            val isBluetoothEarbuds: Boolean,
            val isCarAudio: Boolean
        )

        val devices = listOf(
            DeviceSimConfig(
                label = "BLUETOOTH_EARBUDS",
                target = AudioTarget.BLUETOOTH,
                kind = ConnectedOutputKind.BLUETOOTH_HEADPHONES,
                deviceName = "Galaxy Buds2 Pro TWS",
                isBluetoothEarbuds = true,
                isCarAudio = false
            ),
            DeviceSimConfig(
                label = "BLUETOOTH_SPEAKER (Boult BassBox Q60)",
                target = AudioTarget.BLUETOOTH,
                kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                deviceName = "Boult BassBox Q60",
                isBluetoothEarbuds = false,
                isCarAudio = false
            ),
            DeviceSimConfig(
                label = "PHONE_SPEAKER",
                target = AudioTarget.PHONE_SPEAKER,
                kind = ConnectedOutputKind.PHONE_SPEAKER,
                deviceName = "Phone Internal Stereo Speakers",
                isBluetoothEarbuds = false,
                isCarAudio = false
            ),
            DeviceSimConfig(
                label = "CAR_AUDIO",
                target = AudioTarget.BLUETOOTH,
                kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                deviceName = "Car Audio Handsfree System",
                isBluetoothEarbuds = false,
                isCarAudio = true
            )
        )

        val volumeLevels = listOf(0.20f, 0.60f, 0.95f)

        Runtime.getRuntime().gc()
        val beforeHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()

        // Verify Boult BassBox Q60 classification in DeviceMediaAgent
        val boultClassified = DeviceMediaAgent.classifyDevice(
            DetectedOutputDevice(
                target = AudioTarget.BLUETOOTH,
                kind = ConnectedOutputKind.BLUETOOTH_SPEAKER,
                deviceName = "Boult BassBox Q60"
            )
        )
        assertEquals(ConnectedOutputKind.BLUETOOTH_SPEAKER, boultClassified.outputKind)

        for (device in devices) {
            dsp.isBluetoothEarbudsRoute = device.isBluetoothEarbuds
            dsp.isCarAudioRoute = device.isCarAudio
            val isMicroDriver = device.target == AudioTarget.PHONE_SPEAKER || device.isBluetoothEarbuds

            for (song in tenSongs) {
                val track = MediaTrackInfo(
                    title = song.title,
                    artist = song.artist,
                    album = song.album,
                    genre = song.explicitGenreTag,
                    packageName = song.packageName,
                    isPlaying = true
                )
                val baseProfile = com.example.model.DeviceProfile.defaultForKind(device.kind, device.deviceName)
                val adapted = songIq.synthesizeForTrack(
                    track = track,
                    effectiveTarget = device.target,
                    currentProfile = baseProfile,
                    fft7 = song.fft7,
                    sensitivity = com.example.model.MidShiftSensitivity.NORMAL,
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
                    aiAllowsPeq = true,
                    userPresets = emptyList(),
                    outputKind = device.kind
                )

                val activeProfile = baseProfile.copy(
                    bands = adapted.bands,
                    bands15 = adapted.bands15 ?: baseProfile.bands15,
                    peqBands = adapted.peqBands ?: baseProfile.peqBands,
                    preampDb = adapted.preampDb,
                    masterDsp = adapted.masterDsp,
                    betaDsp = adapted.betaDsp,
                    spatialMode = adapted.spatialMode,
                    spatialWidth = adapted.spatialWidth,
                    spatialDepth = adapted.spatialDepth,
                    spatialRoomSize = adapted.spatialRoomSize,
                    soundSeparationEnabled = true,
                    soundSeparationMode = SoundSeparationMode.AUTO_AI,
                    resolvedAutoSeparationMode = adapted.recommendedSeparationMode,
                    truePeakLimiterEnabled = adapted.truePeakLimiterEnabled,
                    limiterCeilingDb = adapted.limiterCeilingDb,
                    speakerPositions = adapted.speakerPositions,
                    speakerNodePercentages = adapted.speakerNodePercentages,
                    speakerNodeGains = adapted.speakerNodeGains
                )

                // Set dense mix vs normal mix state on HardwareDspController
                dsp.setDecodedDenseMixStateForTest(
                    polyphonicDensity = if (song.denseMix) 0.78f else 0.35f,
                    melodyWeight = 0.72f,
                    percussionWeight = 0.68f,
                    padsWeight = if (song.denseMix) 0.42f else 0.18f,
                    vocalWeight = 0.74f,
                    kickWeight = 0.70f,
                    melodyPanBiasLr = 0.55f,
                    percussionPanBiasLr = -0.52f
                )

                for (vol in volumeLevels) {
                    dsp.currentMusicVolumeRatio = vol
                    dsp.applyProfile(
                        profile = activeProfile,
                        effectiveTarget = device.target,
                        bypass = false,
                        clippingGuard = true,
                        loudnessMatchedBypass = true
                    )

                    val contextDesc = "${song.label} on ${device.label} @ ${(vol * 100).toInt()}% vol"

                    // 1. Pre-limiter safe headroom & zero clipping
                    val safeHeadroomDb = dsp.computeSafePreLimiterHeadroomDb(
                        rawPreampDb = activeProfile.preampDb,
                        profile = activeProfile,
                        effectiveTarget = device.target,
                        clippingGuard = true
                    )
                    assertTrue(
                        "Pre-limiter headroom must be <= -2.2 dB when Sound Separation is ON ($contextDesc, got $safeHeadroomDb dB)",
                        safeHeadroomDb <= -2.20f + 0.001f
                    )
                    if (vol >= 0.95f) {
                        val expectedHighCap = if (isMicroDriver) -2.86f else -2.60f
                        assertTrue(
                            "High volume (95%) must tighten pre-limiter headroom <= $expectedHighCap dB ($contextDesc, got $safeHeadroomDb dB)",
                            safeHeadroomDb <= expectedHighCap + 0.05f
                        )
                    }

                    // 2. Verify Pre-EQ bands contain zero NaN/Infinity and stay within [-12..+12 dB]
                    val preBands = dsp.buildEffectivePreEqBands(activeProfile, device.target)
                    assertTrue(
                        "All Pre-EQ bands must be finite and within [-12, +12] dB ($contextDesc)",
                        preBands.all { (fc, g) -> fc.isFinite() && g.isFinite() && g in -12.0f..12.0f }
                    )

                    // 3. Verify Post-EQ Sound Separation across Left (ch 0) and Right (ch 1)
                    val (postL, postR) = dsp.computeSeparatedChannelPostEq(
                        profile = activeProfile,
                        effectiveTarget = device.target,
                        masterX = 0.58f,
                        masterY = 0.44f
                    )
                    assertEquals(8, postL.size)
                    assertEquals(8, postR.size)
                    for (b in 0 until 8) {
                        assertTrue("Post-EQ Left[$b] must be finite and in [-6, +6] dB ($contextDesc)", postL[b].isFinite() && postL[b] in -6.0f..6.0f)
                        assertTrue("Post-EQ Right[$b] must be finite and in [-6, +6] dB ($contextDesc)", postR[b].isFinite() && postR[b] in -6.0f..6.0f)
                    }

                    // (a) Vocals (Band 3: 360–1100 Hz) stay dead-center (L == R) with positive vocal anchor (zero hollowing)
                    assertEquals(
                        "Vocal core Band 3 (360-1100 Hz) must stay dead-center L == R ($contextDesc)",
                        postL[3],
                        postR[3],
                        0.001f
                    )
                    assertTrue(
                        "Vocal core anchor must be positive (>= +1.1 dB) with zero hollowing ($contextDesc, got ${ dsp.lastAppliedVocalCenterAnchorDb } dB)",
                        dsp.lastAppliedVocalCenterAnchorDb >= 1.10f
                    )

                    // (b) Mud pocket (Band 2: 220–360 Hz) carves cleanly (-2.0 dB normal, -2.6 dB dense mix, <= -3.0 dB on PHONE_SPEAKER)
                    assertEquals(postL[2], postR[2], 0.001f)
                    val expectedMudDb = when {
                        device.target == AudioTarget.PHONE_SPEAKER && song.denseMix -> -3.60f
                        device.target == AudioTarget.PHONE_SPEAKER -> -3.20f
                        song.denseMix -> -2.60f
                        else -> -2.00f
                    }
                    assertEquals(
                        "Mud carve pocket (220-360 Hz) must equal $expectedMudDb dB ($contextDesc)",
                        expectedMudDb,
                        dsp.lastAppliedMudCarveDb,
                        0.02f
                    )

                    // (c) Melody (Band 4: 1.1–2.8 kHz & Band 5: 2.8–5.5 kHz) pans in ONE aligned L/R direction,
                    //     and Air/Percussion (Band 6: 5.5–10 kHz & Band 7: 10–20 kHz) tilts OPPOSITE without center collapse
                    val melodyDelta4 = postR[4] - postL[4]
                    val melodyDelta5 = postR[5] - postL[5]
                    val airDelta6 = postR[6] - postL[6]
                    val airDelta7 = postR[7] - postL[7]
                    assertTrue(
                        "Band 4 and Band 5 melody must pan in the exact same L/R direction ($contextDesc: d4=$melodyDelta4, d5=$melodyDelta5)",
                        melodyDelta4 * melodyDelta5 > 0.05f
                    )
                    assertTrue(
                        "Band 6 percussion/air must tilt opposite to Band 4/5 melody ($contextDesc: d4=$melodyDelta4, d6=$airDelta6)",
                        melodyDelta4 * airDelta6 < -0.05f
                    )
                    assertTrue(
                        "Band 7 shimmer/air must tilt in the same direction as Band 6 percussion ($contextDesc: d6=$airDelta6, d7=$airDelta7)",
                        airDelta6 * airDelta7 > 0.02f
                    )

                    // (d) Phone Speaker sub-bass excursion protection (< 120 Hz Band 0 cut -3.5 dB, L == R)
                    assertEquals(postL[0], postR[0], 0.001f)
                    if (device.target == AudioTarget.PHONE_SPEAKER) {
                        assertEquals(
                            "PHONE_SPEAKER Band 0 (< 120 Hz) sub-bass anchor must cut -3.5 dB ($contextDesc)",
                            -3.50f,
                            dsp.lastAppliedBassSubAnchorDb,
                            0.02f
                        )
                    } else {
                        assertTrue(
                            "Full-range/headphone Band 0 (< 120 Hz) sub-bass anchor must be positive ($contextDesc)",
                            dsp.lastAppliedBassSubAnchorDb >= 1.50f
                        )
                    }
                }

                // 4. Verify Fletcher-Munson equal-loudness contour at 20% (Low), 60% (Mid), and 95% (High)
                val lowSubOffset = HardwareDspController.computeFletcherMunsonOffsetDb(32f, 0.20f, isMicroDriver)
                val lowAirOffset = HardwareDspController.computeFletcherMunsonOffsetDb(14000f, 0.20f, isMicroDriver)
                val midSubOffset = HardwareDspController.computeFletcherMunsonOffsetDb(32f, 0.60f, isMicroDriver)
                val highSubOffset = HardwareDspController.computeFletcherMunsonOffsetDb(32f, 0.95f, isMicroDriver)
                assertTrue("Low volume (20%) must boost sub-bass fullness > 0.8 dB", lowSubOffset > 0.80f)
                assertTrue("Low volume (20%) must boost upper air > 0.5 dB", lowAirOffset > 0.50f)
                assertEquals("Mid volume (60%) must have 0.0 dB Fletcher-Munson offset", 0.0f, midSubOffset, 0.001f)
                assertTrue("High volume (95%) must pull back sub-bass excursion < -0.7 dB", highSubOffset < -0.70f)
                if (isMicroDriver) {
                    val fullRangeHighSub = HardwareDspController.computeFletcherMunsonOffsetDb(32f, 0.95f, false)
                    assertTrue(
                        "Micro-driver (${device.label}) must apply stronger high-volume sub excursion pullback than full-range speaker",
                        highSubOffset < fullRangeHighSub - 1.0f
                    )
                }
            }
        }

        // 5. Verify LUT bank sizes (< 1 MB each) & JVM heap growth (< 25 MB across all 120 song/device/volume passes)
        assertTrue(
            "100M All-Genre manifold bank must remain < 1 MB (was ${songIq.allGenreManifold.mappedBytes} bytes)",
            songIq.allGenreManifold.mappedBytes in 1..(1024 * 1024)
        )
        assertTrue(
            "100M Pahari manifold bank must remain < 1 MB (was ${songIq.pahariManifold.mappedBytes} bytes)",
            songIq.pahariManifold.mappedBytes in 1..(1024 * 1024)
        )

        StudioAudioRuntime.clearLiveMeters()
        Runtime.getRuntime().gc()
        val afterHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        val deltaMb = ((afterHeap - beforeHeap).coerceAtLeast(0L)) / (1024.0 * 1024.0)
        assertTrue(
            "JVM heap delta across 120 song x device x volume simulations must remain < 25 MB (was $deltaMb MB)",
            deltaMb < 25.0
        )
    }
}
