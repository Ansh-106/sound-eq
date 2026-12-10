package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Immutable
data class YouTubeAudioTrack(
    val id: String,
    val title: String,
    val artist: String,
    val durationSec: Int,
    val thumbnailUrl: String?,
    val videoUrl: String
)

/**
 * Lightweight, testable representation of a candidate YouTube audio stream extracted by
 * NewPipeExtractor or the InnerTube multi-client fallback so format priority
 * (`M4A/AAC` > `WEBM/OPUS` > other) can be verified cleanly.
 */
@Immutable
data class AudioStreamCandidate(
    val url: String,
    val formatKey: String,
    val bitrateKbps: Int
)

/**
 * Resolved YouTube audio stream together with the exact `User-Agent` used by the winning
 * extractor client (`ANDROID_VR` / `IOS` / `TVHTML5_SIMPLY_EMBEDDED_PLAYER` / `NewPipeExtractor`)
 * and normalized container extension (`"m4a"` or `"webm"`) so local cache downloading sends
 * matching headers and cookies.
 */
@Immutable
data class ResolvedYouTubeAudio(
    val url: String,
    val userAgent: String,
    val extension: String
)

/**
 * YouTube Audio search & direct audio-stream resolver powered by `NewPipeExtractor` + `OkHttp`.
 *
 * Architecture & Safety:
 * - Initializes `NewPipe.init(...)` exactly once via a thread-safe atomic guard with explicit
 *   `en-US` localization and `IN` content country.
 * - Persists YouTube session cookies (`CONSENT`, `VISITOR_INFO1_LIVE`, `YSC`) in a bounded
 *   in-memory [CookieJar] across search and stream extraction requests.
 * - Preserves mobile InnerTube `User-Agent` headers provided by NewPipeExtractor and falls back
 *   through `ANDROID_VR` -> `IOS` -> `TVHTML5_SIMPLY_EMBEDDED_PLAYER` (with fresh `visitorData`)
 *   when YouTube responds with `"The page needs to be reloaded."`, `LOGIN_REQUIRED`, or empty streams.
 * - Closes DNS-rebinding and redirect SSRF bypasses via a custom OkHttp [Dns] resolver and a
 *   network [Interceptor] validating every hop against [validateSafeHttpsUrl] before socket open.
 * - Prefers highest-bitrate `M4A`/`AAC` audio streams for maximum native Android `MediaExtractor`
 *   + `MediaCodec` compatibility across Android 8.0 (API 26) through Android 17 (API 37), with
 *   automatic fallback to `WEBM`/`OPUS`.
 */
object YouTubeAudioSearchClient {

    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    private const val CONNECT_TIMEOUT_SEC = 10L
    private const val READ_TIMEOUT_SEC = 15L
    private const val WRITE_TIMEOUT_SEC = 15L
    private const val CALL_TIMEOUT_SEC = 20L
    private const val DOWNLOAD_READ_TIMEOUT_SEC = 30L
    private const val DOWNLOAD_CALL_TIMEOUT_SEC = 90L
    private const val MAX_SEARCH_RESULTS = 20
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024 // 4 MB safety cap for low-RAM phones
    const val MAX_AUDIO_DOWNLOAD_BYTES = 30L * 1024L * 1024L // 30 MB safety cap for local audio cache
    private const val DOWNLOAD_BUFFER_BYTES = 8 * 1024
    private const val MAX_SESSION_COOKIES = 64
    private const val INNERTUBE_PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val INNERTUBE_VISITOR_ID_URL = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val DEFAULT_LOCALIZATION = Localization("en", "US")
    private val DEFAULT_CONTENT_COUNTRY = ContentCountry("IN")

    private val initialized = AtomicBoolean(false)

    private val sessionCookieJar = InMemorySessionCookieJar()

    internal val safePublicDns: Dns = SafePublicDns()

