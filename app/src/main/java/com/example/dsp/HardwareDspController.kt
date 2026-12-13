package com.example.dsp

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import com.example.model.AudioEngineDiagnosticSnapshot
import com.example.model.AudioTarget
import com.example.model.BAND_FREQUENCIES
import com.example.model.BAND_FREQUENCIES_15
import com.example.model.BetaDspMode
import com.example.model.DeviceProfile
import com.example.model.EqBandHelper
import com.example.model.EqMode
import com.example.model.LiveDjFxState
import com.example.model.LiveStemFocus
import com.example.model.MasterDspMode
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Universal Multi-Brand Hardware Audio DSP Controller (API 26 -> 37+).
 *
 * - **Android 9+ (API 28+):** Attaches native [DynamicsProcessing] (10-band Pre-EQ,
 *   3-band MBC with phase-coherent <140Hz sub-bass mono anchor, 6-band de-harshed Post-EQ,
 *   True-Peak Limiter, per-channel L/R Input Gain) for ~0% CPU burn.
 * - **Android 8.0–8.1 (API 26–27) & Unsupported Vendor HAL Fallback:** Automatically falls back to
 *   native [Equalizer] + [BassBoost] + [Virtualizer] + [LoudnessEnhancer] if `API < 28` OR if
 *   an OEM audio HAL throws `UnsupportedOperationException` / `RuntimeException` on DynamicsProcessing.
 * - **360° & Spatial Sound Quality Hardening:**
 *   * Keeps sub-bass (< 120–150 Hz) phase-coherent and centered so low end never turns thin or boomy.
 *   * Clamps extreme Haas delays, reflections, and spatial width on small phone speakers vs. BT/Wired.
 *   * Applies gentle upper-mid/presence de-harshing (2.5–6.5 kHz) and true-peak limiting guardrails.
 */
class HardwareDspController {

    private var dynamicsProcessing: DynamicsProcessing? = null
    private var legacyEqualizer: Equalizer? = null
    private var legacyBassBoost: BassBoost? = null
    private var legacyVirtualizer: Virtualizer? = null
    private var legacyLoudness: LoudnessEnhancer? = null

    @Volatile
    var attachedSessionId: Int = 0
        private set

    @Volatile
    var attachedPreEqBandCount: Int = 10
        private set

    @Volatile
    var isAttached: Boolean = false
        private set

    @Volatile
    var usingLegacyFallback: Boolean = false
        private set

    @Volatile
    var vendorHalFallbackOccurred: Boolean = false
        private set

    @Volatile
    var oemControlLost: Boolean = false
        private set

    @Volatile
    var dynamicsAttachCount: Int = 0
        private set

    @Volatile
    var inPlaceUpdateCount: Int = 0
        private set

    @Volatile
    var dolbySynergyAutoEnabled: Boolean = false

    @Volatile
    var simulatedDolbyAtmosOverride: Boolean? = null

    @Volatile
    var lastDetectedDolbyAtmos: Boolean = false
        private set

    @Volatile
    var lastDetectedDolbyDescriptor: String = "None"
        private set

    @Volatile
    var liveMasterX: Float = 0.50f
        private set

    @Volatile
    var liveMasterY: Float = 0.50f
        private set

    @Volatile
    private var activeLockedFlowNodes: Set<String> = emptySet()

    @Volatile
    var lastAppliedFlowLrDelta: Float = 0f
        private set

    @Volatile
    var lastAppliedSubWeight: Float = 1f
        private set

    @Volatile
    var lastAppliedFrontRearBias: Float = 0f
        private set

    @Volatile
    var lastAppliedVocalCenterAnchorDb: Float = 0f
        private set

    @Volatile
    var lastAppliedBassSubAnchorDb: Float = 0f
        private set

    @Volatile
    var lastAppliedInstLrPanDb: Float = 0f
        private set

    @Volatile
    var lastAppliedAirSurroundDb: Float = 0f
        private set

    @Volatile
    var lastAppliedEffectiveMsWidth: Float = 1.0f
        private set

    @Volatile
    var lastAppliedLeftInputGainDb: Float = 0f
        private set

    @Volatile
    var lastAppliedRightInputGainDb: Float = 0f
        private set

    @Volatile
    var lastAppliedMudCarveDb: Float = 0f
        private set

    @Volatile
    var postEqPerChannelWriteCount: Int = 0
        private set

    @Volatile
    var postEqAllChannelsWriteCount: Int = 0
        private set

    @Volatile
    var isCarAudioRoute: Boolean = false

    @Volatile
    var isBluetoothEarbudsRoute: Boolean = false

    @Volatile
    var isBluetoothOutputRoute: Boolean = false

    @Volatile
    var currentMusicVolumeRatio: Float = 0.60f

    @Volatile
    var lastAppliedLimiterCeilingDb: Float = -0.5f
        private set

    @Volatile
    var lastAppliedSpatialMode: SpatialRenderMode = SpatialRenderMode.BINAURAL
        private set

    internal var postEqChannelWriteHook: ((channelIndex: Int, gains: FloatArray) -> Unit)? = null
    internal var postEqAllChannelsWriteHook: ((gains: FloatArray) -> Unit)? = null

    @Volatile
    var decodedVocalCenterWeight: Float = 0f
        private set

    @Volatile
    var decodedKickDholSubWeight: Float = 0f
        private set

    @Volatile
    var decodedBansuriMelodyWeight: Float = 0f
        private set

    @Volatile
    var decodedBansuriPanBiasLr: Float = 0f
        private set

    @Volatile
    var decodedPercussionAirWeight: Float = 0f
        private set

    @Volatile
    var decodedPadsHarmoniumWeight: Float = 0f
        private set

    @Volatile
    var decodedPolyphonicDensity: Float = 0f
        private set

    @Volatile
    var decodedPercussionPanBiasLr: Float = 0f
        private set

    @Volatile
    var decodedPadsPanBiasLr: Float = 0f
        private set

    @Volatile
    var decodedMovieContextActive: Boolean = false
        private set

    @Volatile
    var decodedSubBass808Weight: Float = 0f
        private set

    @Volatile
    var decodedBassDrumKickWeight: Float = 0f
        private set

    @Volatile
    var decodedSnareClapWeight: Float = 0f
        private set

    // Self-improving AI trained separation weights (bounded [0.85..1.25], zero per-frame alloc)
    @Volatile
    var trainedVocalWeight: Float = 1.0f
        private set

    @Volatile
    var trainedSubBassWeight: Float = 1.0f
        private set

    @Volatile
    var trainedBassDrumWeight: Float = 1.0f
        private set

    @Volatile
    var trainedMelodyWeight: Float = 1.0f
        private set

    @Volatile
    var trainedAirPercussionWeight: Float = 1.0f
        private set

    @Volatile
    var lastAppliedBassDrumPunchDb: Float = 0f
        private set

    @Volatile
    var lastAppliedForegroundMarginScale: Float = 1.0f
        private set

    @Volatile
    var lastAppliedVocalProtectionScale: Float = 1.0f
        private set

    private val scratchNodeWeights = FloatArray(SpeakerNode.entries.size) { 1.0f }
    private val scratchPreCutoffs = FloatArray(15)
    private val scratchPreGains = FloatArray(15)
    private val scratchPreGainsLeft = FloatArray(15)
    private val scratchPreGainsRight = FloatArray(15)
    private val scratchPostGains = FloatArray(POST_EQ_BAND_COUNT)
    private val scratchPostGainsLeft = FloatArray(POST_EQ_BAND_COUNT)
    private val scratchPostGainsRight = FloatArray(POST_EQ_BAND_COUNT)
    private val lastSlewedPostEqLeft = FloatArray(POST_EQ_BAND_COUNT)
    private val lastSlewedPostEqRight = FloatArray(POST_EQ_BAND_COUNT)
    private var hasSlewedPostEqState: Boolean = false

    // Non-destructive Live DJ FX overlay (0-alloc primitive state & scratch arrays; never mutates DeviceProfile)
    @Volatile var liveDjFxFilterSweep: Float = 0.0f
        private set
    @Volatile var liveDjFxKillLow: Boolean = false
        private set
    @Volatile var liveDjFxKillMid: Boolean = false
        private set
    @Volatile var liveDjFxKillHigh: Boolean = false
        private set
    @Volatile var liveDjFxStemFocus: LiveStemFocus = LiveStemFocus.FULL
        private set

    private val scratchLiveDjFxOffsetsL = FloatArray(POST_EQ_BAND_COUNT)
    private val scratchLiveDjFxOffsetsR = FloatArray(POST_EQ_BAND_COUNT)

    fun isLiveDjFxActive(): Boolean =
        abs(liveDjFxFilterSweep) >= LIVE_DJ_FX_FILTER_DEADZONE ||
            liveDjFxKillLow ||
            liveDjFxKillMid ||
            liveDjFxKillHigh ||
            liveDjFxStemFocus != LiveStemFocus.FULL

    @Synchronized
    fun updateLiveDjFxZeroAlloc(
        filterSweep: Float,
        killLow: Boolean,
        killMid: Boolean,
        killHigh: Boolean,
        stemFocus: LiveStemFocus
    ) {
        liveDjFxFilterSweep = sanitizeFloat(filterSweep, 0f).coerceIn(-1f, 1f)
        liveDjFxKillLow = killLow
        liveDjFxKillMid = killMid
        liveDjFxKillHigh = killHigh
        liveDjFxStemFocus = stemFocus
    }

    @Synchronized
    fun updateLiveDjFxZeroAlloc(state: LiveDjFxState) {
        updateLiveDjFxZeroAlloc(
            filterSweep = state.filterSweep,
            killLow = state.effectiveKillLow,
            killMid = state.effectiveKillMid,
            killHigh = state.effectiveKillHigh,
            stemFocus = state.stemFocus
        )
    }

    @Synchronized
    fun resetLiveDjFx() {
        liveDjFxFilterSweep = 0f
        liveDjFxKillLow = false
        liveDjFxKillMid = false
        liveDjFxKillHigh = false
        liveDjFxStemFocus = LiveStemFocus.FULL
        for (i in 0 until POST_EQ_BAND_COUNT) {
            scratchLiveDjFxOffsetsL[i] = 0f
            scratchLiveDjFxOffsetsR[i] = 0f
        }
    }

    internal fun computeLiveDjFxOffsetsSnapshot(): Pair<FloatArray, FloatArray> {
        fillLiveDjFxOffsetsZeroAlloc(scratchLiveDjFxOffsetsL, scratchLiveDjFxOffsetsR)
        return scratchLiveDjFxOffsetsL.copyOf() to scratchLiveDjFxOffsetsR.copyOf()
    }

    private fun fillLiveDjFxOffsetsZeroAlloc(outLeft: FloatArray, outRight: FloatArray) {
        for (i in 0 until POST_EQ_BAND_COUNT) {
            outLeft[i] = 0f
            outRight[i] = 0f
        }
        val sweep = sanitizeFloat(liveDjFxFilterSweep, 0f).coerceIn(-1f, 1f)
        if (abs(sweep) >= LIVE_DJ_FX_FILTER_DEADZONE) {
            val invLn2 = 1.4426950408889634
            if (sweep < 0f) {
                // Resonant Low-Pass Filter sweep (18 kHz -> 140 Hz)
                val norm = ((-sweep - LIVE_DJ_FX_FILTER_DEADZONE) / (1f - LIVE_DJ_FX_FILTER_DEADZONE)).coerceIn(0f, 1f)
                val cutoffHz = 18000.0 * (140.0 / 18000.0).pow(norm.toDouble())
                for (i in 0 until POST_EQ_BAND_COUNT) {
                    val centerHz = POST_EQ_CENTERS_HZ[i].toDouble()
                    val octAbove = (ln(centerHz / cutoffHz) * invLn2).toFloat()
                    var dB = if (octAbove > 0f) (-octAbove * 6.5f).coerceIn(-15.0f, 0f) else 0f
                    val dist = abs(octAbove)
                    if (dist < 0.65f) {
                        dB += (2.2f * norm * (1f - dist / 0.65f))
                    }
                    outLeft[i] += dB
                    outRight[i] += dB
                }
            } else {
                // Resonant High-Pass Filter sweep (45 Hz -> 8.5 kHz)
                val norm = ((sweep - LIVE_DJ_FX_FILTER_DEADZONE) / (1f - LIVE_DJ_FX_FILTER_DEADZONE)).coerceIn(0f, 1f)
                val cutoffHz = 45.0 * (8500.0 / 45.0).pow(norm.toDouble())
                for (i in 0 until POST_EQ_BAND_COUNT) {
                    val centerHz = POST_EQ_CENTERS_HZ[i].toDouble()
                    val octBelow = (ln(cutoffHz / centerHz) * invLn2).toFloat()
                    var dB = if (octBelow > 0f) (-octBelow * 6.5f).coerceIn(-15.0f, 0f) else 0f
                    val dist = abs(octBelow)
                    if (dist < 0.65f) {
                        dB += (2.2f * norm * (1f - dist / 0.65f))
                    }
                    outLeft[i] += dB
                    outRight[i] += dB
                }
            }
        }

        // Instant 3-Band DJ Kill Switches (-12 dB core kill)
        if (liveDjFxKillLow) {
            outLeft[0] -= 12.0f; outRight[0] -= 12.0f
            outLeft[1] -= 12.0f; outRight[1] -= 12.0f
            outLeft[2] -= 6.0f;  outRight[2] -= 6.0f
        }
        if (liveDjFxKillMid) {
            outLeft[2] -= 5.0f;  outRight[2] -= 5.0f
            outLeft[3] -= 12.0f; outRight[3] -= 12.0f
            outLeft[4] -= 12.0f; outRight[4] -= 12.0f
            outLeft[5] -= 5.0f;  outRight[5] -= 5.0f
        }
        if (liveDjFxKillHigh) {
            outLeft[5] -= 5.0f;  outRight[5] -= 5.0f
            outLeft[6] -= 12.0f; outRight[6] -= 12.0f
            outLeft[7] -= 12.0f; outRight[7] -= 12.0f
        }

        // Live 3-Stem Isolator Shortcuts mapped onto Studio EQ's 8-band 6-Zone Post-EQ
        when (liveDjFxStemFocus) {
            LiveStemFocus.FULL -> Unit
            LiveStemFocus.DRUMS -> {
                outLeft[0] += 2.5f;  outRight[0] += 2.5f
                outLeft[1] += 2.5f;  outRight[1] += 2.5f
                outLeft[2] -= 4.0f;  outRight[2] -= 4.0f
                outLeft[3] -= 11.0f; outRight[3] -= 11.0f
                outLeft[4] -= 11.0f; outRight[4] -= 11.0f
                outLeft[5] -= 5.5f;  outRight[5] -= 5.5f
                outLeft[6] += 2.0f;  outRight[6] += 2.0f
                outLeft[7] += 0.5f;  outRight[7] += 0.5f
            }
            LiveStemFocus.INSTRUMENTS -> {
                outLeft[0] += 1.0f;  outRight[0] += 1.0f
                outLeft[1] += 1.0f;  outRight[1] += 1.0f
                outLeft[2] -= 1.0f;  outRight[2] -= 1.0f
                outLeft[3] -= 11.5f; outRight[3] -= 11.5f
                outLeft[4] -= 9.5f;  outRight[4] -= 9.5f
                outLeft[5] += 2.2f;  outRight[5] += 1.2f
                outLeft[6] += 1.5f;  outRight[6] += 1.5f
                outLeft[7] += 1.8f;  outRight[7] += 1.8f
            }
            LiveStemFocus.VOCALS -> {
                outLeft[0] -= 12.0f; outRight[0] -= 12.0f
                outLeft[1] -= 11.0f; outRight[1] -= 11.0f
                outLeft[2] -= 7.5f;  outRight[2] -= 7.5f
                outLeft[3] += 3.0f;  outRight[3] += 3.0f
                outLeft[4] += 2.8f;  outRight[4] += 2.8f
                outLeft[5] += 1.0f;  outRight[5] += 1.0f
                outLeft[6] -= 9.5f;  outRight[6] -= 9.5f
                outLeft[7] -= 11.0f; outRight[7] -= 11.0f
            }
        }
    }

    private fun applyLiveDjFxOverlayZeroAlloc() {
        if (!isLiveDjFxActive()) return
        fillLiveDjFxOffsetsZeroAlloc(scratchLiveDjFxOffsetsL, scratchLiveDjFxOffsetsR)
        for (i in 0 until POST_EQ_BAND_COUNT) {
            scratchPostGainsLeft[i] = (scratchPostGainsLeft[i] + scratchLiveDjFxOffsetsL[i]).coerceIn(-15.0f, 6.0f)
            scratchPostGainsRight[i] = (scratchPostGainsRight[i] + scratchLiveDjFxOffsetsR[i]).coerceIn(-15.0f, 6.0f)
        }
    }

    // Zero-churn hardware state cache to skip redundant Binder IPC calls into audioserver
    private var lastHwLeftInDb: Float = Float.NaN
    private var lastHwRightInDb: Float = Float.NaN
    private var lastHwPreEqBandCount: Int = -1
    private val lastHwPreEqCutoffs = FloatArray(15) { Float.NaN }
    private val lastHwPreEqGains = FloatArray(15) { Float.NaN }
    private val lastHwPostEqLeft = FloatArray(POST_EQ_BAND_COUNT) { Float.NaN }
    private val lastHwPostEqRight = FloatArray(POST_EQ_BAND_COUNT) { Float.NaN }
    private var lastHwMbcSignature: Long = Long.MIN_VALUE
    private var lastHwLimiterEnabled: Boolean? = null
    private var lastHwLimiterCeilingDb: Float = Float.NaN
    private var lastHwLimiterReleaseMs: Float = Float.NaN

    // Zero-alloc Dolby Synergy shaped profile cache & reusable Post-EQ hardware containers
    @Volatile
    private var lastDolbyInputProfile: DeviceProfile? = null
    @Volatile
    private var lastDolbyShapedProfile: DeviceProfile? = null
    private var reusablePostEqL: DynamicsProcessing.Eq? = null
    private var reusablePostEqR: DynamicsProcessing.Eq? = null
    private var reusablePostEqBandsL: Array<DynamicsProcessing.EqBand>? = null
    private var reusablePostEqBandsR: Array<DynamicsProcessing.EqBand>? = null

    @Volatile
    var hardwareBinderWriteSavedCount: Int = 0
        private set

    @Volatile
    var hardwareBinderWriteExecutedCount: Int = 0
        private set

    @Volatile
    internal var postEqReusableDispatchCount: Int = 0
        private set

    private fun resetHardwareWriteCache() {
        lastHwLeftInDb = Float.NaN
        lastHwRightInDb = Float.NaN
        lastHwPreEqBandCount = -1
        lastHwPreEqCutoffs.fill(Float.NaN)
        lastHwPreEqGains.fill(Float.NaN)
        lastHwPostEqLeft.fill(Float.NaN)
        lastHwPostEqRight.fill(Float.NaN)
        lastHwMbcSignature = Long.MIN_VALUE
        lastHwLimiterEnabled = null
        lastHwLimiterCeilingDb = Float.NaN
        lastHwLimiterReleaseMs = Float.NaN
    }

    internal fun isBluetoothTargetOrRoute(effectiveTarget: AudioTarget): Boolean =
        effectiveTarget == AudioTarget.BLUETOOTH || (effectiveTarget == AudioTarget.AUTO && isBluetoothOutputRoute)

    internal fun resolvedDbWriteEpsilon(effectiveTarget: AudioTarget): Float =
        if (isBluetoothTargetOrRoute(effectiveTarget)) BLUETOOTH_DB_WRITE_EPSILON_DB else STANDARD_DB_WRITE_EPSILON_DB

    internal data class LowLatencyDynamicsTimings(
        val mbcMaxAttackMs: Float,
        val mbcMaxReleaseMs: Float,
        val limiterAttackMs: Float,
        val limiterReleaseMs: Float
    )

