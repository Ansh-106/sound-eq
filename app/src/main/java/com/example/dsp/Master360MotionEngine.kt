package com.example.dsp

import com.example.model.AudioTarget
import com.example.model.DeviceProfile
import com.example.model.MasterOrbitMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure, zero-allocation 360° Moving `MASTER` Surround Motion, AI Choreography & Teleport Engine.
 *
 * Strictly playback-aware:
 * - Never rotates `MASTER` when audio is paused/stopped (`0% CPU`).
 * - Trains the AI to decide *per-song* and *mid-song* whether the music actually benefits from:
 *   1. **Stable Center Hold (`STATIC_CENTER`)**: acoustic vocals, podcasts, speeches, esports footsteps,
 *      audiophile reference tracks, or quiet intimate passages so vocals stay rock-solid.
 *   2. **Smooth `ORBIT_360` Wrap**: symphonic 3D, cinema soundtracks, ambient/chill/orchestral swells.
 *   3. **`FIGURE_8` 8D Cross-Stage Sweep**: synthwave, electronic, trance, cyber-pop, wide stereo beds.
 *   4. **`AUDIO_DRIFT` Beat Tracking**: hip-hop, club, R&B, pop, rock grooves.
 *   5. **Instant Musical `TELEPORT`**: sudden bass drops, crisp treble risers, vocal chorus snaps, or
 *      cinematic diagonal surround transitions—warping `MASTER` instantaneously to a dramatic 360°
 *      vantage point with an audible ILD + Front/Rear Pinna HRTF jump!
 */
object Master360MotionEngine {

    private val defaultNodeCoords = SpeakerNode.defaultNormalizedPositions()

    data class SurroundAcousticCues(
        val masterX: Float,
        val masterY: Float,
        val azimuthDeg: Float,
        val lrPanOffset: Float,        // -0.62 (Left) .. +0.62 (Right) musical ILD bias
        val frontRearFactor: Float,    // +1.0 = Front (0°), -1.0 = Rear (180°)
        val rearPinnaShadeDb: Float,   // -2.0..+1.1 dB (4-8 kHz front-vs-rear pinna cue)
        val rearWarmthDb: Float,       // -0.4..+1.2 dB (250-500 Hz rear wrap warmth)
        val frontAirBoostDb: Float     // -0.85..+0.90 dB (10-16 kHz front presence)
    )

    data class AiMasterChoreographyDecision(
        val shouldRotate: Boolean,
        val effectivePattern: MasterOrbitMode,
        val recommendedSpeed: Float,
        val recommendedRadius: Float,
        val shouldTeleport: Boolean = false,
        val teleportTarget: SpeakerCoordinate? = null,
        val teleportHoldMs: Long = 1500L,
        val directiveLabel: String = "AI HOLD • CENTER",
        val reason: String = ""
    )

    private val vocalStableRegex = Regex(
        "podcast|speech|audiobook|vocal|acoustic|unplugged|piano|ballad|monologue|reference|flat|esports|footsteps|valorant|csgo|apex|pubg|asmr|lullaby|chill"
    )
    private val cinemaOrbitRegex = Regex(
        "cinema|atmos|360|orchestra|symphon|classical|soundtrack|score|epic|zimmer|ambient|concert|arena|stadium|spatial|surround|8d|dolby"
    )
    private val synthSweepRegex = Regex(
        "synth|trance|cyber|electro|techno|progressive|house|future|neon|retrowave|remix|dubstep|dnb|edm|rave"
    )

    /**
     * Advances phase cleanly in radians (`0 .. 2π`) for the given [deltaMs] and [speed] (`0.15..1.50`).
     */
    fun advancePhase(currentPhaseRad: Float, deltaMs: Long, speed: Float): Float {
        val safeDeltaSec = (deltaMs.coerceIn(0L, 500L)) / 1000f
        val safeSpeed = if (speed.isFinite()) speed.coerceIn(0.15f, 1.50f) else 0.55f
        val angularVelocityRadPerSec = safeSpeed * 1.0f // ~0.55 rad/s default -> ~11.4s full 360° orbit
        val twoPi = (2.0 * PI).toFloat()
        var next = currentPhaseRad + angularVelocityRadPerSec * safeDeltaSec
        if (!next.isFinite()) next = 0f
        next %= twoPi
        if (next < 0f) next += twoPi
        return next
    }

