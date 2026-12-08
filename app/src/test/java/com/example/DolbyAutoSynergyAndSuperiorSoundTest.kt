package com.example

import android.app.Application
import android.media.AudioDeviceInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.dsp.HardwareDspController
import com.example.model.AudioTarget
import com.example.model.DeviceProfile
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.SoundSeparationMode
import com.example.viewmodel.StudioEqViewModel
import org.junit.After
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
class DolbyAutoSynergyAndSuperiorSoundTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        clearAllOemDolbySettings()
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false
        StudioAudioRuntime.resetDolbyAutoSyncState()
        StudioAudioRuntime.updateTrack(
            MediaTrackInfo(
                title = "Studio Mastering Reference",
                artist = "Studio EQ",
                packageName = "com.spotify.music",
                isPlaying = true
            )
        )
        StudioAudioRuntime.simulateOutputRoute(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony WH-1000XM5", app)
    }

    @After
    fun tearDown() {
        clearAllOemDolbySettings()
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled = false
        StudioAudioRuntime.resetDolbyAutoSyncState()
        StudioAudioRuntime.refreshDolbyAtmosState(app)
    }

    private fun clearAllOemDolbySettings() {
        val resolver = app.contentResolver
        for (key in HardwareDspController.DOLBY_SYSTEM_SETTING_KEYS) {
            Settings.System.putString(resolver, key, null)
        }
        for (key in HardwareDspController.DOLBY_GLOBAL_SETTING_KEYS) {
            Settings.Global.putString(resolver, key, null)
        }
    }

    @Test
    fun phoneDolbyAtmosOn_autoEnablesDolbySynergy_andAutoDisablesWhenPhoneDolbyTurnsOff() {
        val vm = StudioEqViewModel(app)

        // Initially phone Dolby Atmos is OFF -> Full Studio EQ Power Mode active, Synergy OFF
        val (initialDetected, _) = StudioAudioRuntime.refreshDolbyAtmosState(app)
        assertFalse("Phone Dolby Atmos must not be detected when system settings are OFF", initialDetected)
        assertFalse("Synergy must stay OFF when phone Dolby Atmos is OFF", StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)
        assertFalse(StudioAudioRuntime.dolbySynergyAutoEngaged.value)

        // 1. User turns Phone Dolby Atmos ON (Samsung One UI key: dolby_atmos_enabled = 1)
        Settings.System.putInt(app.contentResolver, "dolby_atmos_enabled", 1)
        val (samsungDetected, samsungLabel) = StudioAudioRuntime.refreshDolbyAtmosState(app)
        vm.refreshPermissionsAndDiagnostics()

        assertTrue("Samsung phone Dolby Atmos ON must be detected", samsungDetected)
        assertTrue("Label should identify Phone Dolby Atmos (got $samsungLabel)", samsungLabel.contains("Dolby", ignoreCase = true))
        assertTrue("Dolby Atmos Synergy MUST auto-enable when phone Dolby Atmos turns ON", StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)
        assertTrue("Hardware isDolbySynergyActive must be TRUE", StudioAudioRuntime.hardwareDsp.isDolbySynergyActive)
        assertTrue("dolbySynergyAutoEngaged must be TRUE", StudioAudioRuntime.dolbySynergyAutoEngaged.value)
        assertTrue("ViewModel UI state must reflect auto-enabled Dolby Synergy", vm.uiState.value.dolbyAtmosSynergyAuto)
        assertTrue("ViewModel UI state must reflect auto-engaged badge", vm.uiState.value.dolbySynergyAutoEngaged)

        // 2. User turns Phone Dolby Atmos OFF (dolby_atmos_enabled = 0)
        Settings.System.putInt(app.contentResolver, "dolby_atmos_enabled", 0)
        val (offDetected, _) = StudioAudioRuntime.refreshDolbyAtmosState(app)
        vm.refreshPermissionsAndDiagnostics()

        assertFalse("Phone Dolby Atmos OFF must clear detected flag", offDetected)
        assertFalse("Dolby Atmos Synergy MUST auto-disable when phone Dolby Atmos turns OFF", StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)
        assertFalse("Full Studio EQ Power Mode must unlock immediately", StudioAudioRuntime.hardwareDsp.isDolbySynergyActive)
        assertFalse(vm.uiState.value.dolbyAtmosSynergyAuto)
        assertFalse(vm.uiState.value.dolbySynergyAutoEngaged)

        // 3. Also verify Xiaomi/HyperOS (dolby_ds_state) & OnePlus/OPPO/Realme (oplus_dolby_enable)
        Settings.System.putInt(app.contentResolver, "dolby_ds_state", 1)
        val (xiaomiDetected, xiaomiLabel) = StudioAudioRuntime.refreshDolbyAtmosState(app)
        assertTrue("HyperOS/MIUI dolby_ds_state=1 must auto-enable Synergy", xiaomiDetected)
        assertTrue(xiaomiLabel.contains("HyperOS", ignoreCase = true))
        assertTrue(StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)
        Settings.System.putInt(app.contentResolver, "dolby_ds_state", 0)
        StudioAudioRuntime.refreshDolbyAtmosState(app)
        assertFalse(StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)

        Settings.Global.putString(app.contentResolver, "oplus_dolby_enable", "1")
        val (oplusDetected, oplusLabel) = StudioAudioRuntime.refreshDolbyAtmosState(app)
        assertTrue("Oplus/OnePlus/OPPO oplus_dolby_enable=1 must auto-enable Synergy", oplusDetected)
        assertTrue(oplusLabel.contains("Oplus", ignoreCase = true))
        assertTrue(StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)
    }

    @Test
    fun manualOverrideRespected_andFreshPhoneDolbyCycleReEngagesAutoSynergy() {
        val vm = StudioEqViewModel(app)

        // Phone Dolby turns ON -> auto-engages Synergy
        Settings.System.putInt(app.contentResolver, "dolby_atmos_enabled", 1)
        StudioAudioRuntime.refreshDolbyAtmosState(app)
        assertTrue(StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)

        // User explicitly turns Synergy OFF manually while phone Dolby is still ON
        vm.setDolbyAtmosSynergyAuto(false)
        assertFalse("Manual OFF must be honored while phone Dolby stays ON", StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)
        StudioAudioRuntime.refreshDolbyAtmosState(app)
        assertFalse("Subsequent poll while still ON must not fight user's manual OFF", StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)

        // User cycles phone Dolby OFF -> ON again -> auto-sync re-engages cleanly
        Settings.System.putInt(app.contentResolver, "dolby_atmos_enabled", 0)
        StudioAudioRuntime.refreshDolbyAtmosState(app)
        Settings.System.putInt(app.contentResolver, "dolby_atmos_enabled", 1)
        StudioAudioRuntime.refreshDolbyAtmosState(app)
        assertTrue("Fresh phone Dolby OFF->ON cycle must auto-enable Synergy again", StudioAudioRuntime.hardwareDsp.dolbySynergyAutoEnabled)
    }

    @Test
    fun fullStudioEqMode_measurablyOutperformsDolbySynergyMode_withZeroClipping() {
        val dsp = HardwareDspController()
        val profile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            masterDsp = MasterDspMode.CLUB_PUNCH,
            soundSeparationEnabled = true,
            soundSeparationMode = SoundSeparationMode.ELECTRONIC_EDM,
            spatializerEnabled = true,
            spatialWidth = 1.40f,
            msImagerEnabled = true,
            msImagerWidth = 1.38f,
            vocalClarity = true,
            trebleAir = true,
            multibandGlueEnabled = true,
            multibandGlueAmount = 0.75f,
            transientPunchAmount = 0.72f
        )

        // 1. 4-Band MBC Mastering advantage in Full Studio EQ vs Dolby Synergy
        val fullSub = dsp.resolveMbcBandSpec(0, profile, isBtTarget = false, dolbySynergyActive = false)
        val dolbySub = dsp.resolveMbcBandSpec(0, profile, isBtTarget = false, dolbySynergyActive = true)
        assertTrue("Full Studio EQ sub-bass MBC punch (${fullSub.postGainDb}) must exceed Dolby Synergy (${dolbySub.postGainDb})", fullSub.postGainDb > dolbySub.postGainDb)

        val fullMud = dsp.resolveMbcBandSpec(1, profile, isBtTarget = false, dolbySynergyActive = false)
        val dolbyMud = dsp.resolveMbcBandSpec(1, profile, isBtTarget = false, dolbySynergyActive = true)
        assertTrue("Full Studio EQ anti-mud cut (${fullMud.postGainDb}) must be cleaner than Dolby Synergy (${dolbyMud.postGainDb})", fullMud.postGainDb < dolbyMud.postGainDb)

        val fullVocal = dsp.resolveMbcBandSpec(2, profile, isBtTarget = false, dolbySynergyActive = false)
        val dolbyVocal = dsp.resolveMbcBandSpec(2, profile, isBtTarget = false, dolbySynergyActive = true)
        assertTrue("Full Studio EQ vocal clarity (${fullVocal.postGainDb}) must exceed Dolby Synergy (${dolbyVocal.postGainDb})", fullVocal.postGainDb > dolbyVocal.postGainDb)

        val fullAir = dsp.resolveMbcBandSpec(3, profile, isBtTarget = false, dolbySynergyActive = false)
        val dolbyAir = dsp.resolveMbcBandSpec(3, profile, isBtTarget = false, dolbySynergyActive = true)
        assertTrue("Full Studio EQ silky air sheen (${fullAir.postGainDb}) must exceed Dolby Synergy (${dolbyAir.postGainDb})", fullAir.postGainDb > dolbyAir.postGainDb)

        // 2. Stereo Separation, 3D Front/Rear Depth, and Vocal Center Lock across targets & volumes
        val targets = listOf(AudioTarget.BLUETOOTH, AudioTarget.WIRED_USB, AudioTarget.PHONE_SPEAKER)
        val volumes = listOf(0.20f, 0.60f, 0.95f)
        for (target in targets) {
            for (vol in volumes) {
                dsp.currentMusicVolumeRatio = vol
                val (fullL, fullR) = dsp.computeSeparatedChannelPostEq(
                    profile = profile,
                    effectiveTarget = target,
                    masterX = 0.72f,
                    masterY = 0.25f,
                    dolbySynergyActive = false
                )
                val (dolbyL, dolbyR) = dsp.computeSeparatedChannelPostEq(
                    profile = profile,
                    effectiveTarget = target,
                    masterX = 0.72f,
                    masterY = 0.25f,
                    dolbySynergyActive = true
                )

                // Zero NaN / clipping bounds
                assertTrue(fullL.all { it.isFinite() && it in -6.0f..6.0f })
                assertTrue(fullR.all { it.isFinite() && it in -6.0f..6.0f })
                assertTrue(dolbyL.all { it.isFinite() && it in -3.5f..3.5f })
                assertTrue(dolbyR.all { it.isFinite() && it in -3.5f..3.5f })

                // Dead-center vocal lock (Band 3: L == R)
                assertEquals("Vocals must stay dead-center in Full Studio EQ ($target)", fullL[3], fullR[3], 0.001f)
                assertEquals("Vocals must stay dead-center in Dolby Synergy ($target)", dolbyL[3], dolbyR[3], 0.001f)

                // Full Studio EQ must deliver wider instrument L/R separation than Dolby Synergy
                val fullSepDb = abs(fullR[4] - fullL[4])
                val dolbySepDb = abs(dolbyR[4] - dolbyL[4])
                assertTrue(
                    "Full Studio EQ separation ($fullSepDb dB) must beat Dolby Synergy ($dolbySepDb dB) on $target @ $vol",
                    fullSepDb > dolbySepDb + 1.0f
                )

                // Phone speaker excursion safety preserved
                if (target == AudioTarget.PHONE_SPEAKER) {
                    assertTrue("Phone speaker Band 0 excursion cut must stay <= -3.0 dB (got ${fullL[0]})", fullL[0] <= -3.0f)
                }
            }
        }
    }
}