    internal fun resolveLowLatencyTimingsForTarget(
        effectiveTarget: AudioTarget,
        glue: Float = 0.5f,
        punch: Float = 0.5f
    ): LowLatencyDynamicsTimings {
        val isBt = isBluetoothTargetOrRoute(effectiveTarget)
        val safeGlue = sanitizeFloat(glue, 0.5f).coerceIn(0f, 1f)
        val safePunch = sanitizeFloat(punch, 0.5f).coerceIn(0f, 1f)
        return if (isBt) {
            val b0Atk = (10f - (safePunch - 0.5f) * 2.5f).coerceIn(7.5f, 12.5f)
            val b0Rel = (74f - (safeGlue - 0.5f) * 14f).coerceIn(60f, 88f)
            LowLatencyDynamicsTimings(
                mbcMaxAttackMs = max(b0Atk, 12.5f),
                mbcMaxReleaseMs = max(b0Rel, 88f),
                limiterAttackMs = 1.0f,
                limiterReleaseMs = 36.0f
            )
        } else {
            val b0Atk = (12f - (safePunch - 0.5f) * 3f).coerceIn(9f, 15f)
            val b0Rel = (90f - (safeGlue - 0.5f) * 16f).coerceIn(70f, 110f)
            LowLatencyDynamicsTimings(
                mbcMaxAttackMs = max(b0Atk, 18f),
                mbcMaxReleaseMs = max(b0Rel, 110f),
                limiterAttackMs = 1.0f,
                limiterReleaseMs = 42.0f
            )
        }
    }

    val lastAppliedPostEqLeft: FloatArray
        get() = scratchPostGainsLeft.copyOf()

    val lastAppliedPostEqRight: FloatArray
        get() = scratchPostGainsRight.copyOf()

    val lastAppliedPreEqLeft: FloatArray
        get() = scratchPreGainsLeft.copyOf(attachedPreEqBandCount.coerceIn(10, 15))

    val lastAppliedPreEqRight: FloatArray
        get() = scratchPreGainsRight.copyOf(attachedPreEqBandCount.coerceIn(10, 15))

    /**
     * Dolby Atmos Synergy clamping (`±3.5 dB`, `cueScale`, reduced `maxPanDb`) is ONLY active when
     * the user explicitly turns `Dolby Atmos Synergy` ON in PRO settings (and not explicitly
     * overridden to `false` in tests). Passive OEM firmware presence of a Dolby/Dirac library
     * in `AudioEffect.queryEffects()` NEVER forces Dolby throttling ON.
     */
    val isDolbySynergyActive: Boolean
        get() = dolbySynergyAutoEnabled && (simulatedDolbyAtmosOverride ?: true)

    var onControlStatusChanged: ((hasControl: Boolean) -> Unit)? = null

    val engineModeLabel: String
        get() = when {
            !isAttached -> "Standby (Awaiting Audio Session)"
            usingLegacyFallback && vendorHalFallbackOccurred -> "Legacy EQ + Bass + Virtualizer (Vendor HAL Fallback)"
            usingLegacyFallback -> "Legacy EQ + Bass + Virtualizer (API 26–27 Mode)"
            isDolbySynergyActive -> "DynamicsProcessing HAL • Dolby Atmos Synergy"
            else -> "DynamicsProcessing HAL (0% CPU)"
        }

    /**
     * Live detection of the phone's active Dolby Atmos / OEM Spatializer state.
     *
     * Checks ONLY real, live ON/OFF signals:
     * 1. Deterministic test override ([simulatedDolbyAtmosOverride]).
     * 2. Android 13+ (API 33+) [AudioManager.getSpatializer] (`isAvailable && isEnabled`).
     * 3. Live OEM phone Dolby Atmos settings in `Settings.System` & `Settings.Global`
     *    (Samsung One UI, Xiaomi/HyperOS/MIUI, Motorola/Lenovo, OnePlus/OPPO/Realme, generic DAP)
     *    requiring explicit active ON values (`1`, `"1"`, `"true"`, `"on"`).
     * 4. Read-only [AudioManager.getParameters] active state query (`dolby_atmos`, `dolby_state`, `dap_state`).
     *
     * Deliberately NEVER triggers from passive OEM firmware presence in `AudioEffect.queryEffects()`,
     * preventing false-positive throttling on phones where Dolby firmware exists but Dolby is OFF.
     */
    @Synchronized
    fun detectDolbyAtmosOrSpatializer(context: Context? = null): Pair<Boolean, String> {
        simulatedDolbyAtmosOverride?.let { sim ->
            val label = if (sim) "Dolby Atmos / Spatializer" else "None"
            lastDetectedDolbyAtmos = sim
            lastDetectedDolbyDescriptor = label
            return sim to label
        }

        if (context != null) {
            // 1. Android 13+ Spatializer (live ON state)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val spatializerEnabled = runCatching {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    val sp = am?.spatializer
                    sp != null && sp.isAvailable && sp.isEnabled
                }.getOrDefault(false)
                if (spatializerEnabled) {
                    lastDetectedDolbyAtmos = true
                    lastDetectedDolbyDescriptor = "Phone Spatializer / Dolby Atmos"
                    return true to "Phone Spatializer / Dolby Atmos"
                }
            }

            // 2. Live OEM Phone Dolby Atmos System / Global settings (strictly active ON values)
            val oemSettingLabel = detectLiveOemDolbySetting(context)
            if (oemSettingLabel != null) {
                lastDetectedDolbyAtmos = true
                lastDetectedDolbyDescriptor = oemSettingLabel
                return true to oemSettingLabel
            }