    /**
     * Zero-allocation X coordinate computation for 12.5 Hz service loop.
     */
    fun computePositionX(
        phaseRad: Float,
        mode: MasterOrbitMode,
        orbitRadius: Float,
        anchorX: Float = 0.50f,
        audioFocusX: Float = 0.50f,
        aiResolvedPattern: MasterOrbitMode = MasterOrbitMode.ORBIT_360
    ): Float {
        val effectiveMode = if (mode == MasterOrbitMode.AI_SMART) {
            if (aiResolvedPattern == MasterOrbitMode.AI_SMART) MasterOrbitMode.ORBIT_360 else aiResolvedPattern
        } else {
            mode
        }
        val safeR = if (orbitRadius.isFinite()) orbitRadius.coerceIn(0.08f, 0.34f) else 0.24f
        val ax = if (anchorX.isFinite()) anchorX.coerceIn(0.20f, 0.80f) else 0.50f
        val p = if (phaseRad.isFinite()) phaseRad else 0f
        val rawX = when (effectiveMode) {
            MasterOrbitMode.STATIC_CENTER -> ax
            MasterOrbitMode.ORBIT_360, MasterOrbitMode.AI_SMART -> ax + safeR * sin(p)
            MasterOrbitMode.FIGURE_8 -> ax + (safeR * 1.08f) * sin(p)
            MasterOrbitMode.AUDIO_DRIFT -> {
                val orbitX = ax + (safeR * 0.68f) * sin(p)
                val fx = if (audioFocusX.isFinite()) audioFocusX.coerceIn(0.14f, 0.86f) else 0.50f
                orbitX * 0.58f + fx * 0.42f
            }
        }
        return rawX.coerceIn(0.12f, 0.88f)
    }

    /**
     * Zero-allocation Y coordinate computation for 12.5 Hz service loop.
     */
    fun computePositionY(
        phaseRad: Float,
        mode: MasterOrbitMode,
        orbitRadius: Float,
        anchorY: Float = 0.50f,
        audioFocusY: Float = 0.50f,
        aiResolvedPattern: MasterOrbitMode = MasterOrbitMode.ORBIT_360
    ): Float {
        val effectiveMode = if (mode == MasterOrbitMode.AI_SMART) {
            if (aiResolvedPattern == MasterOrbitMode.AI_SMART) MasterOrbitMode.ORBIT_360 else aiResolvedPattern
        } else {
            mode
        }
        val safeR = if (orbitRadius.isFinite()) orbitRadius.coerceIn(0.08f, 0.34f) else 0.24f
        val ay = if (anchorY.isFinite()) anchorY.coerceIn(0.20f, 0.80f) else 0.50f
        val p = if (phaseRad.isFinite()) phaseRad else 0f
        val rawY = when (effectiveMode) {
            MasterOrbitMode.STATIC_CENTER -> ay
            MasterOrbitMode.ORBIT_360, MasterOrbitMode.AI_SMART -> ay - safeR * cos(p)
            MasterOrbitMode.FIGURE_8 -> ay - (safeR * 0.86f) * sin(2f * p)
            MasterOrbitMode.AUDIO_DRIFT -> {
                val orbitY = ay - (safeR * 0.68f) * cos(p)
                val fy = if (audioFocusY.isFinite()) audioFocusY.coerceIn(0.14f, 0.86f) else 0.50f
                orbitY * 0.58f + fy * 0.42f
            }
        }
        return rawY.coerceIn(0.12f, 0.88f)
    }

    /**
     * Computes the instantaneous normalized `(x, y)` coordinates of `MASTER` around its [anchor]
     * for the active [mode], [phaseRad], [orbitRadius] (`0.08..0.34`), and optional live [audioFocus].
     */
    fun computePosition(
        phaseRad: Float,
        mode: MasterOrbitMode,
        orbitRadius: Float,
        anchor: SpeakerCoordinate = SpeakerCoordinate(0.50f, 0.50f),
        audioFocus: SpeakerCoordinate = SpeakerCoordinate(0.50f, 0.50f),
        aiResolvedPattern: MasterOrbitMode = MasterOrbitMode.ORBIT_360
    ): SpeakerCoordinate = SpeakerCoordinate(
        x = computePositionX(phaseRad, mode, orbitRadius, anchor.x, audioFocus.x, aiResolvedPattern),
        y = computePositionY(phaseRad, mode, orbitRadius, anchor.y, audioFocus.y, aiResolvedPattern)
    )

