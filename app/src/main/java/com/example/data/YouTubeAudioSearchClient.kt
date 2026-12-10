package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
 * NewPipeExtractor so format priority (`M4A/AAC` > `WEBM/OPUS` > other) can be verified cleanly.
 */
@Immutable
data class AudioStreamCandidate(
    val url: String,
    val formatKey: String,
    val bitrateKbps: Int
)

/**
 * YouTube Audio search & direct audio-stream resolver powered by `NewPipeExtractor` + `OkHttp`.
 *
 * Architecture & Safety:
 * - Initializes `NewPipe.init(...)` exactly once via a thread-safe atomic guard.
 * - Runs all network/extraction work off the Main thread on [Dispatchers.IO] with bounded timeouts.
 * - Enforces HTTPS-only SSRF validation (`https://` only, blocking credentials, loopback, RFC1918,
 *   link-local, and private IPv6 hosts).
 * - Prefers highest-bitrate `M4A`/`AAC` audio streams for maximum native Android `MediaExtractor`
 *   + `MediaCodec` compatibility across Android 6.0 (API 23) through Android 17 (API 37), with
 *   automatic fallback to `WEBM`/`OPUS`.
 */
object YouTubeAudioSearchClient {

    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    private const val CONNECT_TIMEOUT_SEC = 10L
    private const val READ_TIMEOUT_SEC = 15L
    private const val WRITE_TIMEOUT_SEC = 15L
    private const val CALL_TIMEOUT_SEC = 20L
    private const val MAX_SEARCH_RESULTS = 20
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024 // 4 MB safety cap for low-RAM phones

    private val DEFAULT_LOCALIZATION = Localization("en", "US")
    private val DEFAULT_CONTENT_COUNTRY = ContentCountry("IN")

    private val initialized = AtomicBoolean(false)

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val newPipeDownloader: Downloader by lazy {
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
     * Checks active network connectivity (API 23 -> API 37+) without blocking the UI thread.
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
     * userinfo credentials, and non-HTTPS schemes to prevent SSRF / cleartext leakage.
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

    private fun isPrivateOrLocalLiteralIp(host: String): Boolean {
        val cleaned = host.removePrefix("[").removeSuffix("]")
        val looksLikeIp = cleaned.all { it.isDigit() || it == '.' } || cleaned.contains(':')
        if (!looksLikeIp) return false
        val addr = runCatching { InetAddress.getByName(cleaned) }.getOrNull() ?: return true
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        if (addr is Inet4Address) {
            val b = addr.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            if (b0 == 10 || b0 == 127 || b0 == 0) return true
            if (b0 == 172 && b1 in 16..31) return true
            if (b0 == 192 && b1 == 168) return true
            if (b0 == 169 && b1 == 254) return true
            if (b0 == 100 && b1 in 64..127) return true // CGNAT
        } else if (addr is Inet6Address) {
            val b0 = addr.address[0].toInt() and 0xFF
            if ((b0 and 0xFE) == 0xFC) return true // fc00::/7 ULA
        }
        return false
    }

    /**
     * Pure deterministic stream selector:
     * 1. Filters to validated HTTPS URLs only.
     * 2. Prefers `M4A` / `AAC` (universally decoded by Android `MediaExtractor` + `MediaCodec` on API 23–37)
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
     * Searches YouTube for audio tracks asynchronously on [Dispatchers.IO] via `NewPipeExtractor`.
     */
    suspend fun searchSongs(query: String): Result<List<YouTubeAudioTrack>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim().take(120)
        if (trimmed.isEmpty()) return@withContext Result.success(emptyList())

        runCatching {
            ensureInitialized()
            val extractor = ServiceList.YouTube.getSearchExtractor(trimmed)
            extractor.fetchPage()

            val items = extractor.initialPage?.items.orEmpty()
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
                    ?.firstOrNull { validateSafeHttpsUrl(it.url) != null }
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
     * stream URL (preferring `M4A`/`AAC`, falling back to `WEBM`/`OPUS`) on [Dispatchers.IO].
     */
    suspend fun resolveAudioStreamUrl(videoUrl: String): Result<String> = withContext(Dispatchers.IO) {
        val safeVideoUrl = validateSafeHttpsUrl(videoUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid YouTube URL"))

        runCatching {
            ensureInitialized()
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
                ?: throw IOException("No compatible audio stream found for this YouTube video")
            best.url
        }
    }

    private fun extractVideoId(videoUrl: String): String? {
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
     * Lightweight OkHttp-backed [Downloader] implementation for `NewPipeExtractor`.
     */
    private class OkHttpNewPipeDownloader(
        private val client: OkHttpClient
    ) : Downloader() {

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
                .header("User-Agent", USER_AGENT)

            request.headers().forEach { (headerName, headerValues) ->
                if (!headerName.equals("User-Agent", ignoreCase = true)) {
                    reqBuilder.removeHeader(headerName)
                    headerValues.forEach { value ->
                        reqBuilder.addHeader(headerName, value)
                    }
                }
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 429) {
                    throw ReCaptchaException("YouTube rate limit (HTTP 429)", safeUrl)
                }

                val bodyString = resp.body?.let { body ->
                    val source = body.source()
                    source.request(MAX_RESPONSE_BYTES.toLong() + 1L)
                    if (source.buffer.size > MAX_RESPONSE_BYTES.toLong()) {
                        throw IOException("YouTube extractor response exceeded safety cap")
                    }
                    body.string()
                } ?: ""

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
