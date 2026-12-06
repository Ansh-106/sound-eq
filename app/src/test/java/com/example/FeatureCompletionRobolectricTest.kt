package com.example

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.audio.StudioAudioRuntime
import com.example.data.StudioStorageRepository
import com.example.dsp.HardwareDspController
import com.example.model.AudioTarget
import com.example.model.DeviceProfile
import com.example.model.EqMode
import com.example.model.MediaTrackInfo
import com.example.model.PeqFilterType
import com.example.model.StudioPreset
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FeatureCompletionRobolectricTest {

    @Before
    fun resetRuntime() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "studio_eq_data").deleteRecursively()
        StudioAudioRuntime.onOutputDeviceChanged = null
        StudioAudioRuntime.onLiveSpectrumFrame = null
        StudioAudioRuntime.bluetoothConnectGrantedOverride = null
        StudioAudioRuntime.hardwareDsp.simulatedDolbyAtmosOverride = null
        StudioAudioRuntime.updateUiForeground(true)
        StudioAudioRuntime.updateScreenInteractive(true)
        StudioAudioRuntime.updateTrack(MediaTrackInfo())
        StudioAudioRuntime.updateAudioActive(false)
        StudioAudioRuntime.applyHardwareProfile(
            profile = DeviceProfile.defaultFor(AudioTarget.PHONE_SPEAKER),
            effectiveTarget = AudioTarget.PHONE_SPEAKER,
            bypass = false,
            clippingGuard = true
        )
        StudioAudioRuntime.updateDetectedOutput(
            target = AudioTarget.PHONE_SPEAKER,
            deviceName = "Phone Internal Speaker"
        )
    }

    @Test
    fun firebaseAndCredentialSignInAreCompletelyRemoved_andLocalPersistenceWorksOffline() {
        val forbiddenClasses = listOf(
            "com.example.data.FirebaseCloudSyncRepository",
            "com.google.firebase.firestore.FirebaseFirestore",
            "com.google.firebase.auth.FirebaseAuth",
            "androidx.credentials.CredentialManager"
        )
        for (fqcn in forbiddenClasses) {
            val found = runCatching { Class.forName(fqcn) }.isSuccess
            assertFalse("Forbidden cloud/auth class must not exist on classpath: $fqcn", found)
        }

        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        vm.setBandGain(2, 4.5f)
        vm.saveCurrentAsUserPreset("Offline Studio Curve")
        assertTrue(vm.uiState.value.userPresets.any { it.title == "Offline Studio Curve" })

        val repoDir = File(app.filesDir, "studio_eq_data")
        val storage = com.example.data.StudioStorageRepository(repoDir)
        for (i in 0 until 40) {
            if (storage.loadUserPresets().any { it.title == "Offline Studio Curve" }) break
            Thread.sleep(25)
        }
        val vmReloaded = StudioEqViewModel(app)
        assertTrue(
            "User presets must persist offline across restarts via local storage",
            vmReloaded.uiState.value.userPresets.any { it.title == "Offline Studio Curve" }
        )
    }

    @Test
    fun equalizerApoTxtImportAndExport_clampsPreampAndParsesPeqAndGraphicEqRoundTrip() {
        val apoParametricTxt = """
            # AutoEQ / Equalizer APO Test
            Preamp: -4.5 dB
            Filter 1: ON PK Fc 63 Hz Gain 4.2 dB Q 1.41
            Filter 2: ON LS Fc 31 Hz Gain 18.0 dB Q 0.71
            Filter 3: ON HS Fc 12000 Hz Gain -15.5 dB Q 0.85
            Filter 4: OFF PK Fc 1000 Hz Gain -5.0 dB Q 2.0
        """.trimIndent()

        val parsedPeq = StudioStorageRepository.parseEqualizerApoTxt(apoParametricTxt, "Sony_WH1000XM5_APO.txt")
        assertNotNull(parsedPeq)
        parsedPeq!!
        assertEquals("Sony_WH1000XM5_APO", parsedPeq.title)
        assertEquals(EqMode.PARAMETRIC, parsedPeq.eqMode)
        assertTrue("Preamp must stay clamped -2.0..0.0 dB", parsedPeq.preampDb in -2.0f..0.0f)
        assertEquals(-2.0f, parsedPeq.preampDb, 0.001f)
        val peq = parsedPeq.peqBands!!
        assertTrue(peq.size >= 3)
        val f63 = peq.first { it.centerHz == 63 }
        val f31 = peq.first { it.centerHz == 31 }
        val f12k = peq.first { it.centerHz == 12000 }
        assertEquals(PeqFilterType.PEAK, f63.filterType)
        assertEquals(4.2f, f63.gainDb, 0.01f)
        assertEquals(12.0f, f31.gainDb, 0.01f) // Clamped +18 -> +12 dB
        assertEquals(PeqFilterType.LOW_SHELF, f31.filterType)
        assertEquals(-12.0f, f12k.gainDb, 0.01f) // Clamped -15.5 -> -12 dB
        assertEquals(PeqFilterType.HIGH_SHELF, f12k.filterType)
        assertTrue("Disabled Filter 4 (OFF) must not inject -5 dB cut", peq.none { it.centerHz == 1000 && it.gainDb < -1f })

        val graphicEqTxt = """
            Preamp: -1.3 dB
            GraphicEQ: 25 2.0; 40 3.0; 100 1.5; 1000 -2.0; 16000 4.0
        """.trimIndent()
        val parsedGraphic = StudioStorageRepository.parseEqualizerApoTxt(graphicEqTxt, "Harman_15Band.txt")
        assertNotNull(parsedGraphic)
        assertEquals(EqMode.FIFTEEN_BAND, parsedGraphic!!.eqMode)
        assertEquals(-1.3f, parsedGraphic.preampDb, 0.01f)
        val bands15 = parsedGraphic.bands15!!
        assertEquals(15, bands15.size)
        assertEquals(2.0f, bands15[0], 0.1f)
        assertEquals(-2.0f, bands15[8], 0.1f) // 1000 Hz index in 15-band

        // Round-trip through ViewModel import & export
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        assertTrue(vm.importEqualizerApoPreset(apoParametricTxt, "Imported_IEM.txt"))
        assertEquals(EqMode.PARAMETRIC, vm.uiState.value.profile.eqMode)

        val (exportFileName, exportedTxt) = vm.buildEqualizerApoExportPayload()
        assertTrue(exportFileName.endsWith(".txt"))
        assertTrue(exportedTxt.contains("Preamp:"))
        assertTrue(exportedTxt.contains("Filter 1:"))
        val reimported = StudioStorageRepository.parseEqualizerApoTxt(exportedTxt, exportFileName)
        assertNotNull(reimported)
        assertEquals(EqMode.PARAMETRIC, reimported!!.eqMode)
    }

    @Test
    fun perAppAutoProfiles_switchAutomaticallyAndHonorEnabledToggle() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        assertTrue(vm.uiState.value.perAppAutoProfilesEnabled)

        vm.upsertPerAppRule("com.google.android.youtube", "YouTube", "master:3", "Vocal Clarity")
        vm.upsertPerAppRule("com.netflix.mediaclient", "Netflix", "master:5", "Cinema Surround")
        vm.upsertPerAppRule("com.pubg.imobile", "BGMI", "fps_esports", "FPS Esports Spatial")

        // Simulate YouTube playback
        vm.applyPerAppRuleFromTest(
            MediaTrackInfo(title = "Podcast Ep 1", artist = "Creator", packageName = "com.google.android.youtube", isPlaying = true)
        )
        assertEquals("App Auto: YouTube -> Vocal Clarity", vm.uiState.value.activePerAppRuleLabel)
        assertEquals(com.example.model.MasterDspMode.VOCAL_CLARITY, vm.uiState.value.profile.masterDsp)

        // Simulate Netflix playback (with empty title, packageName still triggers rule!)
        vm.applyPerAppRuleFromTest(
            MediaTrackInfo(title = "", artist = "", packageName = "com.netflix.mediaclient", isPlaying = true)
        )
        assertEquals("App Auto: Netflix -> Cinema Surround", vm.uiState.value.activePerAppRuleLabel)
        assertEquals(com.example.model.MasterDspMode.CINEMA_SURROUND, vm.uiState.value.profile.masterDsp)

        // Disable Per-App Auto-Profiles -> switching app no longer overrides active preset
        vm.togglePerAppAutoProfiles()
        assertFalse(vm.uiState.value.perAppAutoProfilesEnabled)
        vm.applyPerAppRuleFromTest(
            MediaTrackInfo(title = "Match", artist = "", packageName = "com.pubg.imobile", isPlaying = true)
        )
        assertEquals(com.example.model.MasterDspMode.CINEMA_SURROUND, vm.uiState.value.profile.masterDsp)

        // Remove rule cleanly
        vm.removePerAppRule("com.google.android.youtube")
        assertTrue(vm.uiState.value.perAppProfileRules.none { it.packageName == "com.google.android.youtube" })
    }

    @Test
    fun eqModes10And15AndPeq_loudnessMatchedBypass_rtaBins_andQuickSettingsTileWorkCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = StudioEqViewModel(app)
        val dsp = HardwareDspController()

        // 1. Switch across 10-Band, 15-Band & PEQ
        vm.setEqMode(EqMode.FIFTEEN_BAND)
        assertEquals(EqMode.FIFTEEN_BAND, vm.uiState.value.profile.eqMode)
        vm.setBandGain15(1, 5.2f)
        assertEquals(5.2f, vm.uiState.value.profile.bands15[1], 0.01f)
        val preEq15 = dsp.buildEffectivePreEqBands(vm.uiState.value.profile, AudioTarget.BLUETOOTH, 15)
        assertEquals(15, preEq15.size)
        for (i in 1 until preEq15.size) {
            assertTrue("15-band cutoffs must be strictly monotonic", preEq15[i].first > preEq15[i - 1].first)
        }

        vm.setEqMode(EqMode.PARAMETRIC)
        assertEquals(EqMode.PARAMETRIC, vm.uiState.value.profile.eqMode)
        vm.updatePeqBand(0, centerHz = 85, gainDb = 6.0f, q = 2.2f, filterType = PeqFilterType.PEAK, enabled = true)
        val updatedPeq = vm.uiState.value.profile.peqBands[0]
        assertEquals(85, updatedPeq.centerHz)
        assertEquals(6.0f, updatedPeq.gainDb, 0.01f)
        assertEquals(2.2f, updatedPeq.q, 0.01f)
        val preEqPeq = dsp.buildEffectivePreEqBands(vm.uiState.value.profile, AudioTarget.WIRED_USB, 10)
        assertEquals(10, preEqPeq.size)
        for (i in 1 until preEqPeq.size) {
            assertTrue("PEQ cutoffs must be strictly monotonic", preEqPeq[i].first > preEqPeq[i - 1].first)
        }

        // 2. Loudness-matched A/B bypass computes valid negative compensation for boosted profile
        val boostedProfile = DeviceProfile.defaultFor(AudioTarget.BLUETOOTH).copy(
            bands = List(10) { 6.0f },
            preampDb = -1.5f
        )
        val matchGain = dsp.computeLoudnessMatchGainDb(boostedProfile, AudioTarget.BLUETOOTH, clippingGuard = true)
        assertTrue("Loudness match gain must stay bounded", matchGain in -6.0f..4.0f)
        vm.toggleLoudnessMatchedBypass()
        assertFalse(vm.uiState.value.loudnessMatchedBypass)
        vm.toggleLoudnessMatchedBypass()
        assertTrue(vm.uiState.value.loudnessMatchedBypass)

        // 3. Zero-allocation RTA 15-bin pipeline & idle zeroing
        vm.toggleRtaOverlay()
        assertFalse(vm.uiState.value.showRtaOverlay)
        vm.toggleRtaOverlay()
        assertTrue(vm.uiState.value.showRtaOverlay)
        StudioAudioRuntime.publishTelemetry(
            peakDb = -6.0f,
            levels = FloatArray(13) { 0.4f },
            dbs = FloatArray(13) { -14f },
            fft7 = FloatArray(7) { 1.0f },
            rta15 = FloatArray(15) { i -> (i + 1) / 15f }
        )
        assertEquals(15, StudioAudioRuntime.rtaBins.value.size)
        assertTrue(StudioAudioRuntime.rtaBins.value.all { it in 0f..1f })
        StudioAudioRuntime.clearLiveMeters()
        assertTrue(StudioAudioRuntime.rtaBins.value.all { it == 0f })

        // 4. Quick Settings Tile toggle updates runtime & restores cleanly on second tap
        val newBypass = StudioAudioRuntime.toggleBypassFromTile(app)
        assertTrue(newBypass)
        assertTrue(StudioAudioRuntime.activeBypass)
        val restored = StudioAudioRuntime.toggleBypassFromTile(app)
        assertFalse(restored)
        assertFalse(StudioAudioRuntime.activeBypass)
        dsp.release()
    }

    @Test
    fun androidManifestAndPermissions_stayPlayPolicyCompliantWithRealPostNotificationsState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
        )
        val requested = pkgInfo.requestedPermissions?.toSet() ?: emptySet()

        val forbiddenPermissions = listOf(
            "android.permission.WAKE_LOCK",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.QUERY_ALL_PACKAGES"
        )
        for (perm in forbiddenPermissions) {
            assertFalse("Disallowed permission $perm must not be present", requested.contains(perm))
        }

        val tileService = pkgInfo.services?.firstOrNull { it.name.endsWith("StudioEqTileService") }
        assertNotNull("StudioEqTileService must be declared in AndroidManifest.xml", tileService)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tileService?.permission)

        val vm = StudioEqViewModel(ApplicationProvider.getApplicationContext())
        vm.refreshPermissionsAndDiagnostics()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            assertTrue(vm.uiState.value.hasPostNotificationsPermission)
        }
    }
}

private fun StudioEqViewModel.applyPerAppRuleFromTest(track: MediaTrackInfo) {
    // Drive the same MediaTrackInfo pathway used by MediaSessionTrackListener
    val method = StudioEqViewModel::class.java.getDeclaredMethod("applyPerAppProfileIfMatched", MediaTrackInfo::class.java)
    method.isAccessible = true
    method.invoke(this, track)
}