    /**
     * Trained AI 360° Master Choreography Evaluator.
     *
     * Analyzes song genre flavor, title cues, 7-band FFT spectrum, mid-song spectral deltas,
     * and active output target to determine:
     * - Whether the song actually needs `MASTER` rotation (`shouldRotate`) or should hold rock-solid center
     * - Which motion pattern (`ORBIT_360`, `FIGURE_8`, `AUDIO_DRIFT`, or `STATIC_CENTER`) fits best
     * - Whether a dramatic musical cue (bass drop, treble riser, vocal chorus entry, orchestral swell)
     *   calls for an instantaneous **AI TELEPORT** jump across the 360° soundstage!
     */
    fun evaluateAiChoreography(
        trackTitle: String,
        trackFlavor: String,
        fft7: FloatArray,
        spectralDelta: FloatArray? = null,
        isMidShift: Boolean = false,
        shiftDelta: Float = 0f,
        effectiveTarget: AudioTarget = AudioTarget.BLUETOOTH,
        anchor: SpeakerCoordinate = SpeakerCoordinate(0.50f, 0.50f),
        teleportStep: Int = 0
    ): AiMasterChoreographyDecision {
        val lower = trackTitle.lowercase()
        val sub = if (fft7.isNotEmpty() && fft7[0].isFinite()) fft7[0].coerceIn(0f, 3f) else 0.7f
        val bass = if (fft7.size > 1 && fft7[1].isFinite()) fft7[1].coerceIn(0f, 3f) else 0.7f
        val lowMid = if (fft7.size > 2 && fft7[2].isFinite()) fft7[2].coerceIn(0f, 3f) else 0.7f
        val vocal = if (fft7.size > 3 && fft7[3].isFinite()) fft7[3].coerceIn(0f, 3f) else 0.8f
        val upperMid = if (fft7.size > 4 && fft7[4].isFinite()) fft7[4].coerceIn(0f, 3f) else 0.8f
        val treble = if (fft7.size > 5 && fft7[5].isFinite()) fft7[5].coerceIn(0f, 3f) else 0.8f
        val air = if (fft7.size > 6 && fft7[6].isFinite()) fft7[6].coerceIn(0f, 3f) else 0.8f

        val bassEnergy = (sub + bass) * 0.5f
        val vocalEnergy = (vocal + upperMid) * 0.5f
        val highEnergy = (treble + air) * 0.5f
        val avgEnergy = (sub + bass + lowMid + vocal + upperMid + treble + air) / 7f
        val peakBand = max(max(bassEnergy, vocalEnergy), highEnergy)
        val crestRatio = if (avgEnergy > 0.05f) peakBand / avgEnergy else 1.0f

        val bassDelta = if (spectralDelta != null && spectralDelta.size >= 2) {
            (spectralDelta[0] + spectralDelta[1]) * 0.5f
        } else 0f
        val vocalDelta = if (spectralDelta != null && spectralDelta.size >= 5) {
            (spectralDelta[3] + spectralDelta[4]) * 0.5f
        } else 0f
        val highDelta = if (spectralDelta != null && spectralDelta.size >= 7) {
            (spectralDelta[5] + spectralDelta[6]) * 0.5f
        } else 0f

        val targetRadiusScale = if (effectiveTarget == AudioTarget.PHONE_SPEAKER) 0.80f else 1.0f
        val energyDrive = ((avgEnergy - 0.65f) / 0.85f).coerceIn(0f, 1f)
        val dynamicCrest = ((crestRatio - 1.0f) / 0.55f).coerceIn(0f, 1f)

        // Rule 1: Vocal / Podcast / Esports / Acoustic / Reference Stability -> DO NOT SPIN!
        val isVocalOrPrecision = trackFlavor == "Crystal Acoustic" ||
            trackFlavor == "FPS Esports" ||
            vocalStableRegex.containsMatchIn(lower) ||
            (vocalEnergy > bassEnergy * 1.28f && highEnergy < 1.15f && !isMidShift)
        if (isVocalOrPrecision && !cinemaOrbitRegex.containsMatchIn(lower)) {
            val calmSpeed = (0.20f + energyDrive * 0.14f).coerceIn(0.18f, 0.36f)
            val calmRadius = (0.10f + dynamicCrest * 0.05f).coerceIn(0.08f, 0.16f)
            return AiMasterChoreographyDecision(
                shouldRotate = false,
                effectivePattern = MasterOrbitMode.STATIC_CENTER,
                recommendedSpeed = calmSpeed,
                recommendedRadius = calmRadius,
                shouldTeleport = false,
                teleportTarget = null,
                directiveLabel = if (trackFlavor == "FPS Esports") {
                    "AI HOLD • PRECISION 360° LOCK"
                } else {
                    "AI HOLD • VOCAL CENTER FOCUS"
                },
                reason = "Stable center anchor preserves vocal clarity & tactical accuracy"
            )
        }

        // Rule 2: Quiet / Breakdown / Ambient Silence -> Rest calmly at center until energy rises
        if (avgEnergy < 0.42f && !isMidShift && !cinemaOrbitRegex.containsMatchIn(lower)) {
            val quietSpeed = (0.20f + avgEnergy * 0.25f).coerceIn(0.18f, 0.34f)
            val quietRadius = (0.10f + avgEnergy * 0.14f).coerceIn(0.08f, 0.18f)
            return AiMasterChoreographyDecision(
                shouldRotate = false,
                effectivePattern = MasterOrbitMode.STATIC_CENTER,
                recommendedSpeed = quietSpeed,
                recommendedRadius = quietRadius,
                shouldTeleport = false,
                teleportTarget = null,
                directiveLabel = "AI HOLD • QUIET PASSAGE",
                reason = "Calm passage held steady until song energy builds"
            )
        }

        // Rule 3: Select ideal continuous surround motion pattern + live AI Speed & 360° Sweep Radius
        val (basePattern, baseSpeed, baseRadius, baseLabel) = when {
            trackFlavor == "Symphonic 3D" || cinemaOrbitRegex.containsMatchIn(lower) -> {
                val spd = (0.40f + energyDrive * 0.22f + dynamicCrest * 0.10f).coerceIn(0.36f, 0.72f)
                val rad = ((0.24f + energyDrive * 0.08f) * targetRadiusScale).coerceIn(0.14f, 0.33f)
                Quad(
                    MasterOrbitMode.ORBIT_360,
                    spd,
                    rad,
                    "AI 360° ORBIT • CINEMA WRAP"
                )
            }
            trackFlavor == "Synth Horizon" || synthSweepRegex.containsMatchIn(lower) -> {
                val spd = (0.64f + energyDrive * 0.38f + (highEnergy - 0.9f).coerceIn(0f, 0.2f)).coerceIn(0.58f, 1.18f)
                val rad = ((0.24f + energyDrive * 0.09f) * targetRadiusScale).coerceIn(0.16f, 0.34f)
                Quad(
                    MasterOrbitMode.FIGURE_8,
                    spd,
                    rad,
                    "AI 8D SWEEP • SYNTH STAGE"
                )
            }
            trackFlavor == "Sub-Bass Punch" -> {
                val pattern = if (highEnergy >= 1.05f) MasterOrbitMode.FIGURE_8 else MasterOrbitMode.AUDIO_DRIFT
                val spd = (0.58f + (bassEnergy - 0.9f).coerceIn(0f, 0.40f) + energyDrive * 0.20f).coerceIn(0.52f, 1.24f)
                val rad = ((0.22f + (bassEnergy - 0.8f).coerceIn(0f, 0.10f)) * targetRadiusScale).coerceIn(0.14f, 0.32f)
                Quad(
                    pattern,
                    spd,
                    rad,
                    if (pattern == MasterOrbitMode.FIGURE_8) "AI 8D SWEEP • CLUB DROP" else "AI BEAT DRIFT • CLUB GROOVE"
                )
            }
            trackFlavor == "Rock Dynamics" || trackFlavor == "Smooth Groove" || trackFlavor == "Modern Vocal" -> {
                val spd = (0.38f + energyDrive * 0.24f + dynamicCrest * 0.10f).coerceIn(0.34f, 0.74f)
                val rad = ((0.16f + energyDrive * 0.08f) * targetRadiusScale).coerceIn(0.12f, 0.26f)
                Quad(
                    MasterOrbitMode.AUDIO_DRIFT,
                    spd,
                    rad,
                    "AI BEAT DRIFT • GROOVE BREATH"
                )
            }
            else -> {
                val pattern = if (highEnergy > 1.0f || bassEnergy > 1.15f) {
                    MasterOrbitMode.ORBIT_360
                } else {
                    MasterOrbitMode.AUDIO_DRIFT
                }
                val spd = (0.44f + energyDrive * 0.28f).coerceIn(0.36f, 0.82f)
                val rad = ((0.19f + energyDrive * 0.09f) * targetRadiusScale).coerceIn(0.12f, 0.30f)
                Quad(
                    pattern,
                    spd,
                    rad,
                    if (pattern == MasterOrbitMode.ORBIT_360) "AI 360° ORBIT • IMMERSIVE" else "AI BEAT DRIFT • ADAPTIVE"
                )
            }
        }

        val snappedSpeed = ((baseSpeed * 100f).roundToInt() / 100f).coerceIn(0.15f, 1.50f)
        val snappedRadius = ((baseRadius * 100f).roundToInt() / 100f).coerceIn(0.08f, 0.34f)

        // Rule 4: AI TELEPORT Trigger on Dramatic Musical Cues (Bass Drops, Risers, Chorus Snaps, Mid-Shifts)
        val strongBassDrop = bassDelta >= 0.30f || (isMidShift && bassEnergy >= 1.45f && crestRatio >= 1.20f)
        val strongHighRiser = highDelta >= 0.28f || (isMidShift && highEnergy >= 1.32f && abs(highDelta) >= 0.20f)
        val strongVocalHook = vocalDelta >= 0.26f && vocalEnergy >= 1.12f
        val strongMidShift = isMidShift && shiftDelta >= 0.26f

        if (strongBassDrop || strongHighRiser || strongVocalHook || strongMidShift) {
            val (targetCoord, cueTag) = chooseTeleportTarget(
                strongBassDrop = strongBassDrop,
                strongHighRiser = strongHighRiser,
                strongVocalHook = strongVocalHook,
                trackFlavor = trackFlavor,
                anchor = anchor,
                radius = snappedRadius,
                teleportStep = teleportStep
            )
            val jumpSpeed = ((snappedSpeed + if (strongBassDrop) 0.14f else 0.08f).coerceIn(0.25f, 1.40f) * 100f).roundToInt() / 100f
            val jumpRadius = ((snappedRadius + 0.03f).coerceIn(0.12f, 0.34f) * 100f).roundToInt() / 100f
            return AiMasterChoreographyDecision(
                shouldRotate = true,
                effectivePattern = basePattern,
                recommendedSpeed = jumpSpeed,
                recommendedRadius = jumpRadius,
                shouldTeleport = true,
                teleportTarget = targetCoord,
                teleportHoldMs = if (strongVocalHook) 1800L else 1400L,
                directiveLabel = "AI TELEPORT • $cueTag",
                reason = "Instantaneous 360° surround jump triggered by song dynamics"
            )
        }

        return AiMasterChoreographyDecision(
            shouldRotate = true,
            effectivePattern = basePattern,
            recommendedSpeed = baseSpeed,
            recommendedRadius = baseRadius,
            shouldTeleport = false,
            teleportTarget = null,
            directiveLabel = baseLabel,
            reason = "Continuous 360° motion matched to $trackFlavor"
        )
    }

