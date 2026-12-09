package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.dsp.CentroidBankEngine
import com.example.dsp.HardwareDspController
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceProfile
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import com.example.viewmodel.StudioEqViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SixZoneSeparationAndStrengthAiLockTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        StudioAudioRuntime.releaseHardwareAndBanks()
    }

    @Test
    fun `1 - Ultra 1_30x increases L-R separation contrast on Zones 4-6 over Natural 0_75x while keeping Sub Kick and Vocals strictly L equals R`() {
        val dsp = HardwareDspController()
        val asymPositions = SpeakerNode.defaultNormalizedPositions().toMutableMap().apply {
            this[SpeakerNode.FL.key] = SpeakerCoordinate(0.18f, 0.20f)
            this[SpeakerNode.FR.key] = SpeakerCoordinate(0.84f, 0.28f)
            this[SpeakerNode.L.key] = SpeakerCoordinate(0.10f, 0.50f)
            this[SpeakerNode.R.key] = SpeakerCoordinate(0.92f, 0.55f)
            this[SpeakerNode.SL.key] = SpeakerCoordinate(0.12f, 0.72f)
            this[SpeakerNode.SR.key] = SpeakerCoordinate(0.90f, 0.78f)
            this[SpeakerNode.BL.key] = SpeakerCoordinate(0.24f, 0.90f)
            this[SpeakerNode.BR.key] = SpeakerCoordinate(0.86f, 0.92f)
        }
        val asymPercentages = SpeakerNode.defaultNodePercentages().toMutableMap().apply {
            this[SpeakerNode.FL.key] = 98
            this[SpeakerNode.FR.key] = 74
            this[SpeakerNode.L.key] = 95
            this[SpeakerNode.R.key] = 72
            this[SpeakerNode.SL.key] = 68
            this[SpeakerNode.SR.key] = 96
            this[SpeakerNode.BL.key] = 64
            this[SpeakerNode.BR.key] = 94
        }

        val naturalProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.PAHARI_FOLK,
            soundSeparationStrength = 0.75f,
            speakerPositions = asymPositions,
            speakerNodePercentages = asymPercentages
        )
        val (naturalL, naturalR) = dsp.computeSeparatedChannelPostEq(
            profile = naturalProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.42f,
            masterY = 0.48f,
            dolbySynergyActive = false
        )

        val ultraProfile = naturalProfile.copy(soundSeparationStrength = 1.30f)
        val (ultraL, ultraR) = dsp.computeSeparatedChannelPostEq(
            profile = ultraProfile,
            effectiveTarget = AudioTarget.BLUETOOTH,
            masterX = 0.42f,
            masterY = 0.48f,
            dolbySynergyActive = false
        )

        // Zone 1 (Sub Band 0), Zone 2 (Kick Band 1), Mud Carve (Band 2), and Zone 3 (Lead Vocals Band 3) strictly mono-centered (L == R)
        for (band in 0..3) {
            assertEquals("Natural Band $band must keep L == R", naturalL[band], naturalR[band], 0.0001f)
            assertEquals("Ultra Band $band must keep L == R", ultraL[band], ultraR[band], 0.0001f)
        }
        assertEquals("Zone 3 Lead Vocals (Band 3) must have 0.0 dB drift", 0.0f, abs(ultraL[3] - ultraR[3]), 0.0001f)

        // Zones 4, 5, 6 (Bands 4..7): Ultra (1.30x) must produce greater L/R contrast than Natural (0.75x)
        for (band in 4..7) {
            val naturalContrast = abs(naturalL[band] - naturalR[band])
            val ultraContrast = abs(ultraL[band] - ultraR[band])
            assertTrue(
                "Band $band Ultra contrast ($ultraContrast dB) must exceed Natural contrast ($naturalContrast dB)",
                ultraContrast > naturalContrast + 0.05f
            )
            // Zero clipping guard: within ±6.0 dB postCap
            assertTrue("Ultra Band $band Left (${ultraL[band]} dB) within ±6.0 dB", abs(ultraL[band]) <= 6.01f)
            assertTrue("Ultra Band $band Right (${ultraR[band]} dB) within ±6.0 dB", abs(ultraR[band]) <= 6.01f)
        }
    }

    @Test
    fun `2 - AI auto-tunes soundSeparationStrength across Podcast vs EDM and Pahari and respects route and Dolby caps`() {
        val songIq = SongIqEngine(CentroidBankEngine(app.filesDir))
        val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH)

        val podcastRes = songIq.synthesizeForTrack(
            track = MediaTrackInfo(
                title = "Daily Tech Talk Episode 42",
                artist = "Podcast Host",
                genre = "Podcast",
                packageName = "com.spotify.music"
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = baseProfile,
            fft7 = floatArrayOf(0.45f, 0.55f, 0.85f, 1.35f, 1.25f, 0.90f, 0.55f),
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
        )
        assertTrue(
            "Podcast separation strength (${podcastRes.recommendedSeparationStrength}) must be <= 0.80x",
            podcastRes.recommendedSeparationStrength <= 0.80f
        )

        val pahariRes = songIq.synthesizeForTrack(
            track = MediaTrackInfo(
                title = "Kulluvi Pahari Nati Nonstop Dhol Bansuri",
                artist = "Himachali Folk Collective",
                genre = "Pahari Folk",
                packageName = "com.google.android.apps.youtube.music"
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = baseProfile,
            fft7 = floatArrayOf(1.15f, 1.25f, 0.85f, 1.18f, 1.24f, 1.20f, 1.15f),
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER
        )
        assertTrue(
            "Pahari Nati separation strength (${pahariRes.recommendedSeparationStrength}) must be >= 1.05x",
            pahariRes.recommendedSeparationStrength >= 1.05f
        )

        val edmPhoneRes = songIq.synthesizeForTrack(
            track = MediaTrackInfo(
                title = "Festival Big Room EDM Drop",
                artist = "Club DJ",
                genre = "Electronic Dance",
                packageName = "com.spotify.music"
            ),
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            currentProfile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER),
            fft7 = floatArrayOf(1.35f, 1.38f, 0.82f, 1.05f, 1.20f, 1.28f, 1.25f),
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            outputKind = ConnectedOutputKind.PHONE_SPEAKER
        )
        assertTrue(
            "Phone Speaker separation strength (${edmPhoneRes.recommendedSeparationStrength}) must be >= 1.05x and capped <= 1.15x",
            edmPhoneRes.recommendedSeparationStrength in 1.05f..1.15f
        )

        val dolbyRes = songIq.synthesizeForTrack(
            track = MediaTrackInfo(
                title = "Kulluvi Pahari Nati Nonstop Dhol Bansuri",
                artist = "Himachali Folk Collective",
                genre = "Pahari Folk",
                packageName = "com.google.android.apps.youtube.music"
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = baseProfile,
            fft7 = floatArrayOf(1.15f, 1.25f, 0.85f, 1.18f, 1.24f, 1.20f, 1.15f),
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            dolbySynergyActive = true,
            outputKind = ConnectedOutputKind.BLUETOOTH_SPEAKER
        )
        assertTrue(
            "Dolby Atmos Synergy separation strength (${dolbyRes.recommendedSeparationStrength}) must be capped <= 0.90x",
            dolbyRes.recommendedSeparationStrength <= 0.90f
        )
    }

    @Test
    fun `3 - Manual Ultra 1_30x selection locks soundSeparationStrength across song changes until unlock and AI OFF freezes strength`() {
        val vm = StudioEqViewModel(app)
        vm.setAiAccessEnabled(true)
        vm.setSectionAiSoundSeparation(true)
        vm.unlockSoundSeparationOverride()

        // 1. Manually select Ultra (1.30x)
        vm.setSoundSeparationStrength(1.30f)
        assertEquals(1.30f, vm.uiState.value.soundSeparationStrength, 0.001f)
        assertEquals(1.30f, vm.uiState.value.profile.soundSeparationStrength, 0.001f)
        assertTrue(vm.uiState.value.userOverrodeSoundSeparationStrength)

        // 2. Simulate AI adaptation while locked -> strength must stay 1.30f
        val songIq = SongIqEngine(CentroidBankEngine(app.filesDir))
        val podcastAdaptation = songIq.synthesizeForTrack(
            track = MediaTrackInfo(
                title = "Spoken Word Interview Podcast",
                artist = "Host",
                genre = "Podcast",
                packageName = "com.spotify.music"
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = vm.uiState.value.profile,
            fft7 = floatArrayOf(0.4f, 0.5f, 0.8f, 1.3f, 1.2f, 0.8f, 0.5f),
            userOverrodeMaster = false,
            userOverrodeBeta = false
        )
        val cancelMethod = StudioEqViewModel::class.java.getDeclaredMethod("cancelAiGeneration")
            .apply { isAccessible = true }
        val applyMethod = StudioEqViewModel::class.java.getDeclaredMethod(
            "applyAdaptationSafely",
            SongIqEngine.AdaptationResult::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }

        cancelMethod.invoke(vm)
        applyMethod.invoke(vm, podcastAdaptation, false, true)
        assertEquals(
            "Locked soundSeparationStrength must remain 1.30x after Podcast adaptation",
            1.30f,
            vm.uiState.value.soundSeparationStrength,
            0.001f
        )

        // 3. Unlock Sound Separation -> AI can now adjust strength to Podcast (<= 0.80x)
        vm.unlockSoundSeparationOverride()
        cancelMethod.invoke(vm)
        assertFalse(vm.uiState.value.userOverrodeSoundSeparationStrength)
        applyMethod.invoke(vm, podcastAdaptation, false, true)
        val unlockedStrength = vm.uiState.value.soundSeparationStrength
        assertTrue(
            "Unlocked soundSeparationStrength ($unlockedStrength) must update to Podcast AI value (<= 0.80x)",
            unlockedStrength <= 0.80f
        )

        // 4. Re-lock to Natural (0.75x) and verify PRO "Unlock All" (unlockDspManualOverrides) clears the lock
        vm.setSoundSeparationStrength(0.75f)
        assertTrue(vm.uiState.value.userOverrodeSoundSeparationStrength)
        vm.unlockDspManualOverrides()
        assertFalse(vm.uiState.value.userOverrodeSoundSeparationStrength)

        // 5. Turning Section AI Sound Separation OFF or Master AI Access OFF freezes strength
        val frozenStrength = vm.uiState.value.soundSeparationStrength
        vm.setSectionAiSoundSeparation(false)
        val edmAdaptation = songIq.synthesizeForTrack(
            track = MediaTrackInfo(
                title = "Festival Big Room EDM Anthem",
                artist = "DJ",
                genre = "EDM",
                packageName = "com.spotify.music"
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = vm.uiState.value.profile,
            fft7 = floatArrayOf(1.35f, 1.35f, 0.85f, 1.10f, 1.25f, 1.30f, 1.25f),
            userOverrodeMaster = false,
            userOverrodeBeta = false
        )
        applyMethod.invoke(vm, edmAdaptation, false, true)
        assertEquals(
            "Section AI Sound Separation OFF must freeze soundSeparationStrength",
            frozenStrength,
            vm.uiState.value.soundSeparationStrength,
            0.001f
        )

        vm.setSectionAiSoundSeparation(true)
        vm.setAiAccessEnabled(false)
        applyMethod.invoke(vm, edmAdaptation, false, true)
        assertEquals(
            "Master AI Access OFF must freeze soundSeparationStrength",
            frozenStrength,
            vm.uiState.value.soundSeparationStrength,
            0.001f
        )
    }

    @Test
    fun `4 - Independent aiSoundSeparationStrengthEnabled OFF freezes strength while keeping 6-Zone Auto AI mode active`() {
        val vm = StudioEqViewModel(app)
        vm.setAiAccessEnabled(true)
        vm.setSectionAiSoundSeparation(true)
        vm.setAiSoundSeparationStrengthEnabled(true)
        vm.unlockSoundSeparationOverride()

        // Manually seed 1.10x, turn ONLY Separation Strength AI OFF, then unlock strength
        // (prevents an async generateSongIqEq job from running with strength AI still ON and mutating 1.10f)
        vm.setSoundSeparationStrength(1.10f)
        vm.setAiSoundSeparationStrengthEnabled(false)
        vm.unlockSoundSeparationStrengthOverride()
        assertFalse(vm.uiState.value.userOverrodeSoundSeparationStrength)
        assertFalse(vm.uiState.value.userOverrodeSoundSeparationMode)
        assertFalse(vm.uiState.value.aiSoundSeparationStrengthEnabled)
        assertTrue("Parent Sound Separation AI must stay ON", vm.uiState.value.aiSoundSeparationEnabled)
        assertEquals(1.10f, vm.uiState.value.profile.soundSeparationStrength, 0.001f)

        val songIq = SongIqEngine(CentroidBankEngine(app.filesDir))
        val edmWithStrengthAiOff = songIq.synthesizeForTrack(
            track = MediaTrackInfo(
                title = "Festival Big Room EDM Anthem",
                artist = "DJ",
                genre = "EDM",
                packageName = "com.spotify.music"
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = vm.uiState.value.profile,
            fft7 = floatArrayOf(1.35f, 1.35f, 0.85f, 1.10f, 1.25f, 1.30f, 1.25f),
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            aiAllowsSoundSeparation = true,
            aiAllowsSoundSeparationStrength = false,
            userOverrodeSoundSeparationStrength = false
        )
        assertEquals(
            "SongIqEngine must preserve currentProfile.soundSeparationStrength when aiAllowsSoundSeparationStrength is false",
            1.10f,
            edmWithStrengthAiOff.recommendedSeparationStrength,
            0.001f
        )

        // Even if a result carries a different strength, ViewModel must freeze strength while updating Auto AI mode
        val forcedPodcast = songIq.synthesizeForTrack(
            track = MediaTrackInfo(
                title = "Spoken Word Interview Podcast",
                artist = "Host",
                genre = "Podcast",
                packageName = "com.spotify.music"
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = vm.uiState.value.profile,
            fft7 = floatArrayOf(0.4f, 0.5f, 0.8f, 1.3f, 1.2f, 0.8f, 0.5f),
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            aiAllowsSoundSeparation = true,
            aiAllowsSoundSeparationStrength = true
        )
        val cancelMethod = StudioEqViewModel::class.java.getDeclaredMethod("cancelAiGeneration")
            .apply { isAccessible = true }
        val applyMethod = StudioEqViewModel::class.java.getDeclaredMethod(
            "applyAdaptationSafely",
            SongIqEngine.AdaptationResult::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }

        cancelMethod.invoke(vm)
        applyMethod.invoke(vm, forcedPodcast, false, true)
        assertEquals(
            "aiSoundSeparationStrengthEnabled OFF must freeze soundSeparationStrength",
            1.10f,
            vm.uiState.value.soundSeparationStrength,
            0.001f
        )
        assertEquals(
            "6-Zone Mode must remain AUTO_AI while strength AI is OFF",
            SoundSeparationMode.AUTO_AI,
            vm.uiState.value.soundSeparationMode
        )
        assertEquals(
            "6-Zone Auto AI resolved mode must still adapt while strength AI is OFF",
            forcedPodcast.recommendedSeparationMode,
            vm.uiState.value.profile.resolvedAutoSeparationMode
        )

        // Verify persistence in StudioStorageRepository
        val repoDir = java.io.File(app.filesDir, "sep_strength_toggle_repo_${System.nanoTime()}").apply { mkdirs() }
        try {
            val repo = com.example.data.StudioStorageRepository(repoDir)
            repo.saveSettings(
                com.example.data.StudioStorageRepository.PersistedSettings(
                    aiSoundSeparationEnabled = true,
                    aiSoundSeparationStrengthEnabled = false
                )
            )
            val reloaded = com.example.data.StudioStorageRepository(repoDir).loadSettings()
            assertTrue(reloaded.aiSoundSeparationEnabled)
            assertFalse(reloaded.aiSoundSeparationStrengthEnabled)
        } finally {
            repoDir.deleteRecursively()
        }
    }

    @Test
    fun `5 - Manual soundSeparationStrength locks only strength without locking mode and unlocks cleanly`() {
        val vm = StudioEqViewModel(app)
        vm.setAiAccessEnabled(true)
        vm.setSectionAiSoundSeparation(true)
        vm.setAiSoundSeparationStrengthEnabled(true)
        vm.unlockDspManualOverrides()

        assertFalse(vm.uiState.value.userOverrodeSoundSeparationMode)
        assertFalse(vm.uiState.value.userOverrodeSoundSeparationStrength)

        // Tapping Natural / Studio / Ultra or dragging slider locks ONLY strength, never mode
        vm.setSoundSeparationStrength(1.30f)
        assertTrue(vm.uiState.value.userOverrodeSoundSeparationStrength)
        assertFalse(
            "Changing Separation Strength must NEVER lock userOverrodeSoundSeparationMode",
            vm.uiState.value.userOverrodeSoundSeparationMode
        )

        // Independent unlock clears strength lock without disturbing mode state
        vm.unlockSoundSeparationStrengthOverride()
        assertFalse(vm.uiState.value.userOverrodeSoundSeparationStrength)
        assertFalse(vm.uiState.value.userOverrodeSoundSeparationMode)

        // Verify unlockFlowMapOverride() also clears strength lock
        vm.setSoundSeparationStrength(0.75f)
        assertTrue(vm.uiState.value.userOverrodeSoundSeparationStrength)
        vm.unlockFlowMapOverride()
        assertFalse(vm.uiState.value.userOverrodeSoundSeparationStrength)

        // Verify unlockDspManualOverrides() ("Unlock All" in PRO) clears strength lock
        vm.setSoundSeparationStrength(1.22f)
        assertTrue(vm.uiState.value.userOverrodeSoundSeparationStrength)
        vm.unlockDspManualOverrides()
        assertFalse(vm.uiState.value.userOverrodeSoundSeparationStrength)
    }
}

