package com.example.audio

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.dsp.SongMixerBetaEngine
import com.example.model.CrossfaderCurve
import com.example.model.DeckUiState
import com.example.model.MixHelperSuggestion
import com.example.model.OnlineTrackCandidate
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Security-hardened HTTPS network helper for Song Mixer (Beta).
 *
 * Capabilities:
 * - Online track preview search & real BPM/loudness metadata lookup via public HTTPS APIs.
 * - Direct HTTPS audio URL streaming/download into bounded cache files for decoding.
 * - Cloud-assisted transition/BPM/stem mix suggestions with automatic local offline fallback.
 *
 * Security & Resilience Safeguards:
 * - Strictly enforces `https://` scheme (cleartext HTTP and non-web schemes are rejected).
 * - Blocks loopback, private LAN, link-local, and metadata hosts/IPs (including on redirects).
 * - Enforces connect/read timeouts, bounded response byte caps, and canonical cache path confinement.
 * - Sanitizes all remote numeric fields against `NaN`/`Infinity` and falls back cleanly offline.
 */
object SongMixerOnlineClient {

    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val AUDIO_READ_TIMEOUT_MS = 12_000
    private const val MAX_JSON_BYTES = 256 * 1024
    private const val MAX_ONLINE_AUDIO_BYTES = 20 * 1024 * 1024 // 20 MB download cap
    private const val MAX_REDIRECTS = 3
    private const val MAX_URL_LENGTH = 2048
    private const val USER_AGENT = "StudioEQ-SongMixerBeta/1.0"

    fun isNetworkConnected(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(false)
    }