    /**
     * Lightweight real-time transient spike evaluator called on live FFT frames during playback
     * so sudden bass drops or stereo synth stabs can teleport `MASTER` instantaneously even between
     * full EQ mid-shift cycles.
     */
    fun evaluateLiveTransientTeleport(
        currentFft7: FloatArray,
        previousFft7: FloatArray,
        trackTitle: String,
        trackFlavor: String,
        effectiveTarget: AudioTarget,
        anchor: SpeakerCoordinate,
        radius: Float,
        teleportStep: Int
    ): AiMasterChoreographyDecision? {
        val lower = trackTitle.lowercase()
        if (trackFlavor == "Crystal Acoustic" || trackFlavor == "FPS Esports" || vocalStableRegex.containsMatchIn(lower)) {
            return null
        }
        val curBass = ((currentFft7.getOrElse(0) { 0f }) + (currentFft7.getOrElse(1) { 0f })) * 0.5f
        val prevBass = ((previousFft7.getOrElse(0) { 0f }) + (previousFft7.getOrElse(1) { 0f })) * 0.5f
        val curVocal = ((currentFft7.getOrElse(3) { 0f }) + (currentFft7.getOrElse(4) { 0f })) * 0.5f
        val prevVocal = ((previousFft7.getOrElse(3) { 0f }) + (previousFft7.getOrElse(4) { 0f })) * 0.5f
        val curHigh = ((currentFft7.getOrElse(5) { 0f }) + (currentFft7.getOrElse(6) { 0f })) * 0.5f
        val prevHigh = ((previousFft7.getOrElse(5) { 0f }) + (previousFft7.getOrElse(6) { 0f })) * 0.5f

        val bassSpike = curBass - prevBass
        val vocalSpike = curVocal - prevVocal
        val highSpike = curHigh - prevHigh

        val strongBassDrop = bassSpike >= 0.42f && curBass >= 1.25f
        val strongHighRiser = highSpike >= 0.38f && curHigh >= 1.15f
        val strongVocalHook = vocalSpike >= 0.38f && curVocal >= 1.15f
        if (!strongBassDrop && !strongHighRiser && !strongVocalHook) return null

        val safeRadius = (radius * if (effectiveTarget == AudioTarget.PHONE_SPEAKER) 0.82f else 1.0f)
            .coerceIn(0.14f, 0.32f)
        val (targetCoord, cueTag) = chooseTeleportTarget(
            strongBassDrop = strongBassDrop,
            strongHighRiser = strongHighRiser,
            strongVocalHook = strongVocalHook,
            trackFlavor = trackFlavor,
            anchor = anchor,
            radius = safeRadius,
            teleportStep = teleportStep
        )
        return AiMasterChoreographyDecision(
            shouldRotate = true,
            effectivePattern = if (strongHighRiser) MasterOrbitMode.FIGURE_8 else MasterOrbitMode.ORBIT_360,
            recommendedSpeed = if (strongBassDrop) 0.68f else 0.58f,
            recommendedRadius = safeRadius,
            shouldTeleport = true,
            teleportTarget = targetCoord,
            teleportHoldMs = 1400L,
            directiveLabel = "AI TELEPORT • $cueTag",
            reason = "Instant live transient teleport on song climax"
        )
    }

