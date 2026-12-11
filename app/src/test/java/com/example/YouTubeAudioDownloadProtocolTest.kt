package com.example

import com.example.data.AudioStreamCandidate
import com.example.data.ResolvedYouTubeAudio
import com.example.data.YouTubeAudioSearchClient
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class YouTubeAudioDownloadProtocolTest {

    @Test
    fun clientMatchedUserAgent_neverUsesDesktopUaForVisionOsOrMobileStreams() {
        val visionOsUrl =
            "https://rr1---sn-test.googlevideo.com/videoplayback?expire=1790000000&c=VISIONOS&clen=2345678&mime=audio%2Fmp4"
        // Even if a subsequent WEB metadata request left Desktop Firefox UA as preferred,
        // c=VISIONOS must ALWAYS resolve to the visionOS client User-Agent.
        val resolvedVisionOsUa = YouTubeAudioSearchClient.resolveClientMatchedUserAgent(
            streamUrl = visionOsUrl,
            preferredUserAgent = YouTubeAudioSearchClient.USER_AGENT
        )
        assertTrue(
            "Expected visionOS User-Agent, got: $resolvedVisionOsUa",
            resolvedVisionOsUa.startsWith("com.google.visionos.youtube/")
        )
        assertFalse(YouTubeAudioSearchClient.isWebClientStreamUrl(visionOsUrl))

        val androidVrUrl =
            "https://rr2---sn-test.googlevideo.com/videoplayback?c=ANDROID_VR&clen=1500000"
        val resolvedVrUa = YouTubeAudioSearchClient.resolveClientMatchedUserAgent(
            streamUrl = androidVrUrl,
            preferredUserAgent = YouTubeAudioSearchClient.USER_AGENT
        )
        assertTrue(resolvedVrUa.contains("youtube.vr.oculus"))
        assertFalse(YouTubeAudioSearchClient.isWebClientStreamUrl(androidVrUrl))

        val iosUrl =
            "https://rr3---sn-test.googlevideo.com/videoplayback?c=IOS&clen=1500000"
        val resolvedIosUa = YouTubeAudioSearchClient.resolveClientMatchedUserAgent(
            streamUrl = iosUrl,
            preferredUserAgent = YouTubeAudioSearchClient.USER_AGENT
        )
        assertTrue(resolvedIosUa.contains("com.google.ios.youtube/"))
        assertFalse(YouTubeAudioSearchClient.isWebClientStreamUrl(iosUrl))

        val webUrl =
            "https://rr4---sn-test.googlevideo.com/videoplayback?c=WEB&clen=1500000"
        val resolvedWebUa = YouTubeAudioSearchClient.resolveClientMatchedUserAgent(
            streamUrl = webUrl,
            preferredUserAgent = resolvedVisionOsUa
        )
        assertEquals(YouTubeAudioSearchClient.USER_AGENT, resolvedWebUa)
        assertTrue(YouTubeAudioSearchClient.isWebClientStreamUrl(webUrl))
    }

    @Test
    fun videoPlaybackRequestUrlBuilder_appendsRnAndRangeWithoutDuplication() {
        val base = "https://rr1---sn-test.googlevideo.com/videoplayback?id=abc&c=VISIONOS&clen=4194304"
        assertTrue(YouTubeAudioSearchClient.isVideoPlaybackUrl(base))

        val chunk0 = YouTubeAudioSearchClient.buildVideoPlaybackRequestUrl(base, 0, 0L, 2097151L)
        assertTrue(chunk0.endsWith("&rn=0&range=0-2097151"))

        val chunk1 = YouTubeAudioSearchClient.buildVideoPlaybackRequestUrl(base, 1, 2097152L, 4194303L)
        assertTrue(chunk1.endsWith("&rn=1&range=2097152-4194303"))

        // Existing rn= and range= parameters must never be duplicated
        val preBuilt = "$base&rn=5&range=0-100"
        val unchanged = YouTubeAudioSearchClient.buildVideoPlaybackRequestUrl(preBuilt, 0, 0L, 999L)
        assertEquals(preBuilt, unchanged)
    }

    @Test
    fun rankedStreamSelector_excludesHlsAndDiversifiesM4aAndWebmForFallback() {
        val candidates = listOf(
            AudioStreamCandidate("https://manifest.googlevideo.com/api/manifest/hls_playlist/index.m3u8", "m4a", 256),
            AudioStreamCandidate("https://rr1---sn-test.googlevideo.com/videoplayback?itag=140&c=VISIONOS", "audio/mp4", 128),
            AudioStreamCandidate("https://rr1---sn-test.googlevideo.com/videoplayback?itag=139&c=VISIONOS", "audio/mp4", 48),
            AudioStreamCandidate("https://rr1---sn-test.googlevideo.com/videoplayback?itag=251&c=VISIONOS", "audio/webm", 160),
            AudioStreamCandidate("https://rr1---sn-test.googlevideo.com/videoplayback?itag=250&c=VISIONOS", "audio/webm", 70),
            AudioStreamCandidate("http://127.0.0.1/videoplayback?itag=140", "audio/mp4", 320)
        )

        val ranked = YouTubeAudioSearchClient.selectRankedAudioStreams(candidates, maxCount = 4)
        assertEquals(4, ranked.size)
        // Best M4A first, best WEBM second so a 403 on M4A immediately tries WEBM
        assertTrue(ranked[0].url.contains("itag=140"))
        assertTrue(ranked[1].url.contains("itag=251"))
        // HLS playlist and local HTTP URL must be excluded
        assertTrue(ranked.none { it.url.contains(".m3u8") || it.url.contains("127.0.0.1") })
    }

    @Test
    fun downloadResponseValidation_rejects403TextPlainHtmlAndHlsPlaylists() {
        assertFalse(YouTubeAudioSearchClient.isValidAudioDownloadResponse(403, "text/plain"))
        assertFalse(YouTubeAudioSearchClient.isValidAudioDownloadResponse(200, "text/html; charset=utf-8"))
        assertFalse(YouTubeAudioSearchClient.isValidAudioDownloadResponse(200, "text/plain"))
        assertFalse(YouTubeAudioSearchClient.isValidAudioDownloadResponse(200, "application/vnd.apple.mpegurl"))
        assertFalse(YouTubeAudioSearchClient.isValidAudioDownloadResponse(200, "application/json"))
        assertFalse(YouTubeAudioSearchClient.isValidAudioDownloadResponse(404, "audio/mp4"))

        assertTrue(YouTubeAudioSearchClient.isValidAudioDownloadResponse(200, "audio/mp4"))
        assertTrue(YouTubeAudioSearchClient.isValidAudioDownloadResponse(206, "audio/webm; codecs=\"opus\""))
        assertTrue(YouTubeAudioSearchClient.isValidAudioDownloadResponse(200, "application/octet-stream"))
    }

    @Test
    fun downloadAudioToCacheFile_rejectsOversizedClenAndUnsafeUrlsImmediately() = runBlocking {
        val tempDir = Files.createTempDirectory("yt_dl_safety_test").toFile()
        try {
            val target = File(tempDir, "mixer_deck_a.m4a")
            val oversized = ResolvedYouTubeAudio(
                url = "https://rr1---sn-test.googlevideo.com/videoplayback?c=VISIONOS&clen=45000000",
                userAgent = YouTubeAudioSearchClient.USER_AGENT,
                extension = "m4a"
            )
            val oversizedRes = YouTubeAudioSearchClient.downloadAudioToCacheFile(oversized, target)
            assertTrue(oversizedRes.isFailure)
            assertTrue(oversizedRes.exceptionOrNull()?.message.orEmpty().contains("30 MB"))
            assertFalse(target.exists())

            val unsafe = ResolvedYouTubeAudio(
                url = "http://127.0.0.1/videoplayback?c=VISIONOS",
                userAgent = YouTubeAudioSearchClient.USER_AGENT,
                extension = "m4a"
            )
            val unsafeRes = YouTubeAudioSearchClient.downloadAudioToCacheFile(unsafe, target)
            assertTrue(unsafeRes.isFailure)
            assertFalse(target.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun newPipeV0271_initializesCleanlyAndTriggersFallbackOn403() {
        YouTubeAudioSearchClient.ensureInitialized()
        assertTrue(
            YouTubeAudioSearchClient.shouldTriggerInnerTubeFallback(
                RuntimeException("Unexpected YouTube audio response (HTTP 403, text/plain)")
            )
        )
        assertTrue(
            YouTubeAudioSearchClient.shouldTriggerInnerTubeFallback(
                RuntimeException("The page needs to be reloaded.")
            )
        )
    }

    @Test
    fun downloadAudioToCacheFile_usesChunkedPostProtocolWithVisionOsUaAndReassemblesExactBytes() = runBlocking {
        val totalSize = 2_200_000 // > 2 MB so it must split into 2 chunks (rn=0 and rn=1)
        val payload = ByteArray(totalSize) { i -> ((i * 31) and 0xFF).toByte() }
        val recordedRequests = mutableListOf<Triple<String, String, String>>()
        val recordedBodies = mutableListOf<ByteArray>()

        val mockClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val ua = req.header("User-Agent").orEmpty()
                recordedRequests.add(Triple(req.method, url, ua))
                val sink = okio.Buffer()
                req.body?.writeTo(sink)
                recordedBodies.add(sink.readByteArray())

                val rangeParam = req.url.queryParameter("range").orEmpty()
                val parts = rangeParam.split('-')
                val start = parts[0].toInt()
                val end = parts[1].toInt()
                val slice = payload.copyOfRange(start, end + 1)
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .addHeader("Content-Type", "audio/mp4")
                    .body(slice.toResponseBody("audio/mp4".toMediaType()))
                    .build()
            }
            .build()

        val tempDir = Files.createTempDirectory("yt_wire_chunk_test").toFile()
        YouTubeAudioSearchClient.testDownloadClientOverride = mockClient
        try {
            val target = File(tempDir, "mixer_deck_a.m4a")
            val resolved = ResolvedYouTubeAudio(
                url = "https://rr1---sn-test.googlevideo.com/videoplayback?c=VISIONOS&clen=$totalSize",
                // Deliberately pass desktop UA to prove c=VISIONOS overrides it!
                userAgent = YouTubeAudioSearchClient.USER_AGENT,
                extension = "m4a"
            )
            val result = YouTubeAudioSearchClient.downloadAudioToCacheFile(resolved, target)
            assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals(2, recordedRequests.size)
            assertEquals("POST", recordedRequests[0].first)
            assertTrue(recordedRequests[0].second.contains("rn=0&range=0-2097151"))
            assertTrue(recordedRequests[0].third.startsWith("com.google.visionos.youtube/"))
            assertEquals("POST", recordedRequests[1].first)
            assertTrue(recordedRequests[1].second.contains("rn=1&range=2097152-2199999"))
            assertTrue(recordedBodies[0].contentEquals(byteArrayOf(0x78, 0x00)))
            assertTrue(recordedBodies[1].contentEquals(byteArrayOf(0x78, 0x00)))
            assertTrue(target.readBytes().contentEquals(payload))
            assertFalse(File(tempDir, "mixer_deck_a.m4a.tmp").exists())
        } finally {
            YouTubeAudioSearchClient.testDownloadClientOverride = null
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downloadAudioToCacheFile_recoversFromHttp403TextPlainOnPostByFallingBackToRangeGet() = runBlocking {
        val audioBytes = ByteArray(16_384) { i -> (i and 0x7F).toByte() }
        val methodsSeen = mutableListOf<String>()
        var webOriginSeen: String? = null

        val mockClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                methodsSeen.add("${req.method}:${req.header("Range") ?: "none"}")
                webOriginSeen = req.header("Origin")
                if (req.method == "POST") {
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(403)
                        .message("Forbidden")
                        .addHeader("Content-Type", "text/plain")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .addHeader("Content-Type", "audio/webm")
                        .body(audioBytes.toResponseBody("audio/webm".toMediaType()))
                        .build()
                }
            }
            .build()

        val tempDir = Files.createTempDirectory("yt_wire_403_recovery").toFile()
        YouTubeAudioSearchClient.testDownloadClientOverride = mockClient
        try {
            val target = File(tempDir, "mixer_deck_b.webm")
            val resolved = ResolvedYouTubeAudio(
                url = "https://rr2---sn-test.googlevideo.com/videoplayback?c=WEB&clen=${audioBytes.size}",
                userAgent = "stale-ua",
                extension = "webm"
            )
            val result = YouTubeAudioSearchClient.downloadAudioToCacheFile(resolved, target)
            assertTrue("Expected 403 recovery via GET Range, got ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals(listOf("POST:none", "GET:bytes=0-"), methodsSeen)
            assertEquals("https://www.youtube.com", webOriginSeen)
            assertTrue(target.readBytes().contentEquals(audioBytes))
            assertFalse(File(tempDir, "mixer_deck_b.webm.tmp").exists())
        } finally {
            YouTubeAudioSearchClient.testDownloadClientOverride = null
            tempDir.deleteRecursively()
        }
    }
}
