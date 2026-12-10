package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

@Immutable
data class AudiusTrack(
    val id: String,
    val title: String,
    val artist: String,
    val durationSec: Int,
    val bpm: Float? = null,
    val streamUrl: String
)

/**
 * Lightweight, zero-dependency Audius discovery & track search client built solely on
 * [HttpURLConnection] and built-in `org.json` on [Dispatchers.IO].
 *
 * Security & resource safeguards:
 * - Enforces HTTPS-only public hosts (rejects cleartext `http:`, `file:`, userinfo, loopback,
 *   private RFC1918, and link-local/metadata IP ranges).
 * - Caps connect & read timeouts at 5 seconds and JSON responses strictly at <= 512 KB.
 * - Fails gracefully when offline so Local Dual-Deck and Live DJ FX always remain available.
 */
object AudiusSearchClient {

    const val DISCOVERY_BOOTSTRAP_URL = "https://api.audius.co"
    const val FALLBACK_DISCOVERY_HOST = "https://discoveryprovider.audius.co"
    const val APP_NAME = "StudioEQ"
    const val CONNECT_TIMEOUT_MS = 5_000
    const val READ_TIMEOUT_MS = 5_000
    const val MAX_RESPONSE_BYTES = 524_288 // 512 KB strict cap
    private const val HOST_CACHE_TTL_MS = 10 * 60 * 1000L
    private const val MAX_REDIRECT_HOPS = 2

    @Volatile
    private var cachedDiscoveryHost: String = FALLBACK_DISCOVERY_HOST

    @Volatile
    private var cachedHostTimestampMs: Long = 0L