    /**
     * Picks the ideal 360° soundstage landing coordinate for an AI Teleport cue.
     */
    fun chooseTeleportTarget(
        strongBassDrop: Boolean,
        strongHighRiser: Boolean,
        strongVocalHook: Boolean,
        trackFlavor: String,
        anchor: SpeakerCoordinate,
        radius: Float,
        teleportStep: Int
    ): Pair<SpeakerCoordinate, String> {
        val r = radius.coerceIn(0.16f, 0.32f)
        val step = abs(teleportStep) % 4
        val (angleDeg, label) = when {
            strongVocalHook -> 0f to "VOCAL -> FRONT-C"
            strongBassDrop -> when (step) {
                0 -> 142f to "BASS DROP -> REAR-R"
                1 -> -142f to "BASS DROP -> REAR-L"
                2 -> 0f to "BASS DROP -> FRONT"
                else -> 180f to "BASS DROP -> REAR WRAP"
            }
            strongHighRiser -> when (step % 2) {
                0 -> 90f to "RISER -> RIGHT 90°"
                else -> -90f to "RISER -> LEFT 270°"
            }
            trackFlavor == "Symphonic 3D" -> when (step) {
                0 -> -45f to "SWELL -> FRONT-L"
                1 -> 135f to "SWELL -> REAR-R"
                2 -> 45f to "SWELL -> FRONT-R"
                else -> -135f to "SWELL -> REAR-L"
            }
            else -> when (step) {
                0 -> 90f to "SHIFT -> RIGHT"
                1 -> -135f to "SHIFT -> REAR-L"
                2 -> -90f to "SHIFT -> LEFT"
                else -> 45f to "SHIFT -> FRONT-R"
            }
        }
        val rad = angleDeg * (PI / 180.0)
        val tx = (anchor.x + r * sin(rad).toFloat()).coerceIn(0.14f, 0.86f)
        val ty = (anchor.y - r * cos(rad).toFloat()).coerceIn(0.14f, 0.86f)
        return SpeakerCoordinate(tx, ty) to label
    }

