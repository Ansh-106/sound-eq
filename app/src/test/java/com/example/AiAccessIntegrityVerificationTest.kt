package com.example

import android.app.Application
import android.media.AudioDeviceInfo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.model.AudioTarget
import com.example.model.DeviceProfile
import com.example.model.MediaTrackInfo
import com.example.model.SpeakerNode
import com.example.viewmodel.StudioEqViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiAccessIntegrityVerificationTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false
        StudioAudioRuntime.resetDolbyAutoSyncState()
        StudioAudioRuntime.updateLockedFlowNodes(emptySet())
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony WH-1000XM5", app)
    }

    @After
    fun tearDown() {
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false
        StudioAudioRuntime.resetDolbyAutoSyncState()
        StudioAudioRuntime.updateLockedFlowNodes(emptySet())
    }

    @Test
    fun lockingSubBassExciter_keepsSubExciterLocked_whileMsImagerGlueAndLimiterStillAdaptViaAi() {
        val iq = StudioAudioRuntime.getSongIqEngine(app)
        val pinnedProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            msImagerEnabled = false,
            msImagerWidth = 0.62f,
            subExciterEnabled = true,
            subExciterAmount = 0.17f,
            multibandGlueEnabled = true,
            multibandGlueAmount = 0.11f,
            truePeakLimiterEnabled = true,
            limiterCeilingDb = -1.9f
        )

        // Simulate user manually locking Sub-Bass Exciter (which sets BOTH userOverrodeSubExciter and userOverrodeIndustryRack = true)
        val result = iq.synthesizeForTrack(
            track = MediaTrackInfo(
                title = "Festival Mainstage EDM Drop",
                artist = "Martin Garrix",
                packageName = "com.spotify.music",
                isPlaying = true
            ),
            effectiveTarget = AudioTarget.BLUETOOTH,
            currentProfile = pinnedProfile,
            fft7 = floatArrayOf(1.65f, 1.50f, 0.95f, 0.90f, 1.05f, 1.30f, 1.40f),
            userOverrodeMaster = false,
            userOverrodeBeta = false,
            userOverrodeIndustryRack = true,
            userOverrodeMsImager = false,
            userOverrodeSubExciter = true,
            userOverrodeMultibandGlue = false,
            userOverrodeTruePeakLimiter = false,
            aiAllowsIndustryRack = true,
            aiAllowsMsImager = true,
            aiAllowsSubExciter = true,
            aiAllowsMultibandGlue = true,
            aiAllowsTruePeakLimiter = true,
            dolbySynergyActive = false
        )

        // Sub-Bass Exciter MUST stay locked at user's manual values
        assertEquals(pinnedProfile.subExciterEnabled, result.subExciterEnabled)
        assertEquals(pinnedProfile.subExciterAmount, result.subExciterAmt, 0.001f)

        // The other three Industry Rack processors MUST still adapt via AI
        assertTrue("M/S Imager must still be enabled by AI", result.msImagerEnabled)
        assertTrue(
            "M/S Imager width (${result.msImagerWidth}) must adapt away from pinned ${pinnedProfile.msImagerWidth}",
            abs(result.msImagerWidth - pinnedProfile.msImagerWidth) > 0.05f
        )
        assertTrue(
            "Multiband Glue (${result.multibandGlueAmt}) must adapt away from pinned ${pinnedProfile.multibandGlueAmount}",
            abs(result.multibandGlueAmt - pinnedProfile.multibandGlueAmount) > 0.05f
        )
        assertTrue(
            "True-Peak Limiter ceiling (${result.limiterCeilingDb}) must adapt away from pinned ${pinnedProfile.limiterCeilingDb}",
            abs(result.limiterCeilingDb - pinnedProfile.limiterCeilingDb) > 0.1f
        )
    }

    @Test
    fun unlockDspManualOverrides_unlocksAllSectionsIncludingFlowAndLockedFlowNodes() {
        val vm = StudioEqViewModel(app)

        // Lock multiple sections including Sub-Bass Exciter, EQ band, and [FLOW] map + node
        vm.setSubExciterAmount(0.25f)
        vm.setBandGain(2, 3.5f)
        vm.toggleCustomRouteNode(SpeakerNode.SUB.key)

        assertTrue(vm.uiState.value.userOverrodeSubExciter)
        assertTrue(vm.uiState.value.userOverrodeIndustryRack)
        assertTrue(vm.uiState.value.userOverrodeTenBand)
        assertTrue(vm.uiState.value.userOverrodeFlowMap)
        assertTrue(vm.uiState.value.lockedFlowNodes.contains(SpeakerNode.SUB.key))
        assertTrue(StudioAudioRuntime.activeLockedFlowNodes.contains(SpeakerNode.SUB.key))

        // Trigger "Unlock All" in PRO tab
        vm.unlockDspManualOverrides()

        val unlocked = vm.uiState.value
        assertFalse("userOverrodePresets must be cleared", unlocked.userOverrodePresets)
        assertFalse("userOverrodeTenBand must be cleared", unlocked.userOverrodeTenBand)
        assertFalse("userOverrodeFifteenBand must be cleared", unlocked.userOverrodeFifteenBand)
        assertFalse("userOverrodePeq must be cleared", unlocked.userOverrodePeq)
        assertFalse("userOverrodeMasterDsp must be cleared", unlocked.userOverrodeMasterDsp)
        assertFalse("userOverrodeIndustryRack must be cleared", unlocked.userOverrodeIndustryRack)
        assertFalse("userOverrodeMsImager must be cleared", unlocked.userOverrodeMsImager)
        assertFalse("userOverrodeSubExciter must be cleared", unlocked.userOverrodeSubExciter)
        assertFalse("userOverrodeMultibandGlue must be cleared", unlocked.userOverrodeMultibandGlue)
        assertFalse("userOverrodeTruePeakLimiter must be cleared", unlocked.userOverrodeTruePeakLimiter)
        assertFalse("userOverrodeBetaDsp must be cleared", unlocked.userOverrodeBetaDsp)
        assertFalse("userOverrodeSpatial must be cleared", unlocked.userOverrodeSpatial)
        assertFalse("userOverrodeStereoLayout must be cleared", unlocked.userOverrodeStereoLayout)
        assertFalse("userOverrodeFlowMap MUST be cleared by Unlock All", unlocked.userOverrodeFlowMap)
        assertTrue("lockedFlowNodes MUST be empty after Unlock All", unlocked.lockedFlowNodes.isEmpty())
        assertTrue(
            "StudioAudioRuntime.activeLockedFlowNodes MUST be cleared by Unlock All",
            StudioAudioRuntime.activeLockedFlowNodes.isEmpty()
        )
    }

    @Test
    fun turningMasterAiAccessOff_freezesAllSections_andCancelsPendingBtVideoDebounce() {
        val vm = StudioEqViewModel(app)
        vm.setAiAccessEnabled(true)

        // Ensure BT output + Instagram Reel video track schedules the 350 ms BT debounce job
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Boult BassBox", app)
        val cancelledBefore = vm.btVideoTrackDebounceCancelledCount
        val executedBefore = vm.btVideoTrackDebounceExecutedCount

        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Reel Clip #42",
                artist = "Creator",
                packageName = "com.instagram.android",
                isPlaying = true
            )
        )
        // Give collector a brief moment to schedule the 350 ms debounce coroutine, then turn AI OFF immediately
        Thread.sleep(50)
        val profileSnapshotBeforeOff = vm.uiState.value.profile
        vm.setAiAccessEnabled(false)

        assertFalse("Master aiAccessEnabled must be false", vm.uiState.value.aiAccessEnabled)
        assertFalse("aiAutoEqEnabled must be false", vm.uiState.value.aiAutoEqEnabled)
        assertFalse("smartAutoActive must be false", vm.uiState.value.smartAutoActive)
        assertTrue(
            "Pending BT video debounce job must be cancelled when AI Access turns OFF",
            vm.btVideoTrackDebounceCancelledCount >= cancelledBefore
        )

        // Wait well past the 350 ms debounce window and assert debounced SongIq NEVER ran and profile stayed frozen
        Thread.sleep(480)
        assertEquals(
            "Cancelled BT video debounce job must NOT execute after AI Access turned OFF",
            executedBefore,
            vm.btVideoTrackDebounceExecutedCount
        )
        assertNotEquals(true, vm.uiState.value.aiAccessEnabled)
        assertEquals(profileSnapshotBeforeOff.bands, vm.uiState.value.profile.bands)
        assertEquals(profileSnapshotBeforeOff.masterDsp, vm.uiState.value.profile.masterDsp)
        assertEquals(profileSnapshotBeforeOff.betaDsp, vm.uiState.value.profile.betaDsp)
        assertEquals(profileSnapshotBeforeOff.msImagerWidth, vm.uiState.value.profile.msImagerWidth, 0.0001f)
        assertEquals(profileSnapshotBeforeOff.subExciterAmount, vm.uiState.value.profile.subExciterAmount, 0.0001f)
        assertEquals(profileSnapshotBeforeOff.multibandGlueAmount, vm.uiState.value.profile.multibandGlueAmount, 0.0001f)
        assertEquals(profileSnapshotBeforeOff.limiterCeilingDb, vm.uiState.value.profile.limiterCeilingDb, 0.0001f)
    }
}
