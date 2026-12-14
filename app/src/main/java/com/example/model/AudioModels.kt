package com.example.model

import androidx.compose.runtime.Immutable

val BAND_FREQUENCIES: IntArray = intArrayOf(31, 63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
val BAND_LABELS: List<String> = listOf(
    "31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"
)
val BAND_FULL_LABELS: List<String> = listOf(
    "31 Hz", "63 Hz", "125 Hz", "250 Hz", "500 Hz",
    "1 kHz", "2 kHz", "4 kHz", "8 kHz", "16 kHz"
)

val BAND_FREQUENCIES_15: IntArray = intArrayOf(
    25, 40, 63, 100, 160, 250, 400, 630, 1000, 1600, 2500, 4000, 6300, 10000, 16000
)
val BAND_LABELS_15: List<String> = listOf(
    "25", "40", "63", "100", "160", "250", "400", "630", "1k", "1.6k", "2.5k", "4k", "6.3k", "10k", "16k"
)

enum class EqMode(val id: String, val label: String) {
    TEN_BAND("10_band", "10-Band"),
    FIFTEEN_BAND("15_band", "15-Band"),
    PARAMETRIC("peq", "PEQ");

    companion object {
        fun fromId(id: String?): EqMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: TEN_BAND
    }
}

enum class PeqFilterType(val id: String, val label: String, val apoCode: String) {
    PEAK("peak", "Peak", "PK"),
    LOW_SHELF("low_shelf", "Low Shelf", "LS"),
    HIGH_SHELF("high_shelf", "High Shelf", "HS");

    companion object {
        fun fromId(id: String?): PeqFilterType =
            entries.firstOrNull {
                it.id.equals(id, ignoreCase = true) ||
                    it.apoCode.equals(id, ignoreCase = true) ||
                    it.label.equals(id, ignoreCase = true)
            } ?: PEAK
    }
}

@Immutable
data class PeqBand(
    val centerHz: Int = 1000,
    val gainDb: Float = 0.0f,
    val q: Float = 1.41f,
    val filterType: PeqFilterType = PeqFilterType.PEAK,
    val enabled: Boolean = true
)

object EqBandHelper {
    fun resampleLogCurve(
        sourceFreqs: IntArray,
        sourceGains: List<Float>,
        targetFreqs: IntArray
    ): List<Float> {
        if (sourceGains.isEmpty()) return List(targetFreqs.size) { 0f }
        return List(targetFreqs.size) { tIdx ->
            val targetLog = kotlin.math.ln(targetFreqs[tIdx].toDouble().coerceAtLeast(20.0))
            var lo = 0
            while (lo + 1 < sourceFreqs.size &&
                kotlin.math.ln(sourceFreqs[lo + 1].toDouble()) < targetLog
            ) {
                lo++
            }
            val hi = (lo + 1).coerceAtMost(sourceFreqs.lastIndex)
            val loLog = kotlin.math.ln(sourceFreqs[lo].toDouble())
            val hiLog = kotlin.math.ln(sourceFreqs[hi].toDouble())
            val rawGain = if (hi == lo || hiLog <= loLog + 1e-6) {
                sourceGains.getOrElse(lo) { 0f }
            } else {
                val frac = ((targetLog - loLog) / (hiLog - loLog)).toFloat().coerceIn(0f, 1f)
                val g0 = sourceGains.getOrElse(lo) { 0f }
                val g1 = sourceGains.getOrElse(hi) { 0f }
                g0 + (g1 - g0) * frac
            }
            val safe = if (rawGain.isFinite()) rawGain else 0f
            (kotlin.math.round(safe.coerceIn(-12f, 12f) * 10f) / 10f)
        }
    }

    fun resample10To15(bands10: List<Float>): List<Float> =
        resampleLogCurve(BAND_FREQUENCIES, bands10, BAND_FREQUENCIES_15)

    fun resample15To10(bands15: List<Float>): List<Float> =
        resampleLogCurve(BAND_FREQUENCIES_15, bands15, BAND_FREQUENCIES)

    fun defaultPeqBandsFrom(bands10: List<Float>): List<PeqBand> =
        List(10) { idx ->
            PeqBand(
                centerHz = BAND_FREQUENCIES[idx],
                gainDb = (bands10.getOrElse(idx) { 0f }).let {
                    if (it.isFinite()) it.coerceIn(-12f, 12f) else 0f
                },
                q = 1.41f,
                filterType = when (idx) {
                    0 -> PeqFilterType.LOW_SHELF
                    9 -> PeqFilterType.HIGH_SHELF
                    else -> PeqFilterType.PEAK
                },
                enabled = true
            )
        }

    fun evaluatePeqGainAtHz(peqBands: List<PeqBand>, freqHz: Float): Float {
        val safeF = (if (freqHz.isFinite()) freqHz else 1000f).coerceIn(20f, 20000f)
        val fLog2 = kotlin.math.ln(safeF.toDouble()) / kotlin.math.ln(2.0)
        var sum = 0.0
        for (band in peqBands) {
            if (!band.enabled || !band.gainDb.isFinite() || kotlin.math.abs(band.gainDb) < 0.01f) continue
            val fc = band.centerHz.coerceIn(20, 20000).toDouble()
            val fcLog2 = kotlin.math.ln(fc) / kotlin.math.ln(2.0)
            val octDist = fLog2 - fcLog2
            val q = (if (band.q.isFinite()) band.q else 1.41f).coerceIn(0.30f, 8.0f).toDouble()
            val g = band.gainDb.coerceIn(-12f, 12f).toDouble()
            val contrib = when (band.filterType) {
                PeqFilterType.PEAK -> {
                    val sigma = (0.72 / q).coerceAtLeast(0.09)
                    g * kotlin.math.exp(-0.5 * (octDist / sigma) * (octDist / sigma))
                }
                PeqFilterType.LOW_SHELF -> {
                    val slope = (0.45 / q.coerceIn(0.30, 2.5))
                    g / (1.0 + kotlin.math.exp(octDist / slope))
                }
                PeqFilterType.HIGH_SHELF -> {
                    val slope = (0.45 / q.coerceIn(0.30, 2.5))
                    g / (1.0 + kotlin.math.exp(-octDist / slope))
                }
            }
            if (contrib.isFinite()) sum += contrib
        }
        val finiteSum = if (sum.isFinite()) sum.toFloat().coerceIn(-12f, 12f) else 0f
        return (kotlin.math.round(finiteSum * 10f) / 10f)
    }

    /**
     * Enforces strictly ascending center frequencies (`B1 < B2 < ... < BN`) within `20..20000 Hz`
     * so AI-generated PEQ bands never exhibit inverted adjacent frequencies.
     */
    fun enforceAscendingFrequencies(peqBands: List<PeqBand>): List<PeqBand> {
        if (peqBands.size <= 1) {
            return peqBands.map { b ->
                b.copy(
                    centerHz = b.centerHz.coerceIn(20, 20000),
                    q = (if (b.q.isFinite()) b.q.coerceIn(0.30f, 8.0f) else 1.41f)
                )
            }
        }
        val n = peqBands.size
        val freqs = IntArray(n) { i -> peqBands[i].centerHz.coerceIn(20, 20000) }
        // Forward monotonic pass with perceptual minimum separation
        for (i in 1 until n) {
            val prev = freqs[i - 1]
            val minStep = when {
                prev < 100 -> 8
                prev < 500 -> 20
                prev < 2000 -> 80
                prev < 8000 -> 250
                else -> 400
            }
            val floorHz = (prev + minStep).coerceAtMost(20000 - (n - 1 - i) * 5)
            if (freqs[i] < floorHz) {
                freqs[i] = floorHz
            }
        }
        // Backward safety pass if upper bands reached ceiling
        for (i in n - 2 downTo 0) {
            val next = freqs[i + 1]
            if (freqs[i] >= next) {
                freqs[i] = (next - 5).coerceAtLeast(20 + i)
            }
        }
        return List(n) { i ->
            val b = peqBands[i]
            val safeQ = if (b.q.isFinite()) kotlin.math.round(b.q.coerceIn(0.30f, 8.0f) * 100f) / 100f else 1.41f
            val safeGain = if (b.gainDb.isFinite()) kotlin.math.round(b.gainDb.coerceIn(-12f, 12f) * 10f) / 10f else 0f
            b.copy(
                centerHz = freqs[i].coerceIn(20, 20000),
                gainDb = safeGain,
                q = safeQ
            )
        }
    }

    /**
     * Merges freshly generated AI PEQ bands with per-band manual locks so manually edited bands
     * never snap back while all unlocked bands continue adapting dynamically.
     */
    fun mergeAiPeqWithLocks(
        currentPeq: List<PeqBand>,
        aiPeq: List<PeqBand>,
        lockedIndices: Set<Int>,
        dolbySynergyActive: Boolean = false
    ): List<PeqBand> {
        val orderedAi = enforceAscendingFrequencies(aiPeq)
        if (orderedAi.isEmpty()) return currentPeq
        if (currentPeq.isEmpty() || lockedIndices.isEmpty()) {
            val maxGain = if (dolbySynergyActive) 3.5f else 12.0f
            return orderedAi.map { b ->
                b.copy(gainDb = (kotlin.math.round(b.gainDb.coerceIn(-maxGain, maxGain) * 10f) / 10f))
            }
        }
        val targetCount = maxOf(currentPeq.size, orderedAi.size).coerceAtMost(15)
        val maxGain = if (dolbySynergyActive) 3.5f else 12.0f
        val merged = MutableList(targetCount) { idx ->
            if (idx in lockedIndices && idx < currentPeq.size) {
                currentPeq[idx]
            } else if (idx < orderedAi.size) {
                val aiBand = orderedAi[idx]
                aiBand.copy(
                    gainDb = (kotlin.math.round(aiBand.gainDb.coerceIn(-maxGain, maxGain) * 10f) / 10f)
                )
            } else {
                val existing = currentPeq[idx]
                val sampledGain = evaluatePeqGainAtHz(orderedAi, existing.centerHz.toFloat())
                    .coerceIn(-maxGain, maxGain)
                existing.copy(
                    gainDb = (kotlin.math.round(sampledGain * 10f) / 10f),
                    enabled = kotlin.math.abs(sampledGain) >= 0.15f
                )
            }
        }
        // Keep unlocked spans strictly ascending between adjacent locked anchor frequencies
        // without altering any locked band's manually pinned frequency or gain.
        val freqs = IntArray(targetCount) { i -> merged[i].centerHz.coerceIn(20, 20000) }
        val isLocked = BooleanArray(targetCount) { i -> i in lockedIndices && i < currentPeq.size }
        var segStart = 0
        while (segStart < targetCount) {
            if (isLocked[segStart]) {
                segStart++
                continue
            }
            var segEnd = segStart
            while (segEnd + 1 < targetCount && !isLocked[segEnd + 1]) {
                segEnd++
            }
            val leftAnchorHz = if (segStart > 0) freqs[segStart - 1] else 19
            val rightAnchorHz = if (segEnd + 1 < targetCount) freqs[segEnd + 1] else 20001
            val minStartHz = (leftAnchorHz + 1).coerceAtLeast(20)
            val maxEndHz = (rightAnchorHz - 1).coerceAtMost(20000)
            val segLen = segEnd - segStart + 1
            if (maxEndHz - minStartHz + 1 >= segLen) {
                for (i in segStart..segEnd) {
                    val remAfter = segEnd - i
                    val maxForI = maxEndHz - remAfter
                    val prevHz = if (i == segStart) leftAnchorHz else freqs[i - 1]
                    val desiredStep = if (i == segStart) {
                        1
                    } else {
                        when {
                            prevHz < 100 -> 8
                            prevHz < 500 -> 20
                            prevHz < 2000 -> 80
                            prevHz < 8000 -> 250
                            else -> 400
                        }
                    }
                    val maxUniformStep = ((maxEndHz - prevHz) / (remAfter + 1)).coerceAtLeast(1)
                    val safeStep = minOf(desiredStep, maxUniformStep)
                    val floorHz = maxOf(minStartHz, (prevHz + safeStep).coerceAtMost(maxForI))
                    freqs[i] = freqs[i].coerceIn(floorHz, maxForI)
                }
            }
            segStart = segEnd + 1
        }
        return List(targetCount) { i ->
            if (isLocked[i]) merged[i] else merged[i].copy(centerHz = freqs[i])
        }
    }

    fun peqToBands10(peqBands: List<PeqBand>): List<Float> =
        List(10) { idx -> evaluatePeqGainAtHz(peqBands, BAND_FREQUENCIES[idx].toFloat()) }

    fun peqToBands15(peqBands: List<PeqBand>): List<Float> =
        List(15) { idx -> evaluatePeqGainAtHz(peqBands, BAND_FREQUENCIES_15[idx].toFloat()) }
}

@Immutable
data class PerAppProfileRule(
    val packageName: String,
    val appLabel: String,
    val presetIdOrMode: String, // "ai_auto_eq", preset id, or "master:<id>"
    val displayLabel: String
)

object KnownMediaAppCatalog {
    data class KnownApp(val packageName: String, val appLabel: String, val categoryHint: String)

    val popularApps: List<KnownApp> = listOf(
        KnownApp("com.google.android.youtube", "YouTube", "Video"),
        KnownApp("com.google.android.apps.youtube.music", "YouTube Music", "Music"),
        KnownApp("com.spotify.music", "Spotify", "Music"),
        KnownApp("com.netflix.mediaclient", "Netflix", "Cinema"),
        KnownApp("com.amazon.avod.thirdpartyclient", "Prime Video", "Cinema"),
        KnownApp("com.sec.android.app.music", "Samsung Music", "Music"),
        KnownApp("com.apple.android.music", "Apple Music", "Music"),
        KnownApp("com.jio.media.jiobeats", "JioSaavn", "Music"),
        KnownApp("com.mxtech.videoplayer.ad", "MX Player", "Video"),
        KnownApp("au.com.shiftyjelly.pocketcasts", "Pocket Casts", "Podcasts"),
        KnownApp("tv.twitch.android.app", "Twitch", "Stream"),
        KnownApp("com.pubg.imobile", "BGMI / PUBG", "Gaming"),
        KnownApp("com.dts.freefireth", "Free Fire", "Gaming"),
        KnownApp("com.activision.callofduty.shooter", "Call of Duty Mobile", "Gaming")
    )
}

enum class AudioTarget(val id: String, val label: String, val shortLabel: String, val devCode: Float) {
    AUTO("auto", "Auto-Route", "AUTO", 0.0f),
    PHONE_SPEAKER("phone_speaker", "Phone Speaker", "SPK", -1.0f),
    BLUETOOTH("bluetooth", "Bluetooth", "BT", 1.0f),
    WIRED_USB("wired_usb", "Wired / USB", "USB", 0.5f);

    companion object {
        fun fromId(id: String?): AudioTarget =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class ConnectedOutputKind(
    val id: String,
    val defaultLabel: String,
    val target: AudioTarget
) {
    USB_DAC("usb_dac", "USB-C / USB DAC", AudioTarget.WIRED_USB),
    WIRED_HEADPHONES("wired_headphones", "Wired Headphones / Aux", AudioTarget.WIRED_USB),
    BLUETOOTH_HEADPHONES("bt_headphones", "Bluetooth Headphones", AudioTarget.BLUETOOTH),
    BLUETOOTH_SPEAKER("bt_speaker", "Bluetooth Speaker", AudioTarget.BLUETOOTH),
    PHONE_SPEAKER("phone_speaker", "Phone Internal Speaker", AudioTarget.PHONE_SPEAKER);

    val isBluetoothSpeaker: Boolean
        get() = this == BLUETOOTH_SPEAKER

    val isHeadphonesOrIem: Boolean
        get() = this == BLUETOOTH_HEADPHONES || this == WIRED_HEADPHONES

    val isUsbDacOrWiredAudiophile: Boolean
        get() = this == USB_DAC

    companion object {
        fun fromTargetAndName(target: AudioTarget, deviceName: String): ConnectedOutputKind = when (target) {
            AudioTarget.PHONE_SPEAKER -> PHONE_SPEAKER
            AudioTarget.BLUETOOTH -> if (isBluetoothSpeakerName(deviceName)) BLUETOOTH_SPEAKER else BLUETOOTH_HEADPHONES
            AudioTarget.WIRED_USB -> if (isUsbDacName(deviceName)) USB_DAC else WIRED_HEADPHONES
            AudioTarget.AUTO -> PHONE_SPEAKER
        }

        private val BT_SPEAKER_NAME_REGEX = Regex(
            "(?:^|[^a-z0-9])(bassbox|boult bassbox|partybox|boombox|soundbar|speaker|bt speaker|boat stone|jbl flip|jbl charge|jbl xtreme|jbl go|jbl clip|sony srs|sony ult|tribit|marshall|zebronics|mivi roam|portronics|flip|charge|xtreme|pill|megaboom|wonderboom|roam|move|stanmore|acton|kilburn|emberton|tufton|woburn|homepod|echo|nest audio|motion\\+|soundlink|bus|coach|horn|car audio|car bt|car multimedia|my car|vehicle|head unit|pioneer|kenwood|alpine|jvc|sony xav|blaupunkt|maruti|suzuki|hyundai|tata|mahindra|toyota|honda|kia|ford|bmw|audi|mercedes|smartplay|subwoofer|theater|theatre)(?:[^a-z0-9]|$)|zeb-|srs-|xb[0-9]|\\bcar\\b"
        )
        private val USB_DAC_NAME_REGEX = Regex(
            "usb|dac|dongle|type-c|fiio|questyle|ibasso|shanling|moondrop|chord|dragonfly"
        )

        fun isBluetoothSpeakerName(name: String): Boolean =
            BT_SPEAKER_NAME_REGEX.containsMatchIn(name.lowercase())

        fun isUsbDacName(name: String): Boolean =
            USB_DAC_NAME_REGEX.containsMatchIn(name.lowercase())
    }
}

@Immutable
data class DetectedOutputDevice(
    val target: AudioTarget = AudioTarget.PHONE_SPEAKER,
    val deviceName: String = "Phone Internal Speaker",
    val kind: ConnectedOutputKind = ConnectedOutputKind.PHONE_SPEAKER,
    val rawType: Int = android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    val bluetoothDeviceClass: Int? = null
)

enum class MasterDspMode(val id: Int, val label: String, val subtitle: String) {
    STUDIO_GLUE(0, "Studio Glue", "Cohesive bus compression & analog balance"),
    CLUB_PUNCH(1, "Club Punch", "Deep LFE sub-bass slam & transient impact"),
    CONCERT_HALL_3D(2, "Concert Hall 3D", "Wide venue ambience & smooth reflections"),
    VOCAL_CLARITY(3, "Vocal Clarity", "Speech presence contour & mud cut"),
    REFERENCE_LINEAR(4, "Reference Linear", "Bit-transparent studio mastering response"),
    CINEMA_SURROUND(5, "Cinema Surround", "Theatrical wide envelopment & dynamic LFE"),
    LATE_NIGHT_LOUDNESS(6, "Late-Night Loudness", "Low-volume Fletcher-Munson dynamic lift");

    companion object {
        fun fromId(id: Int): MasterDspMode =
            entries.getOrElse(id.coerceIn(0, entries.lastIndex)) { STUDIO_GLUE }

        fun fromLabel(label: String?): MasterDspMode =
            entries.firstOrNull { it.label.equals(label, ignoreCase = true) } ?: STUDIO_GLUE
    }
}

enum class BetaDspMode(val id: Int, val label: String, val subtitle: String) {
    BINAURAL_HRTF_3D(0, "Binaural HRTF 3D", "Phase-coherent ITD/ILD spatial soundstage"),
    ANALOG_TUBE_WARMTH(1, "Analog Tube Warmth", "Even-order harmonic saturation"),
    VOCAL_AIR_EXCITER(2, "Vocal Air Exciter", "De-harshed 10-16 kHz silky air presence"),
    DYNAMIC_PHASE_BASS(3, "Dynamic Phase Bass", "Mono-anchored <140 Hz sub-bass punch"),
    MICRO_HAAS_360(4, "360 Micro-Haas", "Anti-comb-filtered sub-1.6ms 360 expansion"),
    ADAPTIVE_TRANSIENT_PUNCH(5, "Adaptive Transient Punch", "Crisp drum & attack edge preservation");

    companion object {
        fun fromId(id: Int): BetaDspMode =
            entries.getOrElse(id.coerceIn(0, entries.lastIndex)) { BINAURAL_HRTF_3D }

        fun fromLabel(label: String?): BetaDspMode =
            entries.firstOrNull { it.label.equals(label, ignoreCase = true) } ?: BINAURAL_HRTF_3D
    }
}

enum class MidShiftSensitivity(
    val id: String,
    val label: String,
    val deltaThreshold: Float,
    val cooldownMs: Long
) {
    AUTO_BEAT("Auto-Beat", "Auto-Beat", 0.08f, 1200L),
    SLOW("Slow", "Slow", 0.18f, 3500L),
    NORMAL("Normal", "Normal", 0.10f, 2000L),
    FAST("Fast", "Fast", 0.06f, 1000L);

    companion object {
        fun fromId(id: String?): MidShiftSensitivity =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AUTO_BEAT
    }
}

enum class SpatialRenderMode(val id: String, val label: String) {
    BINAURAL("binaural", "Binaural HRTF"),
    CROSSTALK_CANCEL("crosstalk_cancel", "Speaker XTC Wide"),
    HYBRID_HRTF_XTC("hybrid_hrtf_xtc", "Hybrid HRTF+XTC");

    val usesBinauralHrtf: Boolean
        get() = this == BINAURAL || this == HYBRID_HRTF_XTC

    val usesSpeakerXtc: Boolean
        get() = this == CROSSTALK_CANCEL || this == HYBRID_HRTF_XTC

    companion object {
        fun fromId(id: String?): SpatialRenderMode =
            entries.firstOrNull { it.id == id } ?: BINAURAL
    }
}

enum class MasterOrbitMode(val id: String, val label: String, val subtitle: String) {
    AI_SMART("ai_smart", "AI Choreo", "AI decides when to hold, orbit, 8D sweep, or teleport on drops"),
    ORBIT_360("orbit_360", "360° Orbit", "Continuous all-around 360° surround rotation while playing"),
    FIGURE_8("figure_8", "8D Sweep", "Figure-8 cross-stage 360° immersion while playing"),
    AUDIO_DRIFT("audio_drift", "Beat Drift", "Follows live bass, vocal & treble peaks while playing"),
    STATIC_CENTER("static", "Fixed", "Manual / anchored MASTER center");

    companion object {
        fun fromId(id: String?): MasterOrbitMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AI_SMART
    }
}

enum class SpeakerNode(
    val key: String,
    val fullName: String,
    val ring: Int, // 0 = Master center, 1 = Inner ring, 2 = Outer 360 ring
    val angleDeg: Float,
    val azimuth: Float
) {
    MASTER("MASTER", "Master Audio Bus", 0, 0f, 0f),
    L("L", "Left Main", 1, 180f, -60f),
    R("R", "Right Main", 1, 0f, 60f),
    LR("LR", "Surround Left", 1, 220f, -115f),
    RL("RL", "Surround Right", 1, 320f, 115f),
    C("C", "Center Stage", 2, 270f, 0f),
    FR("FR", "Front Right", 2, 315f, 30f),
    SR("SR", "Side Right", 2, 0f, 90f),
    BR("BR", "Back Right", 2, 45f, 145f),
    SUB("SUB", "Subwoofer LFE", 2, 90f, 0f),
    BL("BL", "Back Left", 2, 135f, -145f),
    SL("SL", "Side Left", 2, 180f, -90f),
    FL("FL", "Front Left", 2, 225f, -30f);

    companion object {
        fun fromKey(key: String): SpeakerNode? = entries.firstOrNull { it.key == key }

        private val cachedDefaultPositions: Map<String, SpeakerCoordinate> = buildMap {
            for (node in SpeakerNode.entries) {
                if (node.ring == 0) {
                    put(node.key, SpeakerCoordinate(0.5f, 0.5f))
                } else {
                    val rad = node.angleDeg * (kotlin.math.PI / 180.0)
                    val r = if (node.ring == 1) 0.22f else 0.40f
                    put(
                        node.key,
                        SpeakerCoordinate(
                            x = (0.5f + r * kotlin.math.cos(rad).toFloat()).coerceIn(0.08f, 0.92f),
                            y = (0.5f + r * kotlin.math.sin(rad).toFloat()).coerceIn(0.08f, 0.92f)
                        )
                    )
                }
            }
        }

        fun defaultNormalizedPositions(): Map<String, SpeakerCoordinate> = cachedDefaultPositions

        val allNodeKeys: List<String> = entries.map { it.key }

        private val cachedDefaultGains: Map<String, Float> = buildMap {
            for (node in SpeakerNode.entries) {
                put(node.key, 1.0f)
            }
        }

        fun defaultNodeGains(): Map<String, Float> = cachedDefaultGains

        private val cachedDefaultPercentages: Map<String, Int> = buildMap {
            for (node in SpeakerNode.entries) {
                put(node.key, 100)
            }
        }

        fun defaultNodePercentages(): Map<String, Int> = cachedDefaultPercentages
    }
}

@Immutable
data class SpeakerCoordinate(
    val x: Float,
    val y: Float
)

enum class DeviceCategory100M(val id: Int, val label: String, val shortTag: String) {
    TWS_EARBUDS(0, "Wireless Earbuds / TWS", "TWS"),
    OVER_EAR_IEM(1, "Over-Ear & IEM", "Over-Ear/IEM"),
    PHONE_SPEAKER(2, "Phone Speaker", "Phone Spk"),
    PARTY_SPEAKER(3, "BT & Party Speaker", "Party Spk"),
    CAR_AUDIO(4, "Car Audio", "Car Audio"),
    BUS_PA_SYSTEM(5, "Bus & PA Hall", "Bus / PA"),
    HOME_THEATER(6, "Home Theater & Studio", "Home/Studio");

    companion object {
        fun fromId(id: Int): DeviceCategory100M =
            entries.getOrElse(id.coerceIn(0, entries.lastIndex)) { TWS_EARBUDS }
    }
}

@Immutable
data class DevicePresetMatch100M(
    val presetId: Int,
    val deviceName: String,
    val brandTag: String,
    val category: DeviceCategory100M,
    val matchTier: Int, // 1 = Exact/Brand+Model, 2 = Brand+Form-Factor, 3 = Category Fallback
    val confidenceScore: Float,
    val bands: List<Float>,
    val preampDb: Float,
    val spatialMode: SpatialRenderMode,
    val spatialWidth: Float,
    val spatialDepth: Float,
    val spatialRoomSize: Float,
    val msImagerWidth: Float,
    val subExciterAmount: Float,
    val multibandGlueAmount: Float,
    val transientPunchAmount: Float,
    val limiterCeilingDb: Float,
    val vocalCenterFocus: Float,
    val deHarshAmount: Float,
    val subMonoCutoffHz: Int,
    val speakerProtection: Boolean,
    val bassBoost: Boolean,
    val vocalClarity: Boolean,
    val trebleAir: Boolean,
    val masterDsp: MasterDspMode,
    val betaDsp: BetaDspMode,
    val flowNodePercentages: List<Int>,
    val tuningSummary: String,
    val searchTimeMs: Float = 0f
) {
    val formattedPresetId: String
        get() = "#${String.format(java.util.Locale.US, "%,d", presetId)}"

    val categoryLabel: String
        get() = category.shortTag
}

enum class SoundSeparationMode(
    val id: String,
    val label: String,
    val tagSummary: String,
    val vocalScale: Float,
    val bassSubScale: Float,
    val instPanScale: Float,
    val airSurroundScale: Float,
    val msWidthScale: Float
) {
    AUTO_AI(
        id = "auto_ai",
        label = "Auto AI",
        tagSummary = "AI Auto-Detects Genre • Vocals -> C • Instruments -> L/R/FL/FR • Percussion -> SUB/BL/BR • Air -> SL/SR",
        vocalScale = 1.00f,
        bassSubScale = 1.00f,
        instPanScale = 1.00f,
        airSurroundScale = 1.00f,
        msWidthScale = 1.00f
    ),
    ELECTRONIC_EDM(
        id = "electronic_edm",
        label = "Electronic / EDM",
        tagSummary = "Sub-Bass & Kick -> SUB/BL/BR • Wide Synth Leads & Pads -> L/R/SL/SR • Vocal Chop -> C",
        vocalScale = 0.88f,
        bassSubScale = 1.24f,
        instPanScale = 1.22f,
        airSurroundScale = 1.26f,
        msWidthScale = 1.12f
    ),
    PAHARI_FOLK(
        id = "pahari_folk",
        label = "Pahari / Folk",
        tagSummary = "Lead Vocal -> C • Bansuri Flute & Strings -> FL/FR/L/R • Dhol/Dholak -> SUB/BL/BR",
        vocalScale = 1.16f,
        bassSubScale = 1.12f,
        instPanScale = 1.18f,
        airSurroundScale = 1.10f,
        msWidthScale = 1.06f
    ),
    HIP_HOP_POP(
        id = "hip_hop_pop",
        label = "Hip-Hop / Pop",
        tagSummary = "808 Sub & Kick -> SUB • Lead Vocal/Rap -> C (High Focus) • Ad-Libs & Hi-Hats -> FL/FR/SL/SR",
        vocalScale = 1.26f,
        bassSubScale = 1.28f,
        instPanScale = 0.94f,
        airSurroundScale = 1.14f,
        msWidthScale = 1.04f
    ),
    ROCK_LIVE(
        id = "rock_live",
        label = "Rock / Live",
        tagSummary = "Lead Vocal & Snare -> C • Rhythm/Lead Guitars -> L/R/FL/FR • Kick & Bass Guitar -> SUB/BL/BR • Crowd -> SL/SR",
        vocalScale = 1.08f,
        bassSubScale = 1.10f,
        instPanScale = 1.30f,
        airSurroundScale = 1.12f,
        msWidthScale = 1.09f
    ),
    CINEMA_SPATIAL(
        id = "cinema_spatial",
        label = "Cinema / Spatial",
        tagSummary = "Dialogue -> C • Ambient Score & Foley -> SL/SR/LR/RL • LFE Effects -> SUB",
        vocalScale = 1.22f,
        bassSubScale = 1.18f,
        instPanScale = 1.05f,
        airSurroundScale = 1.32f,
        msWidthScale = 1.14f
    );

    fun directionalNodePercentages(): Map<String, Int> = when (this) {
        AUTO_AI -> mapOf(
            "C" to 92, "FL" to 88, "FR" to 88, "L" to 84, "R" to 84,
            "SL" to 78, "SR" to 78, "LR" to 72, "RL" to 72, "BL" to 80, "BR" to 80, "SUB" to 88, "MASTER" to 100
        )
        PAHARI_FOLK -> mapOf(
            "C" to 96, "FL" to 90, "FR" to 90, "L" to 84, "R" to 84,
            "SL" to 82, "SR" to 82, "LR" to 74, "RL" to 74, "BL" to 86, "BR" to 86, "SUB" to 90, "MASTER" to 100
        )
        ELECTRONIC_EDM -> mapOf(
            "C" to 78, "FL" to 86, "FR" to 86, "L" to 94, "R" to 94,
            "SL" to 92, "SR" to 92, "LR" to 84, "RL" to 84, "BL" to 90, "BR" to 90, "SUB" to 98, "MASTER" to 100
        )
        HIP_HOP_POP -> mapOf(
            "C" to 96, "FL" to 84, "FR" to 84, "L" to 76, "R" to 76,
            "SL" to 82, "SR" to 82, "LR" to 72, "RL" to 72, "BL" to 90, "BR" to 90, "SUB" to 99, "MASTER" to 100
        )
        ROCK_LIVE -> mapOf(
            "C" to 89, "FL" to 95, "FR" to 95, "L" to 96, "R" to 96,
            "SL" to 80, "SR" to 80, "LR" to 76, "RL" to 76, "BL" to 86, "BR" to 86, "SUB" to 88, "MASTER" to 100
        )
        CINEMA_SPATIAL -> mapOf(
            "C" to 97, "FL" to 86, "FR" to 86, "L" to 82, "R" to 82,
            "SL" to 95, "SR" to 95, "LR" to 93, "RL" to 93, "BL" to 86, "BR" to 86, "SUB" to 94, "MASTER" to 100
        )
    }

    companion object {
        fun fromId(id: String?): SoundSeparationMode =
            entries.firstOrNull {
                it.id.equals(id, ignoreCase = true) || it.label.equals(id, ignoreCase = true)
            } ?: AUTO_AI
    }
}

@Immutable
data class DeviceProfile(
    val profileName: String = "Smart Auto-Routing",
    val bands: List<Float> = listOf(2.2f, 2.4f, 1.2f, 0.2f, -0.3f, 0.6f, 1.4f, 1.6f, 1.0f, 1.4f),
    val preampDb: Float = -0.6f, // Clamped -2.0..0.0 dB by default for zero volume drop
    val bassBoost: Boolean = false,
    val vocalClarity: Boolean = false,
    val trebleAir: Boolean = false,
    val speakerProtection: Boolean = true,
    // 3D Spatial Soundstage (AI can tune when AI Access = ON & not manually locked; 100% manual when locked or AI Access = OFF)
    val spatializerEnabled: Boolean = true,
    val spatialWidth: Float = 1.18f, // 0.5x .. 2.0x
    val spatialDepth: Float = 0.48f, // 0.0 .. 1.0
    val spatialRoomSize: Float = 0.26f, // 0.0 .. 1.0 (clamped against comb-filtering)
    val spatialMode: SpatialRenderMode = SpatialRenderMode.BINAURAL,
    // 1M Stereo Pre-Layout & 360° Acoustic De-Harshing / Phase Coherence
    val stereoLayoutName: String = "1M Stereo: Holographic Reference",
    val stereoVocalCenterFocus: Float = 0.68f, // 0.0 .. 1.0 vocal center lock
    val subMonoCutoffHz: Int = 140, // 120 .. 150 Hz phase-coherent mono sub-bass anchor
    val spatialDeHarshAmount: Float = 0.60f, // 0.0 .. 1.0 upper-mid/presence de-harshing filter
    // 7 Master DSP & 6 Beta DSP selectors
    val masterDsp: MasterDspMode = MasterDspMode.STUDIO_GLUE,
    val betaDsp: BetaDspMode = BetaDspMode.BINAURAL_HRTF_3D,
    // Industry DSP Panel
    val msImagerEnabled: Boolean = true,
    val msImagerWidth: Float = 1.00f, // 0.6x .. 1.5x (default 1.0x, mono < 140 Hz)
    val subExciterEnabled: Boolean = true,
    val subExciterAmount: Float = 0.70f, // 0.0 .. 1.0
    val multibandGlueEnabled: Boolean = true,
    val multibandGlueAmount: Float = 0.60f, // 0.0 .. 1.0
    val transientPunchAmount: Float = 0.60f, // 0.0 .. 1.0
    val truePeakLimiterEnabled: Boolean = true,
    val limiterCeilingDb: Float = -0.5f, // -0.5 dBTP
    // Pro Balance & [CUSTOM ROUTE] + 360° Speaker Coordinates, Per-Node Gains & Live % Allocation (0..100%)
    // (AI-tunable when [FLOW] AI Access is ON; immediately locks to 100% Manual on user drag/tap)
    val lrBalance: Float = 0.0f, // -1.0 (Left) .. 0.0 (Center) .. +1.0 (Right)
    val customRoute: List<String> = SpeakerNode.allNodeKeys,
    val speakerPositions: Map<String, SpeakerCoordinate> = SpeakerNode.defaultNormalizedPositions(),
    val speakerNodeGains: Map<String, Float> = SpeakerNode.defaultNodeGains(),
    val speakerNodePercentages: Map<String, Int> = SpeakerNode.defaultNodePercentages(),
    val microHaasDelayMs: Float = 0.68f,
    val phoneManifold5MPresetId: Int? = null,
    val eqMode: EqMode = EqMode.TEN_BAND,
    val bands15: List<Float> = EqBandHelper.resample10To15(bands),
    val peqBands: List<PeqBand> = EqBandHelper.defaultPeqBandsFrom(bands),
    val soundSeparationEnabled: Boolean = true,
    val soundSeparationMode: SoundSeparationMode = SoundSeparationMode.AUTO_AI,
    val resolvedAutoSeparationMode: SoundSeparationMode = SoundSeparationMode.PAHARI_FOLK,
    val soundSeparationStrength: Float = 1.0f
) {
    val effectiveSoundSeparationMode: SoundSeparationMode
        get() = if (soundSeparationMode == SoundSeparationMode.AUTO_AI) {
            if (resolvedAutoSeparationMode == SoundSeparationMode.AUTO_AI) {
                SoundSeparationMode.PAHARI_FOLK
            } else {
                resolvedAutoSeparationMode
            }
        } else {
            soundSeparationMode
        }
    companion object {
        fun defaultFor(target: AudioTarget): DeviceProfile = when (target) {
            AudioTarget.PHONE_SPEAKER -> DeviceProfile(
                profileName = "Phone Speaker Calibration",
                bands = listOf(2.8f, 2.2f, 2.0f, 0.2f, -0.5f, 0.8f, 1.4f, 1.2f, 1.5f, 1.6f),
                preampDb = -0.8f,
                speakerProtection = true,
                spatializerEnabled = true,
                spatialWidth = 1.30f,
                spatialDepth = 0.54f,
                spatialRoomSize = 0.24f,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                stereoLayoutName = "5M Phone-360: Speaker XTC Natural",
                stereoVocalCenterFocus = 0.78f,
                subMonoCutoffHz = 138,
                spatialDeHarshAmount = 0.62f,
                msImagerWidth = 1.20f,
                subExciterEnabled = true,
                subExciterAmount = 0.54f,
                multibandGlueEnabled = true,
                multibandGlueAmount = 0.48f,
                masterDsp = MasterDspMode.STUDIO_GLUE,
                betaDsp = BetaDspMode.BINAURAL_HRTF_3D
            )
            AudioTarget.BLUETOOTH -> DeviceProfile(
                profileName = "Harman BT / BassBox Q60",
                bands = listOf(5.8f, 4.9f, 2.7f, 0.5f, -0.8f, 0.6f, 1.6f, 2.2f, 1.6f, 1.2f),
                preampDb = -1.6f,
                bassBoost = true,
                speakerProtection = false,
                spatializerEnabled = true,
                spatialWidth = 1.22f,
                spatialDepth = 0.48f,
                spatialRoomSize = 0.28f,
                spatialMode = SpatialRenderMode.BINAURAL,
                stereoLayoutName = "1M Stereo: Binaural Velour 360",
                stereoVocalCenterFocus = 0.66f,
                subMonoCutoffHz = 140,
                spatialDeHarshAmount = 0.62f,
                msImagerWidth = 1.00f,
                masterDsp = MasterDspMode.CLUB_PUNCH,
                betaDsp = BetaDspMode.BINAURAL_HRTF_3D
            )
            AudioTarget.WIRED_USB -> DeviceProfile(
                profileName = "Wired / USB Studio Linear",
                bands = listOf(0.6f, 0.3f, 0.2f, 0.0f, 0.0f, -0.1f, -0.2f, -0.2f, -0.2f, -0.4f),
                preampDb = -0.2f,
                speakerProtection = false,
                spatializerEnabled = true,
                spatialWidth = 1.14f,
                spatialDepth = 0.42f,
                spatialRoomSize = 0.22f,
                spatialMode = SpatialRenderMode.BINAURAL,
                stereoLayoutName = "1M Stereo: Studio Reference Stage",
                stereoVocalCenterFocus = 0.70f,
                subMonoCutoffHz = 135,
                spatialDeHarshAmount = 0.50f,
                msImagerWidth = 1.00f,
                masterDsp = MasterDspMode.REFERENCE_LINEAR,
                betaDsp = BetaDspMode.BINAURAL_HRTF_3D
            )
            AudioTarget.AUTO -> DeviceProfile(
                profileName = "Smart Auto-Routing",
                bands = listOf(2.2f, 2.4f, 1.2f, 0.2f, -0.3f, 0.6f, 1.4f, 1.6f, 1.0f, 1.4f),
                preampDb = -0.6f,
                speakerProtection = true,
                spatializerEnabled = true,
                spatialWidth = 1.18f,
                spatialDepth = 0.45f,
                spatialRoomSize = 0.25f,
                spatialMode = SpatialRenderMode.BINAURAL,
                stereoLayoutName = "1M Stereo: Holographic Reference",
                stereoVocalCenterFocus = 0.68f,
                subMonoCutoffHz = 140,
                spatialDeHarshAmount = 0.60f,
                msImagerWidth = 1.00f,
                masterDsp = MasterDspMode.STUDIO_GLUE,
                betaDsp = BetaDspMode.BINAURAL_HRTF_3D
            )
        }

        fun defaultForKind(
            kind: ConnectedOutputKind,
            deviceName: String = kind.defaultLabel
        ): DeviceProfile = when (kind) {
            ConnectedOutputKind.PHONE_SPEAKER -> defaultFor(AudioTarget.PHONE_SPEAKER).copy(
                profileName = "Phone Speaker 5M Calibration",
                speakerProtection = true,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                subMonoCutoffHz = 138,
                phoneManifold5MPresetId = 0
            )
            ConnectedOutputKind.BLUETOOTH_HEADPHONES -> {
                val b = listOf(4.2f, 3.6f, 1.8f, 0.2f, -0.6f, 0.8f, 1.8f, 2.4f, 1.8f, 1.6f)
                defaultFor(AudioTarget.BLUETOOTH).copy(
                    profileName = "${deviceName.ifBlank { "BT Headphones" }} Binaural 360",
                    bands = b,
                    bands15 = EqBandHelper.resample10To15(b),
                    peqBands = EqBandHelper.defaultPeqBandsFrom(b),
                    preampDb = -1.2f,
                    bassBoost = true,
                    speakerProtection = false,
                    spatialMode = SpatialRenderMode.BINAURAL,
                    spatialWidth = 1.26f,
                    spatialDepth = 0.50f,
                    spatialRoomSize = 0.26f,
                    msImagerWidth = 1.16f,
                    subExciterEnabled = true,
                    subExciterAmount = 0.46f,
                    multibandGlueEnabled = true,
                    multibandGlueAmount = 0.54f,
                    transientPunchAmount = 0.56f,
                    truePeakLimiterEnabled = true,
                    limiterCeilingDb = -0.5f,
                    masterDsp = MasterDspMode.STUDIO_GLUE,
                    betaDsp = BetaDspMode.BINAURAL_HRTF_3D
                )
            }
            ConnectedOutputKind.BLUETOOTH_SPEAKER -> {
                val b = listOf(2.8f, 3.0f, 1.8f, 0.3f, -0.6f, 0.8f, 1.8f, 2.4f, 1.8f, 1.5f)
                defaultFor(AudioTarget.BLUETOOTH).copy(
                    profileName = "${deviceName.ifBlank { "BT Speaker" }} XTC Punch",
                    bands = b,
                    bands15 = EqBandHelper.resample10To15(b),
                    peqBands = EqBandHelper.defaultPeqBandsFrom(b),
                    preampDb = -1.6f,
                    bassBoost = false,
                    speakerProtection = false,
                    spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
                    spatialWidth = 1.32f,
                    spatialDepth = 0.54f,
                    spatialRoomSize = 0.26f,
                    stereoLayoutName = "1M Stereo: Speaker XTC Natural",
                    subMonoCutoffHz = 140,
                    msImagerWidth = 1.24f,
                    subExciterEnabled = true,
                    subExciterAmount = 0.45f,
                    multibandGlueEnabled = true,
                    multibandGlueAmount = 0.52f,
                    transientPunchAmount = 0.62f,
                    truePeakLimiterEnabled = true,
                    limiterCeilingDb = -0.5f,
                    masterDsp = MasterDspMode.CONCERT_HALL_3D,
                    betaDsp = BetaDspMode.MICRO_HAAS_360
                )
            }
            ConnectedOutputKind.WIRED_HEADPHONES -> {
                val b = listOf(2.4f, 2.0f, 1.0f, 0.0f, -0.4f, 0.6f, 1.4f, 1.8f, 1.4f, 1.2f)
                defaultFor(AudioTarget.WIRED_USB).copy(
                    profileName = "${deviceName.ifBlank { "Wired Headphones" }} Binaural Stage",
                    bands = b,
                    bands15 = EqBandHelper.resample10To15(b),
                    peqBands = EqBandHelper.defaultPeqBandsFrom(b),
                    preampDb = -0.8f,
                    bassBoost = false,
                    speakerProtection = false,
                    spatialMode = SpatialRenderMode.BINAURAL,
                    spatialWidth = 1.24f,
                    spatialDepth = 0.46f,
                    spatialRoomSize = 0.24f,
                    msImagerWidth = 1.14f,
                    subExciterEnabled = true,
                    subExciterAmount = 0.42f,
                    multibandGlueEnabled = true,
                    multibandGlueAmount = 0.48f,
                    transientPunchAmount = 0.54f,
                    truePeakLimiterEnabled = true,
                    limiterCeilingDb = -0.5f,
                    masterDsp = MasterDspMode.STUDIO_GLUE,
                    betaDsp = BetaDspMode.BINAURAL_HRTF_3D
                )
            }
            ConnectedOutputKind.USB_DAC -> {
                val b = listOf(1.2f, 0.9f, 0.4f, 0.0f, -0.2f, 0.2f, 0.6f, 0.8f, 0.6f, 0.4f)
                defaultFor(AudioTarget.WIRED_USB).copy(
                    profileName = "${deviceName.ifBlank { "USB DAC" }} Harman Reference",
                    bands = b,
                    bands15 = EqBandHelper.resample10To15(b),
                    peqBands = EqBandHelper.defaultPeqBandsFrom(b),
                    preampDb = -0.4f,
                    bassBoost = false,
                    speakerProtection = false,
                    spatialMode = SpatialRenderMode.BINAURAL,
                    spatialWidth = 1.12f,
                    spatialDepth = 0.34f,
                    spatialRoomSize = 0.14f,
                    msImagerWidth = 1.04f,
                    subExciterEnabled = true,
                    subExciterAmount = 0.34f,
                    multibandGlueEnabled = true,
                    multibandGlueAmount = 0.44f,
                    transientPunchAmount = 0.48f,
                    truePeakLimiterEnabled = true,
                    limiterCeilingDb = -0.5f,
                    masterDsp = MasterDspMode.STUDIO_GLUE,
                    betaDsp = BetaDspMode.BINAURAL_HRTF_3D
                )
            }
        }
    }
}

@Immutable
data class StudioPreset(
    val id: String,
    val title: String,
    val subtitle: String,
    val category: String,
    val bands: List<Float>,
    val preampDb: Float,
    val bassBoost: Boolean = false,
    val vocalClarity: Boolean = false,
    val trebleAir: Boolean = false,
    val speakerProtection: Boolean = true,
    val masterDsp: MasterDspMode = MasterDspMode.STUDIO_GLUE,
    val betaDsp: BetaDspMode = BetaDspMode.BINAURAL_HRTF_3D,
    val isUserPreset: Boolean = false,
    val spatialMode: SpatialRenderMode? = SpatialRenderMode.BINAURAL,
    val spatialWidth: Float? = 1.18f,
    val spatialDepth: Float? = 0.44f,
    val spatialRoomSize: Float? = 0.22f,
    val msImagerWidth: Float? = 1.14f,
    val stereoVocalCenterFocus: Float? = 0.70f,
    val stereoLayoutName: String? = "1M Stereo: Smart Auto Stage",
    val soundSeparationMode: SoundSeparationMode = SoundSeparationMode.AUTO_AI,
    val subExciterAmount: Float = 0.45f,
    val multibandGlueAmount: Float = 0.50f,
    val transientPunchAmount: Float = 0.52f,
    val limiterCeilingDb: Float = -0.5f,
    val eqMode: EqMode? = null,
    val bands15: List<Float>? = EqBandHelper.resample10To15(bands),
    val peqBands: List<PeqBand>? = EqBandHelper.defaultPeqBandsFrom(bands)
) {
    val effectiveBands15: List<Float>
        get() = bands15?.takeIf { it.size == 15 } ?: EqBandHelper.resample10To15(bands)

    val effectivePeqBands: List<PeqBand>
        get() = peqBands?.takeIf { it.size >= 10 }?.sortedBy { it.centerHz }
            ?: EqBandHelper.defaultPeqBandsFrom(bands)
}

@Immutable
data class MediaTrackInfo(
    val title: String = "",
    val artist: String = "",
    val packageName: String = "",
    val isPlaying: Boolean = false,
    val genre: String = "",
    val album: String = ""
) {
    val displayTitle: String
        get() = when {
            artist.isNotBlank() && title.isNotBlank() -> "$artist - $title"
            title.isNotBlank() -> title
            else -> ""
        }

    /**
     * Unified Genre-First metadata string combining explicit MediaSession genre tag,
     * album/playlist/channel subtitle, artist, and track title from YouTube, YouTube Music,
     * Spotify, Apple Music, SoundCloud, and other streaming apps.
     */
    val genreFirstMetaText: String
        get() = buildString {
            if (genre.isNotBlank()) append(genre).append(" • ")
            if (artist.isNotBlank()) append(artist).append(" - ")
            if (title.isNotBlank()) append(title)
            if (album.isNotBlank()) append(" (").append(album).append(')')
        }.trim()
}

enum class DspSource(val id: String, val label: String) {
    INDUSTRY_DSP("INDUSTRY_DSP", "Industry DSP"),
    BANK_11M("BANK_11M", "11M Bank"),
    STEREO_1M("STEREO_1M", "1M Stereo Bank"),
    USER_PRESET("USER_PRESET", "User Preset");

    companion object {
        fun fromId(id: String?): DspSource =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: INDUSTRY_DSP
    }
}

enum class AppTab(val label: String) {
    EQ("EQ"),
    DSP("DSP"),
    FLOW("FLOW"),
    PRO("PRO")
}

@Immutable
data class AudioEngineDiagnosticSnapshot(
    val sdkInt: Int = android.os.Build.VERSION.SDK_INT,
    val dynamicsProcessingApiSupported: Boolean = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P,
    val dynamicsProcessingHalSupported: Boolean = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P,
    val vendorHalFallbackOccurred: Boolean = false,
    val isAttached: Boolean = false,
    val usingLegacyFallback: Boolean = false,
    val legacyEqualizerActive: Boolean = false,
    val legacyBassBoostActive: Boolean = false,
    val legacyVirtualizerActive: Boolean = false,
    val legacyLoudnessActive: Boolean = false,
    val activeAudioSessionId: Int = 0,
    val oemControlLost: Boolean = false,
    val engineModeLabel: String = "DynamicsProcessing HAL",
    val dolbyAtmosDetected: Boolean = false,
    val dolbyAtmosDescriptorName: String = "None",
    val cooperativePriority: Int = 0
) {
    val activeEngineTitle: String
        get() = when {
            !isAttached && dynamicsProcessingApiSupported && !vendorHalFallbackOccurred ->
                "DynamicsProcessing (API ${sdkInt} Ready)"
            !isAttached ->
                "Legacy AudioEffect Stack (Standby)"
            usingLegacyFallback && vendorHalFallbackOccurred ->
                "Legacy Equalizer (Vendor HAL Fallback)"
            usingLegacyFallback ->
                "Legacy Equalizer (API 26–27 Mode)"
            else ->
                "DynamicsProcessing Hardware HAL"
        }

    val sessionBindingLabel: String
        get() = if (activeAudioSessionId == 0) {
            "Global Output Mix (Session #0)"
        } else {
            "Per-App Media Session (Session #$activeAudioSessionId)"
        }
}

@Immutable
data class StudioEqUiState(
    val selectedTab: AppTab = AppTab.EQ,
    val activeTarget: AudioTarget = AudioTarget.AUTO,
    val liveDetectedTarget: AudioTarget = AudioTarget.PHONE_SPEAKER,
    val liveDeviceName: String = "Phone Internal Speaker",
    val liveOutputKind: ConnectedOutputKind = ConnectedOutputKind.PHONE_SPEAKER,
    val hasBluetoothConnectPermission: Boolean = true,
    val profile: DeviceProfile = DeviceProfile.defaultFor(AudioTarget.AUTO),
    val autoRouteMode: Boolean = true, // Reflects active [FLOW] AI positioning (false when Manual or locked)
    val aiAccessEnabled: Boolean = true, // Master AI Access switch in Pro Settings
    // Individual per-section & per-mode AI Access switches (all honor Master AI Access)
    val aiPresetsEnabled: Boolean = true,
    val aiMasterDspEnabled: Boolean = true,
    val aiIndustryRackEnabled: Boolean = true,
    val aiBetaDspEnabled: Boolean = true,
    val aiSpatial3dEnabled: Boolean = true,
    val aiFlowMapEnabled: Boolean = true,
    val aiTenBandEnabled: Boolean = true, // AI ON/OFF button on 10-Band EQ
    val aiFifteenBandEnabled: Boolean = true, // AI ON/OFF button on 15-Band EQ
    val aiPeqEnabled: Boolean = true, // AI ON/OFF button on Parametric PEQ
    val aiEnhancersEnabled: Boolean = true, // AI ON/OFF toggle on Preamp & Quick Enhancers
    val aiSoundSeparationEnabled: Boolean = true, // AI ON/OFF toggle on Sound Separation Engine
    val aiSoundSeparationStrengthEnabled: Boolean = true, // Independent AI ON/OFF toggle for Separation Strength
    val aiLrBalanceEnabled: Boolean = true,
    val aiMsImagerEnabled: Boolean = true,
    val aiSubExciterEnabled: Boolean = true,
    val aiMultibandGlueEnabled: Boolean = true,
    val aiTruePeakLimiterEnabled: Boolean = true,
    val aiOrbitSpeedEnabled: Boolean = true,
    val aiOrbitRadiusEnabled: Boolean = true,
    val flowAiMode: Boolean = true, // AI / Manual mode switch directly on [FLOW] Speaker Map
    val soundSeparationEnabled: Boolean = true, // Multi-Band Sound Separation (Spatial Split) inside [FLOW]
    val soundSeparationMode: SoundSeparationMode = SoundSeparationMode.AUTO_AI,
    val effectiveSoundSeparationMode: SoundSeparationMode = SoundSeparationMode.PAHARI_FOLK,
    val userOverrodeSoundSeparationMode: Boolean = false,
    val soundSeparationStrength: Float = 1.0f,
    val userOverrodeSoundSeparationStrength: Boolean = false,
    val activeMusicGenreLabel: String = "Multi-Genre AI",
    val dspSource: DspSource = DspSource.INDUSTRY_DSP,
    val activeMatchedPresetTitle: String? = null,
    val aiMatchReason: String = "",
    val aiMatchConfidence: Float = 0.0f,
    val aiEvaluatedPresetCount: Int = 236,
    val smartAutoActive: Boolean = false,
    val judgeConfidenceScore: Float = 0.0f,
    val spatialJudgeScore: Float = 94.0f,
    val spatialJudgeSummary: String = "360° Spatial Judge AI Ready (Mono <140Hz • De-Harsh Active)",
    val phoneManifold5MActive: Boolean = false,
    val phoneManifold5MSummary: String = "5M Phone-360 Acoustic Manifold Standby (< 1 MB MMap)",
    val bypass: Boolean = false,
    val aiAutoEqEnabled: Boolean = true, // Live Smart Audio Tracking continuously active when AI Access is ON
    val autoTuneEnabled: Boolean = true,
    // Per-section & Per-processor Manual Override Locks (Zero Snap-Back until unlocked)
    val userOverrodePresets: Boolean = false,
    val userOverrodeTenBand: Boolean = false,
    val userOverrodeFifteenBand: Boolean = false,
    val userOverrodePeq: Boolean = false,
    val userOverrodeEnhancers: Boolean = false,
    val userOverrodeMasterDsp: Boolean = false,
    val userOverrodeIndustryRack: Boolean = false,
    val userOverrodeMsImager: Boolean = false,
    val userOverrodeSubExciter: Boolean = false,
    val userOverrodeMultibandGlue: Boolean = false,
    val userOverrodeTruePeakLimiter: Boolean = false,
    val userOverrodeLrBalance: Boolean = false,
    val userOverrodeBetaDsp: Boolean = false,
    val userOverrodeSpatial: Boolean = false,
    val userOverrodeStereoLayout: Boolean = false,
    val userOverrodeFlowMap: Boolean = false,
    val userOverrodeOrbitSpeed: Boolean = false,
    val userOverrodeOrbitRadius: Boolean = false,
    val lockedFlowNodes: Set<String> = emptySet(),
    val userLockedPeqBands: Set<Int> = emptySet(),
    val userLockedBands10: Set<Int> = emptySet(),
    val userLockedBands15: Set<Int> = emptySet(),
    val userLockedPreamp: Boolean = false,
    // Pin-ON ("Build Around It") enhancer flags: when user turns a toggle ON, AI keeps it ON & adapts around it
    val userPinnedBassBoost: Boolean = false,
    val userPinnedVocalClarity: Boolean = false,
    val userPinnedTrebleAir: Boolean = false,
    val userPinnedSpeakerProtection: Boolean = false,
    val currentTrack: MediaTrackInfo = MediaTrackInfo(),
    val aiStatusText: String = "Smart Audio Tracking Active — Triple-AI & 360° Judge Ready",
    val lastBankSearchMs: Float = 0.0f,
    val coreDspLookupUs: Float = 0.0f,
    val coreDspMappedBytes: Int = 0,
    val bankRecordCount: Int = 65536,
    val eqLutRecordCount: Int = 16384,
    val stereoPreLayoutRecordCount: Int = 32768,
    val clippingGuard: Boolean = true,
    val midShiftSensitivity: MidShiftSensitivity = MidShiftSensitivity.AUTO_BEAT,
    val userOverrodeMidShift: Boolean = false,
    val estimatedBpm: Float = 100f,
    val liveRmsEnergy: Float = 0.5f,
    val lastShiftRampMs: Int = 350,
    val dolbyAtmosSynergyAuto: Boolean = false,
    val dolbySynergyAutoEngaged: Boolean = false,
    val dolbyAtmosDetected: Boolean = false,
    val dolbyAtmosName: String = "",
    val darkTheme: Boolean = true,
    val isServiceRunning: Boolean = false,
    val isHardwareDspAttached: Boolean = false,
    val dspEngineModeLabel: String = "DynamicsProcessing HAL",
    val activeAudioSessionId: Int = 0,
    val oemControlLost: Boolean = false,
    val engineDiagnostics: AudioEngineDiagnosticSnapshot = AudioEngineDiagnosticSnapshot(),
    val isLowRamDevice: Boolean = false,
    val isIgnoringBatteryOptimizations: Boolean = false,
    val isAudioActive: Boolean = false,
    val isScreenInteractive: Boolean = true,
    val hasRecordAudioPermission: Boolean = false,
    val hasNotificationListenerAccess: Boolean = false,
    val hasPostNotificationsPermission: Boolean = true,
    val loudnessMatchedBypass: Boolean = true,
    val showRtaOverlay: Boolean = true,
    val perAppAutoProfilesEnabled: Boolean = true,
    val perAppProfileRules: List<PerAppProfileRule> = emptyList(),
    val activePerAppRuleLabel: String? = null,
    val observedMediaPackages: List<String> = emptyList(),
    val masterPeakDb: Float = -75f,
    val speakerLevels: List<Float> = List(SpeakerNode.entries.size) { 0f },
    val speakerDbs: List<Float> = List(SpeakerNode.entries.size) { -75f },
    val acousticFocusPoint: SpeakerCoordinate = SpeakerCoordinate(0.5f, 0.5f),
    val master360OrbitEnabled: Boolean = true,
    val masterOrbitMode: MasterOrbitMode = MasterOrbitMode.AI_SMART,
    val masterOrbitSpeed: Float = 0.55f,
    val masterOrbitRadius: Float = 0.24f,
    val liveMasterPosition: SpeakerCoordinate = SpeakerCoordinate(0.5f, 0.5f),
    val liveMasterAzimuthDeg: Float = 0f,
    val masterMotionDirective: String = "PAUSED • WAITING FOR MUSIC",
    val masterAiEffectivePattern: MasterOrbitMode = MasterOrbitMode.ORBIT_360,
    val masterTeleportNonce: Long = 0L,
    val masterTeleportOrigin: SpeakerCoordinate? = null,
    val userPresets: List<StudioPreset> = emptyList(),
    val presetOrderIds: List<String> = emptyList(),
    val hiddenBuiltInPresetIds: Set<String> = emptySet(),
    val deviceSearchQuery: String = "",
    val deviceSearchResults: List<DevicePresetMatch100M> = emptyList(),
    val deviceSearchDurationMs: Float = 0f,
    val matched100MBadge: String? = null,
    val matched100MPresetId: Int? = null,
    val matched100MCategory: DeviceCategory100M? = null,
    val activeDeviceCategoryLabel: String = "Phone Speaker",
    val activeDeviceTypeManualOverride: Boolean = false,
    val manualDeviceTypeOverrides: Map<String, DeviceCategory100M> = emptyMap(),
    val learnedTasteSampleCount: Int = 0,
    val learnedTasteDeviceLabel: String = "Phone Internal Speaker",
    val estimatedRamMb: Float = 0f,
    val snackbarMessage: String? = null,
    val byokProviderId: String = "gemini",
    val byokMaskedKey: String = "",
    val byokModelName: String = "gemini-2.5-flash",
    val byokEndpointUrl: String = "",
    val hasByokApiKey: Boolean = false
) {
    val isDolbySynergyActive: Boolean
        get() = dolbyAtmosSynergyAuto
    /**
     * Unified, user-ordered list of all visible `INDUSTRY & USER PRESETS` (excluding the
     * dedicated `auto` Smart Auto banner card and any hidden built-in presets).
     */
    fun orderedVisiblePresets(): List<StudioPreset> {
        val visibleBuiltIns = IndustryPresetCatalog.builtInPresets.filter {
            it.id != "auto" && !hiddenBuiltInPresetIds.contains(it.id)
        }
        val byId = LinkedHashMap<String, StudioPreset>(userPresets.size + visibleBuiltIns.size)
        for (p in userPresets) byId[p.id] = p
        for (p in visibleBuiltIns) byId.putIfAbsent(p.id, p)

        if (presetOrderIds.isEmpty()) return byId.values.toList()

        val result = ArrayList<StudioPreset>(byId.size)
        val seen = HashSet<String>(byId.size)
        for (id in presetOrderIds) {
            val preset = byId[id]
            if (preset != null && seen.add(id)) {
                result.add(preset)
            }
        }
        // Place any newly saved user presets not yet in presetOrderIds at the front,
        // and any unindexed built-ins at the end.
        val unindexedUser = userPresets.filter { seen.add(it.id) }
        val unindexedBuiltIn = visibleBuiltIns.filter { seen.add(it.id) }
        return unindexedUser + result + unindexedBuiltIn
    }
}

object IndustryPresetCatalog {
    val builtInPresets: List<StudioPreset> = listOf(
        StudioPreset(
            id = "auto",
            title = "Smart Auto-Routing",
            subtitle = "Active AI track + device + 1M stereo + 360° match",
            category = "Industry",
            bands = listOf(3.5f, 4.2f, 2.0f, -1.5f, -2.8f, 1.2f, 3.2f, 2.1f, -1.6f, 2.2f),
            preampDb = -1.2f,
            speakerProtection = true,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.20f,
            spatialDepth = 0.45f,
            spatialRoomSize = 0.24f,
            msImagerWidth = 1.15f,
            stereoVocalCenterFocus = 0.68f,
            stereoLayoutName = "1M Stereo: Smart Auto Stage"
        ),
        StudioPreset(
            id = "atmos_3d",
            title = "Atmos Ultra 3D",
            subtitle = "De-harshed binaural spatial soundstage",
            category = "Industry",
            bands = listOf(3.8f, 4.5f, 2.0f, -1.5f, -2.6f, 1.2f, 2.8f, 1.9f, -1.4f, 2.3f),
            preampDb = -1.4f,
            speakerProtection = true,
            masterDsp = MasterDspMode.CONCERT_HALL_3D,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.32f,
            spatialDepth = 0.56f,
            spatialRoomSize = 0.30f,
            msImagerWidth = 1.24f,
            stereoVocalCenterFocus = 0.64f,
            stereoLayoutName = "1M Stereo: Binaural Velour 360",
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            subExciterAmount = 0.50f,
            multibandGlueAmount = 0.54f,
            transientPunchAmount = 0.52f
        ),
        StudioPreset(
            id = "harman_2020",
            title = "Harman Target 2020",
            subtitle = "Audiophile IEM reference standard",
            category = "Industry",
            bands = listOf(5.2f, 4.8f, 1.5f, -1.8f, -0.5f, 0.0f, 3.0f, 1.8f, -2.0f, 2.0f),
            preampDb = -1.5f,
            speakerProtection = false,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.16f,
            spatialDepth = 0.40f,
            spatialRoomSize = 0.20f,
            msImagerWidth = 1.12f,
            stereoVocalCenterFocus = 0.72f,
            stereoLayoutName = "1M Stereo: Harman Reference Stage",
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            subExciterAmount = 0.42f,
            multibandGlueAmount = 0.48f,
            transientPunchAmount = 0.50f
        ),
        StudioPreset(
            id = "psycho_bass",
            title = "Psychoacoustic Bass",
            subtitle = "Mono-anchored <140Hz sub-bass punch",
            category = "Industry",
            bands = listOf(8.0f, 7.5f, 4.2f, 1.0f, -1.5f, 0.5f, 1.5f, 1.8f, 1.6f, 2.0f),
            preampDb = -2.0f,
            bassBoost = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.CLUB_PUNCH,
            betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.22f,
            spatialDepth = 0.44f,
            spatialRoomSize = 0.22f,
            msImagerWidth = 1.16f,
            stereoVocalCenterFocus = 0.70f,
            stereoLayoutName = "1M Stereo: Club Sub-Coherent",
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            subExciterAmount = 0.64f,
            multibandGlueAmount = 0.58f,
            transientPunchAmount = 0.68f
        ),
        StudioPreset(
            id = "boult_q60",
            title = "Boult BassBox Q60",
            subtitle = "Full sub-bass slam for BT speakers",
            category = "Industry",
            bands = listOf(9.0f, 8.5f, 5.0f, 2.0f, -1.0f, 0.5f, 1.5f, 2.2f, 1.8f, 2.0f),
            preampDb = -2.0f,
            bassBoost = true,
            speakerProtection = false,
            masterDsp = MasterDspMode.CLUB_PUNCH,
            betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
            spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
            spatialWidth = 1.26f,
            spatialDepth = 0.46f,
            spatialRoomSize = 0.25f,
            msImagerWidth = 1.20f,
            stereoVocalCenterFocus = 0.65f,
            stereoLayoutName = "1M Stereo: Wide BT Soundbar",
            soundSeparationMode = SoundSeparationMode.ELECTRONIC_EDM,
            subExciterAmount = 0.66f,
            multibandGlueAmount = 0.60f,
            transientPunchAmount = 0.66f
        ),
        StudioPreset(
            id = "vocal_speech",
            title = "Crystal Speech",
            subtitle = "Vocal presence & anti-boxiness cut",
            category = "Industry",
            bands = listOf(-4.0f, -2.0f, -1.0f, -3.2f, 0.5f, 2.6f, 3.8f, 2.4f, 1.0f, 0.5f),
            preampDb = -1.2f,
            vocalClarity = true,
            trebleAir = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.VOCAL_CLARITY,
            betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.10f,
            spatialDepth = 0.32f,
            spatialRoomSize = 0.16f,
            msImagerWidth = 1.06f,
            stereoVocalCenterFocus = 0.88f,
            stereoLayoutName = "1M Stereo: Vocal Center Lock",
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            subExciterAmount = 0.28f,
            multibandGlueAmount = 0.46f,
            transientPunchAmount = 0.42f
        ),
        StudioPreset(
            id = "fps_esports",
            title = "FPS Esports Spatial",
            subtitle = "Pinpoint footsteps & positional cues",
            category = "Industry",
            bands = listOf(-6.0f, -3.0f, 1.0f, -2.5f, 1.5f, 3.0f, 4.2f, 3.2f, 2.2f, 1.5f),
            preampDb = -1.4f,
            vocalClarity = true,
            trebleAir = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.VOCAL_CLARITY,
            betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.35f,
            spatialDepth = 0.58f,
            spatialRoomSize = 0.18f,
            msImagerWidth = 1.30f,
            stereoVocalCenterFocus = 0.62f,
            stereoLayoutName = "1M Stereo: Pinpoint Azimuth 360",
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            subExciterAmount = 0.32f,
            multibandGlueAmount = 0.48f,
            transientPunchAmount = 0.72f
        ),
        StudioPreset(
            id = "cinema_3d",
            title = "Cinema Immersion 3D",
            subtitle = "Wide theatrical movie soundstage",
            category = "Industry",
            bands = listOf(4.2f, 4.0f, 1.8f, -2.5f, 0.0f, 1.5f, 3.0f, 2.2f, -1.6f, 2.2f),
            preampDb = -1.6f,
            bassBoost = true,
            vocalClarity = true,
            trebleAir = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.CINEMA_SURROUND,
            betaDsp = BetaDspMode.MICRO_HAAS_360,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.36f,
            spatialDepth = 0.60f,
            spatialRoomSize = 0.34f,
            msImagerWidth = 1.26f,
            stereoVocalCenterFocus = 0.66f,
            stereoLayoutName = "1M Stereo: Cinema Surround Stage",
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL,
            subExciterAmount = 0.58f,
            multibandGlueAmount = 0.56f,
            transientPunchAmount = 0.58f
        ),
        StudioPreset(
            id = "pahari_folk_nati",
            title = "Pahari Folk & Nati 360",
            subtitle = "Dhol punch, centered folk vocals & wide Bansuri stage",
            category = "Industry",
            bands = listOf(2.8f, 4.0f, 2.2f, -1.6f, 0.4f, 1.8f, 3.0f, 2.2f, 1.6f, 2.2f),
            preampDb = -1.2f,
            bassBoost = true,
            vocalClarity = true,
            trebleAir = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.VOCAL_CLARITY,
            betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
            spatialMode = SpatialRenderMode.HYBRID_HRTF_XTC,
            spatialWidth = 1.24f,
            spatialDepth = 0.48f,
            spatialRoomSize = 0.24f,
            msImagerWidth = 1.18f,
            stereoVocalCenterFocus = 0.84f,
            stereoLayoutName = "1M Stereo: Vocal Center Lock",
            soundSeparationMode = SoundSeparationMode.PAHARI_FOLK,
            subExciterAmount = 0.48f,
            multibandGlueAmount = 0.52f,
            transientPunchAmount = 0.62f
        ),
        StudioPreset(
            id = "electronic_edm_stage",
            title = "Electronic & EDM Club",
            subtitle = "Tight sub-bass slam, wide synth leads & side hi-hats",
            category = "Industry",
            bands = listOf(5.0f, 4.4f, 1.6f, -1.8f, -0.6f, 0.8f, 2.2f, 2.8f, 2.4f, 2.6f),
            preampDb = -1.6f,
            bassBoost = true,
            trebleAir = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.CLUB_PUNCH,
            betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.32f,
            spatialDepth = 0.50f,
            spatialRoomSize = 0.24f,
            msImagerWidth = 1.28f,
            stereoVocalCenterFocus = 0.68f,
            stereoLayoutName = "1M Stereo: Club Sub-Coherent",
            soundSeparationMode = SoundSeparationMode.ELECTRONIC_EDM,
            subExciterAmount = 0.64f,
            multibandGlueAmount = 0.58f,
            transientPunchAmount = 0.68f
        ),
        StudioPreset(
            id = "hiphop_trap_808",
            title = "Hip-Hop & Trap 808",
            subtitle = "Deep 808 authority, carved low-mid & crisp center rap vocal",
            category = "Industry",
            bands = listOf(5.6f, 4.8f, 1.4f, -2.0f, -0.4f, 1.4f, 2.6f, 2.0f, 1.8f, 2.0f),
            preampDb = -1.8f,
            bassBoost = true,
            vocalClarity = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.CLUB_PUNCH,
            betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.20f,
            spatialDepth = 0.44f,
            spatialRoomSize = 0.20f,
            msImagerWidth = 1.16f,
            stereoVocalCenterFocus = 0.82f,
            stereoLayoutName = "1M Stereo: Club Sub-Coherent",
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            subExciterAmount = 0.66f,
            multibandGlueAmount = 0.56f,
            transientPunchAmount = 0.64f
        ),
        StudioPreset(
            id = "rock_live_stage",
            title = "Rock & Live Concert",
            subtitle = "Punchy kick/snare attack, wide stereo guitars & smooth cymbals",
            category = "Industry",
            bands = listOf(3.0f, 3.6f, 2.0f, -1.2f, 0.8f, 1.8f, 2.4f, 1.6f, 1.2f, 1.6f),
            preampDb = -1.3f,
            bassBoost = true,
            vocalClarity = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.26f,
            spatialDepth = 0.46f,
            spatialRoomSize = 0.24f,
            msImagerWidth = 1.22f,
            stereoVocalCenterFocus = 0.76f,
            stereoLayoutName = "1M Stereo: Holographic Stage",
            soundSeparationMode = SoundSeparationMode.ROCK_LIVE,
            subExciterAmount = 0.48f,
            multibandGlueAmount = 0.54f,
            transientPunchAmount = 0.66f
        ),
        StudioPreset(
            id = "acoustic_vocal_intimate",
            title = "Acoustic & Vocal Studio",
            subtitle = "Intimate lead vocals, carved mud & silky upper harmonic air",
            category = "Industry",
            bands = listOf(1.8f, 2.2f, 0.8f, -1.6f, 0.4f, 1.8f, 2.8f, 2.0f, 1.4f, 1.8f),
            preampDb = -0.9f,
            vocalClarity = true,
            trebleAir = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.VOCAL_CLARITY,
            betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.18f,
            spatialDepth = 0.42f,
            spatialRoomSize = 0.20f,
            msImagerWidth = 1.14f,
            stereoVocalCenterFocus = 0.86f,
            stereoLayoutName = "1M Stereo: Vocal Center Lock",
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP,
            subExciterAmount = 0.36f,
            multibandGlueAmount = 0.46f,
            transientPunchAmount = 0.48f
        ),
        StudioPreset(
            id = "flat_ref",
            title = "Studio Reference Flat",
            subtitle = "Bit-perfect neutral 0.0 dB",
            category = "Master",
            bands = List(10) { 0.0f },
            preampDb = 0.0f,
            speakerProtection = false,
            masterDsp = MasterDspMode.REFERENCE_LINEAR,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL
        ),
        StudioPreset(
            id = "master_glue",
            title = "Master: Studio Glue",
            subtitle = "Cohesive bus glue & tube warmth",
            category = "Master",
            bands = listOf(1.5f, 2.0f, 1.0f, -0.5f, -0.5f, 0.5f, 1.0f, 1.4f, 1.0f, 0.5f),
            preampDb = -1.0f,
            vocalClarity = true,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP
        ),
        StudioPreset(
            id = "master_club",
            title = "Master: Club Punch",
            subtitle = "Harmonic LFE & transient punch",
            category = "Master",
            bands = listOf(4.5f, 4.0f, 2.0f, 0.0f, -1.0f, 0.5f, 1.5f, 1.8f, 1.5f, 1.0f),
            preampDb = -1.6f,
            bassBoost = true,
            trebleAir = true,
            masterDsp = MasterDspMode.CLUB_PUNCH,
            betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
            soundSeparationMode = SoundSeparationMode.ELECTRONIC_EDM
        ),
        StudioPreset(
            id = "master_hall",
            title = "Master: Concert Hall",
            subtitle = "360 Haas expansion & smooth hall depth",
            category = "Master",
            bands = listOf(2.0f, 2.5f, 1.5f, 0.2f, -0.2f, 0.8f, 1.6f, 1.8f, 1.8f, 2.0f),
            preampDb = -1.2f,
            vocalClarity = true,
            trebleAir = true,
            masterDsp = MasterDspMode.CONCERT_HALL_3D,
            betaDsp = BetaDspMode.MICRO_HAAS_360,
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL
        ),
        StudioPreset(
            id = "master_vocal",
            title = "Master: Vocal Clarity",
            subtitle = "Speech intelligibility & silky air",
            category = "Master",
            bands = listOf(-1.5f, -0.5f, 0.0f, -2.0f, 0.5f, 2.2f, 3.0f, 2.0f, 1.5f, 1.0f),
            preampDb = -1.0f,
            vocalClarity = true,
            trebleAir = true,
            masterDsp = MasterDspMode.VOCAL_CLARITY,
            betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP
        ),
        StudioPreset(
            id = "master_cinema",
            title = "Master: Cinema Surround",
            subtitle = "12-channel theatrical envelopment",
            category = "Master",
            bands = listOf(3.5f, 3.0f, 1.5f, -1.0f, 0.0f, 1.4f, 2.4f, 1.9f, 1.0f, 1.5f),
            preampDb = -1.5f,
            bassBoost = true,
            vocalClarity = true,
            trebleAir = true,
            masterDsp = MasterDspMode.CINEMA_SURROUND,
            betaDsp = BetaDspMode.MICRO_HAAS_360,
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL
        ),
        StudioPreset(
            id = "master_latenight",
            title = "Master: Late-Night",
            subtitle = "Fletcher-Munson quiet clarity",
            category = "Master",
            bands = listOf(3.0f, 2.5f, 1.0f, 0.0f, 0.5f, 1.5f, 1.8f, 1.8f, 2.2f, 2.6f),
            preampDb = -1.0f,
            bassBoost = true,
            vocalClarity = true,
            trebleAir = true,
            masterDsp = MasterDspMode.LATE_NIGHT_LOUDNESS,
            betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP
        ),
        // Dedicated 1M Stereo Pre-Layout Bank Presets
        StudioPreset(
            id = "stereo_1m_holographic",
            title = "1M Stereo: Holographic Stage",
            subtitle = "Wide L/R imaging • Mono <140Hz • De-harshed air",
            category = "1M Stereo",
            bands = listOf(2.8f, 2.6f, 1.2f, -0.8f, -1.0f, 0.8f, 1.8f, 1.4f, 1.2f, 2.2f),
            preampDb = -1.1f,
            speakerProtection = true,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.30f,
            spatialDepth = 0.50f,
            spatialRoomSize = 0.26f,
            msImagerWidth = 1.28f,
            stereoVocalCenterFocus = 0.70f,
            stereoLayoutName = "1M Stereo: Holographic Stage",
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL
        ),
        StudioPreset(
            id = "stereo_1m_vocal_anchor",
            title = "1M Stereo: Vocal Center Lock",
            subtitle = "Locked lead vocal center + wide side instruments",
            category = "1M Stereo",
            bands = listOf(1.6f, 1.8f, 0.6f, -1.4f, -0.4f, 1.6f, 2.6f, 1.8f, 1.0f, 1.6f),
            preampDb = -0.9f,
            vocalClarity = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.VOCAL_CLARITY,
            betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.22f,
            spatialDepth = 0.40f,
            spatialRoomSize = 0.20f,
            msImagerWidth = 1.22f,
            stereoVocalCenterFocus = 0.86f,
            stereoLayoutName = "1M Stereo: Vocal Center Lock",
            soundSeparationMode = SoundSeparationMode.HIP_HOP_POP
        ),
        StudioPreset(
            id = "stereo_1m_binaural_velour",
            title = "1M Stereo: Binaural Velour 360",
            subtitle = "Warm non-fatiguing 360° headphone envelope",
            category = "1M Stereo",
            bands = listOf(3.4f, 3.2f, 1.6f, -0.6f, -0.8f, 0.6f, 1.4f, 0.8f, 0.6f, 1.8f),
            preampDb = -1.2f,
            speakerProtection = false,
            masterDsp = MasterDspMode.CONCERT_HALL_3D,
            betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.34f,
            spatialDepth = 0.56f,
            spatialRoomSize = 0.30f,
            msImagerWidth = 1.25f,
            stereoVocalCenterFocus = 0.66f,
            stereoLayoutName = "1M Stereo: Binaural Velour 360",
            soundSeparationMode = SoundSeparationMode.CINEMA_SPATIAL
        ),
        StudioPreset(
            id = "stereo_1m_xtc_speaker",
            title = "1M Stereo: Speaker XTC Natural",
            subtitle = "Zero-comb crosstalk cancel for phone & BT speakers",
            category = "1M Stereo",
            bands = listOf(3.8f, 2.2f, 1.4f, -0.4f, -0.8f, 0.5f, 1.2f, 1.0f, 0.6f, 0.8f),
            preampDb = -1.0f,
            speakerProtection = true,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.MICRO_HAAS_360,
            spatialMode = SpatialRenderMode.CROSSTALK_CANCEL,
            spatialWidth = 1.16f,
            spatialDepth = 0.36f,
            spatialRoomSize = 0.20f,
            msImagerWidth = 1.14f,
            stereoVocalCenterFocus = 0.76f,
            stereoLayoutName = "1M Stereo: Speaker XTC Natural",
            soundSeparationMode = SoundSeparationMode.PAHARI_FOLK
        ),
        StudioPreset(
            id = "stereo_1m_club_sub",
            title = "1M Stereo: Club Sub-Coherent",
            subtitle = "Phase-locked <140Hz LFE + wide upper synth stage",
            category = "1M Stereo",
            bands = listOf(6.2f, 5.6f, 2.8f, 0.2f, -1.2f, 0.6f, 1.6f, 1.6f, 1.4f, 1.8f),
            preampDb = -1.7f,
            bassBoost = true,
            speakerProtection = true,
            masterDsp = MasterDspMode.CLUB_PUNCH,
            betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.28f,
            spatialDepth = 0.48f,
            spatialRoomSize = 0.24f,
            msImagerWidth = 1.24f,
            stereoVocalCenterFocus = 0.68f,
            stereoLayoutName = "1M Stereo: Club Sub-Coherent",
            soundSeparationMode = SoundSeparationMode.ELECTRONIC_EDM
        ),
        StudioPreset(
            id = "stereo_1m_analog_wide",
            title = "1M Stereo: Warm Analog Wide",
            subtitle = "Even-order tube warmth + expansive M/S width",
            category = "1M Stereo",
            bands = listOf(2.4f, 2.8f, 1.8f, 0.2f, -0.4f, 0.8f, 1.4f, 1.0f, 0.4f, 1.0f),
            preampDb = -1.0f,
            speakerProtection = true,
            masterDsp = MasterDspMode.STUDIO_GLUE,
            betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
            spatialMode = SpatialRenderMode.BINAURAL,
            spatialWidth = 1.24f,
            spatialDepth = 0.44f,
            spatialRoomSize = 0.22f,
            msImagerWidth = 1.20f,
            stereoVocalCenterFocus = 0.74f,
            stereoLayoutName = "1M Stereo: Warm Analog Wide",
            soundSeparationMode = SoundSeparationMode.ROCK_LIVE
        )
    ) + WorldGenrePresetLibrary.allWorldPresets
}
