package com.example.dsp

import android.content.Context
import com.example.audio.StudioAudioRuntime
import com.example.model.AudioTarget
import com.example.model.BetaDspMode
import com.example.model.ConnectedOutputKind
import com.example.model.DeviceCategory100M
import com.example.model.DeviceProfile
import com.example.model.DspSource
import com.example.model.EqBandHelper
import com.example.model.IndustryPresetCatalog
import com.example.model.MasterDspMode
import com.example.model.MasterOrbitMode
import com.example.model.MediaTrackInfo
import com.example.model.MidShiftSensitivity
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.model.SpatialRenderMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import com.example.model.StudioPreset
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Triple-AI Song Selector, 1M Stereo Pre-Layout, 360° Spatial & [FLOW] Speaker Judge,
 * and 100% Local Offline 1B/100M Acoustic Manifold Engine:
 *
 * - **AI #1 (11M DSP + 1M Stereo Pre-Layout Retriever):** Queries [CentroidBankEngine] via
 *   read-only [MappedLutBankReader] in < 20 ms with a 10-slot circular cooldown.
 * - **AI #2 (Song-Aware Judge AI + Industry/User Preset Arbitrator):** Evaluates **Industry DSP**,
 *   **Industry & User Presets**, **1M Stereo Pre-Layouts**, and AI #1's **Top-8 11M Bank**
 *   candidates using active MediaSession metadata + live FFT vocal/bass/crest profile.
 * - **AI #3 (Dedicated Spatial, 360° Acoustic & [FLOW] Speaker Judge AI):** Evaluates track
 *   dynamics, vocal centrality, bass energy, upper-mid harshness (2.5–6.5 kHz), and output route
 *   to tune 3D Spatial Soundstage, 1M Stereo Pre-Layout, 6 Beta DSP Modes, AND `[FLOW]` 360°
 *   speaker node coordinates, channel gains, and `[CUSTOM ROUTE]` when permitted.
 * - **Strict Per-Section AI Access & Manual Override Locks:** Every section (`Presets`, `Master DSP`,
 *   `Industry Rack`, `Beta DSP`, `3D Spatial + 1M Stereo`, and `[FLOW] Speaker Map`) obeys both
 *   the Master `aiAccessEnabled` flag, its own per-section AI switch, and per-section Manual Locks
 *   with ZERO snap-back.
 */