    internal val safeRedirectNetworkInterceptor: Interceptor = SafeRedirectNetworkInterceptor()

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .cookieJar(sessionCookieJar)
            .dns(safePublicDns)
            .addNetworkInterceptor(safeRedirectNetworkInterceptor)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val downloadOkHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .readTimeout(DOWNLOAD_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(DOWNLOAD_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }

    private val newPipeDownloader: OkHttpNewPipeDownloader by lazy {
        OkHttpNewPipeDownloader(okHttpClient)
    }

    /**
     * Initializes NewPipeExtractor once safely with an explicitly supported localization
     * (`en-US`) and content country (`IN`) so device locales like `en-GB` never crash
     * YouTube extractors. Idempotent across repeated calls and tests.
     */
    fun ensureInitialized() {
        if (initialized.get()) return
        synchronized(this) {
            if (!initialized.get()) {
                NewPipe.init(
                    newPipeDownloader,
                    DEFAULT_LOCALIZATION,
                    DEFAULT_CONTENT_COUNTRY
                )
                initialized.set(true)
            }
        }
    }

    /**
     * Checks active network connectivity (API 26 -> API 37+) without blocking the UI thread.
     */
    fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        return runCatching {
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(false)
    }

    /**
     * Strictly validates an HTTPS URL and blocks loopback, link-local, RFC1918 private networks,
     * CGNAT, IPv6 ULA, userinfo credentials, and non-HTTPS schemes to prevent SSRF / cleartext leakage.
     */
    fun validateSafeHttpsUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 4096) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return null
        if (host.isEmpty() || host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) {
            return null
        }
        if (isPrivateOrLocalLiteralIp(host)) return null
        return uri.toASCIIString()
    }

    /**
     * Validates a redirect hop (`Location` header resolved against [currentUrl]) to ensure a
     * public `https://` URL can never redirect into cleartext `http://` or a private/local host.
     */
    fun validateRedirectTarget(currentUrl: String, locationHeader: String?): String? {
        val loc = locationHeader?.trim().orEmpty()
        if (loc.isEmpty()) return null
        val base = currentUrl.toHttpUrlOrNull() ?: return null
        val resolved = base.resolve(loc)?.toString() ?: return null
        return validateSafeHttpsUrl(resolved)
    }

    /**
     * Returns `true` if [addr] belongs to any loopback, link-local, site-local, multicast,
     * any-local, RFC1918 (`10/8`, `172.16/12`, `192.168/16`), CGNAT (`100.64/10`), or
     * IPv6 ULA (`fc00::/7`) range (including IPv4-mapped IPv6 addresses).
     */
    fun isPrivateOrLocalInetAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        if (addr is Inet4Address) {
            return isPrivateOrLocalIpv4Bytes(addr.address)
        }
        if (addr is Inet6Address) {
            val bytes = addr.address
            if (bytes.size == 16) {
                val b0 = bytes[0].toInt() and 0xFF
                if ((b0 and 0xFE) == 0xFC) return true // fc00::/7 ULA
                // IPv4-mapped IPv6 ::ffff:a.b.c.d
                var isIpv4Mapped = true
                for (i in 0 until 10) {
                    if (bytes[i].toInt() != 0) {
                        isIpv4Mapped = false
                        break
                    }
                }
                if (isIpv4Mapped &&
                    (bytes[10].toInt() and 0xFF) == 0xFF &&
                    (bytes[11].toInt() and 0xFF) == 0xFF
                ) {
                    val v4 = byteArrayOf(bytes[12], bytes[13], bytes[14], bytes[15])
                    if (isPrivateOrLocalIpv4Bytes(v4)) return true
                }
            }
        }
        return false
    }

    private fun isPrivateOrLocalIpv4Bytes(b: ByteArray): Boolean {
        if (b.size < 4) return true
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        if (b0 == 0 || b0 == 10 || b0 == 127) return true
        if (b0 == 172 && b1 in 16..31) return true
        if (b0 == 192 && b1 == 168) return true
        if (b0 == 169 && b1 == 254) return true
        if (b0 == 100 && b1 in 64..127) return true // CGNAT 100.64.0.0/10
        if (b0 >= 224) return true // Multicast / reserved
        return false
    }

    /**
     * Validates a resolved DNS address list before OkHttp opens any socket, blocking DNS-rebinding
     * attacks that resolve a public-looking domain to a private/loopback/link-local/CGNAT/ULA IP.
     */
    @Throws(UnknownHostException::class)
    fun validateResolvedAddresses(hostname: String, addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.isEmpty()) {
            throw UnknownHostException("No DNS addresses resolved for $hostname")
        }
        for (addr in addresses) {
            if (isPrivateOrLocalInetAddress(addr)) {
                throw UnknownHostException("Blocked private or local DNS resolution for $hostname")
            }
        }
        return addresses
    }

    private fun isPrivateOrLocalLiteralIp(host: String): Boolean {
        val cleaned = host.removePrefix("[").removeSuffix("]")
        val looksLikeIp = cleaned.all { it.isDigit() || it == '.' } || cleaned.contains(':')
        if (!looksLikeIp) return false
        val addr = runCatching { InetAddress.getByName(cleaned) }.getOrNull() ?: return true
        return isPrivateOrLocalInetAddress(addr)
    }

    /**
     * Pure deterministic stream selector:
     * 1. Filters to validated HTTPS URLs only.
     * 2. Prefers `M4A` / `AAC` (universally decoded by Android `MediaExtractor` + `MediaCodec` on API 26–37)
     *    and chooses the highest bitrate within that tier.
     * 3. Falls back to `WEBM` / `OPUS` (highest bitrate), then any remaining audio stream.
     */
    fun selectBestAudioStream(candidates: List<AudioStreamCandidate>): AudioStreamCandidate? {
        val valid = candidates.mapNotNull { candidate ->
            val safeUrl = validateSafeHttpsUrl(candidate.url) ?: return@mapNotNull null
            candidate.copy(url = safeUrl, bitrateKbps = candidate.bitrateKbps.coerceAtLeast(0))
        }
        if (valid.isEmpty()) return null

        return valid.maxWithOrNull(
            compareBy<AudioStreamCandidate> { formatPriorityScore(it.formatKey) }
                .thenBy { it.bitrateKbps }
        )
    }

    private fun formatPriorityScore(formatKey: String): Int {
        val key = formatKey.lowercase(Locale.US)
        return when {
            key.contains("m4a") || key.contains("mp4") || key.contains("aac") -> 3
            key.contains("webm") || key.contains("opus") -> 2
            else -> 1
        }
    }

    /**
     * Maps a stream format/MIME hint strictly to a safe local container extension (`"m4a"` or `"webm"`).
     */
    fun inferAudioExtension(formatKey: String): String {
        val key = formatKey.lowercase(Locale.US)
        return when {
            key.contains("m4a") || key.contains("mp4") || key.contains("aac") -> "m4a"
            key.contains("webm") || key.contains("opus") -> "webm"
            else -> "m4a"
        }
    }

    /**
     * Verifies that an audio download HTTP response is `200` or `206` and carries an audio or
     * binary stream `Content-Type` (rejecting HTML consent/error pages).
     */
    fun isValidAudioDownloadResponse(httpCode: Int, contentType: String?): Boolean {
        if (httpCode != 200 && httpCode != 206) return false
        val normalized = contentType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.US)
            .orEmpty()
        if (normalized.isEmpty() || normalized.startsWith("text/")) return false
        return normalized.startsWith("audio/") || normalized == "application/octet-stream"
    }

    /**
     * Searches YouTube for audio tracks asynchronously on [Dispatchers.IO] via `NewPipeExtractor`.
     */
    suspend fun searchSongs(query: String): Result<List<YouTubeAudioTrack>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim().take(120)
        if (trimmed.isEmpty()) return@withContext Result.success(emptyList())

        runCatching {
            ensureInitialized()
            val extractor = ServiceList.YouTube.getSearchExtractor(trimmed)
            extractor.fetchPage()

            val items = extractor.initialPage.items
            val tracks = ArrayList<YouTubeAudioTrack>(MAX_SEARCH_RESULTS)
            for (item in items) {
                if (tracks.size >= MAX_SEARCH_RESULTS) break
                if (item !is StreamInfoItem) continue
                val safeVideoUrl = validateSafeHttpsUrl(item.url) ?: continue
                val durationSec = item.duration.coerceAtLeast(0L).coerceAtMost(86_400L).toInt()
                // Skip livestreams (negative/zero duration) because Dual-Deck PCM decoding requires bounded length
                if (item.duration <= 0L) continue

                val cleanTitle = item.name?.trim().orEmpty().take(96)
                if (cleanTitle.isEmpty()) continue
                val cleanArtist = item.uploaderName?.trim().orEmpty().take(72)
                    .ifBlank { "YouTube" }
                val thumbUrl = item.thumbnails
                    .firstOrNull { validateSafeHttpsUrl(it.url) != null }
                    ?.url
                val trackId = extractVideoId(safeVideoUrl) ?: "yt_${tracks.size}_${safeVideoUrl.hashCode()}"

                tracks.add(
                    YouTubeAudioTrack(
                        id = trackId,
                        title = cleanTitle,
                        artist = cleanArtist,
                        durationSec = durationSec,
                        thumbnailUrl = thumbUrl,
                        videoUrl = safeVideoUrl
                    )
                )
            }
            tracks
        }
    }

    /**
     * Resolves a YouTube watch/video URL to the highest-bitrate compatible direct HTTPS audio
     * stream together with the exact `User-Agent` used by the winning client and its container
     * extension (`"m4a"` or `"webm"`), on [Dispatchers.IO].
     *
     * If `NewPipeExtractor` fails with `"The page needs to be reloaded."`, `LOGIN_REQUIRED`, or
     * returns an empty stream list, automatically runs a lightweight multi-client InnerTube
     * fallback chain (`ANDROID_VR` -> `IOS` -> `TVHTML5_SIMPLY_EMBEDDED_PLAYER`) with fresh
     * `visitorData` over the same hardened [okHttpClient].
     */
    suspend fun resolveAudioStream(videoUrl: String): Result<ResolvedYouTubeAudio> = withContext(Dispatchers.IO) {
        val safeVideoUrl = validateSafeHttpsUrl(videoUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid YouTube URL"))

        val primaryResult = runCatching {
            ensureInitialized()
            newPipeDownloader.resetLastPlayerUserAgent()
            val streamExtractor = ServiceList.YouTube.getStreamExtractor(safeVideoUrl)
            streamExtractor.fetchPage()

            val candidates = streamExtractor.audioStreams.orEmpty().mapNotNull { stream ->
                val rawUrl = stream.content?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val fmt = listOfNotNull(stream.format?.suffix, stream.format?.name, stream.format?.mimeType)
                    .joinToString(" ")
                val bitrate = stream.averageBitrate.coerceAtLeast(0)
                AudioStreamCandidate(
                    url = rawUrl,
                    formatKey = fmt,
                    bitrateKbps = bitrate
                )
            }

            val best = selectBestAudioStream(candidates)
                ?: throw IOException("Empty audio stream list from NewPipeExtractor")
            ResolvedYouTubeAudio(
                url = best.url,
                userAgent = newPipeDownloader.lastPlayerUserAgent.ifBlank { USER_AGENT },
                extension = inferAudioExtension(best.formatKey)
            )
        }

        if (primaryResult.isSuccess) {
            return@withContext primaryResult
        }

        val primaryError = primaryResult.exceptionOrNull()
        val videoId = extractVideoId(safeVideoUrl)
        if (videoId != null && shouldTriggerInnerTubeFallback(primaryError)) {
            val fallbackAudio = resolveViaInnerTubeFallbackChain(videoId)
            if (fallbackAudio != null) {
                return@withContext Result.success(fallbackAudio)
            }
        }

        Result.failure(
            primaryError ?: IOException("No compatible audio stream found for this YouTube video")
        )
    }

    /**
     * Backwards-compatible wrapper returning only the resolved HTTPS stream URL.
     */
    suspend fun resolveAudioStreamUrl(videoUrl: String): Result<String> =
        resolveAudioStream(videoUrl).map { it.url }

    /**
     * Downloads a [ResolvedYouTubeAudio] stream into a local seekable [targetFile] on [Dispatchers.IO]
     * using the same hardened [okHttpClient] stack (shared [CookieJar], [SafePublicDns],
     * [SafeRedirectNetworkInterceptor], and the exact matched `User-Agent`).
     *
     * Enforces:
     * - Strict HTTPS + non-private destination validation.
     * - HTTP `200`/`206` and `audio/` or `application/octet-stream` `Content-Type` verification.
     * - 30 MB streaming size safety cap.
     * - Atomic `.tmp` -> [targetFile] replacement with full cleanup on error or cancellation.
     */
    suspend fun downloadAudioToCacheFile(
        resolved: ResolvedYouTubeAudio,
        targetFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        val safeUrl = validateSafeHttpsUrl(resolved.url)
            ?: return@withContext Result.failure(IllegalArgumentException("Blocked unsafe audio stream URL"))

        val parentDir = targetFile.parentFile
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid cache target path"))
        if (!parentDir.exists() && !parentDir.mkdirs()) {
            return@withContext Result.failure(IOException("Could not create audio cache directory"))
        }

        val tmpFile = File(parentDir, "${targetFile.name}.tmp")
        runCatching { if (tmpFile.exists()) tmpFile.delete() }

        val effectiveUserAgent = resolved.userAgent.trim().ifBlank { USER_AGENT }
        val request = okhttp3.Request.Builder()
            .url(safeUrl)
            .get()
            .header("User-Agent", effectiveUserAgent)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .build()

        val call = downloadOkHttpClient.newCall(request)
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { resp ->
                val contentType = resp.header("Content-Type")
                if (!isValidAudioDownloadResponse(resp.code, contentType)) {
                    throw IOException(
                        "Unexpected YouTube audio response (HTTP ${resp.code}, ${contentType ?: "unknown"})"
                    )
                }

                val body = resp.body ?: throw IOException("Empty YouTube audio response body")
                val declaredLength = body.contentLength()
                if (declaredLength > MAX_AUDIO_DOWNLOAD_BYTES) {
                    throw IOException("YouTube audio stream exceeds 30 MB safety limit")
                }

                var totalWritten = 0L
                val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                body.byteStream().use { input ->
                    BufferedOutputStream(FileOutputStream(tmpFile), DOWNLOAD_BUFFER_BYTES * 2).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            totalWritten += read.toLong()
                            if (totalWritten > MAX_AUDIO_DOWNLOAD_BYTES) {
                                throw IOException("YouTube audio stream exceeded 30 MB safety limit")
                            }
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                    }
                }

                if (totalWritten <= 0L) {
                    throw IOException("Downloaded YouTube audio file was empty")
                }
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            Result.success(targetFile)
        } catch (ce: CancellationException) {
            runCatching { call.cancel() }
            runCatching { tmpFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { call.cancel() }
            runCatching { tmpFile.delete() }
            Result.failure(t)
        }
    }

    internal fun shouldTriggerInnerTubeFallback(error: Throwable?): Boolean {
        if (error == null) return true
        var cur: Throwable? = error
        while (cur != null) {
            val msg = cur.message?.lowercase(Locale.US).orEmpty()
            if (msg.contains("the page needs to be reloaded") ||
                msg.contains("login_required") ||
                msg.contains("sign in to confirm") ||
                msg.contains("empty audio stream") ||
                msg.contains("no compatible audio stream") ||
                msg.contains("playable") ||
                msg.contains("bot")
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private data class InnerTubeFallbackClient(
        val clientName: String,
        val clientVersion: String,
        val clientHeaderId: String,
        val userAgent: String,
        val osName: String? = null,
        val osVersion: String? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val androidSdkVersion: Int? = null,
        val embedUrl: String? = null
    )

    private val FALLBACK_CLIENTS = listOf(
        InnerTubeFallbackClient(
            clientName = "ANDROID_VR",
            clientVersion = "1.60.19",
            clientHeaderId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            osName = "Android",
            osVersion = "12L",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            androidSdkVersion = 32
        ),
        InnerTubeFallbackClient(
            clientName = "IOS",
            clientVersion = "20.03.02",
            clientHeaderId = "5",
            userAgent = "com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)",
            osName = "iPhone",
            osVersion = "18.2.1.22C161",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2"
        ),
        InnerTubeFallbackClient(
            clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            clientVersion = "2.0",
            clientHeaderId = "85",
            userAgent = USER_AGENT,
            embedUrl = "https://www.youtube.com"
        )
    )

    private fun resolveViaInnerTubeFallbackChain(videoId: String): ResolvedYouTubeAudio? {
        for (client in FALLBACK_CLIENTS) {
            val visitorData = fetchFreshVisitorData(client)
            val candidates = fetchInnerTubePlayerAudioCandidates(videoId, client, visitorData)
            val best = selectBestAudioStream(candidates)
            if (best != null) {
                return ResolvedYouTubeAudio(
                    url = best.url,
                    userAgent = client.userAgent,
                    extension = inferAudioExtension(best.formatKey)
                )
            }
        }
        return null
    }

    private fun fetchFreshVisitorData(client: InnerTubeFallbackClient): String? {
        return runCatching {
            val payload = JSONObject().apply {
                put("context", buildInnerTubeContextJson(client, visitorData = null))
            }
            val req = okhttp3.Request.Builder()
                .url(INNERTUBE_VISITOR_ID_URL)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", client.userAgent)
                .header("Content-Type", "application/json")
                .header("X-YouTube-Client-Name", client.clientHeaderId)
                .header("X-YouTube-Client-Version", client.clientVersion)
                .header("Origin", "https://www.youtube.com")
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = readBoundedResponseBody(resp) ?: return@runCatching null
                val json = JSONObject(body)
                json.optJSONObject("responseContext")
                    ?.optString("visitorData")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    private fun fetchInnerTubePlayerAudioCandidates(
        videoId: String,
        client: InnerTubeFallbackClient,
        visitorData: String?
    ): List<AudioStreamCandidate> {
        return runCatching {
            val payload = JSONObject().apply {
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                put("context", buildInnerTubeContextJson(client, visitorData))
            }
            val reqBuilder = okhttp3.Request.Builder()
                .url(INNERTUBE_PLAYER_URL)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", client.userAgent)
                .header("Content-Type", "application/json")
                .header("X-YouTube-Client-Name", client.clientHeaderId)
                .header("X-YouTube-Client-Version", client.clientVersion)
                .header("Origin", "https://www.youtube.com")
            if (!visitorData.isNullOrBlank()) {
                reqBuilder.header("X-Goog-Visitor-Id", visitorData)
            }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = readBoundedResponseBody(resp) ?: return@runCatching emptyList()
                parseInnerTubeAudioCandidates(body)
            }
        }.getOrDefault(emptyList())
    }

    private fun buildInnerTubeContextJson(
        client: InnerTubeFallbackClient,
        visitorData: String?
    ): JSONObject {
        val clientObj = JSONObject().apply {
            put("clientName", client.clientName)
            put("clientVersion", client.clientVersion)
            put("hl", DEFAULT_LOCALIZATION.languageCode)
            put("gl", DEFAULT_CONTENT_COUNTRY.countryCode)
            put("utcOffsetMinutes", 0)
            client.osName?.let { put("osName", it) }
            client.osVersion?.let { put("osVersion", it) }
            client.deviceMake?.let { put("deviceMake", it) }
            client.deviceModel?.let { put("deviceModel", it) }
            client.androidSdkVersion?.let { put("androidSdkVersion", it) }
            if (!visitorData.isNullOrBlank()) {
                put("visitorData", visitorData)
            }
        }
        return JSONObject().apply {
            put("client", clientObj)
            if (!client.embedUrl.isNullOrBlank()) {
                put("thirdParty", JSONObject().apply {
                    put("embedUrl", client.embedUrl)
                })
            }
        }
    }

    internal fun parseInnerTubeAudioCandidates(rawJson: String): List<AudioStreamCandidate> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val status = root.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
        if (status.isNotEmpty() && !status.equals("OK", ignoreCase = true)) {
            return emptyList()
        }
        val streamingData = root.optJSONObject("streamingData") ?: return emptyList()
        val out = ArrayList<AudioStreamCandidate>(12)
        val adaptive = streamingData.optJSONArray("adaptiveFormats")
        if (adaptive != null) {
            for (i in 0 until adaptive.length()) {
                val fmt = adaptive.optJSONObject(i) ?: continue
                val mime = fmt.optString("mimeType").orEmpty()
                if (!mime.startsWith("audio/", ignoreCase = true)) continue
                val url = fmt.optString("url").trim()
                if (url.isEmpty()) continue
                val rawBitrate = fmt.optInt("averageBitrate", fmt.optInt("bitrate", 0))
                val bitrateKbps = (rawBitrate / 1000).coerceAtLeast(0)
                out.add(AudioStreamCandidate(url = url, formatKey = mime, bitrateKbps = bitrateKbps))
            }
        }
        if (out.isEmpty()) {
            val muxed = streamingData.optJSONArray("formats")
            if (muxed != null) {
                for (i in 0 until muxed.length()) {
                    val fmt = muxed.optJSONObject(i) ?: continue
                    val mime = fmt.optString("mimeType").orEmpty()
                    val url = fmt.optString("url").trim()
                    if (url.isEmpty()) continue
                    val rawBitrate = fmt.optInt("averageBitrate", fmt.optInt("bitrate", 0))
                    val bitrateKbps = (rawBitrate / 1000).coerceAtLeast(0)
                    out.add(AudioStreamCandidate(url = url, formatKey = mime, bitrateKbps = bitrateKbps))
                }
            }
        }
        return out
    }

    private fun readBoundedResponseBody(resp: okhttp3.Response): String? {
        val body = resp.body ?: return null
        val source = body.source()
        source.request(MAX_RESPONSE_BYTES.toLong() + 1L)
        if (source.buffer.size > MAX_RESPONSE_BYTES.toLong()) {
            throw IOException("YouTube extractor response exceeded safety cap")
        }
        return body.string()
    }

    internal fun extractVideoId(videoUrl: String): String? {
        val uri = runCatching { URI(videoUrl) }.getOrNull() ?: return null
        val query = uri.rawQuery.orEmpty()
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == "v") {
                val value = pair.substring(eq + 1).trim()
                if (value.isNotEmpty() && value.length <= 32) return value
            }
        }
        val lastSeg = uri.path?.trimEnd('/')?.substringAfterLast('/')?.trim().orEmpty()
        return lastSeg.takeIf { it.isNotEmpty() && it.length <= 32 && it != "watch" }
    }

    /**
     * Determines whether [requestHeaders] already supplies a non-blank `User-Agent` header
     * (case-insensitive) so mobile InnerTube client headers are never clobbered.
     */
    internal fun hasCustomUserAgent(requestHeaders: Map<String, List<String>>): Boolean {
        return requestHeaders.entries.any { (name, values) ->
            name.equals("User-Agent", ignoreCase = true) && values.any { it.isNotBlank() }
        }
    }

    /**
     * Bounded thread-safe in-memory [CookieJar] persisting YouTube session cookies
     * (`CONSENT`, `VISITOR_INFO1_LIVE`, `YSC`, etc.) across search & stream requests.
     */
    private class InMemorySessionCookieJar : CookieJar {
        private val lock = Any()
        private val store = LinkedHashMap<String, Cookie>(MAX_SESSION_COOKIES)

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isEmpty()) return
            val nowMs = System.currentTimeMillis()
            synchronized(lock) {
                for (cookie in cookies) {
                    val key = "${cookie.domain}|${cookie.path}|${cookie.name}"
                    if (cookie.expiresAt <= nowMs) {
                        store.remove(key)
                    } else {
                        store.remove(key) // Refresh insertion order for LRU eviction
                        store[key] = cookie
                        while (store.size > MAX_SESSION_COOKIES) {
                            val oldestKey = store.keys.firstOrNull() ?: break
                            store.remove(oldestKey)
                        }
                    }
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val nowMs = System.currentTimeMillis()
            synchronized(lock) {
                val matching = ArrayList<Cookie>()
                val iterator = store.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    val cookie = entry.value
                    if (cookie.expiresAt <= nowMs) {
                        iterator.remove()
                    } else if (cookie.matches(url) && (!cookie.secure || url.isHttps)) {
                        matching.add(cookie)
                    }
                }
                return matching
            }
        }
    }

    /**
     * Custom OkHttp [Dns] resolver that blocks DNS rebinding to loopback, link-local,
     * site-local, multicast, RFC1918, CGNAT (`100.64.0.0/10`), and IPv6 ULA (`fc00::/7`)
     * addresses BEFORE OkHttp opens any socket.
     */
    private class SafePublicDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val resolved = Dns.SYSTEM.lookup(hostname)
            return validateResolvedAddresses(hostname, resolved)
        }
    }

    /**
     * Network [Interceptor] enforcing [validateSafeHttpsUrl] on every wire hop and every
     * redirect `Location` target so public HTTPS URLs can never redirect into cleartext HTTP
     * or private/local addresses.
     */
    private class SafeRedirectNetworkInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            val req = chain.request()
            val reqUrl = req.url.toString()
            if (validateSafeHttpsUrl(reqUrl) == null) {
                throw IOException("Blocked non-HTTPS or unsafe request target")
            }
            val response = chain.proceed(req)
            if (response.isRedirect) {
                val location = response.header("Location")
                if (location != null && validateRedirectTarget(reqUrl, location) == null) {
                    response.close()
                    throw IOException("Blocked unsafe redirect target")
                }
            }
            return response
        }
    }

    /**
     * Lightweight OkHttp-backed [Downloader] implementation for `NewPipeExtractor`.
     */
    private class OkHttpNewPipeDownloader(
        private val client: OkHttpClient
    ) : Downloader() {

        @Volatile
        var lastPlayerUserAgent: String = USER_AGENT
            private set

        fun resetLastPlayerUserAgent() {
            lastPlayerUserAgent = USER_AGENT
        }

        override fun execute(request: Request): Response {
            val safeUrl = validateSafeHttpsUrl(request.url())
                ?: throw IOException("Blocked non-HTTPS or unsafe extractor URL")

            val httpMethod = request.httpMethod()
            val dataToSend = request.dataToSend()
            val requestBody = when {
                dataToSend != null -> dataToSend.toRequestBody(null)
                httpMethod.equals("POST", ignoreCase = true) || httpMethod.equals("PUT", ignoreCase = true) ->
                    ByteArray(0).toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull())
                else -> null
            }

            val reqBuilder = okhttp3.Request.Builder()
                .method(httpMethod, requestBody)
                .url(safeUrl)

            val incomingHeaders = request.headers()
            var effectiveUserAgent: String? = null
            incomingHeaders.forEach { (headerName, headerValues) ->
                reqBuilder.removeHeader(headerName)
                headerValues.forEach { value ->
                    reqBuilder.addHeader(headerName, value)
                    if (headerName.equals("User-Agent", ignoreCase = true) && value.isNotBlank()) {
                        effectiveUserAgent = value
                    }
                }
            }

            // Only attach desktop Firefox User-Agent when the extractor request did not provide one
            // so mobile InnerTube ANDROID/IOS requests keep their native client headers intact.
            if (!hasCustomUserAgent(incomingHeaders)) {
                reqBuilder.header("User-Agent", USER_AGENT)
                effectiveUserAgent = USER_AGENT
            }

            if (safeUrl.contains("/youtubei/v1/player", ignoreCase = true)) {
                lastPlayerUserAgent = effectiveUserAgent?.ifBlank { USER_AGENT } ?: USER_AGENT
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 429) {
                    throw ReCaptchaException("YouTube rate limit (HTTP 429)", safeUrl)
                }

                val bodyString = readBoundedResponseBody(resp) ?: ""
                val latestUrl = resp.request.url.toString()
                return Response(
                    resp.code,
                    resp.message,
                    resp.headers.toMultimap(),
                    bodyString,
                    latestUrl
                )
            }
        }
    }
}
