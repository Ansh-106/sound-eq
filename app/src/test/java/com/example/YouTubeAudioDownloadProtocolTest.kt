package com.example

import com.example.data.AudioStreamCandidate
import com.example.data.ResolvedYouTubeAudio
import com.example.data.YouTubeAudioSearchClient
import com.example.data.YouTubeAudioTrack
import com.example.viewmodel.SongMixerBetaViewModel
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun newPipeDownloader_attachesJsonContentTypeAndConsentHeaders_andClearsCookieJarOnHtml() {
        YouTubeAudioSearchClient.sessionCookieJar.resetToConsentSeedForTest()
        val ytUrl = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false".toHttpUrl()
        val seededCookies = YouTubeAudioSearchClient.sessionCookieJar.loadForRequest(ytUrl)
        assertTrue(
            "CookieJar must pre-seed SOCS=CAI for .youtube.com",
            seededCookies.any { it.name == "SOCS" && it.value == "CAI" }
        )

        // Add a stale/poisoned cookie alongside SOCS=CAI to verify HTML triggers full CookieJar clear
        val staleCookie = okhttp3.Cookie.Builder()
            .domain("youtube.com")
            .path("/")
            .name("CONSENT")
            .value("PENDING+999")
            .expiresAt(System.currentTimeMillis() + 86_400_000L)
            .secure()
            .build()
        YouTubeAudioSearchClient.sessionCookieJar.saveFromResponse(ytUrl, listOf(staleCookie))
        assertTrue(YouTubeAudioSearchClient.sessionCookieJar.cookieCount() >= 2)

        var seenContentType: String? = null
        var seenHeaderContentType: String? = null
        var seenCookie: String? = null
        var seenAcceptLanguage: String? = null

        val mockClient = okhttp3.OkHttpClient.Builder()
            .cookieJar(YouTubeAudioSearchClient.sessionCookieJar)
            .addInterceptor { chain ->
                val req = chain.request()
                seenContentType = req.body?.contentType()?.toString()
                seenHeaderContentType = req.header("Content-Type")
                seenCookie = req.header("Cookie")
                seenAcceptLanguage = req.header("Accept-Language")
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .addHeader("Content-Type", "text/html; charset=utf-8")
                    .body("<!doctype html><html><body>Consent</body></html>".toResponseBody("text/html; charset=utf-8".toMediaType()))
                    .build()
            }
            .build()

        val downloader = YouTubeAudioSearchClient.createNewPipeDownloaderForTest(mockClient)
        val npRequest = org.schabi.newpipe.extractor.downloader.Request.newBuilder()
            .post(
                "https://www.youtube.com/youtubei/v1/search?prettyPrint=false",
                """{"query":"I Want You Sharn"}""".toByteArray(Charsets.UTF_8)
            )
            .build()

        val resp = downloader.execute(npRequest)
        assertEquals(200, resp.responseCode())
        assertEquals("application/json; charset=utf-8", seenContentType?.lowercase(java.util.Locale.US))
        assertEquals("application/json; charset=utf-8", seenHeaderContentType?.lowercase(java.util.Locale.US))
        assertTrue("Expected SOCS=CAI in Cookie header, got: $seenCookie", seenCookie.orEmpty().contains("SOCS=CAI"))
        assertEquals("en-US,en;q=0.9", seenAcceptLanguage)
        assertEquals(
            "CookieJar must be cleared immediately when /youtubei/v1/ returns text/html",
            0,
            YouTubeAudioSearchClient.sessionCookieJar.cookieCount()
        )
        YouTubeAudioSearchClient.sessionCookieJar.resetToConsentSeedForTest()
    }

    @Test
    fun searchSongs_fallsBackToInnerTubeAndroidAndWebWhenPrimaryThrowsHtmlError() = runBlocking {
        val sampleJson = """
            {
              "contents": {
                "sectionListRenderer": {
                  "contents": [
                    {
                      "itemSectionRenderer": {
                        "contents": [
                          {
                            "videoRenderer": {
                              "videoId": "sharn123456",
                              "title": { "runs": [{ "text": "I Want You - Sharn" }] },
                              "ownerText": { "runs": [{ "text": "Sharn" }] },
                              "lengthText": { "simpleText": "3:12" },
                              "thumbnail": {
                                "thumbnails": [
                                  { "url": "https://i.ytimg.com/vi/sharn123456/hqdefault.jpg" }
                                ]
                              },
                              "navigationEndpoint": {
                                "commandMetadata": {
                                  "webCommandMetadata": { "url": "/watch?v=sharn123456" }
                                }
                              }
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        // Case A: Primary throws "Got HTML document, expected JSON response..." -> Fallback 1 (ANDROID) succeeds
        val recordedBodiesA = mutableListOf<String>()
        val recordedContentTypesA = mutableListOf<String?>()
        val mockAndroidSuccess = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                recordedContentTypesA.add(req.body?.contentType()?.toString())
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                recordedBodiesA.add(buf.readUtf8())
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .addHeader("Content-Type", "application/json; charset=utf-8")
                    .body(sampleJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            }
            .build()

        YouTubeAudioSearchClient.testPrimarySearchErrorOverride =
            RuntimeException("Got HTML document, expected JSON response (latest url was: \"http://consent.youtube.com\")")
        YouTubeAudioSearchClient.testSearchClientOverride = mockAndroidSuccess
        try {
            val resA = YouTubeAudioSearchClient.searchSongs("I Want You Sharn")
            assertTrue("Expected Fallback 1 ANDROID success, got: ${resA.exceptionOrNull()}", resA.isSuccess)
            val tracksA = resA.getOrThrow()
            assertEquals(1, tracksA.size)
            assertEquals("sharn123456", tracksA[0].id)
            assertEquals("I Want You - Sharn", tracksA[0].title)
            assertEquals("Sharn", tracksA[0].artist)
            assertEquals(192, tracksA[0].durationSec)
            assertEquals(1, recordedBodiesA.size)
            val bodyJsonA = org.json.JSONObject(recordedBodiesA[0]).getJSONObject("context").getJSONObject("client")
            assertEquals("ANDROID", bodyJsonA.getString("clientName"))
            assertEquals("19.44.38", bodyJsonA.getString("clientVersion"))
            assertEquals("en", bodyJsonA.getString("hl"))
            assertEquals("IN", bodyJsonA.getString("gl"))
            assertTrue(recordedContentTypesA[0].orEmpty().contains("application/json"))
        } finally {
            YouTubeAudioSearchClient.testPrimarySearchErrorOverride = null
            YouTubeAudioSearchClient.testSearchClientOverride = null
        }

        // Case B: Primary throws HTML error AND Fallback 1 (ANDROID) returns HTML -> Fallback 2 (WEB with SOCS=CAI) succeeds
        var callCountB = 0
        val clientNamesSeen = mutableListOf<String>()
        var webCookieSeen: String? = null
        val mockWebFallbackSuccess = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                callCountB++
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val clientName = org.json.JSONObject(buf.readUtf8())
                    .getJSONObject("context")
                    .getJSONObject("client")
                    .getString("clientName")
                clientNamesSeen.add(clientName)
                if (callCountB == 1) {
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .body("<html><body>consent wall</body></html>".toResponseBody("text/html".toMediaType()))
                        .build()
                } else {
                    webCookieSeen = req.header("Cookie")
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .addHeader("Content-Type", "application/json; charset=utf-8")
                        .body(sampleJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
                        .build()
                }
            }
            .build()

        YouTubeAudioSearchClient.testPrimarySearchErrorOverride =
            RuntimeException("Got HTML document, expected JSON response (latest url was: \"http)")
        YouTubeAudioSearchClient.testSearchClientOverride = mockWebFallbackSuccess
        try {
            val resB = YouTubeAudioSearchClient.searchSongs("I Want You Sharn")
            assertTrue("Expected Fallback 2 WEB success, got: ${resB.exceptionOrNull()}", resB.isSuccess)
            assertEquals(listOf("ANDROID", "WEB"), clientNamesSeen)
            assertTrue("Fallback 2 WEB must include SOCS=CAI cookie, got: $webCookieSeen", webCookieSeen.orEmpty().contains("SOCS=CAI"))
            assertEquals(1, resB.getOrThrow().size)
        } finally {
            YouTubeAudioSearchClient.testPrimarySearchErrorOverride = null
            YouTubeAudioSearchClient.testSearchClientOverride = null
            YouTubeAudioSearchClient.sessionCookieJar.resetToConsentSeedForTest()
        }
    }

    @Test
    fun parseInnerTubeSearchTracks_extractsTracksSkipsLivestreamsAndRejectsUnsafeUrls() {
        val rawJson = """
            {
              "contents": {
                "twoColumnSearchResultsRenderer": {
                  "primaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "itemSectionRenderer": {
                            "contents": [
                              {
                                "videoRenderer": {
                                  "videoId": "validVid001",
                                  "title": { "runs": [{ "text": "I Want You" }] },
                                  "longBylineText": { "runs": [{ "text": "Sharn" }] },
                                  "lengthText": { "simpleText": "3:12" },
                                  "thumbnail": {
                                    "thumbnails": [
                                      { "url": "https://i.ytimg.com/vi/validVid001/hqdefault.jpg" }
                                    ]
                                  },
                                  "navigationEndpoint": {
                                    "commandMetadata": {
                                      "webCommandMetadata": { "url": "/watch?v=validVid001" }
                                    }
                                  }
                                }
                              },
                              {
                                "compactVideoRenderer": {
                                  "videoId": "validVid002",
                                  "title": { "simpleText": "Hour Long Studio Mix" },
                                  "shortBylineText": { "runs": [{ "text": "Mix Artist" }] },
                                  "lengthText": { "simpleText": "1:02:05" },
                                  "thumbnail": {
                                    "thumbnails": [
                                      { "url": "http://127.0.0.1/private_thumb.jpg" }
                                    ]
                                  },
                                  "navigationEndpoint": {
                                    "commandMetadata": {
                                      "webCommandMetadata": { "url": "https://www.youtube.com/watch?v=validVid002" }
                                    }
                                  }
                                }
                              },
                              {
                                "videoRenderer": {
                                  "videoId": "liveStream01",
                                  "title": { "runs": [{ "text": "24/7 Live Radio" }] },
                                  "ownerText": { "runs": [{ "text": "Live Channel" }] },
                                  "badges": [
                                    { "metadataBadgeRenderer": { "style": "BADGE_STYLE_TYPE_LIVE_NOW", "label": "LIVE" } }
                                  ],
                                  "thumbnail": {
                                    "thumbnails": [{ "url": "https://i.ytimg.com/vi/liveStream01/hqdefault.jpg" }]
                                  }
                                }
                              },
                              {
                                "videoRenderer": {
                                  "videoId": "zeroDur001",
                                  "title": { "runs": [{ "text": "Zero Duration" }] },
                                  "lengthText": { "simpleText": "0:00" }
                                }
                              },
                              {
                                "videoRenderer": {
                                  "videoId": "unsafeUrl01",
                                  "title": { "runs": [{ "text": "SSRF Pivot Video" }] },
                                  "lengthText": { "simpleText": "2:30" },
                                  "navigationEndpoint": {
                                    "commandMetadata": {
                                      "webCommandMetadata": { "url": "http://192.168.1.50/watch?v=unsafeUrl01" }
                                    }
                                  }
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val parsed = YouTubeAudioSearchClient.parseInnerTubeSearchTracks(rawJson)
        assertEquals("Expected only the 2 valid non-live HTTPS tracks, got: $parsed", 2, parsed.size)

        assertEquals("validVid001", parsed[0].id)
        assertEquals("I Want You", parsed[0].title)
        assertEquals("Sharn", parsed[0].artist)
        assertEquals(192, parsed[0].durationSec)
        assertEquals("https://i.ytimg.com/vi/validVid001/hqdefault.jpg", parsed[0].thumbnailUrl)
        assertEquals("https://www.youtube.com/watch?v=validVid001", parsed[0].videoUrl)

        assertEquals("validVid002", parsed[1].id)
        assertEquals("Hour Long Studio Mix", parsed[1].title)
        assertEquals("Mix Artist", parsed[1].artist)
        assertEquals(3725, parsed[1].durationSec)
        assertEquals(null, parsed[1].thumbnailUrl)
        assertEquals("https://www.youtube.com/watch?v=validVid002", parsed[1].videoUrl)
    }

    @Test
    fun searchFallbackAndUrls_enforceStrictSsrfAndCleartextValidation() {
        org.junit.Assert.assertNotNull(
            YouTubeAudioSearchClient.validateSafeHttpsUrl(YouTubeAudioSearchClient.INNERTUBE_SEARCH_URL)
        )
        // Reject cleartext HTTP, loopback, RFC1918, CGNAT, and credentialed URLs
        org.junit.Assert.assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("http://www.youtube.com/youtubei/v1/search"))
        org.junit.Assert.assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("https://127.0.0.1/youtubei/v1/search"))
        org.junit.Assert.assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("https://10.0.0.1/youtubei/v1/search"))
        org.junit.Assert.assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("https://192.168.1.10/youtubei/v1/search"))
        org.junit.Assert.assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("https://172.16.5.4/youtubei/v1/search"))
        org.junit.Assert.assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("https://100.64.0.1/youtubei/v1/search"))
        org.junit.Assert.assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("https://[::1]/youtubei/v1/search"))
        org.junit.Assert.assertNull(YouTubeAudioSearchClient.validateSafeHttpsUrl("https://user:pass@www.youtube.com/watch?v=abc"))

        // Redirect downgrades / private pivots blocked
        org.junit.Assert.assertNull(
            YouTubeAudioSearchClient.validateRedirectTarget(
                YouTubeAudioSearchClient.INNERTUBE_SEARCH_URL,
                "http://consent.youtube.com/m?continue=https://www.youtube.com"
            )
        )
        org.junit.Assert.assertNull(
            YouTubeAudioSearchClient.validateRedirectTarget(
                YouTubeAudioSearchClient.INNERTUBE_SEARCH_URL,
                "https://127.0.0.1/admin"
            )
        )
        org.junit.Assert.assertNotNull(
            YouTubeAudioSearchClient.validateRedirectTarget(
                YouTubeAudioSearchClient.INNERTUBE_SEARCH_URL,
                "https://www.youtube.com/youtubei/v1/search?prettyPrint=false"
            )
        )

        // DNS rebinding to private/loopback blocked
        val dnsBlocked = runCatching {
            YouTubeAudioSearchClient.validateResolvedAddresses(
                "www.youtube.com",
                listOf(java.net.InetAddress.getByName("127.0.0.1"))
            )
        }
        assertTrue(dnsBlocked.exceptionOrNull() is java.net.UnknownHostException)

        // Network interceptor blocks cleartext redirect Location
        val interceptorClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor(YouTubeAudioSearchClient.safeRedirectNetworkInterceptor)
            .addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .addHeader("Location", "http://consent.youtube.com/")
                    .body("".toResponseBody(null))
                    .build()
            }
            .build()
        val redirectBlocked = runCatching {
            interceptorClient.newCall(
                okhttp3.Request.Builder().url(YouTubeAudioSearchClient.INNERTUBE_SEARCH_URL).get().build()
            ).execute().close()
        }
        assertTrue(
            "Redirect interceptor must block HTTPS->HTTP downgrade, got: ${redirectBlocked.exceptionOrNull()}",
            redirectBlocked.isFailure
        )
        assertTrue(
            "Expected Blocked unsafe redirect target, got: ${redirectBlocked.exceptionOrNull()?.message}",
            redirectBlocked.exceptionOrNull()?.message?.contains("Blocked unsafe redirect target") == true
        )
    }

    @Test
    fun parseInnerTubeSearchTracks_flagsLongJukeboxesAndPlaylistRenderersAsExpandable() {
        val searchJson = """
            {
              "contents": {
                "twoColumnSearchResultsRenderer": {
                  "primaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "itemSectionRenderer": {
                            "contents": [
                              {
                                "videoRenderer": {
                                  "videoId": "singleTrack1",
                                  "title": { "runs": [{ "text": "Midnight Groove (Official Audio)" }] },
                                  "ownerText": { "runs": [{ "text": "Studio Artist" }] },
                                  "lengthText": { "simpleText": "3:42" },
                                  "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/singleTrack1/hqdefault.jpg" }] }
                                }
                              },
                              {
                                "videoRenderer": {
                                  "videoId": "jukeboxVid01",
                                  "title": { "runs": [{ "text": "Nonstop 90s Bollywood Jukebox | Full Album" }] },
                                  "ownerText": { "runs": [{ "text": "Retro Music" }] },
                                  "lengthText": { "simpleText": "48:30" },
                                  "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/jukeboxVid01/hqdefault.jpg" }] }
                                }
                              },
                              {
                                "videoRenderer": {
                                  "videoId": "jukeboxEdge1",
                                  "title": { "runs": [{ "text": "Exact 15 Min Compilation" }] },
                                  "ownerText": { "runs": [{ "text": "Club Mixes" }] },
                                  "lengthText": { "simpleText": "15:00" },
                                  "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/jukeboxEdge1/hqdefault.jpg" }] }
                                }
                              },
                              {
                                "playlistRenderer": {
                                  "playlistId": "PLstudioMix123456",
                                  "title": { "simpleText": "Top Club Mashups 2026" },
                                  "shortBylineText": { "runs": [{ "text": "DJ Collective" }] },
                                  "videoCount": "18",
                                  "thumbnails": [
                                    { "thumbnails": [{ "url": "https://i.ytimg.com/vi/singleTrack1/hqdefault.jpg" }] }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val tracks = YouTubeAudioSearchClient.parseInnerTubeSearchTracks(searchJson)
        assertEquals(4, tracks.size)

        val single = tracks.first { it.id == "singleTrack1" }
        assertFalse("3:42 track must not be flagged as playlist", single.isPlaylist)
        assertNull(single.playlistId)
        assertEquals(222, single.durationSec)

        val jukebox48 = tracks.first { it.id == "jukeboxVid01" }
        assertTrue("48:30 video (>= 900s) must be flagged as expandable jukebox", jukebox48.isPlaylist)
        assertNull(jukebox48.playlistId)
        assertEquals(2910, jukebox48.durationSec)

        val jukebox15 = tracks.first { it.id == "jukeboxEdge1" }
        assertTrue("15:00 video (== 900s) must be flagged as expandable jukebox", jukebox15.isPlaylist)
        assertEquals(900, jukebox15.durationSec)

        val playlist = tracks.first { it.playlistId == "PLstudioMix123456" }
        assertTrue("playlistRenderer must be flagged isPlaylist = true", playlist.isPlaylist)
        assertEquals(18, playlist.trackCountHint)
        assertEquals("https://www.youtube.com/playlist?list=PLstudioMix123456", playlist.videoUrl)

        // Prioritize recommendations: individual 90..540s songs appear before playlists/jukeboxes
        val prioritized = YouTubeAudioSearchClient.prioritizeRecommendations(
            listOf(playlist, jukebox48, single)
        )
        assertEquals("singleTrack1", prioritized.first().id)
        assertFalse(prioritized.first().isPlaylist)
        assertTrue(prioritized[1].isPlaylist)
        assertTrue(prioritized[2].isPlaylist)
    }

    @Test
    fun parseTimestampChaptersFromDescription_extractsSongsWithAccurateStartAndEndTimes() {
        val parentJukebox = YouTubeAudioTrack(
            id = "jukeboxABC12",
            title = "Best Acoustic Jukebox 2026",
            artist = "Acoustic Channel",
            durationSec = 4200,
            thumbnailUrl = "https://i.ytimg.com/vi/jukeboxABC12/hqdefault.jpg",
            videoUrl = "https://www.youtube.com/watch?v=jukeboxABC12",
            isPlaylist = true
        )
        val description = """
            Subscribe for more acoustic mixes!
            Tracklist:
            00:00 Song A
            03:45 - Song B (Unplugged)
            07:30 | Song C
            1:02:15 Song D Finale
            Thanks for listening.
        """.trimIndent()

        val chapters = YouTubeAudioSearchClient.parseTimestampChaptersFromDescription(
            description = description,
            parent = parentJukebox
        )
        assertEquals(4, chapters.size)

        assertEquals("Song A", chapters[0].title)
        assertEquals(0, chapters[0].startTimeSec)
        assertEquals(225, chapters[0].endTimeSec)
        assertEquals(225, chapters[0].durationSec)
        assertFalse(chapters[0].isPlaylist)
        assertEquals(parentJukebox.videoUrl, chapters[0].videoUrl)
        assertEquals(parentJukebox.thumbnailUrl, chapters[0].thumbnailUrl)

        assertEquals("Song B (Unplugged)", chapters[1].title)
        assertEquals(225, chapters[1].startTimeSec)
        assertEquals(450, chapters[1].endTimeSec)
        assertEquals(225, chapters[1].durationSec)

        assertEquals("Song C", chapters[2].title)
        assertEquals(450, chapters[2].startTimeSec)
        assertEquals(3735, chapters[2].endTimeSec)
        assertEquals(3285, chapters[2].durationSec)

        assertEquals("Song D Finale", chapters[3].title)
        assertEquals(3735, chapters[3].startTimeSec)
        assertEquals(4200, chapters[3].endTimeSec)
        assertEquals(465, chapters[3].durationSec)
    }

    @Test
    fun parseInnerTubeBrowsePlaylistTracks_extractsIndividualTracksAndRespectsCap() {
        val browseJson = """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "itemSectionRenderer": {
                                  "contents": [
                                    {
                                      "playlistVideoListRenderer": {
                                        "contents": [
                                          {
                                            "playlistVideoRenderer": {
                                              "videoId": "plSong00001",
                                              "title": { "runs": [{ "text": "Track One" }] },
                                              "shortBylineText": { "runs": [{ "text": "Artist One" }] },
                                              "lengthSeconds": "210",
                                              "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/plSong00001/hqdefault.jpg" }] }
                                            }
                                          },
                                          {
                                            "playlistVideoRenderer": {
                                              "videoId": "plSong00002",
                                              "title": { "runs": [{ "text": "Track Two" }] },
                                              "shortBylineText": { "runs": [{ "text": "Artist Two" }] },
                                              "lengthText": { "simpleText": "4:05" },
                                              "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/plSong00002/hqdefault.jpg" }] }
                                            }
                                          }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val items = YouTubeAudioSearchClient.parseInnerTubeBrowsePlaylistTracks(browseJson)
        assertEquals(2, items.size)
        assertEquals("plSong00001", items[0].id)
        assertEquals("Track One", items[0].title)
        assertEquals("Artist One", items[0].artist)
        assertEquals(210, items[0].durationSec)
        assertFalse(items[0].isPlaylist)

        assertEquals("plSong00002", items[1].id)
        assertEquals("Track Two", items[1].title)
        assertEquals(245, items[1].durationSec)
        assertFalse(items[1].isPlaylist)
    }

    @Test
    fun songMixerBetaViewModel_expandPlaylistCachesOnceAndExitAndEraseAllRamClearsState() {
        val fetchCount = AtomicInteger(0)
        val jukebox = YouTubeAudioTrack(
            id = "jukeboxRam01",
            title = "Studio Hits Jukebox",
            artist = "Hits Channel",
            durationSec = 2400,
            thumbnailUrl = "https://i.ytimg.com/vi/jukeboxRam01/hqdefault.jpg",
            videoUrl = "https://www.youtube.com/watch?v=jukeboxRam01",
            isPlaylist = true
        )
        val childTracks = listOf(
            YouTubeAudioTrack(
                id = "jukeboxRam01#ch0_0",
                title = "Opening Track",
                artist = "Hits Channel",
                durationSec = 225,
                thumbnailUrl = jukebox.thumbnailUrl,
                videoUrl = jukebox.videoUrl,
                isPlaylist = false,
                startTimeSec = 0,
                endTimeSec = 225
            ),
            YouTubeAudioTrack(
                id = "jukeboxRam01#ch1_225",
                title = "Second Track",
                artist = "Hits Channel",
                durationSec = 240,
                thumbnailUrl = jukebox.thumbnailUrl,
                videoUrl = jukebox.videoUrl,
                isPlaylist = false,
                startTimeSec = 225,
                endTimeSec = 465
            )
        )

        YouTubeAudioSearchClient.testPlaylistTracksOverride = { requested ->
            assertEquals(jukebox.id, requested.id)
            fetchCount.incrementAndGet()
            childTracks
        }

        val vm = SongMixerBetaViewModel(RuntimeEnvironment.getApplication())
        try {
            vm.onMixerOpened()
            vm.togglePlaylistExpand(jukebox)

            val deadlineMs = System.currentTimeMillis() + 3000L
            while (
                System.currentTimeMillis() < deadlineMs &&
                vm.state.value.expandedPlaylistTracks[jukebox.id] == null
            ) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15)
            }
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(jukebox.id, vm.state.value.expandedPlaylistId)
            assertEquals(2, vm.state.value.expandedPlaylistTracks[jukebox.id]?.size)
            assertTrue(vm.state.value.loadingPlaylistIds.isEmpty())
            assertEquals(1, fetchCount.get())

            // Collapse and expand again -> must reuse cache without triggering a second fetch
            vm.togglePlaylistExpand(jukebox)
            assertNull(vm.state.value.expandedPlaylistId)

            vm.togglePlaylistExpand(jukebox)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(jukebox.id, vm.state.value.expandedPlaylistId)
            assertEquals(1, fetchCount.get())

            // Exiting mixer must wipe all expanded playlist caches
            vm.exitAndEraseAllRam()
            assertNull(vm.state.value.expandedPlaylistId)
            assertTrue(vm.state.value.expandedPlaylistTracks.isEmpty())
            assertTrue(vm.state.value.loadingPlaylistIds.isEmpty())
        } finally {
            YouTubeAudioSearchClient.testPlaylistTracksOverride = null
            vm.exitAndEraseAllRam()
        }
    }

    @Test
    fun playlistChildTracks_missingThumbnailsFallbackToHqDefaultAndFilterSelfEntry() {
        // 1. InnerTube browse playlist JSON with missing/empty thumbnail arrays must auto-populate hqdefault.jpg
        val browseJsonMissingThumbs = """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "itemSectionRenderer": {
                                  "contents": [
                                    {
                                      "playlistVideoListRenderer": {
                                        "contents": [
                                          {
                                            "playlistVideoRenderer": {
                                              "videoId": "dQw4w9WgXcQ",
                                              "title": { "runs": [{ "text": "Track Without Thumb Field" }] },
                                              "shortBylineText": { "runs": [{ "text": "Artist A" }] },
                                              "lengthSeconds": "212"
                                            }
                                          },
                                          {
                                            "playlistVideoRenderer": {
                                              "videoId": "AbCdEf12345",
                                              "title": { "runs": [{ "text": "Track With Empty Thumbs Array" }] },
                                              "shortBylineText": { "runs": [{ "text": "Artist B" }] },
                                              "lengthText": { "simpleText": "3:30" },
                                              "thumbnail": { "thumbnails": [] }
                                            }
                                          },
                                          {
                                            "playlistVideoRenderer": {
                                              "videoId": "ZyXwVu98765",
                                              "title": { "runs": [{ "text": "Track With Explicit Thumb" }] },
                                              "shortBylineText": { "runs": [{ "text": "Artist C" }] },
                                              "lengthSeconds": "195",
                                              "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/ZyXwVu98765/mqdefault.jpg" }] }
                                            }
                                          }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val parsed = YouTubeAudioSearchClient.parseInnerTubeBrowsePlaylistTracks(browseJsonMissingThumbs)
        assertEquals(3, parsed.size)
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            parsed[0].thumbnailUrl
        )
        assertEquals(
            "https://i.ytimg.com/vi/AbCdEf12345/hqdefault.jpg",
            parsed[1].thumbnailUrl
        )
        assertEquals(
            "https://i.ytimg.com/vi/ZyXwVu98765/mqdefault.jpg",
            parsed[2].thumbnailUrl
        )

        // 2. Chapter-based jukebox items whose parent has a blank thumbnailUrl fall back to parent's hqdefault.jpg
        val parentJukebox = YouTubeAudioTrack(
            id = "JukeBox1234",
            title = "90s Acoustic Jukebox",
            artist = "Retro Channel",
            durationSec = 2400,
            thumbnailUrl = null,
            videoUrl = "https://www.youtube.com/watch?v=JukeBox1234",
            isPlaylist = true
        )
        val chapters = YouTubeAudioSearchClient.parseTimestampChaptersFromDescription(
            description = "00:00 First Song\n04:10 Second Song",
            parent = parentJukebox
        )
        assertEquals(2, chapters.size)
        assertEquals(
            "https://i.ytimg.com/vi/JukeBox1234/hqdefault.jpg",
            chapters[0].thumbnailUrl
        )
        assertEquals(
            "https://i.ytimg.com/vi/JukeBox1234/hqdefault.jpg",
            chapters[1].thumbnailUrl
        )

        // 3. finalizePlaylistChildTracks drops duplicate self-entries (matching full-length duration or parent ID)
        //    and fills missing child thumbnails with hqdefault.jpg
        val rawJukeboxChildren = listOf(
            YouTubeAudioTrack(
                id = "dupSelfTrack",
                title = "90s Acoustic Jukebox (Full Video)",
                artist = "Retro Channel",
                durationSec = 2400, // Exact same duration as parent jukebox -> duplicate self-entry!
                thumbnailUrl = null,
                videoUrl = "https://www.youtube.com/watch?v=OtherId1234",
                isPlaylist = false
            ),
            YouTubeAudioTrack(
                id = "JukeBox1234",
                title = "Parent Self Match",
                artist = "Retro Channel",
                durationSec = 210,
                thumbnailUrl = null,
                videoUrl = "https://www.youtube.com/watch?v=JukeBox1234",
                isPlaylist = false
            ),
            YouTubeAudioTrack(
                id = "RealSong123",
                title = "Real Individual Track",
                artist = "Studio Singer",
                durationSec = 235,
                thumbnailUrl = "",
                videoUrl = "https://www.youtube.com/watch?v=RealSong123",
                isPlaylist = false
            )
        )
        val finalized = YouTubeAudioSearchClient.finalizePlaylistChildTracks(parentJukebox, rawJukeboxChildren)
        assertEquals(1, finalized.size)
        assertEquals("RealSong123", finalized[0].id)
        assertEquals(
            "https://i.ytimg.com/vi/RealSong123/hqdefault.jpg",
            finalized[0].thumbnailUrl
        )
    }

    @Test
    fun validateSafeHttpsUrl_blocksHexOctalIntegerAndShorthandIpv4Literals() {
        assertNull(
            "Hex integer loopback literal must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://0x7f000001/test")
        )
        assertNull(
            "Decimal integer loopback literal must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://2130706433/test")
        )
        assertNull(
            "Octal dotted loopback literal must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://0177.0.0.1/test")
        )
        assertNull(
            "Octal integer loopback literal must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://017700000001/test")
        )
        assertNull(
            "Mixed hex dotted loopback literal must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://0x7f.0.0.1/test")
        )
        assertNull(
            "Full hex dotted loopback literal must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://0x7f.0x00.0x00.0x01/test")
        )
        assertNull(
            "Shorthand IPv4 loopback literal must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://127.1/test")
        )
        assertNull(
            "Leading-zero dotted loopback literal must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://127.000.000.001/test")
        )
        assertNull(
            "IPv4-mapped IPv6 loopback hex literal must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://[::ffff:7f00:1]/test")
        )
        assertNull(
            "Single-label internal host without public TLD must be blocked",
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://metadata/computeMetadata/v1/")
        )

        // Legitimate YouTube HTTPS domains remain allowed
        org.junit.Assert.assertNotNull(
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        org.junit.Assert.assertNotNull(
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")
        )
        org.junit.Assert.assertNotNull(
            YouTubeAudioSearchClient.validateSafeHttpsUrl("https://rr3---sn-4g5e6nze.googlevideo.com/videoplayback")
        )
    }

    @Test
    fun exitAndEraseAllRam_clearsRecommendationCacheAndThumbnailCache() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val vm = com.example.viewmodel.SongMixerBetaViewModel(app)
        val bmp = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.RGB_565)
        try {
            vm.onMixerOpened()
            val sampleTrack = YouTubeAudioTrack(
                id = "recTrack001",
                title = "Studio Reference",
                artist = "Audio Lab",
                durationSec = 210,
                thumbnailUrl = "https://i.ytimg.com/vi/recTrack001/hqdefault.jpg",
                videoUrl = "https://www.youtube.com/watch?v=recTrack001"
            )
            YouTubeAudioSearchClient.putThumbnailForTest(sampleTrack.thumbnailUrl!!, bmp)
            YouTubeAudioSearchClient.putRecommendationCacheForTest(
                com.example.model.YouTubeSearchTab.FOR_YOU,
                listOf(sampleTrack)
            )
            assertTrue(YouTubeAudioSearchClient.getThumbnailCacheSizeBytes() > 0)
            assertTrue(YouTubeAudioSearchClient.getRecommendationCacheSizeForTest() > 0)

            vm.exitAndEraseAllRam()

            assertEquals(
                "Thumbnail cache must be completely evicted on mixer exit",
                0,
                YouTubeAudioSearchClient.getThumbnailCacheSizeBytes()
            )
            assertEquals(
                "Recommendation cache must be completely cleared on mixer exit",
                0,
                YouTubeAudioSearchClient.getRecommendationCacheSizeForTest()
            )
        } finally {
            YouTubeAudioSearchClient.clearMemoryCaches()
            vm.exitAndEraseAllRam()
            bmp.recycle()
        }
    }
}