    /**
     * Converts any live `MASTER` coordinate `(x, y)` into audible 360° surround psychoacoustic cues.
     */
    fun computeSurroundCues(
        masterX: Float,
        masterY: Float,
        anchor: SpeakerCoordinate = SpeakerCoordinate(0.50f, 0.50f)
    ): SurroundAcousticCues {
        val sx = if (masterX.isFinite()) masterX.coerceIn(0.08f, 0.92f) else 0.50f
        val sy = if (masterY.isFinite()) masterY.coerceIn(0.08f, 0.92f) else 0.50f
        val dx = sx - anchor.x
        val dy = sy - anchor.y

        val normX = (dx / 0.34f).coerceIn(-1.0f, 1.0f)
        val normFront = (-dy / 0.34f).coerceIn(-1.0f, 1.0f) // +1 Front, -1 Rear
        val azDeg = if (hypot(dx, dy) < 0.008f) 0f else CoreTenBandDspEngine.computeAzimuthDegrees(dx, dy)

        // Smooth musical ILD panning (±0.58 max so opposite ear stays warmly audible, never dead)
        val lrPanOffset = (normX * 0.58f).coerceIn(-0.62f, 0.62f)
        // Rear pinna head-shadowing: front = +1.0 dB crisp presence, rear = -1.9 dB wrap-behind shadow
        val rearPinnaShadeDb = if (normFront >= 0f) {
            normFront * 1.0f
        } else {
            normFront * 1.9f
        }.coerceIn(-2.0f, 1.1f)
        // Rear warmth: +1.1 dB low-mid body when sound passes behind head
        val rearWarmthDb = ((-normFront) * 1.1f).coerceIn(-0.4f, 1.2f)
        // Frontal upper-air sparkle
        val frontAirBoostDb = (normFront * 0.85f).coerceIn(-0.85f, 0.90f)

        return SurroundAcousticCues(
            masterX = sx,
            masterY = sy,
            azimuthDeg = azDeg,
            lrPanOffset = lrPanOffset,
            frontRearFactor = normFront,
            rearPinnaShadeDb = rearPinnaShadeDb,
            rearWarmthDb = rearWarmthDb,
            frontAirBoostDb = frontAirBoostDb
        )
    }

