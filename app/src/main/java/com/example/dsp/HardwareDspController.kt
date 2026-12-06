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
import com.example.model.MasterDspMode
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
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
    var dolbySynergyAutoEnabled: Boolean = true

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

    private val scratchNodeWeights = FloatArray(SpeakerNode.entries.size) { 1.0f }
    private val scratchPreCutoffs = FloatArray(15)
    private val scratchPreGains = FloatArray(15)
    private val scratchPreGainsLeft = FloatArray(15)
    private val scratchPreGainsRight = FloatArray(15)
    private val scratchPostGains = FloatArray(6)
    private val scratchPostGainsLeft = FloatArray(6)
    private val scratchPostGainsRight = FloatArray(6)
    private val lastSlewedPostEqLeft = FloatArray(6)
    private val lastSlewedPostEqRight = FloatArray(6)
    private var hasSlewedPostEqState: Boolean = false

    val lastAppliedPostEqLeft: FloatArray
        get() = scratchPostGainsLeft.copyOf()

    val lastAppliedPostEqRight: FloatArray
        get() = scratchPostGainsRight.copyOf()

    val lastAppliedPreEqLeft: FloatArray
        get() = scratchPreGainsLeft.copyOf(attachedPreEqBandCount.coerceIn(10, 15))

    val lastAppliedPreEqRight: FloatArray
        get() = scratchPreGainsRight.copyOf(attachedPreEqBandCount.coerceIn(10, 15))

    val isDolbySynergyActive: Boolean
        get() = dolbySynergyAutoEnabled && (simulatedDolbyAtmosOverride ?: lastDetectedDolbyAtmos)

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
     * Non-intrusive detection of active Dolby Atmos / OEM DAP effects and Android 13+ Spatializer.
     */
    @Synchronized
    fun detectDolbyAtmosOrSpatializer(context: Context? = null): Pair<Boolean, String> {
        simulatedDolbyAtmosOverride?.let { sim ->
            val label = if (sim) "Dolby Atmos / Spatializer" else "None"
            lastDetectedDolbyAtmos = sim
            lastDetectedDolbyDescriptor = label
            return sim to label
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && context != null) {
            val spatializerEnabled = runCatching {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val sp = am?.spatializer
                sp != null && sp.isAvailable && sp.isEnabled
            }.getOrDefault(false)
            if (spatializerEnabled) {
                lastDetectedDolbyAtmos = true
                lastDetectedDolbyDescriptor = "Android Spatializer"
                return true to "Android Spatializer"
            }
        }

        val effectMatch = runCatching {
            val descriptors = AudioEffect.queryEffects() ?: emptyArray()
            val regex = Regex("dolby|atmos|dap|dirac", RegexOption.IGNORE_CASE)
            descriptors.firstOrNull { d ->
                val name = d?.name.orEmpty()
                val impl = d?.implementor.orEmpty()
                regex.containsMatchIn(name) || regex.containsMatchIn(impl)
            }
        }.getOrNull()

        if (effectMatch != null) {
            val descName = effectMatch.name?.takeIf { it.isNotBlank() } ?: "Dolby Atmos DAP"
            lastDetectedDolbyAtmos = true
            lastDetectedDolbyDescriptor = descName
            return true to descName
        }

        lastDetectedDolbyAtmos = false
        lastDetectedDolbyDescriptor = "None"
        return false to "None"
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
        return profile.copy(
            bands = clampedBands,
            bands15 = clampedBands15,
            peqBands = clampedPeqBands,
            subMonoCutoffHz = profile.subMonoCutoffHz.coerceIn(120, 140),
            spatialWidth = sanitizeFloat(profile.spatialWidth, 1.08f).coerceIn(0.5f, 1.08f),
            spatialRoomSize = sanitizeFloat(profile.spatialRoomSize, 0.12f).coerceIn(0f, 0.12f),
            msImagerWidth = sanitizeFloat(profile.msImagerWidth, 1.0f).coerceIn(0.6f, 1.08f),
            subExciterAmount = ((sanitizeFloat(profile.subExciterAmount, 0.5f) * 0.65f * 100f).roundToInt() / 100f)
                .coerceIn(0f, 1f),
            multibandGlueAmount = ((sanitizeFloat(profile.multibandGlueAmount, 0.5f) * 0.65f * 100f).roundToInt() / 100f)
                .coerceIn(0f, 1f)
        )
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
            Log.i(TAG, "Falling back to native Equalizer+BassBoost+Virtualizer+LoudnessEnhancer")
        }

        val legacyOk = attachLegacyEffects(safeSession)
        usingLegacyFallback = legacyOk
        return legacyOk
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun attachDynamicsProcessing(audioSessionId: Int, preEqBandCount: Int): Boolean {
        return try {
            val safeBands = preEqBandCount.coerceIn(10, 15)
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2,       // Independent L/R channels
                true,    // 10/15-Band or PEQ Pre-EQ
                safeBands,
                true,    // 4-Band Multiband Compressor (Sub 20-160Hz, Low-Mid 160-600Hz, Vocal 600-3.5kHz, Air 3.5-16kHz)
                4,
                true,    // 6-Band De-Harshed Independent L/R 360° Post-EQ
                6,
                true     // True-Peak Limiter (-0.5 dBTP)
            ).build()

            val dp = DynamicsProcessing(COOPERATIVE_PRIORITY, audioSessionId, config)
            dp.setControlStatusListener(controlListener)
            dp.enabled = true
            dynamicsProcessing = dp
            dynamicsAttachCount++
            oemControlLost = false
            isAttached = true
            true
        } catch (t: Throwable) {
            Log.w(TAG, "DynamicsProcessing attach unavailable on session $audioSessionId: ${t.message}")
            isAttached = false
            false
        }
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
            Log.w(TAG, "Legacy audio effect stack unavailable on session $audioSessionId: ${t.message}")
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
            return
        }
        decodedVocalCenterWeight = decoder.liveVocalCenterWeight.coerceIn(0f, 1f)
        decodedKickDholSubWeight = decoder.liveKickDholSubWeight.coerceIn(0f, 1f)
        decodedBansuriMelodyWeight = decoder.liveBansuriMelodyWeight.coerceIn(0f, 1f)
        decodedBansuriPanBiasLr = decoder.liveBansuriPanBiasLr.coerceIn(-1f, 1f)
        decodedPercussionAirWeight = decoder.livePercussionAirWeight.coerceIn(0f, 1f)
        decodedPadsHarmoniumWeight = decoder.livePadsHarmoniumWeight.coerceIn(0f, 1f)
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

        val targetSession = audioSessionId.coerceAtLeast(0)
        val desiredCount = desiredPreEqBandCount(profile)
        val needsReattach = !isAttached ||
            attachedSessionId != targetSession ||
            (!usingLegacyFallback && attachedPreEqBandCount != desiredCount)
        if (needsReattach) {
            if (!attach(targetSession, desiredCount) && targetSession != 0) {
                attach(0, desiredCount)
            }
        }
        val effectiveProfile = shapeProfileForDolbySynergy(profile, isDolbySynergyActive)

        // Always update deterministic DSP telemetry & per-channel L/R contour state (zero-alloc)
        val safeBands = desiredCount.coerceIn(10, 15)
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
        val (previewInL, previewInR) = computeConstantPowerChannelInputGains(
            baseInputGainDb = sanitizeFloat(effectiveProfile.preampDb, -1.0f).coerceIn(-6.0f, 0.0f),
            lrBalance = sanitizeFloat(effectiveProfile.lrBalance, 0f),
            flowLrDelta = previewFlowLr,
            effectiveTarget = effectiveTarget,
            dolbyActive = isDolbySynergyActive,
            soundSeparationEnabled = effectiveProfile.soundSeparationEnabled
        )
        lastAppliedLeftInputGainDb = previewInL
        lastAppliedRightInputGainDb = previewInR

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
                for (i in 0 until safeCount) {
                    outCutoffs[i] = BAND_FREQUENCIES.getOrElse(i) { 16000 }.toFloat()
                    val g = sanitizeFloat(profile.bands.getOrElse(i) { 0f }, 0f)
                    outGains[i] = if (dolbySynergyActive) g.coerceIn(-3.5f, 3.5f) else g
                }
            }
            EqMode.FIFTEEN_BAND -> {
                val src15 = if (profile.bands15.size == 15) profile.bands15 else EqBandHelper.resample10To15(profile.bands)
                for (i in 0 until safeCount) {
                    outCutoffs[i] = BAND_FREQUENCIES_15.getOrElse(i) { 16000 }.toFloat()
                    val g = sanitizeFloat(src15.getOrElse(i) { 0f }, 0f)
                    outGains[i] = if (dolbySynergyActive) g.coerceIn(-3.5f, 3.5f) else g
                }
            }
            EqMode.PARAMETRIC -> {
                val sortedPeq = profile.peqBands
                    .sortedBy { it.centerHz.coerceIn(20, 20000) }
                    .let { list ->
                        if (list.size >= safeCount) list.take(safeCount)
                        else list + EqBandHelper.defaultPeqBandsFrom(profile.bands).drop(list.size).take(safeCount - list.size)
                    }
                for (i in 0 until safeCount) {
                    val fHz = sortedPeq[i].centerHz.coerceIn(20, 20000).toFloat()
                    outCutoffs[i] = fHz
                    val evaluated = EqBandHelper.evaluatePeqGainAtHz(sortedPeq, fHz)
                    outGains[i] = if (dolbySynergyActive) evaluated.coerceIn(-3.5f, 3.5f) else evaluated
                }
                // Convert center frequencies to strictly monotonic DynamicsProcessing cutoffs in-place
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
        }

        if (profile.eqMode != EqMode.PARAMETRIC) {
            for (i in 0 until safeCount) {
                val minAllowed = if (i == 0) 20f else outCutoffs[i - 1] + 5f
                outCutoffs[i] = if (i == safeCount - 1) {
                    max(outCutoffs[i], minAllowed).coerceAtMost(20000f)
                } else {
                    outCutoffs[i].coerceIn(minAllowed, 19900f)
                }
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
                if (fc in 400f..650f) gain -= 1.35f
                if (fc in 3500f..5000f) gain -= deHarsh * 1.15f
                else if (fc in 1800f..2800f && gain > 1.4f) gain -= deHarsh * 0.55f
            } else if (spatialActive && fc in 3500f..5000f && gain > 2.2f) {
                gain -= deHarsh * 0.75f
            }
            outGains[i] = gain.coerceIn(-gainCap, gainCap)
        }
    }

    internal fun computeLoudnessMatchGainDb(
        profile: DeviceProfile,
        effectiveTarget: AudioTarget,
        clippingGuard: Boolean
    ): Float {
        val preEqBands = buildEffectivePreEqBands(profile, effectiveTarget)
        val postGains = computePostEqContour(profile, effectiveTarget)
        var effectivePreamp = sanitizeFloat(profile.preampDb, -1.0f).coerceIn(-6.0f, 0.0f)
        if (clippingGuard) {
            var maxBoost = preEqBands.maxOfOrNull { it.second } ?: 0f
            if (profile.bassBoost) maxBoost = max(maxBoost, 5.0f)
            if (profile.vocalClarity) maxBoost = max(maxBoost, 3.0f)
            if (maxBoost + effectivePreamp > 0f) {
                effectivePreamp = (-maxBoost * 0.42f).coerceIn(-6.0f, 0.0f)
            }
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
        val postAvg = if (postGains.isNotEmpty()) postGains.average().toFloat() else 0f
        val mbcLift = if (profile.multibandGlueEnabled && profile.multibandGlueAmount > 0.01f) {
            when (profile.masterDsp) {
                MasterDspMode.LATE_NIGHT_LOUDNESS -> 1.8f
                MasterDspMode.CLUB_PUNCH -> 0.8f
                else -> sanitizeFloat(profile.multibandGlueAmount, 0.5f) * 0.6f
            }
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

        val mbcOff = DynamicsProcessing.Mbc(true, false, 3)
        val mbcCutoffs = floatArrayOf(140f, 3800f, 20000f)
        for (b in 0 until 3) {
            mbcOff.setBand(
                b,
                DynamicsProcessing.MbcBand(false, mbcCutoffs[b], 15f, 100f, 1.0f, 0f, 6f, -70f, 1.0f, 0f, 0f)
            )
        }
        dp.setMbcAllChannelsTo(mbcOff)

        val postFreqs = floatArrayOf(60f, 180f, 800f, 2500f, 6500f, 14000f)
        val flatPost = DynamicsProcessing.Eq(true, true, 6)
        for (i in 0 until 6) {
            flatPost.setBand(i, DynamicsProcessing.EqBand(true, postFreqs[i], 0f))
        }
        dp.setPostEqAllChannelsTo(flatPost)

        val safetyLimiter = DynamicsProcessing.Limiter(true, true, 0, 1.0f, 42.0f, 10.0f, -0.2f, 0.0f)
        dp.setLimiterAllChannelsTo(safetyLimiter)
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

        var effectivePreamp = sanitizeFloat(profile.preampDb, -1.0f).coerceIn(-6.0f, 0.0f)
        if (clippingGuard) {
            var maxBoost = 0f
            for (i in 0 until bandCount) {
                if (scratchPreGains[i] > maxBoost) maxBoost = scratchPreGains[i]
            }
            if (profile.bassBoost) maxBoost = max(maxBoost, 5.0f)
            if (profile.vocalClarity) maxBoost = max(maxBoost, 3.0f)
            if (maxBoost + effectivePreamp > 0f) {
                effectivePreamp = (-maxBoost * 0.42f).coerceIn(-6.0f, 0.0f)
            }
        }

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
            soundSeparationEnabled = profile.soundSeparationEnabled
        )
        lastAppliedLeftInputGainDb = leftInputGainDb
        lastAppliedRightInputGainDb = rightInputGainDb
        dp.setInputGainbyChannel(0, leftInputGainDb)
        dp.setInputGainbyChannel(1, rightInputGainDb)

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

        if (profile.soundSeparationEnabled) {
            val preEqL = DynamicsProcessing.Eq(true, true, bandCount)
            val preEqR = DynamicsProcessing.Eq(true, true, bandCount)
            for (i in 0 until bandCount) {
                preEqL.setBand(i, DynamicsProcessing.EqBand(true, scratchPreCutoffs[i], scratchPreGainsLeft[i]))
                preEqR.setBand(i, DynamicsProcessing.EqBand(true, scratchPreCutoffs[i], scratchPreGainsRight[i]))
            }
            dp.setPreEqByChannelIndex(0, preEqL)
            dp.setPreEqByChannelIndex(1, preEqR)
        } else {
            val preEq = DynamicsProcessing.Eq(true, true, bandCount)
            for (i in 0 until bandCount) {
                preEq.setBand(i, DynamicsProcessing.EqBand(true, scratchPreCutoffs[i], scratchPreGainsLeft[i]))
            }
            dp.setPreEqAllChannelsTo(preEq)
        }

        // 4-Band Multiband Compressor (MBC) Separation:
        // Band 0 (20–160 Hz): 12 ms attack / 90 ms release / 2.2:1 ratio (tight sub-bass)
        // Band 1 (160–600 Hz): 1.4:1 gentle low-mid warmth & anti-mud control
        // Band 2 (600 Hz–3.5 kHz): 1.15:1 ratio + +0.8 dB post-gain (vocal presence protection)
        // Band 3 (3.5–16 kHz): 18 ms attack (crisp cymbals/shakers without sibilant pumping)
        val mbcActive = profile.multibandGlueEnabled && profile.multibandGlueAmount > 0.01f
        val mbc = DynamicsProcessing.Mbc(true, mbcActive, 4)
        val glue = sanitizeFloat(profile.multibandGlueAmount, 0.5f).coerceIn(0f, 1f)
        val punch = sanitizeFloat(profile.transientPunchAmount, 0.5f).coerceIn(0f, 1f)
        val subCutoff = if (isPhoneSpeaker) {
            profile.subMonoCutoffHz.toFloat().coerceIn(130f, 150f)
        } else {
            160f
        }
        val mbcCutoffs = floatArrayOf(subCutoff, 600f, 3500f, 16000f)
        for (b in 0 until 4) {
            val (bAttack, bRelease, bRatio, bThreshold, bPostGain) = when (b) {
                0 -> MbcBandSpec(
                    attackMs = (12f - (punch - 0.5f) * 3f).coerceIn(9f, 15f),
                    releaseMs = (90f - (glue - 0.5f) * 16f).coerceIn(70f, 110f),
                    ratio = (2.2f + (glue - 0.5f) * 0.6f).coerceIn(1.8f, 3.2f),
                    thresholdDb = if (profile.masterDsp == MasterDspMode.CLUB_PUNCH) -16.5f else -18.0f,
                    postGainDb = if (profile.masterDsp == MasterDspMode.CLUB_PUNCH) 1.1f else glue * 0.7f
                )
                1 -> MbcBandSpec(
                    attackMs = 18f,
                    releaseMs = 110f,
                    ratio = (1.4f + (glue - 0.5f) * 0.25f).coerceIn(1.2f, 1.9f),
                    thresholdDb = -19.0f,
                    postGainDb = if (profile.soundSeparationEnabled) -0.25f else 0.1f
                )
                2 -> MbcBandSpec(
                    attackMs = 16f,
                    releaseMs = 100f,
                    ratio = 1.15f,
                    thresholdDb = -17.5f,
                    postGainDb = if (profile.soundSeparationEnabled || profile.vocalClarity) 0.8f else 0.4f
                )
                else -> MbcBandSpec(
                    attackMs = 18f,
                    releaseMs = 85f,
                    ratio = (1.5f + deHarsh * 0.5f).coerceIn(1.3f, 2.4f),
                    thresholdDb = if (spatialActive) -19.5f else -18.0f,
                    postGainDb = if (profile.trebleAir) 0.5f else 0.2f
                )
            }
            mbc.setBand(
                b,
                DynamicsProcessing.MbcBand(
                    mbcActive,
                    mbcCutoffs[b],
                    bAttack,
                    bRelease,
                    bRatio,
                    bThreshold,
                    6f,
                    -70f,
                    1.0f,
                    0f,
                    bPostGain
                )
            )
        }
        dp.setMbcAllChannelsTo(mbc)

        // Independent Left (ch 0) & Right (ch 1) Post-EQ always applied for real L/R spatial imaging
        val postEqL = DynamicsProcessing.Eq(true, true, 6)
        val postEqR = DynamicsProcessing.Eq(true, true, 6)
        for (i in 0 until 6) {
            postEqL.setBand(i, DynamicsProcessing.EqBand(true, POST_EQ_CUTOFFS_HZ[i], scratchPostGainsLeft[i]))
            postEqR.setBand(i, DynamicsProcessing.EqBand(true, POST_EQ_CUTOFFS_HZ[i], scratchPostGainsRight[i]))
        }
        dp.setPostEqByChannelIndex(0, postEqL)
        dp.setPostEqByChannelIndex(1, postEqR)

        // True-Peak Limiter guardrail: tighten ceiling slightly when wide 360° + exciter are active
        val rawCeiling = sanitizeFloat(profile.limiterCeilingDb, -0.5f).coerceIn(-2.0f, -0.1f)
        val safeCeiling = if (spatialActive && (profile.trebleAir || profile.subExciterEnabled)) {
            min(rawCeiling, -0.5f)
        } else {
            rawCeiling
        }
        val limiter = DynamicsProcessing.Limiter(
            true,
            profile.truePeakLimiterEnabled,
            0,
            1.0f,
            42.0f,
            10.0f,
            safeCeiling,
            0.0f
        )
        dp.setLimiterAllChannelsTo(limiter)
    }

    /**
     * Computes the 6-band Post-EQ contour (60 Hz, 180 Hz, 800 Hz, 2.5 kHz, 6.5 kHz, 14 kHz)
     * with 360° phase-coherent sub-bass anchoring (< 140 Hz), device-aware Haas/reflection
     * clamping, and upper-mid/sibilance de-harshing (2.5–6.5 kHz).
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

        // 1. Master DSP contour
        when (profile.masterDsp) {
            MasterDspMode.STUDIO_GLUE -> {
                outGains[0] += 0.65f; outGains[1] += 0.35f; outGains[3] += 0.45f; outGains[5] += 0.45f
            }
            MasterDspMode.CLUB_PUNCH -> {
                outGains[0] += 2.0f; outGains[1] += 0.9f; outGains[2] -= 0.5f; outGains[4] += 0.55f
            }
            MasterDspMode.CONCERT_HALL_3D -> {
                outGains[0] += 0.65f; outGains[2] += 0.35f; outGains[3] += 0.55f; outGains[4] += 0.65f; outGains[5] += 1.15f
            }
            MasterDspMode.VOCAL_CLARITY -> {
                outGains[1] -= 1.15f; outGains[2] += 0.95f; outGains[3] += 1.55f; outGains[4] += 0.45f
            }
            MasterDspMode.REFERENCE_LINEAR -> Unit
            MasterDspMode.CINEMA_SURROUND -> {
                outGains[0] += 1.85f; outGains[1] -= 0.45f; outGains[3] += 1.05f; outGains[5] += 0.95f
            }
            MasterDspMode.LATE_NIGHT_LOUDNESS -> {
                outGains[0] += 1.60f; outGains[3] += 0.95f; outGains[4] += 0.85f; outGains[5] += 1.40f
            }
        }

        // 2. Beta DSP contour (de-harshed so 360 Micro-Haas & Vocal Air never sound metallic)
        when (profile.betaDsp) {
            BetaDspMode.BINAURAL_HRTF_3D -> {
                outGains[0] += 0.25f; outGains[2] += 0.30f; outGains[3] += 0.35f; outGains[5] += 0.55f
            }
            BetaDspMode.ANALOG_TUBE_WARMTH -> {
                outGains[0] += 0.45f; outGains[1] += 0.95f; outGains[2] += 0.55f; outGains[4] -= 0.35f; outGains[5] -= 0.30f
            }
            BetaDspMode.VOCAL_AIR_EXCITER -> {
                outGains[2] += 0.45f; outGains[3] += 0.55f; outGains[4] += 0.45f; outGains[5] += 1.45f
            }
            BetaDspMode.DYNAMIC_PHASE_BASS -> {
                outGains[0] += 1.65f; outGains[1] += 0.75f; outGains[2] -= 0.25f
            }
            BetaDspMode.MICRO_HAAS_360 -> {
                outGains[0] += 0.40f; outGains[1] -= 0.30f; outGains[2] += 0.55f; outGains[4] += 0.30f; outGains[5] += 0.95f
            }
            BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH -> {
                outGains[0] += 0.85f; outGains[3] += 0.75f; outGains[4] += 0.80f
            }
        }

        // 3. 3D Spatial Soundstage + Live Directional Proximity (Front FL/C/FR vs Rear BL/BR & SUB depth)
        val surroundAlloc = (
            weights[SpeakerNode.SL.ordinal] +
                weights[SpeakerNode.SR.ordinal] +
                weights[SpeakerNode.LR.ordinal] +
                weights[SpeakerNode.RL.ordinal] +
                weights[SpeakerNode.BL.ordinal] +
                weights[SpeakerNode.BR.ordinal]
            ) / 6f
        val subAlloc = weights[SpeakerNode.SUB.ordinal]
        val frontRearBias = computeFrontRearBiasFromWeights(weights)
        val synergyScale = if (dolbySynergyActive) 0.65f else 1.0f

        if (profile.spatializerEnabled) {
            val maxSafeWidth = if (isPhoneSpeaker) 1.08f.takeIf { dolbySynergyActive } ?: 1.24f else if (dolbySynergyActive) 1.08f else 1.55f
            val maxSafeRoom = if (dolbySynergyActive) 0.12f else if (isPhoneSpeaker) 0.24f else 0.45f
            val effectiveWidth = sanitizeFloat(profile.spatialWidth, 1.15f).coerceIn(0.5f, maxSafeWidth)
            val effectiveRoom = sanitizeFloat(profile.spatialRoomSize, 0.24f).coerceIn(0f, maxSafeRoom)
            val effectiveDepth = sanitizeFloat(profile.spatialDepth, 0.45f).coerceIn(0f, 0.75f)
            val microHaasFactor = (sanitizeFloat(profile.microHaasDelayMs, 0.68f).coerceIn(0.35f, 1.15f) / 1.15f)

            val wideDelta = ((effectiveWidth - 1.0f) * (0.65f + surroundAlloc * 0.45f)).coerceIn(0f, 0.55f)
            // Keep sub-bass (60 Hz) mono-anchored (<140 Hz) weighted by live SUB proximity
            outGains[0] += wideDelta * 0.50f + (subAlloc - 0.68f) * (if (isPhoneSpeaker) 0.90f else 1.35f) * synergyScale
            // Clean 180 Hz low-mid reflection build-up
            outGains[1] -= effectiveRoom * 0.65f
            // Anchor vocal center body at 800 Hz
            outGains[2] += (vocalFocus - 0.5f).coerceIn(0f, 0.45f) * 0.75f + effectiveDepth * 0.25f
            if (isPhoneSpeaker) {
                outGains[2] -= 0.95f + (microHaasFactor * 0.25f)
            }

            when {
                profile.spatialMode == SpatialRenderMode.HYBRID_HRTF_XTC -> {
                    outGains[3] -= deHarsh * (if (isPhoneSpeaker) 0.58f else 0.36f)
                    outGains[4] += (wideDelta * 0.28f) - (deHarsh * (if (isPhoneSpeaker) 0.72f else 0.50f))
                    outGains[5] += wideDelta * (if (isPhoneSpeaker) 0.62f else 0.82f)
                }
                profile.spatialMode == SpatialRenderMode.CROSSTALK_CANCEL || isPhoneSpeaker -> {
                    outGains[3] -= deHarsh * (if (isPhoneSpeaker) 0.60f else 0.40f)
                    outGains[4] -= deHarsh * (if (isPhoneSpeaker) 0.75f else 0.55f)
                    outGains[5] += wideDelta * 0.52f
                }
                else -> {
                    outGains[3] -= deHarsh * 0.25f
                    outGains[4] += (wideDelta * 0.45f) - (deHarsh * 0.45f)
                    outGains[5] += wideDelta * 0.75f
                }
            }
        } else {
            outGains[0] += (subAlloc - 0.68f) * (if (isPhoneSpeaker) 0.75f else 1.10f) * synergyScale
        }

        // Front (FL/C/FR) vs Rear (BL/BR) depth shaping on Post-EQ presence/air vs warm surround depth
        if (abs(frontRearBias) > 0.01f) {
            if (frontRearBias > 0f) {
                outGains[1] -= frontRearBias * 0.45f * synergyScale
                outGains[3] += frontRearBias * 0.85f * synergyScale
                outGains[4] += frontRearBias * 0.42f * synergyScale
                outGains[5] += frontRearBias * 0.95f * synergyScale
            } else {
                val rearPull = -frontRearBias
                outGains[1] += rearPull * 1.15f * synergyScale
                outGains[3] -= rearPull * 0.90f * synergyScale
                outGains[4] -= rearPull * 1.05f * synergyScale
                outGains[5] -= rearPull * 0.80f * synergyScale
            }
        }

        if (profile.msImagerEnabled && abs(profile.msImagerWidth - 1.0f) > 0.03f) {
            val maxMs = if (dolbySynergyActive) 1.08f else if (isPhoneSpeaker) 1.20f else 1.50f
            val msDelta = (sanitizeFloat(profile.msImagerWidth, 1.0f).coerceIn(0.6f, maxMs) - 1.0f)
                .coerceIn(-0.4f, 0.5f)
            outGains[0] += msDelta * 0.30f
            outGains[3] += msDelta * 0.28f
            outGains[5] += msDelta * 0.45f
        }

        // 4. Upper-mid / sibilance guardrail: prevent stacked 2.5 kHz / 6.5 kHz harshness
        val maxUpperMid = 2.2f - (deHarsh * 0.65f)
        if (outGains[3] > maxUpperMid) {
            outGains[3] = maxUpperMid + (outGains[3] - maxUpperMid) * 0.25f
        }
        if (outGains[4] > maxUpperMid - 0.2f) {
            outGains[4] = (maxUpperMid - 0.2f) + (outGains[4] - (maxUpperMid - 0.2f)) * 0.20f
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
            legacyVirtualizer?.enabled = profile.spatializerEnabled || profile.msImagerEnabled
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
                        profile.bassBoost -> if (isPhoneSpeaker) 450 else 700
                        profile.subExciterEnabled -> (profile.subExciterAmount * (if (isPhoneSpeaker) 420f else 600f)).roundToInt()
                        else -> 0
                    }.coerceIn(0, 1000)
                    bb.setStrength(strength.toShort())
                }
            }

            legacyVirtualizer?.let { virt ->
                if (virt.strengthSupported) {
                    val maxVirt = if (isPhoneSpeaker) 380 else 640
                    val normWidth = ((profile.spatialWidth - 0.5f) / 1.5f).coerceIn(0f, 1f)
                    val strength = (normWidth * maxVirt.toFloat()).roundToInt().coerceIn(0, maxVirt)
                    virt.setStrength(strength.toShort())
                }
            }

            legacyLoudness?.let { loud ->
                val targetGainMb = when (profile.masterDsp) {
                    MasterDspMode.LATE_NIGHT_LOUDNESS -> 300
                    MasterDspMode.CLUB_PUNCH -> 180
                    else -> ((profile.preampDb + 2.0f) * 90f).roundToInt().coerceIn(0, 180)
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
        val safeX = if (masterX.isFinite()) masterX.coerceIn(0.08f, 0.92f) else 0.50f
        val safeY = if (masterY.isFinite()) masterY.coerceIn(0.08f, 0.92f) else 0.50f
        liveMasterX = safeX
        liveMasterY = safeY

        Master360MotionEngine.fillLiveProximityWeightsZeroAlloc(
            profile = profile,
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

        val anchor = profile.speakerPositions[SpeakerNode.MASTER.key]
        val cues = Master360MotionEngine.computeSurroundCues(
            masterX = safeX,
            masterY = safeY,
            anchor = anchor ?: SpeakerCoordinate(0.50f, 0.50f)
        )
        val dolbyActive = isDolbySynergyActive
        val bandCount = attachedPreEqBandCount.coerceIn(10, 15)

        fillEffectivePreEqIntoScratch(
            profile = profile,
            effectiveTarget = effectiveTarget,
            safeCount = bandCount,
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbyActive,
            outCutoffs = scratchPreCutoffs,
            outGains = scratchPreGains
        )
        fillPostEqContourIntoScratch(
            profile = profile,
            effectiveTarget = effectiveTarget,
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbyActive,
            outGains = scratchPostGains
        )
        applyMultiBandSoundSeparationZeroAlloc(
            profile = profile,
            bandCount = bandCount,
            weights = scratchNodeWeights,
            dolbySynergyActive = dolbyActive,
            cues = cues,
            applySlew = true
        )

        var effectivePreamp = sanitizeFloat(profile.preampDb, -1.0f).coerceIn(-6.0f, 0.0f)
        if (clippingGuard) {
            var maxBoost = 0f
            for (i in 0 until bandCount) {
                if (scratchPreGains[i] > maxBoost) maxBoost = scratchPreGains[i]
            }
            if (profile.bassBoost) maxBoost = max(maxBoost, 5.0f)
            if (profile.vocalClarity) maxBoost = max(maxBoost, 3.0f)
            if (maxBoost + effectivePreamp > 0f) {
                effectivePreamp = (-maxBoost * 0.42f).coerceIn(-6.0f, 0.0f)
            }
        }

        val combinedFlowLr = (flowLrDelta + cues.lrPanOffset * 0.35f).coerceIn(-1.0f, 1.0f)
        val (leftInDb, rightInDb) = computeConstantPowerChannelInputGains(
            baseInputGainDb = effectivePreamp,
            lrBalance = sanitizeFloat(profile.lrBalance, 0f),
            flowLrDelta = combinedFlowLr,
            effectiveTarget = effectiveTarget,
            dolbyActive = dolbyActive,
            soundSeparationEnabled = profile.soundSeparationEnabled
        )
        lastAppliedLeftInputGainDb = leftInDb
        lastAppliedRightInputGainDb = rightInDb

        val dp = dynamicsProcessing ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return

        try {
            dp.setInputGainbyChannel(0, leftInDb)
            dp.setInputGainbyChannel(1, rightInDb)

            if (profile.soundSeparationEnabled) {
                val preEqL = DynamicsProcessing.Eq(true, true, bandCount)
                val preEqR = DynamicsProcessing.Eq(true, true, bandCount)
                for (i in 0 until bandCount) {
                    preEqL.setBand(i, DynamicsProcessing.EqBand(true, scratchPreCutoffs[i], scratchPreGainsLeft[i]))
                    preEqR.setBand(i, DynamicsProcessing.EqBand(true, scratchPreCutoffs[i], scratchPreGainsRight[i]))
                }
                dp.setPreEqByChannelIndex(0, preEqL)
                dp.setPreEqByChannelIndex(1, preEqR)
            } else {
                val preEq = DynamicsProcessing.Eq(true, true, bandCount)
                for (i in 0 until bandCount) {
                    preEq.setBand(i, DynamicsProcessing.EqBand(true, scratchPreCutoffs[i], scratchPreGainsLeft[i]))
                }
                dp.setPreEqAllChannelsTo(preEq)
            }

            // Always apply independent Left (ch 0) & Right (ch 1) Post-EQ for real 360° L/R imaging
            val postEqL = DynamicsProcessing.Eq(true, true, 6)
            val postEqR = DynamicsProcessing.Eq(true, true, 6)
            for (i in 0 until 6) {
                postEqL.setBand(i, DynamicsProcessing.EqBand(true, POST_EQ_CUTOFFS_HZ[i], scratchPostGainsLeft[i]))
                postEqR.setBand(i, DynamicsProcessing.EqBand(true, POST_EQ_CUTOFFS_HZ[i], scratchPostGainsRight[i]))
            }
            dp.setPostEqByChannelIndex(0, postEqL)
            dp.setPostEqByChannelIndex(1, postEqR)
        } catch (t: Throwable) {
            Log.w(TAG, "Master 360° live surround update skipped: ${t.message}")
        }
    }

    /**
     * Constant-power Left (`ch 0`) and Right (`ch 1`) input gain panning across `setInputGainbyChannel`.
     * - Prevents perceived volume drops when `MASTER` moves off-center.
     * - Caps pan spread at `±1.2 dB` on `PHONE_SPEAKER` and up to `±2.8 dB` on Headphones/BT/Wired.
     * - Scales conservatively when Dolby Atmos Synergy is active.
     */
    internal fun computeConstantPowerChannelInputGains(
        baseInputGainDb: Float,
        lrBalance: Float,
        flowLrDelta: Float,
        effectiveTarget: AudioTarget,
        dolbyActive: Boolean,
        soundSeparationEnabled: Boolean = true
    ): Pair<Float, Float> {
        val maxPanDb = when {
            effectiveTarget == AudioTarget.PHONE_SPEAKER -> 1.2f
            dolbyActive -> 1.5f
            else -> 2.8f
        }
        val sepScale = if (soundSeparationEnabled) 0.72f else 1.0f
        val panNorm = (sanitizeFloat(lrBalance, 0f) * 0.75f + sanitizeFloat(flowLrDelta, 0f) * sepScale)
            .coerceIn(-1.0f, 1.0f)
        // Constant-power law: boost closer ear slightly while attenuating opposite ear symmetrically
        // so total RMS energy (L^2 + R^2) remains constant with zero perceived volume dip.
        val halfOffsetDb = panNorm * maxPanDb
        val energyCompDb = -0.18f * abs(panNorm) * (maxPanDb / 2.8f)
        val leftDb = (baseInputGainDb - halfOffsetDb + energyCompDb).coerceIn(-9.0f, 0.0f)
        val rightDb = (baseInputGainDb + halfOffsetDb + energyCompDb).coerceIn(-9.0f, 0.0f)
        return leftDb to rightDb
    }

    /**
     * Zero-allocation 4-zone Multi-Band Sound Separation + True Front/Rear Pinna Positioning across
     * independent Left (`ch 0`) and Right (`ch 1`) Post-EQ & Pre-EQ channels:
     * 1. **Vocals (`C` — Center, `300 Hz – 1.0 kHz` core):** Strictly symmetric (`L == R`) so singing stays rock-solid center.
     * 2. **Dhol / Bass (`SUB`, `BL`, `BR`, `20 – 160 Hz`):** Symmetric phase-coherent sub-bass proximity (`+0.0 to +2.4 dB`)
     *    + studio-grade subtractive mud-pocket carving (`-1.5 to -2.2 dB` at `240–340 Hz`) when Sound Separation is ON.
     * 3. **Instruments / Melody (`FL`, `FR`, `L`, `R`, `1.0 – 5.5 kHz`):** Complementary asymmetric L/R Post-EQ panning (`±1.5 to ±2.8 dB`).
     * 4. **Percussion / Shimmer / Air (`SL`, `SR`, `7 – 16 kHz`):** Wide air dispersion (`±1.2 dB` scaled by `SL`/`SR`).
     * 5. **Front vs. Rear Pinna Shadowing:** Front (`C`/`FL`/`FR`) lifts `2.5–4.5 kHz` (`+1.5 dB`) & `8–12 kHz` (`+1.0 dB`);
     *    Rear (`BL`/`BR`) applies `-2.2 dB` roll-off above `6.5 kHz`, `-1.5 dB` notch at `3.2 kHz`, and `+1.0 dB` warm body at `180–280 Hz`.
     */
    private fun applyMultiBandSoundSeparationZeroAlloc(
        profile: DeviceProfile,
        bandCount: Int,
        weights: FloatArray,
        dolbySynergyActive: Boolean,
        cues: Master360MotionEngine.SurroundAcousticCues?,
        applySlew: Boolean = false
    ) {
        val preCap = if (dolbySynergyActive) 3.5f else 12.0f
        val postCap = if (dolbySynergyActive) 3.5f else 6.0f
        val cueScale = if (dolbySynergyActive) 0.58f else 1.0f

        val frontRearBias = computeFrontRearBiasFromWeights(weights)
        val frontPull = frontRearBias.coerceAtLeast(0f) / 0.75f
        val rearPull = (-frontRearBias).coerceAtLeast(0f) / 0.75f
        val subWeight = weights[SpeakerNode.SUB.ordinal].coerceIn(0f, 1.35f)
        val subProximityDb = ((subWeight - 0.55f).coerceIn(0f, 0.80f) / 0.80f * 2.4f) * cueScale

        // Studio-grade subtractive mud-pocket carving (-1.5 to -2.2 dB at 240–340 Hz) when Sound Separation is ON
        val mudCarveDb = if (profile.soundSeparationEnabled) {
            val sepIntensity = profile.effectiveSoundSeparationMode.vocalScale.coerceIn(0.85f, 1.30f)
            val rawCarve = -(1.55f + (sepIntensity - 0.85f) * 1.44f).coerceIn(1.50f, 2.20f)
            rawCarve * (if (dolbySynergyActive) 0.75f else 1.0f)
        } else {
            0f
        }
        lastAppliedMudCarveDb = mudCarveDb

        // Base 6-band Post-EQ contour (60 Hz, 260 Hz, 800 Hz, 2500 Hz, 6500 Hz, 14000 Hz)
        // with true Front vs Rear psychoacoustic pinna shadowing & SUB proximity
        for (i in 0 until 6) {
            val pinnaDelta = when (i) {
                0 -> subProximityDb
                1 -> (rearPull * 1.05f + (cues?.rearWarmthDb ?: 0f) * 0.45f) * cueScale + mudCarveDb
                2 -> 0f
                3 -> (frontPull * 1.50f - rearPull * 1.50f + (cues?.rearPinnaShadeDb ?: 0f) * 0.35f) * cueScale
                4 -> (frontPull * 0.90f - rearPull * 2.20f + (cues?.rearPinnaShadeDb ?: 0f) * 0.50f) * cueScale
                5 -> (frontPull * 1.05f - rearPull * 2.20f + (cues?.frontAirBoostDb ?: 0f) * 0.40f) * cueScale
                else -> 0f
            }
            val basePost = (scratchPostGains[i] + pinnaDelta).coerceIn(-postCap, postCap)
            scratchPostGains[i] = basePost
            scratchPostGainsLeft[i] = basePost
            scratchPostGainsRight[i] = basePost
        }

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
            lastAppliedInstLrPanDb = 0f
            lastAppliedAirSurroundDb = 0f
            val baseMs = sanitizeFloat(profile.msImagerWidth, 1.0f)
            lastAppliedEffectiveMsWidth = if (dolbySynergyActive) baseMs.coerceIn(0.60f, 1.08f) else baseMs.coerceIn(0.60f, 1.60f)
            // Even when Sound Separation is OFF, still apply gentle L/R Post-EQ panning when MASTER is off-center
            val rawLr = (((wFR + wR) - (wFL + wL)) * 0.5f).coerceIn(-0.85f, 0.85f)
            val gentlePan = (rawLr * 1.35f * cueScale).coerceIn(-1.45f, 1.45f)
            scratchPostGainsLeft[3] = (scratchPostGainsLeft[3] - gentlePan).coerceIn(-postCap, postCap)
            scratchPostGainsRight[3] = (scratchPostGainsRight[3] + gentlePan).coerceIn(-postCap, postCap)
            scratchPostGainsLeft[4] = (scratchPostGainsLeft[4] - gentlePan * 0.80f).coerceIn(-postCap, postCap)
            scratchPostGainsRight[4] = (scratchPostGainsRight[4] + gentlePan * 0.80f).coerceIn(-postCap, postCap)
            if (applySlew) slewPostEqZeroAlloc(postCap) else snapshotSlewedPostEqZeroAlloc()
            return
        }

        val locked = activeLockedFlowNodes
        val vocalDecodedLift = if (!locked.contains(SpeakerNode.C.key)) decodedVocalCenterWeight * 0.45f else 0f
        val kickDecodedLift = if (!locked.contains(SpeakerNode.SUB.key)) decodedKickDholSubWeight * 0.52f else 0f
        val instDecodedPan = if (!locked.contains(SpeakerNode.FL.key) && !locked.contains(SpeakerNode.FR.key)) {
            decodedBansuriMelodyWeight * decodedBansuriPanBiasLr * 0.65f
        } else {
            0f
        }
        val airDecodedLift = if (!locked.contains(SpeakerNode.SL.key) && !locked.contains(SpeakerNode.SR.key)) {
            decodedPercussionAirWeight * 0.48f + decodedPadsHarmoniumWeight * 0.25f
        } else {
            0f
        }

        val sepMode = profile.effectiveSoundSeparationMode
        val vocalFocus = sanitizeFloat(profile.stereoVocalCenterFocus, 0.68f).coerceIn(0.40f, 0.96f)
        val rawVocalAnchor = (((wC.coerceAtLeast(0.55f) - 0.45f) * 1.15f + (vocalFocus - 0.50f) * 0.85f + vocalDecodedLift)
            * sepMode.vocalScale).coerceIn(0.20f, 1.85f)
        val vocalAnchorDb = rawVocalAnchor * cueScale

        val rearLowAvg = (wBL + wBR) * 0.5f
        val rawBassAnchor = ((((wSUB.coerceAtLeast(0.68f) * 0.72f + rearLowAvg.coerceAtLeast(0.52f) * 0.28f) - 0.50f) * 1.90f + kickDecodedLift)
            * sepMode.bassSubScale).coerceIn(0.20f, 1.95f)
        val bassSubAnchorDb = rawBassAnchor * cueScale

        // Complementary L/R instrument panning (1.0 – 5.5 kHz): up to ±2.8 dB (+Right / -Left when shifting Right)
        val instRight = (wFR + wR) * 0.5f
        val instLeft = (wFL + wL) * 0.5f
        val instDelta = (instRight - instLeft).coerceIn(-0.90f, 0.90f)
        val instLrPanDb = (((instDelta * 2.85f + instDecodedPan) * sepMode.instPanScale) * cueScale).coerceIn(-2.80f, 2.80f)

        // Wide air dispersion (7 – 16 kHz): ±1.2 dB scaled by SL/SR
        val airAvg = (wSL + wSR) * 0.5f
        val airDelta = (wSR - wSL).coerceIn(-0.85f, 0.85f)
        val airSurroundDb = ((((airAvg - 0.46f) * 1.55f + airDecodedLift) * sepMode.airSurroundScale).coerceIn(-0.35f, 1.55f)) * cueScale
        val airSidePanDb = (airDelta * 1.35f * sepMode.airSurroundScale * cueScale).coerceIn(-1.20f, 1.20f)

        val baseMsWidth = sanitizeFloat(profile.msImagerWidth, 1.08f) * sepMode.msWidthScale
        val msModulation = (decodedPercussionAirWeight * 0.14f + decodedPadsHarmoniumWeight * 0.10f) - (decodedVocalCenterWeight * 0.05f)
        val maxMsWidth = if (dolbySynergyActive) 1.08f else 1.60f
        lastAppliedEffectiveMsWidth = (baseMsWidth + msModulation * cueScale).coerceIn(0.60f, maxMsWidth)

        lastAppliedVocalCenterAnchorDb = vocalAnchorDb
        lastAppliedBassSubAnchorDb = bassSubAnchorDb
        lastAppliedInstLrPanDb = instLrPanDb
        lastAppliedAirSurroundDb = airSurroundDb

        // Band 0 (60 Hz): Symmetric phase-coherent sub-bass punch
        val sub60 = (scratchPostGains[0] + bassSubAnchorDb * 0.55f).coerceIn(-postCap, postCap)
        scratchPostGainsLeft[0] = sub60
        scratchPostGainsRight[0] = sub60

        // Band 1 (260 Hz): Symmetric mud-pocket carving (already includes mudCarveDb + rear warmth)
        val mud260 = scratchPostGains[1].coerceIn(-postCap, postCap)
        scratchPostGainsLeft[1] = mud260
        scratchPostGainsRight[1] = mud260

        // Band 2 (800 Hz): Strictly centered vocal core (300 Hz – 1.0 kHz) -> L == R
        val vocalCore800 = (scratchPostGains[2] + vocalAnchorDb * 0.58f).coerceIn(-postCap, postCap)
        scratchPostGainsLeft[2] = vocalCore800
        scratchPostGainsRight[2] = vocalCore800

        // Band 3 (2500 Hz) & Band 4 (6500 Hz): Complementary L/R instrument panning (1.0 – 5.5 kHz)
        scratchPostGainsLeft[3] = (scratchPostGains[3] + vocalAnchorDb * 0.32f - instLrPanDb * 0.92f).coerceIn(-postCap, postCap)
        scratchPostGainsRight[3] = (scratchPostGains[3] + vocalAnchorDb * 0.32f + instLrPanDb * 0.92f).coerceIn(-postCap, postCap)

        scratchPostGainsLeft[4] = (scratchPostGains[4] + airSurroundDb * 0.40f - instLrPanDb * 0.98f - airSidePanDb * 0.45f).coerceIn(-postCap, postCap)
        scratchPostGainsRight[4] = (scratchPostGains[4] + airSurroundDb * 0.40f + instLrPanDb * 0.98f + airSidePanDb * 0.45f).coerceIn(-postCap, postCap)

        // Band 5 (14000 Hz): Wide air dispersion (7 – 16 kHz) scaled by SL/SR
        scratchPostGainsLeft[5] = (scratchPostGains[5] + airSurroundDb * 0.85f - airSidePanDb * 0.95f - instLrPanDb * 0.25f).coerceIn(-postCap, postCap)
        scratchPostGainsRight[5] = (scratchPostGains[5] + airSurroundDb * 0.85f + airSidePanDb * 0.95f + instLrPanDb * 0.25f).coerceIn(-postCap, postCap)

        if (applySlew) slewPostEqZeroAlloc(postCap) else snapshotSlewedPostEqZeroAlloc()

        // Apply per-channel Pre-EQ directional separation while keeping sub-bass (< 180 Hz) & vocal core (300-1000 Hz) centered
        for (i in 0 until bandCount) {
            val fc = scratchPreCutoffs[i]
            val basePre = scratchPreGains[i]
            when {
                fc <= 180f -> {
                    val monoLow = basePre.coerceIn(-preCap, preCap)
                    scratchPreGainsLeft[i] = monoLow
                    scratchPreGainsRight[i] = monoLow
                }
                fc in 220f..340f -> {
                    val carved = (basePre + mudCarveDb * 0.40f).coerceIn(-preCap, preCap)
                    scratchPreGainsLeft[i] = carved
                    scratchPreGainsRight[i] = carved
                }
                fc in 341f..1000f -> {
                    val vocalCore = (basePre + vocalAnchorDb * 0.30f).coerceIn(-preCap, preCap)
                    scratchPreGainsLeft[i] = vocalCore
                    scratchPreGainsRight[i] = vocalCore
                }
                fc in 1001f..5800f -> {
                    val iPan = instLrPanDb * 0.78f
                    scratchPreGainsLeft[i] = (basePre + vocalAnchorDb * 0.16f - iPan).coerceIn(-preCap, preCap)
                    scratchPreGainsRight[i] = (basePre + vocalAnchorDb * 0.16f + iPan).coerceIn(-preCap, preCap)
                }
                fc > 5800f -> {
                    val aLift = airSurroundDb * 0.50f
                    val aPan = airSidePanDb * 0.72f + instLrPanDb * 0.22f
                    scratchPreGainsLeft[i] = (basePre + aLift - aPan).coerceIn(-preCap, preCap)
                    scratchPreGainsRight[i] = (basePre + aLift + aPan).coerceIn(-preCap, preCap)
                }
            }
        }
    }

    private fun slewPostEqZeroAlloc(postCap: Float) {
        if (!hasSlewedPostEqState) {
            snapshotSlewedPostEqZeroAlloc()
            return
        }
        for (i in 0 until 6) {
            val dL = (scratchPostGainsLeft[i] - lastSlewedPostEqLeft[i]).coerceIn(-MAX_SLEW_DB_PER_TICK, MAX_SLEW_DB_PER_TICK)
            val dR = (scratchPostGainsRight[i] - lastSlewedPostEqRight[i]).coerceIn(-MAX_SLEW_DB_PER_TICK, MAX_SLEW_DB_PER_TICK)
            val nextL = (lastSlewedPostEqLeft[i] + dL).coerceIn(-postCap, postCap)
            val nextR = (lastSlewedPostEqRight[i] + dR).coerceIn(-postCap, postCap)
            scratchPostGainsLeft[i] = nextL
            scratchPostGainsRight[i] = nextR
            lastSlewedPostEqLeft[i] = nextL
            lastSlewedPostEqRight[i] = nextR
        }
    }

    private fun snapshotSlewedPostEqZeroAlloc() {
        for (i in 0 until 6) {
            lastSlewedPostEqLeft[i] = scratchPostGainsLeft[i]
            lastSlewedPostEqRight[i] = scratchPostGainsRight[i]
        }
        hasSlewedPostEqState = true
    }

    private data class MbcBandSpec(
        val attackMs: Float,
        val releaseMs: Float,
        val ratio: Float,
        val thresholdDb: Float,
        val postGainDb: Float
    )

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
        const val MAX_SLEW_DB_PER_TICK = 0.35f
        internal val POST_EQ_CUTOFFS_HZ = floatArrayOf(60f, 260f, 800f, 2500f, 6500f, 14000f)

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
    }
}
