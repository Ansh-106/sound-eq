package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioEqPipeline
import com.example.dsp.CentroidBankEngine
import com.example.dsp.CoreTenBandDspEngine
import com.example.dsp.PresetLibraryAiIntelligence
import com.example.dsp.SelfImprovingAcousticCritic
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceProfile
import com.example.model.IndustryPresetCatalog
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.WorldGenrePresetLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class PresetLibrary236AiIntelligenceTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        StudioAudioRuntime.instrumentDecoder.reset()
    }

    @Test
    fun all236SelectablePresets_areIndexedWithValidAcousticFingerprints_andReachableByAi() {
        val selectable = IndustryPresetCatalog.builtInPresets.filter { it.id != "auto" }
        assertEquals("Expected exact 236 selectable built-in presets", 236, selectable.size)
        assertEquals(236, PresetLibraryAiIntelligence.totalSelectablePresetCount)

        val dir = File(app.cacheDir, "ai_236_reachability_${System.nanoTime()}")
        try {
            CentroidBankEngine(dir).use { bank ->
                val iq = SongIqEngine(bank)
                var exactReachCount = 0
                val distinctWinners = LinkedHashSet<String>()

                for (ip in PresetLibraryAiIntelligence.indexedPresets) {
                    assertEquals(7, ip.acousticSignature7.size)
                    assertEquals(10, ip.normalizedBands10.size)
                    assertEquals(PresetLibraryAiIntelligence.SongSection.entries.size, ip.sectionWeights.size)
                    assertTrue("Signature must be finite for ${ip.preset.id}", ip.acousticSignature7.all { it.isFinite() && it > 0f })
                    assertTrue("Ideal BPM range invalid for ${ip.preset.id}", ip.idealBpmMin < ip.idealBpmMax)

                    // Feed a track matching this exact preset's title + acoustic fingerprint + ideal BPM
                    iq.resetShiftHistory()
                    val winner = iq.scoreCatalogAndUserPresets(
                        fft7 = ip.acousticSignature7,
                        eqTargetBands = ip.preset.bands.toFloatArray(),
                        trackTitle = ip.preset.title,
                        trackFlavor = iq.classifyTrackFlavor(ip.preset.title),
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        classifiedMaster = ip.preset.masterDsp,
                        meanEnergy = ip.acousticSignature7.average().toFloat(),
                        estimatedBpm = (ip.idealBpmMin + ip.idealBpmMax) * 0.5f,
                        outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
                    )
                    assertNotNull("AI must return a preset for ${ip.preset.id}", winner)
                    distinctWinners.add(winner!!.first.id)
                    if (winner.first.id == ip.preset.id) {
                        exactReachCount++
                    }
                }

                // Every single one of the 236 presets should be selectable (allow <= 4 overlapping alias pairs)
                assertTrue(
                    "Expected >= 230 of 236 presets to win their own exact cue+acoustic match (got $exactReachCount / 236, distinct=${distinctWinners.size})",
                    exactReachCount >= 230
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun songTypeClassifier_identifiesUntaggedSongsPurelyFromAcoustics_andTaggedWorldGenresAccurately() {
        // 1. Completely untitled / live audio streams -> pure acoustic classification
        val sub808 = PresetLibraryAiIntelligence.classifySongAndSection(
            fft7 = floatArrayOf(1.75f, 1.50f, 0.78f, 0.80f, 0.85f, 0.96f, 0.95f),
            cleanTitle = "",
            estimatedBpm = 94f,
            onsetFlux = 0.24f,
            meanEnergy = 1.08f
        )
        assertEquals(PresetLibraryAiIntelligence.SongType.HIPHOP_TRAP_RNB, sub808.songType)
        assertEquals(PresetLibraryAiIntelligence.SongSection.CHORUS_DROP, sub808.section)

        val fastEdm = PresetLibraryAiIntelligence.classifySongAndSection(
            fft7 = floatArrayOf(1.52f, 1.48f, 0.80f, 0.78f, 0.94f, 1.18f, 1.32f),
            cleanTitle = "track 07",
            estimatedBpm = 132f,
            onsetFlux = 0.40f,
            meanEnergy = 1.15f
        )
        assertEquals(PresetLibraryAiIntelligence.SongType.ELECTRONIC_EDM_CLUB, fastEdm.songType)
        assertEquals(PresetLibraryAiIntelligence.SongSection.CHORUS_DROP, fastEdm.section)

        val quietAcoustic = PresetLibraryAiIntelligence.classifySongAndSection(
            fft7 = floatArrayOf(0.32f, 0.40f, 0.52f, 0.78f, 0.70f, 0.48f, 0.42f),
            cleanTitle = "",
            estimatedBpm = 74f,
            onsetFlux = 0.05f,
            meanEnergy = 0.51f
        )
        assertEquals(PresetLibraryAiIntelligence.SongType.ACOUSTIC_BALLAD_CHILL, quietAcoustic.songType)
        assertEquals(PresetLibraryAiIntelligence.SongSection.QUIET_BRIDGE, quietAcoustic.section)

        val podcastApp = PresetLibraryAiIntelligence.classifySongAndSection(
            fft7 = floatArrayOf(0.35f, 0.42f, 0.85f, 1.38f, 1.24f, 0.92f, 0.65f),
            cleanTitle = "Episode 194",
            packageName = "com.google.android.apps.podcasts",
            estimatedBpm = 80f,
            onsetFlux = 0.04f,
            meanEnergy = 0.83f
        )
        assertEquals(PresetLibraryAiIntelligence.SongType.SPEECH_PODCAST, podcastApp.songType)
        assertEquals(PresetLibraryAiIntelligence.SongSection.SPEECH_DIALOGUE, podcastApp.section)

        // 2. Diverse global music tracks across all 11 Earth categories -> picks exact specialized preset
        val dir = File(app.cacheDir, "ai_236_global_genres_${System.nanoTime()}")
        try {
            CentroidBankEngine(dir).use { bank ->
                val iq = SongIqEngine(bank)
                val cases = listOf(
                    Triple("Arijit Singh - Romantic Bollywood Song", floatArrayOf(1.12f, 1.10f, 0.88f, 1.15f, 1.12f, 1.02f, 1.04f), WorldGenrePresetLibrary.CAT_INDIAN_FOLK),
                    Triple("Metallica - Thrash Heavy Metal Riff", floatArrayOf(1.05f, 1.25f, 1.18f, 0.96f, 1.32f, 1.26f, 1.10f), WorldGenrePresetLibrary.CAT_ROCK_METAL),
                    Triple("Jobim - Bossa Nova Rio Acoustic", floatArrayOf(0.86f, 0.96f, 1.05f, 1.12f, 1.04f, 0.98f, 1.04f), WorldGenrePresetLibrary.CAT_LATIN_REGGAE),
                    Triple("Burna Boy - Afrobeats Lagos Groove", floatArrayOf(1.28f, 1.24f, 0.92f, 1.04f, 1.02f, 1.05f, 1.06f), WorldGenrePresetLibrary.CAT_AFRICAN_ME),
                    Triple("Kavinsky - Synthwave Outrun Neon", floatArrayOf(1.24f, 1.20f, 0.88f, 0.92f, 1.08f, 1.22f, 1.30f), WorldGenrePresetLibrary.CAT_ELECTRONIC),
                    Triple("Miles Davis - Cool Jazz Quartet", floatArrayOf(0.85f, 0.98f, 1.06f, 1.10f, 1.02f, 1.00f, 1.06f), WorldGenrePresetLibrary.CAT_JAZZ_BLUES),
                    Triple("Beethoven Symphony Orchestra Concert", floatArrayOf(0.95f, 0.96f, 1.02f, 1.04f, 1.02f, 1.08f, 1.22f), WorldGenrePresetLibrary.CAT_CLASSICAL)
                )
                for ((title, fft, expectedCategory) in cases) {
                    iq.resetShiftHistory()
                    val res = iq.synthesizeForTrack(
                        track = MediaTrackInfo(title = title, isPlaying = true),
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        currentProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH),
                        fft7 = fft,
                        userOverrodeMaster = false,
                        userOverrodeBeta = false
                    )
                    assertNotNull("Expected matched preset for '$title'", res.matchedPresetId)
                    val matched = IndustryPresetCatalog.builtInPresets.first { it.id == res.matchedPresetId }
                    assertTrue(
                        "Expected '$title' to match category '$expectedCategory' or flagship equivalent, got '${matched.title}' (${matched.category})",
                        matched.category == expectedCategory || matched.category in setOf("Industry", "Master", "1M Stereo")
                    )
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun midSongSectionDirector_switchesPresetsOnRealMusicalTransitions_andResistsSingleFrameJitter() {
        val dir = File(app.cacheDir, "ai_mid_song_sections_${System.nanoTime()}")
        try {
            CentroidBankEngine(dir).use { bank ->
                val iq = SongIqEngine(bank)
                val track = MediaTrackInfo(
                    title = "Midnight Horizon",
                    artist = "Studio Collective",
                    packageName = "com.spotify.music",
                    isPlaying = true
                )

                val verseFft = floatArrayOf(0.55f, 0.62f, 0.92f, 1.32f, 1.22f, 0.96f, 0.82f)
                val dropFft = floatArrayOf(1.78f, 1.66f, 0.90f, 0.86f, 0.96f, 1.20f, 1.26f)
                val quietBridgeFft = floatArrayOf(0.28f, 0.34f, 0.44f, 0.56f, 0.48f, 0.38f, 0.36f)

                // 1. Initial track synthesis during soft Vocal Verse
                var profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH)
                val initial = iq.synthesizeForTrack(
                    track = track,
                    effectiveTarget = AudioTarget.BLUETOOTH,
                    currentProfile = profile,
                    fft7 = verseFft,
                    sensitivity = MidShiftSensitivity.NORMAL,
                    userOverrodeMaster = false,
                    userOverrodeBeta = false
                )
                profile = profile.copy(
                    profileName = initial.profileLabel,
                    bands = initial.bands,
                    preampDb = initial.preampDb,
                    masterDsp = initial.masterDsp
                )
                val versePresetTitle = initial.matchedPresetTitle
                assertNotNull(versePresetTitle)

                // Prime ring buffer with steady verse frames (should NOT thrash/switch randomly)
                var clockMs = 10_000L
                var jitterShifts = 0
                repeat(10) {
                    val r = iq.onAudioSpectrumFrame(
                        fft7 = verseFft,
                        nowMs = clockMs,
                        sensitivity = MidShiftSensitivity.NORMAL,
                        currentProfile = profile,
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        track = track,
                        userOverrodeMaster = false,
                        userOverrodeBeta = false
                    )
                    if (r != null) jitterShifts++
                    clockMs += 300L
                }
                assertEquals("Steady verse must NOT cause random mid-song preset thrashing", 0, jitterShifts)

                // 2. Sudden Chorus Bass Drop mid-song -> must trigger fast loudness-matched shift to Club/Bass preset
                var dropResult: SongIqEngine.AdaptationResult? = null
                repeat(5) {
                    val r = iq.onAudioSpectrumFrame(
                        fft7 = dropFft,
                        nowMs = clockMs,
                        sensitivity = MidShiftSensitivity.NORMAL,
                        currentProfile = profile,
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        track = track,
                        userOverrodeMaster = false,
                        userOverrodeBeta = false
                    )
                    if (r != null) {
                        dropResult = r
                        profile = profile.copy(
                            profileName = r.profileLabel,
                            bands = r.bands,
                            preampDb = r.preampDb,
                            masterDsp = r.masterDsp
                        )
                    }
                    clockMs += 500L
                }
                assertNotNull("Chorus drop must trigger mid-song preset transition", dropResult)
                assertEquals(PresetLibraryAiIntelligence.SongSection.CHORUS_DROP, dropResult!!.detectedSection)
                assertEquals(MasterDspMode.CLUB_PUNCH, dropResult!!.masterDsp)
                assertNotEquals(
                    "Chorus drop should transition away from verse preset",
                    versePresetTitle,
                    dropResult!!.matchedPresetTitle
                )
                assertTrue(
                    "Chorus drop crossfade ramp should be fast (<= 300 ms, got ${dropResult!!.recommendedRampMs})",
                    dropResult!!.recommendedRampMs <= 300
                )

                // 3. Quiet Acoustic Bridge / Breakdown -> must trigger slow silky shift to calm/late-night/intimate preset
                clockMs += 2000L
                var bridgeResult: SongIqEngine.AdaptationResult? = null
                repeat(6) {
                    val r = iq.onAudioSpectrumFrame(
                        fft7 = quietBridgeFft,
                        nowMs = clockMs,
                        sensitivity = MidShiftSensitivity.NORMAL,
                        currentProfile = profile,
                        effectiveTarget = AudioTarget.BLUETOOTH,
                        track = track,
                        userOverrodeMaster = false,
                        userOverrodeBeta = false
                    )
                    if (r != null) {
                        bridgeResult = r
                        profile = profile.copy(
                            profileName = r.profileLabel,
                            bands = r.bands,
                            preampDb = r.preampDb,
                            masterDsp = r.masterDsp
                        )
                    }
                    clockMs += 500L
                }
                assertNotNull("Quiet breakdown must trigger mid-song section transition", bridgeResult)
                assertTrue(
                    "Breakdown should classify as Quiet Bridge or Intro Ambient (got ${bridgeResult!!.detectedSection})",
                    bridgeResult!!.detectedSection in setOf(
                        PresetLibraryAiIntelligence.SongSection.QUIET_BRIDGE,
                        PresetLibraryAiIntelligence.SongSection.INTRO_AMBIENT
                    )
                )
                assertNotEquals(
                    "Quiet bridge must transition away from loud club preset",
                    dropResult!!.matchedPresetTitle,
                    bridgeResult!!.matchedPresetTitle
                )
                assertTrue(
                    "Quiet breakdown crossfade ramp should be gentle (>= 550 ms, got ${bridgeResult!!.recommendedRampMs})",
                    bridgeResult!!.recommendedRampMs >= 550
                )

                // Verify perceptual loudness matched cleanly during shift (no jarring volume jump)
                val dropLoudness = iq.computePerceptualLoudnessDb(dropResult!!.bands, dropResult!!.preampDb)
                val bridgeLoudness = iq.computePerceptualLoudnessDb(bridgeResult!!.bands, bridgeResult!!.preampDb)
                assertTrue(
                    "Mid-song preset transition must keep perceptual loudness smooth (delta=${abs(bridgeLoudness - dropLoudness)} dB)",
                    abs(bridgeLoudness - dropLoudness) <= 0.45f
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun full236PresetScorer_indexesAndEvaluatesAll236Presets_withZeroUnreachable() {
        val indexed = CentroidBankEngine.getIndexed236Presets()
        assertEquals("CentroidBankEngine must index all 236 selectable built-in presets", 236, indexed.size)
        assertEquals(236, CentroidBankEngine.indexed236PresetCount())

        var unreachable = 0
        val unreachableExamples = mutableListOf<String>()
        for (entry in indexed) {
            assertEquals("Preset ${entry.id} must have 10-band profile", 10, entry.bands10.size)
            assertEquals("Preset ${entry.id} must have 7-band acoustic signature", 7, entry.acousticSignature7.size)
            assertTrue("Preset ${entry.id} must have non-empty genre/mood tags", entry.genreMoodTags.isNotEmpty())
            assertTrue("Preset ${entry.id} spectral centroid must be finite", entry.spectralCentroidNorm.isFinite())
            assertTrue("Preset ${entry.id} loudness load must be finite", entry.loudnessLoad.isFinite())

            val telemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
                fft7 = entry.acousticSignature7,
                dynamicRangeDb = entry.preferredDynamicRangeDb
            )
            val eval = SelfImprovingAcousticCritic.evaluateAll236Presets(
                telemetry = telemetry,
                trackTitle = entry.title,
                trackArtist = entry.category,
                effectiveTarget = AudioTarget.WIRED_USB
            )
            assertEquals("Every evaluation must score all 236 presets", 236, eval.evaluatedCount)
            assertEquals("Every preset must have an entry in scoresByPresetId", 236, eval.scoresByPresetId.size)
            assertTrue("Confidence must be in [0.30, 0.99]", eval.confidence in 0.30f..0.99f)
            assertTrue("Match reason must be non-blank", eval.reason.isNotBlank())

            if (eval.topPreset.id != entry.id) {
                unreachable++
                if (unreachableExamples.size < 10) {
                    unreachableExamples.add("${entry.id} (${entry.title}) -> won by ${eval.topPreset.id} (${eval.topPreset.title})")
                }
            }
        }
        assertEquals(
            "Zero presets out of 236 should be unreachable; unreachable examples: $unreachableExamples",
            0,
            unreachable
        )
    }

    @Test
    fun full236PresetScorer_selectsDistinctGenreAppropriatePresets_acrossFiveDistinctSongProfiles() {
        // 1. Pahari Folk
        val pahariEval = SelfImprovingAcousticCritic.evaluateAll236Presets(
            telemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
                fft7 = floatArrayOf(0.95f, 1.05f, 0.95f, 1.25f, 1.28f, 1.18f, 1.10f),
                spectralCentroidHz = 2450f,
                dynamicRangeDb = 10.8f
            ),
            trackTitle = "Kulluvi Nati Pahari Folk",
            trackArtist = "Kuldeep Sharma",
            effectiveTarget = AudioTarget.WIRED_USB
        )

        // 2. Bass-Heavy EDM
        val edmEval = SelfImprovingAcousticCritic.evaluateAll236Presets(
            telemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
                fft7 = floatArrayOf(1.65f, 1.55f, 0.72f, 0.74f, 0.90f, 1.28f, 1.40f),
                spectralCentroidHz = 1350f,
                dynamicRangeDb = 6.2f
            ),
            trackTitle = "Festival Big Room EDM Club Drop",
            trackArtist = "Martin Garrix",
            effectiveTarget = AudioTarget.WIRED_USB
        )

        // 3. Vocal Pop
        val vocalPopEval = SelfImprovingAcousticCritic.evaluateAll236Presets(
            telemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
                fft7 = floatArrayOf(0.75f, 0.88f, 0.82f, 1.18f, 1.32f, 1.14f, 1.05f),
                spectralCentroidHz = 2600f,
                dynamicRangeDb = 8.8f
            ),
            trackTitle = "Acoustic Pop Vocal Ballad",
            trackArtist = "Adele",
            effectiveTarget = AudioTarget.WIRED_USB
        )

        // 4. Rock
        val rockEval = SelfImprovingAcousticCritic.evaluateAll236Presets(
            telemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
                fft7 = floatArrayOf(0.92f, 1.22f, 1.12f, 1.16f, 1.24f, 1.22f, 0.96f),
                spectralCentroidHz = 2150f,
                dynamicRangeDb = 7.6f
            ),
            trackTitle = "Arena Classic Rock Guitar Anthem",
            trackArtist = "Metallica",
            effectiveTarget = AudioTarget.WIRED_USB
        )

        // 5. Classical
        val classicalEval = SelfImprovingAcousticCritic.evaluateAll236Presets(
            telemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
                fft7 = floatArrayOf(0.68f, 0.78f, 0.88f, 1.04f, 1.06f, 1.12f, 1.18f),
                spectralCentroidHz = 2850f,
                dynamicRangeDb = 14.5f
            ),
            trackTitle = "Symphony No. 9 Classical Orchestra",
            trackArtist = "Beethoven Philharmonic",
            effectiveTarget = AudioTarget.WIRED_USB
        )

        val allEvals = listOf(pahariEval, edmEval, vocalPopEval, rockEval, classicalEval)
        allEvals.forEach { ev ->
            assertEquals(236, ev.evaluatedCount)
            assertTrue("Confidence must be valid (${ev.confidence})", ev.confidence in 0.35f..0.99f)
            assertTrue("Reason must be non-blank", ev.reason.isNotBlank())
        }

        val distinctPresetIds = allEvals.map { it.topPreset.id }.toSet()
        assertEquals(
            "All 5 distinct song profiles must select 5 distinct presets (got ${allEvals.map { it.topPreset.title }})",
            5,
            distinctPresetIds.size
        )
        assertTrue(
            "Pahari track should select a Pahari/Himalayan preset (got ${pahariEval.topPreset.title})",
            pahariEval.topPreset.title.contains("Pahari", ignoreCase = true) ||
                pahariEval.topPreset.title.contains("Nati", ignoreCase = true) ||
                pahariEval.topPreset.title.contains("Kullu", ignoreCase = true) ||
                pahariEval.topPreset.title.contains("Himachal", ignoreCase = true)
        )
        assertTrue(
            "Classical track should select an orchestral/classical/symphony/reference preset (got ${classicalEval.topPreset.title})",
            classicalEval.topPreset.title.contains("Classic", ignoreCase = true) ||
                classicalEval.topPreset.title.contains("Symphon", ignoreCase = true) ||
                classicalEval.topPreset.title.contains("Orchestr", ignoreCase = true) ||
                classicalEval.topPreset.title.contains("Chamber", ignoreCase = true) ||
                classicalEval.topPreset.title.contains("Acoustic", ignoreCase = true)
        )
    }

    @Test
    fun full236PresetScorer_penalizesClippingAndMuddiness_onBassHeavyLoudAndMuddyTracks() {
        val indexed = CentroidBankEngine.getIndexed236Presets()
        val heavyBassPreset = indexed.maxBy { it.bassBoostEnergyDb }
        val cleanHeadroomPreset = indexed.first { it.bassBoostEnergyDb <= 1.2f && it.lowMidBoostDb <= -0.5f }

        // Loud, heavily compressed, bass-heavy & muddy track
        val overloadedTelemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
            fft7 = floatArrayOf(1.90f, 1.80f, 1.48f, 0.85f, 0.80f, 1.05f, 0.95f),
            spectralCentroidHz = 950f,
            dynamicRangeDb = 4.8f
        )

        val overloadedEval = SelfImprovingAcousticCritic.evaluateAll236Presets(
            telemetry = overloadedTelemetry,
            trackTitle = "",
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            outputKind = ConnectedOutputKind.PHONE_SPEAKER
        )
        val moderateTelemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
            fft7 = floatArrayOf(0.85f, 0.88f, 0.72f, 0.96f, 1.02f, 0.96f, 0.92f),
            spectralCentroidHz = 2100f,
            dynamicRangeDb = 11.2f
        )
        val moderateEval = SelfImprovingAcousticCritic.evaluateAll236Presets(
            telemetry = moderateTelemetry,
            trackTitle = "",
            effectiveTarget = AudioTarget.WIRED_USB,
            outputKind = ConnectedOutputKind.WIRED_HEADPHONES
        )

        val heavyScoreOverloaded = overloadedEval.scoreForPreset(heavyBassPreset.id)!!
        val heavyScoreModerate = moderateEval.scoreForPreset(heavyBassPreset.id)!!
        assertTrue(
            "Heavy-bass preset (${heavyBassPreset.title}) must be penalized on overloaded phone speaker track " +
                "(overloaded=$heavyScoreOverloaded vs moderate=$heavyScoreModerate)",
            heavyScoreOverloaded < heavyScoreModerate - 4.0f
        )
        assertNotEquals(
            "Overloaded bass-heavy track on phone speaker must NOT pick the most aggressive bass-boosting preset",
            heavyBassPreset.id,
            overloadedEval.topPreset.id
        )

        val cleanScoreOverloaded = overloadedEval.scoreForPreset(cleanHeadroomPreset.id)!!
        assertTrue(
            "Clean scooped-mud headroom preset (${cleanHeadroomPreset.title}) must beat extreme bass boost " +
                "(${heavyBassPreset.title}) on overloaded muddy track ($cleanScoreOverloaded vs $heavyScoreOverloaded)",
            cleanScoreOverloaded > heavyScoreOverloaded
        )
    }

    @Test
    fun pipelineAutoSwitch_enforces3SecondHysteresisAndCooldown_andRespectsManualOverrideUntilNextSong() {
        StudioEqPipeline.resetAutoPresetSwitchStateForTest()
        try {
            val songA = MediaTrackInfo(
                title = "Acoustic Vocal Ballad",
                artist = "Adele",
                packageName = "com.spotify.music",
                isPlaying = true
            )
            val vocalTelemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
                fft7 = floatArrayOf(0.65f, 0.75f, 0.80f, 1.25f, 1.35f, 1.15f, 1.05f),
                spectralCentroidHz = 2700f,
                dynamicRangeDb = 10.5f
            )
            val heavyDropTelemetry = SelfImprovingAcousticCritic.LiveAcousticTelemetry.fromFft7(
                fft7 = floatArrayOf(1.75f, 1.65f, 0.72f, 0.70f, 0.88f, 1.32f, 1.45f),
                spectralCentroidHz = 1200f,
                dynamicRangeDb = 6.0f
            )

            // 1. Track starts -> immediately evaluates all 236 presets
            var clock = 10_000L
            val initial = StudioEqPipeline.onTrackChangedEvaluate236Presets(
                track = songA,
                telemetry = vocalTelemetry,
                nowMs = clock
            )
            assertTrue("New song must trigger immediate 236-preset switch", initial.shouldSwitch)
            assertEquals(236, initial.evaluatedCount)
            assertEquals(350, initial.recommendedRampMs)
            val initialPresetId = initial.selectedPreset.id

            // 2. Brief mid-song spike (< 3000 ms) must NOT flip preset (hysteresis + cooldown)
            val untaggedSong = MediaTrackInfo(title = "", artist = "", packageName = "com.spotify.music", isPlaying = true)
            StudioEqPipeline.resetAutoPresetSwitchStateForTest()
            val startUntagged = StudioEqPipeline.evaluateMidSongTelemetry236Presets(
                telemetry = vocalTelemetry,
                track = untaggedSong,
                nowMs = 10_000L
            )
            assertTrue(startUntagged.shouldSwitch)
            val startId = startUntagged.selectedPreset.id

            // At +500ms, +1500ms, +2500ms -> still under 3000ms hold -> must NOT switch
            val t1 = StudioEqPipeline.evaluateMidSongTelemetry236Presets(
                telemetry = heavyDropTelemetry,
                track = untaggedSong,
                nowMs = 10_500L
            )
            assertFalse("Must not switch at +500ms", t1.shouldSwitch)
            assertEquals(startId, t1.selectedPreset.id)

            val t2 = StudioEqPipeline.evaluateMidSongTelemetry236Presets(
                telemetry = heavyDropTelemetry,
                track = untaggedSong,
                nowMs = 12_500L
            )
            assertFalse("Must not switch before 3000ms continuous hold", t2.shouldSwitch)
            assertEquals(startId, t2.selectedPreset.id)

            // At +3600ms (continuous hold >= 3000ms AND cooldown >= 3000ms) -> SHOULD switch cleanly!
            val t3 = StudioEqPipeline.evaluateMidSongTelemetry236Presets(
                telemetry = heavyDropTelemetry,
                track = untaggedSong,
                nowMs = 13_600L
            )
            assertTrue("Sustained clear challenger >= 3000ms must switch", t3.shouldSwitch)
            assertNotEquals(startId, t3.selectedPreset.id)

            // 3. Manual override pauses auto-switching for the current song, then resumes on next song
            StudioEqPipeline.onTrackChangedEvaluate236Presets(
                track = songA,
                telemetry = vocalTelemetry,
                nowMs = 20_000L
            )
            StudioEqPipeline.recordManualPresetOverrideForCurrentSong(
                presetId = "harman_2020",
                presetTitle = "Harman Target 2020",
                track = songA
            )
            assertTrue(StudioEqPipeline.isManualOverridePausedForSong(songA))

            val whileOverridden = StudioEqPipeline.evaluateMidSongTelemetry236Presets(
                telemetry = heavyDropTelemetry,
                track = songA,
                nowMs = 25_000L
            )
            assertFalse("Manual override must pause mid-song auto-switching", whileOverridden.shouldSwitch)
            assertTrue("Decision must report pausedByManualOverride", whileOverridden.pausedByManualOverride)

            // Next song starts -> override automatically clears and full 236-preset re-evaluation runs!
            val songB = MediaTrackInfo(
                title = "Symphony No. 5 Classical Orchestra",
                artist = "Beethoven",
                packageName = "com.spotify.music",
                isPlaying = true
            )
            val nextSongDecision = StudioEqPipeline.onTrackChangedEvaluate236Presets(
                track = songB,
                telemetry = vocalTelemetry,
                nowMs = 30_000L
            )
            assertFalse("Manual override must auto-clear when next song starts", StudioEqPipeline.isManualOverridePausedForSong(songB))
            assertTrue("New song must trigger fresh 236-preset selection", nextSongDecision.shouldSwitch)
            assertNotEquals(initialPresetId, nextSongDecision.selectedPreset.id)
        } finally {
            StudioEqPipeline.resetAutoPresetSwitchStateForTest()
        }
    }

    @Test
    fun coreTenBandDspEngine_350msGainRamp_smoothlyInterpolatesWithoutClicksOrDiscontinuities() {
        val dir = File(app.cacheDir, "dsp_ramp_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            CoreTenBandDspEngine(dir, sampleRateHz = 48_000).use { dsp ->
                val flatProfile = DeviceProfile.defaultFor(AudioTarget.WIRED_USB).copy(
                    bands = List(10) { 0f },
                    preampDb = -1.0f
                )
                val targetProfile = flatProfile.copy(
                    bands = listOf(5.0f, 4.0f, 2.0f, -2.0f, 0.0f, 2.5f, 3.0f, 2.0f, 3.5f, 2.5f)
                )

                // Start cleanly from flat
                dsp.configureFromProfile(flatProfile, rampMs = 0)
                assertFalse(dsp.isGainRamping)
                assertEquals(0f, dsp.getActiveBandGainsDb()[0], 0.01f)

                // Initiate 350 ms smooth gain ramp (16,800 frames @ 48 kHz)
                dsp.transitionToProfile(targetProfile, rampMs = 350)
                assertFalse(
                    "UI thread transitionToProfile must not mutate isGainRamping before audio thread consumes staged snapshot",
                    dsp.isGainRamping
                )

                val blockFrames = 480 // 10 ms per block
                val pcm = FloatArray(blockFrames * 2)
                var prevSampleL = 0f
                var maxAdjacentDelta = 0f
                var phase = 0.0
                val phaseInc = 2.0 * Math.PI * 440.0 / 48_000.0
                var midRampBand0 = 0f

                // Process 40 blocks = 400 ms (completes the 350 ms ramp)
                for (block in 0 until 40) {
                    for (f in 0 until blockFrames) {
                        val s = (kotlin.math.sin(phase) * 0.25).toFloat()
                        phase += phaseInc
                        pcm[f * 2] = s
                        pcm[f * 2 + 1] = s
                    }
                    dsp.processStereoInterleaved(pcm, blockFrames)
                    if (block == 0) {
                        assertTrue(
                            "Audio thread must enter smooth ramp state after consuming staged snapshot",
                            dsp.isGainRamping
                        )
                    }

                    for (f in 0 until blockFrames) {
                        val curL = pcm[f * 2]
                        val curR = pcm[f * 2 + 1]
                        assertTrue("PCM output L must stay finite", curL.isFinite())
                        assertTrue("PCM output R must stay finite", curR.isFinite())
                        if (block > 0 || f > 0) {
                            val delta = abs(curL - prevSampleL)
                            if (delta > maxAdjacentDelta) maxAdjacentDelta = delta
                        }
                        prevSampleL = curL
                    }
                    if (block == 17) { // ~180 ms (mid-way through 350 ms ramp)
                        midRampBand0 = dsp.getActiveBandGainsDb()[0]
                    }
                }

                assertTrue(
                    "Mid-ramp gain at ~180ms should be strictly between 0 dB and 5.0 dB (got $midRampBand0 dB)",
                    midRampBand0 in 1.2f..3.9f
                )
                assertFalse("Ramp must complete cleanly after 350ms", dsp.isGainRamping)
                assertEquals(
                    "Final band 0 gain must reach target 5.0 dB",
                    5.0f,
                    dsp.getActiveBandGainsDb()[0],
                    0.05f
                )
                assertTrue(
                    "Smooth 350ms ramp must have zero audio clicks/step discontinuities (maxAdjacentDelta=$maxAdjacentDelta)",
                    maxAdjacentDelta < 0.08f
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