    /**
     * Computes `0.0..1.0` proximity weight between the moving `MASTER` position and a speaker node,
     * lighting up whichever speaker(s) `MASTER` is sweeping closest to in real time.
     */
    fun speakerProximityBoost(
        masterX: Float,
        masterY: Float,
        speakerX: Float,
        speakerY: Float
    ): Float {
        val dist = hypot(speakerX - masterX, speakerY - masterY)
        return (1.0f - (dist / 0.56f)).coerceIn(0f, 1f)
    }

    /**
     * Computes a node's live effective percentage (`0..100`) from its 2D Euclidean distance to the live
     * `MASTER` position blended with its base profile weight.
     *
     * Zero allocations: pure scalar math safe for 12.5 Hz DSP & 30 FPS canvas rendering.
     * - Muted/unrouted (`0%`) nodes always remain `0%`.
     * - `MASTER` itself retains its active bus percentage (`100%` unless muted).
     * - User-locked nodes stay tightly anchored near their pinned weight.
     * - Active unlocked nodes boost smoothly to `90%–100%` near `MASTER` and attenuate smoothly to
     *   `15%–35%` on the opposite side of the stage.
     */
    fun computeProximityNodePercentage(
        nodeKey: String,
        masterX: Float,
        masterY: Float,
        speakerX: Float,
        speakerY: Float,
        basePct: Int,
        isRouted: Boolean,
        isLocked: Boolean
    ): Int {
        if (!isRouted || basePct <= 0) return 0
        val clampedBase = basePct.coerceIn(1, 100)
        if (nodeKey == SpeakerNode.MASTER.key) return clampedBase
        if (!masterX.isFinite() || !masterY.isFinite() || !speakerX.isFinite() || !speakerY.isFinite()) {
            return clampedBase
        }

        val disp = hypot(masterX - 0.50f, masterY - 0.50f)
        val motionFactor = (disp / 0.07f).coerceIn(0f, 1f)
        if (motionFactor <= 0.001f) return clampedBase

        val dist = hypot(speakerX - masterX, speakerY - masterY)
        val u = ((dist - 0.08f) / 0.54f).coerceIn(0f, 1f)
        val invU = 1.0f - u
        val curvedNearness = (invU * (1.25f - 0.25f * invU)).coerceIn(0f, 1f)
        val proxPct = 15.0f + 85.0f * curvedNearness

        if (isLocked) {
            val minLock = max(1, clampedBase - 10)
            val maxLock = min(100, clampedBase + 10)
            val lockBlend = 0.12f * motionFactor
            return (clampedBase * (1.0f - lockBlend) + proxPct * lockBlend)
                .roundToInt()
                .coerceIn(minLock, maxLock)
        }

        val blendAlpha = 0.88f * motionFactor
        val blended = clampedBase * (1.0f - blendAlpha) + proxPct * blendAlpha
        return blended.roundToInt().coerceIn(15, 100)
    }

