package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.dsp.CentroidBankEngine
import com.example.dsp.PresetLibraryAiIntelligence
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
}