    /**
     * Checks active network connectivity safely without throwing on restricted or unit-test environments.
     */
    fun isNetworkAvailable(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching true
        val active = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    /**
     * Validates that [rawUrl] is a strictly safe public HTTPS URL (no cleartext, no userinfo,
     * no loopback/private/link-local hosts). Optionally resolves DNS to reject private IPs.
     */
    fun validateSafeHttpsUrl(rawUrl: String?, resolveDns: Boolean = false): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 }) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "https") return null
        if (!uri.rawUserInfo.isNullOrEmpty()) return null

        val host = uri.host?.trim()?.lowercase(Locale.US) ?: return null
        if (host.isEmpty()) return null
        if (isBlockedHostLiteral(host)) return null

        if (resolveDns) {
            val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            if (addresses.isNullOrEmpty()) return null
            for (addr in addresses) {
                if (addr.isAnyLocalAddress ||
                    addr.isLoopbackAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress ||
                    addr.isMulticastAddress ||
                    isPrivateOrReservedBytes(addr.address)
                ) {
                    return null
                }
            }
        }
        return trimmed
    }

    private fun isBlockedHostLiteral(host: String): Boolean {
        val clean = host.removePrefix("[").removeSuffix("]")
        if (clean == "localhost" || clean.endsWith(".localhost") || clean.endsWith(".local")) return true
        if (clean == "::1" || clean == "::" || clean.startsWith("fe80:") || clean.startsWith("fc") || clean.startsWith("fd")) {
            return true
        }
        val ipv4 = parseIpv4OrNull(clean)
        if (ipv4 != null) {
            return isPrivateOrReservedBytes(ipv4)
        }
        return false
    }

    private fun parseIpv4OrNull(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0 until 4) {
            val n = parts[i].toIntOrNull() ?: return null
            if (n !in 0..255) return null
            out[i] = n.toByte()
        }
        return out
    }

    private fun isPrivateOrReservedBytes(bytes: ByteArray): Boolean {
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            return when {
                b0 == 0 -> true
                b0 == 10 -> true
                b0 == 127 -> true
                b0 == 169 && b1 == 254 -> true
                b0 == 172 && b1 in 16..31 -> true
                b0 == 192 && b1 == 168 -> true
                b0 == 100 && b1 in 64..127 -> true
                b0 >= 224 -> true
                else -> false
            }
        }
        if (bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if ((b0 and 0xFE) == 0xFC) return true // Unique Local Address fc00::/7
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // Link-local fe80::/10
        }
        return false
    }

    /**
     * Resolves a healthy Audius discovery host via [DISCOVERY_BOOTSTRAP_URL] on [Dispatchers.IO],
     * falling back cleanly to [FALLBACK_DISCOVERY_HOST] if unreachable or offline.
     */
    suspend fun resolveDiscoveryHost(forceRefresh: Boolean = false): String = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedHostTimestampMs > 0L && (now - cachedHostTimestampMs) < HOST_CACHE_TTL_MS) {
            return@withContext cachedDiscoveryHost
        }
        val resolved = runCatching {
            val raw = fetchBoundedUtf8Json(DISCOVERY_BOOTSTRAP_URL)
            val hosts = parseDiscoveryHostsJson(raw)
            hosts.firstOrNull { validateSafeHttpsUrl(it, resolveDns = false) != null }
        }.getOrNull()

        val normalized = normalizeDiscoveryHost(resolved)
        cachedDiscoveryHost = normalized
        cachedHostTimestampMs = now
        normalized
    }

    /**
     * Builds a sanitized Audius track stream URL (`<host>/v1/tracks/<id>/stream?app_name=StudioEQ`).
     */
    fun buildStreamUrl(trackId: String, host: String = cachedDiscoveryHost): String {
        val safeHost = normalizeDiscoveryHost(host)
        val cleanId = sanitizeTrackId(trackId)
        if (cleanId.isEmpty()) return ""
        val encodedId = URLEncoder.encode(cleanId, "UTF-8")
        return "$safeHost/v1/tracks/$encodedId/stream?app_name=$APP_NAME"
    }

    /**
     * Searches Audius tracks asynchronously on [Dispatchers.IO] with strict timeouts & response caps.
     * Returns an empty list for blank queries, and fails gracefully as `Result.failure` when offline.
     */
    suspend fun searchTracks(query: String): Result<List<AudiusTrack>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim().take(120)
        if (trimmed.isEmpty()) {
            return@withContext Result.success(emptyList())
        }
        val primaryHost = resolveDiscoveryHost(forceRefresh = false)
        val firstAttempt = runCatching {
            executeSearchOnHost(primaryHost, trimmed)
        }
        if (firstAttempt.isSuccess) {
            return@withContext firstAttempt
        }
        if (primaryHost != FALLBACK_DISCOVERY_HOST) {
            val fallbackAttempt = runCatching {
                executeSearchOnHost(FALLBACK_DISCOVERY_HOST, trimmed)
            }
            if (fallbackAttempt.isSuccess) {
                cachedDiscoveryHost = FALLBACK_DISCOVERY_HOST
                cachedHostTimestampMs = System.currentTimeMillis()
                return@withContext fallbackAttempt
            }
        }
        Result.failure(firstAttempt.exceptionOrNull() ?: IOException("Audius search unavailable offline"))
    }

    /**
     * Resolves safe HTTPS redirects (up to 2 hops) for an Audius stream URL so `MediaExtractor`
     * always receives a direct, verified HTTPS media endpoint.
     */
    fun resolveSafeFinalStreamUrl(streamUrl: String): String? {
        var current = validateSafeHttpsUrl(streamUrl, resolveDns = true) ?: return null
        var hops = 0
        while (hops < MAX_REDIRECT_HOPS) {
            val conn = (URL(current).openConnection() as? HttpURLConnection) ?: return current
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = "HEAD"
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.setRequestProperty("User-Agent", APP_NAME)
                val code = conn.responseCode
                if (code in 301..308) {
                    val loc = conn.getHeaderField("Location") ?: break
                    val resolved = runCatching { URI(current).resolve(loc).toString() }.getOrNull() ?: return null
                    current = validateSafeHttpsUrl(resolved, resolveDns = true) ?: return null
                    hops++
                } else {
                    break
                }
            } catch (_: Throwable) {
                // Keep last validated HTTPS URL so MediaExtractor can still attempt direct playback
                break
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    private fun executeSearchOnHost(host: String, query: String): List<AudiusTrack> {
        val safeHost = normalizeDiscoveryHost(host)
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val url = "$safeHost/v1/tracks/search?query=$encodedQuery&app_name=$APP_NAME"
        val rawJson = fetchBoundedUtf8Json(url)
        return parseSearchTracksJson(rawJson, safeHost)
    }

    private fun fetchBoundedUtf8Json(rawUrl: String): String {
        var currentUrl = validateSafeHttpsUrl(rawUrl, resolveDns = true)
            ?: throw IOException("Blocked unsafe URL")
        var hops = 0
        while (true) {
            val conn = (URL(currentUrl).openConnection() as? HttpURLConnection)
                ?: throw IOException("Failed to open HTTPS connection")
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("User-Agent", APP_NAME)
                val code = conn.responseCode
                if (code in 301..308 && hops < MAX_REDIRECT_HOPS) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IOException("Missing redirect location")
                    val resolved = runCatching { URI(currentUrl).resolve(location).toString() }.getOrNull()
                        ?: throw IOException("Invalid redirect target")
                    currentUrl = validateSafeHttpsUrl(resolved, resolveDns = true)
                        ?: throw IOException("Blocked unsafe redirect target")
                    hops++
                    continue
                }
                if (code !in 200..299) {
                    throw IOException("HTTP $code from Audius")
                }
                return conn.inputStream.use { input ->
                    readBoundedUtf8(input, MAX_RESPONSE_BYTES)
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    internal fun readBoundedUtf8(input: InputStream, maxBytes: Int = MAX_RESPONSE_BYTES): String {
        val buf = ByteArray(8192)
        val out = ByteArrayOutputStream(minOf(maxBytes, 16384))
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Audius response exceeded $maxBytes byte safety limit")
            }
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /**
     * Parses `{"data": ["https://...", ...]}` discovery host responses safely.
     */
    fun parseDiscoveryHostsJson(rawJson: String?): List<String> {
        val text = rawJson?.trim().orEmpty()
        if (text.isEmpty() || text.length > MAX_RESPONSE_BYTES) return emptyList()
        return try {
            val root = JSONObject(text)
            val arr = root.optJSONArray("data") ?: return emptyList()
            val out = ArrayList<String>(arr.length().coerceAtMost(16))
            for (i in 0 until arr.length()) {
                val candidate = arr.optString(i, "").trim()
                val valid = validateSafeHttpsUrl(candidate, resolveDns = false)
                if (valid != null) {
                    out.add(valid.trimEnd('/'))
                }
            }
            out
        } catch (e: RuntimeException) {
            if (isAndroidJsonStubException(e)) {
                parseDiscoveryHostsLightweight(text)
            } else {
                emptyList()
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * Parses Audius `/v1/tracks/search` JSON into sanitized [AudiusTrack] records.
     * Handles empty, truncated, or malformed JSON gracefully without throwing.
     */
    fun parseSearchTracksJson(
        rawJson: String?,
        discoveryHost: String = FALLBACK_DISCOVERY_HOST
    ): List<AudiusTrack> {
        val text = rawJson?.trim().orEmpty()
        if (text.isEmpty() || text.length > MAX_RESPONSE_BYTES) return emptyList()
        val safeHost = normalizeDiscoveryHost(discoveryHost)

        return try {
            val root = JSONObject(text)
            val data: JSONArray = root.optJSONArray("data") ?: return emptyList()
            val results = ArrayList<AudiusTrack>(data.length().coerceAtMost(30))
            val limit = data.length().coerceAtMost(30)
            for (i in 0 until limit) {
                val item = data.optJSONObject(i) ?: continue
                val id = sanitizeTrackId(item.optString("id", ""))
                val title = item.optString("title", "").trim().take(72)
                if (id.isEmpty() || title.isEmpty()) continue
                val userObj = item.optJSONObject("user")
                val artist = userObj?.optString("name", "")?.trim()?.take(48).orEmpty()
                    .ifBlank { "Audius Artist" }
                val duration = item.optInt("duration", 0).coerceIn(0, 7200)
                val bpmRaw = when {
                    !item.has("bpm") || item.isNull("bpm") -> null
                    else -> item.optDouble("bpm", Double.NaN).toFloat()
                }
                val safeBpm = bpmRaw?.takeIf { it.isFinite() && it in 50f..220f }
                val streamUrl = buildStreamUrl(id, safeHost)
                if (streamUrl.isEmpty()) continue
                results.add(
                    AudiusTrack(
                        id = id,
                        title = title,
                        artist = artist,
                        durationSec = duration,
                        bpm = safeBpm,
                        streamUrl = streamUrl
                    )
                )
            }
            results
        } catch (e: RuntimeException) {
            if (isAndroidJsonStubException(e)) {
                parseSearchTracksLightweight(text, safeHost)
            } else {
                emptyList()
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun isAndroidJsonStubException(e: RuntimeException): Boolean {
        val msg = e.message.orEmpty()
        return msg.contains("not mocked", ignoreCase = true) ||
            e.stackTrace.firstOrNull()?.className?.startsWith("org.json.") == true
    }

    private fun normalizeDiscoveryHost(host: String?): String {
        val valid = validateSafeHttpsUrl(host, resolveDns = false)
        return valid?.trimEnd('/') ?: FALLBACK_DISCOVERY_HOST
    }

    private fun sanitizeTrackId(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 64) return ""
        for (c in trimmed) {
            val ok = (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '-' || c == '_'
            if (!ok) return ""
        }
        return trimmed
    }

    // --- Pure-Kotlin fallback parser used ONLY when Android's stubbed org.json runs in pure JVM unit tests ---

    private fun parseDiscoveryHostsLightweight(json: String): List<String> {
        val root = LightweightJsonParser(json).parseObjectOrNull() ?: return emptyList()
        val data = root["data"] as? List<*> ?: return emptyList()
        val out = ArrayList<String>()
        for (item in data) {
            val candidate = (item as? String)?.trim() ?: continue
            val valid = validateSafeHttpsUrl(candidate, resolveDns = false)
            if (valid != null) out.add(valid.trimEnd('/'))
        }
        return out
    }

    private fun parseSearchTracksLightweight(json: String, safeHost: String): List<AudiusTrack> {
        val root = LightweightJsonParser(json).parseObjectOrNull() ?: return emptyList()
        val data = root["data"] as? List<*> ?: return emptyList()
        val out = ArrayList<AudiusTrack>()
        for (entry in data) {
            if (out.size >= 30) break
            val obj = entry as? Map<*, *> ?: continue
            val id = sanitizeTrackId(obj["id"]?.toString())
            val title = (obj["title"] as? String)?.trim()?.take(72).orEmpty()
            if (id.isEmpty() || title.isEmpty()) continue
            val userObj = obj["user"] as? Map<*, *>
            val artist = (userObj?.get("name") as? String)?.trim()?.take(48).orEmpty()
                .ifBlank { "Audius Artist" }
            val duration = (obj["duration"] as? Number)?.toInt()?.coerceIn(0, 7200) ?: 0
            val bpm = (obj["bpm"] as? Number)?.toFloat()?.takeIf { it.isFinite() && it in 50f..220f }
            val streamUrl = buildStreamUrl(id, safeHost)
            if (streamUrl.isEmpty()) continue
            out.add(
                AudiusTrack(
                    id = id,
                    title = title,
                    artist = artist,
                    durationSec = duration,
                    bpm = bpm,
                    streamUrl = streamUrl
                )
            )
        }
        return out
    }

    private class LightweightJsonParser(private val src: String) {
        private var pos = 0

        fun parseObjectOrNull(): Map<String, Any?>? {
            return runCatching {
                skipWs()
                val res = parseObject()
                skipWs()
                if (pos != src.length) null else res
            }.getOrNull()
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        private fun parseValue(): Any? {
            skipWs()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected EOF")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expectChar('{')
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                expectChar(':')
                map[key] = parseValue()
                skipWs()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}'")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expectChar('[')
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWs()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']'")
                }
            }
        }

        private fun parseString(): String {
            expectChar('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Bad escape")
                        when (val esc = src[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Bad unicode")
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Unknown escape")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (pos < src.length && src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun <T> expectLiteral(lit: String, value: T): T {
            if (!src.startsWith(lit, pos)) throw IllegalArgumentException("Expected $lit")
            pos += lit.length
            return value
        }

        private fun expectChar(expected: Char) {
            if (pos >= src.length || src[pos] != expected) {
                throw IllegalArgumentException("Expected '$expected'")
            }
            pos++
        }
    }
}
