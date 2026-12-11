package com.example

import com.example.data.AudioStreamCandidate
import com.example.data.ResolvedYouTubeAudio
import com.example.data.YouTubeAudioSearchClient
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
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
}