    /**
     * Fills [outWeights] (`0.0f..1.0f`, indexed by [SpeakerNode.ordinal]) for all 13 speaker nodes
     * with ZERO heap allocations for the 12.5 Hz hardware DSP loop.
     */
    fun fillLiveProximityWeightsZeroAlloc(
        profile: DeviceProfile,
        masterX: Float,
        masterY: Float,
        lockedNodes: Set<String>,
        outWeights: FloatArray
    ) {
        val entries = SpeakerNode.entries
        val route = profile.customRoute
        val routeFilterOn = route.isNotEmpty()
        val positions = profile.speakerPositions
        val pcts = profile.speakerNodePercentages
        val gains = profile.speakerNodeGains
        val limit = min(entries.size, outWeights.size)

        for (i in 0 until limit) {
            val node = entries[i]
            val key = node.key
            val isRouted = !routeFilterOn || route.contains(key)
            val rawBase = pcts[key] ?: ((gains[key] ?: 1.0f).let {
                if (it.isFinite()) (it * 100f).roundToInt() else 100
            })
            val coord = positions[key] ?: defaultNodeCoords[key]
            val sx = coord?.x ?: 0.50f
            val sy = coord?.y ?: 0.50f
            val livePct = computeProximityNodePercentage(
                nodeKey = key,
                masterX = masterX,
                masterY = masterY,
                speakerX = sx,
                speakerY = sy,
                basePct = rawBase,
                isRouted = isRouted,
                isLocked = lockedNodes.contains(key)
            )
            outWeights[i] = livePct / 100.0f
        }
    }

    /**
     * Convenience snapshot builder returning live proximity-adjusted percentages for UI/testing.
     */
    fun computeLiveProximityPercentages(
        profile: DeviceProfile,
        masterX: Float,
        masterY: Float,
        lockedNodes: Set<String> = emptySet()
    ): Map<String, Int> {
        val weights = FloatArray(SpeakerNode.entries.size)
        fillLiveProximityWeightsZeroAlloc(profile, masterX, masterY, lockedNodes, weights)
        return buildMap {
            for (node in SpeakerNode.entries) {
                put(node.key, (weights[node.ordinal] * 100f).roundToInt().coerceIn(0, 100))
            }
        }
    }

    /**
     * Formats an intuitive 360° directional readout for the UI badge (e.g. `0° FRONT`, `+90° RIGHT`, `180° REAR`).
     */
    fun formatDirectionLabel(azimuthDeg: Float, isMoving: Boolean): String {
        if (!isMoving) return "CENTER FIXED"
        val deg = ((azimuthDeg.roundToInt() + 540) % 360) - 180
        val sector = when {
            deg in -22..22 -> "FRONT"
            deg in 23..67 -> "FRONT-R"
            deg in 68..112 -> "RIGHT"
            deg in 113..157 -> "REAR-R"
            deg >= 158 || deg <= -158 -> "REAR"
            deg in -157..-113 -> "REAR-L"
            deg in -112..-68 -> "LEFT"
            else -> "FRONT-L"
        }
        val sign = if (deg > 0) "+" else ""
        return "$sign${deg}° $sector"
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