class SongIqEngine(
    private val bankEngine: CentroidBankEngine,
    private val phoneManifold: PhoneSpeakerManifold5M = PhoneSpeakerManifold5M(bankEngine.bankDirectory),
    val pahariManifold: PahariMusicManifold100M = PahariMusicManifold100M(bankEngine.bankDirectory),
    val allGenreManifold: AllGenreMusicManifold100M = AllGenreMusicManifold100M(bankEngine.bankDirectory),
    private val absoluteManifold1B: AbsoluteSoundManifold1B = AbsoluteSoundManifold1B(
        bankDir = bankEngine.bankDirectory,
        pahariManifold = pahariManifold,
        allGenreManifold = allGenreManifold
    )
) {

    data class SpatialJudgeDecision(
        val stereoLayoutName: String,
        val stereoVocalCenterFocus: Float,
        val subMonoCutoffHz: Int,
        val spatialDeHarshAmount: Float,
        val spatializerEnabled: Boolean,
        val spatialMode: SpatialRenderMode,
        val spatialWidth: Float,
        val spatialDepth: Float,
        val spatialRoomSize: Float,
        val recommendedBetaDsp: BetaDspMode,
        val recommendedMsWidth: Float,
        val lrMicroBalance: Float,
        val spatialScore: Float,
        val summary: String,
        val microHaasDelayMs: Float = 0.68f,
        val phoneManifold5MActive: Boolean = false,
        val phoneManifold5MPresetId: Int? = null,
        val phoneManifold5MSummary: String = "",
        val phoneResonanceCutDb: Float = 0.0f,
        val phoneUpperMidDeHarshDb: Float = 0.0f
    )

    data class FlowSpeakerDecision(
        val speakerPositions: Map<String, SpeakerCoordinate>,
        val speakerNodeGains: Map<String, Float>,
        val customRoute: List<String>,
        val speakerNodePercentages: Map<String, Int> = SpeakerNode.defaultNodePercentages()
    )

    data class BalancedDynamicsDecision(
        val subExciterEnabled: Boolean,
        val subExciterAmt: Float,
        val multibandGlueEnabled: Boolean,
        val multibandGlueAmt: Float,
        val transientPunchAmt: Float,
        val truePeakLimiterEnabled: Boolean,
        val limiterCeilingDb: Float,
        val preampDb: Float
    )

    data class AdaptationResult(
        val bands: List<Float>,
        val preampDb: Float,
        val masterDsp: MasterDspMode,
        val betaDsp: BetaDspMode,
        val dspSource: DspSource,
        val judgeScore: Float,
        val matchedPresetTitle: String? = null,
        val msImagerEnabled: Boolean = true,
        val msImagerWidth: Float,
        val subExciterEnabled: Boolean = true,
        val subExciterAmt: Float,
        val multibandGlueEnabled: Boolean = true,
        val multibandGlueAmt: Float,
        val transientPunchAmt: Float,
        val truePeakLimiterEnabled: Boolean = true,
        val limiterCeilingDb: Float,
        val lrBalance: Float = 0.0f,
        val bassBoost: Boolean,
        val vocalClarity: Boolean,
        val trebleAir: Boolean,
        val speakerProtection: Boolean = true,
        // 1M Stereo Pre-Layout, 5M Phone Stereo Speaker Manifold & 360° Spatial Judge AI outputs
        val stereoLayoutName: String,
        val stereoVocalCenterFocus: Float,
        val subMonoCutoffHz: Int,
        val spatialDeHarshAmount: Float,
        val spatializerEnabled: Boolean,
        val spatialMode: SpatialRenderMode,
        val spatialWidth: Float,
        val spatialDepth: Float,
        val spatialRoomSize: Float,
        val spatialJudgeScore: Float,
        val spatialJudgeSummary: String,
        // [FLOW] 360° Dynamic Speaker Positioning, Per-Node Gains & Live % Allocation
        val speakerPositions: Map<String, SpeakerCoordinate> = SpeakerNode.defaultNormalizedPositions(),
        val speakerNodeGains: Map<String, Float> = SpeakerNode.defaultNodeGains(),
        val customRoute: List<String> = SpeakerNode.allNodeKeys,
        val speakerNodePercentages: Map<String, Int> = SpeakerNode.defaultNodePercentages(),
        val microHaasDelayMs: Float = 0.68f,
        val phoneManifold5MActive: Boolean = false,
        val phoneManifold5MPresetId: Int? = null,
        val phoneManifold5MSummary: String = "",
        val masterChoreography: Master360MotionEngine.AiMasterChoreographyDecision = Master360MotionEngine.AiMasterChoreographyDecision(
            shouldRotate = false,
            effectivePattern = com.example.model.MasterOrbitMode.STATIC_CENTER,
            recommendedSpeed = 0.50f,
            recommendedRadius = 0.22f
        ),
        val estimatedBpm: Float = 100f,
        val liveRmsEnergy: Float = 0.5f,
        val recommendedRampMs: Int = 350,
        val dolbySynergyActive: Boolean = false,
        val bands15: List<Float>? = null,
        val peqBands: List<PeqBand>? = null,
        val presetId1B: Long? = null,
        val recommendedOrbitMode1B: MasterOrbitMode? = null,
        val pahariSubGenre: PahariMusicManifold100M.PahariSubGenre? = null,
        val pahariPresetId100M: Long? = null,
        val allGenreFamily: AllGenreMusicManifold100M.MusicGenreFamily? = null,
        val allGenrePresetId100M: Long? = null,
        val recommendedSeparationMode: com.example.model.SoundSeparationMode = com.example.model.SoundSeparationMode.PAHARI_FOLK,
        val recommendedSeparationStrength: Float = 1.0f,
        val matchedPresetId: String? = null,
        val detectedSongType: PresetLibraryAiIntelligence.SongType = PresetLibraryAiIntelligence.SongType.POP_MODERN_VOCAL,
        val detectedSection: PresetLibraryAiIntelligence.SongSection = PresetLibraryAiIntelligence.SongSection.VOCAL_VERSE,
        val sectionTransitionReason: String = "",
        val profileLabel: String,
        val statusMessage: String,
        val searchTimeMs: Float
    )

    data class BeatPacingSnapshot(
        val estimatedBpm: Float,
        val rmsEnergy: Float,
        val onsetFlux: Float,
        val recommendedRampMs: Int,
        val effectiveSensitivity: MidShiftSensitivity
    )

    // Pre-allocated 15-frame ring buffer for mid-song spectral shift detection (0 GC allocations)
    private val historyCapacity = 15
    private val fftRing = Array(historyCapacity) { FloatArray(7) }
    private var ringCount = 0
    private var ringHead = 0
    private var lastShiftTimeMs = 0L
    @Volatile
    private var lastMasterTeleportMs = Long.MIN_VALUE

    private val recentAvg = FloatArray(7)
    private val pastAvg = FloatArray(7)
    private val spectralDelta = FloatArray(7)
    private var masterTeleportStep = 0

    // Pre-allocated 12-slot onset timestamp ring buffer for zero-allocation live BPM & beat-drop tracking
    private val onsetCapacity = 12
    private val onsetTimestampsMs = LongArray(onsetCapacity)
    private var onsetCount = 0
    private var onsetHead = 0
    private var lastOnsetTimeMs = 0L
    private var prevLowEndEnergy = 0.5f

    // Dedicated lock serializing all live FFT/onset ring buffer access across threads
    private val ringLock = Any()

    // Stateful 8-section musical transition detector with hysteresis & anti-thrashing cooldowns
    val sectionDirector = PresetLibraryAiIntelligence.MidSongSectionDirector()

    @Volatile
    var latestEstimatedBpm: Float = 100f
        private set
    @Volatile
    var latestRmsEnergy: Float = 0.5f
        private set
    @Volatile
    var latestOnsetFlux: Float = 0.0f
        private set
    @Volatile
    var latestRecommendedRampMs: Int = 350
        private set

    fun resetShiftHistory() {
        synchronized(ringLock) {
            ringCount = 0
            ringHead = 0
            lastShiftTimeMs = 0L
            lastMasterTeleportMs = Long.MIN_VALUE
            masterTeleportStep = 0
            onsetCount = 0
            onsetHead = 0
            lastOnsetTimeMs = 0L
            prevLowEndEnergy = 0.5f
        }
        sectionDirector.resetForNewTrack()
        allGenreManifold.resetGenreHysteresis()
    }

    /**
     * Stage 4 Smooth Crossfade Factor derived from [MidShiftSensitivity] or live beat-synced ramp time:
     * FAST (~150-250 ms feel -> 0.45f), NORMAL (~300-500 ms feel -> 0.30f), SLOW (~600-1200 ms feel -> 0.18f),
     * AUTO_BEAT (dynamically mapped from [latestRecommendedRampMs]).
     */
    fun interpolationAlphaFor(sensitivity: MidShiftSensitivity): Float = when (sensitivity) {
        MidShiftSensitivity.FAST -> 0.45f
        MidShiftSensitivity.NORMAL -> 0.30f
        MidShiftSensitivity.SLOW -> 0.18f
        MidShiftSensitivity.AUTO_BEAT -> interpolationAlphaForRampMs(latestRecommendedRampMs)
    }

    fun interpolationAlphaForRampMs(rampMs: Int): Float = when {
        rampMs <= 250 -> 0.45f
        rampMs <= 500 -> 0.32f
        else -> 0.18f
    }

    /**
     * Computes beat & tempo-synced transition ramp duration (in ms):
     * - Fast / High-Energy Beats (> 120 BPM or strong beat drops): 150–250 ms
     * - Mid-Tempo (85–120 BPM): 300–500 ms
     * - Slow / Vocal / Quiet Passages (< 85 BPM or low RMS): 600–1200 ms
     * When [userLockedSensitivity] is true and [sensitivity] is manually set to Slow/Normal/Fast,
     * honors the locked sensitivity tier.
     */
    fun computeBeatSyncedRampMs(
        bpm: Float,
        rmsEnergy: Float,
        onsetFlux: Float = 0f,
        sensitivity: MidShiftSensitivity = MidShiftSensitivity.AUTO_BEAT,
        userLockedSensitivity: Boolean = false
    ): Int {
        if (userLockedSensitivity && sensitivity != MidShiftSensitivity.AUTO_BEAT) {
            return when (sensitivity) {
                MidShiftSensitivity.FAST -> 180
                MidShiftSensitivity.NORMAL -> 380
                MidShiftSensitivity.SLOW -> 850
                MidShiftSensitivity.AUTO_BEAT -> 350
            }
        }
        val safeBpm = if (bpm.isFinite()) bpm.coerceIn(50f, 200f) else 100f
        val safeRms = if (rmsEnergy.isFinite()) rmsEnergy.coerceIn(0f, 2.5f) else 0.5f
        val safeFlux = if (onsetFlux.isFinite()) onsetFlux.coerceIn(0f, 3.0f) else 0f
        return when {
            (safeBpm > 120f && safeRms >= 0.28f) || safeFlux >= 0.45f -> {
                val fastFactor = max(
                    ((safeBpm - 120f).coerceIn(0f, 60f) / 60f),
                    ((safeFlux - 0.45f).coerceIn(0f, 0.75f) / 0.75f)
                )
                (240f - fastFactor * 80f).roundToInt().coerceIn(150, 250)
            }
            safeBpm < 85f || safeRms < 0.28f -> {
                val slowFactor = max(
                    ((85f - safeBpm).coerceIn(0f, 35f) / 35f),
                    ((0.28f - safeRms).coerceIn(0f, 0.28f) / 0.28f)
                )
                (650f + slowFactor * 500f).roundToInt().coerceIn(600, 1200)
            }
            else -> {
                val midFactor = ((120f - safeBpm).coerceIn(0f, 35f) / 35f)
                (310f + midFactor * 170f).roundToInt().coerceIn(300, 500)
            }
        }
    }

    /**
     * Tracks live song pacing (BPM / onset flux) and RMS energy from the 7-band Visualizer FFT stream
     * with a safe heuristic fallback when Visualizer frames are static or unavailable.
     */
    fun analyzeBeatAndPacing(
        fft7: FloatArray,
        nowMs: Long,
        trackTitle: String = "",
        sensitivity: MidShiftSensitivity = MidShiftSensitivity.AUTO_BEAT,
        userLockedSensitivity: Boolean = false
    ): BeatPacingSnapshot = synchronized(ringLock) {
        val safe = sanitizeFftInto(fft7, pacingFftScratch)
        var sqSum = 0f
        for (i in 0 until 7) {
            sqSum += safe[i] * safe[i]
        }
        val rms = kotlin.math.sqrt(sqSum / 7f).coerceIn(0f, 2.5f)
        val lowEnd = (safe[0] * 0.55f + safe[1] * 0.45f)
        val transientEdge = (safe[4] * 0.4f + safe[5] * 0.6f)
        val combinedPulse = lowEnd * 0.65f + transientEdge * 0.35f
        val flux = (combinedPulse - prevLowEndEnergy).coerceAtLeast(0f)
        prevLowEndEnergy = prevLowEndEnergy * 0.55f + combinedPulse * 0.45f

        val sinceLastOnset = nowMs - lastOnsetTimeMs
        if (flux >= 0.16f && sinceLastOnset in 260L..1400L) {
            onsetTimestampsMs[onsetHead] = nowMs
            onsetHead = (onsetHead + 1) % onsetCapacity
            if (onsetCount < onsetCapacity) onsetCount++
            lastOnsetTimeMs = nowMs
        } else if (lastOnsetTimeMs == 0L || sinceLastOnset > 2200L) {
            lastOnsetTimeMs = nowMs
        }

        val heuristicBpm = estimateHeuristicBpm(trackTitle, safe, rms)
        val measuredBpm = if (onsetCount >= 3) {
            var intervalSum = 0L
            var validIntervals = 0
            for (k in 0 until (onsetCount - 1)) {
                val currIdx = (onsetHead - 1 - k + onsetCapacity) % onsetCapacity
                val prevIdx = (onsetHead - 2 - k + onsetCapacity) % onsetCapacity
                val dt = onsetTimestampsMs[currIdx] - onsetTimestampsMs[prevIdx]
                if (dt in 280L..1200L) {
                    intervalSum += dt
                    validIntervals++
                }
            }
            if (validIntervals >= 2) {
                val avgInterval = intervalSum.toFloat() / validIntervals.toFloat()
                (60000f / avgInterval).coerceIn(60f, 185f)
            } else {
                heuristicBpm
            }
        } else {
            heuristicBpm
        }

        val rampMs = computeBeatSyncedRampMs(
            bpm = measuredBpm,
            rmsEnergy = rms,
            onsetFlux = flux,
            sensitivity = sensitivity,
            userLockedSensitivity = userLockedSensitivity
        )
        val effectiveSens = if (userLockedSensitivity && sensitivity != MidShiftSensitivity.AUTO_BEAT) {
            sensitivity
        } else {
            when {
                rampMs <= 250 -> MidShiftSensitivity.FAST
                rampMs <= 500 -> MidShiftSensitivity.NORMAL
                else -> MidShiftSensitivity.SLOW
            }
        }

        latestEstimatedBpm = measuredBpm
        latestRmsEnergy = rms
        latestOnsetFlux = flux
        latestRecommendedRampMs = rampMs

        BeatPacingSnapshot(
            estimatedBpm = measuredBpm,
            rmsEnergy = rms,
            onsetFlux = flux,
            recommendedRampMs = rampMs,
            effectiveSensitivity = effectiveSens
        )
    }

    private val pacingFftScratch = FloatArray(7)
    private val matchBandsScratch = FloatArray(10)

    private fun estimateHeuristicBpm(trackTitle: String, safeFft: FloatArray, rms: Float): Float {
        val lower = trackTitle.lowercase()
        val bassE = (safeFft[0] + safeFft[1]) * 0.5f
        val presE = (safeFft[4] + safeFft[5]) * 0.5f
        return when {
            BPM_FAST_DNB_REGEX.containsMatchIn(lower) -> 142f
            BPM_EDM_CLUB_REGEX.containsMatchIn(lower) -> 128f
            BPM_SLOW_VOCAL_REGEX.containsMatchIn(lower) -> 74f
            rms < 0.25f -> 72f
            bassE > 1.30f && presE > 1.05f -> 128f
            bassE > 1.15f -> 122f
            rms < 0.45f -> 82f
            else -> 104f
        }
    }

    /**
     * Perceptual mid/presence-weighted loudness calculator (`250 Hz – 4 kHz` emphasized across 10 bands + preamp).
     * Bands 3..7 (`250 Hz`, `500 Hz`, `1 kHz`, `2 kHz`, `4 kHz`) carry 84% of the perceptual loudness weight.
     */
    fun computePerceptualLoudnessDb(bands: List<Float>, preampDb: Float = 0f): Float {
        var weightedGain = 0f
        val count = minOf(bands.size, 10)
        for (i in 0 until count) {
            val b = if (bands[i].isFinite()) bands[i] else 0f
            weightedGain += b * LOUDNESS_WEIGHTS[i]
        }
        val safePreamp = if (preampDb.isFinite()) preampDb else 0f
        return safePreamp + weightedGain
    }

    private fun computePerceptualLoudnessArrayDb(bands: FloatArray, preampDb: Float): Float {
        var weightedGain = 0f
        for (i in 0 until 10) {
            val b = if (bands[i].isFinite()) bands[i] else 0f
            weightedGain += b * LOUDNESS_WEIGHTS[i]
        }
        val safePreamp = if (preampDb.isFinite()) preampDb else 0f
        return safePreamp + weightedGain
    }

    /**
     * Perceptual Loudness-Matched Fast Shift & Anti-Ducking Preamp Clamp:
     * - Clamps downward preamp movement to at most `-0.4 dB` during fast shifts (`rampMs < 300`).
     * - Offsets target bands and/or preamp so the mid/presence-weighted (`250 Hz – 4 kHz`) perceived
     *   loudness stays within `±0.3 dB` of the current curve, eliminating mid-song volume dips.
     */
    fun matchPerceptualLoudnessAndClampPreamp(
        currentBands: List<Float>,
        targetBands: List<Float>,
        currentPreampDb: Float,
        targetPreampDb: Float,
        rampMs: Int,
        dolbySynergyActive: Boolean = false
    ): Pair<List<Float>, Float> {
        val maxBandMagnitude = if (dolbySynergyActive) 3.5f else 10.0f
        val safeCurrentPreamp = if (currentPreampDb.isFinite()) currentPreampDb.coerceIn(-2.0f, 0.0f) else -1.0f
        val rawTargetPreamp = if (targetPreampDb.isFinite()) targetPreampDb.coerceIn(-2.0f, 0.0f) else -1.0f

        // During fast shifts (< 300 ms), clamp maximum downward preamp movement to -0.4 dB
        val minAllowedPreamp = if (rampMs < 300) {
            (safeCurrentPreamp - 0.4f).coerceAtLeast(-2.0f)
        } else {
            -2.0f
        }
        var matchedPreamp = ((rawTargetPreamp.coerceIn(minAllowedPreamp, 0.0f) * 10f).roundToInt() / 10f)
            .coerceIn(minAllowedPreamp, 0.0f)

        for (idx in 0 until 10) {
            val v = if (idx < targetBands.size) targetBands[idx] else 0f
            val safe = if (v.isFinite()) v else 0f
            matchBandsScratch[idx] = ((safe.coerceIn(-maxBandMagnitude, maxBandMagnitude) * 10f).roundToInt() / 10f)
        }

        if (currentBands.size < 10) {
            return matchBandsScratch.toList() to matchedPreamp
        }

        val currentLoudness = computePerceptualLoudnessDb(currentBands, safeCurrentPreamp)
        var targetLoudness = computePerceptualLoudnessArrayDb(matchBandsScratch, matchedPreamp)
        var loudnessDelta = targetLoudness - currentLoudness

        if (abs(loudnessDelta) > 0.15f) {
            // 1. First use available upward/downward preamp headroom within [minAllowedPreamp..0.0f]
            val idealPreamp = (matchedPreamp - loudnessDelta).coerceIn(minAllowedPreamp, 0.0f)
            matchedPreamp = ((idealPreamp * 10f).roundToInt() / 10f).coerceIn(minAllowedPreamp, 0.0f)
            targetLoudness = computePerceptualLoudnessArrayDb(matchBandsScratch, matchedPreamp)
            loudnessDelta = targetLoudness - currentLoudness
        }

        if (abs(loudnessDelta) > 0.15f) {
            // 2. Offset all 10 bands to close remaining perceptual loudness gap
            val bandOffset = -loudnessDelta
            for (i in 0 until 10) {
                matchBandsScratch[i] = (((matchBandsScratch[i] + bandOffset) * 10f).roundToInt() / 10f)
                    .coerceIn(-maxBandMagnitude, maxBandMagnitude)
            }
            targetLoudness = computePerceptualLoudnessArrayDb(matchBandsScratch, matchedPreamp)
            loudnessDelta = targetLoudness - currentLoudness
        }

        if (abs(loudnessDelta) > 0.22f) {
            // 3. Fine-tune mid/presence bands (250 Hz - 4 kHz, indices 3..7, 84% weight) so delta is strictly within ±0.3 dB
            val midTrim = (-loudnessDelta / 0.84f)
            for (i in 3..7) {
                matchBandsScratch[i] = (((matchBandsScratch[i] + midTrim) * 10f).roundToInt() / 10f)
                    .coerceIn(-maxBandMagnitude, maxBandMagnitude)
            }
        }

        return matchBandsScratch.toList() to matchedPreamp
    }

    /**
     * Feeds a live 7-band FFT frame and triggers the 4-Stage Coordinated Acoustic Pipeline
     * ONLY when a genuine mid-song acoustic shift exceeds [sensitivity] threshold & cooldown and [aiAccessEnabled] is ON.
     */
    fun onAudioSpectrumFrame(
        fft7: FloatArray,
        nowMs: Long,
        sensitivity: MidShiftSensitivity,
        currentProfile: DeviceProfile,
        effectiveTarget: AudioTarget,
        track: MediaTrackInfo,
        userOverrodeMaster: Boolean,
        userOverrodeBeta: Boolean,
        userOverrodeSpatial: Boolean = false,
        userOverrodeStereo: Boolean = false,
        userOverrodePresets: Boolean = false,
        userOverrodeIndustryRack: Boolean = false,
        userOverrodeMsImager: Boolean = false,
        userOverrodeSubExciter: Boolean = false,
        userOverrodeMultibandGlue: Boolean = false,
        userOverrodeTruePeakLimiter: Boolean = false,
        userOverrodeLrBalance: Boolean = false,
        userOverrodeFlowMap: Boolean = false,
        lockedFlowNodes: Set<String> = emptySet(),
        aiAllowsPresets: Boolean = true,
        aiAllowsMaster: Boolean = true,
        aiAllowsIndustryRack: Boolean = true,
        aiAllowsMsImager: Boolean = true,
        aiAllowsSubExciter: Boolean = true,
        aiAllowsMultibandGlue: Boolean = true,
        aiAllowsTruePeakLimiter: Boolean = true,
        aiAllowsLrBalance: Boolean = true,
        aiAllowsBeta: Boolean = true,
        aiAllowsSpatial: Boolean = true,
        aiAllowsFlowMap: Boolean = true,
        aiAllowsPeq: Boolean = true,
        aiAllowsSoundSeparation: Boolean = true,
        aiAllowsSoundSeparationStrength: Boolean = true,
        userOverrodeSoundSeparationStrength: Boolean = false,
        lockedPeqBands: Set<Int> = emptySet(),
        userPresets: List<StudioPreset> = emptyList(),
        hiddenBuiltInPresetIds: Set<String> = emptySet(),
        aiAccessEnabled: Boolean = true,
        userPinnedBassBoost: Boolean = false,
        userPinnedVocalClarity: Boolean = false,
        userPinnedTrebleAir: Boolean = false,
        userPinnedSpeakerProtection: Boolean = false,
        userOverrodeMidShift: Boolean = false,
        dolbySynergyActive: Boolean = false,
        outputKind: ConnectedOutputKind? = null,
        deviceCategory100M: DeviceCategory100M? = null,
        learnedTasteResidual: com.example.data.StudioStorageRepository.DeviceTasteResidual? = null
    ): AdaptationResult? {
        if (!aiAccessEnabled) return null

        val pacing = analyzeBeatAndPacing(
            fft7 = fft7,
            nowMs = nowMs,
            trackTitle = track.displayTitle,
            sensitivity = sensitivity,
            userLockedSensitivity = userOverrodeMidShift
        )
        val effectiveSens = if (userOverrodeMidShift && sensitivity != MidShiftSensitivity.AUTO_BEAT) {
            sensitivity
        } else {
            pacing.effectiveSensitivity
        }

        val recentAvgCopy: FloatArray
        val spectralDeltaCopy: FloatArray
        val delta: Float
        var sectionDecision: PresetLibraryAiIntelligence.SectionTransitionDecision? = null
        synchronized(ringLock) {
            val slot = fftRing[ringHead]
            for (i in 0 until 7) {
                val raw = if (i < fft7.size) fft7[i] else 0.5f
                slot[i] = if (raw.isFinite()) raw.coerceIn(0f, 3.0f) else 0.5f
            }
            ringHead = (ringHead + 1) % historyCapacity
            if (ringCount < historyCapacity) ringCount++

            val activeCooldownMs = if (sensitivity == MidShiftSensitivity.AUTO_BEAT && !userOverrodeMidShift) {
                max(pacing.recommendedRampMs.toLong() * 3L, 850L)
            } else {
                effectiveSens.cooldownMs
            }
            if (ringCount < 8 || (nowMs - lastShiftTimeMs) < activeCooldownMs) {
                return null
            }

            recentAvg.fill(0f)
            pastAvg.fill(0f)
            for (k in 0 until 4) {
                val recentIdx = (ringHead - 1 - k + historyCapacity) % historyCapacity
                val pastIdx = (ringHead - ringCount + k + historyCapacity) % historyCapacity
                for (b in 0 until 7) {
                    recentAvg[b] += fftRing[recentIdx][b]
                    pastAvg[b] += fftRing[pastIdx][b]
                }
            }

            var absSum = 0f
            var relSum = 0f
            for (b in 0 until 7) {
                recentAvg[b] *= 0.25f
                pastAvg[b] *= 0.25f
                val d = recentAvg[b] - pastAvg[b]
                spectralDelta[b] = d
                val absD = abs(d)
                absSum += absD
                relSum += absD / max(pastAvg[b], 0.05f)
            }

            delta = max(absSum / 7f, (relSum / 7f) * 0.35f)
            val cleanTitleForSection = stripYoutubeBoilerplate(track.genreFirstMetaText.ifBlank { track.displayTitle })
            sectionDecision = sectionDirector.evaluateLiveSection(
                fft7 = recentAvg,
                spectralDelta = spectralDelta,
                spectralMagnitudeDelta = delta,
                nowMs = nowMs,
                sensitivity = effectiveSens,
                estimatedBpm = pacing.estimatedBpm,
                onsetFlux = pacing.onsetFlux,
                cleanTitle = cleanTitleForSection,
                packageName = track.packageName
            )
            val confirmedSectionShift = sectionDecision.shouldSwitchPreset && delta >= (effectiveSens.deltaThreshold * 0.62f)
            if (!delta.isFinite() || (delta <= effectiveSens.deltaThreshold && !confirmedSectionShift)) {
                return null
            }

            lastShiftTimeMs = nowMs
            recentAvgCopy = recentAvg.copyOf()
            spectralDeltaCopy = spectralDelta.copyOf()
        }
        val effectiveRampMs = sectionDecision?.takeIf { it.shouldSwitchPreset }?.recommendedRampMs
            ?: pacing.recommendedRampMs
        val transitionReason = sectionDecision?.takeIf { it.shouldSwitchPreset }?.transitionReason ?: ""
        return runTripleAiArbitration(
            fft7 = recentAvgCopy,
            spectralDelta = spectralDeltaCopy,
            currentProfile = currentProfile,
            effectiveTarget = effectiveTarget,
            track = track,
            isMidShift = true,
            shiftDelta = delta,
            sensitivity = effectiveSens,
            userOverrodeMaster = userOverrodeMaster,
            userOverrodeBeta = userOverrodeBeta,
            userOverrodeSpatial = userOverrodeSpatial,
            userOverrodeStereo = userOverrodeStereo,
            userOverrodePresets = userOverrodePresets,
            userOverrodeIndustryRack = userOverrodeIndustryRack,
            userOverrodeMsImager = userOverrodeMsImager,
            userOverrodeSubExciter = userOverrodeSubExciter,
            userOverrodeMultibandGlue = userOverrodeMultibandGlue,
            userOverrodeTruePeakLimiter = userOverrodeTruePeakLimiter,
            userOverrodeLrBalance = userOverrodeLrBalance,
            userOverrodeFlowMap = userOverrodeFlowMap,
            lockedFlowNodes = lockedFlowNodes,
            aiAllowsPresets = aiAllowsPresets,
            aiAllowsMaster = aiAllowsMaster,
            aiAllowsIndustryRack = aiAllowsIndustryRack,
            aiAllowsMsImager = aiAllowsMsImager,
            aiAllowsSubExciter = aiAllowsSubExciter,
            aiAllowsMultibandGlue = aiAllowsMultibandGlue,
            aiAllowsTruePeakLimiter = aiAllowsTruePeakLimiter,
            aiAllowsLrBalance = aiAllowsLrBalance,
            aiAllowsBeta = aiAllowsBeta,
            aiAllowsSpatial = aiAllowsSpatial,
            aiAllowsFlowMap = aiAllowsFlowMap,
            aiAllowsPeq = aiAllowsPeq,
            aiAllowsSoundSeparation = aiAllowsSoundSeparation,
            aiAllowsSoundSeparationStrength = aiAllowsSoundSeparationStrength,
            userOverrodeSoundSeparationStrength = userOverrodeSoundSeparationStrength,
            lockedPeqBands = lockedPeqBands,
            userPresets = userPresets,
            hiddenBuiltInPresetIds = hiddenBuiltInPresetIds,
            userPinnedBassBoost = userPinnedBassBoost,
            userPinnedVocalClarity = userPinnedVocalClarity,
            userPinnedTrebleAir = userPinnedTrebleAir,
            userPinnedSpeakerProtection = userPinnedSpeakerProtection,
            recommendedRampMs = effectiveRampMs,
            estimatedBpm = pacing.estimatedBpm,
            liveRmsEnergy = pacing.rmsEnergy,
            dolbySynergyActive = dolbySynergyActive,
            outputKind = outputKind,
            deviceCategory100M = deviceCategory100M,
            learnedTasteResidual = learnedTasteResidual,
            sectionTransitionReason = transitionReason,
            nowMs = nowMs,
            aiAccessEnabled = aiAccessEnabled
        )
    }

    /**
     * Runs the 4-Stage Coordinated Acoustic Pipeline immediately for SONG_CHANGE,
     * Smart Auto-Routing, or manual [GENERATE EQ].
     */
    fun synthesizeForTrack(
        track: MediaTrackInfo,
        effectiveTarget: AudioTarget,
        currentProfile: DeviceProfile,
        fft7: FloatArray = defaultEnvelopeForTrack(track),
        sensitivity: MidShiftSensitivity = MidShiftSensitivity.NORMAL,
        userOverrodeMaster: Boolean,
        userOverrodeBeta: Boolean,
        userOverrodeSpatial: Boolean = false,
        userOverrodeStereo: Boolean = false,
        userOverrodePresets: Boolean = false,
        userOverrodeIndustryRack: Boolean = false,
        userOverrodeMsImager: Boolean = false,
        userOverrodeSubExciter: Boolean = false,
        userOverrodeMultibandGlue: Boolean = false,
        userOverrodeTruePeakLimiter: Boolean = false,
        userOverrodeLrBalance: Boolean = false,
        userOverrodeFlowMap: Boolean = false,
        lockedFlowNodes: Set<String> = emptySet(),
        aiAllowsPresets: Boolean = true,
        aiAllowsMaster: Boolean = true,
        aiAllowsIndustryRack: Boolean = true,
        aiAllowsMsImager: Boolean = true,
        aiAllowsSubExciter: Boolean = true,
        aiAllowsMultibandGlue: Boolean = true,
        aiAllowsTruePeakLimiter: Boolean = true,
        aiAllowsLrBalance: Boolean = true,
        aiAllowsBeta: Boolean = true,
        aiAllowsSpatial: Boolean = true,
        aiAllowsFlowMap: Boolean = true,
        aiAllowsPeq: Boolean = true,
        aiAllowsSoundSeparation: Boolean = true,
        aiAllowsSoundSeparationStrength: Boolean = true,
        userOverrodeSoundSeparationStrength: Boolean = false,
        lockedPeqBands: Set<Int> = emptySet(),
        userPresets: List<StudioPreset> = emptyList(),
        hiddenBuiltInPresetIds: Set<String> = emptySet(),
        userPinnedBassBoost: Boolean = false,
        userPinnedVocalClarity: Boolean = false,
        userPinnedTrebleAir: Boolean = false,
        userPinnedSpeakerProtection: Boolean = false,
        dolbySynergyActive: Boolean = false,
        outputKind: ConnectedOutputKind? = null,
        deviceCategory100M: DeviceCategory100M? = null,
        learnedTasteResidual: com.example.data.StudioStorageRepository.DeviceTasteResidual? = null,
        aiAccessEnabled: Boolean = true
    ): AdaptationResult {
        val safe = sanitizeFft(fft7)
        val pacing = analyzeBeatAndPacing(
            fft7 = safe,
            nowMs = System.currentTimeMillis(),
            trackTitle = track.displayTitle,
            sensitivity = sensitivity,
            userLockedSensitivity = false
        )
        return runTripleAiArbitration(
            fft7 = safe,
            spectralDelta = null,
            currentProfile = currentProfile,
            effectiveTarget = effectiveTarget,
            track = track,
            isMidShift = false,
            shiftDelta = 0f,
            sensitivity = sensitivity,
            userOverrodeMaster = userOverrodeMaster,
            userOverrodeBeta = userOverrodeBeta,
            userOverrodeSpatial = userOverrodeSpatial,
            userOverrodeStereo = userOverrodeStereo,
            userOverrodePresets = userOverrodePresets,
            userOverrodeIndustryRack = userOverrodeIndustryRack,
            userOverrodeMsImager = userOverrodeMsImager,
            userOverrodeSubExciter = userOverrodeSubExciter,
            userOverrodeMultibandGlue = userOverrodeMultibandGlue,
            userOverrodeTruePeakLimiter = userOverrodeTruePeakLimiter,
            userOverrodeLrBalance = userOverrodeLrBalance,
            userOverrodeFlowMap = userOverrodeFlowMap,
            lockedFlowNodes = lockedFlowNodes,
            aiAllowsPresets = aiAllowsPresets,
            aiAllowsMaster = aiAllowsMaster,
            aiAllowsIndustryRack = aiAllowsIndustryRack,
            aiAllowsMsImager = aiAllowsMsImager,
            aiAllowsSubExciter = aiAllowsSubExciter,
            aiAllowsMultibandGlue = aiAllowsMultibandGlue,
            aiAllowsTruePeakLimiter = aiAllowsTruePeakLimiter,
            aiAllowsLrBalance = aiAllowsLrBalance,
            aiAllowsBeta = aiAllowsBeta,
            aiAllowsSpatial = aiAllowsSpatial,
            aiAllowsFlowMap = aiAllowsFlowMap,
            aiAllowsPeq = aiAllowsPeq,
            aiAllowsSoundSeparation = aiAllowsSoundSeparation,
            aiAllowsSoundSeparationStrength = aiAllowsSoundSeparationStrength,
            userOverrodeSoundSeparationStrength = userOverrodeSoundSeparationStrength,
            lockedPeqBands = lockedPeqBands,
            userPresets = userPresets,
            hiddenBuiltInPresetIds = hiddenBuiltInPresetIds,
            userPinnedBassBoost = userPinnedBassBoost,
            userPinnedVocalClarity = userPinnedVocalClarity,
            userPinnedTrebleAir = userPinnedTrebleAir,
            userPinnedSpeakerProtection = userPinnedSpeakerProtection,
            recommendedRampMs = pacing.recommendedRampMs,
            estimatedBpm = pacing.estimatedBpm,
            liveRmsEnergy = pacing.rmsEnergy,
            dolbySynergyActive = dolbySynergyActive,
            outputKind = outputKind,
            deviceCategory100M = deviceCategory100M,
            learnedTasteResidual = learnedTasteResidual,
            aiAccessEnabled = aiAccessEnabled
        )
    }

    /**
     * Stage 2: Gain-Staged Harmonic & Dynamics Balancer (Industry Rack AI Training Rules + Anti-Stacking).
     * Actively modulates Sub-Bass Exciter, Multiband Glue, Transient Punch, and True-Peak Limiter
     * per song genre & spectral profile:
     * - Bass/EDM/Hip-Hop: Exciter 48–68%, Glue 35–50%, Punch 52–68%, Limiter -0.5 dBTP
     * - Vocals/Acoustic/Podcast: Exciter 15–30%, Glue 25–40%, Punch 25–38%, Limiter -0.3 dBTP
     * - Rock/Pop/Cinematic: Exciter 35–55%, Glue 42–58%, Punch 45–60%, Limiter -0.5 dBTP
     */
    private fun resolveOutputKind(
        effectiveTarget: AudioTarget,
        explicitKind: ConnectedOutputKind? = null
    ): ConnectedOutputKind {
        if (explicitKind != null && explicitKind.target == effectiveTarget) {
            return explicitKind
        }
        val runtimeDevice = StudioAudioRuntime.liveOutputDevice.value
        if (runtimeDevice.target == effectiveTarget) {
            return runtimeDevice.kind
        }
        return when (effectiveTarget) {
            AudioTarget.PHONE_SPEAKER -> ConnectedOutputKind.PHONE_SPEAKER
            AudioTarget.BLUETOOTH -> ConnectedOutputKind.BLUETOOTH_HEADPHONES
            AudioTarget.WIRED_USB -> ConnectedOutputKind.WIRED_HEADPHONES
            AudioTarget.AUTO -> runtimeDevice.kind
        }
    }

    fun balanceHarmonicAndDynamics(
        rawExciter: Float,
        rawGlue: Float,
        rawPunch: Float,
        masterDsp: MasterDspMode,
        trackFlavor: String,
        effectiveTarget: AudioTarget,
        vocalEnergy: Float,
        bassEnergy: Float,
        crestRatio: Float,
        trackTitle: String = "",
        outputKind: ConnectedOutputKind? = null
    ): BalancedDynamicsDecision {
        val resolvedKind = resolveOutputKind(effectiveTarget, outputKind)
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER || resolvedKind == ConnectedOutputKind.PHONE_SPEAKER
        val isBtSpeaker = resolvedKind == ConnectedOutputKind.BLUETOOTH_SPEAKER
        val lowerTitle = trackTitle.lowercase()
        val isDefaultStreamTitle = lowerTitle == "live acoustic stream"
        val bassNorm = ((bassEnergy - 0.5f) / 1.4f).coerceIn(0f, 1f)
        val crestNorm = ((crestRatio - 0.9f) / 1.0f).coerceIn(0f, 1f)
        val vocalNorm = ((vocalEnergy - 0.6f) / 1.0f).coerceIn(0f, 1f)

        val isVocalAcousticPodcast = trackFlavor == "Crystal Acoustic" ||
            trackFlavor == "FPS Esports" ||
            masterDsp == MasterDspMode.VOCAL_CLARITY ||
            (!isDefaultStreamTitle && RX_VOCAL_ACOUSTIC_PODCAST.containsMatchIn(lowerTitle))

        val isBassEdmHipHop = !isVocalAcousticPodcast && (
            trackFlavor == "Sub-Bass Punch" ||
                masterDsp == MasterDspMode.CLUB_PUNCH ||
                (trackFlavor == "Synth Horizon" && bassEnergy >= 1.15f) ||
                RX_BASS_EDM_HIPHOP.containsMatchIn(lowerTitle)
            )

        val isTransparentReferenceBypass = masterDsp == MasterDspMode.REFERENCE_LINEAR &&
            effectiveTarget == AudioTarget.WIRED_USB &&
            crestRatio > 1.55f

        val subExciterEnabled = !isTransparentReferenceBypass
        val multibandGlueEnabled = !isTransparentReferenceBypass
        val truePeakLimiterEnabled = !isTransparentReferenceBypass

        var exciter: Float
        var glue: Float
        var punch: Float
        var limiterCeiling: Float

        val eMin: Float
        val gMin: Float
        val pMin: Float
        when {
            isBassEdmHipHop -> {
                // Bass/EDM/Hip-Hop: Exciter 48–68%, Glue 35–50%, Punch 52–68%, Limiter -0.5 dBTP
                eMin = 0.48f; gMin = 0.35f; pMin = 0.52f
                val excBase = 0.48f + (0.20f * (0.45f * rawExciter.coerceIn(0f, 1f) + 0.55f * bassNorm))
                exciter = (if (isPhoneSpeaker) excBase.coerceAtMost(0.60f) else excBase).coerceIn(0.48f, 0.68f)
                punch = (0.52f + (0.16f * (0.45f * rawPunch.coerceIn(0f, 1f) + 0.55f * crestNorm))).coerceIn(0.52f, 0.68f)
                val driveLoad = ((exciter - 0.48f) + (punch - 0.52f)) / 0.36f
                glue = (0.50f - 0.15f * driveLoad.coerceIn(0f, 1f)).coerceIn(0.35f, 0.50f)
                limiterCeiling = -0.5f
            }
            isVocalAcousticPodcast -> {
                // Vocals/Acoustic/Podcast: Exciter 15–30%, Glue 25–40%, Punch 25–38%, Limiter -0.3 dBTP
                eMin = 0.15f; gMin = 0.25f; pMin = 0.25f
                exciter = (0.15f + (0.15f * (0.5f * rawExciter.coerceIn(0f, 1f) + 0.5f * bassNorm))).coerceIn(0.15f, 0.30f)
                glue = (0.25f + (0.15f * (0.5f * rawGlue.coerceIn(0f, 1f) + 0.5f * (1f - vocalNorm * 0.4f)))).coerceIn(0.25f, 0.40f)
                punch = (0.25f + (0.13f * (0.5f * rawPunch.coerceIn(0f, 1f) + 0.5f * crestNorm))).coerceIn(0.25f, 0.38f)
                limiterCeiling = -0.3f
            }
            else -> {
                // Rock/Pop/Cinematic: Exciter 35–55%, Glue 42–58%, Punch 45–60%, Limiter -0.5 dBTP
                eMin = 0.35f; gMin = 0.42f; pMin = 0.45f
                val excBase = 0.35f + (0.20f * (0.5f * rawExciter.coerceIn(0f, 1f) + 0.5f * bassNorm))
                exciter = (if (isPhoneSpeaker) excBase.coerceAtMost(0.50f) else excBase).coerceIn(0.35f, 0.55f)
                punch = (0.45f + (0.15f * (0.5f * rawPunch.coerceIn(0f, 1f) + 0.5f * crestNorm))).coerceIn(0.45f, 0.60f)
                val rockLoad = ((exciter - 0.35f) + (punch - 0.45f)) / 0.35f
                glue = (0.58f - 0.16f * rockLoad.coerceIn(0f, 1f)).coerceIn(0.42f, 0.58f)
                limiterCeiling = -0.5f
            }
        }

        // Strict anti-stacking total-drive budget (<= 1.48f) while preserving each category's exact minimum floor
        val totalDrive = exciter + glue + punch
        val maxDriveBudget = 1.48f
        if (totalDrive > maxDriveBudget) {
            val floorSum = eMin + gMin + pMin
            val excess = (totalDrive - floorSum).coerceAtLeast(0.001f)
            val allowedExcess = (maxDriveBudget - floorSum).coerceAtLeast(0f)
            val scale = (allowedExcess / excess).coerceIn(0f, 1f)
            exciter = eMin + (exciter - eMin) * scale
            glue = gMin + (glue - gMin) * scale
            punch = pMin + (punch - pMin) * scale
        }

        // Bluetooth Speaker optimization: deeper sub-bass harmonic exciter (50-65%), tight transient punch, and -0.5 dBTP limiter
        if (isBtSpeaker && !isVocalAcousticPodcast) {
            exciter = max(exciter, 0.54f).coerceIn(0.50f, 0.65f)
            punch = max(punch, 0.56f).coerceIn(0.54f, 0.66f)
            limiterCeiling = -0.5f
        }

        val preamp = when {
            isBassEdmHipHop && bassEnergy > 1.35f -> -1.3f
            exciter > 0.58f -> -1.0f
            isVocalAcousticPodcast -> -0.5f
            else -> -0.8f
        }.coerceIn(-2.0f, 0.0f)

        return BalancedDynamicsDecision(
            subExciterEnabled = subExciterEnabled,
            subExciterAmt = ((exciter * 100f).roundToInt() / 100f).coerceIn(0f, 1f),
            multibandGlueEnabled = multibandGlueEnabled,
            multibandGlueAmt = ((glue * 100f).roundToInt() / 100f).coerceIn(0f, 1f),
            transientPunchAmt = ((punch * 100f).roundToInt() / 100f).coerceIn(0f, 1f),
            truePeakLimiterEnabled = truePeakLimiterEnabled,
            limiterCeilingDb = limiterCeiling.coerceIn(-2.0f, -0.1f),
            preampDb = preamp
        )
    }

    /**
     * Active 7 Master DSP Mode Song & Mid-Shift Classifier:
     * Actively switches across ALL 7 [MasterDspMode] entries per song flavor, title/acoustic cues,
     * output route, and mid-song spectral shifts whenever `Master DSP AI ON` is active & unlocked.
     */
    private fun stripYoutubeBoilerplate(rawTitle: String): String =
        rawTitle.lowercase()
            .replace(YOUTUBE_BOILERPLATE_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

    fun classifyMasterDspMode(
        trackTitle: String,
        trackFlavor: String,
        fft7: FloatArray,
        effectiveTarget: AudioTarget,
        isMidShift: Boolean = false,
        spectralDelta: FloatArray? = null
    ): MasterDspMode {
        val safeFft = sanitizeFft(fft7)
        val cleanTitle = stripYoutubeBoilerplate(trackTitle)
        val subE = safeFft[0]
        val bassE = safeFft[1]
        val lmidE = safeFft[2]
        val midE = safeFft[3]
        val hmidE = safeFft[4]
        val presE = safeFft[5]
        val airE = safeFft[6]
        val bassEnergy = (subE + bassE) * 0.5f
        val vocalEnergy = (midE + hmidE + presE) / 3f
        val vocalMidEnergy = (midE + hmidE) * 0.5f
        val airEnergy = (presE + airE) * 0.5f
        val meanEnergy = (subE + bassE + lmidE + midE + hmidE + presE + airE) / 7f
        val totalE = (subE + bassE + lmidE + midE + hmidE + presE + airE).coerceAtLeast(0.35f)
        val subBassRatio = (subE + bassE) / totalE
        val highAirRatio = (presE + airE) / totalE
        val onsetFlux = latestOnsetFlux

        val isPureSpeechOrSoloVocal = bassEnergy < 0.74f &&
            subE < 0.70f &&
            vocalMidEnergy > bassEnergy * 1.35f &&
            onsetFlux < 0.22f

        val isStrongBassOrBeatDrop = bassEnergy >= 1.18f ||
            subE >= 1.22f ||
            subBassRatio >= 0.33f ||
            (bassEnergy >= 1.02f && onsetFlux >= 0.18f)

        // Mid-song dramatic shift overrides (e.g. sudden bass drop, vocal solo breakdown, quiet outro, ambient swell)
        if (isMidShift && spectralDelta != null && spectralDelta.size >= 7) {
            val bassSurge = (spectralDelta[0] + spectralDelta[1]) * 0.5f
            val vocalSurge = (spectralDelta[3] + spectralDelta[4]) * 0.5f
            val airSurge = (spectralDelta[5] + spectralDelta[6]) * 0.5f
            if ((bassSurge > 0.22f && bassEnergy > 1.08f) || isStrongBassOrBeatDrop) return MasterDspMode.CLUB_PUNCH
            if (meanEnergy < 0.52f) return MasterDspMode.LATE_NIGHT_LOUDNESS
            if (vocalSurge > 0.28f && isPureSpeechOrSoloVocal) return MasterDspMode.VOCAL_CLARITY
            if (airSurge > 0.26f && airEnergy > 1.10f) return MasterDspMode.CONCERT_HALL_3D
        }

        return when {
            (RX_MASTER_LATE_NIGHT.containsMatchIn(cleanTitle) &&
                !isStrongBassOrBeatDrop &&
                !RX_MASTER_CLUB_PUNCH.containsMatchIn(cleanTitle)) ||
                meanEnergy < 0.48f -> MasterDspMode.LATE_NIGHT_LOUDNESS

            RX_MASTER_REFERENCE.containsMatchIn(cleanTitle) ->
                MasterDspMode.REFERENCE_LINEAR

            RX_MASTER_CINEMA.containsMatchIn(cleanTitle) ||
                trackFlavor == "Symphonic 3D" -> MasterDspMode.CINEMA_SURROUND

            RX_MASTER_CONCERT.containsMatchIn(cleanTitle) ||
                trackFlavor == "Synth Horizon" -> MasterDspMode.CONCERT_HALL_3D

            (!cleanTitle.equals("live acoustic stream", ignoreCase = true) &&
                RX_MASTER_VOCAL_CLARITY.containsMatchIn(cleanTitle) ||
                trackFlavor == "Crystal Acoustic" ||
                trackFlavor == "FPS Esports" ||
                isPureSpeechOrSoloVocal) && !isStrongBassOrBeatDrop -> MasterDspMode.VOCAL_CLARITY

            trackFlavor == "Sub-Bass Punch" ||
                RX_MASTER_CLUB_PUNCH.containsMatchIn(cleanTitle) ||
                isStrongBassOrBeatDrop -> MasterDspMode.CLUB_PUNCH

            highAirRatio >= 0.32f && lmidE >= 0.92f && bassEnergy >= 0.90f ->
                if (bassEnergy >= 1.10f) MasterDspMode.CINEMA_SURROUND else MasterDspMode.CONCERT_HALL_3D

            effectiveTarget == AudioTarget.WIRED_USB && abs(bassEnergy - vocalEnergy) < 0.14f && abs(vocalEnergy - airEnergy) < 0.14f ->
                MasterDspMode.REFERENCE_LINEAR

            else -> MasterDspMode.STUDIO_GLUE
        }
    }

    /**
     * Stage 3 Dedicated Spatial, 5M Phone Stereo Speaker Manifold & 360° Acoustic Judge AI:
     * - Automatically engages [PhoneSpeakerManifold5M] whenever [effectiveTarget] is [AudioTarget.PHONE_SPEAKER]
     *   (400–900 Hz resonance control, 2.5–6.5 kHz upper-mid de-harshing, strict < 140 Hz mono sub anchor,
     *   and anti-comb-filtering micro-Haas delays).
     * - Actively switches among `Binaural HRTF` ([SpatialRenderMode.BINAURAL]), `Speaker XTC Wide`
     *   ([SpatialRenderMode.CROSSTALK_CANCEL]), AND simultaneous `Hybrid HRTF+XTC`
     *   ([SpatialRenderMode.HYBRID_HRTF_XTC]) while modulating width, depth, reflections, de-harshing,
     *   and `[M/S] Imager` (`0.60x..1.50x`, default `1.0x`).
     */
    fun evaluateSpatialAndStereoJudge(
        fft7: FloatArray,
        trackFlavor: String,
        effectiveTarget: AudioTarget,
        stereoMatch: CentroidBankEngine.StereoPreLayoutMatch,
        trackTitle: String = "",
        outputKind: ConnectedOutputKind? = null
    ): SpatialJudgeDecision {
        val safeFft = sanitizeFft(fft7)
        val subE = safeFft[0]
        val bassE = safeFft[1]
        val lmidE = safeFft[2]
        val midE = safeFft[3]
        val hmidE = safeFft[4]
        val presE = safeFft[5]
        val airE = safeFft[6]

        val vocalDensity = ((midE + hmidE + presE) / 3f).coerceIn(0.1f, 2.5f)
        val bassEnergy = ((subE + bassE) * 0.5f).coerceIn(0.1f, 2.5f)
        val upperMidHarshness = ((hmidE * 0.55f + presE * 0.45f)).coerceIn(0.1f, 2.5f)
        val resolvedKind = resolveOutputKind(effectiveTarget, outputKind)
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER || resolvedKind == ConnectedOutputKind.PHONE_SPEAKER
        val isBtSpeaker = resolvedKind == ConnectedOutputKind.BLUETOOTH_SPEAKER
        val isUsbDac = resolvedKind == ConnectedOutputKind.USB_DAC
        val lowerTitle = trackTitle.lowercase()

        // Subtle L/R micro-balance correction (-6%..+6%) to recenter asymmetric highs vs low-mids
        val asymmetryRaw = ((airE - lmidE) * 0.025f) + ((presE - midE) * 0.020f)
        val lrMicroBalance = (
            ((asymmetryRaw.coerceIn(-0.06f, 0.06f)) * 100f).roundToInt() / 100f
            ).coerceIn(-0.06f, 0.06f)

        // Dedicated Beta DSP selection for natural, non-harsh 360° sound
        val chosenBeta = when {
            upperMidHarshness > 1.20f -> BetaDspMode.ANALOG_TUBE_WARMTH
            (bassEnergy > 1.38f && !isPhoneSpeaker) || isBtSpeaker -> BetaDspMode.DYNAMIC_PHASE_BASS
            trackFlavor == "FPS Esports" -> BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH
            trackFlavor == "Crystal Acoustic" || (vocalDensity > 1.12f && airE < 0.95f) -> BetaDspMode.VOCAL_AIR_EXCITER
            trackFlavor == "Rock Dynamics" -> BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH
            trackFlavor == "Symphonic 3D" || trackFlavor == "Synth Horizon" ->
                if (isPhoneSpeaker) BetaDspMode.BINAURAL_HRTF_3D else BetaDspMode.MICRO_HAAS_360
            else -> stereoMatch.betaDsp
        }

        // AUTOMATIC 5M PHONE STEREO SPEAKER ACOUSTIC MANIFOLD when output route is Phone Speaker
        if (isPhoneSpeaker) {
            val cal = phoneManifold.lookupCalibration(safeFft, trackFlavor)
            val phoneMode = when {
                RX_PHONE_HYBRID.containsMatchIn(lowerTitle) ->
                    SpatialRenderMode.HYBRID_HRTF_XTC
                else -> SpatialRenderMode.CROSSTALK_CANCEL
            }
            val phoneMsWidth = if (trackFlavor == "Crystal Acoustic" || RX_PODCAST_SPEECH.containsMatchIn(lowerTitle)) {
                cal.safeMsImagerWidth.coerceIn(0.88f, 1.04f)
            } else {
                cal.safeMsImagerWidth.coerceIn(0.96f, 1.18f)
            }
            val manifoldSummary = "5M Phone-360 #${cal.manifoldPresetId} • ${phoneMode.label} • Mono <${cal.subMonoCutoffHz}Hz • Haas ${String.format(Locale.US, "%.2f", cal.microHaasDelayMs)}ms"
            val summary = "${cal.profileTitle} • ${phoneMode.label} ${String.format(Locale.US, "%.2fx", cal.safeSpatialWidth)} • Mono <${cal.subMonoCutoffHz}Hz • De-Harsh ${(cal.deHarshAmount * 100).roundToInt()}%"
            return SpatialJudgeDecision(
                stereoLayoutName = cal.profileTitle,
                stereoVocalCenterFocus = cal.vocalCenterFocus,
                subMonoCutoffHz = cal.subMonoCutoffHz.coerceIn(120, 140),
                spatialDeHarshAmount = cal.deHarshAmount,
                spatializerEnabled = true,
                spatialMode = phoneMode,
                spatialWidth = cal.safeSpatialWidth,
                spatialDepth = cal.safeSpatialDepth,
                spatialRoomSize = cal.safeSpatialRoomSize,
                recommendedBetaDsp = chosenBeta,
                recommendedMsWidth = ((phoneMsWidth * 100f).roundToInt() / 100f),
                lrMicroBalance = lrMicroBalance,
                spatialScore = 95.8f,
                summary = summary,
                microHaasDelayMs = cal.microHaasDelayMs,
                phoneManifold5MActive = true,
                phoneManifold5MPresetId = cal.manifoldPresetId,
                phoneManifold5MSummary = manifoldSummary,
                phoneResonanceCutDb = cal.resonanceCut400To900Db,
                phoneUpperMidDeHarshDb = cal.upperMidDeHarshDb
            )
        }

        // Non-Phone Routes (Bluetooth Headphones / Bluetooth Speaker / Wired Headphones / USB DAC):
        val subMonoCutoffHz = when {
            isBtSpeaker || bassEnergy > 1.35f -> 140
            isUsbDac -> 132
            else -> 136
        }

        val isDefaultStreamTitle = lowerTitle == "live acoustic stream"
        val isHybridCue = !isBtSpeaker && !isUsbDac && (
            trackFlavor == "Symphonic 3D" ||
                trackFlavor == "Synth Horizon" ||
                RX_SPATIAL_HYBRID_CUE.containsMatchIn(lowerTitle)
            )
        val isSpeakerXtcCue = isBtSpeaker ||
            (!isDefaultStreamTitle && RX_SPATIAL_XTC_CUE.containsMatchIn(lowerTitle)) ||
            (!resolvedKind.isHeadphonesOrIem && (
                stereoMatch.layoutName.contains("XTC", ignoreCase = true) ||
                    stereoMatch.layoutName.contains("Soundbar", ignoreCase = true)
                ))

        val spatialMode = when {
            isBtSpeaker -> SpatialRenderMode.CROSSTALK_CANCEL
            trackFlavor == "FPS Esports" || trackFlavor == "Crystal Acoustic" || isUsbDac -> SpatialRenderMode.BINAURAL
            isHybridCue -> SpatialRenderMode.HYBRID_HRTF_XTC
            isSpeakerXtcCue -> SpatialRenderMode.CROSSTALK_CANCEL
            else -> SpatialRenderMode.BINAURAL
        }

        val flavorWidthOffset = when (trackFlavor) {
            "Symphonic 3D", "Synth Horizon" -> 0.10f
            "FPS Esports" -> 0.06f
            "Sub-Bass Punch" -> 0.04f
            "Crystal Acoustic", "Modern Vocal" -> -0.05f
            else -> 0.0f
        }
        val baseWidth = stereoMatch.spatialWidth + flavorWidthOffset
        val safeSpatialWidth = when {
            isUsbDac -> baseWidth.coerceIn(1.06f, 1.22f)
            resolvedKind.isHeadphonesOrIem -> max(baseWidth, 1.18f).coerceIn(1.16f, 1.42f)
            else -> baseWidth.coerceIn(1.06f, 1.42f)
        }
        val safeSpatialDepth = (stereoMatch.spatialDepth + if (spatialMode == SpatialRenderMode.HYBRID_HRTF_XTC) 0.06f else 0f)
            .coerceIn(0.30f, 0.68f)

        val harshRoomDamp = if (upperMidHarshness > 1.05f) 0.06f else 0.0f
        val safeRoomSize = if (isUsbDac) {
            // Minimal artificial room reflections for USB DAC / Wired Audiophile
            (stereoMatch.spatialRoomSize - harshRoomDamp).coerceIn(0.08f, 0.16f)
        } else {
            (stereoMatch.spatialRoomSize - harshRoomDamp).coerceIn(0.14f, 0.38f)
        }

        val deHarshAmount = (
            stereoMatch.deHarshAmount * 0.65f + (upperMidHarshness * 0.22f)
            ).coerceIn(0.45f, 0.85f)

        val vocalFocus = if (vocalDensity > 1.05f || trackFlavor == "Modern Vocal" || trackFlavor == "Crystal Acoustic") {
            max(stereoMatch.vocalCenterFocus, 0.76f).coerceIn(0.55f, 0.90f)
        } else {
            stereoMatch.vocalCenterFocus.coerceIn(0.55f, 0.88f)
        }

        // [M/S] Imager active modulation (0.60x .. 1.50x, default 1.0x)
        val rawMsWidth = when {
            RX_MS_PODCAST_DIALOGUE.containsMatchIn(lowerTitle) -> 0.84f
            trackFlavor == "Crystal Acoustic" -> 0.96f
            isUsbDac -> stereoMatch.msImagerWidth.coerceIn(1.00f, 1.18f)
            trackFlavor == "Symphonic 3D" || trackFlavor == "Synth Horizon" -> (stereoMatch.msImagerWidth + 0.12f).coerceIn(1.18f, 1.44f)
            trackFlavor == "Sub-Bass Punch" -> stereoMatch.msImagerWidth.coerceIn(1.10f, 1.32f)
            resolvedKind.isHeadphonesOrIem -> max(stereoMatch.msImagerWidth, 1.12f).coerceIn(1.08f, 1.38f)
            else -> stereoMatch.msImagerWidth.coerceIn(0.95f, 1.34f)
        }.coerceIn(0.60f, 1.50f)

        val spatialScore = (
            88.5f +
                (1f - abs(safeSpatialWidth - 1.24f)).coerceIn(0f, 5f) +
                (deHarshAmount * 6.0f)
            ).coerceIn(82.0f, 99.5f)

        val resolvedLayoutName = when (spatialMode) {
            SpatialRenderMode.HYBRID_HRTF_XTC -> "1M Stereo: Hybrid HRTF+XTC 360"
            SpatialRenderMode.CROSSTALK_CANCEL -> if (stereoMatch.layoutName.contains("XTC", ignoreCase = true)) {
                stereoMatch.layoutName
            } else {
                "1M Stereo: Speaker XTC Natural"
            }
            SpatialRenderMode.BINAURAL -> stereoMatch.layoutName
        }

        val summary = "$resolvedLayoutName • ${spatialMode.label} ${String.format(Locale.US, "%.2fx", safeSpatialWidth)} • Mono <${subMonoCutoffHz}Hz • De-Harsh ${(deHarshAmount * 100).roundToInt()}%"

        return SpatialJudgeDecision(
            stereoLayoutName = resolvedLayoutName,
            stereoVocalCenterFocus = ((vocalFocus * 100f).roundToInt() / 100f),
            subMonoCutoffHz = subMonoCutoffHz,
            spatialDeHarshAmount = ((deHarshAmount * 100f).roundToInt() / 100f),
            spatializerEnabled = true,
            spatialMode = spatialMode,
            spatialWidth = ((safeSpatialWidth * 100f).roundToInt() / 100f),
            spatialDepth = ((safeSpatialDepth * 100f).roundToInt() / 100f),
            spatialRoomSize = ((safeRoomSize * 100f).roundToInt() / 100f),
            recommendedBetaDsp = chosenBeta,
            recommendedMsWidth = ((rawMsWidth * 100f).roundToInt() / 100f),
            lrMicroBalance = lrMicroBalance,
            spatialScore = ((spatialScore * 10f).roundToInt() / 10f),
            summary = summary,
            microHaasDelayMs = 0.65f,
            phoneManifold5MActive = false,
            phoneManifold5MPresetId = null,
            phoneManifold5MSummary = ""
        )
    }

    /**
     * AI #3 `[FLOW]` 360° Dynamic Speaker Map Choreographer:
     * Keeps **ALL 13 speakers connected** in `customRoute` by default and whenever AI runs (never
     * disconnecting nodes silently). Instead, when AI needs to mute or de-emphasize any node
     * (`SL`, `SR`, `BL`, `BR`, `LR`, `RL`, `SUB`), it keeps the speaker connected and smoothly lowers
     * its live sound percentage to **`0%`** (`0.0f` gain). AI also dynamically positions all 13 nodes
     * (including `MASTER` sweet-spot anchor and all 12 surround plates) while strictly honoring
     * manual user locks (`lockedNodes`).
     */
    fun evaluateFlowSpeakerLayout(
        fft7: FloatArray,
        trackFlavor: String,
        effectiveTarget: AudioTarget,
        spatialWidth: Float,
        spatialDepth: Float,
        vocalFocus: Float,
        currentProfile: DeviceProfile,
        isMidShift: Boolean,
        sensitivity: MidShiftSensitivity = MidShiftSensitivity.NORMAL,
        lockedNodes: Set<String> = emptySet(),
        trackTitle: String = ""
    ): FlowSpeakerDecision {
        val safeFft = sanitizeFft(fft7)
        val bassEnergy = ((safeFft[0] + safeFft[1]) * 0.5f).coerceIn(0.1f, 2.5f)
        val vocalEnergy = ((safeFft[3] + safeFft[4] + safeFft[5]) / 3f).coerceIn(0.1f, 2.5f)
        val highEnergy = ((safeFft[5] + safeFft[6]) * 0.5f).coerceIn(0.1f, 2.5f)
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER
        val lowerTitle = trackTitle.lowercase()

        val isVocalFocused = trackFlavor == "Crystal Acoustic" ||
            RX_FLOW_VOCAL_FOCUSED.containsMatchIn(lowerTitle)
        val isCinematicOrElectronic = trackFlavor == "Symphonic 3D" ||
            trackFlavor == "Synth Horizon" ||
            trackFlavor == "Sub-Bass Punch" ||
            RX_FLOW_CINEMATIC_EDM.containsMatchIn(lowerTitle)
        val isEsports = trackFlavor == "FPS Esports"

        // 1. NEVER disconnect speakers by default or via AI!
        // Keep ALL 13 speaker positions connected in customRoute unless a node was EXPLICITLY
        // locked disconnected by the user (`lockedNodes`). When AI wants to silence a node, it
        // keeps the connection intact and decreases its live percentage to `0%`!
        val connectedSet = linkedSetOf<String>().apply {
            addAll(SpeakerNode.allNodeKeys)
        }
        if (currentProfile.customRoute.isNotEmpty()) {
            for (lockedKey in lockedNodes) {
                if (!currentProfile.customRoute.contains(lockedKey)) {
                    connectedSet.remove(lockedKey)
                }
            }
        }
        connectedSet.add(SpeakerNode.MASTER.key)
        val dynamicRoute = SpeakerNode.entries.map { it.key }.filter { connectedSet.contains(it) }

        val isPurePodcastOrSpeech = RX_FLOW_PURE_SPEECH.containsMatchIn(lowerTitle) ||
            (trackFlavor == "Crystal Acoustic" && bassEnergy <= 0.62f && spatialDepth <= 0.34f)

        // Nodes that AI keeps connected in customRoute but attenuates down to 0% ONLY when truly unwanted (e.g. dry spoken-word podcast)
        val aiAttenuatedZeroNodes = hashSetOf<String>()
        when {
            isPurePodcastOrSpeech -> {
                // Pure spoken-word podcast/speech: focus C + FL/FR + L/R; attenuate rear/side/sub cleanly to 0%
                aiAttenuatedZeroNodes.addAll(listOf("SL", "SR", "BL", "BR", "LR", "RL", "SUB"))
            }
            isEsports && bassEnergy <= 0.85f -> {
                // Tactical positional ring: directional speakers including SL, SR, BL, BR 100% active; quiet LFE rumble to 0%
                aiAttenuatedZeroNodes.add("SUB")
            }
            else -> {
                // All musical tracks on Phone Speaker (5M Phone-360), Bluetooth & Wired:
                // Actively drive ALL 13 speakers including SL, SR, BL, BR, LR, RL, and SUB!
            }
        }

        // 2. Dynamic 360° Polar Coordinates for EVERY Speaker Position (including MASTER sweet-spot anchor)
        val widthFactor = ((spatialWidth - 1.0f) * 0.22f).coerceIn(-0.08f, 0.14f)
        val depthFactor = ((spatialDepth - 0.45f) * 0.16f).coerceIn(-0.06f, 0.10f)
        val chorusLateralFlare = ((highEnergy - 0.9f) * 0.05f).coerceIn(-0.02f, 0.05f)
        val flavorSpread = when (trackFlavor) {
            "Symphonic 3D", "Synth Horizon" -> 0.05f
            "FPS Esports" -> 0.04f
            "Sub-Bass Punch" -> 0.03f
            "Crystal Acoustic", "Modern Vocal" -> -0.02f
            else -> 0.0f
        }
        val innerRadius = (0.21f + widthFactor * 0.35f + flavorSpread * 0.4f).let {
            if (isPhoneSpeaker) it.coerceIn(0.17f, 0.24f) else it.coerceIn(0.18f, 0.29f)
        }
        val outerRadius = (0.39f + widthFactor * 0.55f + depthFactor * 0.35f + flavorSpread).let {
            if (isPhoneSpeaker) it.coerceIn(0.32f, 0.40f) else it.coerceIn(0.35f, 0.45f)
        }
        val subRadius = (0.38f + (bassEnergy - 1.0f).coerceIn(-0.25f, 0.35f) * -0.10f).coerceIn(0.30f, 0.43f)
        val centerPull = ((vocalFocus - 0.65f) * 0.14f + (vocalEnergy - 0.9f) * 0.04f).coerceIn(-0.03f, 0.07f)

        // Subtle AI listener-anchor (MASTER) offset when vocal/sub balance shifts (centered for Symphonic/3D)
        val masterOffsetX = ((safeFft[5] - safeFft[2]) * 0.015f).let {
            if (trackTitle.isBlank() || trackFlavor == "Symphonic 3D") 0f else it.coerceIn(-0.03f, 0.03f)
        }
        val masterOffsetY = when {
            isVocalFocused && vocalEnergy > bassEnergy -> (-0.035f).coerceIn(-0.045f, 0f)
            trackFlavor == "Sub-Bass Punch" && bassEnergy > 1.25f -> 0.025f
            else -> 0.0f
        }
        val aiMasterX = ((0.50f + masterOffsetX).coerceIn(0.42f, 0.58f) * 1000f).roundToInt() / 1000f
        val aiMasterY = ((0.50f + masterOffsetY).coerceIn(0.42f, 0.58f) * 1000f).roundToInt() / 1000f

        val targetPositions = buildMap {
            for (node in SpeakerNode.entries) {
                if (lockedNodes.contains(node.key)) {
                    put(node.key, currentProfile.speakerPositions[node.key] ?: SpeakerCoordinate(0.50f, 0.50f))
                    continue
                }
                when (node) {
                    SpeakerNode.MASTER -> put(node.key, SpeakerCoordinate(aiMasterX, aiMasterY))
                    SpeakerNode.SUB -> put(
                        node.key,
                        SpeakerCoordinate(0.50f, (0.50f + subRadius).coerceIn(0.10f, 0.90f))
                    )
                    SpeakerNode.C -> put(
                        node.key,
                        SpeakerCoordinate(0.50f, (0.50f - (outerRadius - centerPull)).coerceIn(0.08f, 0.92f))
                    )
                    SpeakerNode.SL, SpeakerNode.SR -> {
                        val lateralR = (outerRadius + chorusLateralFlare).coerceIn(0.30f, 0.46f)
                        val rad = node.angleDeg * (PI / 180.0)
                        val x = (0.50f + lateralR * cos(rad).toFloat()).coerceIn(0.08f, 0.92f)
                        val y = (0.50f + outerRadius * sin(rad).toFloat()).coerceIn(0.08f, 0.92f)
                        put(node.key, SpeakerCoordinate((x * 1000f).roundToInt() / 1000f, (y * 1000f).roundToInt() / 1000f))
                    }
                    SpeakerNode.LR, SpeakerNode.RL -> {
                        val ringR = (innerRadius + chorusLateralFlare * 0.7f).coerceIn(0.17f, 0.31f)
                        val rad = node.angleDeg * (PI / 180.0)
                        val x = (0.50f + ringR * cos(rad).toFloat()).coerceIn(0.08f, 0.92f)
                        val y = (0.50f + (ringR + depthFactor * 0.25f) * sin(rad).toFloat()).coerceIn(0.08f, 0.92f)
                        put(node.key, SpeakerCoordinate((x * 1000f).roundToInt() / 1000f, (y * 1000f).roundToInt() / 1000f))
                    }
                    SpeakerNode.BL, SpeakerNode.BR -> {
                        val rearR = (outerRadius + depthFactor * 0.45f).coerceIn(0.32f, 0.46f)
                        val rad = node.angleDeg * (PI / 180.0)
                        val x = (0.50f + rearR * cos(rad).toFloat()).coerceIn(0.08f, 0.92f)
                        val y = (0.50f + rearR * sin(rad).toFloat()).coerceIn(0.08f, 0.92f)
                        put(node.key, SpeakerCoordinate((x * 1000f).roundToInt() / 1000f, (y * 1000f).roundToInt() / 1000f))
                    }
                    else -> {
                        val r = if (node.ring == 1) innerRadius else outerRadius
                        val rad = node.angleDeg * (PI / 180.0)
                        val x = (0.50f + r * cos(rad).toFloat()).coerceIn(0.08f, 0.92f)
                        val y = (0.50f + r * sin(rad).toFloat()).coerceIn(0.08f, 0.92f)
                        put(node.key, SpeakerCoordinate((x * 1000f).roundToInt() / 1000f, (y * 1000f).roundToInt() / 1000f))
                    }
                }
            }
        }

        // 3. Per-Speaker Live Sound Percentage Allocation (SL, SR, BL, BR actively driven across songs)
        val cPct = (68 + (vocalFocus * 22f).roundToInt() + ((vocalEnergy - 0.8f) * 10f).roundToInt()).coerceIn(62, 98)
        val frontPct = (68 + ((spatialWidth - 1.0f) * 26f).roundToInt() + (if (isVocalFocused) 4 else 8)).coerceIn(58, 92)
        val mainLrPct = (72 + ((highEnergy - 0.8f) * 14f).roundToInt()).coerceIn(60, 94)
        val sidePct = (54 + ((spatialWidth - 1.0f) * 44f).roundToInt() + ((highEnergy - 0.8f) * 18f).roundToInt())
            .let { if (isPhoneSpeaker) it.coerceIn(48, 78) else it.coerceIn(52, 88) }
        val innerSurroundPct = (sidePct - 6).coerceIn(42, 82)
        val rearPct = (46 + (spatialDepth * 46f).roundToInt() + ((bassEnergy - 0.8f) * 14f).roundToInt() + (if (isCinematicOrElectronic) 8 else 0))
            .let { if (isPhoneSpeaker) it.coerceIn(42, 74) else it.coerceIn(46, 86) }
        val subPct = when {
            isPhoneSpeaker -> (56 + ((bassEnergy - 0.7f) * 22f).roundToInt()).coerceIn(48, 76)
            trackFlavor == "Sub-Bass Punch" -> (72 + ((bassEnergy - 0.9f) * 24f).roundToInt()).coerceIn(68, 96)
            trackFlavor == "Symphonic 3D" -> (62 + ((bassEnergy - 0.8f) * 18f).roundToInt()).coerceIn(58, 86)
            else -> (56 + ((bassEnergy - 0.7f) * 22f).roundToInt()).coerceIn(48, 84)
        }

        val targetPercentages = buildMap {
            for (node in SpeakerNode.entries) {
                if (lockedNodes.contains(node.key)) {
                    val existing = if (currentProfile.customRoute.isNotEmpty() && !currentProfile.customRoute.contains(node.key)) {
                        0
                    } else {
                        (currentProfile.speakerNodePercentages[node.key] ?: 85).coerceIn(0, 100)
                    }
                    put(node.key, existing)
                } else if (!connectedSet.contains(node.key) || aiAttenuatedZeroNodes.contains(node.key)) {
                    put(node.key, 0)
                } else {
                    val pct = when (node) {
                        SpeakerNode.MASTER -> 100
                        SpeakerNode.C -> cPct
                        SpeakerNode.SUB -> subPct
                        SpeakerNode.FL, SpeakerNode.FR -> frontPct
                        SpeakerNode.L, SpeakerNode.R -> mainLrPct
                        SpeakerNode.SL, SpeakerNode.SR -> sidePct
                        SpeakerNode.LR, SpeakerNode.RL -> innerSurroundPct
                        SpeakerNode.BL, SpeakerNode.BR -> rearPct
                    }
                    put(node.key, pct.coerceIn(1, 100))
                }
            }
        }

        val alpha = interpolationAlphaFor(sensitivity)
        val invAlpha = 1.0f - alpha

        val blendedPositions = if (isMidShift) {
            val defaultPositions = SpeakerNode.defaultNormalizedPositions()
            buildMap {
                for (node in SpeakerNode.entries) {
                    val fallbackPos = defaultPositions[node.key] ?: SpeakerCoordinate(0.5f, 0.5f)
                    val tgt = targetPositions[node.key] ?: fallbackPos
                    if (lockedNodes.contains(node.key)) {
                        put(node.key, tgt)
                    } else {
                        val cur = currentProfile.speakerPositions[node.key] ?: tgt
                        val curX = if (cur.x.isFinite()) cur.x else fallbackPos.x
                        val curY = if (cur.y.isFinite()) cur.y else fallbackPos.y
                        val tgtX = if (tgt.x.isFinite()) tgt.x else fallbackPos.x
                        val tgtY = if (tgt.y.isFinite()) tgt.y else fallbackPos.y
                        val bx = (invAlpha * curX + alpha * tgtX).let { if (it.isFinite()) it.coerceIn(0.08f, 0.92f) else 0.50f }
                        val by = (invAlpha * curY + alpha * tgtY).let { if (it.isFinite()) it.coerceIn(0.08f, 0.92f) else 0.50f }
                        put(node.key, SpeakerCoordinate((bx * 1000f).roundToInt() / 1000f, (by * 1000f).roundToInt() / 1000f))
                    }
                }
            }
        } else {
            targetPositions
        }

        val blendedPercentages = buildMap {
            for (node in SpeakerNode.entries) {
                val tgt = targetPercentages[node.key] ?: 0
                if (lockedNodes.contains(node.key) || !connectedSet.contains(node.key)) {
                    put(node.key, tgt)
                } else if (isMidShift) {
                    val cur = currentProfile.speakerNodePercentages[node.key] ?: tgt
                    val bp = when {
                        tgt == 0 -> 0
                        cur <= 1 && tgt > 0 -> tgt
                        else -> (invAlpha * cur + alpha * tgt).roundToInt().coerceIn(0, 100)
                    }
                    put(node.key, bp)
                } else {
                    put(node.key, tgt)
                }
            }
        }

        // Exact DSP channel gains synchronized to live per-speaker percentages (0.0f when attenuated to 0%)
        val syncedGains = buildMap {
            for (node in SpeakerNode.entries) {
                val pct = blendedPercentages[node.key] ?: 0
                val gain = if (pct <= 0) 0.0f else ((pct / 100.0f) * 100f).roundToInt() / 100f
                put(node.key, gain.coerceIn(0.0f, 1.4f))
            }
        }

        return FlowSpeakerDecision(
            speakerPositions = blendedPositions,
            speakerNodeGains = syncedGains,
            customRoute = dynamicRoute,
            speakerNodePercentages = blendedPercentages
        )
    }

    private fun runTripleAiArbitration(
        fft7: FloatArray,
        spectralDelta: FloatArray?,
        currentProfile: DeviceProfile,
        effectiveTarget: AudioTarget,
        track: MediaTrackInfo,
        isMidShift: Boolean,
        shiftDelta: Float,
        sensitivity: MidShiftSensitivity,
        userOverrodeMaster: Boolean,
        userOverrodeBeta: Boolean,
        userOverrodeSpatial: Boolean,
        userOverrodeStereo: Boolean,
        userOverrodePresets: Boolean,
        userOverrodeIndustryRack: Boolean,
        userOverrodeMsImager: Boolean = false,
        userOverrodeSubExciter: Boolean,
        userOverrodeMultibandGlue: Boolean,
        userOverrodeTruePeakLimiter: Boolean,
        userOverrodeLrBalance: Boolean,
        userOverrodeFlowMap: Boolean,
        lockedFlowNodes: Set<String>,
        aiAllowsPresets: Boolean,
        aiAllowsMaster: Boolean,
        aiAllowsIndustryRack: Boolean,
        aiAllowsMsImager: Boolean = true,
        aiAllowsSubExciter: Boolean,
        aiAllowsMultibandGlue: Boolean,
        aiAllowsTruePeakLimiter: Boolean,
        aiAllowsLrBalance: Boolean,
        aiAllowsBeta: Boolean,
        aiAllowsSpatial: Boolean,
        aiAllowsFlowMap: Boolean,
        aiAllowsPeq: Boolean = true,
        aiAllowsSoundSeparation: Boolean = true,
        aiAllowsSoundSeparationStrength: Boolean = true,
        userOverrodeSoundSeparationStrength: Boolean = false,
        lockedPeqBands: Set<Int> = emptySet(),
        userPresets: List<StudioPreset>,
        hiddenBuiltInPresetIds: Set<String> = emptySet(),
        userPinnedBassBoost: Boolean = false,
        userPinnedVocalClarity: Boolean = false,
        userPinnedTrebleAir: Boolean = false,
        userPinnedSpeakerProtection: Boolean = false,
        recommendedRampMs: Int = latestRecommendedRampMs,
        estimatedBpm: Float = latestEstimatedBpm,
        liveRmsEnergy: Float = latestRmsEnergy,
        dolbySynergyActive: Boolean = false,
        outputKind: ConnectedOutputKind? = null,
        deviceCategory100M: DeviceCategory100M? = null,
        learnedTasteResidual: com.example.data.StudioStorageRepository.DeviceTasteResidual? = null,
        sectionTransitionReason: String = "",
        nowMs: Long = System.currentTimeMillis(),
        aiAccessEnabled: Boolean = true
    ): AdaptationResult {
        val resolvedKind = resolveOutputKind(effectiveTarget, outputKind)
        val genreFirstMeta = track.genreFirstMetaText.ifBlank { track.displayTitle }
        val genreEnrichedTitle = buildString {
            if (track.genre.isNotBlank()) append(track.genre).append(' ')
            if (track.title.isNotBlank()) append(track.title).append(' ')
            if (track.album.isNotBlank()) append(track.album)
        }.trim().ifBlank { track.title }
        val appCategory1B = AbsoluteSoundManifold1B.classifyAppCategory(track.packageName, genreFirstMeta)
        val deviceCat1B = deviceCategory100M ?: AbsoluteSoundManifold1B.inferDeviceCategory(resolvedKind, effectiveTarget)
        val pahariMatch = pahariManifold.matchTrackIfPahari(
            trackTitle = genreEnrichedTitle,
            artist = track.artist,
            fft7 = fft7,
            effectiveTarget = effectiveTarget,
            dolbySynergyActive = dolbySynergyActive
        )
        val allGenreMatch = if (pahariMatch == null) {
            allGenreManifold.resolveGenreManifold(
                title = genreEnrichedTitle,
                artist = track.artist,
                packageName = track.packageName,
                bpmEstimate = estimatedBpm,
                target = effectiveTarget,
                deviceCategory = deviceCat1B,
                fft7 = fft7,
                dolbyAtmosSynergyEnabled = dolbySynergyActive,
                useHysteresis = true,
                nowMs = System.currentTimeMillis()
            )
        } else {
            null
        }
        val unified1B = absoluteManifold1B.queryUnified(
            fft7 = fft7,
            deviceCategory = deviceCat1B,
            appCategory = appCategory1B,
            bpm = estimatedBpm,
            onsetFlux = latestOnsetFlux,
            rmsEnergy = liveRmsEnergy,
            dolbySynergyActive = dolbySynergyActive,
            userPinnedBassBoost = userPinnedBassBoost,
            userPinnedVocalClarity = userPinnedVocalClarity,
            userPinnedTrebleAir = userPinnedTrebleAir,
            userPinnedSpeakerProtection = userPinnedSpeakerProtection,
            currentBands10 = currentProfile.bands,
            currentPreampDb = currentProfile.preampDb,
            trackTitle = genreEnrichedTitle,
            trackArtist = track.artist,
            musicVolumeRatio = StudioAudioRuntime.liveMusicVolumeRatio.value,
            precomputedPahariMatch = pahariMatch,
            precomputedAllGenreMatch = allGenreMatch,
            hasPrecomputedGenreMatches = true
        )
        // AI #1: 2-stage MMap centroid lookup across EQ LUT + Top-8 11M DSP Bank + 1M Stereo Pre-Layout Bank + 1B Unified Manifold + 100M Pahari/All-Genre Manifolds (< 20 ms)
        val eqMatch = bankEngine.searchEqLutBank(fft7)
        val top8Bank = bankEngine.retrieveTopDspCandidates(fft7, effectiveTarget.devCode)
        val stereoMatch = bankEngine.searchStereoPreLayoutBank(fft7, effectiveTarget.devCode)
        val totalSearchMs = eqMatch.searchTimeMs +
            (top8Bank.firstOrNull()?.searchTimeMs ?: 0f) +
            stereoMatch.searchTimeMs +
            unified1B.lookupTimeMs +
            (pahariMatch?.lookupTimeMs ?: 0f) +
            (allGenreMatch?.lookupTimeMs ?: 0f)

        // Stage 1: Track & Route Classifier AI (Genre-first inspection from YouTube, YT Music, Spotify & streaming apps)
        val titleMeta = genreFirstMeta.ifBlank { "Live Acoustic Stream" }
        val activeAllGenre = allGenreMatch?.takeIf {
            it.isExplicitGenreMatch || it.matchConfidence >= 0.78f
        }
        val trackFlavor = pahariMatch?.subGenre?.label
            ?: activeAllGenre?.genreFamily?.displayName
            ?: classifyTrackFlavor(titleMeta)
        val trackSeedBands: FloatArray = pahariMatch?.bands10?.toFloatArray()
            ?: activeAllGenre?.band10GainsDb?.toFloatArray()
            ?: buildDeterministicTrackCurve(titleMeta, trackFlavor)

        val subE = fft7[0]
        val bassE = fft7[1]
        val lmidE = fft7[2]
        val midE = fft7[3]
        val hmidE = fft7[4]
        val presE = fft7[5]
        val airE = fft7[6]

        val vocalEnergy = (midE + hmidE + presE) / 3f
        val bassEnergy = (subE + bassE) * 0.5f
        val upperMidHarshness = (hmidE * 0.55f + presE * 0.45f)
        val peakE = max(max(subE, bassE), max(max(midE, presE), airE))
        val meanE = max((subE + bassE + lmidE + midE + hmidE + presE + airE) / 7f, 0.05f)
        val crestRatio = (peakE / meanE).coerceIn(0.5f, 3.0f)

        // Effective permission gates per section & per processor (Master && Section/Processor AI ON && !Manual Lock)
        val canPresets = aiAccessEnabled && aiAllowsPresets && !userOverrodePresets
        val canMaster = aiAccessEnabled && aiAllowsMaster && !userOverrodeMaster
        val canMsImager = aiAccessEnabled && aiAllowsIndustryRack && aiAllowsMsImager && !userOverrodeMsImager
        val canSubExciter = aiAccessEnabled && aiAllowsIndustryRack && aiAllowsSubExciter && !userOverrodeSubExciter
        val canMultibandGlue = aiAccessEnabled && aiAllowsIndustryRack && aiAllowsMultibandGlue && !userOverrodeMultibandGlue
        val canTruePeakLimiter = aiAccessEnabled && aiAllowsIndustryRack && aiAllowsTruePeakLimiter && !userOverrodeTruePeakLimiter
        val canLrBalance = aiAccessEnabled && aiAllowsLrBalance && !userOverrodeLrBalance
        val canBeta = aiAccessEnabled && aiAllowsBeta && !userOverrodeBeta
        val canSpatial = aiAccessEnabled && aiAllowsSpatial && !userOverrodeSpatial
        val canStereo = aiAccessEnabled && aiAllowsSpatial && !userOverrodeStereo
        val canFlowMap = aiAccessEnabled && aiAllowsFlowMap && !userOverrodeFlowMap

        // Stage 3A: Dedicated Spatial & 360° Acoustic Judge AI (active Binaural vs Speaker XTC Wide switching + L/R micro-balance)
        val rawSpatialDecision = evaluateSpatialAndStereoJudge(
            fft7 = fft7,
            trackFlavor = trackFlavor,
            effectiveTarget = effectiveTarget,
            stereoMatch = stereoMatch,
            trackTitle = titleMeta,
            outputKind = resolvedKind
        )
        val spatialDecision = if (pahariMatch != null && !rawSpatialDecision.phoneManifold5MActive) {
            rawSpatialDecision.copy(
                stereoLayoutName = pahariMatch.subGenre.stereoLayoutName,
                stereoVocalCenterFocus = pahariMatch.vocalCenterFocus,
                subMonoCutoffHz = pahariMatch.subMonoCutoffHz,
                spatialDeHarshAmount = pahariMatch.deHarshAmount,
                spatialMode = pahariMatch.spatialMode,
                spatialWidth = pahariMatch.spatialWidth,
                spatialDepth = pahariMatch.spatialDepth,
                spatialRoomSize = pahariMatch.spatialRoomSize,
                recommendedBetaDsp = pahariMatch.betaDsp,
                recommendedMsWidth = pahariMatch.msImagerWidth,
                spatialScore = max(rawSpatialDecision.spatialScore, 97.5f),
                summary = pahariMatch.summary
            )
        } else if (pahariMatch != null) {
            rawSpatialDecision.copy(
                stereoLayoutName = pahariMatch.subGenre.stereoLayoutName,
                stereoVocalCenterFocus = max(rawSpatialDecision.stereoVocalCenterFocus, pahariMatch.vocalCenterFocus),
                recommendedBetaDsp = pahariMatch.betaDsp,
                spatialScore = max(rawSpatialDecision.spatialScore, 97.5f)
            )
        } else if (activeAllGenre != null && !rawSpatialDecision.phoneManifold5MActive) {
            val agm = activeAllGenre
            val isUsbDac = resolvedKind == ConnectedOutputKind.USB_DAC
            rawSpatialDecision.copy(
                stereoLayoutName = agm.genreFamily.stereoLayoutName,
                stereoVocalCenterFocus = agm.vocalCenterFocus,
                subMonoCutoffHz = agm.subMonoCutoffHz,
                spatialDeHarshAmount = agm.deHarshAmount,
                spatialMode = if (isUsbDac) SpatialRenderMode.BINAURAL else agm.spatialMode,
                spatialWidth = agm.spatialWidth,
                spatialDepth = agm.spatialDepth,
                spatialRoomSize = if (isUsbDac) minOf(agm.spatialRoomSize, rawSpatialDecision.spatialRoomSize, 0.16f) else agm.spatialRoomSize,
                recommendedBetaDsp = agm.betaDsp,
                recommendedMsWidth = agm.msWidthMultiplier,
                spatialScore = max(rawSpatialDecision.spatialScore, if (agm.isExplicitGenreMatch) 96.8f else 95.4f),
                summary = agm.summaryLine
            )
        } else {
            rawSpatialDecision
        }
        val dolbyWidthAlreadyRemapped = dolbySynergyActive &&
            pahariMatch == null &&
            activeAllGenre != null &&
            !rawSpatialDecision.phoneManifold5MActive

        // AI #2 (Song-Aware Judge AI + Industry/User/1M-Stereo/11M-Bank Arbitrator):
        val industryCandidate = buildIndustryDspCandidate(trackFlavor, effectiveTarget, vocalEnergy, bassEnergy)
        val industryScore = scoreCandidate(
            candidate = industryCandidate,
            isIndustry = true,
            trackFlavor = trackFlavor,
            vocalEnergy = vocalEnergy,
            bassEnergy = bassEnergy,
            crestRatio = crestRatio,
            effectiveTarget = effectiveTarget
        )

        var winningCandidate = industryCandidate
        var winningSource = DspSource.INDUSTRY_DSP
        var winningScore = industryScore
        var matchedPresetBands: List<Float>? = null
        var matchedPresetName: String? = null

        for (bankCand in top8Bank) {
            val s = scoreCandidate(
                candidate = bankCand,
                isIndustry = false,
                trackFlavor = trackFlavor,
                vocalEnergy = vocalEnergy,
                bassEnergy = bassEnergy,
                crestRatio = crestRatio,
                effectiveTarget = effectiveTarget
            )
            if (s > winningScore) {
                winningScore = s
                winningCandidate = bankCand
                winningSource = DspSource.BANK_11M
            }
        }

        val stereoCandidate = CentroidBankEngine.DspBankMatch(
            masterDsp = industryCandidate.masterDsp,
            betaDsp = spatialDecision.recommendedBetaDsp,
            msImagerWidth = spatialDecision.recommendedMsWidth,
            subExciterAmt = industryCandidate.subExciterAmt,
            multibandGlueAmt = industryCandidate.multibandGlueAmt,
            transientPunchAmt = industryCandidate.transientPunchAmt,
            limiterCeilingDb = if (upperMidHarshness > 1.15f) -0.7f else -0.5f,
            preampDb = industryCandidate.preampDb,
            vocalAirAmt = 0.58f,
            recordIndex = stereoMatch.recordIndex,
            acousticDistanceSq = stereoMatch.acousticDistanceSq,
            searchTimeMs = stereoMatch.searchTimeMs
        )
        val stereoCandScore = scoreCandidate(
            candidate = stereoCandidate,
            isIndustry = false,
            trackFlavor = trackFlavor,
            vocalEnergy = vocalEnergy,
            bassEnergy = bassEnergy,
            crestRatio = crestRatio,
            effectiveTarget = effectiveTarget
        ) + 2.5f
        if (stereoCandScore > winningScore) {
            winningScore = stereoCandScore.coerceAtMost(100f)
            winningCandidate = stereoCandidate
            winningSource = DspSource.STEREO_1M
        }

        // Classify active Master DSP mode before preset arbitration so Master Presets can align cleanly
        val classifiedMaster = pahariMatch?.masterDsp ?: classifyMasterDspMode(
            trackTitle = titleMeta,
            trackFlavor = trackFlavor,
            fft7 = fft7,
            effectiveTarget = effectiveTarget,
            isMidShift = isMidShift,
            spectralDelta = spectralDelta
        )

        // Classify live Song Type (14 Earth types) & Real-Time Musical Section (8 sections)
        val rawSongClassification = PresetLibraryAiIntelligence.classifySongAndSection(
            fft7 = fft7,
            cleanTitle = stripYoutubeBoilerplate(titleMeta),
            packageName = track.packageName,
            estimatedBpm = estimatedBpm,
            onsetFlux = latestOnsetFlux,
            meanEnergy = meanE,
            crestRatio = crestRatio,
            spectralDelta = spectralDelta,
            songAvgEnergy = sectionDirector.getSongAvgEnergy()
        )
        val liveSongClassification = if (pahariMatch == null &&
            activeAllGenre != null &&
            !activeAllGenre.isExplicitGenreMatch &&
            genreFirstMeta.isBlank()
        ) {
            val mappedType = when (activeAllGenre.genreFamily) {
                AllGenreMusicManifold100M.MusicGenreFamily.ELECTRONIC_EDM -> PresetLibraryAiIntelligence.SongType.ELECTRONIC_EDM_CLUB
                AllGenreMusicManifold100M.MusicGenreFamily.HIP_HOP_TRAP -> PresetLibraryAiIntelligence.SongType.HIPHOP_TRAP_RNB
                AllGenreMusicManifold100M.MusicGenreFamily.POP_BOLLYWOOD_DESI,
                AllGenreMusicManifold100M.MusicGenreFamily.PUNJABI_BHANGRA -> PresetLibraryAiIntelligence.SongType.BOLLYWOOD_DESI_POP
                AllGenreMusicManifold100M.MusicGenreFamily.ROCK_METAL_LIVE -> PresetLibraryAiIntelligence.SongType.ROCK_METAL_PUNK
                AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ -> PresetLibraryAiIntelligence.SongType.CLASSICAL_ORCHESTRAL
                AllGenreMusicManifold100M.MusicGenreFamily.GAMING_CINEMA_PODCAST -> PresetLibraryAiIntelligence.SongType.CINEMA_SOUNDTRACK
                AllGenreMusicManifold100M.MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL,
                AllGenreMusicManifold100M.MusicGenreFamily.DEVOTIONAL_SUFI_FOLK -> PresetLibraryAiIntelligence.SongType.INDIAN_FOLK_PAHARI
                AllGenreMusicManifold100M.MusicGenreFamily.JAZZ_SOUL -> PresetLibraryAiIntelligence.SongType.JAZZ_BLUES_SOUL
                AllGenreMusicManifold100M.MusicGenreFamily.LOFI_AMBIENT -> PresetLibraryAiIntelligence.SongType.ACOUSTIC_BALLAD_CHILL
                AllGenreMusicManifold100M.MusicGenreFamily.PODCAST_GAMING_SPEECH -> PresetLibraryAiIntelligence.SongType.SPEECH_PODCAST
            }
            rawSongClassification.copy(songType = mappedType)
        } else {
            rawSongClassification
        }

        // Evaluate ALL 236 Built-In Presets (25 Industry/Master/1M Stereo + 211 World Genres) + ALL User Presets
        // whenever Presets AI is allowed & unlocked (respecting hiddenBuiltInPresetIds).
        var matchedPresetDecision: StudioPreset? = null
        var fallbackCatalogPresetId: String? = null
        if (canPresets) {
            val presetScoreTargetBands = if (pahariMatch == null && activeAllGenre != null && activeAllGenre.band10GainsDb.size >= 10) {
                val gw = if (activeAllGenre.isExplicitGenreMatch) 0.65f else 0.55f
                val bw = 1.0f - gw
                FloatArray(10) { i ->
                    (activeAllGenre.band10GainsDb[i] * gw + eqMatch.bands.getOrElse(i) { 0f } * bw)
                }
            } else {
                eqMatch.bands
            }
            val bestPresetPair = scoreCatalogAndUserPresets(
                fft7 = fft7,
                eqTargetBands = presetScoreTargetBands,
                trackTitle = titleMeta,
                trackFlavor = trackFlavor,
                effectiveTarget = effectiveTarget,
                classifiedMaster = classifiedMaster,
                vocalEnergy = vocalEnergy,
                bassEnergy = bassEnergy,
                highEnergy = (presE + airE) * 0.5f,
                meanEnergy = meanE,
                crestRatio = crestRatio,
                upperMidHarshness = upperMidHarshness,
                isMidShift = isMidShift,
                spectralDelta = spectralDelta,
                userPresets = userPresets,
                hiddenBuiltInPresetIds = hiddenBuiltInPresetIds,
                outputKind = resolvedKind,
                packageName = track.packageName,
                estimatedBpm = estimatedBpm,
                precomputedClassification = liveSongClassification
            )
            fallbackCatalogPresetId = bestPresetPair?.first?.id
            val bestIsExplicitWorldGenre = bestPresetPair != null &&
                bestPresetPair.first.id.startsWith("wg_") &&
                bestPresetPair.second >= 93.0f
            if (pahariMatch != null &&
                !bestIsExplicitWorldGenre &&
                (bestPresetPair == null || !bestPresetPair.first.isUserPreset || bestPresetPair.second < 96.0f)
            ) {
                matchedPresetBands = pahariMatch.bands10
                matchedPresetName = pahariMatch.subGenre.presetTitle
                if (bestPresetPair != null) {
                    sectionDirector.recordActivePreset(
                        presetId = bestPresetPair.first.id,
                        section = liveSongClassification.section,
                        isInitialTrackMatch = !isMidShift
                    )
                }
                winningScore = max(winningScore, 98.2f).coerceAtMost(100f)
                winningSource = DspSource.BANK_11M
                winningCandidate = winningCandidate.copy(
                    masterDsp = pahariMatch.masterDsp,
                    betaDsp = pahariMatch.betaDsp,
                    msImagerWidth = pahariMatch.msImagerWidth,
                    subExciterAmt = pahariMatch.subExciterAmount,
                    multibandGlueAmt = pahariMatch.multibandGlueAmount,
                    transientPunchAmt = pahariMatch.transientPunchAmount,
                    limiterCeilingDb = pahariMatch.limiterCeilingDb,
                    preampDb = pahariMatch.preampDb.coerceIn(-2.0f, 0.0f)
                )
            } else if (bestPresetPair != null) {
                val (preset, presetScore) = bestPresetPair
                matchedPresetDecision = preset
                matchedPresetBands = preset.bands
                matchedPresetName = preset.title
                sectionDirector.recordActivePreset(
                    presetId = preset.id,
                    section = liveSongClassification.section,
                    isInitialTrackMatch = !isMidShift
                )
                if (presetScore >= winningScore - 1.5f && preset.isUserPreset) {
                    winningScore = max(winningScore, presetScore).coerceAtMost(100f)
                    winningSource = DspSource.USER_PRESET
                    winningCandidate = winningCandidate.copy(
                        masterDsp = preset.masterDsp,
                        betaDsp = preset.betaDsp,
                        limiterCeilingDb = preset.limiterCeilingDb,
                        preampDb = preset.preampDb.coerceIn(-2.0f, 0.0f)
                    )
                } else {
                    // ALL 236 built-in presets (25 flagship + 211 World Genres) propagate their full engineered DSP recipe
                    winningScore = max(winningScore, presetScore).coerceAtMost(100f)
                    winningSource = if (preset.category == "1M Stereo") DspSource.STEREO_1M else DspSource.INDUSTRY_DSP
                    winningCandidate = winningCandidate.copy(
                        masterDsp = preset.masterDsp,
                        betaDsp = preset.betaDsp,
                        msImagerWidth = preset.msImagerWidth ?: winningCandidate.msImagerWidth,
                        subExciterAmt = preset.subExciterAmount,
                        multibandGlueAmt = preset.multibandGlueAmount,
                        transientPunchAmt = preset.transientPunchAmount,
                        limiterCeilingDb = preset.limiterCeilingDb,
                        preampDb = preset.preampDb.coerceIn(-2.0f, 0.0f)
                    )
                }
            }
        } else if (pahariMatch != null) {
            winningScore = max(winningScore, 98.2f).coerceAtMost(100f)
            winningCandidate = winningCandidate.copy(
                masterDsp = pahariMatch.masterDsp,
                betaDsp = pahariMatch.betaDsp,
                msImagerWidth = pahariMatch.msImagerWidth,
                subExciterAmt = pahariMatch.subExciterAmount,
                multibandGlueAmt = pahariMatch.multibandGlueAmount,
                transientPunchAmt = pahariMatch.transientPunchAmount,
                limiterCeilingDb = pahariMatch.limiterCeilingDb,
                preampDb = pahariMatch.preampDb.coerceIn(-2.0f, 0.0f)
            )
        }

        val aiMasterChoice = when {
            pahariMatch != null && matchedPresetDecision == null -> pahariMatch.masterDsp
            canPresets && matchedPresetDecision != null -> matchedPresetDecision.masterDsp
            else -> classifiedMaster
        }
        val chosenMaster = if (canMaster) aiMasterChoice else currentProfile.masterDsp
        val chosenBeta = if (canBeta) {
            when {
                pahariMatch != null && matchedPresetDecision == null -> pahariMatch.betaDsp
                canPresets && matchedPresetDecision != null -> matchedPresetDecision.betaDsp
                else -> spatialDecision.recommendedBetaDsp
            }
        } else {
            currentProfile.betaDsp
        }

        // Stage 2: Gain-Staged Harmonic & Dynamics Balancer (Industry Rack AI Training Rules + Anti-Stacking)
        val rawBalancedDynamics = balanceHarmonicAndDynamics(
            rawExciter = winningCandidate.subExciterAmt,
            rawGlue = winningCandidate.multibandGlueAmt,
            rawPunch = winningCandidate.transientPunchAmt,
            masterDsp = chosenMaster,
            trackFlavor = trackFlavor,
            effectiveTarget = effectiveTarget,
            vocalEnergy = vocalEnergy,
            bassEnergy = bassEnergy,
            crestRatio = crestRatio,
            trackTitle = titleMeta,
            outputKind = resolvedKind
        )
        val balancedDynamics = if (pahariMatch != null && matchedPresetDecision == null) {
            rawBalancedDynamics.copy(
                subExciterAmt = pahariMatch.subExciterAmount,
                multibandGlueAmt = pahariMatch.multibandGlueAmount,
                transientPunchAmt = pahariMatch.transientPunchAmount,
                limiterCeilingDb = pahariMatch.limiterCeilingDb,
                preampDb = pahariMatch.preampDb
            )
        } else {
            rawBalancedDynamics
        }

        // Stage 4: Smooth Crossfade Interpolator (sensitivity-scaled alpha)
        val presetSwitchedMidSong = isMidShift &&
            matchedPresetName != null &&
            !currentProfile.profileName.contains(matchedPresetName, ignoreCase = true)
        val alpha = if (presetSwitchedMidSong) {
            max(interpolationAlphaFor(sensitivity), 0.65f)
        } else {
            interpolationAlphaFor(sensitivity)
        }
        val invAlpha = 1.0f - alpha

        // Resolve enhancer states respecting User-Enabled Pin-ON ("Build Around It" rule) and Master AI Access
        val resolvedBassBoost = if (userPinnedBassBoost) true else if (aiAccessEnabled) (subE < 0.65f || bassE < 0.65f) else currentProfile.bassBoost
        val resolvedVocalClarity = if (userPinnedVocalClarity) true else if (aiAccessEnabled) (midE < 0.55f && hmidE < 0.55f) else currentProfile.vocalClarity
        val resolvedTrebleAir = if (userPinnedTrebleAir) true else if (aiAccessEnabled) ((1.0f - airE * 0.9f) > 0.5f && upperMidHarshness < 1.15f) else currentProfile.trebleAir
        val resolvedSpeakerProtection = if (userPinnedSpeakerProtection) true else if (aiAccessEnabled) (effectiveTarget == AudioTarget.PHONE_SPEAKER || bassEnergy > 1.35f) else currentProfile.speakerProtection

        // Synthesize 10-band mastering EQ curve with 5M Phone-Speaker resonance/de-harsh control,
        // 360° upper-mid de-harshing, phase-coherent sub-bass, and "Build Around It" compensation
        val targetBands = FloatArray(10)
        val bmRatio = (subE + bassE) / (lmidE + midE + 0.05f)

        for (i in 0 until 10) {
            val lutVal = eqMatch.bands[i]
            val seedVal = trackSeedBands[i]
            val presetVal = matchedPresetBands?.getOrElse(i) { seedVal } ?: seedVal
            val uniVal = unified1B.bands10[i]
            var combined = when {
                pahariMatch != null && matchedPresetDecision == null -> {
                    0.72f * pahariMatch.bands10[i] + 0.14f * uniVal + 0.14f * lutVal
                }
                canPresets && matchedPresetBands != null -> {
                    0.50f * presetVal + 0.22f * lutVal + 0.14f * seedVal + 0.14f * uniVal
                }
                else -> {
                    0.36f * lutVal + 0.28f * seedVal + 0.18f * presetVal + 0.18f * uniVal
                }
            }

            if (spectralDelta != null) {
                val sdOffset = when (i) {
                    0 -> -spectralDelta[0] * 3.0f
                    1 -> -spectralDelta[1] * 2.5f
                    2 -> -spectralDelta[2] * 1.8f
                    3 -> -spectralDelta[2] * 1.4f
                    4 -> -spectralDelta[3] * 1.4f
                    5 -> -spectralDelta[3] * 1.6f
                    6 -> -spectralDelta[4] * 1.5f
                    7 -> -spectralDelta[5] * 1.6f
                    8 -> -spectralDelta[5] * 1.8f
                    else -> -spectralDelta[6] * 2.0f
                }
                if (sdOffset.isFinite()) combined += sdOffset
            }

            if (pahariMatch == null) {
                if ((i == 3 || i == 4) && bmRatio > 1.25f) combined -= 0.9f
                if ((i == 5 || i == 6) && (midE + hmidE) > 1.0f) combined += 0.45f
            }
            if (i == 7) {
                combined -= spatialDecision.spatialDeHarshAmount * 0.85f
            } else if (i == 6 && upperMidHarshness > 1.05f) {
                combined -= spatialDecision.spatialDeHarshAmount * 0.45f
            } else if (i == 8 && upperMidHarshness > 1.15f) {
                combined -= spatialDecision.spatialDeHarshAmount * 0.40f
            }
            if (effectiveTarget == AudioTarget.PHONE_SPEAKER) {
                if (i == 0 || i == 1) combined -= 0.8f
                // 5M Phone Stereo Speaker Acoustic Manifold micro-driver resonance (400-900 Hz) & upper-mid de-harshing (2.5-6.5 kHz)
                if (i == 4) combined += spatialDecision.phoneResonanceCutDb * 0.70f
                if (i == 5) combined += spatialDecision.phoneResonanceCutDb * 0.25f
                if (i == 6) combined += spatialDecision.phoneUpperMidDeHarshDb * 0.40f
                if (i == 7) combined += spatialDecision.phoneUpperMidDeHarshDb * 0.65f
                if (i == 8) combined += spatialDecision.phoneUpperMidDeHarshDb * 0.35f
            }

            // "Build Around It" compensation when user pins enhancers ON:
            if (userPinnedBassBoost && (i == 0 || i == 1) && combined > 2.2f) {
                combined -= 1.4f
            }
            if (userPinnedVocalClarity && (i == 6 || i == 7) && combined > 1.5f) {
                combined -= 1.1f
            }
            if (userPinnedTrebleAir && (i == 8 || i == 9) && combined > 1.4f) {
                combined -= 1.2f
            }
            if (userPinnedSpeakerProtection) {
                if (i == 0 && combined > 0.5f) combined -= 1.5f
                if (i == 1 && combined > 3.0f) combined = 3.0f
            }

            targetBands[i] = if (combined.isFinite()) combined.coerceIn(-9.0f, 9.0f) else 0f
        }

        var targetMean = 0f
        for (v in targetBands) targetMean += v
        targetMean /= 10f
        for (i in 0 until 10) {
            val rawSub = targetBands[i] - targetMean
            targetBands[i] = if (i in 4..7 && targetMean > 0f) {
                max(rawSub, minOf(targetBands[i], -0.5f))
            } else {
                rawSub
            }
        }

        val eqMaxRange = if (dolbySynergyActive) 3.5f else 10.0f
        if (learnedTasteResidual != null && learnedTasteResidual.hasLearnedTaste) {
            val w = com.example.data.StudioStorageRepository.TASTE_BLEND_WEIGHT
            val maxD = com.example.data.StudioStorageRepository.TASTE_BAND_DELTA_MAX_DB
            for (i in 0 until 10) {
                val d = learnedTasteResidual.bandDeltas.getOrElse(i) { 0f }.coerceIn(-maxD, maxD)
                targetBands[i] = (targetBands[i] + d * w).coerceIn(-eqMaxRange, eqMaxRange)
            }
        }
        val maxBandStep = if (presetSwitchedMidSong) 3.2f else 1.8f
        val finalBands = FloatArray(10)
        if (isMidShift && currentProfile.bands.size == 10) {
            var mean = 0f
            for (i in 0 until 10) {
                val cur = currentProfile.bands[i]
                val blended = invAlpha * cur + alpha * targetBands[i]
                val step = (blended - cur).coerceIn(-maxBandStep, maxBandStep)
                finalBands[i] = (cur + step).coerceIn(-eqMaxRange, eqMaxRange)
                mean += finalBands[i]
            }
            mean /= 10f
            for (i in 0 until 10) {
                val shifted = finalBands[i] - mean
                val guarded = if (i in 4..7 && mean > 0f) {
                    max(shifted, minOf(finalBands[i], -0.5f))
                } else {
                    shifted
                }
                finalBands[i] = ((guarded * 10f).roundToInt() / 10f).coerceIn(-eqMaxRange, eqMaxRange)
            }
        } else {
            for (i in 0 until 10) {
                finalBands[i] = ((targetBands[i] * 10f).roundToInt() / 10f).coerceIn(-eqMaxRange, eqMaxRange)
            }
        }

        val maxPos = finalBands.maxOrNull()?.coerceAtLeast(0f) ?: 0f

        fun smoothValue(cur: Float, tgt: Float): Float =
            if (isMidShift) (((invAlpha * cur + alpha * tgt) * 100f).roundToInt() / 100f) else tgt

        val chosenSpatialEnabled = if (canSpatial) spatialDecision.spatializerEnabled else currentProfile.spatializerEnabled
        val chosenSpatialMode = if (canSpatial) spatialDecision.spatialMode else currentProfile.spatialMode
        val tasteWidthOffset = if (canSpatial && learnedTasteResidual != null && learnedTasteResidual.hasLearnedTaste) {
            learnedTasteResidual.spatialWidthDelta.coerceIn(
                -com.example.data.StudioStorageRepository.TASTE_WIDTH_DELTA_MAX,
                com.example.data.StudioStorageRepository.TASTE_WIDTH_DELTA_MAX
            ) * com.example.data.StudioStorageRepository.TASTE_BLEND_WEIGHT
        } else {
            0f
        }
        val rawSpatialTargetWidth = if (dolbySynergyActive && !dolbyWidthAlreadyRemapped) {
            HardwareDspController.remapDolbyWidth(spatialDecision.spatialWidth)
        } else {
            spatialDecision.spatialWidth
        }
        val chosenSpatialWidth = if (canSpatial) {
            val smoothed = (smoothValue(currentProfile.spatialWidth, rawSpatialTargetWidth) + tasteWidthOffset)
            if (dolbySynergyActive) ((smoothed.coerceIn(0.88f, 1.08f) * 100f).roundToInt() / 100f)
            else smoothed.coerceIn(0.5f, 2.0f)
        } else {
            currentProfile.spatialWidth
        }
        val chosenSpatialDepth = if (canSpatial) smoothValue(currentProfile.spatialDepth, spatialDecision.spatialDepth).coerceIn(0f, 1f) else currentProfile.spatialDepth
        val rawSpatialTargetRoom = if (dolbySynergyActive && !dolbyWidthAlreadyRemapped) {
            HardwareDspController.remapDolbyRoom(spatialDecision.spatialRoomSize)
        } else {
            spatialDecision.spatialRoomSize
        }
        val chosenSpatialRoom = if (canSpatial) {
            val smoothed = smoothValue(currentProfile.spatialRoomSize, rawSpatialTargetRoom)
            if (dolbySynergyActive) ((smoothed.coerceIn(0.04f, 0.12f) * 100f).roundToInt() / 100f)
            else smoothed.coerceIn(0f, 1f)
        } else {
            currentProfile.spatialRoomSize
        }
        val baseDeHarsh = if (canSpatial) smoothValue(currentProfile.spatialDeHarshAmount, spatialDecision.spatialDeHarshAmount).coerceIn(0f, 1f) else currentProfile.spatialDeHarshAmount
        val chosenDeHarsh = when {
            canSpatial && (userPinnedTrebleAir || userPinnedVocalClarity) -> max(baseDeHarsh, 0.66f)
            else -> baseDeHarsh
        }
        val chosenStereoLayout = if (canStereo) spatialDecision.stereoLayoutName else currentProfile.stereoLayoutName

        // Independent [M/S] Imager AI control (0.60x..1.50x, mono sub < 140 Hz) + SelfImprovingAcousticCritic trained separation weights feedback
        val sepWeights = learnedTasteResidual?.trainedSepWeights?.takeIf { it.size >= 5 }
        val vocalWeightDelta = if (sepWeights != null) (sepWeights[0].coerceIn(0.85f, 1.25f) - 1.0f) else 0f
        val subBassWeightDelta = if (sepWeights != null) (sepWeights[1].coerceIn(0.85f, 1.25f) - 1.0f) else 0f
        val bassDrumWeightDelta = if (sepWeights != null) (sepWeights[2].coerceIn(0.85f, 1.25f) - 1.0f) else 0f
        val melodyAirWeightDelta = if (sepWeights != null) {
            (((sepWeights[3].coerceIn(0.85f, 1.25f) + sepWeights[4].coerceIn(0.85f, 1.25f)) * 0.5f) - 1.0f)
        } else {
            0f
        }
        val chosenMsImagerEnabled = if (canMsImager) true else currentProfile.msImagerEnabled
        val rawMsTargetWidth = if (dolbySynergyActive && !dolbyWidthAlreadyRemapped) {
            HardwareDspController.remapDolbyWidth(spatialDecision.recommendedMsWidth)
        } else {
            spatialDecision.recommendedMsWidth
        }
        val chosenMsWidth = if (canMsImager) {
            val smoothed = smoothValue(currentProfile.msImagerWidth, rawMsTargetWidth) + melodyAirWeightDelta * 0.20f
            if (dolbySynergyActive) ((smoothed.coerceIn(0.88f, 1.08f) * 100f).roundToInt() / 100f)
            else smoothed.coerceIn(0.60f, 1.50f)
        } else {
            currentProfile.msImagerWidth
        }
        val baseVocalFocus = if (canMsImager && canStereo) {
            (smoothValue(currentProfile.stereoVocalCenterFocus, spatialDecision.stereoVocalCenterFocus) + vocalWeightDelta * 0.24f)
                .coerceIn(0.4f, 0.95f)
        } else {
            currentProfile.stereoVocalCenterFocus
        }
        val chosenVocalFocus = if (canMsImager && canStereo && userPinnedVocalClarity) max(baseVocalFocus, 0.74f) else baseVocalFocus

        val chosenSubExciterEnabled = if (canSubExciter) balancedDynamics.subExciterEnabled else currentProfile.subExciterEnabled
        val baseSubExciterAmt = if (canSubExciter) {
            (smoothValue(currentProfile.subExciterAmount, balancedDynamics.subExciterAmt) + subBassWeightDelta * 0.22f)
                .coerceIn(0f, 1f)
        } else {
            currentProfile.subExciterAmount
        }
        val pinAdjustedSubExciter = if (canSubExciter && userPinnedBassBoost) baseSubExciterAmt.coerceAtMost(0.54f) else baseSubExciterAmt
        val chosenSubExciterAmt = if (dolbySynergyActive && canSubExciter) {
            ((pinAdjustedSubExciter * 0.65f * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
        } else {
            pinAdjustedSubExciter
        }

        val chosenMultibandEnabled = if (canMultibandGlue) balancedDynamics.multibandGlueEnabled else currentProfile.multibandGlueEnabled
        val rawMultibandAmt = if (canMultibandGlue) smoothValue(currentProfile.multibandGlueAmount, balancedDynamics.multibandGlueAmt).coerceIn(0f, 1f) else currentProfile.multibandGlueAmount
        val chosenMultibandAmt = if (dolbySynergyActive && canMultibandGlue) {
            ((rawMultibandAmt * 0.65f * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
        } else {
            rawMultibandAmt
        }
        val chosenTransientPunchAmt = if (canMultibandGlue) {
            (smoothValue(currentProfile.transientPunchAmount, balancedDynamics.transientPunchAmt) + bassDrumWeightDelta * 0.22f)
                .coerceIn(0f, 1f)
        } else {
            currentProfile.transientPunchAmount
        }

        // Stage 2B: Intelligent True-Peak Limiter AI Controller (DynamicsProcessing.Limiter mastery)
        val limiterAiDecision = PresetLibraryAiIntelligence.evaluateTruePeakLimiterAi(
            songType = liveSongClassification.songType,
            section = liveSongClassification.section,
            masterDsp = chosenMaster,
            effectiveTarget = effectiveTarget,
            outputKind = resolvedKind,
            streamingPlatform = liveSongClassification.streamingPlatform,
            bassEnergy = bassEnergy,
            crestRatio = crestRatio,
            subExciterEnabled = chosenSubExciterEnabled,
            subExciterAmount = chosenSubExciterAmt,
            transientPunchAmount = chosenTransientPunchAmt,
            spatialEnabled = chosenSpatialEnabled,
            spatialWidth = chosenSpatialWidth,
            maxPositiveBandDb = maxPos,
            userPinnedBassBoost = userPinnedBassBoost,
            presetCeilingDb = matchedPresetDecision?.limiterCeilingDb
                ?: pahariMatch?.limiterCeilingDb
                ?: winningCandidate.limiterCeilingDb,
            musicVolumeRatio = StudioAudioRuntime.liveMusicVolumeRatio.value,
            dolbySynergyActive = dolbySynergyActive
        )

        val chosenLimiterEnabled = if (canTruePeakLimiter) {
            limiterAiDecision.truePeakLimiterEnabled
        } else {
            currentProfile.truePeakLimiterEnabled
        }
        val chosenLimiterCeilingDb = if (canTruePeakLimiter) {
            if (isMidShift) {
                (((smoothValue(currentProfile.limiterCeilingDb, limiterAiDecision.limiterCeilingDb)) * 10f).roundToInt() / 10f)
                    .coerceIn(-2.0f, -0.1f)
            } else {
                limiterAiDecision.limiterCeilingDb.coerceIn(-2.0f, -0.1f)
            }
        } else {
            currentProfile.limiterCeilingDb
        }

        // Preamp compensation strictly proportional to max positive EQ boost (-0.25x, clamped -1.2..0.0 dB)
        val computedPreamp = ((-(maxPos * 0.25f)).coerceIn(-1.2f, 0.0f) * 10f).roundToInt() / 10f
        val volRatio = StudioAudioRuntime.liveMusicVolumeRatio.value
        val volGuardedPreamp = if (volRatio > 0.85f) minOf(computedPreamp, -0.6f) else computedPreamp
        val baseClampedPreamp = if (userPinnedBassBoost) {
            minOf(volGuardedPreamp, -0.8f).coerceIn(-1.2f, 0.0f)
        } else {
            volGuardedPreamp.coerceIn(-1.2f, 0.0f)
        }

        // Perceptual loudness-matched fast shift & anti-ducking preamp clamp (<= 0.4 dB drop on fast shifts, ±0.3 dB perceived loudness)
        val (matchedBandList, clampedPreamp) = if (!aiAccessEnabled) {
            currentProfile.bands.takeIf { it.size == 10 }?.let { it to currentProfile.preampDb }
                ?: (finalBands.toList() to baseClampedPreamp)
        } else if (isMidShift && currentProfile.bands.size == 10) {
            matchPerceptualLoudnessAndClampPreamp(
                currentBands = currentProfile.bands,
                targetBands = finalBands.toList(),
                currentPreampDb = currentProfile.preampDb,
                targetPreampDb = baseClampedPreamp,
                rampMs = recommendedRampMs,
                dolbySynergyActive = dolbySynergyActive
            )
        } else {
            finalBands.toList() to baseClampedPreamp
        }

        val chosenLrBalance = if (canLrBalance) {
            smoothValue(currentProfile.lrBalance.coerceIn(-0.06f, 0.06f), spatialDecision.lrMicroBalance).coerceIn(-0.06f, 0.06f)
        } else {
            currentProfile.lrBalance
        }

        // Stage 3B: [FLOW] Dynamic Connect/Disconnect Speaker Positioning + Live % Allocation (strictly gated by canFlowMap)
        val rawFlowDecision = if (canFlowMap) {
            val baseFlow = evaluateFlowSpeakerLayout(
                fft7 = fft7,
                trackFlavor = trackFlavor,
                effectiveTarget = effectiveTarget,
                spatialWidth = chosenSpatialWidth,
                spatialDepth = chosenSpatialDepth,
                vocalFocus = chosenVocalFocus,
                currentProfile = currentProfile,
                isMidShift = isMidShift,
                sensitivity = sensitivity,
                lockedNodes = lockedFlowNodes,
                trackTitle = titleMeta
            )
            if (pahariMatch != null) {
                val mergedPct = baseFlow.speakerNodePercentages.toMutableMap()
                val mergedGains = baseFlow.speakerNodeGains.toMutableMap()
                for ((key, pct) in pahariMatch.flowPercentages) {
                    if (!lockedFlowNodes.contains(key)) {
                        mergedPct[key] = pct
                        mergedGains[key] = ((pct / 100f) * 1.15f).coerceIn(0f, 1.0f)
                    }
                }
                baseFlow.copy(
                    speakerNodePercentages = mergedPct,
                    speakerNodeGains = mergedGains
                )
            } else if (activeAllGenre != null) {
                val agm = activeAllGenre
                val mergedPct = baseFlow.speakerNodePercentages.toMutableMap()
                val mergedGains = baseFlow.speakerNodeGains.toMutableMap()
                for ((key, pct) in agm.flowNodePercentages) {
                    if (!lockedFlowNodes.contains(key)) {
                        val finalPct = if (agm.isExplicitGenreMatch) {
                            pct
                        } else {
                            ((pct * 0.60f) + ((mergedPct[key] ?: pct) * 0.40f)).roundToInt().coerceIn(0, 100)
                        }
                        mergedPct[key] = finalPct
                        mergedGains[key] = ((finalPct / 100f) * 1.15f).coerceIn(0f, 1.0f)
                    }
                }
                baseFlow.copy(
                    speakerNodePercentages = mergedPct,
                    speakerNodeGains = mergedGains
                )
            } else {
                baseFlow
            }
        } else {
            FlowSpeakerDecision(
                speakerPositions = currentProfile.speakerPositions,
                speakerNodeGains = currentProfile.speakerNodeGains,
                customRoute = currentProfile.customRoute,
                speakerNodePercentages = currentProfile.speakerNodePercentages
            )
        }
        val flowDecision = if (dolbySynergyActive && canFlowMap) {
            scaleFlowSurroundForDolbySynergy(rawFlowDecision, lockedFlowNodes)
        } else {
            rawFlowDecision
        }

        val masterAnchor = flowDecision.speakerPositions[SpeakerNode.MASTER.key]
            ?: currentProfile.speakerPositions[SpeakerNode.MASTER.key]
            ?: SpeakerCoordinate(0.50f, 0.50f)
        val rawMasterChoreography = Master360MotionEngine.evaluateAiChoreography(
            trackTitle = titleMeta,
            trackFlavor = trackFlavor,
            fft7 = fft7,
            spectralDelta = spectralDelta,
            isMidShift = isMidShift,
            shiftDelta = shiftDelta,
            effectiveTarget = effectiveTarget,
            anchor = masterAnchor,
            teleportStep = masterTeleportStep,
            nowMs = nowMs,
            lastTeleportMs = lastMasterTeleportMs
        )
        val rawMasterChoreography2 = if (pahariMatch != null) {
            rawMasterChoreography.copy(
                shouldRotate = pahariMatch.recommendedOrbitMode != MasterOrbitMode.STATIC_CENTER,
                effectivePattern = pahariMatch.recommendedOrbitMode,
                recommendedSpeed = pahariMatch.recommendedOrbitSpeed,
                recommendedRadius = pahariMatch.recommendedOrbitRadius
            )
        } else if (activeAllGenre != null) {
            val agm = activeAllGenre
            rawMasterChoreography.copy(
                shouldRotate = agm.recommendedOrbitMode != MasterOrbitMode.STATIC_CENTER,
                effectivePattern = agm.recommendedOrbitMode,
                recommendedSpeed = maxOf(rawMasterChoreography.recommendedSpeed, agm.recommendedOrbitSpeed),
                recommendedRadius = maxOf(rawMasterChoreography.recommendedRadius, agm.recommendedOrbitRadius)
            )
        } else {
            rawMasterChoreography
        }
        val masterChoreography = if (aiAccessEnabled) {
            rawMasterChoreography2
        } else {
            rawMasterChoreography2.copy(
                shouldRotate = false,
                shouldTeleport = false,
                teleportTarget = null
            )
        }
        if (masterChoreography.shouldTeleport) {
            masterTeleportStep++
            lastMasterTeleportMs = nowMs
        }

        val shortTitle = if (titleMeta.length > 22) titleMeta.take(20) + ".." else titleMeta
        val presetSuffix = matchedPresetName?.let { " • $it" } ?: ""
        val profileLabel = "Song IQ: $shortTitle ($trackFlavor)$presetSuffix"
        val srcTag = when {
            pahariMatch != null -> "100M Pahari"
            activeAllGenre != null -> "100M Genre"
            else -> winningSource.label
        }
        val phoneTag = if (spatialDecision.phoneManifold5MActive) " • 5M Phone-360" else ""
        val pahariTag = pahariMatch?.let { " • 100M Pahari ${it.formattedPresetId}" }
            ?: activeAllGenre?.let { " • 100M ${it.genreFamily.displayName} ${it.formattedPresetId}" }
            ?: ""
        val dolbyTag = if (dolbySynergyActive) " • Dolby Atmos Synergy" else ""
        val sectionTag = " • ${liveSongClassification.explanation}"
        val shiftNote = if (sectionTransitionReason.isNotBlank()) " ($sectionTransitionReason)" else ""
        val statusMsg = if (isMidShift) {
            "Mid-Shift [$srcTag] Δ=${String.format(Locale.US, "%.2f", shiftDelta)} (${recommendedRampMs}ms)$sectionTag$shiftNote • ${chosenMaster.label} • ${chosenSpatialMode.label}$phoneTag$pahariTag$dolbyTag • ${String.format(Locale.US, "%.1f", totalSearchMs)} ms"
        } else {
            "4-Stage AI [$srcTag] $trackFlavor (${String.format(Locale.US, "%.0f", winningScore)}pt)$sectionTag • ${chosenMaster.label} • ${chosenSpatialMode.label}$phoneTag$pahariTag$dolbyTag • ${String.format(Locale.US, "%.1f", totalSearchMs)} ms"
        }

        val effectiveAiAllowsPeq = aiAccessEnabled && aiAllowsPeq
        val calibratedPeqBands = if (!effectiveAiAllowsPeq) {
            currentProfile.peqBands.ifEmpty { EqBandHelper.defaultPeqBandsFrom(currentProfile.bands) }
        } else {
            val peqGainCap = if (dolbySynergyActive) 3.5f else 12.0f
            val peqTemplate = if (pahariMatch != null && pahariMatch.peqBands.isNotEmpty()) {
                pahariMatch.peqBands
            } else if (activeAllGenre != null && activeAllGenre.peqBands.isNotEmpty()) {
                activeAllGenre.peqBands
            } else {
                unified1B.peqBands
            }
            val baseAiPeq = if (peqTemplate.isNotEmpty()) {
                val count = minOf(10, peqTemplate.size)
                List(count) { idx ->
                    val tpl = peqTemplate[idx]
                    val bandGain = matchedBandList.getOrElse(idx) { tpl.gainDb }
                    val blendedGain = if (pahariMatch != null) {
                        (((0.65f * tpl.gainDb + 0.35f * bandGain) * 10f).roundToInt() / 10f)
                            .coerceIn(-peqGainCap, peqGainCap)
                    } else {
                        (((0.72f * bandGain + 0.28f * tpl.gainDb) * 10f).roundToInt() / 10f)
                            .coerceIn(-peqGainCap, peqGainCap)
                    }
                    val dynamicQ = when (idx) {
                        0 -> if (bassEnergy >= 1.15f && pahariMatch == null) 0.68f else tpl.q
                        4 -> if (effectiveTarget == AudioTarget.PHONE_SPEAKER || deviceCat1B == DeviceCategory100M.PHONE_SPEAKER) {
                            max(tpl.q, 2.75f)
                        } else {
                            tpl.q
                        }
                        7 -> if (upperMidHarshness >= 1.12f) max(tpl.q, 2.85f) else tpl.q
                        count - 1 -> if (airE >= 1.05f) 0.72f else tpl.q
                        else -> tpl.q
                    }.coerceIn(0.30f, 8.0f)
                    val filterType = when (idx) {
                        0 -> PeqFilterType.LOW_SHELF
                        count - 1 -> PeqFilterType.HIGH_SHELF
                        else -> PeqFilterType.PEAK
                    }
                    val active = when {
                        !tpl.enabled && abs(blendedGain) < 0.25f -> false
                        idx in 1..(count - 2) && abs(blendedGain) < 0.15f -> false
                        else -> true
                    }
                    tpl.copy(
                        gainDb = if (active) blendedGain else 0.0f,
                        q = ((dynamicQ * 100f).roundToInt() / 100f),
                        filterType = filterType,
                        enabled = active
                    )
                }
            } else {
                EqBandHelper.defaultPeqBandsFrom(matchedBandList)
            }
            val strictlyOrderedAiPeq = EqBandHelper.enforceAscendingFrequencies(baseAiPeq)
            EqBandHelper.mergeAiPeqWithLocks(
                currentPeq = currentProfile.peqBands,
                aiPeq = strictlyOrderedAiPeq,
                lockedIndices = lockedPeqBands,
                dolbySynergyActive = dolbySynergyActive
            )
        }
        val calibratedBands15 = if (!aiAccessEnabled && currentProfile.bands15.size == 15) {
            currentProfile.bands15
        } else {
            EqBandHelper.resample10To15(matchedBandList)
        }
        val canSoundSeparation = aiAccessEnabled && aiAllowsSoundSeparation
        val resolvedRecommendedSepMode = if (!canSoundSeparation) {
            currentProfile.resolvedAutoSeparationMode
        } else {
            when {
                matchedPresetDecision != null &&
                    matchedPresetDecision.soundSeparationMode != com.example.model.SoundSeparationMode.AUTO_AI ->
                    matchedPresetDecision.soundSeparationMode
                pahariMatch != null -> com.example.model.SoundSeparationMode.PAHARI_FOLK
                allGenreMatch != null -> allGenreMatch.recommendedSeparationMode
                else -> unified1B.recommendedSeparationMode
            }
        }
        val baseRecommendedSepStrength = when {
            appCategory1B == AbsoluteSoundManifold1B.AppAcousticCategory.PODCAST_SPEECH ||
                liveSongClassification.songType == PresetLibraryAiIntelligence.SongType.SPEECH_PODCAST ||
                allGenreMatch?.genreFamily == AllGenreMusicManifold100M.MusicGenreFamily.PODCAST_GAMING_SPEECH ->
                0.72f
            allGenreMatch?.genreFamily == AllGenreMusicManifold100M.MusicGenreFamily.ACOUSTIC_CLASSICAL_JAZZ ||
                allGenreMatch?.genreFamily == AllGenreMusicManifold100M.MusicGenreFamily.INDIAN_CLASSICAL_GHAZAL ||
                allGenreMatch?.genreFamily == AllGenreMusicManifold100M.MusicGenreFamily.JAZZ_SOUL ||
                allGenreMatch?.genreFamily == AllGenreMusicManifold100M.MusicGenreFamily.LOFI_AMBIENT ||
                liveSongClassification.songType == PresetLibraryAiIntelligence.SongType.CLASSICAL_ORCHESTRAL ||
                liveSongClassification.songType == PresetLibraryAiIntelligence.SongType.JAZZ_BLUES_SOUL ||
                liveSongClassification.songType == PresetLibraryAiIntelligence.SongType.ACOUSTIC_BALLAD_CHILL ->
                (0.95f + melodyAirWeightDelta * 0.20f).coerceIn(0.85f, 1.05f)
            pahariMatch != null ||
                resolvedRecommendedSepMode == com.example.model.SoundSeparationMode.PAHARI_FOLK ||
                resolvedRecommendedSepMode == com.example.model.SoundSeparationMode.ELECTRONIC_EDM ||
                resolvedRecommendedSepMode == com.example.model.SoundSeparationMode.ROCK_LIVE ||
                resolvedRecommendedSepMode == com.example.model.SoundSeparationMode.CINEMA_SPATIAL ->
                (1.18f + melodyAirWeightDelta * 0.25f).coerceIn(1.05f, 1.30f)
            else ->
                (1.12f + melodyAirWeightDelta * 0.25f).coerceIn(1.05f, 1.30f)
        }
        val isBtRoute = effectiveTarget == AudioTarget.BLUETOOTH ||
            resolvedKind == ConnectedOutputKind.BLUETOOTH_SPEAKER ||
            resolvedKind == ConnectedOutputKind.BLUETOOTH_HEADPHONES
        val isVideoOrReelsPkg = appCategory1B == AbsoluteSoundManifold1B.AppAcousticCategory.VIDEO_YOUTUBE ||
            track.packageName.contains("instagram", ignoreCase = true) ||
            track.packageName.contains("tiktok", ignoreCase = true) ||
            track.packageName.contains("snapchat", ignoreCase = true)
        var cappedSepStrength = baseRecommendedSepStrength
        if (effectiveTarget == AudioTarget.PHONE_SPEAKER || resolvedKind == ConnectedOutputKind.PHONE_SPEAKER) {
            cappedSepStrength = cappedSepStrength.coerceAtMost(1.15f)
        }
        if (isBtRoute && isVideoOrReelsPkg) {
            cappedSepStrength = cappedSepStrength.coerceAtMost(1.00f)
        }
        if (dolbySynergyActive) {
            cappedSepStrength = cappedSepStrength.coerceAtMost(0.90f)
        }
        val canSoundSeparationStrength = aiAccessEnabled &&
            aiAllowsSoundSeparation &&
            aiAllowsSoundSeparationStrength &&
            !userOverrodeSoundSeparationStrength
        val targetSepStrength = ((cappedSepStrength.coerceIn(0.65f, 1.30f) * 100f).roundToInt() / 100f)
        val resolvedRecommendedSepStrength = if (canSoundSeparationStrength) {
            val smoothed = smoothValue(currentProfile.soundSeparationStrength, targetSepStrength).coerceIn(0.65f, 1.30f)
            if (dolbySynergyActive) smoothed.coerceAtMost(0.90f) else smoothed
        } else {
            currentProfile.soundSeparationStrength
        }

        return AdaptationResult(
            bands = matchedBandList,
            preampDb = clampedPreamp,
            masterDsp = chosenMaster,
            betaDsp = chosenBeta,
            dspSource = winningSource,
            judgeScore = winningScore,
            matchedPresetTitle = matchedPresetName,
            msImagerEnabled = chosenMsImagerEnabled,
            msImagerWidth = chosenMsWidth,
            subExciterEnabled = chosenSubExciterEnabled,
            subExciterAmt = chosenSubExciterAmt,
            multibandGlueEnabled = chosenMultibandEnabled,
            multibandGlueAmt = chosenMultibandAmt,
            transientPunchAmt = chosenTransientPunchAmt,
            truePeakLimiterEnabled = chosenLimiterEnabled,
            limiterCeilingDb = chosenLimiterCeilingDb,
            lrBalance = chosenLrBalance,
            bassBoost = resolvedBassBoost,
            vocalClarity = resolvedVocalClarity,
            trebleAir = resolvedTrebleAir,
            speakerProtection = resolvedSpeakerProtection,
            stereoLayoutName = chosenStereoLayout,
            stereoVocalCenterFocus = chosenVocalFocus,
            subMonoCutoffHz = spatialDecision.subMonoCutoffHz.coerceIn(120, 140),
            spatialDeHarshAmount = chosenDeHarsh,
            spatializerEnabled = chosenSpatialEnabled,
            spatialMode = chosenSpatialMode,
            spatialWidth = chosenSpatialWidth,
            spatialDepth = chosenSpatialDepth,
            spatialRoomSize = chosenSpatialRoom,
            spatialJudgeScore = spatialDecision.spatialScore,
            spatialJudgeSummary = spatialDecision.summary,
            speakerPositions = flowDecision.speakerPositions,
            speakerNodeGains = flowDecision.speakerNodeGains,
            customRoute = flowDecision.customRoute,
            speakerNodePercentages = flowDecision.speakerNodePercentages,
            microHaasDelayMs = spatialDecision.microHaasDelayMs,
            phoneManifold5MActive = spatialDecision.phoneManifold5MActive,
            phoneManifold5MPresetId = spatialDecision.phoneManifold5MPresetId,
            phoneManifold5MSummary = spatialDecision.phoneManifold5MSummary,
            masterChoreography = masterChoreography,
            estimatedBpm = estimatedBpm,
            liveRmsEnergy = liveRmsEnergy,
            recommendedRampMs = recommendedRampMs,
            dolbySynergyActive = dolbySynergyActive,
            bands15 = calibratedBands15,
            peqBands = calibratedPeqBands,
            presetId1B = unified1B.presetId1B,
            recommendedOrbitMode1B = pahariMatch?.recommendedOrbitMode
                ?: allGenreMatch?.recommendedOrbitMode
                ?: unified1B.recommendedOrbitMode,
            pahariSubGenre = pahariMatch?.subGenre,
            pahariPresetId100M = pahariMatch?.presetId100M,
            allGenreFamily = allGenreMatch?.genreFamily,
            allGenrePresetId100M = allGenreMatch?.presetId100M,
            recommendedSeparationMode = resolvedRecommendedSepMode,
            recommendedSeparationStrength = resolvedRecommendedSepStrength,
            matchedPresetId = matchedPresetDecision?.id ?: fallbackCatalogPresetId,
            detectedSongType = liveSongClassification.songType,
            detectedSection = liveSongClassification.section,
            sectionTransitionReason = sectionTransitionReason,
            profileLabel = profileLabel,
            statusMessage = statusMsg,
            searchTimeMs = totalSearchMs
        )
    }

    private fun scaleFlowSurroundForDolbySynergy(
        decision: FlowSpeakerDecision,
        lockedNodes: Set<String>
    ): FlowSpeakerDecision {
        val surroundKeys = setOf(
            SpeakerNode.SL.key,
            SpeakerNode.SR.key,
            SpeakerNode.BL.key,
            SpeakerNode.BR.key,
            SpeakerNode.LR.key,
            SpeakerNode.RL.key
        )
        val scaledPct = decision.speakerNodePercentages.toMutableMap()
        val scaledGains = decision.speakerNodeGains.toMutableMap()
        for (key in surroundKeys) {
            if (lockedNodes.contains(key)) continue
            val curPct = scaledPct[key] ?: continue
            if (curPct > 0) {
                val nextPct = (curPct * 0.65f).roundToInt().coerceIn(18, 58)
                scaledPct[key] = nextPct
                scaledGains[key] = ((nextPct / 100f) * 1.15f).coerceIn(0f, 1.0f)
            }
        }
        return decision.copy(
            speakerNodePercentages = scaledPct,
            speakerNodeGains = scaledGains
        )
    }

    /**
     * Scores ALL 236 visible built-in presets (25 Industry/Master/1M Stereo + 211 World Genres)
     * PLUS all custom User Presets using unified acoustic, tempo, section, output-target, and
     * semantic metadata intelligence so AI actively uses the entire 236-preset library and
     * transitions smoothly mid-song.
     */
    fun scoreCatalogAndUserPresets(
        fft7: FloatArray = FloatArray(7) { 1.0f },
        eqTargetBands: FloatArray? = null,
        trackTitle: String,
        trackFlavor: String,
        effectiveTarget: AudioTarget,
        classifiedMaster: MasterDspMode = MasterDspMode.STUDIO_GLUE,
        vocalEnergy: Float = 1.0f,
        bassEnergy: Float = 1.0f,
        highEnergy: Float = 1.0f,
        meanEnergy: Float = 1.0f,
        crestRatio: Float = 1.15f,
        upperMidHarshness: Float = 0.9f,
        isMidShift: Boolean = false,
        spectralDelta: FloatArray? = null,
        userPresets: List<StudioPreset> = emptyList(),
        hiddenBuiltInPresetIds: Set<String> = emptySet(),
        outputKind: ConnectedOutputKind? = null,
        packageName: String = "",
        estimatedBpm: Float = latestEstimatedBpm,
        precomputedClassification: PresetLibraryAiIntelligence.SongClassification? = null
    ): Pair<StudioPreset, Float>? {
        val resolvedKind = resolveOutputKind(effectiveTarget, outputKind)
        val safeFft = sanitizeFft(fft7)
        val subE = safeFft[0]
        val bassE = safeFft[1]
        val lmidE = safeFft[2]
        val midE = safeFft[3]
        val hmidE = safeFft[4]
        val presE = safeFft[5]
        val airE = safeFft[6]

        val cleanTitle = stripYoutubeBoilerplate(trackTitle)
        val lowerTitle = trackTitle.lowercase()
        val isPhoneSpeaker = effectiveTarget == AudioTarget.PHONE_SPEAKER || resolvedKind == ConnectedOutputKind.PHONE_SPEAKER
        val isBtSpeaker = resolvedKind == ConnectedOutputKind.BLUETOOTH_SPEAKER
        val isUsbDac = resolvedKind == ConnectedOutputKind.USB_DAC
        val bassSurge = if (spectralDelta != null && spectralDelta.size >= 2) (spectralDelta[0] + spectralDelta[1]) * 0.5f else 0f
        val airSurge = if (spectralDelta != null && spectralDelta.size >= 7) (spectralDelta[5] + spectralDelta[6]) * 0.5f else 0f
        val onsetFlux = latestOnsetFlux

        // Live Audio Spectrum Feature Ratios (works for regional, Hindi, instrumental, or untitled tracks)
        val totalE = (subE + bassE + lmidE + midE + hmidE + presE + airE).coerceAtLeast(0.35f)
        val subBassRatio = (subE + bassE) / totalE // 31–125 Hz share
        val vocalPresenceRatio = (midE + hmidE + presE) / totalE // 1–4 kHz vocal presence share
        val highAirRatio = (presE + airE) / totalE // 8–16 kHz high-air share
        val computedBassE = (subE + bassE) * 0.5f
        val computedVocalE = (midE + hmidE + presE) / 3f
        val computedHighE = (presE + airE) * 0.5f
        val effBassEnergy = max(bassEnergy, computedBassE)
        val effVocalEnergy = max(vocalEnergy, computedVocalE)
        val effHighEnergy = max(highEnergy, computedHighE)

        val hasExplicitSpeechOrVocalKeyword = RX_EXPLICIT_SPEECH_VOCAL.containsMatchIn(cleanTitle)

        // 4 Live Acoustic Regimes from live FFT + onset flux:
        // 1. Strong Bass / Beat Drop (high 31–125 Hz + onset flux)
        val isStrongBassOrBeatDrop = effBassEnergy >= 1.18f ||
            subE >= 1.22f ||
            subBassRatio >= 0.33f ||
            (effBassEnergy >= 1.02f && (onsetFlux >= 0.18f || bassSurge >= 0.18f))

        // 2. Pure Speech / Podcast / Acoustic Solo (low sub-bass, dominant 1–3 kHz, low beat flux)
        val isPureSpeechOrAcousticSolo = !isStrongBassOrBeatDrop &&
            effBassEnergy < 0.75f &&
            subE < 0.70f &&
            subBassRatio < 0.24f &&
            (midE + hmidE) * 0.5f > effBassEnergy * 1.35f &&
            onsetFlux < 0.20f

        // 3. Wide / Cinematic / Orchestral
        val isWideCinematicOrOrchestral = !isStrongBassOrBeatDrop &&
            !isPureSpeechOrAcousticSolo &&
            (highAirRatio >= 0.315f || airE >= 1.16f) &&
            (lmidE + midE) * 0.5f >= 0.88f

        // 4. Balanced Pop / Modern Mix (vocals + beat)
        val isBalancedPopOrModernMix = !isPureSpeechOrAcousticSolo &&
            !isStrongBassOrBeatDrop &&
            effBassEnergy in 0.72f..1.25f &&
            effVocalEnergy >= 0.72f

        fun spectralCurveFitBonus(bands: List<Float>): Float {
            if (eqTargetBands == null || bands.size < 10) return 0f
            var diffSum = 0f
            for (i in 0 until 10) {
                diffSum += abs(bands[i] - eqTargetBands[i])
            }
            val mae = diffSum / 10f
            return (6.0f - mae * 0.9f).coerceIn(-2.0f, 6.0f)
        }

        var bestPreset: StudioPreset? = null
        var bestScore = -1f

        // 1. Score ALL User Presets cleanly via keywords, live spectrum match & spectral contour fit
        for (up in userPresets) {
            var s = 74.0f + spectralCurveFitBonus(up.bands)
            val upTokens = (up.title + " " + up.subtitle).lowercase()
                .split(RX_NON_ALNUM_SPLIT)
                .filter { it.length > 3 && it !in USER_PRESET_STOPWORDS }
            val hitCount = if (cleanTitle.isNotBlank()) upTokens.count { cleanTitle.contains(it) } else 0
            if (hitCount > 0) {
                s += (21.0f + (hitCount - 1) * 5.0f).coerceAtMost(32.0f)
            }
            if (up.masterDsp == classifiedMaster) {
                s += 4.5f
            }
            if (isStrongBassOrBeatDrop && up.masterDsp == MasterDspMode.CLUB_PUNCH) {
                s += 5.5f
            } else if (isStrongBassOrBeatDrop && up.masterDsp == MasterDspMode.VOCAL_CLARITY) {
                s -= 12.0f
            }
            if (!isPureSpeechOrAcousticSolo && !hasExplicitSpeechOrVocalKeyword && up.masterDsp == MasterDspMode.VOCAL_CLARITY) {
                s -= 10.0f
            }
            if (s > bestScore) {
                bestScore = s
                bestPreset = up
            }
        }

        val songClassification = precomputedClassification ?: PresetLibraryAiIntelligence.classifySongAndSection(
            fft7 = safeFft,
            cleanTitle = cleanTitle,
            packageName = packageName,
            estimatedBpm = estimatedBpm,
            onsetFlux = onsetFlux,
            meanEnergy = meanEnergy,
            crestRatio = crestRatio,
            spectralDelta = spectralDelta,
            songAvgEnergy = sectionDirector.getSongAvgEnergy()
        )
        val currentActivePresetId = sectionDirector.getActivePresetId()
        val primarySongPresetId = sectionDirector.getPrimarySongPresetId()

        // 2. Score EVERY SINGLE ONE of ALL 236 Built-In Presets (25 Flagship + 211 World Genres)
        for (bp in IndustryPresetCatalog.builtInPresets) {
            if (bp.id == "auto" || hiddenBuiltInPresetIds.contains(bp.id)) continue
            val indexed = PresetLibraryAiIntelligence.indexedById[bp.id]
            var s = 72.0f + spectralCurveFitBonus(bp.bands) * 0.75f

            when (bp.id) {
                "atmos_3d" -> {
                    if (RX_PRESET_ATMOS_3D.containsMatchIn(cleanTitle)) s += 21.0f
                    if (trackFlavor == "Synth Horizon" && subE >= 1.15f && airE >= 1.10f) s += 14.5f
                    else if (trackFlavor == "Symphonic 3D" && airE >= 1.20f) s += 11.5f
                    if (isBalancedPopOrModernMix && airE >= 1.02f && subE >= 0.90f) {
                        s += 14.5f + ((airE - 0.95f).coerceIn(0f, 0.6f) * 4.5f)
                    }
                }
                "harman_2020" -> {
                    if (RX_PRESET_HARMAN.containsMatchIn(cleanTitle)) s += 19.0f
                    if (trackFlavor == "Dynamic Harmonization" && meanEnergy >= 0.65f && abs(effBassEnergy - effHighEnergy) < 0.25f) s += 12.0f
                    if (effectiveTarget == AudioTarget.BLUETOOTH && crestRatio in 1.0f..1.25f && trackFlavor == "Smooth Groove") s += 7.0f
                    if (isBalancedPopOrModernMix && abs(effBassEnergy - effHighEnergy) < 0.22f) {
                        s += 14.2f
                    }
                    if (isUsbDac && !isStrongBassOrBeatDrop) {
                        s += 4.5f
                    }
                }
                "psycho_bass" -> {
                    if (RX_PRESET_PSYCHO_BASS.containsMatchIn(cleanTitle)) s += 19.5f
                    if (isStrongBassOrBeatDrop && subE >= bassE + 0.06f) {
                        s += 16.2f + ((subE - 1.15f).coerceIn(0f, 0.85f) * 6.0f)
                    } else if (subE > 1.38f && bassE > 1.15f) {
                        s += 13.5f
                    }
                }
                "boult_q60" -> {
                    if (RX_PRESET_BOULT_Q60.containsMatchIn(cleanTitle)) s += 20.0f
                    if (isStrongBassOrBeatDrop && bassE >= subE - 0.04f && effBassEnergy >= 1.35f) {
                        s += 15.8f + (if (effectiveTarget == AudioTarget.BLUETOOTH) 2.5f else 0f) + ((bassE - 1.2f).coerceIn(0f, 0.8f) * 4.5f)
                    } else if (effectiveTarget == AudioTarget.BLUETOOTH && bassE > 1.35f) {
                        s += 12.5f
                    }
                    if (isBtSpeaker && !isPureSpeechOrAcousticSolo) {
                        s += 4.5f
                    }
                }
                "vocal_speech" -> {
                    if (RX_PRESET_VOCAL_SPEECH.containsMatchIn(cleanTitle)) s += 21.0f
                    if (isPureSpeechOrAcousticSolo && effVocalEnergy > effBassEnergy * 1.35f) {
                        s += 17.5f
                    } else if (!hasExplicitSpeechOrVocalKeyword) {
                        s -= if (isStrongBassOrBeatDrop) 16.0f else 11.0f
                    }
                }
                "fps_esports" -> {
                    if (RX_PRESET_FPS_ESPORTS.containsMatchIn(cleanTitle)) s += 23.0f
                    if (trackFlavor == "FPS Esports" || songClassification.songType == PresetLibraryAiIntelligence.SongType.GAMING_ESPORTS) s += 19.0f
                    if (effHighEnergy > effBassEnergy * 1.32f && subE < 0.65f && isPureSpeechOrAcousticSolo) s += 8.0f
                    if (isStrongBassOrBeatDrop) s -= 12.0f
                }
                "cinema_3d" -> {
                    if (RX_PRESET_CINEMA_3D.containsMatchIn(cleanTitle)) s += 19.0f
                    if (trackFlavor == "Symphonic 3D" && effBassEnergy >= 1.15f && crestRatio >= 1.18f) s += 15.5f
                    else if (isWideCinematicOrOrchestral && effBassEnergy >= 1.05f) s += 14.5f
                }
                "pahari_folk_nati" -> {
                    if (indexed != null) {
                        s += PresetLibraryAiIntelligence.computeWorldAndUnifiedPresetBonus(
                            indexed = indexed,
                            fft7 = safeFft,
                            eqTargetBands = eqTargetBands,
                            cleanTitle = cleanTitle,
                            classification = songClassification,
                            effectiveTarget = effectiveTarget,
                            outputKind = resolvedKind,
                            estimatedBpm = estimatedBpm,
                            onsetFlux = onsetFlux,
                            isMidShift = isMidShift,
                            currentActivePresetId = currentActivePresetId,
                            primarySongPresetId = primarySongPresetId
                        )
                    }
                }
                "electronic_edm_stage", "hiphop_trap_808", "rock_live_stage", "acoustic_vocal_intimate" -> {
                    if (indexed != null) {
                        val unified = PresetLibraryAiIntelligence.computeWorldAndUnifiedPresetBonus(
                            indexed = indexed,
                            fft7 = safeFft,
                            eqTargetBands = eqTargetBands,
                            cleanTitle = cleanTitle,
                            classification = songClassification,
                            effectiveTarget = effectiveTarget,
                            outputKind = resolvedKind,
                            estimatedBpm = estimatedBpm,
                            onsetFlux = onsetFlux,
                            isMidShift = isMidShift,
                            currentActivePresetId = currentActivePresetId,
                            primarySongPresetId = primarySongPresetId
                        )
                        // On untagged pure speech or extreme club drops, keep classic flagship priority clear
                        val cap = if (!songClassification.hasExplicitGenreSignal && (isPureSpeechOrAcousticSolo || isStrongBassOrBeatDrop)) {
                            12.0f
                        } else {
                            32.0f
                        }
                        s += unified.coerceAtMost(cap)
                    }
                }
                "flat_ref" -> {
                    if (RX_PRESET_FLAT_REF.containsMatchIn(cleanTitle)) s += 21.0f
                    if (classifiedMaster == MasterDspMode.REFERENCE_LINEAR) s += 16.0f
                    if (effectiveTarget == AudioTarget.WIRED_USB && abs(effBassEnergy - effVocalEnergy) < 0.12f && abs(effVocalEnergy - effHighEnergy) < 0.12f) s += 14.0f
                }
                "master_glue" -> {
                    if (RX_PRESET_MASTER_GLUE.containsMatchIn(cleanTitle)) s += 19.0f
                    if (isBalancedPopOrModernMix) {
                        s += 15.6f + (if (effBassEnergy >= 0.85f && effVocalEnergy >= 0.82f) 2.5f else 0f) + (if (isUsbDac) 3.5f else 0f)
                    } else if (classifiedMaster == MasterDspMode.STUDIO_GLUE && crestRatio in 1.0f..1.30f) {
                        s += 13.5f
                    }
                }
                "master_club" -> {
                    if (RX_PRESET_MASTER_CLUB.containsMatchIn(cleanTitle)) s += 19.5f
                    if (isStrongBassOrBeatDrop) {
                        s += 17.8f +
                            ((effBassEnergy - 1.05f).coerceIn(0f, 0.85f) * 5.5f) +
                            (onsetFlux.coerceIn(0f, 0.6f) * 5.0f) +
                            (if (isMidShift && bassSurge >= 0.18f) 3.0f else 0f)
                    } else if (classifiedMaster == MasterDspMode.CLUB_PUNCH) {
                        s += 14.5f
                    }
                }
                "master_hall" -> {
                    if (RX_PRESET_MASTER_HALL.containsMatchIn(cleanTitle)) s += 20.0f
                    if ((trackFlavor == "Symphonic 3D" || classifiedMaster == MasterDspMode.CONCERT_HALL_3D) && airSurge >= 0.22f) s += 15.5f
                    else if (isWideCinematicOrOrchestral && airE >= 1.12f) {
                        s += 15.8f + ((airE - 1.05f).coerceIn(0f, 0.7f) * 4.5f)
                    } else if (classifiedMaster == MasterDspMode.CONCERT_HALL_3D && lmidE >= 0.95f && airE >= 1.10f) {
                        s += 12.5f
                    }
                }
                "master_vocal" -> {
                    if (RX_PRESET_MASTER_VOCAL.containsMatchIn(cleanTitle)) s += 20.0f
                    if (isPureSpeechOrAcousticSolo && effVocalEnergy >= 0.98f && !RX_PODCAST_INTERVIEW.containsMatchIn(cleanTitle)) {
                        s += 17.5f
                    } else if (trackFlavor == "Crystal Acoustic" && !isStrongBassOrBeatDrop && effBassEnergy < 0.82f && effVocalEnergy >= 1.0f && !RX_PODCAST_INTERVIEW.containsMatchIn(cleanTitle)) {
                        s += 14.5f
                    } else if (!hasExplicitSpeechOrVocalKeyword) {
                        // Never allow Master: Vocal Clarity to win by default on bass/beat/pop tracks
                        s -= if (isStrongBassOrBeatDrop) 16.0f else 11.5f
                    }
                }
                "master_cinema" -> {
                    if (RX_PRESET_MASTER_CINEMA.containsMatchIn(cleanTitle)) s += 20.0f
                    if (trackFlavor == "Symphonic 3D" && isMidShift && (bassSurge > 0.2f || airSurge > 0.2f)) s += 16.0f
                    else if (isWideCinematicOrOrchestral && effBassEnergy in 0.95f..1.25f) s += 15.2f
                    else if (classifiedMaster == MasterDspMode.CINEMA_SURROUND && meanEnergy < 1.15f) s += 13.5f
                }
                "master_latenight" -> {
                    val isDropOrBuild = isStrongBassOrBeatDrop ||
                        bassSurge >= 0.14f ||
                        songClassification.section == PresetLibraryAiIntelligence.SongSection.CHORUS_DROP ||
                        RX_MASTER_CLUB_PUNCH.containsMatchIn(cleanTitle)
                    if (RX_PRESET_MASTER_LATENIGHT.containsMatchIn(cleanTitle) && !isDropOrBuild) s += 21.0f
                    if (!isDropOrBuild && (meanEnergy < 0.52f || classifiedMaster == MasterDspMode.LATE_NIGHT_LOUDNESS)) s += 17.5f
                    if (isMidShift && songClassification.section == PresetLibraryAiIntelligence.SongSection.QUIET_BRIDGE) s += 6.5f
                }
                "stereo_1m_holographic" -> {
                    if (RX_PRESET_STEREO_HOLOGRAPHIC.containsMatchIn(cleanTitle)) s += 20.0f
                    if (trackFlavor == "Synth Horizon" && airE >= 1.15f && effBassEnergy in 0.75f..1.25f) s += 15.5f
                    else if (isWideCinematicOrOrchestral && highAirRatio >= 0.32f) s += 15.2f
                }
                "stereo_1m_vocal_anchor" -> {
                    if (RX_PRESET_STEREO_VOCAL_ANCHOR.containsMatchIn(cleanTitle)) s += 20.0f
                    if (isBalancedPopOrModernMix && vocalPresenceRatio >= 0.44f && effBassEnergy in 0.75f..1.12f) {
                        s += 15.8f + ((vocalPresenceRatio - 0.42f).coerceIn(0f, 0.15f) * 18.0f)
                    } else if (trackFlavor == "Modern Vocal" && effVocalEnergy >= 0.95f && !isStrongBassOrBeatDrop) {
                        s += 14.5f
                    }
                }
                "stereo_1m_binaural_velour" -> {
                    if (RX_PRESET_STEREO_VELOUR.containsMatchIn(cleanTitle)) s += 20.0f
                    if (trackFlavor == "Smooth Groove" && upperMidHarshness <= 1.02f) s += 15.0f
                }
                "stereo_1m_xtc_speaker" -> {
                    if (RX_PRESET_STEREO_XTC.containsMatchIn(cleanTitle)) s += 19.5f
                    if (isPhoneSpeaker && isBalancedPopOrModernMix && abs(effBassEnergy - effVocalEnergy) < 0.12f) s += 5.5f
                }
                "stereo_1m_club_sub" -> {
                    if (RX_PRESET_STEREO_CLUB_SUB.containsMatchIn(cleanTitle)) s += 20.0f
                    if (isStrongBassOrBeatDrop && subE >= 1.25f && airE >= 1.15f) {
                        s += 16.4f + ((subE + airE - 2.3f).coerceIn(0f, 1.0f) * 5.0f)
                    } else if (subE >= 1.30f && airE >= 1.20f) {
                        s += 12.5f
                    }
                }
                "stereo_1m_analog_wide" -> {
                    if (RX_PRESET_STEREO_ANALOG.containsMatchIn(cleanTitle)) s += 20.0f
                    if (trackFlavor == "Rock Dynamics" && (lmidE + midE) * 0.5f >= 0.92f) s += 15.5f
                }
                else -> {
                    // ALL 211 World Genre Presets (Earth Sound Library):
                    // Scored via unified 7-band acoustic fingerprint, 10-band contour cosine similarity,
                    // 14 song types, 8 live musical sections, BPM/flux fit, output target, and rich genre/artist tokens!
                    if (indexed != null) {
                        val unifiedBonus = PresetLibraryAiIntelligence.computeWorldAndUnifiedPresetBonus(
                            indexed = indexed,
                            fft7 = safeFft,
                            eqTargetBands = eqTargetBands,
                            cleanTitle = cleanTitle,
                            classification = songClassification,
                            effectiveTarget = effectiveTarget,
                            outputKind = resolvedKind,
                            estimatedBpm = estimatedBpm,
                            onsetFlux = onsetFlux,
                            isMidShift = isMidShift,
                            currentActivePresetId = currentActivePresetId,
                            primarySongPresetId = primarySongPresetId
                        )
                        // When a track has no genre/artist metadata AND is in an unambiguous extreme regime
                        // (pure solo voice or generic heavy bass drop), keep flagship vocal/club presets decisive;
                        // in ALL other cases (explicit genre/artist OR acoustic sub-genre match OR mid-song section),
                        // all 211 World Genre presets compete at full power!
                        val adjustedBonus = if (!songClassification.hasExplicitGenreSignal &&
                            (isPureSpeechOrAcousticSolo || isStrongBassOrBeatDrop)
                        ) {
                            unifiedBonus.coerceAtMost(13.5f)
                        } else {
                            unifiedBonus
                        }
                        s += adjustedBonus
                    }
                }
            }

            // Section alignment & exact-title specificity for the 20 classic flagship presets too
            if (indexed != null && indexed.isFlagship && bp.id !in setOf(
                    "pahari_folk_nati", "electronic_edm_stage", "hiphop_trap_808", "rock_live_stage", "acoustic_vocal_intimate"
                )
            ) {
                if (cleanTitle.isNotBlank() && cleanTitle.contains(indexed.titleLower)) {
                    s += 14.0f
                }
                val secWeight = indexed.sectionWeights[songClassification.section.ordinal]
                s += (secWeight - 0.50f) * (if (isMidShift) 5.5f else 2.2f)
            }

            if (s > bestScore) {
                bestScore = s
                bestPreset = bp
            }
        }

        return bestPreset?.let { it to bestScore.coerceIn(0f, 100f) }
    }

    /**
     * Builds the calibrated Industry DSP contender (M/S Imager mono <140 Hz, Sub-Bass Exciter,
     * Multiband Glue/Punch, True-Peak Limiter -0.5 dBTP) for AI #2 arbitration.
     */
    private fun buildIndustryDspCandidate(
        flavor: String,
        target: AudioTarget,
        vocalEnergy: Float,
        bassEnergy: Float
    ): CentroidBankEngine.DspBankMatch {
        val (master, beta) = when (flavor) {
            "Sub-Bass Punch" -> MasterDspMode.CLUB_PUNCH to BetaDspMode.DYNAMIC_PHASE_BASS
            "Synth Horizon" -> MasterDspMode.CONCERT_HALL_3D to BetaDspMode.MICRO_HAAS_360
            "Rock Dynamics" -> MasterDspMode.STUDIO_GLUE to BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH
            "Smooth Groove" -> MasterDspMode.STUDIO_GLUE to BetaDspMode.ANALOG_TUBE_WARMTH
            "Crystal Acoustic" -> {
                if (bassEnergy >= 1.15f) MasterDspMode.CLUB_PUNCH to BetaDspMode.DYNAMIC_PHASE_BASS
                else MasterDspMode.VOCAL_CLARITY to BetaDspMode.VOCAL_AIR_EXCITER
            }
            "Symphonic 3D" -> MasterDspMode.CINEMA_SURROUND to BetaDspMode.BINAURAL_HRTF_3D
            "FPS Esports" -> MasterDspMode.VOCAL_CLARITY to BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH
            "Modern Vocal" -> {
                when {
                    bassEnergy >= 1.18f -> MasterDspMode.CLUB_PUNCH to BetaDspMode.DYNAMIC_PHASE_BASS
                    bassEnergy >= 0.78f -> MasterDspMode.STUDIO_GLUE to BetaDspMode.BINAURAL_HRTF_3D
                    else -> MasterDspMode.VOCAL_CLARITY to BetaDspMode.VOCAL_AIR_EXCITER
                }
            }
            else -> {
                if (bassEnergy >= 1.18f) MasterDspMode.CLUB_PUNCH to BetaDspMode.DYNAMIC_PHASE_BASS
                else MasterDspMode.STUDIO_GLUE to BetaDspMode.BINAURAL_HRTF_3D
            }
        }
        val width = when (target) {
            AudioTarget.PHONE_SPEAKER -> 1.08f
            AudioTarget.BLUETOOTH -> 1.24f
            else -> 1.16f
        }
        val exciter = if (target == AudioTarget.PHONE_SPEAKER) 0.64f else (0.48f + (1.1f - bassEnergy).coerceIn(0f, 0.24f))
        val glue = if (vocalEnergy > 1.0f) 0.44f else 0.52f
        val punch = if (flavor == "Rock Dynamics" || flavor == "Sub-Bass Punch" || flavor == "FPS Esports" || bassEnergy >= 1.18f) 0.64f else 0.48f
        val pre = if (bassEnergy > 1.3f) -1.2f else -0.7f

        return CentroidBankEngine.DspBankMatch(
            masterDsp = master,
            betaDsp = beta,
            msImagerWidth = width.coerceIn(0.5f, 2.0f),
            subExciterAmt = exciter.coerceIn(0f, 1f),
            multibandGlueAmt = glue.coerceIn(0f, 1f),
            transientPunchAmt = punch.coerceIn(0f, 1f),
            limiterCeilingDb = -0.5f,
            preampDb = pre.coerceIn(-2.0f, 0.0f),
            vocalAirAmt = 0.58f,
            recordIndex = -1,
            acousticDistanceSq = 120,
            searchTimeMs = 0f
        )
    }

    /**
     * AI #2 Deterministic Quality Scoring Function (0..100 pts) balancing acoustic fit,
     * headroom/loudness preservation, vocal clarity, bass tightness, and transient crest match.
     */
    private fun scoreCandidate(
        candidate: CentroidBankEngine.DspBankMatch,
        isIndustry: Boolean,
        trackFlavor: String,
        vocalEnergy: Float,
        bassEnergy: Float,
        crestRatio: Float,
        effectiveTarget: AudioTarget
    ): Float {
        var score = 70.0f

        if (!isIndustry) {
            val fitBonus = (18.0f - (candidate.acousticDistanceSq / 240.0f)).coerceIn(0f, 18.0f)
            score += fitBonus
        } else {
            score += 11.5f
        }

        if (((trackFlavor == "Sub-Bass Punch" || bassEnergy >= 1.18f) && candidate.masterDsp == MasterDspMode.CLUB_PUNCH) ||
            ((trackFlavor == "Crystal Acoustic" || trackFlavor == "FPS Esports") && bassEnergy < 0.82f && candidate.masterDsp == MasterDspMode.VOCAL_CLARITY) ||
            (trackFlavor == "Symphonic 3D" && (candidate.masterDsp == MasterDspMode.CINEMA_SURROUND || candidate.masterDsp == MasterDspMode.CONCERT_HALL_3D)) ||
            ((trackFlavor == "Rock Dynamics" || (bassEnergy in 0.80f..1.18f && vocalEnergy >= 0.80f)) && candidate.masterDsp == MasterDspMode.STUDIO_GLUE)
        ) {
            score += 6.0f
        }

        if (bassEnergy >= 0.95f && candidate.masterDsp == MasterDspMode.VOCAL_CLARITY) {
            score -= 8.0f
        }
        if (crestRatio > 1.35f && candidate.transientPunchAmt >= 0.50f) score += 3.5f
        if (vocalEnergy > bassEnergy * 1.15f && candidate.subExciterAmt > 0.72f) score -= 4.5f
        if (candidate.limiterCeilingDb in -0.8f..-0.3f) score += 2.0f
        if (candidate.preampDb in -1.6f..-0.2f) score += 2.0f

        return score.coerceIn(0f, 100f)
    }

    private fun sanitizeFftInto(raw: FloatArray, out: FloatArray): FloatArray {
        for (i in 0 until 7) {
            val v = if (i < raw.size && raw[i].isFinite()) raw[i] else 0.5f
            out[i] = v.coerceIn(0f, 3.0f)
        }
        return out
    }

    private fun sanitizeFft(raw: FloatArray): FloatArray =
        sanitizeFftInto(raw, FloatArray(7))

    fun classifyTrackFlavor(title: String): String {
        val l = stripYoutubeBoilerplate(title)
        if (l.isBlank() || l == "live acoustic stream") return "Dynamic Harmonization"
        return when {
            FLAVOR_FPS_REGEX.containsMatchIn(l) -> "FPS Esports"
            FLAVOR_BASS_REGEX.containsMatchIn(l) -> "Sub-Bass Punch"
            FLAVOR_SYNTH_REGEX.containsMatchIn(l) -> "Synth Horizon"
            FLAVOR_ROCK_REGEX.containsMatchIn(l) -> "Rock Dynamics"
            FLAVOR_GROOVE_REGEX.containsMatchIn(l) -> "Smooth Groove"
            FLAVOR_ACOUSTIC_REGEX.containsMatchIn(l) -> "Crystal Acoustic"
            FLAVOR_SYMPHONIC_REGEX.containsMatchIn(l) -> "Symphonic 3D"
            FLAVOR_POP_REGEX.containsMatchIn(l) -> "Modern Vocal"
            else -> "Dynamic Harmonization"
        }
    }

    fun defaultEnvelopeForTrack(track: MediaTrackInfo): FloatArray {
        return when (classifyTrackFlavor(track.displayTitle)) {
            "Sub-Bass Punch" -> floatArrayOf(1.7f, 1.5f, 0.7f, 0.6f, 0.8f, 1.1f, 1.2f)
            "Synth Horizon" -> floatArrayOf(1.5f, 1.4f, 0.8f, 0.7f, 1.0f, 1.2f, 1.4f)
            "Rock Dynamics" -> floatArrayOf(1.0f, 1.3f, 1.2f, 1.0f, 1.1f, 1.1f, 0.9f)
            "Smooth Groove" -> floatArrayOf(1.2f, 1.1f, 1.0f, 1.0f, 0.9f, 0.9f, 0.8f)
            "Crystal Acoustic" -> floatArrayOf(0.5f, 0.7f, 0.9f, 1.2f, 1.1f, 1.0f, 0.9f)
            "Symphonic 3D" -> floatArrayOf(1.1f, 1.0f, 0.9f, 0.9f, 1.0f, 1.0f, 1.2f)
            "FPS Esports" -> floatArrayOf(0.4f, 0.6f, 0.9f, 1.1f, 1.2f, 1.3f, 1.1f)
            "Modern Vocal" -> floatArrayOf(1.0f, 1.1f, 0.8f, 1.1f, 1.2f, 1.1f, 1.1f)
            else -> floatArrayOf(1.05f, 1.05f, 0.90f, 0.95f, 0.95f, 0.90f, 0.85f)
        }
    }

    private fun buildDeterministicTrackCurve(title: String, flavor: String): FloatArray {
        val hash = MessageDigest.getInstance("SHA-256").digest(title.toByteArray(Charsets.UTF_8))
        val (baseBass, baseMid, baseTreble) = when (flavor) {
            "Sub-Bass Punch" -> Triple(4.2f, -1.2f, 1.2f)
            "Synth Horizon" -> Triple(3.4f, -1.4f, 2.0f)
            "Rock Dynamics" -> Triple(2.0f, 1.6f, 1.3f)
            "Smooth Groove" -> Triple(2.4f, 0.8f, 1.1f)
            "Crystal Acoustic" -> Triple(-1.0f, 1.8f, 1.6f)
            "Symphonic 3D" -> Triple(2.0f, 0.4f, 2.0f)
            "FPS Esports" -> Triple(-2.4f, 1.9f, 2.2f)
            "Modern Vocal" -> Triple(2.8f, 1.2f, 1.4f)
            else -> Triple(1.8f, 0.2f, 1.3f)
        }

        val out = FloatArray(10)
        for (i in 0 until 10) {
            val hByte = (hash[i].toInt() and 0xFF)
            val delta = ((hByte % 21) - 10) / 10.0f
            val base = when (i) {
                0 -> baseBass + 0.6f
                1 -> baseBass
                2 -> baseBass * 0.45f
                3 -> -0.8f + baseMid * 0.3f
                4 -> -1.4f + baseMid * 0.4f
                5 -> 0.6f + baseMid
                6 -> 1.8f + baseMid * 0.6f
                7 -> 1.2f + baseTreble * 0.5f
                8 -> -0.3f + baseTreble * 0.45f
                else -> 1.4f + baseTreble * 0.85f
            }
            out[i] = (base + delta).coerceIn(-8.0f, 8.0f)
        }
        return out
    }

    private companion object {
        val LOUDNESS_WEIGHTS = floatArrayOf(
            0.03f, 0.04f, 0.05f, 0.16f, 0.18f, 0.20f, 0.18f, 0.12f, 0.02f, 0.02f
        )
        val YOUTUBE_BOILERPLATE_REGEX = Regex(
            "\\b(official|lyric|lyrics|video|audio|music video|visualizer|full song|full video|hd|4k|hq|mv|prod\\.?\\s*by)\\b"
        )
        val MULTI_SPACE_REGEX = Regex("\\s+")
        val BPM_FAST_DNB_REGEX = Regex("dnb|drum and bass|jungle|hardstyle|speed|phonk|techno|rave|140|150|160|170")
        val BPM_EDM_CLUB_REGEX = Regex("edm|club|house|dance|electro|trance|trap|dubstep|workout|party|fast|drop")
        val BPM_SLOW_VOCAL_REGEX = Regex("slow|ballad|lullaby|ambient|sleep|quiet|podcast|speech|audiobook|vocal|acoustic|whisper|chill|lo-fi|lofi")
        val FLAVOR_FPS_REGEX = Regex("fps|esports|gaming|valorant|csgo|apex|footsteps|warzone|pubg|tactical")
        val FLAVOR_BASS_REGEX = Regex("bass|trap|phonk|dubstep|edm|dance|house|techno|hip hop|rap|drill|remix|club|dj|808|dnb")
        val FLAVOR_SYNTH_REGEX = Regex("synthwave|retrowave|cyberpunk|trance|electro|synth|neon|future")
        val FLAVOR_ROCK_REGEX = Regex("rock|metal|punk|grunge|guitar|solo|band|live|heavy|riff|drum")
        val FLAVOR_GROOVE_REGEX = Regex("r&b|soul|jazz|funk|blues|groove|motown|sax|brass")
        val FLAVOR_ACOUSTIC_REGEX = Regex("acoustic|unplugged|piano|vocal|speech|podcast|asmr|ballad|lo-fi|lofi|chill")
        val FLAVOR_SYMPHONIC_REGEX = Regex("orchestra|classical|symphony|ambient|soundtrack|score|cinema|epic|zimmer|concert|arena|stadium")
        val FLAVOR_POP_REGEX = Regex("pop|k-pop|kpop|hit|radio|chart|hindi|bollywood")

        // Pre-compiled runtime regexes (eliminates 38 NFA compilations per track/mid-shift)
        val RX_VOCAL_ACOUSTIC_PODCAST = Regex("podcast|speech|audiobook|vocal|acoustic|unplugged|interview|dialogue|voice|asmr")
        val RX_BASS_EDM_HIPHOP = Regex("edm|hip hop|hip-hop|rap|trap|dubstep|phonk|bass|808|club|house|techno|drill|dnb")
        val RX_MASTER_LATE_NIGHT = Regex("night|sleep|quiet|lullaby|late night|soft|whisper|lo-fi|lofi|chill|relax|study")
        val RX_MASTER_REFERENCE = Regex("reference|flat|monitor|mastering|audiophile|studio linear|uncolored|analytical")
        val RX_MASTER_CINEMA = Regex("cinema|movie|film|imax|trailer|soundtrack|score|epic|atmos|surround|dolby|zimmer")
        val RX_MASTER_CONCERT = Regex("concert|live|arena|stadium|hall|symphony|trance|ambient|cathedral|reverb")
        val RX_MASTER_VOCAL_CLARITY = Regex("podcast|speech|vocal|acoustic|unplugged|interview|dialogue|ballad|piano|esports|fps")
        val RX_MASTER_CLUB_PUNCH = Regex("club|edm|trap|phonk|dubstep|hip hop|hip-hop|rap|808|bass|dance|house|techno|dnb")
        val RX_PHONE_HYBRID = Regex("hybrid|360|atmos|cinema|concert")
        val RX_PODCAST_SPEECH = Regex("podcast|speech")
        val RX_SPATIAL_HYBRID_CUE = Regex("360|atmos|hybrid|immersive|surround|concert|arena|stadium|orchestra|symphony|cinema|epic")
        val RX_SPATIAL_XTC_CUE = Regex("soundbar|xtc|speaker|nearfield|monitor|room")
        val RX_MS_PODCAST_DIALOGUE = Regex("podcast|speech|audiobook|dialogue")
        val RX_FLOW_VOCAL_FOCUSED = Regex("podcast|speech|vocal|acoustic|unplugged|ballad|interview|dialogue|asmr")
        val RX_FLOW_CINEMATIC_EDM = Regex("cinema|orchestra|symphony|edm|dubstep|club|trap|atmos|360|surround|epic|remix")
        val RX_FLOW_PURE_SPEECH = Regex("podcast|speech|interview|dialogue|audiobook|lecture")
        val RX_EXPLICIT_SPEECH_VOCAL = Regex("podcast|speech|audiobook|interview|dialogue|talk|lecture|news|narration|voice|ballad|acapella|duet|lead vocal|choir|soul vocal")
        val RX_NON_ALNUM_SPLIT = Regex("[^a-z0-9]+")
        val USER_PRESET_STOPWORDS = setOf("user", "preset", "phone", "speaker", "late", "night", "mode", "stereo")
        val RX_PRESET_ATMOS_3D = Regex("atmos|dolby|spatial|3d|ultra|immersive")
        val RX_PRESET_HARMAN = Regex("harman|iem|audiophile|lossless|hi-res|hires|studio pop")
        val RX_PRESET_PSYCHO_BASS = Regex("psycho|sub-bass|sub bass|808|trap|phonk|deep bass")
        val RX_PRESET_BOULT_Q60 = Regex("boult|q60|bassbox|party|workout|gym|slammer|speaker slam")
        val RX_PRESET_VOCAL_SPEECH = Regex("podcast|speech|audiobook|interview|dialogue|talk|lecture|news|narration|voice")
        val RX_PRESET_FPS_ESPORTS = Regex("fps|esports|footsteps|valorant|csgo|apex|pubg|cod|warzone|gaming")
        val RX_PRESET_CINEMA_3D = Regex("cinema|movie|film|imax|trailer|soundtrack|score|zimmer|epic|action")
        val RX_PRESET_FLAT_REF = Regex("reference|flat|monitor|mastering|uncolored|analytical|linear|bit-perfect")
        val RX_PRESET_MASTER_GLUE = Regex("glue|pop|funk|indie|mixdown|session|groove|disco")
        val RX_PRESET_MASTER_CLUB = Regex("club|dance|house|techno|rave|banger|edm drop|nightclub|dj mix")
        val RX_PRESET_MASTER_HALL = Regex("concert|hall|live arena|stadium|symphony|unplugged live|crowd|tour|orchestra")
        val RX_PRESET_MASTER_VOCAL = Regex("ballad|acapella|duet|lead vocal|choir|soul vocal|master vocal clarity")
        val RX_PODCAST_INTERVIEW = Regex("podcast|speech|interview")
        val RX_PRESET_MASTER_CINEMA = Regex("surround|theatrical|dolby cinema|drama|orchestral|blu-ray|episode")
        val RX_PRESET_MASTER_LATENIGHT = Regex("night|late|sleep|quiet|lullaby|soft|whisper|lofi|lo-fi|relax|study|midnight")
        val RX_PRESET_STEREO_HOLOGRAPHIC = Regex("holographic|synthwave|retrowave|dream|neon|cyber|trance|wide stage")
        val RX_PRESET_STEREO_VOCAL_ANCHOR = Regex("vocal center|center lock|singer-songwriter|folk|country|indie vocal|modern vocal")
        val RX_PRESET_STEREO_VELOUR = Regex("velour|velvet|jazz|lounge|downtempo|neo-soul|bossa|chill|smooth|r&b")
        val RX_PRESET_STEREO_XTC = Regex("xtc|soundbar|nearfield|desk speaker|phone speaker")
        val RX_PRESET_STEREO_CLUB_SUB = Regex("sub-coherent|progressive|melodic techno|future bass|remix|electro bass")
        val RX_PRESET_STEREO_ANALOG = Regex("analog|warm|tube|vinyl|guitar|rock|blues|vintage|classic rock")
    }
}
