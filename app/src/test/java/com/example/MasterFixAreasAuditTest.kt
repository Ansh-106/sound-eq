package com.example

import android.app.Application
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.dsp.AbsoluteSoundManifold1B
import com.example.dsp.CentroidBankEngine
import com.example.dsp.HardwareDspController
import com.example.dsp.Master360MotionEngine
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.SpeakerCoordinate
import com.example.ui.components.SectionAiHeaderControls
import com.example.ui.theme.StudioEqTheme
import com.example.viewmodel.StudioEqViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.PI
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MasterFixAreasAuditTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        StudioAudioRuntime.onTeleportPhaseSyncCallback = null
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Studio Mastering Reference",
                artist = "Studio EQ",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        StudioAudioRuntime.applyHardwareProfile(
            profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH),
            effectiveTarget = AudioTarget.BLUETOOTH,
            bypass = false,
            clippingGuard = true
        )
    }

    @After
    fun tearDown() {
        StudioAudioRuntime.onTeleportPhaseSyncCallback = null
        StudioAudioRuntime.updateAudioActive(false)
    }

    @Test
    fun dolbySynergy_proportionallyRemapsWidthAndRoom_insteadOfFlatClamping() {
        val wLow = HardwareDspController.remapDolbyWidth(0.95f)
        val wMid = HardwareDspController.remapDolbyWidth(1.18f)
        val wHigh = HardwareDspController.remapDolbyWidth(1.45f)
        assertTrue("Remapped widths must be strictly increasing in [0.88, 1.08]: $wLow, $wMid, $wHigh", wLow < wMid && wMid < wHigh)
        assertTrue(wLow in 0.88f..1.08f)
        assertTrue(wHigh in 0.88f..1.08f)

        val rLow = HardwareDspController.remapDolbyRoom(0.10f)
        val rMid = HardwareDspController.remapDolbyRoom(0.24f)
        val rHigh = HardwareDspController.remapDolbyRoom(0.38f)
        assertTrue("Remapped rooms must be strictly increasing in [0.04, 0.12]: $rLow, $rMid, $rHigh", rLow < rMid && rMid < rHigh)
        assertTrue(rLow in 0.04f..0.12f)
        assertTrue(rHigh in 0.04f..0.12f)

        val dir = File(app.cacheDir, "dolby_remap_${System.nanoTime()}").apply { mkdirs() }
        try {
            val songIq = SongIqEngine(CentroidBankEngine(dir))
            val baseProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH)

            val podcastRes = songIq.synthesizeForTrack(
                track = MediaTrackInfo(title = "Spoken Word Interview Podcast", artist = "Host", genre = "Podcast", isPlaying = true),
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = baseProfile,
                fft7 = floatArrayOf(0.45f, 0.55f, 0.85f, 1.30f, 1.20f, 0.85f, 0.60f),
                userOverrodeMaster = false,
                userOverrodeBeta = false,
                dolbySynergyActive = true,
                outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
            )
            val edmRes = songIq.synthesizeForTrack(
                track = MediaTrackInfo(title = "Festival Big Room EDM Synth Anthem", artist = "DJ", genre = "EDM", isPlaying = true),
                effectiveTarget = AudioTarget.BLUETOOTH,
                currentProfile = baseProfile,
                fft7 = floatArrayOf(1.30f, 1.25f, 0.90f, 0.95f, 1.05f, 1.25f, 1.35f),
                userOverrodeMaster = false,
                userOverrodeBeta = false,
                dolbySynergyActive = true,
                outputKind = ConnectedOutputKind.BLUETOOTH_HEADPHONES
            )

            assertTrue(podcastRes.spatialWidth in 0.88f..1.08f)
            assertTrue(edmRes.spatialWidth in 0.88f..1.08f)
            assertTrue(podcastRes.msImagerWidth in 0.88f..1.08f)
            assertTrue(edmRes.msImagerWidth in 0.88f..1.08f)
            assertTrue(podcastRes.spatialRoomSize in 0.04f..0.12f)
            assertTrue(edmRes.spatialRoomSize in 0.04f..0.12f)
            assertTrue(
                "Dolby Synergy width must scale proportionally (podcast=${podcastRes.spatialWidth} < edm=${edmRes.spatialWidth})",
                podcastRes.spatialWidth < edmRes.spatialWidth
            )
            assertTrue(
                "Dolby Synergy M/S width must scale proportionally (podcast=${podcastRes.msImagerWidth} < edm=${edmRes.msImagerWidth})",
                podcastRes.msImagerWidth < edmRes.msImagerWidth
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun quickEnhancers_autoClearOverrideOnUnpin_andUnlockAllReportsDisabledModules() {
        val vm = StudioEqViewModel(app)
        vm.setAiAccessEnabled(true)

        // 1. Toggle Punch Bass ON -> locks enhancers; toggling OFF clears userOverrodeEnhancers
        if (vm.uiState.value.profile.bassBoost) vm.toggleBassBoost()
        vm.toggleBassBoost()
        assertTrue(vm.uiState.value.userPinnedBassBoost)
        assertTrue(vm.uiState.value.userOverrodeEnhancers)
        vm.toggleBassBoost()
        assertFalse(vm.uiState.value.userPinnedBassBoost)
        assertFalse("Unpinning the only enhancer must auto-clear userOverrodeEnhancers", vm.uiState.value.userOverrodeEnhancers)

        // 2. Pin two enhancers: turning off one keeps override until second is also turned off
        if (vm.uiState.value.profile.vocalClarity) vm.toggleVocalClarity()
        vm.toggleBassBoost()
        vm.toggleVocalClarity()
        assertTrue(vm.uiState.value.userOverrodeEnhancers)
        vm.toggleBassBoost()
        assertTrue("Second pinned enhancer must keep userOverrodeEnhancers true", vm.uiState.value.userOverrodeEnhancers)
        vm.toggleVocalClarity()
        assertFalse("Unpinning last enhancer must clear userOverrodeEnhancers", vm.uiState.value.userOverrodeEnhancers)

        // 3. Disable a module AI toggle in PRO and tap Unlock All -> snackbar warns about disabled module
        vm.setSectionAiMasterDsp(false)
        vm.unlockDspManualOverrides()
        val msg = vm.uiState.value.snackbarMessage ?: ""
        assertTrue("Expected disabled module warning in snackbar, got: $msg", msg.contains("Module AI OFF") && msg.contains("Master DSP"))
    }

    @Test
    fun sectionHeaderLockChip_showsConcisePinnedWithoutDuplication() {
        composeRule.setContent {
            StudioEqTheme(darkTheme = true) {
                SectionAiHeaderControls(
                    sectionKey = "enhancers",
                    title = "PREAMP & QUICK ENHANCERS",
                    subtitle = "Pinned • AI builds around it",
                    masterAiEnabled = true,
                    sectionAiEnabled = true,
                    manualLocked = true,
                    onToggleSectionAi = {},
                    onUnlockForAi = {}
                )
            }
        }
        composeRule.onNodeWithTag("manual_lock_pill_enhancers").assertIsDisplayed()
        composeRule.onNodeWithText("Pinned").assertIsDisplayed()
        composeRule.onNodeWithText("Unlock for AI").assertIsDisplayed()
        composeRule.onNodeWithText("Pinned • AI builds around it").assertIsDisplayed()
    }

    @Test
    fun masterTeleport_enforces8sCooldown_syncsLandingPhase_andGlidesOver150Ms() {
        val anchor = SpeakerCoordinate(0.50f, 0.50f)

        // 1. Mid-range / vocal spike must NOT trigger transient teleport
        val mildSpike = Master360MotionEngine.evaluateLiveTransientTeleport(
            currentFft7 = floatArrayOf(1.1f, 1.1f, 1.0f, 1.6f, 1.5f, 1.0f, 1.0f),
            previousFft7 = floatArrayOf(1.0f, 1.0f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f),
            trackTitle = "Pop Dance Hit",
            trackFlavor = "Modern Vocal",
            effectiveTarget = AudioTarget.BLUETOOTH,
            anchor = anchor,
            radius = 0.25f,
            teleportStep = 0,
            nowMs = 10_000L,
            lastTeleportMs = 0L
        )
        assertNull("Small/vocal-only spike must not teleport", mildSpike)

        // 2. Strong bass drop triggers teleport, then 8s cooldown suppresses immediate repeat
        val dropTeleport = Master360MotionEngine.evaluateLiveTransientTeleport(
            currentFft7 = floatArrayOf(1.85f, 1.75f, 0.9f, 0.9f, 0.9f, 1.0f, 1.0f),
            previousFft7 = floatArrayOf(0.85f, 0.85f, 0.9f, 0.9f, 0.9f, 1.0f, 1.0f),
            trackTitle = "Festival Bass Drop",
            trackFlavor = "Sub-Bass Punch",
            effectiveTarget = AudioTarget.BLUETOOTH,
            anchor = anchor,
            radius = 0.25f,
            teleportStep = 0,
            nowMs = 10_000L,
            lastTeleportMs = Long.MIN_VALUE
        )
        assertNotNull(dropTeleport)
        val blockedByCooldown = Master360MotionEngine.evaluateLiveTransientTeleport(
            currentFft7 = floatArrayOf(1.85f, 1.75f, 0.9f, 0.9f, 0.9f, 1.0f, 1.0f),
            previousFft7 = floatArrayOf(0.85f, 0.85f, 0.9f, 0.9f, 0.9f, 1.0f, 1.0f),
            trackTitle = "Festival Bass Drop",
            trackFlavor = "Sub-Bass Punch",
            effectiveTarget = AudioTarget.BLUETOOTH,
            anchor = anchor,
            radius = 0.25f,
            teleportStep = 1,
            nowMs = 15_000L,
            lastTeleportMs = 10_000L
        )
        assertNull("Repeat teleport within 8s cooldown must be blocked", blockedByCooldown)

        // 3. Runtime landing phase sync + 150ms smooth glide steps
        var callbackPhase = -1f
        StudioAudioRuntime.onTeleportPhaseSyncCallback = { p -> callbackPhase = p }
        StudioAudioRuntime.configureMaster360Orbit(true, MasterOrbitMode.AI_SMART, 0.55f, 0.25f)
        StudioAudioRuntime.updateAudioActive(true)
        StudioAudioRuntime.updateLiveMasterPosition(0.50f, 0.50f, applyHardwareDsp = false)

        val rightTarget = SpeakerCoordinate(0.75f, 0.50f)
        val rightDecision = dropTeleport!!.copy(teleportTarget = rightTarget)
        StudioAudioRuntime.applyAiMasterChoreography(rightDecision, isAudioActive = true, glideAsync = true)

        assertTrue("Teleport glide must start active", StudioAudioRuntime.isTeleportGlideActive)
        assertEquals((PI / 2.0).toFloat(), StudioAudioRuntime.teleportSyncPhaseRad, 0.02f)
        assertEquals(StudioAudioRuntime.teleportSyncPhaseRad, callbackPhase, 0.001f)
        assertTrue("Initial glide step moves partway toward rightTarget.x", StudioAudioRuntime.liveMasterPosition.value.x in 0.54f..0.60f)

        // Advance past 150ms -> arrives cleanly at target
        val futureMs = SystemClock.uptimeMillis() + StudioAudioRuntime.TELEPORT_GLIDE_DURATION_MS + 10L
        val stillGliding = StudioAudioRuntime.stepTeleportGlideZeroAlloc(futureMs)
        assertFalse(stillGliding)
        assertFalse(StudioAudioRuntime.isTeleportGlideActive)
        assertEquals(rightTarget.x, StudioAudioRuntime.liveMasterPosition.value.x, 0.001f)
        assertEquals(rightTarget.y, StudioAudioRuntime.liveMasterPosition.value.y, 0.001f)

        // 4. Tightened surround cues bounds check
        val rearCue = Master360MotionEngine.computeSurroundCues(0.84f, 0.84f, anchor)
        assertTrue(rearCue.lrPanOffset in -0.22f..0.22f)
        assertTrue(rearCue.rearPinnaShadeDb in -0.8f..0.7f)
        assertTrue(rearCue.rearWarmthDb in -0.2f..0.4f)
        assertTrue(rearCue.frontAirBoostDb in -0.3f..0.7f)
    }

    @Test
    fun liveSoundQuality_protectsVocalMidBands_softensMbcAndDeHarsh_andClampsPreampByPeakBoost() {
        val dir = File(app.cacheDir, "sound_quality_fix_${System.nanoTime()}").apply { mkdirs() }
        try {
            val manifold = AbsoluteSoundManifold1B(dir)
            val result = manifold.queryUnified(
                fft7 = floatArrayOf(1.25f, 1.20f, 0.85f, 1.00f, 1.00f, 1.15f, 1.25f),
                deviceCategory = DeviceCategory100M.OVER_EAR_IEM,
                appCategory = AbsoluteSoundManifold1B.AppAcousticCategory.MUSIC,
                bpm = 122f,
                onsetFlux = 0.25f,
                rmsEnergy = 0.85f,
                dolbySynergyActive = false,
                userPinnedBassBoost = false,
                userPinnedVocalClarity = false,
                userPinnedTrebleAir = false,
                userPinnedSpeakerProtection = false,
                trackTitle = "Lush Warm Pop Mix",
                trackArtist = "Studio"
            )
            // Vocal/mid indices 4..7 must not be dragged below -0.5 dB unless deeply resonant
            for (idx in 4..7) {
                assertTrue(
                    "Vocal/mid band $idx (${result.bands10[idx]} dB) must stay >= -0.5 dB",
                    result.bands10[idx] >= -0.5f
                )
            }
            val maxPos = result.bands10.maxOrNull()?.coerceAtLeast(0f) ?: 0f
            assertTrue(
                "Preamp (${result.preampDb}) must be proportional and >= -1.2 dB (maxPos=$maxPos)",
                result.preampDb in -1.2f..0.0f
            )

            // Verify clean MBC makeup gain boost & soft ratios in HardwareDspController
            val controller = HardwareDspController()
            val btProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH)
            val subSpec = controller.resolveMbcBandSpec(0, btProfile, isBtTarget = true, glue = 0.6f, punch = 0.5f, deHarsh = 0.5f, spatialActive = true, dolbySynergyActive = false)
            val vocalSpec = controller.resolveMbcBandSpec(2, btProfile, isBtTarget = true, glue = 0.6f, punch = 0.5f, deHarsh = 0.5f, spatialActive = true, dolbySynergyActive = false)
            val airSpec = controller.resolveMbcBandSpec(3, btProfile, isBtTarget = true, glue = 0.6f, punch = 0.5f, deHarsh = 0.5f, spatialActive = true, dolbySynergyActive = false)
            assertTrue("Sub MBC makeup must boost cleanly (> 1.2 dB): ${subSpec.postGainDb}", subSpec.postGainDb >= 1.2f)
            assertTrue("Vocal MBC makeup must boost cleanly (> 1.4 dB): ${vocalSpec.postGainDb}", vocalSpec.postGainDb >= 1.4f)
            assertTrue("Air MBC makeup must boost cleanly (> 1.2 dB): ${airSpec.postGainDb}", airSpec.postGainDb >= 1.2f)
            assertTrue("MBC ratios must stay musical <= 2.4:1", subSpec.ratio <= 2.4f && vocalSpec.ratio <= 2.4f && airSpec.ratio <= 2.4f)
        } finally {
            dir.deleteRecursively()
        }
    }
}