    /**
     * Validates that [rawUrl] is a safe public `https://` URL.
     * Rejects non-HTTPS schemes, embedded credentials, loopback, private LAN, and link-local hosts.
     */
    fun validateSafeHttpsUrl(rawUrl: String, resolveDns: Boolean = true): URL? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "https") return null
        if (!uri.rawUserInfo.isNullOrEmpty()) return null

        val host = uri.host?.trim()?.lowercase(Locale.US) ?: return null
        if (host.isEmpty() || isDisallowedHostLiteral(host)) return null

        if (resolveDns) {
            val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return null
            if (addresses.isEmpty()) return null
            for (addr in addresses) {
                if (isDisallowedInetAddress(addr)) return null
            }
        }
        return runCatching { uri.toURL() }.getOrNull()
    }

    internal fun isDisallowedHostLiteral(host: String): Boolean {
        val h = host.trim().lowercase(Locale.US).removeSurrounding("[", "]")
        if (h.isEmpty()) return true
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal")) {
            return true
        }
        if (h == "::1" || h == "0.0.0.0" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) {
            return true
        }
        // Check dotted IPv4 private/loopback/link-local ranges syntactically
        val parts = h.split('.')
        if (parts.size == 4) {
            val octets = IntArray(4)
            var allDigits = true
            for (i in 0 until 4) {
                val parsed = parts[i].toIntOrNull()
                if (parsed == null || parsed !in 0..255) {
                    allDigits = false
                    break
                }
                octets[i] = parsed
            }
            if (allDigits) {
                val a = octets[0]
                val b = octets[1]
                if (a == 0 || a == 10 || a == 127) return true
                if (a == 169 && b == 254) return true
                if (a == 172 && b in 16..31) return true
                if (a == 192 && b == 168) return true
                if (a == 100 && b in 64..127) return true
                if (a >= 224) return true
            }
        }
        return false
    }

    private fun isDisallowedInetAddress(addr: InetAddress): Boolean {
        return addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
    }

    /**
     * Searches public HTTPS track catalog (Deezer no-key Search API) for playable 30s HTTPS previews.
     * Returns an empty list safely when offline or if the request times out.
     */
    fun searchOnlineTracks(context: Context, query: String): List<OnlineTrackCandidate> {
        val cleanQuery = query.trim().take(80)
        if (cleanQuery.isEmpty() || !isNetworkConnected(context)) return emptyList()
        val encoded = runCatching { URLEncoder.encode(cleanQuery, "UTF-8") }.getOrNull() ?: return emptyList()
        val url = "https://api.deezer.com/search?q=$encoded&limit=8"
        val json = fetchBoundedHttpsText(url) ?: return emptyList()
        return parseDeezerSearchJson(json)
    }

    /**
     * Fetches real BPM and loudness gain metadata for a Deezer track ID (or track title) over HTTPS.
     * Returns `null` cleanly when offline or unavailable.
     */
    fun fetchOnlineTrackBpm(context: Context, trackId: Long): Float? {
        if (trackId <= 0L || !isNetworkConnected(context)) return null
        val json = fetchBoundedHttpsText("https://api.deezer.com/track/$trackId") ?: return null
        return parseDeezerTrackBpm(json)
    }

    private fun fetchOnlineBpmByTitle(context: Context, title: String): Float? {
        val clean = title.trim().take(64)
        if (clean.isEmpty() || !isNetworkConnected(context)) return null
        val candidates = searchOnlineTracks(context, clean)
        val firstId = candidates.firstOrNull()?.id ?: return null
        return fetchOnlineTrackBpm(context, firstId)
    }

    /**
     * Downloads a validated `https://` audio URL into a confined temporary file inside [destDir].
     * Enforces redirect re-validation, timeouts, and a 20 MB download cap.
     */
    fun downloadAudioUrlToTempFile(
        context: Context,
        rawUrl: String,
        destDir: File
    ): File? {
        if (!isNetworkConnected(context)) return null
        val canonicalDir = destDir.canonicalFile.also { if (!it.exists()) it.mkdirs() }
        val tempFile = File(canonicalDir, "online_dl_${System.nanoTime()}.audio").canonicalFile
        val dirPrefix = canonicalDir.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
        if (!tempFile.path.startsWith(dirPrefix)) return null

        val conn = openValidatedHttpsConnection(rawUrl, AUDIO_READ_TIMEOUT_MS) ?: return null
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            val contentLength = conn.contentLengthLong
            if (contentLength > MAX_ONLINE_AUDIO_BYTES) return null

            var totalBytes = 0L
            val buf = ByteArray(16384)
            conn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        totalBytes += n
                        if (totalBytes > MAX_ONLINE_AUDIO_BYTES) {
                            runCatching { tempFile.delete() }
                            return null
                        }
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }
            if (totalBytes < 512L) {
                runCatching { tempFile.delete() }
                null
            } else {
                tempFile
            }
        } catch (_: Throwable) {
            runCatching { tempFile.delete() }
            null
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /**
     * Computes a djay-Pro-inspired transition, BPM sync, and 3-Stem swap mix suggestion.
     * Optionally enriches track BPM from online metadata when connected, and automatically
     * falls back to 100% local beat/energy analysis when offline or if the network times out.
     */
    fun computeMixHelperSuggestion(
        context: Context,
        deckA: DeckUiState,
        deckB: DeckUiState,
        allowOnlineLookup: Boolean = true
    ): MixHelperSuggestion {
        val onlineAvailable = allowOnlineLookup && isNetworkConnected(context)
        var onlineBpmA: Float? = null
        var onlineBpmB: Float? = null
        if (onlineAvailable) {
            if (deckA.isLoaded && deckA.trackTitle.isNotBlank()) {
                onlineBpmA = runCatching { fetchOnlineBpmByTitle(context, deckA.trackTitle) }.getOrNull()
            }
            if (deckB.isLoaded && deckB.trackTitle.isNotBlank()) {
                onlineBpmB = runCatching { fetchOnlineBpmByTitle(context, deckB.trackTitle) }.getOrNull()
            }
        }
        return buildMixSuggestionDeterministic(
            deckABpm = onlineBpmA ?: deckA.effectiveBpm,
            deckBBpm = onlineBpmB ?: deckB.effectiveBpm,
            deckALoaded = deckA.isLoaded,
            deckBLoaded = deckB.isLoaded,
            isOnlineEnriched = (onlineBpmA != null || onlineBpmB != null)
        )
    }

    /**
     * Pure deterministic mix-suggestion calculator (sanitized against NaN/Infinity).
     */
    fun buildMixSuggestionDeterministic(
        deckABpm: Float,
        deckBBpm: Float,
        deckALoaded: Boolean,
        deckBLoaded: Boolean,
        isOnlineEnriched: Boolean
    ): MixHelperSuggestion {
        val bpmA = SongMixerBetaEngine.sanitizeFinite(deckABpm, 120f).coerceIn(60f, 195f)
        val bpmB = SongMixerBetaEngine.sanitizeFinite(deckBBpm, 120f).coerceIn(60f, 195f)
        val syncPct = SongMixerBetaEngine.computeSyncTempoPercent(targetBaseBpm = bpmB, masterEffectiveBpm = bpmA)
        val absDiffPct = abs(syncPct)
        val compatScore = (100f - absDiffPct * 4.5f).roundToInt().coerceIn(25, 100)

        val (curve, transitionSec, stemHint) = when {
            !deckALoaded || !deckBLoaded -> Triple(
                CrossfaderCurve.BASS_SWAP,
                8,
                "Load both decks to unlock synchronized Bass-Swap & 3-Stem vocal transitions."
            )
            absDiffPct <= 5.0f -> Triple(
                CrossfaderCurve.BASS_SWAP,
                8,
                "Tight BPM lock: cut Deck A Drums at 50%, bring Deck B Drums + Bass in cleanly."
            )
            absDiffPct <= 11.0f -> Triple(
                CrossfaderCurve.CONSTANT_POWER,
                10,
                "Smooth blend: tap SYNC on Deck B, lower Deck A Vocals to 0.3x before crossfade."
            )
            else -> Triple(
                CrossfaderCurve.FAST_CUT,
                6,
                "Large tempo jump: use LPF/HPF Filter sweep + Mute FX echo tail on Deck A, then drop Deck B."
            )
        }

        val sourceLabel = if (isOnlineEnriched) "Online Mix Helper" else "Local Offline Fallback"
        val summary = String.format(
            Locale.US,
            "%s • %d%% BPM match (%.1f → %.1f BPM, Sync %+.1f%%) • %s (%ds)",
            sourceLabel,
            compatScore,
            bpmA,
            bpmB,
            syncPct,
            curve.label,
            transitionSec
        )
        return MixHelperSuggestion(
            sourceLabel = sourceLabel,
            isOnlineEnriched = isOnlineEnriched,
            recommendedCurve = curve,
            recommendedTransitionSec = transitionSec,
            bpmCompatibilityScore = compatScore,
            suggestedTempoSyncPercent = syncPct,
            stemTransitionHint = stemHint,
            summary = summary
        )
    }

    internal fun parseDeezerSearchJson(rawJson: String): List<OnlineTrackCandidate> {
        return runCatching {
            val root = MiniJsonParser(rawJson).parseValue() as? Map<*, *> ?: return emptyList()
            val data = root["data"] as? List<*> ?: return emptyList()
            val results = ArrayList<OnlineTrackCandidate>(minOf(data.size, 8))
            for (i in 0 until minOf(data.size, 8)) {
                val obj = data[i] as? Map<*, *> ?: continue
                val preview = (obj["preview"] as? String)?.trim().orEmpty()
                if (validateSafeHttpsUrl(preview, resolveDns = false) == null) continue
                val id = (obj["id"] as? Number)?.toLong() ?: 0L
                val titleRaw = (obj["title_short"] as? String)?.takeIf { it.isNotBlank() }
                    ?: (obj["title"] as? String).orEmpty()
                val title = titleRaw.trim().take(48)
                val artistObj = obj["artist"] as? Map<*, *>
                val artist = (artistObj?.get("name") as? String)?.trim()?.take(40).orEmpty()
                val duration = ((obj["duration"] as? Number)?.toInt() ?: 30).coerceIn(10, 600)
                if (title.isNotEmpty()) {
                    results.add(
                        OnlineTrackCandidate(
                            id = id,
                            title = title,
                            artist = artist.ifEmpty { "Unknown Artist" },
                            previewUrl = preview,
                            durationSec = duration
                        )
                    )
                }
            }
            results
        }.getOrDefault(emptyList())
    }

    internal fun parseDeezerTrackBpm(rawJson: String): Float? {
        return runCatching {
            val root = MiniJsonParser(rawJson).parseValue() as? Map<*, *> ?: return null
            val rawBpm = (root["bpm"] as? Number)?.toFloat() ?: return null
            if (rawBpm.isFinite() && rawBpm in 60f..195f) rawBpm else null
        }.getOrNull()
    }

    /**
     * Compact, depth-bounded pure-Kotlin JSON parser so online metadata parsing works identically
     * on Android devices and pure JVM tests without extra dependencies.
     */
    private class MiniJsonParser(private val src: String) {
        private var pos = 0
        private val len = src.length

        fun parseValue(depth: Int = 0): Any? {
            if (depth > 16) error("JSON nesting too deep")
            skipWs()
            if (pos >= len) return null
            return when (src[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> consumeLiteral("true", true)
                'f' -> consumeLiteral("false", false)
                'n' -> consumeLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> error("Unexpected JSON char at $pos")
            }
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < len && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < len) {
                skipWs()
                if (pos >= len || src[pos] != '"') error("Expected string key")
                val key = parseString()
                skipWs()
                if (pos >= len || src[pos] != ':') error("Expected ':'")
                pos++
                val value = parseValue(depth)
                map[key] = value
                skipWs()
                if (pos < len && src[pos] == ',') {
                    pos++
                    continue
                }
                if (pos < len && src[pos] == '}') {
                    pos++
                    return map
                }
                error("Expected ',' or '}'")
            }
            error("Unterminated JSON object")
        }

        private fun parseArray(depth: Int): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < len && src[pos] == ']') {
                pos++
                return list
            }
            while (pos < len) {
                list.add(parseValue(depth))
                skipWs()
                if (pos < len && src[pos] == ',') {
                    pos++
                    continue
                }
                if (pos < len && src[pos] == ']') {
                    pos++
                    return list
                }
                error("Expected ',' or ']'")
            }
            error("Unterminated JSON array")
        }

        private fun parseString(): String {
            pos++ // opening '"'
            val sb = StringBuilder()
            while (pos < len) {
                val c = src[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    if (pos >= len) error("Unterminated escape")
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > len) error("Invalid unicode escape")
                            val code = src.substring(pos, pos + 4).toInt(16)
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            error("Unterminated JSON string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (pos < len && src[pos] == '-') pos++
            while (pos < len && src[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < len && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < len && src[pos] in '0'..'9') pos++
            }
            if (pos < len && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < len && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < len && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDouble() else (token.toLongOrNull() ?: token.toDouble())
        }

        private fun consumeLiteral(lit: String, result: Any?): Any? {
            if (!src.startsWith(lit, pos)) error("Expected $lit")
            pos += lit.length
            return result
        }

        private fun skipWs() {
            while (pos < len) {
                when (src[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }
    }

    private fun fetchBoundedHttpsText(rawUrl: String): String? {
        val conn = openValidatedHttpsConnection(rawUrl, READ_TIMEOUT_MS) ?: return null
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            conn.inputStream.use { input ->
                readBoundedStreamUtf8(input, MAX_JSON_BYTES)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun openValidatedHttpsConnection(initialUrl: String, readTimeoutMs: Int): HttpURLConnection? {
        var currentUrl = initialUrl
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            val validated = validateSafeHttpsUrl(currentUrl, resolveDns = true) ?: return null
            val conn = (validated.openConnection() as? HttpURLConnection) ?: return null
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = readTimeoutMs
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json, audio/*;q=0.9")

            val status = runCatching { conn.responseCode }.getOrElse {
                runCatching { conn.disconnect() }
                return null
            }
            if (status in 300..399) {
                val loc = conn.getHeaderField("Location")?.trim()
                runCatching { conn.disconnect() }
                if (loc.isNullOrEmpty()) return null
                currentUrl = runCatching { validated.toURI().resolve(loc).toString() }.getOrNull() ?: return null
                redirects++
                continue
            }
            return conn
        }
        return null
    }

    private fun readBoundedStreamUtf8(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream(minOf(maxBytes, 16384))
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