            // 3. Read-only AudioManager live parameter check (strictly explicit =1 / =on / =true)
            val paramLabel = detectLiveAudioManagerDolbyParam(context)
            if (paramLabel != null) {
                lastDetectedDolbyAtmos = true
                lastDetectedDolbyDescriptor = paramLabel
                return true to paramLabel
            }
        }

        // Do NOT auto-trigger Dolby throttling from passive AudioEffect.queryEffects() firmware entries.
        lastDetectedDolbyAtmos = false
        lastDetectedDolbyDescriptor = "None"
        return false to "None"
    }

    private fun detectLiveOemDolbySetting(context: Context): String? {
        val resolver = runCatching { context.contentResolver }.getOrNull() ?: return null
        for (key in DOLBY_SYSTEM_SETTING_KEYS) {
            val intVal = runCatching { Settings.System.getInt(resolver, key, -1) }.getOrDefault(-1)
            if (intVal == 1) return formatOemDolbyLabel(key)
            val raw = runCatching { Settings.System.getString(resolver, key) }.getOrNull()
            if (isExplicitActiveSettingValue(raw)) return formatOemDolbyLabel(key)
        }
        for (key in DOLBY_GLOBAL_SETTING_KEYS) {
            val intVal = runCatching { Settings.Global.getInt(resolver, key, -1) }.getOrDefault(-1)
            if (intVal == 1) return formatOemDolbyLabel(key)
            val raw = runCatching { Settings.Global.getString(resolver, key) }.getOrNull()
            if (isExplicitActiveSettingValue(raw)) return formatOemDolbyLabel(key)
        }
        for (key in DOLBY_SYSTEM_SETTING_KEYS) {
            val intVal = runCatching { Settings.Secure.getInt(resolver, key, -1) }.getOrDefault(-1)
            if (intVal == 1) return formatOemDolbyLabel(key)
            val raw = runCatching { Settings.Secure.getString(resolver, key) }.getOrNull()
            if (isExplicitActiveSettingValue(raw)) return formatOemDolbyLabel(key)
        }
        return null
    }

    private fun detectLiveAudioManagerDolbyParam(context: Context): String? {
        val am = runCatching { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
            ?: return null
        val rawParams = runCatching {
            am.getParameters("dolby_atmos;dolby_state;dap_state")
        }.getOrNull().orEmpty()
        if (rawParams.isBlank()) return null
        val pairs = rawParams.split(';')
        for (entry in pairs) {
            val idx = entry.indexOf('=')
            if (idx <= 0 || idx >= entry.lastIndex) continue
            val key = entry.substring(0, idx).trim().lowercase()
            val value = entry.substring(idx + 1).trim()
            if ((key == "dolby_atmos" || key == "dolby_state" || key == "dap_state") &&
                isExplicitActiveSettingValue(value)
            ) {
                return "Phone Dolby Atmos"
            }
        }
        return null
    }

    private fun isExplicitActiveSettingValue(raw: String?): Boolean {
        val clean = raw?.trim()?.lowercase() ?: return false
        return clean == "1" || clean == "true" || clean == "on" || clean == "enabled"
    }

    private fun formatOemDolbyLabel(key: String): String = when {
        key.contains("oplus", ignoreCase = true) -> "Phone Dolby Atmos (Oplus)"
        key.contains("moto", ignoreCase = true) -> "Phone Dolby Atmos (Moto)"
        key.contains("sound_alive", ignoreCase = true) -> "Phone Dolby Atmos (One UI)"
        key.contains("ds_state", ignoreCase = true) -> "Phone Dolby Atmos (HyperOS/MIUI)"
        else -> "Phone Dolby Atmos"
    }

    /**
     * Shapes a [DeviceProfile] for cooperative Dolby Atmos Synergy when active:
     * - Caps 10-band EQ to ±3.5 dB mastering range
     * - Locks sub-bass mono cutoff <= 140 Hz
     * - Keeps 3D width <= 1.08x and hall reflections <= 12% (0.12f)
     * - Scales Multiband Glue and Sub-Bass Exciter by ~65% (* 0.65f)
     */
    fun shapeProfileForDolbySynergy(
        profile: DeviceProfile,
        synergyActive: Boolean = isDolbySynergyActive
    ): DeviceProfile {
        if (!synergyActive) return profile
        val cachedIn = lastDolbyInputProfile
        val cachedOut = lastDolbyShapedProfile
        if (cachedIn != null && cachedOut != null && (cachedIn === profile || cachedIn == profile)) {
            return cachedOut
        }
        val clampedBands = profile.bands.map { b ->
            val safe = sanitizeFloat(b, 0f)
            ((safe.coerceIn(-3.5f, 3.5f) * 10f).roundToInt() / 10f)
        }
        val clampedBands15 = profile.bands15.map { b ->
            val safe = sanitizeFloat(b, 0f)
            ((safe.coerceIn(-3.5f, 3.5f) * 10f).roundToInt() / 10f)
        }
        val clampedPeqBands = profile.peqBands.map { band ->
            val safeGain = sanitizeFloat(band.gainDb, 0f)
            band.copy(gainDb = ((safeGain.coerceIn(-3.5f, 3.5f) * 10f).roundToInt() / 10f))
        }
        val rawSpatialWidth = sanitizeFloat(profile.spatialWidth, 1.00f)
        val shapedSpatialWidth = if (rawSpatialWidth in 0.88f..1.08f) {
            rawSpatialWidth
        } else {
            remapDolbyWidth(rawSpatialWidth)
        }
        val rawSpatialRoom = sanitizeFloat(profile.spatialRoomSize, 0.08f)
        val shapedSpatialRoom = if (rawSpatialRoom in 0.04f..0.12f) {
            rawSpatialRoom
        } else {
            remapDolbyRoom(rawSpatialRoom)
        }
        val rawMsWidth = sanitizeFloat(profile.msImagerWidth, 1.00f)
        val shapedMsWidth = if (rawMsWidth in 0.88f..1.08f) {
            rawMsWidth
        } else {
            remapDolbyWidth(rawMsWidth)
        }
        val shaped = profile.copy(
            bands = clampedBands,
            bands15 = clampedBands15,
            peqBands = clampedPeqBands,
            subMonoCutoffHz = profile.subMonoCutoffHz.coerceIn(120, 140),
            spatialWidth = shapedSpatialWidth,
            spatialRoomSize = shapedSpatialRoom,
            msImagerWidth = shapedMsWidth,
            subExciterAmount = ((sanitizeFloat(profile.subExciterAmount, 0.5f) * 0.65f * 100f).roundToInt() / 100f)
                .coerceIn(0f, 1f),
            multibandGlueAmount = ((sanitizeFloat(profile.multibandGlueAmount, 0.5f) * 0.65f * 100f).roundToInt() / 100f)
                .coerceIn(0f, 1f),
            soundSeparationStrength = sanitizeFloat(profile.soundSeparationStrength, 1.0f).coerceIn(0.50f, 0.90f)
        )
        lastDolbyInputProfile = profile
        lastDolbyShapedProfile = shaped
        return shaped
    }

    @Synchronized
    fun buildDiagnosticSnapshot(): AudioEngineDiagnosticSnapshot {
        val apiSupportsDp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        val dolbyDetected = simulatedDolbyAtmosOverride ?: lastDetectedDolbyAtmos
        return AudioEngineDiagnosticSnapshot(
            sdkInt = Build.VERSION.SDK_INT,
            dynamicsProcessingApiSupported = apiSupportsDp,
            dynamicsProcessingHalSupported = apiSupportsDp && !vendorHalFallbackOccurred,
            vendorHalFallbackOccurred = vendorHalFallbackOccurred,
            isAttached = isAttached,
            usingLegacyFallback = usingLegacyFallback,
            legacyEqualizerActive = legacyEqualizer != null,
            legacyBassBoostActive = legacyBassBoost != null,
            legacyVirtualizerActive = legacyVirtualizer != null,
            legacyLoudnessActive = legacyLoudness != null,
            activeAudioSessionId = attachedSessionId,
            oemControlLost = oemControlLost,
            engineModeLabel = engineModeLabel,
            dolbyAtmosDetected = dolbyDetected,
            dolbyAtmosDescriptorName = lastDetectedDolbyDescriptor,
            cooperativePriority = COOPERATIVE_PRIORITY
        )
    }

    private val controlListener = AudioEffect.OnControlStatusChangeListener { _, controlGranted ->
        oemControlLost = !controlGranted
        onControlStatusChanged?.invoke(controlGranted)
    }

    @Synchronized
    fun attach(audioSessionId: Int = 0, preEqBandCount: Int = 10): Boolean {
        val safeSession = audioSessionId.coerceAtLeast(0)
        val safeBandCount = preEqBandCount.coerceIn(10, 15)
        if (isAttached && attachedSessionId == safeSession &&
            (usingLegacyFallback || attachedPreEqBandCount == safeBandCount)
        ) {
            return true
        }
        release()
        attachedSessionId = safeSession
        attachedPreEqBandCount = safeBandCount

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (attachDynamicsProcessing(safeSession, safeBandCount)) {
                usingLegacyFallback = false
                vendorHalFallbackOccurred = false
                return true
            }
            // Vendor HAL rejected DynamicsProcessing -> seamlessly fall back to native legacy stack!
            vendorHalFallbackOccurred = true
            runCatching { Log.i(TAG, "Falling back to native Equalizer+BassBoost+Virtualizer+LoudnessEnhancer") }
        }

        val legacyOk = attachLegacyEffects(safeSession)
        usingLegacyFallback = legacyOk
        return legacyOk
    }

    @RequiresApi(Build.VERSION_CODES.P)
    internal fun resolveDynamicsProcessingVariantOrder(): IntArray = intArrayOf(
        // Standard AOSP & OEM HAL (Samsung/Pixel/Xiaomi/OnePlus/Motorola) variant.
        // Trying VARIANT_FAVOR_TIME_RESOLUTION first fails on most devices and forces fallback to legacy Virtualizer.
        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
        DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION
    )

    @RequiresApi(Build.VERSION_CODES.P)
    private fun attachDynamicsProcessing(audioSessionId: Int, preEqBandCount: Int): Boolean {
        val safeBands = preEqBandCount.coerceIn(10, 15)
        val variants = resolveDynamicsProcessingVariantOrder()
        var lastError: Throwable? = null
        for (variant in variants) {
            try {
                val config = DynamicsProcessing.Config.Builder(
                    variant,
                    2,       // Independent L/R channels
                    true,    // 10/15-Band or PEQ Pre-EQ
                    safeBands,
                    true,    // 4-Band Multiband Compressor (Sub 20-160Hz, Low-Mid 160-600Hz, Vocal 600-3.5kHz, Air 3.5-20kHz)
                    4,
                    true,    // 8-Band Independent L/R 360° & Sound Separation Post-EQ (120..20000 Hz)
                    POST_EQ_BAND_COUNT,
                    true     // True-Peak Limiter (-0.5 dBTP)
                ).build()

                val dp = DynamicsProcessing(COOPERATIVE_PRIORITY, audioSessionId, config)
                dp.setControlStatusListener(controlListener)
                dp.enabled = true
                dynamicsProcessing = dp
                resetHardwareWriteCache()
                dynamicsAttachCount++
                oemControlLost = false
                isAttached = true
                return true
            } catch (t: Throwable) {
                lastError = t
            }
        }
        runCatching { Log.w(TAG, "DynamicsProcessing attach unavailable on session $audioSessionId: ${lastError?.message}") }
        isAttached = false
        return false
    }

    @Suppress("DEPRECATION")
    private fun attachLegacyEffects(audioSessionId: Int): Boolean {
        return try {
            val eq = Equalizer(COOPERATIVE_PRIORITY, audioSessionId).apply {
                setControlStatusListener(controlListener)
                enabled = true
            }
            legacyEqualizer = eq
            legacyBassBoost = runCatching {
                BassBoost(COOPERATIVE_PRIORITY, audioSessionId).apply { enabled = true }
            }.getOrNull()
            legacyVirtualizer = runCatching {
                Virtualizer(COOPERATIVE_PRIORITY, audioSessionId).apply { enabled = true }
            }.getOrNull()
            legacyLoudness = runCatching {
                LoudnessEnhancer(audioSessionId).apply { enabled = true }
            }.getOrNull()

            oemControlLost = false
            isAttached = true
            true
        } catch (t: Throwable) {
            runCatching { Log.w(TAG, "Legacy audio effect stack unavailable on session $audioSessionId: ${t.message}") }
            release()
            false
        }
    }

    internal fun desiredPreEqBandCount(profile: DeviceProfile): Int = when (profile.eqMode) {
        EqMode.TEN_BAND -> 10
        EqMode.FIFTEEN_BAND -> 15
        EqMode.PARAMETRIC -> profile.peqBands.size.coerceIn(10, 15)
    }

    @Synchronized
    fun updateLockedFlowNodes(lockedNodes: Set<String>) {
        activeLockedFlowNodes = lockedNodes
    }

    @Synchronized
    fun updateLiveSpatialContext(
        masterX: Float,
        masterY: Float,
        lockedNodes: Set<String> = activeLockedFlowNodes
    ) {
        if (masterX.isFinite()) liveMasterX = masterX.coerceIn(0.08f, 0.92f)
        if (masterY.isFinite()) liveMasterY = masterY.coerceIn(0.08f, 0.92f)
        activeLockedFlowNodes = lockedNodes
    }

    /**
     * Updates live decoded instrument confidence weights from [InstrumentPositionDecoder] with zero heap allocations.
     * Automatically clears weights when AI Access or Sound Separation is disabled.
     */
    @Synchronized
    fun updateDecodedInstrumentWeightsZeroAlloc(
        decoder: InstrumentPositionDecoder,
        aiAccessEnabled: Boolean,
        soundSeparationEnabled: Boolean
    ) {
        if (!aiAccessEnabled || !soundSeparationEnabled) {
            decodedVocalCenterWeight = 0f
            decodedKickDholSubWeight = 0f
            decodedBansuriMelodyWeight = 0f
            decodedBansuriPanBiasLr = 0f
            decodedPercussionAirWeight = 0f
            decodedPadsHarmoniumWeight = 0f
            decodedPolyphonicDensity = 0f
            decodedPercussionPanBiasLr = 0f
            decodedPadsPanBiasLr = 0f
            decodedSubBass808Weight = 0f
            decodedBassDrumKickWeight = 0f
            decodedSnareClapWeight = 0f
            decodedMovieContextActive = false
            return
        }
        decodedVocalCenterWeight = sanitizeFloat(decoder.liveVocalCenterWeight, 0f).coerceIn(0f, 1f)
        decodedKickDholSubWeight = sanitizeFloat(decoder.liveKickDholSubWeight, 0f).coerceIn(0f, 1f)
        decodedBansuriMelodyWeight = sanitizeFloat(decoder.liveBansuriMelodyWeight, 0f).coerceIn(0f, 1f)
        decodedBansuriPanBiasLr = sanitizeFloat(decoder.liveBansuriPanBiasLr, 0f).coerceIn(-1f, 1f)
        decodedPercussionAirWeight = sanitizeFloat(decoder.livePercussionAirWeight, 0f).coerceIn(0f, 1f)
        decodedPadsHarmoniumWeight = sanitizeFloat(decoder.livePadsHarmoniumWeight, 0f).coerceIn(0f, 1f)
        decodedPolyphonicDensity = sanitizeFloat(decoder.livePolyphonicDensity, 0f).coerceIn(0f, 1f)
        decodedPercussionPanBiasLr = sanitizeFloat(decoder.livePercussionPanBiasLr, 0f).coerceIn(-1f, 1f)
        decodedPadsPanBiasLr = sanitizeFloat(decoder.livePadsPanBiasLr, 0f).coerceIn(-1f, 1f)
        decodedSubBass808Weight = sanitizeFloat(decoder.liveSubBass808Weight, 0f).coerceIn(0f, 1f)
        decodedBassDrumKickWeight = sanitizeFloat(decoder.liveBassDrumKickWeight, 0f).coerceIn(0f, 1f)
        decodedSnareClapWeight = sanitizeFloat(decoder.liveSnareClapWeight, 0f).coerceIn(0f, 1f)
        decodedMovieContextActive = decoder.isMovieContextActive
    }

    @Synchronized
    fun updateTrainedSeparationWeightsZeroAlloc(
        vocal: Float = 1.0f,
        subBass: Float = 1.0f,
        bassDrum: Float = 1.0f,
        melody: Float = 1.0f,
        airPercussion: Float = 1.0f
    ) {
        trainedVocalWeight = sanitizeFloat(vocal, 1.0f).coerceIn(0.85f, 1.25f)
        trainedSubBassWeight = sanitizeFloat(subBass, 1.0f).coerceIn(0.85f, 1.25f)
        trainedBassDrumWeight = sanitizeFloat(bassDrum, 1.0f).coerceIn(0.85f, 1.25f)
        trainedMelodyWeight = sanitizeFloat(melody, 1.0f).coerceIn(0.85f, 1.25f)
        trainedAirPercussionWeight = sanitizeFloat(airPercussion, 1.0f).coerceIn(0.85f, 1.25f)
    }

    @Synchronized
    internal fun setDecodedDenseMixStateForTest(
        polyphonicDensity: Float,
        melodyWeight: Float = decodedBansuriMelodyWeight,
        percussionWeight: Float = decodedPercussionAirWeight,
        padsWeight: Float = decodedPadsHarmoniumWeight,
        vocalWeight: Float = decodedVocalCenterWeight,
        kickWeight: Float = decodedKickDholSubWeight,
        melodyPanBiasLr: Float = decodedBansuriPanBiasLr,
        percussionPanBiasLr: Float = decodedPercussionPanBiasLr,
        padsPanBiasLr: Float = decodedPadsPanBiasLr,
        movieContextActive: Boolean = decodedMovieContextActive
    ) {
        decodedPolyphonicDensity = sanitizeFloat(polyphonicDensity, 0f).coerceIn(0f, 1f)
        decodedBansuriMelodyWeight = sanitizeFloat(melodyWeight, 0f).coerceIn(0f, 1f)
        decodedPercussionAirWeight = sanitizeFloat(percussionWeight, 0f).coerceIn(0f, 1f)
        decodedPadsHarmoniumWeight = sanitizeFloat(padsWeight, 0f).coerceIn(0f, 1f)
        decodedVocalCenterWeight = sanitizeFloat(vocalWeight, 0f).coerceIn(0f, 1f)
        decodedKickDholSubWeight = sanitizeFloat(kickWeight, 0f).coerceIn(0f, 1f)
        decodedBansuriPanBiasLr = sanitizeFloat(melodyPanBiasLr, 0f).coerceIn(-1f, 1f)
        decodedPercussionPanBiasLr = sanitizeFloat(percussionPanBiasLr, 0f).coerceIn(-1f, 1f)
        decodedPadsPanBiasLr = sanitizeFloat(padsPanBiasLr, 0f).coerceIn(-1f, 1f)
        decodedMovieContextActive = movieContextActive
    }

    @Synchronized
    fun applyProfile(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        bypass: Boolean,
        clippingGuard: Boolean,
        loudnessMatchedBypass: Boolean = true,
        audioSessionId: Int = attachedSessionId,
        masterXOverride: Float? = null,
        masterYOverride: Float? = null,
        lockedNodes: Set<String> = activeLockedFlowNodes
    ) {
        val anchor = profile.speakerPositions[SpeakerNode.MASTER.key]
        val resolvedMasterX = (masterXOverride ?: anchor?.x ?: liveMasterX).let {
            if (it.isFinite()) it.coerceIn(0.08f, 0.92f) else 0.50f
        }
        val resolvedMasterY = (masterYOverride ?: anchor?.y ?: liveMasterY).let {
            if (it.isFinite()) it.coerceIn(0.08f, 0.92f) else 0.50f
        }
        liveMasterX = resolvedMasterX
        liveMasterY = resolvedMasterY
        activeLockedFlowNodes = lockedNodes

        val isBtTarget = isBluetoothTargetOrRoute(effectiveTarget)
        val targetSession = audioSessionId.coerceAtLeast(0)
        val desiredCount = desiredPreEqBandCount(profile)
        // On Bluetooth output, never release/recreate DynamicsProcessing across track, video, Reel, or EQ-mode switches:
        // keep the active HAL instance attached and apply gain/band updates smoothly in place.
        val keepBtDpAliveInPlace = isBtTarget && isAttached && !usingLegacyFallback && attachedSessionId == 0
        val needsReattach = !isAttached ||
            (!keepBtDpAliveInPlace && (attachedSessionId != targetSession || (!usingLegacyFallback && attachedPreEqBandCount != desiredCount)))
        if (needsReattach) {
            val attachSession = if (isBtTarget) 0 else targetSession
            if (!attach(attachSession, desiredCount) && attachSession != 0) {
                attach(0, desiredCount)
            }
        }
        val effectiveProfile = shapeProfileForDolbySynergy(profile, isDolbySynergyActive)

        // Always update deterministic DSP telemetry & per-channel L/R contour state (zero-alloc)
        val safeBands = if (isAttached && !usingLegacyFallback) {
            attachedPreEqBandCount.coerceIn(10, 15)
        } else {
            desiredCount.coerceIn(10, 15)
        }
        Master360MotionEngine.fillLiveProximityWeightsZeroAlloc(
            profile = effectiveProfile,
            masterX = resolvedMasterX,
            masterY = resolvedMasterY,
            lockedNodes = lockedNodes,
            outWeights = scratchNodeWeights
        )
        fillEffectivePreEqIntoScratch(
            profile = effectiveProfile,
            effectiveTarget = effectiveTarget,
            safeCount = safeBands,
            weights = scratchNodeWeights,
            dolbySynergyActive = isDolbySynergyActive,
            outCutoffs = scratchPreCutoffs,
            outGains = scratchPreGains
        )
        fillPostEqContourIntoScratch(
            profile = effectiveProfile,
            effectiveTarget = effectiveTarget,
            weights = scratchNodeWeights,
            dolbySynergyActive = isDolbySynergyActive,
            outGains = scratchPostGains
        )
        applyMultiBandSoundSeparationZeroAlloc(
            profile = effectiveProfile,
            effectiveTarget = effectiveTarget,
            bandCount = safeBands,
            weights = scratchNodeWeights,
            dolbySynergyActive = isDolbySynergyActive,
            cues = Master360MotionEngine.computeSurroundCues(
                masterX = resolvedMasterX,
                masterY = resolvedMasterY,
                anchor = anchor ?: SpeakerCoordinate(0.50f, 0.50f)
            ),
            applySlew = false
        )
        val previewFlowLr = computeFlowLrDeltaFromWeights(scratchNodeWeights)
        lastAppliedFlowLrDelta = previewFlowLr
        lastAppliedSubWeight = scratchNodeWeights[SpeakerNode.SUB.ordinal]
        lastAppliedFrontRearBias = computeFrontRearBiasFromWeights(scratchNodeWeights)
        val previewPreamp = computeSafePreLimiterHeadroomDb(
            rawPreampDb = effectiveProfile.preampDb,
            profile = effectiveProfile,
            effectiveTarget = effectiveTarget,
            clippingGuard = clippingGuard,
            bandCount = safeBands
        )
        val (previewInL, previewInR) = computeConstantPowerChannelInputGains(
            baseInputGainDb = previewPreamp,
            lrBalance = sanitizeFloat(effectiveProfile.lrBalance, 0f),
            flowLrDelta = previewFlowLr,
            effectiveTarget = effectiveTarget,
            dolbyActive = isDolbySynergyActive,
            soundSeparationEnabled = effectiveProfile.soundSeparationEnabled,
            isCarAudio = isCarAudioRoute
        )
        lastAppliedLeftInputGainDb = previewInL
        lastAppliedRightInputGainDb = previewInR
        lastAppliedSpatialMode = resolveEffectiveSpatialMode(
            profile = effectiveProfile,
            effectiveTarget = effectiveTarget
        )
        if (!bypass) {
            recordPostEqPerChannelDispatch()
        }

        if (!isAttached) return
        inPlaceUpdateCount++

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !usingLegacyFallback) {
            val dp = dynamicsProcessing ?: return
            try {
                if (bypass) {
                    if (loudnessMatchedBypass) {
                        dp.enabled = true
                        applyLoudnessMatchedFlatToDynamicsProcessing(
                            dp = dp,
                            profile = effectiveProfile,
                            effectiveTarget = effectiveTarget,
                            clippingGuard = clippingGuard
                        )
                    } else {
                        dp.enabled = false
                    }
                    return
                }
                if (!dp.enabled) {
                    dp.enabled = true
                }
                applyToDynamicsProcessing(dp, effectiveProfile, effectiveTarget, clippingGuard)
            } catch (t: Throwable) {
                Log.w(TAG, "DynamicsProcessing runtime error, switching to fallback stack: ${t.message}")
                val fallbackSession = attachedSessionId
                release()
                vendorHalFallbackOccurred = true
                if (attachLegacyEffects(fallbackSession)) {
                    usingLegacyFallback = true
                    applyToLegacy(effectiveProfile, effectiveTarget, bypass, clippingGuard, loudnessMatchedBypass)
                }
            }
        } else {
            applyToLegacy(effectiveProfile, effectiveTarget, bypass, clippingGuard, loudnessMatchedBypass)
        }
    }

    internal fun buildEffectivePreEqBands(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        bandCount: Int = desiredPreEqBandCount(profile),
        masterX: Float = liveMasterX,
        masterY: Float = liveMasterY,
        lockedNodes: Set<String> = activeLockedFlowNodes,
        dolbySynergyActive: Boolean = isDolbySynergyActive
    ): List<Pair<Float, Float>> {
        val safeCount = bandCount.coerceIn(10, 15)
        Master360MotionEngine.fillLiveProximityWeightsZeroAlloc(
            profile = profile,
            masterX = masterX,
            masterY = masterY,
            lockedNodes = lockedNodes,
            outWeights = scratchNodeWeights
        )
        fillEffectivePreEqIntoScratch(
            profile = profile,
            effectiveTarget = effectiveTarget,
            safeCount = safeCount,
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbySynergyActive,
            outCutoffs = scratchPreCutoffs,
            outGains = scratchPreGains
        )
        return List(safeCount) { i -> scratchPreCutoffs[i] to scratchPreGains[i] }
    }

    private fun fillEffectivePreEqIntoScratch(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        safeCount: Int,
        weights: FloatArray,
        dolbySynergyActive: Boolean,
        outCutoffs: FloatArray,
        outGains: FloatArray
    ) {
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER
        val deHarsh = sanitizeFloat(profile.spatialDeHarshAmount, 0.60f).coerceIn(0f, 1f)
        val vocalFocus = sanitizeFloat(profile.stereoVocalCenterFocus, 0.68f).coerceIn(0f, 1f)
        val spatialActive = profile.spatializerEnabled || profile.betaDsp == BetaDspMode.MICRO_HAAS_360
        val centerAlloc = weights[SpeakerNode.C.ordinal]
        val subAlloc = weights[SpeakerNode.SUB.ordinal]
        val subDeltaScale = if (dolbySynergyActive) 0.65f else 1.0f
        val gainCap = if (dolbySynergyActive) 3.5f else 12.0f

        when (profile.eqMode) {
            EqMode.TEN_BAND -> {
                val src10 = if (safeCount == 15) EqBandHelper.resample10To15(profile.bands) else profile.bands
                val freqs = if (safeCount == 15) BAND_FREQUENCIES_15 else BAND_FREQUENCIES
                for (i in 0 until safeCount) {
                    outCutoffs[i] = freqs.getOrElse(i) { 16000 }.toFloat()
                    val g = sanitizeFloat(src10.getOrElse(i) { 0f }, 0f)
                    outGains[i] = if (dolbySynergyActive) g.coerceIn(-3.5f, 3.5f) else g
                }
            }
            EqMode.FIFTEEN_BAND -> {
                val raw15 = if (profile.bands15.size == 15) profile.bands15 else EqBandHelper.resample10To15(profile.bands)
                val srcMapped = if (safeCount == 15) raw15 else EqBandHelper.resample15To10(raw15)
                val freqs = if (safeCount == 15) BAND_FREQUENCIES_15 else BAND_FREQUENCIES
                for (i in 0 until safeCount) {
                    outCutoffs[i] = freqs.getOrElse(i) { 16000 }.toFloat()
                    val g = sanitizeFloat(srcMapped.getOrElse(i) { 0f }, 0f)
                    outGains[i] = if (dolbySynergyActive) g.coerceIn(-3.5f, 3.5f) else g
                }
            }
            EqMode.PARAMETRIC -> {
                val sortedPeq = profile.peqBands
                    .sortedBy { it.centerHz.coerceIn(20, 20000) }
                    .let { list ->
                        if (list.size >= safeCount) list
                        else list + EqBandHelper.defaultPeqBandsFrom(profile.bands).drop(list.size).take(safeCount - list.size)
                    }
                if (sortedPeq.size == safeCount) {
                    for (i in 0 until safeCount) {
                        val fHz = sortedPeq[i].centerHz.coerceIn(20, 20000).toFloat()
                        outCutoffs[i] = fHz
                        val evaluated = EqBandHelper.evaluatePeqGainAtHz(sortedPeq, fHz)
                        outGains[i] = if (dolbySynergyActive) evaluated.coerceIn(-3.5f, 3.5f) else evaluated
                    }
                } else {
                    val freqs = if (safeCount == 15) BAND_FREQUENCIES_15 else BAND_FREQUENCIES
                    for (i in 0 until safeCount) {
                        val fHz = freqs.getOrElse(i) { 16000 }.toFloat()
                        outCutoffs[i] = fHz
                        val evaluated = EqBandHelper.evaluatePeqGainAtHz(sortedPeq, fHz)
                        outGains[i] = if (dolbySynergyActive) evaluated.coerceIn(-3.5f, 3.5f) else evaluated
                    }
                }
                // Keep perceptual center frequencies in outCutoffs during tone-shaping below;
                // converted to strictly monotonic DynamicsProcessing upper-edge cutoffs after tone-shaping.
            }
        }

        val excAmount = if (profile.subExciterEnabled && profile.subExciterAmount > 0.01f) {
            val rawExc = sanitizeFloat(profile.subExciterAmount, 0f).coerceIn(0f, 1f)
            if (dolbySynergyActive) rawExc * 0.65f else rawExc
        } else 0f

        for (i in 0 until safeCount) {
            val fc = outCutoffs[i]
            var gain = outGains[i]
            if (profile.speakerProtection && isPhoneSpeaker && fc <= 45f) {
                gain -= 4.5f
            }
            if (profile.bassBoost && fc <= 80f) {
                gain += if (fc <= 45f) 3.8f else 3.0f
            }
            // SUB proximity weight directly shapes 31-80 Hz sub-bass authority
            if (fc <= 90f) {
                val subDelta = (subAlloc - 0.68f) * (if (fc <= 45f) 2.6f else 1.7f) * subDeltaScale
                gain += subDelta
            }
            if (profile.vocalClarity) {
                if (fc in 200f..320f) gain -= 2.0f
                if (fc in 850f..1400f) gain += 1.2f * vocalFocus
                if (fc in 1500f..2600f) gain += 2.2f
            }
            if (fc in 900f..2600f) {
                gain += (centerAlloc - 0.70f) * 1.15f * subDeltaScale
            }
            if (profile.trebleAir && fc >= 6000f) {
                gain += if (fc >= 12000f) 2.2f else 0.8f
            }
            if (excAmount > 0.01f) {
                when {
                    fc in 55f..105f -> gain += 1.7f * excAmount
                    fc in 106f..180f -> gain += 1.2f * excAmount
                    fc in 200f..320f -> gain += if (spatialActive) 0.15f * excAmount else 0.45f * excAmount
                }
            }
            if (isPhoneSpeaker) {
                if (fc in 400f..650f) gain -= 1.05f
                if (fc in 3500f..5000f) gain -= deHarsh * 0.55f
                else if (fc in 1800f..2800f && gain > 1.6f) gain -= deHarsh * 0.28f
            } else if (spatialActive && fc in 3500f..5000f && gain > 2.2f) {
                gain -= deHarsh * 0.36f
            }
            // Volume-Aware Fletcher-Munson Loudness Contour Layer (0 KB overhead)
            val isMicroDriver = isPhoneSpeaker || (effectiveTarget == AudioTarget.BLUETOOTH && isBluetoothEarbudsRoute)
            gain += computeFletcherMunsonOffsetDb(
                freqHz = fc,
                volumeRatio = currentMusicVolumeRatio,
                isMicroDriver = isMicroDriver
            )
            outGains[i] = gain.coerceIn(-gainCap, gainCap)
        }

        // Convert perceptual band centers (e.g. 31..16000 Hz) in-place to true Android DynamicsProcessing
        // upper-edge geometric-midpoint cutoffs ending at 20000 Hz so every band covers its true octave.
        for (i in 0 until safeCount) {
            val rawCutoff = if (i == safeCount - 1) {
                20000f
            } else {
                val f0 = outCutoffs[i].coerceIn(20f, 19800f)
                val f1 = outCutoffs[i + 1].coerceIn(f0, 20000f)
                sqrt((f0 * f1).toDouble()).toFloat()
            }
            val minAllowed = if (i == 0) 20f else outCutoffs[i - 1] + 5f
            outCutoffs[i] = if (i == safeCount - 1) {
                max(rawCutoff, minAllowed).coerceAtMost(20000f)
            } else {
                rawCutoff.coerceIn(minAllowed, 19900f)
            }
        }
    }

    internal fun computeLoudnessMatchGainDb(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        clippingGuard: Boolean
    ): Float {
        val shaped = shapeProfileForDolbySynergy(profile, isDolbySynergyActive)
        val bandCount = desiredPreEqBandCount(shaped).coerceIn(10, 15)
        val preEqBands = buildEffectivePreEqBands(shaped, effectiveTarget, bandCount)
        val effectivePreamp = computeSafePreLimiterHeadroomDb(
            rawPreampDb = shaped.preampDb,
            profile = shaped,
            effectiveTarget = effectiveTarget,
            clippingGuard = clippingGuard,
            bandCount = bandCount
        )
        // Use true active Post-EQ average (including Sound Separation L/R average) so A/B Bypass matches Active DSP
        val postAvg = if (shaped.soundSeparationEnabled) {
            val (postL, postR) = computeSeparatedChannelPostEq(
                profile = shaped,
                effectiveTarget = effectiveTarget,
                dolbySynergyActive = isDolbySynergyActive
            )
            var sum = 0f
            for (i in 0 until minOf(postL.size, postR.size)) {
                sum += (postL[i] + postR[i]) * 0.5f
            }
            if (postL.isNotEmpty()) sum / postL.size else 0f
        } else {
            val postGains = computePostEqContour(shaped, effectiveTarget)
            if (postGains.isNotEmpty()) postGains.average().toFloat() else 0f
        }
        // Perceptual mid-weighted average across active Pre-EQ + Post-EQ + MBC gain
        var preWeightedSum = 0f
        var preWeightTotal = 0f
        for ((freq, gain) in preEqBands) {
            val w = when {
                freq in 250f..4000f -> 1.35f
                freq in 60f..250f -> 0.90f
                else -> 0.55f
            }
            preWeightedSum += gain * w
            preWeightTotal += w
        }
        val preAvg = if (preWeightTotal > 0f) preWeightedSum / preWeightTotal else 0f
        val mbcLift = if (shaped.multibandGlueEnabled && shaped.multibandGlueAmount > 0.01f) {
            val isBt = isBluetoothTargetOrRoute(effectiveTarget)
            val s0 = resolveMbcBandSpec(0, shaped, isBt, dolbySynergyActive = isDolbySynergyActive)
            val s1 = resolveMbcBandSpec(1, shaped, isBt, dolbySynergyActive = isDolbySynergyActive)
            val s2 = resolveMbcBandSpec(2, shaped, isBt, dolbySynergyActive = isDolbySynergyActive)
            val s3 = resolveMbcBandSpec(3, shaped, isBt, dolbySynergyActive = isDolbySynergyActive)
            val weighted = ((s0.postGainDb * 0.25f) + (s1.postGainDb * 0.20f) + (s2.postGainDb * 0.35f) + (s3.postGainDb * 0.20f)) * 0.85f
            when (shaped.masterDsp) {
                MasterDspMode.LATE_NIGHT_LOUDNESS -> maxOf(weighted, 2.0f)
                else -> weighted
            }
        } else if (effectivePreamp < -1.0f && shaped.soundSeparationEnabled) {
            min(abs(effectivePreamp) * 0.72f, 1.6f)
        } else 0f
        val netPerceivedDb = effectivePreamp + (preAvg * 0.55f) + (postAvg * 0.45f) + mbcLift
        return ((netPerceivedDb.coerceIn(-6.0f, 6.0f) * 10f).roundToInt() / 10f)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun applyLoudnessMatchedFlatToDynamicsProcessing(
        dp: DynamicsProcessing,
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        clippingGuard: Boolean
    ) {
        val matchGain = computeLoudnessMatchGainDb(profile, effectiveTarget, clippingGuard)
        val bandCount = attachedPreEqBandCount.coerceIn(10, 15)
        dp.setInputGainbyChannel(0, matchGain)
        dp.setInputGainbyChannel(1, matchGain)

        val flatPre = DynamicsProcessing.Eq(true, true, bandCount)
        val prePairs = buildEffectivePreEqBands(profile, effectiveTarget, bandCount)
        for (i in 0 until bandCount) {
            val freq = prePairs.getOrElse(i) { (BAND_FREQUENCIES.getOrElse(i) { 16000 }.toFloat() to 0f) }.first
            flatPre.setBand(i, DynamicsProcessing.EqBand(true, freq, 0f))
        }
        dp.setPreEqAllChannelsTo(flatPre)

        val mbcOff = DynamicsProcessing.Mbc(true, false, 4)
        val mbcCutoffs = floatArrayOf(160f, 600f, 3500f, 16000f)
        for (b in 0 until 4) {
            mbcOff.setBand(
                b,
                DynamicsProcessing.MbcBand(false, mbcCutoffs[b], 15f, 100f, 1.0f, 0f, 6f, -70f, 1.0f, 0f, 0f)
            )
        }
        dp.setMbcAllChannelsTo(mbcOff)

        val postFreqs = POST_EQ_CUTOFFS_HZ
        val flatPost = DynamicsProcessing.Eq(true, true, POST_EQ_BAND_COUNT)
        for (i in 0 until POST_EQ_BAND_COUNT) {
            flatPost.setBand(i, DynamicsProcessing.EqBand(true, postFreqs[i], 0f))
        }
        // Only used during explicit bypass; never called when Sound Separation or [FLOW] is active
        postEqAllChannelsWriteCount++
        postEqAllChannelsWriteHook?.invoke(FloatArray(POST_EQ_BAND_COUNT))
        dp.setPostEqAllChannelsTo(flatPost)

        val safetyLimiter = DynamicsProcessing.Limiter(true, true, 0, 1.0f, 42.0f, 10.0f, -0.2f, 0.0f)
        dp.setLimiterAllChannelsTo(safetyLimiter)
        resetHardwareWriteCache()
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun applyToDynamicsProcessing(
        dp: DynamicsProcessing,
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        clippingGuard: Boolean
    ) {
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER
        val bandCount = attachedPreEqBandCount.coerceIn(10, 15)
        Master360MotionEngine.fillLiveProximityWeightsZeroAlloc(
            profile = profile,
            masterX = liveMasterX,
            masterY = liveMasterY,
            lockedNodes = activeLockedFlowNodes,
            outWeights = scratchNodeWeights
        )
        fillEffectivePreEqIntoScratch(
            profile = profile,
            effectiveTarget = effectiveTarget,
            safeCount = bandCount,
            weights = scratchNodeWeights,
            dolbySynergyActive = isDolbySynergyActive,
            outCutoffs = scratchPreCutoffs,
            outGains = scratchPreGains
        )

        val effectivePreamp = computeSafePreLimiterHeadroomDb(
            rawPreampDb = profile.preampDb,
            profile = profile,
            effectiveTarget = effectiveTarget,
            clippingGuard = clippingGuard,
            bandCount = bandCount
        )
        val volRatio = sanitizeFloat(currentMusicVolumeRatio, 0.60f).coerceIn(0f, 1f)
        val isMicroDriver = isPhoneSpeaker || (effectiveTarget == AudioTarget.BLUETOOTH && isBluetoothEarbudsRoute)

        val flowLrDelta = computeFlowLrDeltaFromWeights(scratchNodeWeights)
        lastAppliedFlowLrDelta = flowLrDelta
        lastAppliedSubWeight = scratchNodeWeights[SpeakerNode.SUB.ordinal]
        lastAppliedFrontRearBias = computeFrontRearBiasFromWeights(scratchNodeWeights)

        val (leftInputGainDb, rightInputGainDb) = computeConstantPowerChannelInputGains(
            baseInputGainDb = effectivePreamp,
            lrBalance = sanitizeFloat(profile.lrBalance, 0f),
            flowLrDelta = flowLrDelta,
            effectiveTarget = effectiveTarget,
            dolbyActive = isDolbySynergyActive,
            soundSeparationEnabled = profile.soundSeparationEnabled,
            isCarAudio = isCarAudioRoute
        )
        lastAppliedLeftInputGainDb = leftInputGainDb
        lastAppliedRightInputGainDb = rightInputGainDb
        val dbEpsilon = resolvedDbWriteEpsilon(effectiveTarget)
        val isBtTarget = isBluetoothTargetOrRoute(effectiveTarget)
        if (!dp.enabled) {
            dp.enabled = true
        }
        if (lastHwLeftInDb.isNaN() || abs(leftInputGainDb - lastHwLeftInDb) >= dbEpsilon) {
            dp.setInputGainbyChannel(0, leftInputGainDb)
            lastHwLeftInDb = leftInputGainDb
            hardwareBinderWriteExecutedCount++
        } else {
            hardwareBinderWriteSavedCount++
        }
        if (lastHwRightInDb.isNaN() || abs(rightInputGainDb - lastHwRightInDb) >= dbEpsilon) {
            dp.setInputGainbyChannel(1, rightInputGainDb)
            lastHwRightInDb = rightInputGainDb
            hardwareBinderWriteExecutedCount++
        } else {
            hardwareBinderWriteSavedCount++
        }

        val deHarsh = sanitizeFloat(profile.spatialDeHarshAmount, 0.60f).coerceIn(0f, 1f)
        val spatialActive = profile.spatializerEnabled || profile.betaDsp == BetaDspMode.MICRO_HAAS_360

        fillPostEqContourIntoScratch(
            profile = profile,
            effectiveTarget = effectiveTarget,
            weights = scratchNodeWeights,
            dolbySynergyActive = isDolbySynergyActive,
            outGains = scratchPostGains
        )
        applyMultiBandSoundSeparationZeroAlloc(
            profile = profile,
            effectiveTarget = effectiveTarget,
            bandCount = bandCount,
            weights = scratchNodeWeights,
            dolbySynergyActive = isDolbySynergyActive,
            cues = Master360MotionEngine.computeSurroundCues(
                masterX = liveMasterX,
                masterY = liveMasterY,
                anchor = profile.speakerPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.50f, 0.50f)
            ),
            applySlew = false
        )

        // Keep Pre-EQ strictly symmetric for the user's 10/15-Band/PEQ tone curve so the
        // 4-band MBC & Limiter never compress away L/R Sound Separation. All L/R separation
        // happens post-MBC in independent Post-EQ channels (0 = Left, 1 = Right).
        var preEqChanged = (bandCount != lastHwPreEqBandCount)
        if (!preEqChanged) {
            for (i in 0 until bandCount) {
                val prevCutoff = lastHwPreEqCutoffs[i]
                val prevGain = lastHwPreEqGains[i]
                if (prevCutoff.isNaN() ||
                    prevGain.isNaN() ||
                    abs(scratchPreCutoffs[i] - prevCutoff) >= 0.5f ||
                    abs(scratchPreGainsLeft[i] - prevGain) >= dbEpsilon
                ) {
                    preEqChanged = true
                    break
                }
            }
        }
        if (preEqChanged) {
            val preEq = DynamicsProcessing.Eq(true, true, bandCount)
            lastHwPreEqBandCount = bandCount
            for (i in 0 until bandCount) {
                val cutoff = scratchPreCutoffs[i]
                val gain = scratchPreGainsLeft[i]
                preEq.setBand(i, DynamicsProcessing.EqBand(true, cutoff, gain))
                lastHwPreEqCutoffs[i] = cutoff
                lastHwPreEqGains[i] = gain
            }
            dp.setPreEqAllChannelsTo(preEq)
            hardwareBinderWriteExecutedCount++
        } else {
            hardwareBinderWriteSavedCount++
        }

        // 4-Band Multiband Compressor (MBC) Mastering Stage:
        // Full Studio EQ mode unlocks superior sub-bass authority, boxiness suppression, vocal micro-presence,
        // and silky studio air sheen without over-compressing or lowering perceived volume.
        // When MBC Glue is OFF while Sound Separation reserves -2.2 dB pre-limiter headroom, pass clean
        // 1:1 unity-ratio makeup gain through MBC so toggling Glue OFF never causes a sudden volume drop.
        val mbcActive = profile.multibandGlueEnabled && profile.multibandGlueAmount > 0.01f
        val unityMakeupOnly = !mbcActive && profile.soundSeparationEnabled && effectivePreamp < -1.0f
        val unityMakeupDb = if (unityMakeupOnly) min(abs(effectivePreamp) * 0.72f, 1.6f) else 0f
        val mbcStageEnabled = mbcActive || unityMakeupOnly
        val glue = sanitizeFloat(profile.multibandGlueAmount, 0.5f).coerceIn(0f, 1f)
        val punch = sanitizeFloat(profile.transientPunchAmount, 0.5f).coerceIn(0f, 1f)
        val dolbyActive = isDolbySynergyActive
        val subCutoff = if (isPhoneSpeaker) {
            profile.subMonoCutoffHz.toFloat().coerceIn(130f, 150f)
        } else {
            160f
        }
        var mbcSig = 17L
        mbcSig = mbcSig * 31L + (if (mbcActive) 1L else 0L)
        mbcSig = mbcSig * 31L + (if (unityMakeupOnly) 1L else 0L)
        mbcSig = mbcSig * 31L + (unityMakeupDb * 10f).roundToInt()
        mbcSig = mbcSig * 31L + (if (isBtTarget) 1L else 0L)
        mbcSig = mbcSig * 31L + (if (dolbyActive) 1L else 0L)
        mbcSig = mbcSig * 31L + subCutoff.roundToInt()
        mbcSig = mbcSig * 31L + (glue * 20f).roundToInt()
        mbcSig = mbcSig * 31L + (punch * 20f).roundToInt()
        mbcSig = mbcSig * 31L + (deHarsh * 20f).roundToInt()
        mbcSig = mbcSig * 31L + profile.masterDsp.id
        mbcSig = mbcSig * 31L + (if (profile.soundSeparationEnabled) 1L else 0L)
        mbcSig = mbcSig * 31L + (if (profile.vocalClarity) 1L else 0L)
        mbcSig = mbcSig * 31L + (if (profile.trebleAir) 1L else 0L)
        mbcSig = mbcSig * 31L + (if (spatialActive) 1L else 0L)

        if (mbcSig != lastHwMbcSignature) {
            val mbc = DynamicsProcessing.Mbc(true, mbcStageEnabled, 4)
            val mbcCutoffs = floatArrayOf(subCutoff, 600f, 3500f, 20000f)
            for (b in 0 until 4) {
                if (mbcActive) {
                    val spec = resolveMbcBandSpec(
                        bandIndex = b,
                        profile = profile,
                        isBtTarget = isBtTarget,
                        glue = glue,
                        punch = punch,
                        deHarsh = deHarsh,
                        spatialActive = spatialActive,
                        dolbySynergyActive = dolbyActive
                    )
                    mbc.setBand(
                        b,
                        DynamicsProcessing.MbcBand(
                            true,
                            mbcCutoffs[b],
                            spec.attackMs,
                            spec.releaseMs,
                            spec.ratio,
                            spec.thresholdDb,
                            if (dolbyActive) 6f else 5.2f,
                            -70f,
                            1.0f,
                            0f,
                            spec.postGainDb
                        )
                    )
                } else {
                    mbc.setBand(
                        b,
                        DynamicsProcessing.MbcBand(
                            unityMakeupOnly,
                            mbcCutoffs[b],
                            10f,
                            80f,
                            1.0f,
                            0.0f,
                            0.0f,
                            -70f,
                            1.0f,
                            0f,
                            unityMakeupDb
                        )
                    )
                }
            }
            dp.setMbcAllChannelsTo(mbc)
            lastHwMbcSignature = mbcSig
            hardwareBinderWriteExecutedCount++
        } else {
            hardwareBinderWriteSavedCount++
        }

        // Independent Left (ch 0) & Right (ch 1) Post-EQ always applied for real L/R spatial imaging
        // Skip redundant Binder writes when max dB delta < dbEpsilon (0.15 dB on Bluetooth).
        dispatchIndependentPostEqToHardware(dp, forceWrite = false, dbEpsilon = dbEpsilon)

        // True-Peak Limiter guardrail with low-latency attack/release on Bluetooth targets
        val rawCeiling = sanitizeFloat(profile.limiterCeilingDb, -0.5f).coerceIn(-2.0f, -0.1f)
        var safeCeiling = if (spatialActive && (profile.trebleAir || profile.subExciterEnabled)) {
            min(rawCeiling, -0.5f)
        } else {
            rawCeiling
        }
        if (volRatio > 0.85f) {
            val highFactor = ((volRatio - 0.85f) / 0.15f).coerceIn(0f, 1f)
            val highCeiling = if (isMicroDriver) -0.5f - 0.6f * highFactor else -0.5f - 0.35f * highFactor
            safeCeiling = min(safeCeiling, highCeiling).coerceIn(-2.0f, -0.1f)
        }
        lastAppliedLimiterCeilingDb = safeCeiling
        val limiterReleaseMs = if (isBtTarget) 36.0f else 42.0f
        val limiterChanged = lastHwLimiterEnabled != profile.truePeakLimiterEnabled ||
            lastHwLimiterCeilingDb.isNaN() ||
            abs(safeCeiling - lastHwLimiterCeilingDb) >= dbEpsilon ||
            lastHwLimiterReleaseMs.isNaN() ||
            abs(limiterReleaseMs - lastHwLimiterReleaseMs) >= 0.5f
        if (limiterChanged) {
            val limiter = DynamicsProcessing.Limiter(
                true,
                profile.truePeakLimiterEnabled,
                0,
                1.5f,
                limiterReleaseMs,
                8.0f,
                safeCeiling,
                0.0f
            )
            dp.setLimiterAllChannelsTo(limiter)
            lastHwLimiterEnabled = profile.truePeakLimiterEnabled
            lastHwLimiterCeilingDb = safeCeiling
            lastHwLimiterReleaseMs = limiterReleaseMs
            hardwareBinderWriteExecutedCount++
        } else {
            hardwareBinderWriteSavedCount++
        }
    }

    /**
     * Computes the 8-band Post-EQ contour with true Android upper-edge cutoffs:
     * - Band 0 (`120 Hz` -> `0–120 Hz`): Sub / Kick / Dhol (centered, mono-tight)
     * - Band 1 (`220 Hz` -> `120–220 Hz`): Warm Bass Body (centered, untouched by mud carve)
     * - Band 2 (`360 Hz` -> `220–360 Hz`): Mud Carve Pocket (`-2.0 dB` when Sound Separation is ON)
     * - Band 3 (`1100 Hz` -> `360–1100 Hz`): Vocal Core (dead-center `L == R`)
     * - Band 4 (`2800 Hz` -> `1100–2800 Hz`): Lead Melody / Instruments
     * - Band 5 (`5500 Hz` -> `2800–5500 Hz`): Upper Melody / Flute / Guitar / Synth
     * - Band 6 (`10000 Hz` -> `5500–10000 Hz`): Percussion / Hi-Hats / Jhanjhar
     * - Band 7 (`20000 Hz` -> `10000–20000 Hz`): Upper Air & Shimmer
     */
    internal fun computePostEqContour(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget = AudioTarget.BLUETOOTH,
        masterX: Float = liveMasterX,
        masterY: Float = liveMasterY,
        lockedNodes: Set<String> = activeLockedFlowNodes,
        dolbySynergyActive: Boolean = isDolbySynergyActive
    ): FloatArray {
        Master360MotionEngine.fillLiveProximityWeightsZeroAlloc(
            profile = profile,
            masterX = masterX,
            masterY = masterY,
            lockedNodes = lockedNodes,
            outWeights = scratchNodeWeights
        )
        fillPostEqContourIntoScratch(
            profile = profile,
            effectiveTarget = effectiveTarget,
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbySynergyActive,
            outGains = scratchPostGains
        )
        return scratchPostGains.copyOf()
    }

    private fun fillPostEqContourIntoScratch(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        weights: FloatArray,
        dolbySynergyActive: Boolean,
        outGains: FloatArray
    ) {
        outGains.fill(0f)
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER
        val deHarsh = sanitizeFloat(profile.spatialDeHarshAmount, 0.60f).coerceIn(0f, 1f)
        val vocalFocus = sanitizeFloat(profile.stereoVocalCenterFocus, 0.68f).coerceIn(0f, 1f)

        // 1. Master DSP contour mapped across the 8 upper-edge bands
        when (profile.masterDsp) {
            MasterDspMode.STUDIO_GLUE -> {
                outGains[0] += 0.65f; outGains[1] += 0.35f; outGains[4] += 0.40f; outGains[5] += 0.25f; outGains[7] += 0.45f
            }
            MasterDspMode.CLUB_PUNCH -> {
                outGains[0] += 2.0f; outGains[1] += 0.9f; outGains[2] -= 0.4f; outGains[3] -= 0.35f; outGains[6] += 0.55f
            }
            MasterDspMode.CONCERT_HALL_3D -> {
                outGains[0] += 0.65f; outGains[3] += 0.35f; outGains[4] += 0.50f; outGains[5] += 0.45f; outGains[6] += 0.65f; outGains[7] += 1.15f
            }
            MasterDspMode.VOCAL_CLARITY -> {
                outGains[2] -= 1.05f; outGains[3] += 0.95f; outGains[4] += 1.40f; outGains[5] += 0.55f; outGains[6] += 0.35f
            }
            MasterDspMode.REFERENCE_LINEAR -> Unit
            MasterDspMode.CINEMA_SURROUND -> {
                outGains[0] += 1.85f; outGains[2] -= 0.45f; outGains[4] += 0.95f; outGains[5] += 0.45f; outGains[7] += 0.95f
            }
            MasterDspMode.LATE_NIGHT_LOUDNESS -> {
                outGains[0] += 1.60f; outGains[1] += 0.45f; outGains[4] += 0.85f; outGains[5] += 0.65f; outGains[6] += 0.85f; outGains[7] += 1.40f
            }
        }

        // 2. Beta DSP contour (de-harshed so 360 Micro-Haas & Vocal Air never sound metallic)
        when (profile.betaDsp) {
            BetaDspMode.BINAURAL_HRTF_3D -> {
                outGains[0] += 0.25f; outGains[3] += 0.30f; outGains[4] += 0.30f; outGains[7] += 0.55f
            }
            BetaDspMode.ANALOG_TUBE_WARMTH -> {
                outGains[0] += 0.45f; outGains[1] += 0.95f; outGains[2] += 0.35f; outGains[3] += 0.45f; outGains[6] -= 0.35f; outGains[7] -= 0.30f
            }
            BetaDspMode.VOCAL_AIR_EXCITER -> {
                outGains[3] += 0.45f; outGains[4] += 0.50f; outGains[5] += 0.45f; outGains[6] += 0.45f; outGains[7] += 1.45f
            }
            BetaDspMode.DYNAMIC_PHASE_BASS -> {
                outGains[0] += 1.65f; outGains[1] += 0.80f; outGains[2] -= 0.25f
            }
            BetaDspMode.MICRO_HAAS_360 -> {
                outGains[0] += 0.40f; outGains[2] -= 0.30f; outGains[3] += 0.50f; outGains[6] += 0.30f; outGains[7] += 0.95f
            }
            BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH -> {
                outGains[0] += 0.85f; outGains[4] += 0.70f; outGains[5] += 0.55f; outGains[6] += 0.80f
            }
        }

        // 3. 3D Spatial Soundstage + Live Directional Proximity
        val surroundAlloc = ((
            weights[SpeakerNode.SL.ordinal] +
                weights[SpeakerNode.SR.ordinal] +
                weights[SpeakerNode.LR.ordinal] +
                weights[SpeakerNode.RL.ordinal] +
                weights[SpeakerNode.BL.ordinal] +
                weights[SpeakerNode.BR.ordinal]
            ) / 6f)
        val subAlloc = weights[SpeakerNode.SUB.ordinal]
        val frontRearBias = computeFrontRearBiasFromWeights(weights)
        val synergyScale = if (dolbySynergyActive) 0.65f else 1.0f

        if (profile.spatializerEnabled) {
            val maxSafeWidth = if (isPhoneSpeaker) 1.08f.takeIf { dolbySynergyActive } ?: 1.36f else if (dolbySynergyActive) 1.08f else 1.55f
            val maxSafeRoom = if (dolbySynergyActive) 0.12f else if (isPhoneSpeaker) 0.26f else 0.45f
            val effectiveWidth = sanitizeFloat(profile.spatialWidth, 1.15f).coerceIn(0.5f, maxSafeWidth)
            val effectiveRoom = sanitizeFloat(profile.spatialRoomSize, 0.24f).coerceIn(0f, maxSafeRoom)
            val effectiveDepth = sanitizeFloat(profile.spatialDepth, 0.45f).coerceIn(0f, 0.75f)
            val microHaasFactor = (sanitizeFloat(profile.microHaasDelayMs, 0.68f).coerceIn(0.35f, 1.15f) / 1.15f)

            val wideDelta = ((effectiveWidth - 1.0f) * (0.68f + surroundAlloc * 0.48f)).coerceIn(0f, 0.62f)
            // Keep sub-bass (0–120 Hz) mono-anchored weighted by live SUB proximity
            outGains[0] += wideDelta * 0.50f + (subAlloc - 0.68f) * (if (isPhoneSpeaker) 0.90f else 1.35f) * synergyScale
            // Clean 220–360 Hz low-mid reflection build-up without touching warm bass body (120–220 Hz)
            outGains[2] -= effectiveRoom * 0.65f
            // Anchor vocal core (360–1100 Hz)
            outGains[3] += (vocalFocus - 0.5f).coerceIn(0f, 0.45f) * 0.75f + effectiveDepth * 0.25f
            if (isPhoneSpeaker && !profile.soundSeparationEnabled) {
                outGains[3] -= 0.95f + (microHaasFactor * 0.25f)
            }

            val resolvedSpatialMode = resolveEffectiveSpatialMode(profile, effectiveTarget)
            when {
                resolvedSpatialMode == SpatialRenderMode.HYBRID_HRTF_XTC -> {
                    outGains[4] -= deHarsh * (if (isPhoneSpeaker) 0.20f else 0.14f)
                    outGains[5] -= deHarsh * (if (isPhoneSpeaker) 0.22f else 0.16f)
                    outGains[6] += (wideDelta * 0.36f) - (deHarsh * (if (isPhoneSpeaker) 0.22f else 0.20f))
                    outGains[7] += wideDelta * (if (isPhoneSpeaker) 0.85f else 0.90f)
                }
                resolvedSpatialMode == SpatialRenderMode.CROSSTALK_CANCEL || isPhoneSpeaker -> {
                    outGains[4] -= deHarsh * (if (isPhoneSpeaker) 0.18f else 0.16f)
                    outGains[5] -= deHarsh * (if (isPhoneSpeaker) 0.20f else 0.18f)
                    outGains[6] += (wideDelta * 0.38f) - (deHarsh * (if (isPhoneSpeaker) 0.16f else 0.20f))
                    outGains[7] += wideDelta * (if (isPhoneSpeaker) 0.92f else 0.72f)
                }
                else -> {
                    outGains[4] -= deHarsh * 0.10f
                    outGains[5] -= deHarsh * 0.12f
                    outGains[6] += (wideDelta * 0.48f) - (deHarsh * 0.18f)
                    outGains[7] += wideDelta * 0.82f
                }
            }
        } else {
            outGains[0] += (subAlloc - 0.68f) * (if (isPhoneSpeaker) 0.75f else 1.10f) * synergyScale
        }

        // Front (FL/C/FR) vs Rear (BL/BR) depth shaping on Post-EQ presence/air vs warm surround body
        // Full Studio EQ unlocks deeper holographic 3D depth separation on both headphones & phone stereo speakers
        val depthScale = when {
            dolbySynergyActive -> 0.65f
            isPhoneSpeaker -> 1.68f
            else -> 1.52f
        }
        if (abs(frontRearBias) > 0.01f) {
            if (frontRearBias > 0f) {
                outGains[1] -= frontRearBias * 0.50f * depthScale
                outGains[4] += frontRearBias * 1.05f * depthScale
                outGains[5] += frontRearBias * 0.95f * depthScale
                outGains[6] += frontRearBias * 0.75f * depthScale
                outGains[7] += frontRearBias * 1.15f * depthScale
            } else {
                val rearPull = -frontRearBias
                outGains[1] += rearPull * 1.35f * depthScale
                outGains[4] -= rearPull * 1.05f * depthScale
                outGains[5] -= rearPull * 1.20f * depthScale
                outGains[6] -= rearPull * 1.35f * depthScale
                outGains[7] -= rearPull * 1.15f * depthScale
            }
        }

        // Full Studio EQ Mastering Edge (active when standalone, auto-yields when Dolby Atmos Synergy is ON):
        // Tightens bass authority and extends silky 10–20 kHz studio air clarity without sibilant harshness.
        if (!dolbySynergyActive && (profile.spatializerEnabled || profile.soundSeparationEnabled)) {
            if (isPhoneSpeaker) {
                outGains[1] += 0.45f
                outGains[7] += 0.65f
            } else {
                outGains[0] += 0.45f
                outGains[7] += 0.62f
            }
        }

        if (profile.msImagerEnabled && abs(profile.msImagerWidth - 1.0f) > 0.03f) {
            val maxMs = if (dolbySynergyActive) 1.08f else if (isPhoneSpeaker) 1.36f else 1.55f
            val msDelta = (sanitizeFloat(profile.msImagerWidth, 1.0f).coerceIn(0.6f, maxMs) - 1.0f)
                .coerceIn(-0.4f, 0.55f)
            outGains[0] += msDelta * 0.30f
            outGains[4] += msDelta * 0.28f
            outGains[5] += msDelta * 0.25f
            outGains[7] += msDelta * 0.55f
        }

        // 4. Upper-mid / sibilance guardrail: preserve crisp clarity while preventing harshness
        val maxUpperMid = 2.6f - (deHarsh * 0.35f)
        if (outGains[4] > maxUpperMid) {
            outGains[4] = maxUpperMid + (outGains[4] - maxUpperMid) * 0.30f
        }
        if (outGains[5] > maxUpperMid - 0.1f) {
            outGains[5] = (maxUpperMid - 0.1f) + (outGains[5] - (maxUpperMid - 0.1f)) * 0.28f
        }
        if (outGains[6] > maxUpperMid - 0.2f) {
            outGains[6] = (maxUpperMid - 0.2f) + (outGains[6] - (maxUpperMid - 0.2f)) * 0.26f
        }

        for (i in outGains.indices) {
            outGains[i] = sanitizeFloat(outGains[i], 0f).coerceIn(-6.0f, 6.0f)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyToLegacy(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        bypass: Boolean,
        clippingGuard: Boolean = true,
        loudnessMatchedBypass: Boolean = true
    ) {
        val eq = legacyEqualizer ?: return
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER
        try {
            if (bypass) {
                if (loudnessMatchedBypass) {
                    eq.enabled = true
                    val bandCount = eq.numberOfBands.toInt().coerceAtLeast(1)
                    for (b in 0 until bandCount) eq.setBandLevel(b.toShort(), 0.toShort())
                    legacyBassBoost?.enabled = false
                    legacyVirtualizer?.enabled = false
                    val matchDb = computeLoudnessMatchGainDb(profile, effectiveTarget, clippingGuard).coerceAtLeast(0f)
                    legacyLoudness?.enabled = matchDb > 0.05f
                    legacyLoudness?.setTargetGain((matchDb * 100f).roundToInt().coerceIn(0, 600))
                } else {
                    eq.enabled = false
                    legacyBassBoost?.enabled = false
                    legacyVirtualizer?.enabled = false
                    legacyLoudness?.enabled = false
                }
                return
            }

            eq.enabled = true
            legacyBassBoost?.enabled = profile.bassBoost || profile.subExciterEnabled
            // Keep legacy Android Virtualizer disabled on phone speakers (unless strongly widened)
            // and gentle on headphones so it never hollows out midrange or drops perceived volume.
            val allowLegacyVirt = (profile.spatializerEnabled || profile.msImagerEnabled) &&
                (!isPhoneSpeaker || profile.spatialWidth > 1.15f)
            legacyVirtualizer?.enabled = allowLegacyVirt
            legacyLoudness?.enabled = true

            val deHarsh = sanitizeFloat(profile.spatialDeHarshAmount, 0.60f).coerceIn(0f, 1f)
            val spatialActive = profile.spatializerEnabled || profile.betaDsp == BetaDspMode.MICRO_HAAS_360
            val active10Or15: List<Float> = when (profile.eqMode) {
                EqMode.TEN_BAND -> profile.bands
                EqMode.FIFTEEN_BAND -> if (profile.bands15.size == 15) profile.bands15 else EqBandHelper.resample10To15(profile.bands)
                EqMode.PARAMETRIC -> EqBandHelper.peqToBands15(profile.peqBands)
            }
            val srcLast = (active10Or15.size - 1).coerceAtLeast(1)

            val bandCount = eq.numberOfBands.toInt().coerceAtLeast(1)
            val minMb = eq.bandLevelRange[0].toInt()
            val maxMb = eq.bandLevelRange[1].toInt()
            for (b in 0 until bandCount) {
                val mappedIdx = ((b.toFloat() / max(1, bandCount - 1)) * srcLast).toInt().coerceIn(0, srcLast)
                var g = sanitizeFloat(active10Or15.getOrElse(mappedIdx) { 0f }, 0f)
                if (spatialActive && mappedIdx >= (srcLast * 0.7f).toInt() && g > 1.8f) {
                    g -= deHarsh * 0.75f
                }
                val gainMb = (g * 100f).roundToInt().coerceIn(minMb, maxMb)
                eq.setBandLevel(b.toShort(), gainMb.toShort())
            }

            legacyBassBoost?.let { bb ->
                if (bb.strengthSupported) {
                    val strength = when {
                        profile.bassBoost -> if (isPhoneSpeaker) 320 else 560
                        profile.subExciterEnabled -> (profile.subExciterAmount * (if (isPhoneSpeaker) 280f else 480f)).roundToInt()
                        else -> 0
                    }.coerceIn(0, 1000)
                    bb.setStrength(strength.toShort())
                }
            }

            legacyVirtualizer?.let { virt ->
                if (virt.strengthSupported) {
                    val maxVirt = if (isPhoneSpeaker) 140 else 240
                    val normWidth = ((profile.spatialWidth - 0.5f) / 1.5f).coerceIn(0f, 1f)
                    val strength = if (allowLegacyVirt) {
                        (normWidth * maxVirt.toFloat()).roundToInt().coerceIn(0, maxVirt)
                    } else {
                        0
                    }
                    virt.setStrength(strength.toShort())
                }
            }

            legacyLoudness?.let { loud ->
                val targetGainMb = when (profile.masterDsp) {
                    MasterDspMode.LATE_NIGHT_LOUDNESS -> 320
                    MasterDspMode.CLUB_PUNCH -> 240
                    else -> ((profile.preampDb + 2.5f) * 100f).roundToInt().coerceIn(100, 260)
                }
                loud.setTargetGain(targetGainMb)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Legacy fallback DSP update error: ${t.message}")
        }
    }

    @Synchronized
    fun release() {
        runCatching {
            dynamicsProcessing?.setControlStatusListener(null)
            dynamicsProcessing?.enabled = false
            dynamicsProcessing?.release()
        }
        dynamicsProcessing = null
        runCatching {
            legacyEqualizer?.setControlStatusListener(null)
            legacyEqualizer?.enabled = false
            legacyEqualizer?.release()
        }
        legacyEqualizer = null
        runCatching {
            legacyBassBoost?.enabled = false
            legacyBassBoost?.release()
        }
        legacyBassBoost = null
        runCatching {
            legacyVirtualizer?.enabled = false
            legacyVirtualizer?.release()
        }
        legacyVirtualizer = null
        runCatching {
            legacyLoudness?.enabled = false
            legacyLoudness?.release()
        }
        legacyLoudness = null
        isAttached = false
        usingLegacyFallback = false
        oemControlLost = false
        attachedSessionId = 0
        attachedPreEqBandCount = 10
        resetHardwareWriteCache()
    }

    internal data class FlowChannelMixWeights(
        val lrStageBias: Float,
        val centerWeight: Float,
        val subWeight: Float,
        val surroundWeight: Float
    )

    internal fun computeFlowChannelMixWeights(profile: DeviceProfile): FlowChannelMixWeights {
        val route = profile.customRoute
        val pcts = profile.speakerNodePercentages
        fun weightOf(key: String): Float {
            if (route.isNotEmpty() && !route.contains(key)) return 0f
            val pct = pcts[key] ?: ((profile.speakerNodeGains[key] ?: 1.0f) * 100f).roundToInt()
            return (pct.coerceIn(0, 100) / 100f)
        }
        val leftSum = weightOf("L") + weightOf("FL") + weightOf("SL") + weightOf("LR") + weightOf("BL")
        val rightSum = weightOf("R") + weightOf("FR") + weightOf("SR") + weightOf("RL") + weightOf("BR")
        val lrTotal = leftSum + rightSum
        val lrBias = if (lrTotal > 0.01f) ((rightSum - leftSum) / lrTotal).coerceIn(-1f, 1f) else 0f
        val centerW = weightOf("C")
        val subW = weightOf("SUB")
        val surroundW = ((weightOf("SL") + weightOf("SR") + weightOf("BL") + weightOf("BR") + weightOf("LR") + weightOf("RL")) / 6f)
            .coerceIn(0f, 1f)
        return FlowChannelMixWeights(
            lrStageBias = lrBias,
            centerWeight = centerW,
            subWeight = subW,
            surroundWeight = surroundW
        )
    }

    /**
     * Real-time, zero-allocation 360° surround pan, Front-vs-Rear depth, Sub-bass weight, and
     * pinna HRTF modulator driven by the live moving `MASTER` position (`masterX`, `masterY`).
     * Deduplicates hardware Binder IPC calls so audioserver never stalls or drops video frames.
     */
    @Synchronized
    fun applyMaster360Position(
        masterX: Float,
        masterY: Float,
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        bypass: Boolean,
        clippingGuard: Boolean
    ) {
        if (bypass) return
        val prevMasterX = liveMasterX
        val prevMasterY = liveMasterY
        val safeX = if (masterX.isFinite()) masterX.coerceIn(0.08f, 0.92f) else 0.50f
        val safeY = if (masterY.isFinite()) masterY.coerceIn(0.08f, 0.92f) else 0.50f
        val jumpDist = kotlin.math.hypot(safeX - prevMasterX, safeY - prevMasterY)
        liveMasterX = safeX
        liveMasterY = safeY

        val dolbyActive = isDolbySynergyActive
        val effectiveProfile = shapeProfileForDolbySynergy(profile, dolbyActive)
        val bandCount = attachedPreEqBandCount.coerceIn(10, 15)

        Master360MotionEngine.fillLiveProximityWeightsZeroAlloc(
            profile = effectiveProfile,
            masterX = safeX,
            masterY = safeY,
            lockedNodes = activeLockedFlowNodes,
            outWeights = scratchNodeWeights
        )
        val flowLrDelta = computeFlowLrDeltaFromWeights(scratchNodeWeights)
        val subWeight = scratchNodeWeights[SpeakerNode.SUB.ordinal]
        val frontRearBias = computeFrontRearBiasFromWeights(scratchNodeWeights)
        lastAppliedFlowLrDelta = flowLrDelta
        lastAppliedSubWeight = subWeight
        lastAppliedFrontRearBias = frontRearBias

        val anchor = effectiveProfile.speakerPositions[SpeakerNode.MASTER.key]
        val cues = Master360MotionEngine.computeSurroundCues(
            masterX = safeX,
            masterY = safeY,
            anchor = anchor ?: SpeakerCoordinate(0.50f, 0.50f)
        )

        fillEffectivePreEqIntoScratch(
            profile = effectiveProfile,
            effectiveTarget = effectiveTarget,
            safeCount = bandCount,
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbyActive,
            outCutoffs = scratchPreCutoffs,
            outGains = scratchPreGains
        )
        fillPostEqContourIntoScratch(
            profile = effectiveProfile,
            effectiveTarget = effectiveTarget,
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbyActive,
            outGains = scratchPostGains
        )
        // Slew smoothly on small continuous 12.5 Hz motion ticks; snap cleanly on large drags/teleports
        val shouldSlew = jumpDist < 0.14f
        applyMultiBandSoundSeparationZeroAlloc(
            profile = effectiveProfile,
            effectiveTarget = effectiveTarget,
            bandCount = bandCount,
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbyActive,
            cues = cues,
            applySlew = shouldSlew
        )

        val effectivePreamp = computeSafePreLimiterHeadroomDb(
            rawPreampDb = effectiveProfile.preampDb,
            profile = effectiveProfile,
            effectiveTarget = effectiveTarget,
            clippingGuard = clippingGuard,
            bandCount = bandCount
        )

        val panCoupling = if (effectiveTarget == AudioTarget.PHONE_SPEAKER) 1.35f else 1.22f
        val combinedFlowLr = (flowLrDelta * panCoupling + cues.lrPanOffset * 1.15f).coerceIn(-1.0f, 1.0f)
        val (leftInDb, rightInDb) = computeConstantPowerChannelInputGains(
            baseInputGainDb = effectivePreamp,
            lrBalance = sanitizeFloat(effectiveProfile.lrBalance, 0f),
            flowLrDelta = combinedFlowLr,
            effectiveTarget = effectiveTarget,
            dolbyActive = dolbyActive,
            soundSeparationEnabled = effectiveProfile.soundSeparationEnabled,
            isCarAudio = isCarAudioRoute
        )
        lastAppliedLeftInputGainDb = leftInDb
        lastAppliedRightInputGainDb = rightInDb
        lastAppliedSpatialMode = resolveEffectiveSpatialMode(effectiveProfile, effectiveTarget)
        recordPostEqPerChannelDispatch()

        val dp = dynamicsProcessing ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return

        try {
            val dbEpsilon = resolvedDbWriteEpsilon(effectiveTarget)
            if (!dp.enabled) {
                dp.enabled = true
            }
            if (lastHwLeftInDb.isNaN() || abs(leftInDb - lastHwLeftInDb) >= dbEpsilon) {
                dp.setInputGainbyChannel(0, leftInDb)
                lastHwLeftInDb = leftInDb
                hardwareBinderWriteExecutedCount++
            } else {
                hardwareBinderWriteSavedCount++
            }
            if (lastHwRightInDb.isNaN() || abs(rightInDb - lastHwRightInDb) >= dbEpsilon) {
                dp.setInputGainbyChannel(1, rightInDb)
                lastHwRightInDb = rightInDb
                hardwareBinderWriteExecutedCount++
            } else {
                hardwareBinderWriteSavedCount++
            }

            // Keep Pre-EQ strictly symmetric for the user's tone curve; only dispatch over Binder
            // when a Pre-EQ band changed >= dbEpsilon (0.15 dB on Bluetooth, 0.03 dB otherwise).
            var preEqChanged = (bandCount != lastHwPreEqBandCount)
            if (!preEqChanged) {
                for (i in 0 until bandCount) {
                    val prevCutoff = lastHwPreEqCutoffs[i]
                    val prevGain = lastHwPreEqGains[i]
                    if (prevCutoff.isNaN() ||
                        prevGain.isNaN() ||
                        abs(scratchPreCutoffs[i] - prevCutoff) >= 0.5f ||
                        abs(scratchPreGainsLeft[i] - prevGain) >= dbEpsilon
                    ) {
                        preEqChanged = true
                        break
                    }
                }
            }
            if (preEqChanged) {
                val preEq = DynamicsProcessing.Eq(true, true, bandCount)
                lastHwPreEqBandCount = bandCount
                for (i in 0 until bandCount) {
                    val cutoff = scratchPreCutoffs[i]
                    val gain = scratchPreGainsLeft[i]
                    preEq.setBand(i, DynamicsProcessing.EqBand(true, cutoff, gain))
                    lastHwPreEqCutoffs[i] = cutoff
                    lastHwPreEqGains[i] = gain
                }
                dp.setPreEqAllChannelsTo(preEq)
                hardwareBinderWriteExecutedCount++
            } else {
                hardwareBinderWriteSavedCount++
            }

            // Always apply independent Left (ch 0) & Right (ch 1) Post-EQ after the 4-band MBC
            // so Sound Separation & 360° imaging are never compressed back together.
            dispatchIndependentPostEqToHardware(dp, forceWrite = false, dbEpsilon = dbEpsilon)
        } catch (t: Throwable) {
            Log.w(TAG, "Master 360° live surround update skipped: ${t.message}")
        }
    }

    private fun recordPostEqPerChannelDispatch() {
        postEqPerChannelWriteCount += 2
        postEqChannelWriteHook?.let { hook ->
            hook.invoke(0, scratchPostGainsLeft.copyOf())
            hook.invoke(1, scratchPostGainsRight.copyOf())
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun ensureReusablePostEqContainers() {
        if (reusablePostEqL == null || reusablePostEqBandsL == null) {
            val eqL = DynamicsProcessing.Eq(true, true, POST_EQ_BAND_COUNT)
            val bandsL = Array(POST_EQ_BAND_COUNT) { i ->
                DynamicsProcessing.EqBand(true, POST_EQ_CUTOFFS_HZ[i], 0f).also { eqL.setBand(i, it) }
            }
            reusablePostEqL = eqL
            reusablePostEqBandsL = bandsL
        }
        if (reusablePostEqR == null || reusablePostEqBandsR == null) {
            val eqR = DynamicsProcessing.Eq(true, true, POST_EQ_BAND_COUNT)
            val bandsR = Array(POST_EQ_BAND_COUNT) { i ->
                DynamicsProcessing.EqBand(true, POST_EQ_CUTOFFS_HZ[i], 0f).also { eqR.setBand(i, it) }
            }
            reusablePostEqR = eqR
            reusablePostEqBandsR = bandsR
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun dispatchIndependentPostEqToHardware(
        dp: DynamicsProcessing,
        forceWrite: Boolean = false,
        dbEpsilon: Float = STANDARD_DB_WRITE_EPSILON_DB
    ) {
        if (!dp.enabled) {
            dp.enabled = true
        }
        var leftChanged = forceWrite
        var rightChanged = forceWrite
        if (!forceWrite) {
            for (i in 0 until POST_EQ_BAND_COUNT) {
                val prevL = lastHwPostEqLeft[i]
                if (prevL.isNaN() || abs(scratchPostGainsLeft[i] - prevL) >= dbEpsilon) {
                    leftChanged = true
                }
                val prevR = lastHwPostEqRight[i]
                if (prevR.isNaN() || abs(scratchPostGainsRight[i] - prevR) >= dbEpsilon) {
                    rightChanged = true
                }
            }
        }
        if (leftChanged || rightChanged) {
            ensureReusablePostEqContainers()
        }
        if (leftChanged) {
            val postEqL = reusablePostEqL!!
            val bandsL = reusablePostEqBandsL!!
            for (i in 0 until POST_EQ_BAND_COUNT) {
                val gL = scratchPostGainsLeft[i]
                val band = bandsL[i]
                band.isEnabled = true
                band.cutoffFrequency = POST_EQ_CUTOFFS_HZ[i]
                band.gain = gL
                postEqL.setBand(i, band)
                lastHwPostEqLeft[i] = gL
            }
            dp.setPostEqByChannelIndex(0, postEqL)
            hardwareBinderWriteExecutedCount++
            postEqReusableDispatchCount++
        } else {
            hardwareBinderWriteSavedCount++
        }
        if (rightChanged) {
            val postEqR = reusablePostEqR!!
            val bandsR = reusablePostEqBandsR!!
            for (i in 0 until POST_EQ_BAND_COUNT) {
                val gR = scratchPostGainsRight[i]
                val band = bandsR[i]
                band.isEnabled = true
                band.cutoffFrequency = POST_EQ_CUTOFFS_HZ[i]
                band.gain = gR
                postEqR.setBand(i, band)
                lastHwPostEqRight[i] = gR
            }
            dp.setPostEqByChannelIndex(1, postEqR)
            hardwareBinderWriteExecutedCount++
            postEqReusableDispatchCount++
        } else {
            hardwareBinderWriteSavedCount++
        }
    }

    /**
     * Resolves the effective spatial render mode for hardware DSP:
     * Automatically switches `BINAURAL` (`Binaural HRTF`) to `CROSSTALK_CANCEL` (`Speaker XTC Wide`)
     * on `PHONE_SPEAKER` whenever AI Access is ON.
     */
    internal fun resolveEffectiveSpatialMode(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        aiAccessEnabled: Boolean = com.example.audio.StudioAudioRuntime.aiAccessEnabled
    ): SpatialRenderMode {
        return if (effectiveTarget == AudioTarget.PHONE_SPEAKER &&
            aiAccessEnabled &&
            profile.spatialMode == SpatialRenderMode.BINAURAL
        ) {
            SpatialRenderMode.CROSSTALK_CANCEL
        } else {
            profile.spatialMode
        }
    }

    /**
     * Computes pre-limiter input headroom (dB) before channel panning:
     * - Reserves `-2.2 dB` when Sound Separation is ON so `±3.0..±3.8 dB` Post-EQ L/R peaks never slam
     *   the `10:1` True-Peak Limiter (`linkGroup = 0`) and collapse stereo contrast.
     * - Tightens headroom automatically above `85%` system volume (especially on micro-drivers).
     */
    internal fun computeSafePreLimiterHeadroomDb(
        rawPreampDb: Float,
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        clippingGuard: Boolean,
        bandCount: Int = attachedPreEqBandCount.coerceIn(10, 15)
    ): Float {
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER
        var effectivePreamp = sanitizeFloat(rawPreampDb, -1.0f).coerceIn(-6.0f, 0.0f)
        if (clippingGuard) {
            var maxBoost = 0f
            for (i in 0 until bandCount) {
                if (scratchPreGains[i] > maxBoost) maxBoost = scratchPreGains[i]
            }
            if (profile.bassBoost) maxBoost = max(maxBoost, 5.0f)
            if (profile.vocalClarity) maxBoost = max(maxBoost, 3.0f)
            if (profile.trebleAir) maxBoost = max(maxBoost, 3.0f)
            if (profile.masterDsp == MasterDspMode.CLUB_PUNCH && profile.bassBoost && profile.subExciterEnabled) {
                maxBoost = max(maxBoost, 6.2f)
            }
            if (maxBoost + effectivePreamp > 0f) {
                val dynamicTrim = if (maxBoost > 6.5f) {
                    (-maxBoost * 0.34f).coerceIn(-3.6f, 0.0f)
                } else {
                    (-maxBoost * 0.25f).coerceIn(-1.6f, 0.0f)
                }
                if (dynamicTrim < effectivePreamp) {
                    effectivePreamp = dynamicTrim
                }
            }
        }
        if (profile.soundSeparationEnabled && effectivePreamp > SOUND_SEPARATION_HEADROOM_DB) {
            effectivePreamp = SOUND_SEPARATION_HEADROOM_DB
        }
        val volRatio = sanitizeFloat(currentMusicVolumeRatio, 0.60f).coerceIn(0f, 1f)
        val isMicroDriver = isPhoneSpeaker || (effectiveTarget == AudioTarget.BLUETOOTH && isBluetoothEarbudsRoute)
        if (volRatio > 0.85f) {
            val highFactor = ((volRatio - 0.85f) / 0.15f).coerceIn(0f, 1f)
            val highVolPreampCap = when {
                profile.soundSeparationEnabled && isMicroDriver -> SOUND_SEPARATION_HEADROOM_DB - 1.0f * highFactor
                profile.soundSeparationEnabled -> SOUND_SEPARATION_HEADROOM_DB - 0.7f * highFactor
                isMicroDriver -> -1.2f - 0.8f * highFactor
                else -> -1.0f - 0.5f * highFactor
            }
            if (effectivePreamp > highVolPreampCap) {
                effectivePreamp = highVolPreampCap.coerceIn(-6.0f, 0.0f)
            }
        }
        return effectivePreamp
    }

    /**
     * Constant-power Left (`ch 0`) and Right (`ch 1`) input gain panning across `setInputGainbyChannel`.
     * - Prevents perceived volume drops when `MASTER` moves off-center.
     * - Allows up to `±3.5 dB` constant-power panning on Headphones/BT/Wired, `±2.4 dB` on
     *   `PHONE_SPEAKER` when `soundSeparationEnabled == true` (`±1.5 dB` when OFF), and `±1.5 dB`
     *   cap on `CAR_AUDIO` and under Dolby Atmos Synergy.
     */
    internal fun computeConstantPowerChannelInputGains(
        baseInputGainDb: Float,
        lrBalance: Float,
        flowLrDelta: Float,
        effectiveTarget: AudioTarget,
        dolbyActive: Boolean,
        soundSeparationEnabled: Boolean = true,
        isCarAudio: Boolean = isCarAudioRoute
    ): Pair<Float, Float> {
        val maxPanDb = when {
            isCarAudio || dolbyActive -> 1.5f
            effectiveTarget == AudioTarget.PHONE_SPEAKER -> if (soundSeparationEnabled) 2.4f else 1.5f
            else -> 3.5f
        }
        val flowWeight = if (soundSeparationEnabled) 1.0f else 0.90f
        val panNorm = (sanitizeFloat(lrBalance, 0f) * 0.85f + sanitizeFloat(flowLrDelta, 0f) * flowWeight)
            .coerceIn(-1.0f, 1.0f)
        // Constant-power law: boost closer ear while attenuating opposite ear symmetrically
        // so total RMS energy (L^2 + R^2) stays constant with zero volume dip.
        val halfOffsetDb = panNorm * maxPanDb
        val energyCompDb = -0.18f * abs(panNorm) * (maxPanDb / 3.5f)
        val leftDb = (baseInputGainDb - halfOffsetDb + energyCompDb).coerceIn(-9.0f, 2.0f)
        val rightDb = (baseInputGainDb + halfOffsetDb + energyCompDb).coerceIn(-9.0f, 2.0f)
        return leftDb to rightDb
    }

    /**
     * Zero-allocation 4-zone Multi-Band Sound Separation + True Front/Rear Pinna Positioning across
     * independent Left (`ch 0`) and Right (`ch 1`) **Post-EQ** channels ONLY (after 4-band MBC):
     * 1. **Mud Carve (Both Channels, `220–320 Hz`):** `-2.2 dB` so bass and vocals separate cleanly.
     * 2. **Vocals (`C` — `350 Hz–3.0 kHz`):** Centered equally on L & R (`+1.8 dB` presence, `L == R`).
     * 3. **Bass / Dhol (`SUB` — `35–140 Hz`):** Centered mono-tight (`+2.2 dB`, `L == R`; high-pass cut `> 75 Hz` on `PHONE_SPEAKER`).
     * 4. **Melody / Flute / Synths (`INST` — `1.0–5.5 kHz`):** Strong complementary L/R Post-EQ contrast
     *    (`+3.0 dB` active side, `-3.0 dB` opposite side; clamped to `±3.5 dB` only when Dolby Atmos Synergy is ON).
     * 5. **Percussion / Hi-Hats / Jhanjhar (`AIR` — `6.5–16 kHz`):** Opposite complementary L/R tilt
     *    (`+2.4 dB` / `-2.0 dB`) so percussion opens wide outside the center vocals.
     */
    private fun applyMultiBandSoundSeparationZeroAlloc(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget = AudioTarget.BLUETOOTH,
        bandCount: Int,
        weights: FloatArray,
        dolbySynergyActive: Boolean,
        cues: Master360MotionEngine.SurroundAcousticCues?,
        applySlew: Boolean = false
    ) {
        val preCap = if (dolbySynergyActive) 3.5f else 12.0f
        val postCap = if (dolbySynergyActive) 3.5f else 6.0f
        val cueScale = if (dolbySynergyActive) 0.58f else 1.0f
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER

        val frontRearBias = computeFrontRearBiasFromWeights(weights)
        val frontPull = frontRearBias.coerceAtLeast(0f) / 0.75f
        val rearPull = (-frontRearBias).coerceAtLeast(0f) / 0.75f
        val subWeight = weights[SpeakerNode.SUB.ordinal].coerceIn(0f, 1.35f)
        val subProximityDb = ((subWeight - 0.55f).coerceIn(0f, 0.80f) / 0.80f * 1.4f) * cueScale

        val isDenseMix = profile.soundSeparationEnabled && decodedPolyphonicDensity > DENSE_MIX_DENSITY_THRESHOLD

        // Mud Carve Pocket (Band 2: 220–360 Hz ONLY — NEVER Band 0 or Band 1):
        // - PHONE_SPEAKER: deep box-resonance mud carve (-3.2 dB normal, -3.6 dB when polyphonicDensity > 0.65f)
        // - Headphones/BT/Wired/Car: -2.0 dB normal, deepened to -2.6 dB when polyphonicDensity > 0.65f
        val baseMudDb = if (isPhoneSpeaker) {
            if (isDenseMix) -3.60f else -3.20f
        } else {
            if (isDenseMix) -2.60f else -2.00f
        }
        val mudCarveDb = if (profile.soundSeparationEnabled) {
            baseMudDb * (if (dolbySynergyActive) 0.75f else 1.0f)
        } else {
            0f
        }
        lastAppliedMudCarveDb = mudCarveDb

        // Base 8-band Post-EQ contour (120, 220, 360, 1100, 2800, 5500, 10000, 20000 Hz upper edges)
        // with true Front vs Rear psychoacoustic pinna shadowing & SUB proximity
        for (i in 0 until POST_EQ_BAND_COUNT) {
            val pinnaDelta = when (i) {
                0 -> if (isPhoneSpeaker && profile.soundSeparationEnabled) 0f else subProximityDb // 0–120 Hz Sub/Kick/Dhol
                1 -> (rearPull * 1.25f + (cues?.rearWarmthDb ?: 0f) * 0.50f) * cueScale // 120–220 Hz Warm Bass Body / Rear Envelopment
                2 -> mudCarveDb // 220–360 Hz Mud Carve Pocket (L == R)
                3 -> (frontPull * 0.32f - rearPull * 0.52f) * cueScale // 360–1100 Hz Vocal Core Distance Depth (strictly L == R)
                4 -> (frontPull * 1.65f - rearPull * 1.70f + (cues?.rearPinnaShadeDb ?: 0f) * 0.42f) * cueScale // 1100–2800 Hz Lead Melody
                5 -> (frontPull * 1.55f - rearPull * 2.05f + (cues?.rearPinnaShadeDb ?: 0f) * 0.48f) * cueScale // 2800–5500 Hz Upper Melody
                6 -> (frontPull * 1.35f - rearPull * 2.45f + (cues?.rearPinnaShadeDb ?: 0f) * 0.56f) * cueScale // 5500–10000 Hz Percussion / Hi-Hats
                7 -> (frontPull * 1.25f - rearPull * 2.50f + (cues?.frontAirBoostDb ?: 0f) * 0.48f) * cueScale // 10000–20000 Hz Upper Air & Shimmer
                else -> 0f
            }
            val basePost = (scratchPostGains[i] + pinnaDelta).coerceIn(-postCap, postCap)
            scratchPostGains[i] = basePost
            scratchPostGainsLeft[i] = basePost
            scratchPostGainsRight[i] = basePost
        }

        // Keep Pre-EQ strictly symmetric across L and R so the 4-band MBC never collapses separation
        for (i in 0 until bandCount) {
            val basePre = scratchPreGains[i].coerceIn(-preCap, preCap)
            scratchPreGainsLeft[i] = basePre
            scratchPreGainsRight[i] = basePre
        }

        val wC = weights[SpeakerNode.C.ordinal]
        val wSUB = weights[SpeakerNode.SUB.ordinal]
        val wBL = weights[SpeakerNode.BL.ordinal]
        val wBR = weights[SpeakerNode.BR.ordinal]
        val wFL = weights[SpeakerNode.FL.ordinal]
        val wFR = weights[SpeakerNode.FR.ordinal]
        val wL = weights[SpeakerNode.L.ordinal]
        val wR = weights[SpeakerNode.R.ordinal]
        val wSL = weights[SpeakerNode.SL.ordinal]
        val wSR = weights[SpeakerNode.SR.ordinal]

        if (!profile.soundSeparationEnabled) {
            lastAppliedVocalCenterAnchorDb = 0f
            lastAppliedBassSubAnchorDb = 0f
            lastAppliedBassDrumPunchDb = 0f
            lastAppliedInstLrPanDb = 0f
            lastAppliedAirSurroundDb = 0f
            lastAppliedForegroundMarginScale = 1.0f
            val baseMs = sanitizeFloat(profile.msImagerWidth, 1.0f)
            lastAppliedEffectiveMsWidth = if (dolbySynergyActive) baseMs.coerceIn(0.60f, 1.08f) else baseMs.coerceIn(0.60f, 1.60f)
            // Even when Sound Separation is OFF, still apply gentle same-direction L/R Post-EQ panning on Bands 4–5
            val rawLr = (((wFR + wR) - (wFL + wL)) * 0.5f).coerceIn(-0.85f, 0.85f)
            val gentlePan = (rawLr * 1.65f * cueScale).coerceIn(-1.65f, 1.65f)
            scratchPostGainsLeft[4] = (scratchPostGainsLeft[4] - gentlePan).coerceIn(-postCap, postCap)
            scratchPostGainsRight[4] = (scratchPostGainsRight[4] + gentlePan).coerceIn(-postCap, postCap)
            scratchPostGainsLeft[5] = (scratchPostGainsLeft[5] - gentlePan * 0.85f).coerceIn(-postCap, postCap)
            scratchPostGainsRight[5] = (scratchPostGainsRight[5] + gentlePan * 0.85f).coerceIn(-postCap, postCap)
            if (applySlew) slewPostEqZeroAlloc(postCap) else snapshotSlewedPostEqZeroAlloc()
            return
        }

        val locked = activeLockedFlowNodes
        val sepMode = profile.effectiveSoundSeparationMode
        val vocalDecodedLift = if (!locked.contains(SpeakerNode.C.key)) decodedVocalCenterWeight * 0.30f * trainedVocalWeight else 0f
        val sub808DecodedLift = if (!locked.contains(SpeakerNode.SUB.key)) decodedSubBass808Weight * 0.42f * trainedSubBassWeight else 0f
        val kickDecodedLift = if (!locked.contains(SpeakerNode.SUB.key)) {
            max(decodedKickDholSubWeight * 0.42f, sub808DecodedLift)
        } else {
            0f
        }
        val instDecodedPan = if (!locked.contains(SpeakerNode.FL.key) && !locked.contains(SpeakerNode.FR.key)) {
            val rawBias = decodedBansuriPanBiasLr
            if (decodedBansuriMelodyWeight >= 0.35f && abs(rawBias) >= 0.05f) {
                val sign = if (rawBias >= 0f) 1f else -1f
                val normalizedLateral = (0.62f + abs(rawBias) * 0.65f).coerceIn(0.62f, 1.0f)
                sign * normalizedLateral * decodedBansuriMelodyWeight.coerceIn(0.48f, 1.0f)
            } else {
                decodedBansuriMelodyWeight * rawBias
            }
        } else {
            0f
        }
        val airDecodedLift = if (!locked.contains(SpeakerNode.SL.key) && !locked.contains(SpeakerNode.SR.key)) {
            (decodedPercussionAirWeight * 0.48f + decodedPadsHarmoniumWeight * 0.22f) * trainedAirPercussionWeight
        } else {
            0f
        }

        // Dense-Mix Priority Separation: scale L/R Post-EQ pan contrast on Bands 4–5 & 6–7 by the
        // confidence margin between foreground melody/percussion and the competing background pad layer.
        val melodyPanPriority: Float
        val airPanPriority: Float
        if (isDenseMix && decodedPadsHarmoniumWeight > 0.05f) {
            val melodyMargin = (decodedBansuriMelodyWeight - decodedPadsHarmoniumWeight).coerceIn(0f, 1f)
            val airMargin = (decodedPercussionAirWeight - decodedPadsHarmoniumWeight).coerceIn(0f, 1f)
            melodyPanPriority = (0.46f + 0.54f * (melodyMargin / 0.18f).coerceIn(0f, 1f)).coerceIn(0.46f, 1.0f)
            airPanPriority = (0.46f + 0.54f * (airMargin / 0.18f).coerceIn(0f, 1f)).coerceIn(0.46f, 1.0f)
        } else {
            melodyPanPriority = 1.0f
            airPanPriority = 1.0f
        }
        lastAppliedForegroundMarginScale = max(melodyPanPriority, airPanPriority)

        val isMovieMode = decodedMovieContextActive || sepMode == com.example.model.SoundSeparationMode.CINEMA_SPATIAL

        // 1. Vocal Core / Movie Dialogue (Band 3: 360–1100 Hz): Locked dead-center (L == R)
        //    PHONE_SPEAKER: +1.8..+2.35 dB forward vocal anchor; Headphones/BT/Wired: +1.4..+2.30 dB presence
        val denseVocalProtection = if (isDenseMix) 0.18f else 0f
        val movieDialogueLift = if (isMovieMode && decodedVocalCenterWeight >= InstrumentPositionDecoder.CONFIDENCE_GATE) 0.40f else 0f
        val vocalAnchorDb = if (isPhoneSpeaker) {
            ((1.80f + vocalDecodedLift * 0.45f + denseVocalProtection + movieDialogueLift * 0.65f).coerceIn(1.70f, 2.35f)) * cueScale
        } else {
            ((1.45f * (0.90f + 0.10f * wC.coerceIn(0.4f, 1.2f)) * trainedVocalWeight.coerceIn(0.92f, 1.15f) +
                vocalDecodedLift + denseVocalProtection + movieDialogueLift)
                .coerceIn(1.15f, 2.30f)) * cueScale
        }

        // 2. Independent Sub-Bass 808 (Band 0: 0–120 Hz) vs. Bass Drum / Kick / Dhol Punch (Band 1: 120–220 Hz):
        //    - PHONE_SPEAKER: Band 0 cut -3.5 dB (L == R) excursion guard; Band 1 punch +2.0..+2.25 dB
        //    - Headphones/BT/Wired/Car: Band 0 mono Sub-Bass 808 anchor (+2.2..+3.05 dB) AND Band 1 dedicated
        //      Bass Drum/Kick transient punch (+0.0..+1.35 dB) cleanly separated from Vocals by Band 2 mud carve!
        val rearLowAvg = (wBL + wBR) * 0.5f
        val volRatio = sanitizeFloat(currentMusicVolumeRatio, 0.60f).coerceIn(0f, 1f)
        val highVolPunchScale = if (volRatio > 0.85f) {
            val highFactor = ((volRatio - 0.85f) / 0.15f).coerceIn(0f, 1f)
            (1.0f - 0.55f * highFactor).coerceIn(0.45f, 1f)
        } else {
            1.0f
        }
        val movieLfeBoost = if (isMovieMode && !isPhoneSpeaker && decodedKickDholSubWeight >= InstrumentPositionDecoder.CONFIDENCE_GATE) 0.40f else 0f
        val bassSubAnchorDb = if (isPhoneSpeaker) {
            -3.50f * (if (dolbySynergyActive) 0.75f else 1.0f)
        } else {
            val subScale = (0.85f + (wSUB * 0.15f + rearLowAvg * 0.08f).coerceIn(0f, 0.35f))
            ((2.20f * subScale + kickDecodedLift + movieLfeBoost) * sepMode.bassSubScale.coerceIn(0.85f, 1.15f))
                .coerceIn(1.60f, 3.05f) * cueScale
        }
        val bassDrumPunchDb = if (isPhoneSpeaker) {
            val extraKick = if (decodedBassDrumKickWeight >= InstrumentPositionDecoder.SUB_STEM_GATE) {
                (decodedBassDrumKickWeight - 0.60f) * 0.45f * trainedBassDrumWeight
            } else {
                0f
            }
            ((2.00f + extraKick) * highVolPunchScale * cueScale).coerceIn(0.55f, 2.25f)
        } else if (decodedBassDrumKickWeight >= 0.45f && !locked.contains(SpeakerNode.SUB.key)) {
            ((decodedBassDrumKickWeight - 0.40f) * 1.45f * trainedBassDrumWeight * highVolPunchScale * cueScale)
                .coerceIn(0f, if (dolbySynergyActive) 0.80f else 1.35f)
        } else {
            0f
        }
        lastAppliedBassDrumPunchDb = bassDrumPunchDb

        // 3. Lead Melody / Movie Action SFX (Band 4: 1100–2800 Hz) & Upper Melody (Band 5: 2800–5500 Hz)
        //    BOTH pan in the EXACT SAME L/R direction (zero Band-4/Band-5 pan cancellation!):
        //    - PHONE_SPEAKER: wide XTC contrast (±4.0 dB Band 4, ±3.4 dB Band 5 — up to 8.0 dB L/R separation)
        //    - Headphones/BT/Wired: ±3.4 dB Band 4, ±2.95 dB Band 5 (up to 6.8 dB L/R separation, outperforming Dolby)
        //    - Dolby Synergy ON: strictly capped at ±2.20 / ±1.90 dB
        val instRight = (wFR + wR) * 0.5f
        val instLeft = (wFL + wL) * 0.5f
        val weightLr = ((instRight - instLeft) * 1.45f).coerceIn(-1.0f, 1.0f)
        val masterDx = liveMasterX - 0.50f
        val masterDy = liveMasterY - 0.50f
        val orbitDisp = kotlin.math.sqrt(masterDx * masterDx + masterDy * masterDy)
        val isActivelyOrbiting = orbitDisp >= 0.05f
        val masterOffsetX = (masterDx / 0.24f).coerceIn(-1.0f, 1.0f)
        val genreFallbackPan = genreFallbackInstPan(sepMode)
        val combinedInstDir = when {
            isActivelyOrbiting -> {
                // Continuous 360° orbital panning with ZERO cliff-jump at 0° Front or 180° Rear:
                // smoothly crosses 0.0 when MASTER passes the center axis.
                val orbitMix = (masterOffsetX * 0.78f + weightLr * 0.22f).coerceIn(-1.0f, 1.0f)
                val lateralWeight = abs(masterOffsetX).coerceIn(0f, 1f)
                val rawMix = (orbitMix + instDecodedPan * (0.24f * lateralWeight)).coerceIn(-1.0f, 1.0f)
                val oppositeCancel = (masterOffsetX * instDecodedPan) < 0f
                if (oppositeCancel && abs(masterOffsetX) >= 0.12f && abs(rawMix) < max(abs(orbitMix), 0.48f)) {
                    // Prevent 180-degree stereo flip & mono null when 360 orbit opposes decoded pan
                    val dirSign = if (masterOffsetX >= 0f) 1f else -1f
                    (dirSign * max(abs(orbitMix), 0.54f)).coerceIn(-1.0f, 1.0f)
                } else {
                    rawMix
                }
            }
            abs(instDecodedPan) >= 0.12f -> instDecodedPan.coerceIn(-1.0f, 1.0f)
            abs(weightLr) >= 0.08f -> weightLr
            else -> genreFallbackPan
        }
        val vocalDominanceMargin = (decodedVocalCenterWeight - decodedBansuriMelodyWeight).coerceIn(0f, 1f)
        val vocalCenterProtectionScale = if (
            abs(masterOffsetX) < 0.08f &&
            decodedVocalCenterWeight >= InstrumentPositionDecoder.CONFIDENCE_GATE &&
            vocalDominanceMargin >= 0.14f
        ) {
            (1.0f - (vocalDominanceMargin - 0.10f) * 1.15f).coerceIn(0.32f, 0.85f)
        } else {
            1.0f
        }
        lastAppliedVocalProtectionScale = vocalCenterProtectionScale

        val effectiveTrainedMelBoost = 1.0f + (trainedMelodyWeight.coerceIn(0.88f, 1.18f) - 1.0f) *
            if (vocalCenterProtectionScale < 0.99f) vocalCenterProtectionScale else 1.0f
        val instPanScale = (if (isPhoneSpeaker) {
            sepMode.instPanScale.coerceIn(0.98f, 1.15f)
        } else {
            sepMode.instPanScale.coerceIn(0.92f, 1.15f)
        }) * effectiveTrainedMelBoost
        val trainedPanUnlock = if (vocalCenterProtectionScale < 0.99f) {
            0f
        } else {
            ((trainedMelodyWeight - 1.0f).coerceAtLeast(0f) * 1.65f).coerceAtMost(0.35f)
        }
        val rawSepStrength = sanitizeFloat(profile.soundSeparationStrength, 1.0f).coerceIn(0.50f, 1.35f)
        val sepStrength = if (dolbySynergyActive) rawSepStrength.coerceAtMost(0.90f) else rawSepStrength
        val strengthCapScale = max(1.0f, sepStrength)

        val instPanMax = when {
            dolbySynergyActive -> 2.20f
            isPhoneSpeaker -> (3.65f + trainedPanUnlock).coerceAtMost(3.95f)
            else -> (3.15f + trainedPanUnlock).coerceAtMost(3.60f)
        }
        val effectiveInstPanMax = (instPanMax * strengthCapScale).coerceAtMost(postCap)
        val instLrPanDb = (combinedInstDir * instPanMax * instPanScale * melodyPanPriority * vocalCenterProtectionScale * sepStrength)
            .coerceIn(-effectiveInstPanMax, effectiveInstPanMax)
        val upperInstPanMax = when {
            dolbySynergyActive -> 1.90f
            isPhoneSpeaker -> (3.25f + trainedPanUnlock * 0.85f).coerceAtMost(3.55f)
            else -> (2.80f + trainedPanUnlock * 0.85f).coerceAtMost(3.10f)
        }
        val effectiveUpperInstPanMax = (upperInstPanMax * strengthCapScale).coerceAtMost(postCap)
        val upperVocalProtectionScale = vocalCenterProtectionScale
        val upperInstLrPanDb = (combinedInstDir * upperInstPanMax * instPanScale * melodyPanPriority * upperVocalProtectionScale * sepStrength)
            .coerceIn(-effectiveUpperInstPanMax, effectiveUpperInstPanMax)

        // Subtle Snare / Clap transient stereo crispness when snare hits (keeps vocals dead center)
        val snareCrispDb = if (decodedSnareClapWeight >= InstrumentPositionDecoder.SUB_STEM_GATE && !isPhoneSpeaker) {
            ((decodedSnareClapWeight - 0.62f) * 1.05f * cueScale).coerceIn(0f, 0.40f)
        } else {
            0f
        }

        // Zone 5: Percussion / Hi-Hats / Jhanjhar (Band 6: 5500–10000 Hz) on SL/SR
        // Zone 6: Upper Air & Shimmer (Band 7: 10000–20000 Hz) on LR/RL/BL/BR with sibilance guard
        val airDirSign = when {
            !isActivelyOrbiting &&
                decodedPercussionAirWeight >= InstrumentPositionDecoder.CONFIDENCE_GATE &&
                abs(decodedPercussionPanBiasLr) >= 0.20f -> if (decodedPercussionPanBiasLr < 0f) -1f else 1f
            instLrPanDb >= 0f -> -1f
            else -> 1f
        }
        val airMagnitude = if (isActivelyOrbiting) {
            // Smoothly taper opposite-side air sheen through 0.0 at 0° Front and 180° Rear
            // so there is ZERO sign-flip cliff jump when MASTER crosses the center axis.
            abs(combinedInstDir).coerceIn(0f, 1.0f)
        } else {
            max(abs(combinedInstDir), 0.80f).coerceIn(0.75f, 1.0f)
        }
        val airScale = sepMode.airSurroundScale.coerceIn(if (isPhoneSpeaker) 0.96f else 0.90f, 1.15f) *
            cueScale * airPanPriority * trainedAirPercussionWeight.coerceIn(0.88f, 1.18f) * sepStrength
        // Balanced opposite-side air contrast: preserves wide stereo sparkle without overpowering
        // global 360° input-gain localization on Phone Stereo Speakers and Bluetooth Speakers.
        val percBoostBase = if (isPhoneSpeaker) 2.05f else 1.92f
        val percCutBase = if (isPhoneSpeaker) -1.75f else -1.65f
        val percBoostMax = ((if (dolbySynergyActive) 1.55f else if (isPhoneSpeaker) 2.20f else 2.05f) * strengthCapScale).coerceAtMost(postCap)
        val percCutMin = ((if (dolbySynergyActive) -1.30f else if (isPhoneSpeaker) -1.90f else -1.78f) * strengthCapScale).coerceAtLeast(-postCap)
        val percMinFloor = if (isActivelyOrbiting) 0f else 0.30f
        val percMaxCeil = if (isActivelyOrbiting) 0f else -0.25f
        val percBoostDb = (percBoostBase * airMagnitude * airScale).coerceIn(percMinFloor, percBoostMax)
        val percCutDb = (percCutBase * airMagnitude * airScale).coerceIn(percCutMin, percMaxCeil)
        val percLeftTiltDb = if (airDirSign < 0f) percBoostDb else percCutDb
        val percRightTiltDb = if (airDirSign < 0f) percCutDb else percBoostDb

        val wLR = weights[SpeakerNode.LR.ordinal]
        val wRL = weights[SpeakerNode.RL.ordinal]
        val rearAtmosAvg = ((wLR + wRL + wBL + wBR) * 0.25f).coerceIn(0.25f, 1.25f)
        val sibilanceGuardScale = (1.0f - (sanitizeFloat(profile.spatialDeHarshAmount, 0.60f).coerceIn(0f, 1f) - 0.60f).coerceAtLeast(0f) * 0.35f)
            .coerceIn(0.82f, 1.0f)
        val zone6AtmosScale = (0.94f + (rearAtmosAvg - 0.50f) * 0.12f).coerceIn(0.88f, 1.08f) * sibilanceGuardScale
        val shimmerBoostBase = if (isPhoneSpeaker) 1.58f else 1.48f
        val shimmerCutBase = if (isPhoneSpeaker) -1.32f else -1.24f
        val shimmerBoostMax = ((if (dolbySynergyActive) 1.25f else if (isPhoneSpeaker) 1.72f else 1.62f) * strengthCapScale).coerceAtMost(postCap)
        val shimmerCutMin = ((if (dolbySynergyActive) -1.05f else if (isPhoneSpeaker) -1.45f else -1.38f) * strengthCapScale).coerceAtLeast(-postCap)
        val shimmerMinFloor = if (isActivelyOrbiting) 0f else 0.25f
        val shimmerMaxCeil = if (isActivelyOrbiting) 0f else -0.20f
        val shimmerBoostDb = (shimmerBoostBase * airMagnitude * airScale * zone6AtmosScale).coerceIn(shimmerMinFloor, shimmerBoostMax)
        val shimmerCutDb = (shimmerCutBase * airMagnitude * airScale * zone6AtmosScale).coerceIn(shimmerCutMin, shimmerMaxCeil)
        val padsAirSpreadDb = if (!isActivelyOrbiting && decodedPadsHarmoniumWeight >= InstrumentPositionDecoder.CONFIDENCE_GATE) {
            (decodedPadsPanBiasLr * 0.50f * cueScale * sepStrength).coerceIn(-0.65f, 0.65f)
        } else {
            0f
        }
        val shimmerLeftTiltDb = (if (airDirSign < 0f) shimmerBoostDb else shimmerCutDb) - padsAirSpreadDb
        val shimmerRightTiltDb = (if (airDirSign < 0f) shimmerCutDb else shimmerBoostDb) + padsAirSpreadDb

        val airAvg = (wSL + wSR) * 0.5f
        val airSurroundDb = ((((airAvg - 0.42f) * 1.25f + airDecodedLift) * sepMode.airSurroundScale).coerceIn(-0.20f, 1.55f)) * cueScale

        val baseMsWidth = sanitizeFloat(profile.msImagerWidth, 1.08f) * sepMode.msWidthScale
        val msModulation = (decodedPercussionAirWeight * 0.14f + decodedPadsHarmoniumWeight * 0.10f) - (decodedVocalCenterWeight * 0.05f)
        val maxMsWidth = if (dolbySynergyActive) 1.08f else 1.60f
        lastAppliedEffectiveMsWidth = (baseMsWidth + msModulation * cueScale).coerceIn(0.60f, maxMsWidth)

        lastAppliedVocalCenterAnchorDb = vocalAnchorDb
        lastAppliedBassSubAnchorDb = bassSubAnchorDb
        lastAppliedInstLrPanDb = instLrPanDb
        lastAppliedAirSurroundDb = airSurroundDb

        // Zone 1 — Band 0 (0–120 Hz): Sub-Bass 808 Anchor — mono-locked (L == R) on SUB, -3.5 dB excursion cut on PHONE_SPEAKER
        val sub120 = if (isPhoneSpeaker) {
            min(scratchPostGains[0], 0f) + bassSubAnchorDb
        } else {
            val preSubPeak = max(scratchPreGains[0], scratchPreGains[1])
            val subAntiCollapseTrim = if (preSubPeak > 5.0f) {
                ((preSubPeak - 5.0f) * 0.45f).coerceIn(0f, 2.2f)
            } else {
                0f
            }
            (scratchPostGains[0] + bassSubAnchorDb - subAntiCollapseTrim).coerceAtMost(4.5f)
        }.coerceIn(-postCap, postCap)
        scratchPostGainsLeft[0] = sub120
        scratchPostGainsRight[0] = sub120

        // Zone 2 — Band 1 (120–220 Hz): Dedicated Bass Drum / Kick / Dhol Punch (L == R, cleanly below 220–360 Hz mud carve)
        val warmBass220 = (scratchPostGains[1] + bassDrumPunchDb).coerceIn(-postCap, postCap)
        scratchPostGainsLeft[1] = warmBass220
        scratchPostGainsRight[1] = warmBass220

        // Mud Carve Pocket — Band 2 (220–360 Hz): Centered -2.0 dB (-2.6 dB dense mix, -3.2 dB PHONE_SPEAKER, L == R)
        val mudPocket360 = scratchPostGains[2].coerceIn(-postCap, postCap)
        scratchPostGainsLeft[2] = mudPocket360
        scratchPostGainsRight[2] = mudPocket360

        // Zone 3 — Band 3 (360–1100 Hz): Lead Vocals — strictly dead-center (L == R, 0.000 dB drift) on C
        val vocalCore1100 = (scratchPostGains[3] + vocalAnchorDb).coerceIn(-postCap, postCap)
        scratchPostGainsLeft[3] = vocalCore1100
        scratchPostGainsRight[3] = vocalCore1100

        // Zone 4 — Band 4 (1100–2800 Hz) & Band 5 (2800–5500 Hz): Lead Instruments / Melody — aligned same-direction L/R contrast on FL/FR/L/R
        scratchPostGainsLeft[4] = (scratchPostGains[4] - instLrPanDb + snareCrispDb).coerceIn(-postCap, postCap)
        scratchPostGainsRight[4] = (scratchPostGains[4] + instLrPanDb + snareCrispDb).coerceIn(-postCap, postCap)
        scratchPostGainsLeft[5] = (scratchPostGains[5] - upperInstLrPanDb + snareCrispDb * 0.7f).coerceIn(-postCap, postCap)
        scratchPostGainsRight[5] = (scratchPostGains[5] + upperInstLrPanDb + snareCrispDb * 0.7f).coerceIn(-postCap, postCap)

        // Zone 5 — Band 6 (5500–10000 Hz): Percussion / Hi-Hats — opposite-side L/R contrast on SL/SR
        scratchPostGainsLeft[6] = (scratchPostGains[6] + percLeftTiltDb).coerceIn(-postCap, postCap)
        scratchPostGainsRight[6] = (scratchPostGains[6] + percRightTiltDb).coerceIn(-postCap, postCap)

        // Zone 6 — Band 7 (10000–20000 Hz): Upper Air & Shimmer — wide atmospheric dispersion on LR/RL/BL/BR with sibilance guard
        scratchPostGainsLeft[7] = (scratchPostGains[7] + shimmerLeftTiltDb + airSurroundDb * 0.25f).coerceIn(-postCap, postCap)
        scratchPostGainsRight[7] = (scratchPostGains[7] + shimmerRightTiltDb + airSurroundDb * 0.25f).coerceIn(-postCap, postCap)

        if (applySlew) slewPostEqZeroAlloc(postCap, effectiveTarget) else snapshotSlewedPostEqZeroAlloc()
        applyLiveDjFxOverlayZeroAlloc()
    }

    private fun genreFallbackInstPan(mode: com.example.model.SoundSeparationMode): Float = when (mode) {
        com.example.model.SoundSeparationMode.PAHARI_FOLK -> 0.72f
        com.example.model.SoundSeparationMode.ELECTRONIC_EDM -> 0.82f
        com.example.model.SoundSeparationMode.ROCK_LIVE -> -0.76f
        com.example.model.SoundSeparationMode.CINEMA_SPATIAL -> 0.74f
        com.example.model.SoundSeparationMode.HIP_HOP_POP -> -0.68f
        com.example.model.SoundSeparationMode.AUTO_AI -> 0.70f
    }

    private fun slewPostEqZeroAlloc(postCap: Float, effectiveTarget: AudioTarget = AudioTarget.AUTO) {
        if (!hasSlewedPostEqState) {
            snapshotSlewedPostEqZeroAlloc()
            return
        }
        // Bluetooth dispatches at 220 ms (~4.5 Hz) vs 80 ms (12.5 Hz) on wired/phone; scale per-tick slew
        // proportionally so dB/sec transition speed stays identical and solo vocals protect cleanly on track switches.
        val maxSlewDb = if (effectiveTarget == AudioTarget.BLUETOOTH || isBluetoothOutputRoute) {
            MAX_SLEW_DB_PER_TICK * 2.75f
        } else {
            MAX_SLEW_DB_PER_TICK
        }
        for (i in 0 until POST_EQ_BAND_COUNT) {
            val dL = (scratchPostGainsLeft[i] - lastSlewedPostEqLeft[i]).coerceIn(-maxSlewDb, maxSlewDb)
            val dR = (scratchPostGainsRight[i] - lastSlewedPostEqRight[i]).coerceIn(-maxSlewDb, maxSlewDb)
            val nextL = (lastSlewedPostEqLeft[i] + dL).coerceIn(-postCap, postCap)
            val nextR = (lastSlewedPostEqRight[i] + dR).coerceIn(-postCap, postCap)
            scratchPostGainsLeft[i] = nextL
            scratchPostGainsRight[i] = nextR
            lastSlewedPostEqLeft[i] = nextL
            lastSlewedPostEqRight[i] = nextR
        }
    }

    private fun snapshotSlewedPostEqZeroAlloc() {
        for (i in 0 until POST_EQ_BAND_COUNT) {
            lastSlewedPostEqLeft[i] = scratchPostGainsLeft[i]
            lastSlewedPostEqRight[i] = scratchPostGainsRight[i]
        }
        hasSlewedPostEqState = true
    }

    internal data class MbcBandSpec(
        val attackMs: Float,
        val releaseMs: Float,
        val ratio: Float,
        val thresholdDb: Float,
        val postGainDb: Float
    )

    internal fun resolveMbcBandSpec(
        bandIndex: Int,
        profile: DeviceProfile,
        isBtTarget: Boolean,
        glue: Float = sanitizeFloat(profile.multibandGlueAmount, 0.5f).coerceIn(0f, 1f),
        punch: Float = sanitizeFloat(profile.transientPunchAmount, 0.5f).coerceIn(0f, 1f),
        deHarsh: Float = sanitizeFloat(profile.spatialDeHarshAmount, 0.60f).coerceIn(0f, 1f),
        spatialActive: Boolean = profile.spatializerEnabled || profile.betaDsp == BetaDspMode.MICRO_HAAS_360,
        dolbySynergyActive: Boolean = isDolbySynergyActive
    ): MbcBandSpec = when (bandIndex) {
        0 -> MbcBandSpec(
            attackMs = if (isBtTarget) {
                (10f - (punch - 0.5f) * 2.5f).coerceIn(7.5f, 12.5f)
            } else {
                (11.5f - (punch - 0.5f) * 3f).coerceIn(8.5f, 14.5f)
            },
            releaseMs = if (isBtTarget) {
                (74f - (glue - 0.5f) * 14f).coerceIn(60f, 88f)
            } else {
                (88f - (glue - 0.5f) * 16f).coerceIn(68f, 108f)
            },
            ratio = if (dolbySynergyActive) {
                (1.30f + (glue - 0.5f) * 0.25f).coerceIn(1.15f, 1.60f)
            } else {
                (1.55f + (glue - 0.5f) * 0.35f).coerceIn(1.30f, 2.05f)
            },
            thresholdDb = if (profile.masterDsp == MasterDspMode.CLUB_PUNCH) -9.5f else -10.5f,
            postGainDb = if (dolbySynergyActive) {
                (if (profile.masterDsp == MasterDspMode.CLUB_PUNCH) 1.35f else 0.85f + glue * 0.40f)
            } else {
                if (profile.masterDsp == MasterDspMode.CLUB_PUNCH) 2.50f else (1.75f + glue * 0.65f)
            }
        )
        1 -> MbcBandSpec(
            attackMs = if (isBtTarget) 12f else 18f,
            releaseMs = if (isBtTarget) 85f else 110f,
            ratio = (1.18f + (glue - 0.5f) * 0.16f).coerceIn(1.08f, 1.45f),
            thresholdDb = -11.0f,
            postGainDb = when {
                dolbySynergyActive -> if (profile.soundSeparationEnabled) 1.25f else 1.40f
                profile.soundSeparationEnabled -> 1.05f
                else -> 1.35f
            }
        )
        2 -> MbcBandSpec(
            attackMs = if (isBtTarget) 10f else 15f,
            releaseMs = if (isBtTarget) 80f else 98f,
            ratio = if (dolbySynergyActive) 1.08f else 1.06f,
            thresholdDb = -10.0f,
            postGainDb = when {
                dolbySynergyActive -> if (profile.soundSeparationEnabled || profile.vocalClarity) 1.20f else 0.95f
                profile.soundSeparationEnabled || profile.vocalClarity -> 2.35f
                else -> 1.85f
            }
        )
        else -> MbcBandSpec(
            attackMs = if (isBtTarget) 12f else 17f,
            releaseMs = if (isBtTarget) 70f else 82f,
            ratio = (1.22f + deHarsh * 0.24f).coerceIn(1.12f, 1.60f),
            thresholdDb = if (spatialActive) -11.0f else -10.5f,
            postGainDb = when {
                dolbySynergyActive -> if (profile.trebleAir) 1.05f else 0.80f
                profile.trebleAir -> 2.15f
                else -> 1.70f
            }
        )
    }

    internal fun computeSeparatedChannelPostEq(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget = AudioTarget.BLUETOOTH,
        masterX: Float = liveMasterX,
        masterY: Float = liveMasterY,
        lockedNodes: Set<String> = activeLockedFlowNodes,
        dolbySynergyActive: Boolean = isDolbySynergyActive
    ): Pair<FloatArray, FloatArray> {
        val anchor = profile.speakerPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.50f, 0.50f)
        val cues = Master360MotionEngine.computeSurroundCues(masterX, masterY, anchor)
        liveMasterX = masterX.coerceIn(0.08f, 0.92f)
        liveMasterY = masterY.coerceIn(0.08f, 0.92f)
        Master360MotionEngine.fillLiveProximityWeightsZeroAlloc(
            profile = profile,
            masterX = liveMasterX,
            masterY = liveMasterY,
            lockedNodes = lockedNodes,
            outWeights = scratchNodeWeights
        )
        fillEffectivePreEqIntoScratch(
            profile = profile,
            effectiveTarget = effectiveTarget,
            safeCount = attachedPreEqBandCount.coerceIn(10, 15),
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbySynergyActive,
            outCutoffs = scratchPreCutoffs,
            outGains = scratchPreGains
        )
        fillPostEqContourIntoScratch(
            profile = profile,
            effectiveTarget = effectiveTarget,
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbySynergyActive,
            outGains = scratchPostGains
        )
        applyMultiBandSoundSeparationZeroAlloc(
            profile = profile,
            effectiveTarget = effectiveTarget,
            bandCount = attachedPreEqBandCount.coerceIn(10, 15),
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbySynergyActive,
            cues = cues
        )
        return scratchPostGainsLeft.copyOf() to scratchPostGainsRight.copyOf()
    }

    internal fun computeFlowLrDelta(
        profile: DeviceProfile,
        masterX: Float = liveMasterX,
        masterY: Float = liveMasterY,
        lockedNodes: Set<String> = activeLockedFlowNodes
    ): Float {
        Master360MotionEngine.fillLiveProximityWeightsZeroAlloc(
            profile = profile,
            masterX = masterX,
            masterY = masterY,
            lockedNodes = lockedNodes,
            outWeights = scratchNodeWeights
        )
        return computeFlowLrDeltaFromWeights(scratchNodeWeights)
    }

    private fun computeFlowLrDeltaFromWeights(weights: FloatArray): Float {
        val leftWeightedSum = weights[SpeakerNode.L.ordinal] +
            weights[SpeakerNode.FL.ordinal] +
            weights[SpeakerNode.SL.ordinal] +
            weights[SpeakerNode.LR.ordinal] +
            weights[SpeakerNode.BL.ordinal]
        val rightWeightedSum = weights[SpeakerNode.R.ordinal] +
            weights[SpeakerNode.FR.ordinal] +
            weights[SpeakerNode.SR.ordinal] +
            weights[SpeakerNode.RL.ordinal] +
            weights[SpeakerNode.BR.ordinal]
        if (leftWeightedSum + rightWeightedSum <= 0.01f) return 0f
        val rightClusterAvg = rightWeightedSum / 5.0f
        val leftClusterAvg = leftWeightedSum / 5.0f
        val baseDelta = (rightClusterAvg - leftClusterAvg) * 0.90f
        val instBias = if (!activeLockedFlowNodes.contains(SpeakerNode.FL.key) &&
            !activeLockedFlowNodes.contains(SpeakerNode.FR.key)
        ) {
            decodedBansuriMelodyWeight * decodedBansuriPanBiasLr * 0.12f
        } else {
            0f
        }
        return (baseDelta + instBias).coerceIn(-0.55f, 0.55f)
    }

    private fun computeFrontRearBiasFromWeights(weights: FloatArray): Float {
        val frontWeightedSum = (weights[SpeakerNode.FL.ordinal] +
            weights[SpeakerNode.C.ordinal] +
            weights[SpeakerNode.FR.ordinal]) / 3.0f
        val rearWeightedSum = (weights[SpeakerNode.BL.ordinal] +
            weights[SpeakerNode.BR.ordinal]) / 2.0f
        return (frontWeightedSum - rearWeightedSum).coerceIn(-0.75f, 0.75f)
    }

    private fun sanitizeFloat(v: Float, fallback: Float): Float =
        if (v.isFinite()) v else fallback

    companion object {
        private const val TAG = "HardwareDspController"
        const val COOPERATIVE_PRIORITY = 0
        const val BLUETOOTH_DB_WRITE_EPSILON_DB = 0.15f
        const val STANDARD_DB_WRITE_EPSILON_DB = 0.03f
        const val MAX_SLEW_DB_PER_TICK = 0.35f
        const val POST_EQ_BAND_COUNT = 8
        const val SOUND_SEPARATION_HEADROOM_DB = -2.2f
        const val DENSE_MIX_DENSITY_THRESHOLD = 0.65f
        const val LIVE_DJ_FX_FILTER_DEADZONE = 0.02f
        internal val POST_EQ_CUTOFFS_HZ = floatArrayOf(120f, 220f, 360f, 1100f, 2800f, 5500f, 10000f, 20000f)
        internal val POST_EQ_CENTERS_HZ = floatArrayOf(65f, 165f, 280f, 630f, 1750f, 3920f, 7400f, 14140f)

        /**
         * Proportionally remaps spatial / M/S width (`0.75..1.55`) into the cooperative
         * Dolby Synergy range (`0.88..1.08`) so sliders keep dynamic song-to-song movement.
         */
        fun remapDolbyWidth(raw: Float): Float {
            if (!raw.isFinite()) return 0.98f
            val norm = ((raw.coerceIn(0.75f, 1.55f) - 0.75f) / 0.80f).coerceIn(0f, 1f)
            return ((0.88f + norm * 0.20f) * 100f).roundToInt() / 100f
        }

        /**
         * Proportionally remaps virtual room reflection size (`0.04..0.42`) into the cooperative
         * Dolby Synergy range (`0.04..0.12`) so sliders adapt gently without reverb smearing.
         */
        fun remapDolbyRoom(raw: Float): Float {
            if (!raw.isFinite()) return 0.08f
            val norm = ((raw.coerceIn(0.04f, 0.42f) - 0.04f) / 0.38f).coerceIn(0f, 1f)
            return ((0.04f + norm * 0.08f) * 100f).roundToInt() / 100f
        }

        private val SURROUND_KEYS = setOf(
            SpeakerNode.SL.key,
            SpeakerNode.SR.key,
            SpeakerNode.BL.key,
            SpeakerNode.BR.key,
            SpeakerNode.LR.key,
            SpeakerNode.RL.key
        )

        /**
         * Computes distinct directional [FLOW] node percentages for the selected [com.example.model.SoundSeparationMode],
         * preserving any user-locked or muted (`0%`) nodes and enforcing Dolby Atmos Synergy surround caps.
         */
        fun computeModeDirectionalPercentages(
            mode: com.example.model.SoundSeparationMode,
            currentPercentages: Map<String, Int>,
            lockedNodes: Set<String>,
            dolbySynergyActive: Boolean
        ): Map<String, Int> {
            val targetMap = mode.directionalNodePercentages()
            val out = LinkedHashMap<String, Int>(13)
            for (node in SpeakerNode.entries) {
                val key = node.key
                val cur = currentPercentages[key] ?: 100
                if (lockedNodes.contains(key) || cur == 0) {
                    out[key] = cur
                    continue
                }
                val rawTarget = targetMap[key] ?: cur
                val capped = if (dolbySynergyActive && SURROUND_KEYS.contains(key)) {
                    (rawTarget * 0.65f).roundToInt().coerceIn(18, 58)
                } else {
                    rawTarget.coerceIn(18, 100)
                }
                out[key] = capped
            }
            return out
        }

        /**
         * Known OEM `Settings.System` keys that indicate live phone Dolby Atmos ON/OFF state.
         * Checked strictly for explicit active ON values (`1`, `"1"`, `"true"`, `"on"`).
         */
        val DOLBY_SYSTEM_SETTING_KEYS: Array<String> = arrayOf(
            "dolby_atmos_enabled",
            "dolby_atmos_status",
            "dolby_ds_state",
            "dolby_enable",
            "dolby_effect",
            "dolby_atmos",
            "dolby_atmos_on",
            "dolby_atmos_state",
            "dolby_mode_enable",
            "oplus_dolby_enable",
            "moto_dolby_state",
            "sound_alive_dolby_atmos"
        )

        /**
         * Known OEM `Settings.Global` keys that indicate live phone Dolby Atmos ON/OFF state.
         */
        val DOLBY_GLOBAL_SETTING_KEYS: Array<String> = arrayOf(
            "dolby_atmos_enabled",
            "dolby_atmos_status",
            "dolby_ds_state",
            "dolby_enable",
            "dolby_atmos",
            "oplus_dolby_enable",
            "moto_dolby_state"
        )

        /**
         * Volume-Aware Fletcher-Munson equal-loudness contour offset (dB) with 0 KB bank overhead:
         * - Low volume (< 35%): boosts sub-bass (31–80 Hz, up to +2.2 dB) and upper air (10–16 kHz, up to +1.4 dB).
         * - Mid volume (35%–80% / up to 85%): neutral reference (0.0 dB).
         * - High volume (> 85%): pulls back sub-bass excursion (< 75 Hz), stronger on micro-drivers (Phone Speaker / BT Earbuds).
         */
        fun computeFletcherMunsonOffsetDb(
            freqHz: Float,
            volumeRatio: Float,
            isMicroDriver: Boolean
        ): Float {
            val vol = if (volumeRatio.isFinite()) volumeRatio.coerceIn(0f, 1f) else 0.60f
            return when {
                vol < 0.35f -> {
                    val lowFactor = ((0.35f - vol) / 0.35f).coerceIn(0f, 1f)
                    when {
                        freqHz <= 45f -> 2.2f * lowFactor
                        freqHz <= 80f -> 1.6f * lowFactor
                        freqHz >= 12000f -> 1.4f * lowFactor
                        freqHz >= 9500f -> 0.9f * lowFactor
                        else -> 0f
                    }
                }
                vol > 0.85f -> {
                    val highFactor = ((vol - 0.85f) / 0.15f).coerceIn(0f, 1f)
                    if (isMicroDriver) {
                        when {
                            freqHz <= 50f -> -3.2f * highFactor
                            freqHz <= 75f -> -1.8f * highFactor
                            else -> 0f
                        }
                    } else {
                        when {
                            freqHz <= 50f -> -1.2f * highFactor
                            freqHz <= 75f -> -0.6f * highFactor
                            else -> 0f
                        }
                    }
                }
                else -> 0f
            }
        }
    }
}
