package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.LruCache
import androidx.compose.runtime.Immutable
import com.example.model.YouTubeSearchTab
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
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamSegment
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
    val videoUrl: String,
    val isPlaylist: Boolean = false,
    val playlistId: String? = null,
    val trackCountHint: Int? = null,
    val startTimeSec: Int = 0,
    val endTimeSec: Int? = null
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
    private const val ANDROID_VR_USER_AGENT =
        "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val IOS_USER_AGENT =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    private const val ANDROID_USER_AGENT =
        "com.google.android.youtube/20.10.38 (Linux; U; Android 14; en_US) gzip"
    private const val ANDROID_SEARCH_CLIENT_VERSION = "19.44.38"
    private const val ANDROID_SEARCH_USER_AGENT =
        "com.google.android.youtube/19.44.38 (Linux; U; Android 14; en_US) gzip"
    private const val WEB_SEARCH_CLIENT_VERSION = "2.20241120.01.00"
    private const val ACCEPT_LANGUAGE_EN_US = "en-US,en;q=0.9"
    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,32}$")
    private val CANONICAL_YT_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val PLAYLIST_ID_REGEX = Regex("^[A-Za-z0-9_-]{8,64}$")
    private val TIMESTAMP_TOKEN_REGEX =
        Regex("(?:^|[\\s\\[(\\|•–—-])((?:\\d{1,2}:)?\\d{1,2}:\\d{2})(?=[\\s\\])\\|•–—:-]|$)")
    private val LEADING_TRACK_INDEX_REGEX =
        Regex("^\\s*(?:\\d{1,3}\\s*[.)\\]:\\-–—]|[-–—•|:]+)\\s*")
    private val TRAILING_DELIM_REGEX = Regex("[\\s\\-–—•|:(\\[]+$")
    private val DIGITS_REGEX = Regex("(\\d+)")

    const val JUKEBOX_MIN_DURATION_SEC = 900 // 15+ minutes -> expandable jukebox/compilation
    const val MAX_PLAYLIST_TRACKS = 25
    private const val CONNECT_TIMEOUT_SEC = 10L
    private const val READ_TIMEOUT_SEC = 15L
    private const val WRITE_TIMEOUT_SEC = 15L
    private const val CALL_TIMEOUT_SEC = 20L
    private const val DOWNLOAD_READ_TIMEOUT_SEC = 30L
    private const val DOWNLOAD_CALL_TIMEOUT_SEC = 90L
    private const val MAX_SEARCH_RESULTS = 20
    private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024 // 8 MB safety cap (handles large YouTube base.js)
    const val MAX_AUDIO_DOWNLOAD_BYTES = 30L * 1024L * 1024L // 30 MB safety cap for local audio cache
    private const val DOWNLOAD_BUFFER_BYTES = 8 * 1024
    private const val VIDEOPLAYBACK_CHUNK_BYTES = 2L * 1024L * 1024L // 2 MB range chunks matching NewPipe
    private val VIDEOPLAYBACK_POST_BODY = byteArrayOf(0x78, 0x00) // Official YouTube/NewPipe videoplayback POST payload
    private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
    private const val MAX_SESSION_COOKIES = 64
    private const val INNERTUBE_PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val INNERTUBE_GAPIS_PLAYER_URL = "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false"
    private const val INNERTUBE_VISITOR_ID_URL = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false"
    internal const val INNERTUBE_SEARCH_URL = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false"
    internal const val INNERTUBE_BROWSE_URL = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
    private const val YOUTUBE_ORIGIN = "https://www.youtube.com"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val CPN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private val secureRandom = SecureRandom()

    private val DEFAULT_LOCALIZATION = Localization("en", "US")
    private val DEFAULT_CONTENT_COUNTRY = ContentCountry("IN")

    private val initialized = AtomicBoolean(false)

    internal val sessionCookieJar = InMemorySessionCookieJar()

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

    private const val THUMBNAIL_CACHE_MAX_BYTES = 4 * 1024 * 1024 // 4 MB strict RAM cap
    private const val THUMBNAIL_TARGET_PX = 128
    private const val MAX_THUMBNAIL_BYTES = 512 * 1024 // 512 KB per thumbnail safety cap

    private val thumbnailCache = object : LruCache<String, Bitmap>(THUMBNAIL_CACHE_MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    private val recommendationCache = ConcurrentHashMap<YouTubeSearchTab, List<YouTubeAudioTrack>>()

    @Volatile
    internal var testDownloadClientOverride: OkHttpClient? = null

    @Volatile
    internal var testSearchClientOverride: OkHttpClient? = null

    @Volatile
    internal var testThumbnailClientOverride: OkHttpClient? = null

    @Volatile
    internal var testPrimarySearchErrorOverride: Throwable? = null

    @Volatile
    internal var testRecommendationOverride: (suspend (YouTubeSearchTab) -> Result<List<YouTubeAudioTrack>>)? = null

    @Volatile
    internal var testPlaylistTracksOverride: (suspend (YouTubeAudioTrack) -> List<YouTubeAudioTrack>)? = null

    @Volatile
    internal var testBrowseClientOverride: OkHttpClient? = null

    private val newPipeDownloader: OkHttpNewPipeDownloader by lazy {
        OkHttpNewPipeDownloader(okHttpClient)
    }

    internal fun createNewPipeDownloaderForTest(client: OkHttpClient): Downloader =
        OkHttpNewPipeDownloader(client)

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
        if (trimmed.any { it.isISOControl() || it == '\\' || it.isWhitespace() }) return null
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
                val b1 = bytes[1].toInt() and 0xFF
                val b2 = bytes[2].toInt() and 0xFF
                val b3 = bytes[3].toInt() and 0xFF
                if ((b0 and 0xFE) == 0xFC) return true // fc00::/7 ULA
                if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // fe80::/10 link-local
                if (b0 == 0x01 && b1 == 0x00 && b2 == 0x00 && b3 == 0x00) return true // 100::/64 discard
                if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return true // 2001:0000::/32 Teredo
                if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return true // 2001:db8::/32 documentation
                // 6to4 prefix 2002::/16 embeds IPv4 in bytes[2..5]
                if (b0 == 0x20 && b1 == 0x02) {
                    val v4 = byteArrayOf(bytes[2], bytes[3], bytes[4], bytes[5])
                    if (isPrivateOrLocalIpv4Bytes(v4)) return true
                }
                // NAT64 well-known (64:ff9b::/96) and local-use (64:ff9b:1::/48)
                if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) {
                    val b4 = bytes[4].toInt() and 0xFF
                    val b5 = bytes[5].toInt() and 0xFF
                    if (b4 == 0x00 && b5 == 0x01) return true // 64:ff9b:1::/48 local-use NAT64
                    var nat64ZeroMid = true
                    for (i in 4 until 12) {
                        if (bytes[i].toInt() != 0) {
                            nat64ZeroMid = false
                            break
                        }
                    }
                    if (nat64ZeroMid) {
                        val v4 = byteArrayOf(bytes[12], bytes[13], bytes[14], bytes[15])
                        if (isPrivateOrLocalIpv4Bytes(v4)) return true
                    }
                }
                // IPv4-mapped (::ffff:a.b.c.d) & IPv4-compatible (::a.b.c.d) IPv6
                var firstTenZero = true
                for (i in 0 until 10) {
                    if (bytes[i].toInt() != 0) {
                        firstTenZero = false
                        break
                    }
                }
                if (firstTenZero) {
                    val b10 = bytes[10].toInt() and 0xFF
                    val b11 = bytes[11].toInt() and 0xFF
                    if ((b10 == 0xFF && b11 == 0xFF) || (b10 == 0x00 && b11 == 0x00)) {
                        val v4 = byteArrayOf(bytes[12], bytes[13], bytes[14], bytes[15])
                        if (isPrivateOrLocalIpv4Bytes(v4)) return true
                    }
                }
            }
        }
        return false
    }

    private fun isPrivateOrLocalIpv4Bytes(b: ByteArray): Boolean {
        if (b.size < 4) return true
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        val b2 = b[2].toInt() and 0xFF
        if (b0 == 0 || b0 == 10 || b0 == 127) return true
        if (b0 == 172 && b1 in 16..31) return true
        if (b0 == 192 && b1 == 168) return true
        if (b0 == 169 && b1 == 254) return true
        if (b0 == 100 && b1 in 64..127) return true // CGNAT 100.64.0.0/10
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return true // RFC 2544 benchmarking 198.18.0.0/15
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) return true // 192.0.0.0/24 & TEST-NET-1
        if (b0 == 198 && b1 == 51 && b2 == 100) return true // TEST-NET-2
        if (b0 == 203 && b1 == 0 && b2 == 113) return true // TEST-NET-3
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
        if (cleaned.isEmpty()) return true

        // IPv6 literal (e.g. ::1, ::ffff:127.0.0.1, fc00::1)
        if (cleaned.contains(':')) {
            val addr = runCatching { InetAddress.getByName(cleaned) }.getOrNull() ?: return true
            return isPrivateOrLocalInetAddress(addr)
        }

        // Single-label hosts have no public TLD (catches integer/hex/octal IPs such as
        // 0x7f000001, 2130706433, 017700000001, as well as bare internal hostnames).
        if (!cleaned.contains('.')) {
            return true
        }

        val labels = cleaned.split('.')
        if (labels.any { it.isEmpty() }) return true

        // Check if every dot-separated label is a hex (0x...), octal (0...), or decimal integer token.
        val allNumericIpTokens = labels.all { isNumericIpToken(it) }
        if (allNumericIpTokens) {
            // Reject shorthand (< 4 parts like 127.1), hex (0x7f.0.0.1), or octal/leading-zero
            // literals (0177.0.0.1, 127.000.000.001) unconditionally so POSIX vs JVM parsers
            // can never disagree on loopback/private addresses.
            if (labels.size != 4) return true
            for (label in labels) {
                if (label.startsWith("0x")) return true
                if (label.length > 1 && label.startsWith('0')) return true
                val octet = label.toIntOrNull() ?: return true
                if (octet !in 0..255) return true
            }
            val addr = runCatching { InetAddress.getByName(cleaned) }.getOrNull() ?: return true
            return isPrivateOrLocalInetAddress(addr)
        }

        // Standard public FQDNs must end in an alphabetic (or punycode xn--) TLD.
        // Reject hosts starting with 0x or ending with a non-alphabetic/numeric TLD.
        val tld = labels.last()
        val hasValidPublicTld = (tld.length >= 2 && tld.all { it in 'a'..'z' }) ||
            (tld.startsWith("xn--") && tld.length > 4)
        if (!hasValidPublicTld) {
            return true
        }
        return false
    }

    private fun isNumericIpToken(label: String): Boolean {
        if (label.isEmpty()) return false
        if (label.startsWith("0x")) {
            val hex = label.substring(2)
            return hex.isNotEmpty() && hex.all { it in '0'..'9' || it in 'a'..'f' }
        }
        return label.all { it in '0'..'9' }
    }

    /**
     * Pure deterministic stream selector:
     * 1. Filters to validated HTTPS URLs only.
     * 2. Prefers `M4A` / `AAC` (universally decoded by Android `MediaExtractor` + `MediaCodec` on API 26–37)
     *    and chooses the highest bitrate within that tier.
     * 3. Falls back to `WEBM` / `OPUS` (highest bitrate), then any remaining audio stream.
     */
    fun selectBestAudioStream(candidates: List<AudioStreamCandidate>): AudioStreamCandidate? =
        selectRankedAudioStreams(candidates, maxCount = 1).firstOrNull()

    /**
     * Ranks validated HTTPS audio stream candidates for resilient download fallback:
     * 1. Excludes invalid/unsafe URLs and `.m3u8` HLS playlists (non-seekable for MediaExtractor).
     * 2. Deduplicates by URL.
     * 3. Picks the highest-bitrate `M4A`/`AAC` first, then highest-bitrate `WEBM`/`OPUS` second
     *    (so an HTTP 403 on one container immediately falls back to the alternate container),
     *    followed by remaining candidates sorted by format priority and bitrate.
     */
    fun selectRankedAudioStreams(
        candidates: List<AudioStreamCandidate>,
        maxCount: Int = 4
    ): List<AudioStreamCandidate> {
        if (maxCount <= 0) return emptyList()
        val seenUrls = HashSet<String>(candidates.size)
        val valid = candidates.mapNotNull { candidate ->
            val safeUrl = validateSafeHttpsUrl(candidate.url) ?: return@mapNotNull null
            if (isHlsPlaylistUrl(safeUrl)) return@mapNotNull null
            if (!seenUrls.add(safeUrl)) return@mapNotNull null
            candidate.copy(url = safeUrl, bitrateKbps = candidate.bitrateKbps.coerceAtLeast(0))
        }
        if (valid.isEmpty()) return emptyList()

        val sorted = valid.sortedWith(
            compareByDescending<AudioStreamCandidate> { formatPriorityScore(it.formatKey) }
                .thenByDescending { it.bitrateKbps }
        )
        if (maxCount == 1 || sorted.size <= 1) return sorted.take(maxCount)

        val result = ArrayList<AudioStreamCandidate>(maxCount)
        val bestM4a = sorted.firstOrNull { formatPriorityScore(it.formatKey) == 3 }
        val bestWebm = sorted.firstOrNull { formatPriorityScore(it.formatKey) == 2 }
        if (bestM4a != null) result.add(bestM4a)
        if (bestWebm != null && result.size < maxCount) result.add(bestWebm)
        for (item in sorted) {
            if (result.size >= maxCount) break
            if (result.none { it.url == item.url }) {
                result.add(item)
            }
        }
        return result
    }

    private fun isHlsPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return lower.contains(".m3u8") || lower.contains("/api/manifest/hls")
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
     * Verifies that an audio download HTTP response is `200` or `206` and carries an audio/media
     * binary `Content-Type` (strictly rejecting `text/plain`, `text/html`, JSON, or HLS playlists).
     */
    fun isValidAudioDownloadResponse(httpCode: Int, contentType: String?): Boolean {
        if (httpCode != 200 && httpCode != 206) return false
        val normalized = contentType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.US)
            .orEmpty()
        if (normalized.isEmpty() || normalized.startsWith("text/")) return false
        if (normalized.contains("mpegurl") || normalized.contains("json") || normalized.contains("xml")) {
            return false
        }
        return normalized.startsWith("audio/") ||
            normalized == "application/octet-stream" ||
            normalized == "video/mp4" ||
            normalized == "video/webm"
    }

    /**
     * Extracts a query parameter value from a URL (e.g. `c=VISIONOS`, `clen=2345678`).
     */
    internal fun extractQueryParam(url: String, paramName: String): String? {
        val parsed = url.toHttpUrlOrNull()
        if (parsed != null) {
            return parsed.queryParameter(paramName)?.trim()?.takeIf { it.isNotEmpty() }
        }
        val query = runCatching { URI(url).rawQuery }.getOrNull().orEmpty()
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == paramName) {
                return pair.substring(eq + 1).trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    /**
     * Resolves the exact `User-Agent` matching the `c=` InnerTube client embedded in a
     * `googlevideo.com` URL so a subsequent metadata request (e.g. WEB client) can never cause
     * an HTTP 403 `User-Agent` mismatch when downloading a `VISIONOS` / `IOS` / `ANDROID_VR` stream.
     */
    internal fun resolveClientMatchedUserAgent(streamUrl: String, preferredUserAgent: String?): String {
        val clientParam = extractQueryParam(streamUrl, "c")?.uppercase(Locale.US)
        val preferred = preferredUserAgent?.trim().orEmpty()
        return when {
            clientParam == "VISIONOS" || YoutubeParsingHelper.isVisionOsStreamingUrl(streamUrl) ->
                YoutubeParsingHelper.getVisionOsUserAgent(DEFAULT_LOCALIZATION)
            clientParam == "ANDROID_VR" ->
                if (preferred.contains("youtube.vr", ignoreCase = true)) preferred else ANDROID_VR_USER_AGENT
            clientParam == "IOS" ->
                if (preferred.contains("ios.youtube", ignoreCase = true)) preferred else IOS_USER_AGENT
            clientParam == "ANDROID" || clientParam == "ANDROID_MUSIC" ->
                if (preferred.contains("android", ignoreCase = true)) preferred else ANDROID_USER_AGENT
            isWebClientStreamUrl(streamUrl, clientParam) ->
                USER_AGENT
            preferred.isNotBlank() ->
                preferred
            else ->
                USER_AGENT
        }
    }

    internal fun isWebClientStreamUrl(streamUrl: String, clientParam: String? = extractQueryParam(streamUrl, "c")?.uppercase(Locale.US)): Boolean {
        if (YoutubeParsingHelper.isWebStreamingUrl(streamUrl)) return true
        return clientParam == "WEB" ||
            clientParam == "WEB_EMBEDDED_PLAYER" ||
            clientParam == "MWEB" ||
            clientParam == "TVHTML5" ||
            clientParam == "TVHTML5_SIMPLY_EMBEDDED_PLAYER"
    }

    internal fun isVideoPlaybackUrl(streamUrl: String): Boolean {
        val path = streamUrl.toHttpUrlOrNull()?.encodedPath
            ?: runCatching { URI(streamUrl).rawPath }.getOrNull().orEmpty()
        return path.startsWith("/videoplayback")
    }

    internal fun buildVideoPlaybackRequestUrl(
        baseUrl: String,
        requestNumber: Int,
        rangeStart: Long?,
        rangeEnd: Long?
    ): String {
        val sb = StringBuilder(baseUrl)
        val hasQuery = baseUrl.contains('?')
        var sep = if (hasQuery) '&' else '?'
        if (!baseUrl.contains("&rn=") && !baseUrl.contains("?rn=")) {
            sb.append(sep).append("rn=").append(requestNumber.coerceAtLeast(0))
            sep = '&'
        }
        if (rangeStart != null && rangeEnd != null && rangeEnd >= rangeStart &&
            !baseUrl.contains("&range=") && !baseUrl.contains("?range=")
        ) {
            sb.append(sep).append("range=").append(rangeStart).append('-').append(rangeEnd)
        }
        return sb.toString()
    }

    private fun userAgentVariantsForStream(streamUrl: String, preferredUserAgent: String): List<String> {
        val primary = resolveClientMatchedUserAgent(streamUrl, preferredUserAgent)
        val variants = ArrayList<String>(3)
        variants.add(primary)
        val clientParam = extractQueryParam(streamUrl, "c")?.uppercase(Locale.US)
        if (clientParam == "VISIONOS" || YoutubeParsingHelper.isVisionOsStreamingUrl(streamUrl)) {
            val defaultLocUa = YoutubeParsingHelper.getVisionOsUserAgent(null)
            if (defaultLocUa.isNotBlank() && defaultLocUa !in variants) {
                variants.add(defaultLocUa)
            }
        }
        val trimmedPref = preferredUserAgent.trim()
        if (trimmedPref.isNotBlank() && trimmedPref !in variants && !isWebClientStreamUrl(streamUrl, clientParam)) {
            variants.add(trimmedPref)
        }
        return variants
    }

    /**
     * Searches YouTube for audio tracks asynchronously on [Dispatchers.IO] via `NewPipeExtractor`,
     * automatically falling back to direct InnerTube `ANDROID` and `WEB` JSON search endpoints
     * if YouTube serves an HTML consent/redirect page or empty stream list.
     */
    suspend fun searchSongs(query: String): Result<List<YouTubeAudioTrack>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim().take(120)
        if (trimmed.isEmpty()) return@withContext Result.success(emptyList())

        val primaryResult = runCatching {
            testPrimarySearchErrorOverride?.let { throw it }
            searchViaNewPipe(trimmed)
        }
        val primaryErr = primaryResult.exceptionOrNull()
        if (primaryErr is CancellationException) throw primaryErr
        val primaryTracks = primaryResult.getOrNull().orEmpty()
        if (primaryTracks.isNotEmpty()) {
            return@withContext Result.success(primaryTracks)
        }

        // Fallback 1: Direct InnerTube ANDROID JSON search
        currentCoroutineContext().ensureActive()
        val androidResult = runCatching {
            searchViaInnerTube(query = trimmed, useAndroidClient = true)
        }
        val androidErr = androidResult.exceptionOrNull()
        if (androidErr is CancellationException) throw androidErr
        val androidTracks = androidResult.getOrNull().orEmpty()
        if (androidTracks.isNotEmpty()) {
            return@withContext Result.success(androidTracks)
        }

        // Fallback 2: Direct InnerTube WEB JSON search with SOCS=CAI consent cookie
        currentCoroutineContext().ensureActive()
        val webResult = runCatching {
            searchViaInnerTube(query = trimmed, useAndroidClient = false)
        }
        val webErr = webResult.exceptionOrNull()
        if (webErr is CancellationException) throw webErr
        val webTracks = webResult.getOrNull().orEmpty()
        if (webTracks.isNotEmpty()) {
            return@withContext Result.success(webTracks)
        }

        if (primaryResult.isSuccess || androidResult.isSuccess || webResult.isSuccess) {
            return@withContext Result.success(emptyList())
        }
        Result.failure(
            webErr ?: androidErr ?: primaryErr ?: IOException("YouTube search failed")
        )
    }

    /**
     * Fetches Instagram Notes-style discovery tracks for [YouTubeSearchTab.FOR_YOU] or
     * [YouTubeSearchTab.TRENDING] via the hardened InnerTube JSON search client (with in-memory
     * session caching cleared on mixer exit via [evictThumbnailCache]).
     */
    suspend fun fetchRecommendations(tab: YouTubeSearchTab): Result<List<YouTubeAudioTrack>> =
        withContext(Dispatchers.IO) {
            testRecommendationOverride?.let { return@withContext it(tab) }
            if (tab != YouTubeSearchTab.FOR_YOU && tab != YouTubeSearchTab.TRENDING) {
                return@withContext Result.success(emptyList())
            }
            recommendationCache[tab]?.takeIf { it.isNotEmpty() }?.let { cached ->
                return@withContext Result.success(cached)
            }

            val query = when (tab) {
                YouTubeSearchTab.FOR_YOU -> "top hit music songs official audio"
                YouTubeSearchTab.TRENDING -> "trending music songs official audio"
                YouTubeSearchTab.SAVED, YouTubeSearchTab.RECENT ->
                    return@withContext Result.success(emptyList())
            }

            // Use hardened InnerTube JSON endpoint first for fast, zero-HTML discovery
            val androidRes = runCatching { searchViaInnerTube(query = query, useAndroidClient = true) }
            if (androidRes.exceptionOrNull() is CancellationException) throw androidRes.exceptionOrNull()!!
            val androidTracks = prioritizeRecommendations(androidRes.getOrNull().orEmpty())
            if (androidTracks.isNotEmpty()) {
                recommendationCache[tab] = androidTracks
                return@withContext Result.success(androidTracks)
            }

            currentCoroutineContext().ensureActive()
            val webRes = runCatching { searchViaInnerTube(query = query, useAndroidClient = false) }
            if (webRes.exceptionOrNull() is CancellationException) throw webRes.exceptionOrNull()!!
            val webTracks = prioritizeRecommendations(webRes.getOrNull().orEmpty())
            if (webTracks.isNotEmpty()) {
                recommendationCache[tab] = webTracks
                return@withContext Result.success(webTracks)
            }

            currentCoroutineContext().ensureActive()
            val fallbackRes = searchSongs(query).map { prioritizeRecommendations(it) }
            fallbackRes.onSuccess { tracks ->
                if (tracks.isNotEmpty()) {
                    recommendationCache[tab] = tracks
                }
            }
            fallbackRes
        }

    /**
     * Prioritizes individual songs (`90s..540s`) for `For You` and `Trending` discovery tabs
     * while ensuring any returned playlists or long (`>= 900s`) jukeboxes carry `isPlaylist = true`.
     */
    internal fun prioritizeRecommendations(tracks: List<YouTubeAudioTrack>): List<YouTubeAudioTrack> {
        if (tracks.isEmpty()) return emptyList()
        val normalized = tracks.map { track ->
            val shouldFlagPlaylist = track.isPlaylist ||
                !track.playlistId.isNullOrBlank() ||
                track.durationSec >= JUKEBOX_MIN_DURATION_SEC
            if (shouldFlagPlaylist != track.isPlaylist) {
                track.copy(isPlaylist = shouldFlagPlaylist)
            } else {
                track
            }
        }
        val idealSongs = ArrayList<YouTubeAudioTrack>(normalized.size)
        val otherSongs = ArrayList<YouTubeAudioTrack>(normalized.size)
        val playlistsAndJukeboxes = ArrayList<YouTubeAudioTrack>(normalized.size)
        for (track in normalized) {
            when {
                track.isPlaylist -> playlistsAndJukeboxes.add(track)
                track.durationSec in 90..540 -> idealSongs.add(track)
                else -> otherSongs.add(track)
            }
        }
        val out = ArrayList<YouTubeAudioTrack>(normalized.size)
        out.addAll(idealSongs)
        out.addAll(otherSongs)
        out.addAll(playlistsAndJukeboxes)
        return out
    }

    /**
     * Fetches the individual songs inside a YouTube playlist or long jukebox/compilation video
     * on [Dispatchers.IO] using the SSRF-hardened [okHttpClient] stack:
     * - **Case A (`item.playlistId != null`):** `NewPipeExtractor.getPlaylistExtractor(...)` with
     *   direct InnerTube `/youtubei/v1/browse` (`browseId = "VL${item.playlistId}"`) JSON fallback
     *   (up to [MAX_PLAYLIST_TRACKS] individual songs).
     * - **Case B (`item.durationSec >= 900` / jukebox):** Extracts YouTube chapters from
     *   `StreamInfo.streamSegments`, falling back to regex `MM:SS` / `H:MM:SS` timestamp parsing
     *   in the video description, and finally a quick individual-song search if no chapters exist.
     */
    suspend fun fetchPlaylistTracks(item: YouTubeAudioTrack): List<YouTubeAudioTrack> =
        withContext(Dispatchers.IO) {
            testPlaylistTracksOverride?.let { return@withContext it(item) }

            val playlistId = item.playlistId?.trim()?.takeIf { PLAYLIST_ID_REGEX.matches(it) }
                ?: extractPlaylistId(item.videoUrl)

            // Case A: Real YouTube Playlist
            if (playlistId != null) {
                val newPipeRes = runCatching { fetchPlaylistTracksViaNewPipe(item.videoUrl, playlistId) }
                if (newPipeRes.exceptionOrNull() is CancellationException) throw newPipeRes.exceptionOrNull()!!
                val newPipeTracks = finalizePlaylistChildTracks(item, newPipeRes.getOrNull().orEmpty())
                if (newPipeTracks.isNotEmpty()) {
                    return@withContext newPipeTracks
                }

                currentCoroutineContext().ensureActive()
                val browseRes = runCatching { fetchPlaylistTracksViaInnerTubeBrowse(playlistId) }
                if (browseRes.exceptionOrNull() is CancellationException) throw browseRes.exceptionOrNull()!!
                return@withContext finalizePlaylistChildTracks(item, browseRes.getOrNull().orEmpty())
            }

            // Case B: Long Jukebox / Compilation Video
            val safeVideoUrl = validateSafeHttpsUrl(item.videoUrl) ?: return@withContext emptyList()
            var extractedDescription = ""

            val streamInfoRes = runCatching {
                ensureInitialized()
                val info = StreamInfo.getInfo(ServiceList.YouTube, safeVideoUrl)
                extractedDescription = info.description?.content.orEmpty()
                val segments = info.streamSegments.orEmpty()
                buildChapterTracksFromSegments(segments, item)
            }
            if (streamInfoRes.exceptionOrNull() is CancellationException) throw streamInfoRes.exceptionOrNull()!!
            val segmentTracks = finalizePlaylistChildTracks(item, streamInfoRes.getOrNull().orEmpty())
            if (segmentTracks.isNotEmpty()) {
                return@withContext segmentTracks
            }

            // Fallback B1: Parse MM:SS / H:MM:SS timestamps from video description (or InnerTube shortDescription)
            if (extractedDescription.isBlank()) {
                currentCoroutineContext().ensureActive()
                val videoId = extractVideoId(safeVideoUrl)
                if (videoId != null) {
                    extractedDescription = fetchVideoShortDescriptionViaInnerTube(videoId).orEmpty()
                }
            }
            if (extractedDescription.isNotBlank()) {
                val parsedChapters = finalizePlaylistChildTracks(
                    item,
                    parseTimestampChaptersFromDescription(extractedDescription, item)
                )
                if (parsedChapters.isNotEmpty()) {
                    return@withContext parsedChapters
                }
            }

            // Fallback B2: Parse song titles from title/description and run a quick search for individual songs
            currentCoroutineContext().ensureActive()
            val queries = extractCandidateSongQueriesFromJukebox(
                title = item.title,
                description = extractedDescription,
                artist = item.artist
            )
            val discovered = ArrayList<YouTubeAudioTrack>(12)
            val seenIds = HashSet<String>(16)
            seenIds.add(item.id)
            extractVideoId(safeVideoUrl)?.let { seenIds.add(it) }
            for (query in queries) {
                currentCoroutineContext().ensureActive()
                if (discovered.size >= 12) break
                val searchRes = searchSongs(query).getOrNull().orEmpty()
                for (candidate in searchRes) {
                    if (candidate.isPlaylist || candidate.durationSec >= JUKEBOX_MIN_DURATION_SEC) continue
                    if (candidate.durationSec < 45) continue
                    if (item.durationSec > 0 && candidate.durationSec == item.durationSec) continue
                    if (seenIds.add(candidate.id)) {
                        discovered.add(candidate.copy(isPlaylist = false))
                        if (discovered.size >= 12) break
                    }
                }
            }
            finalizePlaylistChildTracks(item, discovered)
        }

    private fun fetchPlaylistTracksViaNewPipe(rawUrl: String, playlistId: String): List<YouTubeAudioTrack> {
        ensureInitialized()
        val safeUrl = validateSafeHttpsUrl(rawUrl)
            ?: validateSafeHttpsUrl("$YOUTUBE_ORIGIN/playlist?list=$playlistId")
            ?: return emptyList()
        val extractor = ServiceList.YouTube.getPlaylistExtractor(safeUrl)
        extractor.fetchPage()

        val items = extractor.initialPage.items.orEmpty()
        val out = ArrayList<YouTubeAudioTrack>(MAX_PLAYLIST_TRACKS)
        val seenIds = HashSet<String>(MAX_PLAYLIST_TRACKS)
        for (entry in items) {
            if (out.size >= MAX_PLAYLIST_TRACKS) break
            if (entry !is StreamInfoItem) continue
            val videoUrl = validateSafeHttpsUrl(entry.url) ?: continue
            val durationSec = entry.duration.coerceAtLeast(0L).coerceAtMost(86_400L).toInt()
            if (durationSec <= 0) continue
            val title = entry.name?.trim().orEmpty().take(96)
            if (title.isEmpty()) continue
            val artist = entry.uploaderName?.trim().orEmpty().take(72).ifBlank { "YouTube" }
            val extractedVideoId = extractVideoId(videoUrl)
            val thumb = entry.thumbnails
                .asReversed()
                .firstNotNullOfOrNull { validateSafeHttpsUrl(it.url) }
                ?: buildDefaultYouTubeThumbnailUrl(extractedVideoId)
            val id = extractedVideoId ?: "pl_item_${out.size}_${videoUrl.hashCode()}"
            if (seenIds.add(id)) {
                out.add(
                    YouTubeAudioTrack(
                        id = id,
                        title = title,
                        artist = artist,
                        durationSec = durationSec,
                        thumbnailUrl = thumb,
                        videoUrl = videoUrl,
                        isPlaylist = false
                    )
                )
            }
        }
        return out
    }

    private fun fetchPlaylistTracksViaInnerTubeBrowse(playlistId: String): List<YouTubeAudioTrack> {
        val browseUrl = validateSafeHttpsUrl(INNERTUBE_BROWSE_URL)
            ?: throw IOException("Blocked unsafe InnerTube browse URL")
        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        val clientObj = JSONObject().apply {
            put("clientName", "WEB")
            put("clientVersion", WEB_SEARCH_CLIENT_VERSION)
            put("hl", DEFAULT_LOCALIZATION.languageCode)
            put("gl", DEFAULT_CONTENT_COUNTRY.countryCode)
            put("utcOffsetMinutes", 0)
        }
        val payload = JSONObject().apply {
            put("browseId", browseId)
            put("context", JSONObject().apply { put("client", clientObj) })
        }
        val req = okhttp3.Request.Builder()
            .url(browseUrl)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Accept", "application/json")
            .header("Accept-Language", ACCEPT_LANGUAGE_EN_US)
            .header("Origin", YOUTUBE_ORIGIN)
            .header("Referer", "$YOUTUBE_ORIGIN/playlist?list=$playlistId")
            .header("Cookie", "SOCS=CAI")
            .header("User-Agent", USER_AGENT)
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", WEB_SEARCH_CLIENT_VERSION)
            .build()

        val activeClient = testBrowseClientOverride ?: okHttpClient
        activeClient.newCall(req).execute().use { resp ->
            val respContentType = resp.header("Content-Type")?.lowercase(Locale.US).orEmpty()
            val bodyString = readBoundedResponseBody(resp) ?: ""
            if (respContentType.contains("text/html") || bodyString.trimStart().startsWith("<")) {
                clearCookieJars(activeClient)
                throw IOException("InnerTube browse returned HTML instead of JSON")
            }
            if (!resp.isSuccessful) {
                throw IOException("InnerTube browse failed (HTTP ${resp.code})")
            }
            return parseInnerTubeBrowsePlaylistTracks(bodyString)
        }
    }

    internal fun parseInnerTubeBrowsePlaylistTracks(rawJson: String): List<YouTubeAudioTrack> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val tracks = ArrayList<YouTubeAudioTrack>(MAX_PLAYLIST_TRACKS)
        val seenIds = HashSet<String>(MAX_PLAYLIST_TRACKS)
        collectInnerTubePlaylistVideoTracks(root, depth = 0, seenIds = seenIds, out = tracks)
        return tracks
    }

    private fun collectInnerTubePlaylistVideoTracks(
        node: Any?,
        depth: Int,
        seenIds: MutableSet<String>,
        out: MutableList<YouTubeAudioTrack>
    ) {
        if (node == null || depth > 28 || out.size >= MAX_PLAYLIST_TRACKS) return
        when (node) {
            is JSONObject -> {
                val renderer = node.optJSONObject("playlistVideoRenderer")
                    ?: node.optJSONObject("playlistPanelVideoRenderer")
                    ?: node.optJSONObject("videoRenderer")
                if (renderer != null) {
                    parseRendererToTrack(renderer)?.let { track ->
                        val child = track.copy(isPlaylist = false, playlistId = null)
                        if (seenIds.add(child.id) && out.size < MAX_PLAYLIST_TRACKS) {
                            out.add(child)
                        }
                    }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    if (out.size >= MAX_PLAYLIST_TRACKS) return
                    val k = keys.next()
                    if (k == "playlistVideoRenderer" || k == "playlistPanelVideoRenderer" || k == "videoRenderer") {
                        continue
                    }
                    collectInnerTubePlaylistVideoTracks(node.opt(k), depth + 1, seenIds, out)
                }
            }
            is org.json.JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= MAX_PLAYLIST_TRACKS) return
                    collectInnerTubePlaylistVideoTracks(node.opt(i), depth + 1, seenIds, out)
                }
            }
        }
    }

    private fun buildChapterTracksFromSegments(
        segments: List<StreamSegment>,
        parent: YouTubeAudioTrack
    ): List<YouTubeAudioTrack> {
        if (segments.size < 2) return emptyList()
        val sorted = segments
            .filter { it.title.isNotBlank() && it.startTimeSeconds >= 0 }
            .sortedBy { it.startTimeSeconds }
            .take(MAX_PLAYLIST_TRACKS)
        if (sorted.size < 2) return emptyList()

        val parentVideoId = extractVideoId(parent.videoUrl) ?: parent.id
        val parentFallbackThumb = validateSafeHttpsUrl(parent.thumbnailUrl)
            ?: buildDefaultYouTubeThumbnailUrl(parentVideoId)
        val out = ArrayList<YouTubeAudioTrack>(sorted.size)
        for (i in sorted.indices) {
            val seg = sorted[i]
            val startSec = seg.startTimeSeconds.coerceAtLeast(0)
            val nextStart = sorted.getOrNull(i + 1)?.startTimeSeconds
            val endSec = when {
                nextStart != null && nextStart > startSec -> nextStart
                parent.durationSec > startSec -> parent.durationSec
                else -> null
            }
            val durSec = ((endSec ?: (startSec + 180)) - startSec).coerceAtLeast(1)
            val segThumb = validateSafeHttpsUrl(seg.previewUrl) ?: parentFallbackThumb
            val cleanTitle = cleanChapterTitle(seg.title).ifBlank { seg.title.trim().take(96) }
            out.add(
                YouTubeAudioTrack(
                    id = "${parent.id}_ch_${i}_$startSec",
                    title = cleanTitle.take(96),
                    artist = parent.artist,
                    durationSec = durSec,
                    thumbnailUrl = segThumb,
                    videoUrl = parent.videoUrl,
                    isPlaylist = false,
                    playlistId = null,
                    trackCountHint = null,
                    startTimeSec = startSec,
                    endTimeSec = endSec
                )
            )
        }
        return out
    }

    /**
     * Parses `MM:SS` and `H:MM:SS` tracklist timestamps from a jukebox/compilation video
     * description into chapter-backed [YouTubeAudioTrack] items with exact [YouTubeAudioTrack.startTimeSec]
     * and [YouTubeAudioTrack.endTimeSec].
     */
    internal fun parseTimestampChaptersFromDescription(
        description: String,
        parent: YouTubeAudioTrack
    ): List<YouTubeAudioTrack> {
        if (description.isBlank()) return emptyList()
        val rawChapters = ArrayList<Pair<Int, String>>(MAX_PLAYLIST_TRACKS)
        val seenStarts = HashSet<Int>(MAX_PLAYLIST_TRACKS)

        val lines = description.lineSequence()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.length < 4) continue
            val match = TIMESTAMP_TOKEN_REGEX.find(line) ?: continue
            val tsToken = match.groupValues.getOrNull(1).orEmpty()
            val startSec = parseDurationSeconds(tsToken)
            if (startSec == 0 && !tsToken.startsWith("0")) continue
            if (parent.durationSec > 0 && startSec >= parent.durationSec) continue

            val before = line.substring(0, match.range.first).trim()
            val after = line.substring(match.range.last + 1).trim()
            val candidateTitle = when {
                after.isNotBlank() && cleanChapterTitle(after).isNotBlank() -> cleanChapterTitle(after)
                before.isNotBlank() && cleanChapterTitle(before).isNotBlank() -> cleanChapterTitle(before)
                else -> ""
            }
            if (candidateTitle.length < 2) continue
            if (seenStarts.add(startSec)) {
                rawChapters.add(startSec to candidateTitle.take(96))
            }
            if (rawChapters.size >= MAX_PLAYLIST_TRACKS) break
        }

        if (rawChapters.size < 2) return emptyList()
        rawChapters.sortBy { it.first }

        val parentVideoId = extractVideoId(parent.videoUrl) ?: parent.id
        val parentFallbackThumb = validateSafeHttpsUrl(parent.thumbnailUrl)
            ?: buildDefaultYouTubeThumbnailUrl(parentVideoId)
        val out = ArrayList<YouTubeAudioTrack>(rawChapters.size)
        for (i in rawChapters.indices) {
            val (startSec, title) = rawChapters[i]
            val nextStart = rawChapters.getOrNull(i + 1)?.first
            val endSec = when {
                nextStart != null && nextStart > startSec -> nextStart
                parent.durationSec > startSec -> parent.durationSec
                else -> null
            }
            val durSec = ((endSec ?: (startSec + 180)) - startSec).coerceAtLeast(1)
            out.add(
                YouTubeAudioTrack(
                    id = "${parent.id}_ts_${i}_$startSec",
                    title = title,
                    artist = parent.artist,
                    durationSec = durSec,
                    thumbnailUrl = parentFallbackThumb,
                    videoUrl = parent.videoUrl,
                    isPlaylist = false,
                    playlistId = null,
                    trackCountHint = null,
                    startTimeSec = startSec,
                    endTimeSec = endSec
                )
            )
        }
        return out
    }

    /**
     * Filters out duplicate self-entries (e.g. a jukebox's own full-length video reappearing
     * inside its own dropdown) and guarantees a valid HTTPS thumbnail URL on every child track.
     */
    internal fun finalizePlaylistChildTracks(
        parent: YouTubeAudioTrack,
        rawTracks: List<YouTubeAudioTrack>
    ): List<YouTubeAudioTrack> {
        if (rawTracks.isEmpty()) return emptyList()
        val parentVideoId = extractVideoId(parent.videoUrl) ?: parent.id
        val parentFallbackThumb = validateSafeHttpsUrl(parent.thumbnailUrl)
            ?: buildDefaultYouTubeThumbnailUrl(parentVideoId)
        val isJukeboxParent = parent.playlistId == null

        val out = ArrayList<YouTubeAudioTrack>(rawTracks.size)
        for (child in rawTracks) {
            val isChapter = child.startTimeSec > 0 || child.endTimeSec != null
            if (isJukeboxParent) {
                val isDuplicateFullLength = parent.durationSec > 0 && child.durationSec == parent.durationSec
                if (!isChapter) {
                    val childVideoId = extractVideoId(child.videoUrl)
                    if (child.id == parent.id ||
                        (childVideoId != null && childVideoId == parentVideoId) ||
                        isDuplicateFullLength
                    ) {
                        continue
                    }
                } else if (child.startTimeSec == 0 && isDuplicateFullLength) {
                    continue
                }
            }
            val childVideoId = extractVideoId(child.videoUrl) ?: child.id
            val resolvedThumb = validateSafeHttpsUrl(child.thumbnailUrl)
                ?: if (isChapter && child.videoUrl == parent.videoUrl) {
                    parentFallbackThumb
                } else {
                    buildDefaultYouTubeThumbnailUrl(childVideoId) ?: parentFallbackThumb
                }
            out.add(
                if (resolvedThumb != child.thumbnailUrl || child.isPlaylist) {
                    child.copy(thumbnailUrl = resolvedThumb, isPlaylist = false)
                } else {
                    child
                }
            )
        }
        return out
    }

    internal fun buildDefaultYouTubeThumbnailUrl(videoId: String?): String? {
        val trimmed = videoId?.trim().orEmpty()
        if (!CANONICAL_YT_VIDEO_ID_REGEX.matches(trimmed)) return null
        return validateSafeHttpsUrl("https://i.ytimg.com/vi/$trimmed/hqdefault.jpg")
    }

    private fun cleanChapterTitle(raw: String): String {
        var cleaned = raw.trim()
        var prev: String
        var guard = 0
        do {
            prev = cleaned
            cleaned = cleaned
                .replace(LEADING_TRACK_INDEX_REGEX, "")
                .replace(TRAILING_DELIM_REGEX, "")
                .trim()
            guard++
        } while (cleaned != prev && guard < 4)
        return cleaned
    }

    private fun fetchVideoShortDescriptionViaInnerTube(videoId: String): String? {
        return runCatching {
            val client = FALLBACK_CLIENTS.firstOrNull() ?: return@runCatching null
            val payload = JSONObject().apply {
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                put("context", buildInnerTubeContextJson(client, visitorData = null))
            }
            val req = okhttp3.Request.Builder()
                .url(INNERTUBE_PLAYER_URL)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", client.userAgent)
                .header("Content-Type", "application/json")
                .header("Origin", YOUTUBE_ORIGIN)
                .header("X-YouTube-Client-Name", client.clientHeaderId)
                .header("X-YouTube-Client-Version", client.clientVersion)
                .build()
            (testBrowseClientOverride ?: okHttpClient).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = readBoundedResponseBody(resp) ?: return@runCatching null
                JSONObject(body)
                    .optJSONObject("videoDetails")
                    ?.optString("shortDescription")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    internal fun extractCandidateSongQueriesFromJukebox(
        title: String,
        description: String,
        artist: String
    ): List<String> {
        val queries = ArrayList<String>(4)
        val seen = HashSet<String>(6)

        // 1. Check numbered track lines without timestamps in the description
        if (description.isNotBlank()) {
            val numberedLineRegex = Regex("^\\s*\\d{1,2}[.)]\\s+(.{4,72})$")
            for (rawLine in description.lineSequence()) {
                val m = numberedLineRegex.find(rawLine.trim()) ?: continue
                val songName = cleanChapterTitle(m.groupValues[1])
                if (songName.length >= 4 && !songName.contains("http", ignoreCase = true)) {
                    val key = songName.lowercase(Locale.US)
                    if (seen.add(key)) {
                        queries.add("$songName official audio")
                        if (queries.size >= 3) break
                    }
                }
            }
        }

        // 2. Fallback: sanitize jukebox title into a clean song discovery query
        if (queries.isEmpty()) {
            val strippedTitle = title
                .replace(Regex("(?i)\\b(jukebox|nonstop|non-stop|full album|mashup|compilation|playlist|hits|mix|1 hour|2 hours)\\b"), " ")
                .replace(Regex("[|\\[\\]()•]+"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            val baseQuery = when {
                strippedTitle.length >= 4 -> "$strippedTitle official song"
                artist.isNotBlank() && !artist.equals("YouTube", ignoreCase = true) -> "$artist top songs official audio"
                else -> "top hit music songs official audio"
            }
            queries.add(baseQuery.take(96))
        }
        return queries
    }

    fun getCachedThumbnail(url: String?): Bitmap? {
        val safeUrl = validateSafeHttpsUrl(url) ?: return null
        return thumbnailCache.get(safeUrl)
    }

    /**
     * Loads and downsamples a song thumbnail to `<= 128x128` (`RGB_565`) on [Dispatchers.IO]
     * using the hardened [okHttpClient] and caches it in a strict `4 MB` [LruCache].
     */
    suspend fun fetchThumbnailBitmap(url: String?): Bitmap? = withContext(Dispatchers.IO) {
        val safeUrl = validateSafeHttpsUrl(url) ?: return@withContext null
        thumbnailCache.get(safeUrl)?.let { return@withContext it }

        val client = testThumbnailClientOverride ?: okHttpClient
        val req = okhttp3.Request.Builder()
            .url(safeUrl)
            .get()
            .header("User-Agent", USER_AGENT)
            .header("Accept", "image/*")
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                val contentLength = body.contentLength()
                if (contentLength > MAX_THUMBNAIL_BYTES) return@use null

                val bytes = body.byteStream().use { input ->
                    val out = ByteArrayOutputStream(16 * 1024)
                    val buf = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_THUMBNAIL_BYTES) return@use null
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                } ?: return@use null

                if (bytes.isEmpty()) return@use null
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
                val outW = boundsOpts.outWidth
                val outH = boundsOpts.outHeight
                if (outW <= 0 || outH <= 0) return@use null

                var sampleSize = 1
                while ((outW / (sampleSize * 2)) >= THUMBNAIL_TARGET_PX &&
                    (outH / (sampleSize * 2)) >= THUMBNAIL_TARGET_PX
                ) {
                    sampleSize *= 2
                }

                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)?.also { bmp ->
                    thumbnailCache.put(safeUrl, bmp)
                }
            }
        }.getOrNull()
    }

    /**
     * Evicts the entire 4 MB thumbnail [LruCache] and clears session recommendation caches
     * so exiting Song Mixer (Beta) leaves 0 bytes of YouTube UI/search caches in RAM.
     */
    fun clearMemoryCaches() {
        thumbnailCache.evictAll()
        recommendationCache.clear()
    }

    /**
     * Compatibility alias for [clearMemoryCaches].
     */
    fun evictThumbnailCache() {
        clearMemoryCaches()
    }

    internal fun putThumbnailForTest(url: String, bitmap: Bitmap) {
        val safeUrl = validateSafeHttpsUrl(url) ?: return
        thumbnailCache.put(safeUrl, bitmap)
    }

    internal fun getThumbnailCacheSizeBytes(): Int = thumbnailCache.size()

    internal fun putRecommendationCacheForTest(tab: YouTubeSearchTab, tracks: List<YouTubeAudioTrack>) {
        recommendationCache[tab] = tracks
    }

    internal fun getRecommendationCacheSizeForTest(): Int = recommendationCache.size

    private fun searchViaNewPipe(trimmedQuery: String): List<YouTubeAudioTrack> {
        ensureInitialized()
        val extractor = ServiceList.YouTube.getSearchExtractor(trimmedQuery)
        extractor.fetchPage()

        val items = extractor.initialPage.items
        val tracks = ArrayList<YouTubeAudioTrack>(MAX_SEARCH_RESULTS)
        for (item in items) {
            if (tracks.size >= MAX_SEARCH_RESULTS) break
            when (item) {
                is StreamInfoItem -> {
                    val safeVideoUrl = validateSafeHttpsUrl(item.url) ?: continue
                    val durationSec = item.duration.coerceAtLeast(0L).coerceAtMost(86_400L).toInt()
                    // Skip livestreams (negative/zero duration) because Dual-Deck PCM decoding requires bounded length
                    if (item.duration <= 0L) continue

                    val cleanTitle = item.name?.trim().orEmpty().take(96)
                    if (cleanTitle.isEmpty()) continue
                    val cleanArtist = item.uploaderName?.trim().orEmpty().take(72)
                        .ifBlank { "YouTube" }
                    val extractedVideoId = extractVideoId(safeVideoUrl)
                    val thumbUrl = item.thumbnails
                        .asReversed()
                        .firstNotNullOfOrNull { validateSafeHttpsUrl(it.url) }
                        ?: buildDefaultYouTubeThumbnailUrl(extractedVideoId)
                    val trackId = extractedVideoId ?: "yt_${tracks.size}_${safeVideoUrl.hashCode()}"

                    tracks.add(
                        YouTubeAudioTrack(
                            id = trackId,
                            title = cleanTitle,
                            artist = cleanArtist,
                            durationSec = durationSec,
                            thumbnailUrl = thumbUrl,
                            videoUrl = safeVideoUrl,
                            isPlaylist = durationSec >= JUKEBOX_MIN_DURATION_SEC
                        )
                    )
                }
                is PlaylistInfoItem -> {
                    val safePlaylistUrl = validateSafeHttpsUrl(item.url) ?: continue
                    val playlistId = extractPlaylistId(safePlaylistUrl) ?: continue
                    val cleanTitle = item.name?.trim().orEmpty().take(96)
                    if (cleanTitle.isEmpty()) continue
                    val cleanArtist = item.uploaderName?.trim().orEmpty().take(72)
                        .ifBlank { "YouTube Playlist" }
                    val thumbUrl = item.thumbnails
                        .firstOrNull { validateSafeHttpsUrl(it.url) != null }
                        ?.url
                        ?.let { validateSafeHttpsUrl(it) }
                    val countHint = item.streamCount.takeIf { it > 0L }?.coerceAtMost(999L)?.toInt()

                    tracks.add(
                        YouTubeAudioTrack(
                            id = "pl_$playlistId",
                            title = cleanTitle,
                            artist = cleanArtist,
                            durationSec = 0,
                            thumbnailUrl = thumbUrl,
                            videoUrl = safePlaylistUrl,
                            isPlaylist = true,
                            playlistId = playlistId,
                            trackCountHint = countHint
                        )
                    )
                }
            }
        }
        return tracks
    }

    private fun searchViaInnerTube(
        query: String,
        useAndroidClient: Boolean
    ): List<YouTubeAudioTrack> {
        val searchUrl = validateSafeHttpsUrl(INNERTUBE_SEARCH_URL)
            ?: throw IOException("Blocked unsafe InnerTube search URL")
        val clientObj = JSONObject().apply {
            if (useAndroidClient) {
                put("clientName", "ANDROID")
                put("clientVersion", ANDROID_SEARCH_CLIENT_VERSION)
                put("osName", "Android")
                put("osVersion", "14")
                put("androidSdkVersion", 34)
            } else {
                put("clientName", "WEB")
                put("clientVersion", WEB_SEARCH_CLIENT_VERSION)
            }
            put("hl", DEFAULT_LOCALIZATION.languageCode)
            put("gl", DEFAULT_CONTENT_COUNTRY.countryCode)
            put("utcOffsetMinutes", 0)
        }
        val payload = JSONObject().apply {
            put("query", query)
            put("context", JSONObject().apply { put("client", clientObj) })
        }

        val reqBuilder = okhttp3.Request.Builder()
            .url(searchUrl)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Accept", "application/json")
            .header("Accept-Language", ACCEPT_LANGUAGE_EN_US)
            .header("Origin", YOUTUBE_ORIGIN)
            .header("Cookie", "SOCS=CAI")
        if (useAndroidClient) {
            reqBuilder
                .header("User-Agent", ANDROID_SEARCH_USER_AGENT)
                .header("X-YouTube-Client-Name", "3")
                .header("X-YouTube-Client-Version", ANDROID_SEARCH_CLIENT_VERSION)
        } else {
            reqBuilder
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$YOUTUBE_ORIGIN/")
                .header("X-YouTube-Client-Name", "1")
                .header("X-YouTube-Client-Version", WEB_SEARCH_CLIENT_VERSION)
        }

        val activeClient = testSearchClientOverride ?: okHttpClient
        activeClient.newCall(reqBuilder.build()).execute().use { resp ->
            val respContentType = resp.header("Content-Type")?.lowercase(Locale.US).orEmpty()
            val bodyString = readBoundedResponseBody(resp) ?: ""
            val looksLikeHtml = respContentType.contains("text/html") ||
                bodyString.trimStart().startsWith("<")
            if (looksLikeHtml) {
                clearCookieJars(activeClient)
                throw IOException("InnerTube search returned HTML instead of JSON")
            }
            if (!resp.isSuccessful) {
                throw IOException("InnerTube search failed (HTTP ${resp.code})")
            }
            return parseInnerTubeSearchTracks(bodyString)
        }
    }

    internal fun parseInnerTubeSearchTracks(rawJson: String): List<YouTubeAudioTrack> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val tracks = ArrayList<YouTubeAudioTrack>(MAX_SEARCH_RESULTS)
        val seenIds = HashSet<String>(MAX_SEARCH_RESULTS)
        collectInnerTubeRendererTracks(root, depth = 0, seenIds = seenIds, out = tracks)
        return tracks
    }

    private fun collectInnerTubeRendererTracks(
        node: Any?,
        depth: Int,
        seenIds: MutableSet<String>,
        out: MutableList<YouTubeAudioTrack>
    ) {
        if (node == null || depth > 24 || out.size >= MAX_SEARCH_RESULTS) return
        when (node) {
            is JSONObject -> {
                val videoRenderer = node.optJSONObject("videoRenderer")
                    ?: node.optJSONObject("compactVideoRenderer")
                    ?: node.optJSONObject("videoWithContextRenderer")
                if (videoRenderer != null) {
                    parseRendererToTrack(videoRenderer)?.let { track ->
                        if (seenIds.add(track.id) && out.size < MAX_SEARCH_RESULTS) {
                            out.add(track)
                        }
                    }
                }
                val playlistRenderer = node.optJSONObject("playlistRenderer")
                    ?: node.optJSONObject("compactPlaylistRenderer")
                if (playlistRenderer != null) {
                    parsePlaylistRendererToTrack(playlistRenderer)?.let { track ->
                        if (seenIds.add(track.id) && out.size < MAX_SEARCH_RESULTS) {
                            out.add(track)
                        }
                    }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    if (out.size >= MAX_SEARCH_RESULTS) return
                    val k = keys.next()
                    if (k == "videoRenderer" ||
                        k == "compactVideoRenderer" ||
                        k == "videoWithContextRenderer" ||
                        k == "playlistRenderer" ||
                        k == "compactPlaylistRenderer"
                    ) {
                        continue
                    }
                    collectInnerTubeRendererTracks(node.opt(k), depth + 1, seenIds, out)
                }
            }
            is org.json.JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= MAX_SEARCH_RESULTS) return
                    collectInnerTubeRendererTracks(node.opt(i), depth + 1, seenIds, out)
                }
            }
        }
    }

    private fun parseRendererToTrack(renderer: JSONObject): YouTubeAudioTrack? {
        val videoId = renderer.optString("videoId").trim()
        if (!VIDEO_ID_REGEX.matches(videoId)) return null

        val explicitNavUrl = renderer.optJSONObject("navigationEndpoint")
            ?.optJSONObject("commandMetadata")
            ?.optJSONObject("webCommandMetadata")
            ?.optString("url")
            ?.trim()
            .orEmpty()
        val explicitVideoUrl = renderer.optString("videoUrl").trim()
        val candidateUrl = when {
            explicitVideoUrl.isNotEmpty() -> explicitVideoUrl
            explicitNavUrl.contains("://") ||
                explicitNavUrl.startsWith("http:", ignoreCase = true) ||
                explicitNavUrl.startsWith("https:", ignoreCase = true) -> explicitNavUrl
            explicitNavUrl.startsWith("/") -> "$YOUTUBE_ORIGIN$explicitNavUrl"
            else -> "$YOUTUBE_ORIGIN/watch?v=$videoId"
        }
        val safeVideoUrl = validateSafeHttpsUrl(candidateUrl) ?: return null

        if (hasLiveBadge(renderer)) return null
        val durationSec = extractRendererDurationSec(renderer)
        if (durationSec <= 0) return null

        val rawTitle = extractTextNode(renderer.optJSONObject("title"))
            .ifBlank { extractTextNode(renderer.optJSONObject("headline")) }
            .trim()
            .take(96)
        if (rawTitle.isEmpty()) return null

        val rawArtist = extractTextNode(renderer.optJSONObject("longBylineText"))
            .ifBlank { extractTextNode(renderer.optJSONObject("ownerText")) }
            .ifBlank { extractTextNode(renderer.optJSONObject("shortBylineText")) }
            .trim()
            .take(72)
            .ifBlank { "YouTube" }

        val thumbs = renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: renderer.optJSONArray("thumbnails")?.optJSONObject(0)?.optJSONArray("thumbnails")
            ?: renderer.optJSONArray("thumbnails")
        var safeThumbUrl: String? = null
        var hadExplicitRawThumb = false
        if (thumbs != null) {
            for (i in thumbs.length() - 1 downTo 0) {
                val rawThumb = thumbs.optJSONObject(i)?.optString("url")?.trim()
                if (!rawThumb.isNullOrEmpty()) {
                    hadExplicitRawThumb = true
                    val validated = validateSafeHttpsUrl(rawThumb)
                    if (validated != null) {
                        safeThumbUrl = validated
                        break
                    }
                }
            }
        }
        if (safeThumbUrl.isNullOrBlank() && !hadExplicitRawThumb) {
            safeThumbUrl = buildDefaultYouTubeThumbnailUrl(videoId)
        }

        return YouTubeAudioTrack(
            id = videoId,
            title = rawTitle,
            artist = rawArtist,
            durationSec = durationSec,
            thumbnailUrl = safeThumbUrl,
            videoUrl = safeVideoUrl,
            isPlaylist = durationSec >= JUKEBOX_MIN_DURATION_SEC
        )
    }

    private fun parsePlaylistRendererToTrack(renderer: JSONObject): YouTubeAudioTrack? {
        val playlistId = renderer.optString("playlistId").trim()
        if (!PLAYLIST_ID_REGEX.matches(playlistId)) return null

        val safePlaylistUrl = validateSafeHttpsUrl("$YOUTUBE_ORIGIN/playlist?list=$playlistId") ?: return null
        val rawTitle = extractTextNode(renderer.optJSONObject("title"))
            .trim()
            .take(96)
        if (rawTitle.isEmpty()) return null

        val rawArtist = extractTextNode(renderer.optJSONObject("longBylineText"))
            .ifBlank { extractTextNode(renderer.optJSONObject("shortBylineText")) }
            .ifBlank { extractTextNode(renderer.optJSONObject("ownerText")) }
            .trim()
            .take(72)
            .ifBlank { "YouTube Playlist" }

        val videoCountHint = renderer.optString("videoCount").trim().toIntOrNull()
            ?: extractTextNode(renderer.optJSONObject("videoCountText"))
                .let { DIGITS_REGEX.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }

        var safeThumbUrl: String? = null
        val directThumbs = renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: renderer.optJSONArray("thumbnails")?.optJSONObject(0)?.optJSONArray("thumbnails")
        if (directThumbs != null) {
            for (i in directThumbs.length() - 1 downTo 0) {
                val validated = validateSafeHttpsUrl(directThumbs.optJSONObject(i)?.optString("url"))
                if (validated != null) {
                    safeThumbUrl = validated
                    break
                }
            }
        }

        return YouTubeAudioTrack(
            id = "pl_$playlistId",
            title = rawTitle,
            artist = rawArtist,
            durationSec = 0,
            thumbnailUrl = safeThumbUrl,
            videoUrl = safePlaylistUrl,
            isPlaylist = true,
            playlistId = playlistId,
            trackCountHint = videoCountHint?.takeIf { it > 0 }
        )
    }

    private fun hasLiveBadge(renderer: JSONObject): Boolean {
        val badges = renderer.optJSONArray("badges")
        if (badges != null) {
            for (i in 0 until badges.length()) {
                val badge = badges.optJSONObject(i)?.optJSONObject("metadataBadgeRenderer") ?: continue
                val style = badge.optString("style").uppercase(Locale.US)
                val label = badge.optString("label").trim().uppercase(Locale.US)
                if (style.contains("LIVE") || label == "LIVE") return true
            }
        }
        val overlays = renderer.optJSONArray("thumbnailOverlays")
        if (overlays != null) {
            for (i in 0 until overlays.length()) {
                val status = overlays.optJSONObject(i)?.optJSONObject("thumbnailOverlayTimeStatusRenderer") ?: continue
                val style = status.optString("style").uppercase(Locale.US)
                val text = extractTextNode(status.optJSONObject("text")).trim().uppercase(Locale.US)
                if (style == "LIVE" || text == "LIVE") return true
            }
        }
        return false
    }

    private fun extractRendererDurationSec(renderer: JSONObject): Int {
        val lengthText = extractTextNode(renderer.optJSONObject("lengthText")).trim()
        val parsedText = parseDurationSeconds(lengthText)
        if (parsedText > 0) return parsedText
        val lengthSeconds = renderer.optString("lengthSeconds").trim().toIntOrNull()
            ?: renderer.optInt("lengthSeconds", 0)
        return lengthSeconds.coerceIn(0, 86_400)
    }

    private fun parseDurationSeconds(raw: String): Int {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("LIVE", ignoreCase = true)) return 0
        val parts = trimmed.split(':')
        if (parts.size !in 1..3) return 0
        var total = 0L
        for (part in parts) {
            val v = part.trim().toLongOrNull() ?: return 0
            if (v < 0L) return 0
            total = total * 60L + v
        }
        return total.coerceIn(0L, 86_400L).toInt()
    }

    private fun extractTextNode(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText").trim()
        if (simple.isNotEmpty()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            val txt = runs.optJSONObject(i)?.optString("text").orEmpty()
            sb.append(txt)
        }
        return sb.toString().trim()
    }

    private fun clearCookieJars(client: OkHttpClient?) {
        (client?.cookieJar as? InMemorySessionCookieJar)?.clear()
        sessionCookieJar.clear()
    }

    /**
     * Resolves a YouTube watch/video URL to the highest-bitrate compatible direct HTTPS audio
     * stream together with the exact `User-Agent` matched to the stream's `c=` client and its
     * container extension (`"m4a"` or `"webm"`), on [Dispatchers.IO].
     */
    suspend fun resolveAudioStream(videoUrl: String): Result<ResolvedYouTubeAudio> = withContext(Dispatchers.IO) {
        val safeVideoUrl = validateSafeHttpsUrl(videoUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid YouTube URL"))

        val primaryResult = extractNewPipeAudioCandidates(safeVideoUrl)
        val primaryFirst = primaryResult.getOrNull()?.firstOrNull()
        if (primaryFirst != null) {
            return@withContext Result.success(primaryFirst)
        }

        val primaryError = primaryResult.exceptionOrNull()
        val videoId = extractVideoId(safeVideoUrl)
        if (videoId != null && shouldTriggerInnerTubeFallback(primaryError)) {
            for (client in FALLBACK_CLIENTS) {
                val fallbackCandidate = fetchFallbackClientResolvedAudios(videoId, client).firstOrNull()
                if (fallbackCandidate != null) {
                    return@withContext Result.success(fallbackCandidate)
                }
            }
        }

        Result.failure(
            primaryError ?: IOException("No compatible audio stream found for this YouTube video")
        )
    }

    /**
     * End-to-end resilient resolver + local cache downloader:
     * 1. Extracts ranked `PROGRESSIVE_HTTP` audio candidates from `NewPipeExtractor v0.27.1`
     *    (`M4A/AAC` + `WEBM/OPUS`) and attempts download using NewPipe's `YoutubeHttpDataSource`
     *    protocol (`POST {0x78, 0x00}` + `&rn=` + chunked `&range=`, with `GET` fallback).
     * 2. If any candidate fails with `HTTP 403` (or non-audio response), immediately advances
     *    to the next ranked container/bitrate AND then across the InnerTube fallback clients
     *    (`VISIONOS` -> `ANDROID_VR` -> `IOS` -> `WEB_EMBEDDED_PLAYER`) until a valid audio file
     *    is downloaded atomically into [cacheDir].
     */
    suspend fun resolveAndDownloadAudioToCacheFile(
        videoUrl: String,
        cacheDir: File,
        deckPrefix: String,
        onPhaseChanged: ((String) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        val safeVideoUrl = validateSafeHttpsUrl(videoUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid YouTube URL"))

        var lastError: Throwable? = null
        val attemptedUrls = HashSet<String>(8)

        // 1. Primary path: NewPipeExtractor v0.27.1 ranked direct audio candidates
        val primaryCandidatesResult = extractNewPipeAudioCandidates(safeVideoUrl)
        val primaryCandidates = primaryCandidatesResult.getOrNull().orEmpty()
        if (primaryCandidates.isEmpty()) {
            lastError = primaryCandidatesResult.exceptionOrNull()
        } else {
            onPhaseChanged?.invoke("downloading")
            for (candidate in primaryCandidates) {
                currentCoroutineContext().ensureActive()
                if (!attemptedUrls.add(candidate.url)) continue
                val safeExt = if (candidate.extension == "webm") "webm" else "m4a"
                val targetFile = File(cacheDir, "$deckPrefix.$safeExt")
                val dlResult = downloadAudioToCacheFile(candidate, targetFile)
                if (dlResult.isSuccess) {
                    return@withContext dlResult
                }
                lastError = dlResult.exceptionOrNull()
            }
        }

        // 2. Fallback path: multi-client InnerTube chain when primary extraction failed OR all primary URLs 403'd
        val videoId = extractVideoId(safeVideoUrl)
        if (videoId != null) {
            for (client in FALLBACK_CLIENTS) {
                currentCoroutineContext().ensureActive()
                val fallbackCandidates = fetchFallbackClientResolvedAudios(videoId, client)
                if (fallbackCandidates.isEmpty()) continue
                onPhaseChanged?.invoke("downloading")
                for (candidate in fallbackCandidates) {
                    currentCoroutineContext().ensureActive()
                    if (!attemptedUrls.add(candidate.url)) continue
                    val safeExt = if (candidate.extension == "webm") "webm" else "m4a"
                    val targetFile = File(cacheDir, "$deckPrefix.$safeExt")
                    val dlResult = downloadAudioToCacheFile(candidate, targetFile)
                    if (dlResult.isSuccess) {
                        return@withContext dlResult
                    }
                    lastError = dlResult.exceptionOrNull()
                }
            }
        }

        Result.failure(
            lastError ?: IOException("Could not download a compatible YouTube audio stream")
        )
    }

    private fun extractNewPipeAudioCandidates(safeVideoUrl: String): Result<List<ResolvedYouTubeAudio>> {
        return runCatching {
            ensureInitialized()
            newPipeDownloader.resetCapturedUserAgents()
            val streamExtractor = ServiceList.YouTube.getStreamExtractor(safeVideoUrl)
            streamExtractor.fetchPage()

            val candidates = streamExtractor.audioStreams.orEmpty().mapNotNull { stream ->
                if (!stream.isUrl) return@mapNotNull null
                if (stream.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP) return@mapNotNull null
                val rawUrl = stream.content.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val fmt = listOfNotNull(stream.format?.suffix, stream.format?.name, stream.format?.mimeType)
                    .joinToString(" ")
                val bitrate = stream.averageBitrate.coerceAtLeast(0)
                AudioStreamCandidate(
                    url = rawUrl,
                    formatKey = fmt,
                    bitrateKbps = bitrate
                )
            }

            val ranked = selectRankedAudioStreams(candidates, maxCount = 4)
            if (ranked.isEmpty()) {
                throw IOException("Empty audio stream list from NewPipeExtractor")
            }
            val preferredMobileUa = newPipeDownloader.lastNonWebPlayerUserAgent
                ?: newPipeDownloader.lastPlayerUserAgent
            ranked.map { item ->
                ResolvedYouTubeAudio(
                    url = item.url,
                    userAgent = resolveClientMatchedUserAgent(item.url, preferredMobileUa),
                    extension = inferAudioExtension(item.formatKey)
                )
            }
        }
    }

    private fun fetchFallbackClientResolvedAudios(
        videoId: String,
        client: InnerTubeFallbackClient
    ): List<ResolvedYouTubeAudio> {
        val visitorData = fetchFreshVisitorData(client)
        val candidates = fetchInnerTubePlayerAudioCandidates(videoId, client, visitorData)
        return selectRankedAudioStreams(candidates, maxCount = 2).map { item ->
            ResolvedYouTubeAudio(
                url = item.url,
                userAgent = resolveClientMatchedUserAgent(item.url, client.userAgent),
                extension = inferAudioExtension(item.formatKey)
            )
        }
    }

    /**
     * Backwards-compatible wrapper returning only the resolved HTTPS stream URL.
     */
    suspend fun resolveAudioStreamUrl(videoUrl: String): Result<String> =
        resolveAudioStream(videoUrl).map { it.url }

    /**
     * Downloads a [ResolvedYouTubeAudio] stream into a local seekable [targetFile] on [Dispatchers.IO]
     * using the same hardened [okHttpClient] stack (shared [CookieJar], [SafePublicDns],
     * [SafeRedirectNetworkInterceptor]).
     *
     * Uses NewPipe's `YoutubeHttpDataSource` protocol on `/videoplayback` URLs:
     * - Client-matched `User-Agent` (and `Origin`/`Referer`/`Sec-Fetch-*` for web streams).
     * - `POST` with 2-byte body `{0x78, 0x00}` + `&rn=<N>` + chunked `&range=<start>-<end>` (2 MB chunks).
     * - Automatic fallback to `GET` with `Range: bytes=0-` and plain `GET` if needed.
     * - Strict HTTP `200`/`206` + media `Content-Type` validation, 30 MB safety cap, and atomic `.tmp` rename.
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

        val clen = extractQueryParam(safeUrl, "clen")?.toLongOrNull()
        if (clen != null && clen > MAX_AUDIO_DOWNLOAD_BYTES) {
            return@withContext Result.failure(IOException("YouTube audio stream exceeds 30 MB safety limit"))
        }

        val tmpFile = File(parentDir, "${targetFile.name}.tmp")
        val isPlayback = isVideoPlaybackUrl(safeUrl)
        val isWebStream = isWebClientStreamUrl(safeUrl)
        val uaVariants = userAgentVariantsForStream(safeUrl, resolved.userAgent)

        var lastError: Throwable? = null

        for (ua in uaVariants) {
            currentCoroutineContext().ensureActive()

            // Strategy 1: Official NewPipe YoutubeHttpDataSource protocol (POST {0x78, 0x00} + &rn= + chunked &range=)
            if (isPlayback) {
                val postResult = runDownloadStrategy(
                    tmpFile = tmpFile,
                    targetFile = targetFile
                ) { out ->
                    downloadViaVideoPlaybackPost(
                        baseUrl = safeUrl,
                        userAgent = ua,
                        isWebStream = isWebStream,
                        knownContentLength = clen,
                        output = out
                    )
                }
                if (postResult.isSuccess) return@withContext postResult
                lastError = postResult.exceptionOrNull()
                if (isNonRetryableDownloadError(lastError)) return@withContext postResult
            }

            // Strategy 2: GET with Range: bytes=0-
            val rangeGetResult = runDownloadStrategy(
                tmpFile = tmpFile,
                targetFile = targetFile
            ) { out ->
                downloadViaSingleGet(
                    url = safeUrl,
                    userAgent = ua,
                    isWebStream = isWebStream,
                    rangeHeader = "bytes=0-",
                    output = out
                )
            }
            if (rangeGetResult.isSuccess) return@withContext rangeGetResult
            lastError = rangeGetResult.exceptionOrNull()
            if (isNonRetryableDownloadError(lastError)) return@withContext rangeGetResult

            // Strategy 3: Plain GET without Range header
            val plainGetResult = runDownloadStrategy(
                tmpFile = tmpFile,
                targetFile = targetFile
            ) { out ->
                downloadViaSingleGet(
                    url = safeUrl,
                    userAgent = ua,
                    isWebStream = isWebStream,
                    rangeHeader = null,
                    output = out
                )
            }
            if (plainGetResult.isSuccess) return@withContext plainGetResult
            lastError = plainGetResult.exceptionOrNull()
            if (isNonRetryableDownloadError(lastError)) return@withContext plainGetResult
        }

        Result.failure(lastError ?: IOException("Failed to download YouTube audio stream"))
    }

    private fun isNonRetryableDownloadError(err: Throwable?): Boolean {
        val msg = err?.message?.lowercase(Locale.US).orEmpty()
        return msg.contains("30 mb safety limit") || msg.contains("blocked unsafe")
    }

    private suspend fun runDownloadStrategy(
        tmpFile: File,
        targetFile: File,
        writer: suspend (BufferedOutputStream) -> Long
    ): Result<File> {
        runCatching { if (tmpFile.exists()) tmpFile.delete() }
        return try {
            val totalWritten = BufferedOutputStream(
                FileOutputStream(tmpFile),
                DOWNLOAD_BUFFER_BYTES * 2
            ).use { output ->
                val written = writer(output)
                output.flush()
                written
            }
            if (totalWritten <= 0L) {
                throw IOException("Downloaded YouTube audio file was empty")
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
            runCatching { tmpFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            Result.failure(t)
        }
    }

    private fun applyStreamDownloadHeaders(
        builder: okhttp3.Request.Builder,
        userAgent: String,
        isWebStream: Boolean
    ): okhttp3.Request.Builder {
        builder
            .header("User-Agent", userAgent.ifBlank { USER_AGENT })
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .header("TE", "trailers")
        if (isWebStream) {
            builder
                .header("Origin", YOUTUBE_ORIGIN)
                .header("Referer", "$YOUTUBE_ORIGIN/")
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "cross-site")
        }
        return builder
    }

    private suspend fun downloadViaVideoPlaybackPost(
        baseUrl: String,
        userAgent: String,
        isWebStream: Boolean,
        knownContentLength: Long?,
        output: BufferedOutputStream
    ): Long {
        val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
        var totalWritten = 0L

        if (knownContentLength != null && knownContentLength > 0L) {
            var start = 0L
            var rn = 0
            while (start < knownContentLength) {
                currentCoroutineContext().ensureActive()
                val end = minOf(start + VIDEOPLAYBACK_CHUNK_BYTES - 1L, knownContentLength - 1L)
                val chunkUrl = buildVideoPlaybackRequestUrl(baseUrl, rn, start, end)
                val req = applyStreamDownloadHeaders(
                    okhttp3.Request.Builder()
                        .url(chunkUrl)
                        .post(VIDEOPLAYBACK_POST_BODY.toRequestBody(OCTET_STREAM_MEDIA_TYPE)),
                    userAgent = userAgent,
                    isWebStream = isWebStream
                ).build()
                val chunkWritten = executeAndStreamCall(req, buffer, totalWritten, output)
                if (chunkWritten <= 0L) break
                totalWritten += chunkWritten
                start += chunkWritten
                rn++
            }
            return totalWritten
        }

        // Unknown clen: single POST with &rn=0
        val reqUrl = buildVideoPlaybackRequestUrl(baseUrl, requestNumber = 0, rangeStart = null, rangeEnd = null)
        val req = applyStreamDownloadHeaders(
            okhttp3.Request.Builder()
                .url(reqUrl)
                .post(VIDEOPLAYBACK_POST_BODY.toRequestBody(OCTET_STREAM_MEDIA_TYPE)),
            userAgent = userAgent,
            isWebStream = isWebStream
        ).build()
        return executeAndStreamCall(req, buffer, totalWritten, output)
    }

    private suspend fun downloadViaSingleGet(
        url: String,
        userAgent: String,
        isWebStream: Boolean,
        rangeHeader: String?,
        output: BufferedOutputStream
    ): Long {
        val builder = applyStreamDownloadHeaders(
            okhttp3.Request.Builder().url(url).get(),
            userAgent = userAgent,
            isWebStream = isWebStream
        )
        if (!rangeHeader.isNullOrBlank()) {
            builder.header("Range", rangeHeader)
        }
        return executeAndStreamCall(
            request = builder.build(),
            buffer = ByteArray(DOWNLOAD_BUFFER_BYTES),
            alreadyWritten = 0L,
            output = output
        )
    }

    private suspend fun executeAndStreamCall(
        request: okhttp3.Request,
        buffer: ByteArray,
        alreadyWritten: Long,
        output: BufferedOutputStream
    ): Long {
        val call = (testDownloadClientOverride ?: downloadOkHttpClient).newCall(request)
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
                if (declaredLength > 0L && alreadyWritten + declaredLength > MAX_AUDIO_DOWNLOAD_BYTES) {
                    throw IOException("YouTube audio stream exceeds 30 MB safety limit")
                }

                var writtenThisCall = 0L
                var consecutiveZeroReads = 0
                body.byteStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) {
                            consecutiveZeroReads++
                            if (consecutiveZeroReads >= 8) {
                                throw IOException("Stalled YouTube audio stream (repeated zero-byte reads)")
                            }
                            continue
                        }
                        consecutiveZeroReads = 0
                        writtenThisCall += read.toLong()
                        if (alreadyWritten + writtenThisCall > MAX_AUDIO_DOWNLOAD_BYTES) {
                            throw IOException("YouTube audio stream exceeded 30 MB safety limit")
                        }
                        output.write(buffer, 0, read)
                    }
                }
                return writtenThisCall
            }
        } catch (ce: CancellationException) {
            runCatching { call.cancel() }
            throw ce
        } catch (t: Throwable) {
            runCatching { call.cancel() }
            throw t
        }
    }

    internal fun shouldTriggerInnerTubeFallback(error: Throwable?): Boolean {
        if (error == null) return true
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 16) {
            depth++
            val msg = cur.message?.lowercase(Locale.US).orEmpty()
            if (msg.contains("the page needs to be reloaded") ||
                msg.contains("login_required") ||
                msg.contains("sign in to confirm") ||
                msg.contains("empty audio stream") ||
                msg.contains("no compatible audio stream") ||
                msg.contains("playable") ||
                msg.contains("403") ||
                msg.contains("bot")
            ) {
                return true
            }
            val next = cur.cause
            if (next === cur) break
            cur = next
        }
        return false
    }

    private data class InnerTubeFallbackClient(
        val clientName: String,
        val clientVersion: String,
        val clientHeaderId: String,
        val userAgent: String,
        val playerEndpoint: String = INNERTUBE_PLAYER_URL,
        val useGapisFormatHeader: Boolean = false,
        val clientScreen: String? = null,
        val platform: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val androidSdkVersion: Int? = null,
        val embedUrl: String? = null
    )

    private val FALLBACK_CLIENTS: List<InnerTubeFallbackClient> by lazy {
        listOf(
            InnerTubeFallbackClient(
                clientName = "VISIONOS",
                clientVersion = "1.04",
                clientHeaderId = "101",
                userAgent = YoutubeParsingHelper.getVisionOsUserAgent(DEFAULT_LOCALIZATION),
                playerEndpoint = INNERTUBE_GAPIS_PLAYER_URL,
                useGapisFormatHeader = true,
                clientScreen = "WATCH",
                platform = "MOBILE",
                osName = "visionOS",
                osVersion = "26.6.0.23O770",
                deviceMake = "Apple",
                deviceModel = "RealityDevice17,1"
            ),
            InnerTubeFallbackClient(
                clientName = "ANDROID_VR",
                clientVersion = "1.65.10",
                clientHeaderId = "28",
                userAgent = ANDROID_VR_USER_AGENT,
                osName = "Android",
                osVersion = "12L",
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                androidSdkVersion = 32
            ),
            InnerTubeFallbackClient(
                clientName = "IOS",
                clientVersion = "20.10.4",
                clientHeaderId = "5",
                userAgent = IOS_USER_AGENT,
                osName = "iPhone",
                osVersion = "18.3.2.22D82",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2"
            ),
            InnerTubeFallbackClient(
                clientName = "WEB_EMBEDDED_PLAYER",
                clientVersion = "1.20260805.01.00",
                clientHeaderId = "56",
                userAgent = USER_AGENT,
                embedUrl = YOUTUBE_ORIGIN
            )
        )
    }

    private fun generateRandomNonce(length: Int): String {
        val chars = CharArray(length)
        for (i in 0 until length) {
            chars[i] = CPN_ALPHABET[secureRandom.nextInt(CPN_ALPHABET.length)]
        }
        return String(chars)
    }

    private fun fetchFreshVisitorData(client: InnerTubeFallbackClient): String? {
        return runCatching {
            val payload = JSONObject().apply {
                put("context", buildInnerTubeContextJson(client, visitorData = null))
            }
            val reqBuilder = okhttp3.Request.Builder()
                .url(INNERTUBE_VISITOR_ID_URL)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", client.userAgent)
                .header("Content-Type", "application/json")
                .header("X-YouTube-Client-Name", client.clientHeaderId)
                .header("X-YouTube-Client-Version", client.clientVersion)
            if (client.useGapisFormatHeader) {
                reqBuilder.header("X-Goog-Api-Format-Version", "2")
            } else {
                reqBuilder.header("Origin", YOUTUBE_ORIGIN)
            }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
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
            val cpn = generateRandomNonce(16)
            val payload = JSONObject().apply {
                put("videoId", videoId)
                put("cpn", cpn)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                put("context", buildInnerTubeContextJson(client, visitorData))
            }
            val endpointUrl = if (client.useGapisFormatHeader) {
                "${client.playerEndpoint}&t=${generateRandomNonce(12)}&id=$videoId"
            } else {
                client.playerEndpoint
            }
            val reqBuilder = okhttp3.Request.Builder()
                .url(endpointUrl)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", client.userAgent)
                .header("Content-Type", "application/json")
                .header("X-YouTube-Client-Name", client.clientHeaderId)
                .header("X-YouTube-Client-Version", client.clientVersion)
            if (client.useGapisFormatHeader) {
                reqBuilder.header("X-Goog-Api-Format-Version", "2")
            } else {
                reqBuilder.header("Origin", YOUTUBE_ORIGIN)
            }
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
            client.clientScreen?.let { put("clientScreen", it) }
            client.platform?.let { put("platform", it) }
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

    internal fun extractPlaylistId(url: String): String? {
        val listParam = extractQueryParam(url, "list")
            ?.trim()
            ?.takeIf { PLAYLIST_ID_REGEX.matches(it) }
        return listParam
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

    private fun isYouTubeHost(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.US) ?: return false
        return host == "youtube.com" ||
            host == "youtu.be" ||
            host.endsWith(".youtube.com") ||
            host == "youtubei.googleapis.com" ||
            host.endsWith(".youtubei.googleapis.com")
    }

    /**
     * Bounded thread-safe in-memory [CookieJar] persisting YouTube session cookies
     * (`SOCS`, `CONSENT`, `VISITOR_INFO1_LIVE`, `YSC`, etc.) across search & stream requests.
     */
    internal class InMemorySessionCookieJar : CookieJar {
        private val lock = Any()
        private val store = LinkedHashMap<String, Cookie>(MAX_SESSION_COOKIES)

        init {
            seedConsentCookie()
        }

        fun seedConsentCookie() {
            val consent = Cookie.Builder()
                .domain("youtube.com")
                .path("/")
                .name("SOCS")
                .value("CAI")
                .expiresAt(System.currentTimeMillis() + 365L * 24L * 3600L * 1000L)
                .secure()
                .build()
            synchronized(lock) {
                val key = "${consent.domain}|${consent.path}|${consent.name}"
                store.remove(key)
                store[key] = consent
            }
        }

        fun clear() {
            synchronized(lock) {
                store.clear()
            }
        }

        fun cookieCount(): Int = synchronized(lock) { store.size }

        internal fun resetToConsentSeedForTest() {
            synchronized(lock) {
                store.clear()
                seedConsentCookie()
            }
        }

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
    internal class OkHttpNewPipeDownloader(
        private val client: OkHttpClient
    ) : Downloader() {

        @Volatile
        var lastPlayerUserAgent: String = USER_AGENT
            private set

        @Volatile
        var lastNonWebPlayerUserAgent: String? = null
            private set

        fun resetCapturedUserAgents() {
            lastPlayerUserAgent = USER_AGENT
            lastNonWebPlayerUserAgent = null
        }

        override fun execute(request: Request): Response {
            val safeUrl = validateSafeHttpsUrl(request.url())
                ?: throw IOException("Blocked non-HTTPS or unsafe extractor URL")

            val httpMethod = request.httpMethod()
            val dataToSend = request.dataToSend()
            val incomingHeaders = request.headers()
            val declaredContentType = incomingHeaders.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value
                ?.firstOrNull { it.isNotBlank() }
                ?.trim()
            val requestMediaType = (declaredContentType ?: "application/json; charset=utf-8")
                .toMediaTypeOrNull()
                ?: JSON_MEDIA_TYPE
            val requestBody = when {
                dataToSend != null -> dataToSend.toRequestBody(requestMediaType)
                httpMethod.equals("POST", ignoreCase = true) || httpMethod.equals("PUT", ignoreCase = true) ->
                    ByteArray(0).toRequestBody(requestMediaType)
                else -> null
            }

            val reqBuilder = okhttp3.Request.Builder()
                .method(httpMethod, requestBody)
                .url(safeUrl)

            var effectiveUserAgent: String? = null
            var hasAcceptLanguage = false
            var hasContentType = false
            var incomingCookieHeader: String? = null
            incomingHeaders.forEach { (headerName, headerValues) ->
                reqBuilder.removeHeader(headerName)
                if (headerName.equals("Accept-Language", ignoreCase = true) && headerValues.any { it.isNotBlank() }) {
                    hasAcceptLanguage = true
                }
                if (headerName.equals("Content-Type", ignoreCase = true) && headerValues.any { it.isNotBlank() }) {
                    hasContentType = true
                }
                if (headerName.equals("Cookie", ignoreCase = true)) {
                    val joined = headerValues.filter { it.isNotBlank() }.joinToString("; ")
                    if (joined.isNotBlank()) incomingCookieHeader = joined
                }
                headerValues.forEach { value ->
                    reqBuilder.addHeader(headerName, value)
                    if (headerName.equals("User-Agent", ignoreCase = true) && value.isNotBlank()) {
                        effectiveUserAgent = value
                    }
                }
            }

            if (dataToSend != null && !hasContentType) {
                reqBuilder.header("Content-Type", requestMediaType.toString())
            }
            if (!hasAcceptLanguage) {
                reqBuilder.header("Accept-Language", ACCEPT_LANGUAGE_EN_US)
            }
            if (isYouTubeHost(safeUrl)) {
                val parsedHttpUrl = safeUrl.toHttpUrlOrNull()
                val jarCookies = if (parsedHttpUrl != null) {
                    client.cookieJar.loadForRequest(parsedHttpUrl)
                } else {
                    emptyList()
                }
                if (incomingCookieHeader == null) {
                    val cookieParts = ArrayList<String>(jarCookies.size + 1)
                    for (c in jarCookies) {
                        cookieParts.add("${c.name}=${c.value}")
                    }
                    if (jarCookies.none { it.name.equals("SOCS", ignoreCase = true) }) {
                        cookieParts.add("SOCS=CAI")
                    }
                    reqBuilder.header("Cookie", cookieParts.joinToString("; "))
                } else if (!incomingCookieHeader.contains("SOCS=", ignoreCase = true)) {
                    reqBuilder.header("Cookie", "$incomingCookieHeader; SOCS=CAI")
                }
            }

            // Only attach desktop Firefox User-Agent when the extractor request did not provide one
            // so mobile InnerTube VISIONOS/ANDROID/IOS requests keep their native client headers intact.
            if (!hasCustomUserAgent(incomingHeaders)) {
                reqBuilder.header("User-Agent", USER_AGENT)
                effectiveUserAgent = USER_AGENT
            }

            if (safeUrl.contains("/youtubei/v1/player", ignoreCase = true)) {
                val ua = effectiveUserAgent?.takeIf { it.isNotBlank() } ?: USER_AGENT
                lastPlayerUserAgent = ua
                if (ua != USER_AGENT) {
                    lastNonWebPlayerUserAgent = ua
                }
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 429) {
                    throw ReCaptchaException("YouTube rate limit (HTTP 429)", safeUrl)
                }

                val bodyString = readBoundedResponseBody(resp) ?: ""
                val latestUrl = resp.request.url.toString()
                val respContentType = resp.header("Content-Type")?.lowercase(Locale.US).orEmpty()
                val isInnerTubeEndpoint = safeUrl.contains("/youtubei/v1/", ignoreCase = true) ||
                    latestUrl.contains("/youtubei/v1/", ignoreCase = true)
                if (isInnerTubeEndpoint && (respContentType.contains("text/html") || bodyString.trimStart().startsWith("<"))) {
                    clearCookieJars(client)
                }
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
