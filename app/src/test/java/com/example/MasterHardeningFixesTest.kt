package com.example

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.media.audiofx.AudioEffect
import com.example.audio.AudioTelemetryMonitor
import com.example.audio.StudioAudioRuntime
import com.example.audio.StudioAudioService
import com.example.audio.StudioEqPipeline
import com.example.data.StudioStorageRepository
import com.example.data.YouTubeAudioSearchClient
import com.example.dsp.AllGenreMusicManifold100M
import com.example.dsp.CentroidBankEngine
import com.example.dsp.DeviceAcousticManifold100M
import com.example.dsp.DeviceMediaAgent
import com.example.dsp.HardwareDspController
import com.example.dsp.PhoneSpeakerManifold5M
import com.example.dsp.SongIqEngine
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DetectedOutputDevice
import com.example.model.MasterDspMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.SoundSeparationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MasterHardeningFixesTest {

    @Test
    fun youTubeAudioSearchClient_blocksPrivateDnsRebinding_redirectSsrf_andPreservesMobileHeaders() {
        // 1. Custom DNS validator must reject loopback, link-local, RFC1918, CGNAT, multicast, ULA, and IPv4-mapped IPv6
        val forbiddenIps = listOf(
            "127.0.0.1",
            "10.0.0.1",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.1.42",
            "169.254.169.254",
            "100.64.0.1",
            "100.127.255.254",
            "224.0.0.1",
            "::1",
            "fe80::1",
            "fc00::1",
            "fd12:3456:789a::1",
            "::ffff:127.0.0.1",
            "::ffff:10.0.0.2"
        )
        for (ip in forbiddenIps) {
            val addr = InetAddress.getByName(ip)
            assertTrue("Expected $ip to be blocked as private/local", YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(addr))
            try {
                YouTubeAudioSearchClient.validateResolvedAddresses("rebind.example.com", listOf(addr))
                fail("Expected UnknownHostException for DNS resolution to $ip")
            } catch (_: UnknownHostException) {
                // Expected
            }
        }

        // Mixed public + private DNS response must also be rejected before socket open
        val publicAddr = InetAddress.getByName("142.250.190.78")
        val loopbackAddr = InetAddress.getByName("127.0.0.1")
        assertFalse(YouTubeAudioSearchClient.isPrivateOrLocalInetAddress(publicAddr))
        assertEquals(
            listOf(publicAddr),
            YouTubeAudioSearchClient.validateResolvedAddresses("www.youtube.com", listOf(publicAddr))
        )
        try {
            YouTubeAudioSearchClient.validateResolvedAddresses("rebind.example.com", listOf(publicAddr, loopbackAddr))
            fail("Mixed DNS answer containing loopback must be rejected")
        } catch (_: UnknownHostException) {
            // Expected
        }

        // 2. Redirect target validation blocks downgrades to http:// or redirects to internal/private hosts
        val origin = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        assertNull(YouTubeAudioSearchClient.validateRedirectTarget(origin, "http://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertNull(YouTubeAudioSearchClient.validateRedirectTarget(origin, "https://127.0.0.1/secret"))
        assertNull(YouTubeAudioSearchClient.validateRedirectTarget(origin, "https://169.254.169.254/latest/meta-data/"))
        assertNull(YouTubeAudioSearchClient.validateRedirectTarget(origin, "https://10.0.0.5/internal"))
        assertNull(YouTubeAudioSearchClient.validateRedirectTarget(origin, "https://100.64.1.1/cgnat"))
        assertNull(YouTubeAudioSearchClient.validateRedirectTarget(origin, "https://[fc00::1]/ula"))
        assertNull(YouTubeAudioSearchClient.validateRedirectTarget(origin, "https://localhost/admin"))
        assertEquals(
            "https://rr1---sn-example.googlevideo.com/videoplayback?itag=140",
            YouTubeAudioSearchClient.validateRedirectTarget(origin, "https://rr1---sn-example.googlevideo.com/videoplayback?itag=140")
        )
        assertEquals(
            "https://www.youtube.com/videoplayback?itag=140",
            YouTubeAudioSearchClient.validateRedirectTarget(origin, "/videoplayback?itag=140")
        )

        // 3. Mobile InnerTube User-Agent header preservation check
        assertTrue(
            YouTubeAudioSearchClient.hasCustomUserAgent(
                mapOf("user-agent" to listOf("com.google.ios.youtube/20.03.02"))
            )
        )
        assertFalse(
            YouTubeAudioSearchClient.hasCustomUserAgent(
                mapOf("Accept" to listOf("application/json"))
            )
        )

        // 4. Multi-client fallback trigger & InnerTube audio parser (prefers M4A/AAC over WEBM/OPUS)
        assertTrue(
            YouTubeAudioSearchClient.shouldTriggerInnerTubeFallback(
                IOException("The page needs to be reloaded.")
            )
        )
        assertTrue(
            YouTubeAudioSearchClient.shouldTriggerInnerTubeFallback(
                IOException("LOGIN_REQUIRED: Sign in to confirm you're not a bot")
            )
        )
        val innerTubeJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 160000,
                    "url": "https://rr1---sn-example.googlevideo.com/videoplayback?itag=251"
                  },
                  {
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": 128000,
                    "url": "https://rr1---sn-example.googlevideo.com/videoplayback?itag=140"
                  },
                  {
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": 256000,
                    "url": "http://127.0.0.1/blocked.m4a"
                  }
                ]
              }
            }
        """.trimIndent()
        val parsed = YouTubeAudioSearchClient.parseInnerTubeAudioCandidates(innerTubeJson)
        val selected = YouTubeAudioSearchClient.selectBestAudioStream(parsed)
        assertNotNull(selected)
        assertEquals("https://rr1---sn-example.googlevideo.com/videoplayback?itag=140", selected!!.url)
    }

    @Test
    fun clearLiveMeters_preserves6ZoneSeparationWeights_andRuntimeHandlesA2dpReleaseSafety() {
        val decoder = StudioAudioRuntime.instrumentDecoder
        val dsp = StudioAudioRuntime.hardwareDsp
        try {
            // Seed active 6-Zone Separation decoded instrument weights
            decoder.applyGenreFallbackWhenSilentZeroAlloc(
                soundSeparationMode = SoundSeparationMode.HIP_HOP_POP,
                masterX = 0.50f,
                masterY = 0.50f
            )
            dsp.updateDecodedInstrumentWeightsZeroAlloc(
                decoder = decoder,
                aiAccessEnabled = true,
                soundSeparationEnabled = true
            )
            val vocalBefore = dsp.decodedVocalCenterWeight
            val bassBefore = dsp.decodedKickDholSubWeight
            val melodyBefore = dsp.decodedBansuriMelodyWeight
            val airBefore = dsp.decodedPercussionAirWeight
            assertTrue("Expected live vocal separation weight > 0 before clearLiveMeters()", vocalBefore > 0.1f)
            assertTrue("Expected live bass separation weight > 0 before clearLiveMeters()", bassBefore > 0.1f)

            // Minimizing app / turning screen off invokes clearLiveMeters()
            StudioAudioRuntime.updateUiForeground(false)
            StudioAudioRuntime.updateScreenInteractive(false)
            StudioAudioRuntime.clearLiveMeters()

            // UI meters must reset, while HardwareDspController 6-Zone Separation weights stay intact
            assertEquals(-75f, StudioAudioRuntime.masterPeakDb.value, 0.01f)
            assertTrue(StudioAudioRuntime.rtaBins.value.all { it == 0f })
            assertEquals("Vocal separation weight must NOT be wiped by clearLiveMeters()", vocalBefore, dsp.decodedVocalCenterWeight, 0.0001f)
            assertEquals("Bass separation weight must NOT be wiped by clearLiveMeters()", bassBefore, dsp.decodedKickDholSubWeight, 0.0001f)
            assertEquals("Melody separation weight must NOT be wiped by clearLiveMeters()", melodyBefore, dsp.decodedBansuriMelodyWeight, 0.0001f)
            assertEquals("Air separation weight must NOT be wiped by clearLiveMeters()", airBefore, dsp.decodedPercussionAirWeight, 0.0001f)

            // Verify A2DP proxy delivered after releaseHardwareAndBanks() is closed immediately
            StudioAudioRuntime.releaseHardwareAndBanks()
            val closedLateProxy = AtomicBoolean(false)
            val stored = StudioAudioRuntime.onA2dpProxyConnectedForTest(proxy = null) {
                closedLateProxy.set(true)
            }
            assertFalse("Proxy arriving after releaseHardwareAndBanks() must not be stored", stored)
            assertTrue("Proxy arriving after releaseHardwareAndBanks() must be closed immediately", closedLateProxy.get())
        } finally {
            StudioAudioRuntime.resetRuntimeReleasedForTest()
            StudioAudioRuntime.updateUiForeground(true)
            StudioAudioRuntime.updateScreenInteractive(true)
        }
    }

    @Test
    fun audioEffectSessionValidation_andSilentFallbackRecovery_workDeterministically() {
        // Exported AudioEffect broadcast validation
        assertTrue(
            "Matching active track package must be accepted",
            StudioAudioService.shouldAcceptAudioEffectSessionOpen(
                sourcePackage = "com.spotify.music",
                currentTrackPackage = "com.spotify.music",
                currentTrackPlaying = true,
                hasActiveMediaPlayback = false
            )
        )
        assertFalse(
            "Unrelated package must be rejected while another track is actively playing",
            StudioAudioService.shouldAcceptAudioEffectSessionOpen(
                sourcePackage = "com.evil.hijacker",
                currentTrackPackage = "com.spotify.music",
                currentTrackPlaying = true,
                hasActiveMediaPlayback = true
            )
        )
        assertFalse(
            "Unverified broadcast must be rejected when no track matches and no media playback is active",
            StudioAudioService.shouldAcceptAudioEffectSessionOpen(
                sourcePackage = "com.random.app",
                currentTrackPackage = "",
                currentTrackPlaying = false,
                hasActiveMediaPlayback = false
            )
        )
        assertTrue(
            "Fallback to active media playback configuration succeeds when track metadata is empty",
            StudioAudioService.shouldAcceptAudioEffectSessionOpen(
                sourcePackage = "com.google.android.apps.youtube.music",
                currentTrackPackage = "",
                currentTrackPlaying = false,
                hasActiveMediaPlayback = true
            )
        )

        // AudioTelemetryMonitor silent fallback recovery after 3,000 ms AND on isAudioActive false->true
        val appContext = RuntimeEnvironment.getApplication()
        val monitor = AudioTelemetryMonitor(appContext)
        try {
            StudioAudioRuntime.updateAudioActive(true)
            monitor.simulateSilentFallbackForTest(sessionId = 42, timestampMs = 10_000L)
            assertEquals(42, monitor.evaluateSilentFallbackRecoveryForTest(nowMs = 12_500L))
            assertEquals(
                "silentFallbackSessionId must clear after 3,000 ms",
                -1,
                monitor.evaluateSilentFallbackRecoveryForTest(nowMs = 13_000L)
            )

            // Also verify false -> true isAudioActive transition clears fallback immediately even before 3,000 ms
            StudioAudioRuntime.updateAudioActive(false)
            monitor.simulateSilentFallbackForTest(sessionId = 77, timestampMs = 20_000L)
            StudioAudioRuntime.updateAudioActive(true)
            assertEquals(
                "silentFallbackSessionId must clear when isAudioActive transitions false -> true",
                -1,
                monitor.evaluateSilentFallbackRecoveryForTest(nowMs = 20_500L)
            )
        } finally {
            monitor.stopAndRelease()
            StudioAudioRuntime.updateAudioActive(false)
        }
    }

    @Test
    fun allGenreManifold100M_concurrentResolveAndClose_areThreadSafeUnderUnifiedLock() {
        val tempDir: File = Files.createTempDirectory("manifold_lock_test").toFile()
        val manifold = AllGenreMusicManifold100M(tempDir)
        val executor = Executors.newFixedThreadPool(4)
        val errors = AtomicInteger(0)
        val completedReads = AtomicInteger(0)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(4)
        try {
            // 3 reader threads resolving genres concurrently
            repeat(3) { workerIdx ->
                executor.execute {
                    try {
                        startLatch.await(5, TimeUnit.SECONDS)
                        val fft = floatArrayOf(0.8f, 0.6f, 0.5f, 0.7f, 0.6f, 0.5f, 0.4f)
                        repeat(40) { iter ->
                            val res = manifold.resolveGenreManifold(
                                title = "Track $workerIdx-$iter",
                                artist = if (iter % 2 == 0) "Diljit Dosanjh" else "Deadmau5",
                                target = AudioTarget.BLUETOOTH,
                                fft7 = fft,
                                useHysteresis = false
                            )
                            if (res.band10GainsDb.size != 10 || res.band15GainsDb.size != 15 || !res.band10GainsDb.all { it.isFinite() }) {
                                errors.incrementAndGet()
                            } else {
                                completedReads.incrementAndGet()
                            }
                        }
                    } catch (_: Throwable) {
                        errors.incrementAndGet()
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            // 1 lifecycle thread repeatedly closing & re-initializing MappedLutBankReader mid-flight
            executor.execute {
                try {
                    startLatch.await(5, TimeUnit.SECONDS)
                    repeat(40) {
                        manifold.close()
                        manifold.ensureInitialized()
                    }
                } catch (_: Throwable) {
                    errors.incrementAndGet()
                } finally {
                    doneLatch.countDown()
                }
            }

            startLatch.countDown()
            assertTrue("Concurrent stress test timed out", doneLatch.await(20, TimeUnit.SECONDS))
            assertEquals("Concurrent resolveGenreManifold() + close() must produce 0 errors", 0, errors.get())
            assertEquals(120, completedReads.get())
        } finally {
            executor.shutdownNow()
            manifold.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun storageRepository_evictsOldestUpdatedAtEntry_andAlignsLockedPeqBandRange() {
        val tempDir: File = Files.createTempDirectory("storage_lru_test").toFile()
        try {
            val repo = StudioStorageRepository(tempDir)
            val baseProfile = StudioStorageRepository.CachedSongProfile(
                bands = List(10) { 0.5f },
                preampDb = -1.0f,
                masterDsp = MasterDspMode.STUDIO_GLUE,
                betaDsp = BetaDspMode.fromId(0),
                label = "Test"
            )

            // Populate MAX_SONG_CACHE_ENTRIES (200) entries where "song_oldest" is placed in the middle
            // with the smallest timestamp, and "song_0" is refreshed later so it is NOT the oldest.
            val total = StudioStorageRepository.MAX_SONG_CACHE_ENTRIES
            for (i in 0 until total) {
                val key = if (i == 57) "song_oldest" else "song_$i"
                val ts = if (i == 57) 10L else 10_000L + i * 10L
                repo.putCachedSongProfile(key, baseProfile.copy(label = key), nowMs = ts)
            }
            // Refresh song_0 with a much newer timestamp
            repo.putCachedSongProfile("song_0", baseProfile.copy(label = "song_0_refreshed"), nowMs = 999_999L)

            // Inserting entry #201 must deterministically evict "song_oldest" (ts = 10L)
            repo.putCachedSongProfile("song_newest", baseProfile.copy(label = "song_newest"), nowMs = 1_000_000L)

            assertNull("Entry with oldest updatedAt must be evicted first", repo.getCachedSongProfile("song_oldest"))
            assertNotNull("Refreshed entry must remain in cache", repo.getCachedSongProfile("song_0"))
            assertNotNull("Newly added entry must be present in cache", repo.getCachedSongProfile("song_newest"))

            // Verify userLockedPeqBands clamps strictly to 0..14 (matching 15-band PEQ serialization)
            val settings = StudioStorageRepository.PersistedSettings(
                userLockedPeqBands = setOf(-1, 0, 7, 14, 15, 18, 19)
            )
            repo.saveSettings(settings)
            val reloaded = repo.loadSettings()
            assertEquals(setOf(0, 7, 14), reloaded.userLockedPeqBands)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun studioEqPipeline_clearsManualOverride_onUntitledTrackOrPackageChange() {
        StudioEqPipeline.resetAutoPresetSwitchStateForTest()
        try {
            val titledSpotify = MediaTrackInfo(
                title = "Blinding Lights",
                artist = "The Weeknd",
                packageName = "com.spotify.music",
                isPlaying = true
            )
            StudioEqPipeline.onTrackChangedEvaluate236Presets(track = titledSpotify, nowMs = 1_000L)
            StudioEqPipeline.recordManualPresetOverrideForCurrentSong(
                presetId = "manual_1",
                presetTitle = "Warm Studio",
                track = titledSpotify
            )
            assertTrue(StudioEqPipeline.isManualOverridePausedForSong(titledSpotify))
            assertTrue(StudioEqPipeline.snapshot.value.manualOverridePausedForSong)

            // Transition from non-empty activeTrackKey to an untitled track in same package -> must clear override
            val untitledSpotify = MediaTrackInfo(
                title = "",
                artist = "",
                packageName = "com.spotify.music",
                isPlaying = true
            )
            val untitledDecision = StudioEqPipeline.onTrackChangedEvaluate236Presets(
                track = untitledSpotify,
                nowMs = 2_000L
            )
            assertFalse("Manual override must clear when transitioning to an untitled track", untitledDecision.pausedByManualOverride)
            assertFalse(StudioEqPipeline.isManualOverridePausedForSong(untitledSpotify))
            assertFalse(StudioEqPipeline.snapshot.value.manualOverridePausedForSong)

            // Record manual override on the untitled Spotify stream, then switch to YouTube (different packageName)
            StudioEqPipeline.recordManualPresetOverrideForCurrentSong(
                presetId = "manual_2",
                presetTitle = "Bass Punch",
                track = untitledSpotify
            )
            assertTrue(StudioEqPipeline.isManualOverridePausedForSong(untitledSpotify))

            val untitledYouTube = MediaTrackInfo(
                title = "",
                artist = "",
                packageName = "com.google.android.youtube",
                isPlaying = true
            )
            val pkgSwitchDecision = StudioEqPipeline.onTrackChangedEvaluate236Presets(
                track = untitledYouTube,
                nowMs = 3_000L
            )
            assertFalse("Manual override must clear when track.packageName changes", pkgSwitchDecision.pausedByManualOverride)
            assertFalse(StudioEqPipeline.isManualOverridePausedForSong(untitledYouTube))
            assertFalse(StudioEqPipeline.snapshot.value.manualOverridePausedForSong)
        } finally {
            StudioEqPipeline.resetAutoPresetSwitchStateForTest()
        }
    }

    @Test
    fun audioEffectSessionReceiver_blocksSpoofedCloseAndHijackFromOtherPackages() {
        // 1. Direct policy unit checks
        assertFalse(
            "Spoofed close from different package must be rejected",
            StudioAudioService.shouldAcceptAudioEffectSessionClose(
                sourcePackage = "com.evil.spoof",
                sessionId = 702,
                activeSessionId = 702,
                boundSessionOwnerPackage = "com.spotify.music"
            )
        )
        assertTrue(
            "Legitimate close from bound owner must be accepted",
            StudioAudioService.shouldAcceptAudioEffectSessionClose(
                sourcePackage = "com.spotify.music",
                sessionId = 702,
                activeSessionId = 702,
                boundSessionOwnerPackage = "com.spotify.music"
            )
        )
        assertFalse(
            "Different package must not hijack the SAME active sessionId when currentTrackPackage is empty",
            StudioAudioService.shouldAcceptAudioEffectSessionOpen(
                sourcePackage = "com.evil.spoof",
                currentTrackPackage = "",
                currentTrackPlaying = false,
                hasActiveMediaPlayback = true,
                activeSessionId = 702,
                boundSessionOwnerPackage = "com.spotify.music",
                sessionId = 702
            )
        )
        assertFalse(
            "Different package must not hijack when previous owner is still actively playing",
            StudioAudioService.shouldAcceptAudioEffectSessionOpen(
                sourcePackage = "com.evil.spoof",
                currentTrackPackage = "",
                currentTrackPlaying = false,
                hasActiveMediaPlayback = true,
                activeSessionId = 702,
                boundSessionOwnerPackage = "com.spotify.music",
                sessionId = 705,
                previousOwnerStillPlaying = true
            )
        )
        assertFalse(
            "Different package must be rejected when no media playback is active",
            StudioAudioService.shouldAcceptAudioEffectSessionOpen(
                sourcePackage = "com.google.android.apps.youtube.music",
                currentTrackPackage = "",
                currentTrackPlaying = false,
                hasActiveMediaPlayback = false,
                activeSessionId = 702,
                boundSessionOwnerPackage = "com.spotify.music",
                sessionId = 705
            )
        )
        assertTrue(
            "Legitimate player switch to a distinct new sessionId must succeed during active media playback when previous owner is not playing",
            StudioAudioService.shouldAcceptAudioEffectSessionOpen(
                sourcePackage = "com.google.android.apps.youtube.music",
                currentTrackPackage = "",
                currentTrackPlaying = false,
                hasActiveMediaPlayback = true,
                activeSessionId = 702,
                boundSessionOwnerPackage = "com.spotify.music",
                sessionId = 705,
                boundSessionOpenedAtMs = 1_000L,
                nowMs = 2_500L,
                previousOwnerStillPlaying = false
            )
        )
        assertFalse(
            "Previous owner must not be able to spoof-close the newly switched player's session",
            StudioAudioService.shouldAcceptAudioEffectSessionClose(
                sourcePackage = "com.spotify.music",
                sessionId = 705,
                activeSessionId = 705,
                boundSessionOwnerPackage = "com.google.android.apps.youtube.music"
            )
        )

        // 2. End-to-end StudioAudioService receiver verification under Robolectric
        val app = RuntimeEnvironment.getApplication()
        val shadowPm = shadowOf(app.packageManager)
        fun installFakeApp(pkg: String) {
            val info = PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg }
            }
            shadowPm.installPackage(info)
        }
        installFakeApp("com.spotify.music")
        installFakeApp("com.evil.spoof")

        val controller = Robolectric.buildService(StudioAudioService::class.java).create()
        val service = controller.get()
        val receiver = service.getAudioEffectSessionReceiverForTest()

        try {
            StudioAudioRuntime.updateDetectedOutput(AudioTarget.PHONE_SPEAKER, "Phone Speaker")
            StudioAudioRuntime.bindAudioSession(0)
            StudioAudioRuntime.updateTrack(
                MediaTrackInfo(
                    title = "Midnight City",
                    artist = "M83",
                    packageName = "com.spotify.music",
                    isPlaying = true
                )
            )

            // Uninstalled package broadcast must be rejected
            receiver.onReceive(
                app,
                Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, "com.not.installed.fake")
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 701)
                }
            )
            assertEquals(0, StudioAudioRuntime.activeAudioSessionId.value)
            assertNull(service.getBoundSessionOwnerPackageForTest())

            // Legitimate installed media player binds session 702
            receiver.onReceive(
                app,
                Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, "com.spotify.music")
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 702)
                }
            )
            assertEquals(702, StudioAudioRuntime.activeAudioSessionId.value)
            assertEquals("com.spotify.music", service.getBoundSessionOwnerPackageForTest())

            // Spoofed CLOSE from unrelated installed app must NOT tear down Spotify's session 702
            receiver.onReceive(
                app,
                Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, "com.evil.spoof")
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 702)
                }
            )
            assertEquals(
                "Spoofed close from different package must leave active session intact",
                702,
                StudioAudioRuntime.activeAudioSessionId.value
            )
            assertEquals("com.spotify.music", service.getBoundSessionOwnerPackageForTest())

            // Even after track metadata clears, unrelated app cannot hijack active session 702
            StudioAudioRuntime.updateTrack(MediaTrackInfo())
            receiver.onReceive(
                app,
                Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, "com.evil.spoof")
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 703)
                }
            )
            assertEquals(702, StudioAudioRuntime.activeAudioSessionId.value)
            assertEquals("com.spotify.music", service.getBoundSessionOwnerPackageForTest())

            // Real owner closing session 702 cleanly restores global mix session 0 and clears owner & timestamp
            receiver.onReceive(
                app,
                Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, "com.spotify.music")
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 702)
                }
            )
            assertEquals(0, StudioAudioRuntime.activeAudioSessionId.value)
            assertNull(service.getBoundSessionOwnerPackageForTest())
            assertEquals(0L, service.getBoundSessionOpenedAtMsForTest())
        } finally {
            StudioAudioRuntime.updateTrack(MediaTrackInfo())
            StudioAudioRuntime.bindAudioSession(0)
            controller.destroy()
        }
    }

    @Test
    fun deviceMediaAgent_tasteBlendedWidth_usesRemapDolbyWidthUnderDolbySynergy() {
        val tempDir: File = Files.createTempDirectory("device_agent_dolby_width").toFile()
        val bankEngine = CentroidBankEngine(File(tempDir, "centroids"))
        val deviceManifold = DeviceAcousticManifold100M(File(tempDir, "device100m"))
        val phoneManifold = PhoneSpeakerManifold5M(File(tempDir, "phone5m"))
        val songIq = SongIqEngine(bankEngine, phoneManifold)
        val agent = DeviceMediaAgent(deviceManifold, phoneManifold, songIq)
        try {
            val detected = DetectedOutputDevice(
                target = AudioTarget.BLUETOOTH,
                kind = ConnectedOutputKind.BLUETOOTH_HEADPHONES,
                deviceName = "Sony WH-1000XM5",
                rawType = 8
            )
            val fft = floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f)
            fun resolveWithTaste(widthDelta: Float, dolbyActive: Boolean): Float {
                val residual = StudioStorageRepository.DeviceTasteResidual(
                    bandDeltas = List(10) { 0f },
                    spatialWidthDelta = widthDelta,
                    sampleCount = 6
                )
                return agent.resolveForDeviceAndContent(
                    detected = detected,
                    manualOverrides = emptyMap(),
                    savedPreferredProfile = null,
                    seedMemoryProfile = null,
                    track = MediaTrackInfo(),
                    fft7 = fft,
                    sensitivity = MidShiftSensitivity.NORMAL,
                    aiAccessEnabled = true,
                    aiAutoEqEnabled = false,
                    smartAutoActive = false,
                    aiPresetsEnabled = false,
                    aiMasterDspEnabled = false,
                    aiIndustryRackEnabled = false,
                    aiMsImagerEnabled = false,
                    aiSubExciterEnabled = false,
                    aiMultibandGlueEnabled = false,
                    aiTruePeakLimiterEnabled = false,
                    aiLrBalanceEnabled = false,
                    aiBetaDspEnabled = false,
                    aiSpatial3dEnabled = true,
                    allowFlowAi = false,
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
                    userPresets = emptyList(),
                    hiddenBuiltInPresetIds = emptySet(),
                    userPinnedBassBoost = false,
                    userPinnedVocalClarity = false,
                    userPinnedTrebleAir = false,
                    userPinnedSpeakerProtection = false,
                    dolbySynergyActive = dolbyActive,
                    learnedTasteResidual = residual
                ).baseProfile.spatialWidth
            }

            // Compute baseline raw width (without taste delta, dolby off) to verify exact remap formula
            val neutralNonDolby = resolveWithTaste(widthDelta = 0f, dolbyActive = false)
            val narrowDolby = resolveWithTaste(widthDelta = -0.35f, dolbyActive = true)
            val wideDolby = resolveWithTaste(widthDelta = +0.35f, dolbyActive = true)

            val w = StudioStorageRepository.TASTE_BLEND_WEIGHT
            val maxW = StudioStorageRepository.TASTE_WIDTH_DELTA_MAX
            val expectedNarrow = HardwareDspController.remapDolbyWidth(neutralNonDolby + (-0.35f).coerceIn(-maxW, maxW) * w)
            val expectedWide = HardwareDspController.remapDolbyWidth(neutralNonDolby + 0.35f.coerceIn(-maxW, maxW) * w)

            assertEquals(expectedNarrow, narrowDolby, 0.001f)
            assertEquals(expectedWide, wideDolby, 0.001f)
            assertTrue(
                "Dolby Synergy taste width must stay inside cooperative 0.88..1.08 range (narrow=$narrowDolby, wide=$wideDolby)",
                narrowDolby in 0.88f..1.08f && wideDolby in 0.88f..1.08f
            )
            assertTrue(
                "Dolby Synergy learned taste must preserve dynamic width movement instead of flatlining at 1.08f (narrow=$narrowDolby, wide=$wideDolby)",
                wideDolby > narrowDolby
            )
        } finally {
            bankEngine.close()
            deviceManifold.close()
            phoneManifold.close()
            tempDir.deleteRecursively()
        }
    }
}
