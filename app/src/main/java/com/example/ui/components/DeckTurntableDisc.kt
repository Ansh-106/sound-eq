package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.StudioAudioRuntime
import com.example.dsp.SongMixerBetaEngine
import com.example.model.DeckUiState
import com.example.ui.theme.LocalStudioColors
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private const val STROBE_DOT_COUNT = 60
private const val VINYL_GROOVE_COUNT = 10
private const val RAD_TO_DEG = 57.29578f
private const val DEG_TO_RAD = 0.017453292f
private val VINYL_BASE_COLOR = Color(0xFF15181D)
private val VINYL_GROOVE_COLOR = Color(0xFF232830)
private val STROBE_DOT_COLOR = Color(0xFF8C94A0)
private val STRIPE_COLOR = Color(0xFFE6EAF0)

/**
 * Pure-Canvas interactive studio turntable platter for Song Mixer (Beta).
 *
 * Performance & battery guarantees:
 * - Zero bitmaps, zero blur/neon glow, strictly matte studio-hardware aesthetic.
 * - Zero per-frame heap allocations inside [Canvas] `onDraw` (all `Stroke` and trig tables are
 *   pre-allocated once via [remember]).
 * - [withFrameNanos] animation loop is strictly isolated inside this composable and terminates
 *   immediately when paused (after brief vinyl-brake coast-down) or when
 *   [StudioAudioRuntime.isUiForeground] is `false` (0% idle/background CPU).
 *
 * Touch controls:
 * - Circular drag on platter: pitch-bend nudge (playing) or fine scrub (paused).
 * - Press-and-hold on platter: momentary vinyl brake with instant recovery on release.
 * - Double-tap center label: Play / Pause toggle.
 */
@Composable
fun DeckTurntableDisc(
    deck: DeckUiState,
    accentColor: Color,
    onTogglePlayPause: () -> Unit,
    onPitchBendChange: (Float) -> Unit,
    onScrubRelativeMs: (Long) -> Unit,
    onVinylBrakeChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    progressProvider: () -> Float = {
        if (deck.durationMs > 0L) {
            (deck.positionMs.toFloat() / deck.durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    },
    peakLevelProvider: () -> Float = { deck.peakLevel }
) {
    val studioColors = LocalStudioColors.current
    val isUiForeground by StudioAudioRuntime.isUiForeground.collectAsStateWithLifecycle()
    val isScreenInteractive by StudioAudioRuntime.isScreenInteractive.collectAsStateWithLifecycle()

    // Mutable animation states isolated strictly inside this composable
    var rotationDeg by remember(deck.deckId) { mutableFloatStateOf(0f) }
    var brakeFactor by remember(deck.deckId) { mutableFloatStateOf(if (deck.isPlaying) 1f else 0f) }
    var beatPulsePhase by remember(deck.deckId) { mutableFloatStateOf(0f) }
    var isTouchingPlatter by remember(deck.deckId) { mutableLongStateOf(0L) }

    val latestDeck by rememberUpdatedState(deck)
    val latestTogglePlay by rememberUpdatedState(onTogglePlayPause)
    val latestPitchBend by rememberUpdatedState(onPitchBendChange)
    val latestScrub by rememberUpdatedState(onScrubRelativeMs)
    val latestBrake by rememberUpdatedState(onVinylBrakeChange)
    val latestProgressProvider by rememberUpdatedState(progressProvider)
    val latestPeakProvider by rememberUpdatedState(peakLevelProvider)

    // Pre-allocated Stroke objects & unit-circle strobe trig tables (0-alloc Canvas draw pass;
    // zero offscreen bitmaps/layers to respect Android 17 conservative App Memory Limits).
    val progressTrackStroke = remember { Stroke(width = 5f, cap = StrokeCap.Butt) }
    val progressFillStroke = remember { Stroke(width = 5f, cap = StrokeCap.Round) }
    val bezelStroke = remember { Stroke(width = 2.5f) }
    val grooveStroke = remember { Stroke(width = 1.1f) }
    val stemArcStroke = remember { Stroke(width = 5.5f, cap = StrokeCap.Round) }
    val beatRingStroke = remember { Stroke(width = 2.2f) }
    val strobeUnitCos = remember {
        FloatArray(STROBE_DOT_COUNT) { i ->
            cos((2.0 * PI * i) / STROBE_DOT_COUNT).toFloat()
        }
    }
    val strobeUnitSin = remember {
        FloatArray(STROBE_DOT_COUNT) { i ->
            sin((2.0 * PI * i) / STROBE_DOT_COUNT).toFloat()
        }
    }
    val grooveRatios = remember {
        FloatArray(VINYL_GROOVE_COUNT) { g ->
            0.50f + (0.36f * g) / VINYL_GROOVE_COUNT
        }
    }

    // Battery-isolated 60fps platter loop: stops completely when paused & spun down, backgrounded, or screen off
    LaunchedEffect(deck.isPlaying, deck.vinylBrakeActive, isUiForeground, isScreenInteractive) {
        if (!isUiForeground || !isScreenInteractive) {
            return@LaunchedEffect
        }
        val shouldSpin = latestDeck.isPlaying && !latestDeck.vinylBrakeActive
        if (!shouldSpin && brakeFactor <= 0.001f) {
            brakeFactor = 0f
            return@LaunchedEffect
        }

        var lastFrameNs = 0L
        while (true) {
            val frameNs = withFrameNanos { it }
            if (lastFrameNs == 0L) {
                lastFrameNs = frameNs
                continue
            }
            val dtSec = ((frameNs - lastFrameNs) * 1e-9f).coerceIn(0f, 0.05f)
            lastFrameNs = frameNs

            val currentDeck = latestDeck
            val nextBrake = SongMixerBetaEngine.stepVinylBrakeFactor(
                currentFactor = brakeFactor,
                isBraking = currentDeck.vinylBrakeActive,
                isPlaying = currentDeck.isPlaying,
                dtSec = dtSec
            )
            brakeFactor = nextBrake

            val velDegPerSec = SongMixerBetaEngine.computeDiscAngularVelocityDegPerSec(
                tempoPercent = currentDeck.tempoPercent,
                pitchBendPercent = currentDeck.pitchBendPercent,
                brakeFactor = nextBrake
            )
            if (velDegPerSec > 0.01f) {
                var nextAngle = rotationDeg + velDegPerSec * dtSec
                if (nextAngle >= 360f) nextAngle -= 360f
                if (nextAngle < 0f) nextAngle += 360f
                rotationDeg = nextAngle

                val beatsPerSec = (currentDeck.effectiveBpm / 60f).coerceIn(0.8f, 3.8f)
                var nextBeat = beatPulsePhase + beatsPerSec * dtSec * nextBrake
                if (nextBeat >= 1f) nextBeat -= 1f
                beatPulsePhase = nextBeat
            }

            // Stop withFrameNanos completely once paused/braked vinyl has decelerated to rest
            if ((!currentDeck.isPlaying || currentDeck.vinylBrakeActive) && nextBrake <= 0.001f) {
                brakeFactor = 0f
                break
            }
        }
    }

    // Matte studio hardware palette (strictly zero neon glow/blur)
    val housingBg = MaterialTheme.colorScheme.surfaceVariant
    val housingBorder = studioColors.cardBorder
    val vinylBase = VINYL_BASE_COLOR
    val vinylGrooveColor = VINYL_GROOVE_COLOR
    val strobeDotColor = STROBE_DOT_COLOR
    val labelBg = MaterialTheme.colorScheme.surface
    val needleColor = studioColors.bypassAmber
    val stripeColor = STRIPE_COLOR
    val cueColors = remember(accentColor, studioColors) {
        arrayOf(
            accentColor,
            studioColors.bypassAmber,
            studioColors.liveEmerald,
            studioColors.betaViolet
        )
    }
    val drumsArcColor = studioColors.bypassAmber
    val harmArcColor = MaterialTheme.colorScheme.primary
    val vocalsArcColor = studioColors.betaViolet
    val mutedTrackColor = studioColors.meterTrack

    val discDescription = remember(deck.deckId, deck.effectiveBpm, deck.isPlaying) {
        "Deck ${deck.deckId.shortLabel} turntable platter, " +
            "${String.format(Locale.US, "%.1f", deck.effectiveBpm)} BPM, " +
            if (deck.isPlaying) "playing" else "paused"
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .semantics { contentDescription = discDescription }
            .testTag("turntable_disc_${deck.deckId.shortLabel}")
            // Outer circular platter gesture handler: drag = pitch-bend/scrub, hold = vinyl brake
            .pointerInput(deck.deckId) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.5f
                    val rDist = hypot(down.position.x - cx, down.position.y - cy)
                    val maxR = minOf(cx, cy)

                    // Center label region reserved for double-tap play/pause
                    if (rDist < maxR * 0.34f) {
                        return@awaitEachGesture
                    }

                    var prevAngle = atan2(down.position.y - cy, down.position.x - cx)
                    var totalMovedRad = 0f
                    var brakeEngaged = false
                    val downTimeMs = System.currentTimeMillis()
                    isTouchingPlatter = downTimeMs

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break

                            val curAngle = atan2(change.position.y - cy, change.position.x - cx)
                            var deltaRad = curAngle - prevAngle
                            if (deltaRad > PI) deltaRad -= (2.0 * PI).toFloat()
                            if (deltaRad < -PI) deltaRad += (2.0 * PI).toFloat()
                            prevAngle = curAngle
                            totalMovedRad += abs(deltaRad)

                            val deltaDeg = deltaRad * RAD_TO_DEG
                            if (abs(deltaDeg) > 0.35f) {
                                change.consume()
                                // Release brake if user transitions from hold into active platter drag
                                if (brakeEngaged) {
                                    brakeEngaged = false
                                    latestBrake(false)
                                }
                                var nextAngle = rotationDeg + deltaDeg
                                if (nextAngle >= 360f) nextAngle -= 360f
                                if (nextAngle < 0f) nextAngle += 360f
                                rotationDeg = nextAngle

                                if (latestDeck.isPlaying) {
                                    val bend = (deltaDeg * 0.85f).coerceIn(
                                        -SongMixerBetaEngine.MAX_PITCH_BEND_PERCENT,
                                        SongMixerBetaEngine.MAX_PITCH_BEND_PERCENT
                                    )
                                    latestPitchBend(bend)
                                } else {
                                    // Fine scrub: 1 full rotation (360 deg) = 1.8 seconds
                                    val scrubMs = (deltaDeg * 5.0f).toLong()
                                    if (scrubMs != 0L) latestScrub(scrubMs)
                                }
                            } else {
                                // Stationary touch-and-hold engages momentary vinyl brake
                                val heldMs = System.currentTimeMillis() - downTimeMs
                                if (!brakeEngaged && heldMs >= 130L && totalMovedRad < 0.08f && latestDeck.isPlaying) {
                                    brakeEngaged = true
                                    latestBrake(true)
                                }
                            }
                        }
                    } finally {
                        isTouchingPlatter = 0L
                        if (brakeEngaged || latestDeck.vinylBrakeActive) {
                            latestBrake(false)
                        }
                        if (latestDeck.pitchBendPercent != 0f) {
                            latestPitchBend(0f)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minDim = minOf(size.width, size.height)
            if (minDim <= 4f) return@Canvas
            val currentDeck = latestDeck
            val progressFraction = latestProgressProvider().coerceIn(0f, 1f)
            val currentPeak = latestPeakProvider().coerceIn(0f, 1f)
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val center = Offset(cx, cy)
            val outerR = minDim * 0.485f

            // 1. Matte machined aluminum platter housing
            drawCircle(color = housingBg, radius = outerR, center = center)
            drawCircle(color = housingBorder, radius = outerR, center = center, style = bezelStroke)

            // 2. Outer track progress ring (starts at 12 o'clock / -90 deg)
            val progR = outerR * 0.945f
            val progTopLeft = Offset(cx - progR, cy - progR)
            val progSize = Size(progR * 2f, progR * 2f)
            drawArc(
                color = mutedTrackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = progTopLeft,
                size = progSize,
                style = progressTrackStroke
            )
            if (progressFraction > 0.001f) {
                drawArc(
                    color = accentColor,
                    startAngle = -90f,
                    sweepAngle = 360f * progressFraction,
                    useCenter = false,
                    topLeft = progTopLeft,
                    size = progSize,
                    style = progressFillStroke
                )
            }

            // 3. Hot Cue (1..4) radial tick markers on the outer progress ring
            val durMs = currentDeck.durationMs
            if (durMs > 0L) {
                val cues = currentDeck.hotCuesMs
                val tickInner = progR - minDim * 0.022f
                val tickOuter = progR + minDim * 0.022f
                for (i in 0 until minOf(4, cues.size)) {
                    val cueMs = cues[i] ?: continue
                    val frac = (cueMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
                    val rad = (-90f + frac * 360f) * DEG_TO_RAD
                    val c = cos(rad)
                    val s = sin(rad)
                    drawLine(
                        color = cueColors[i],
                        start = Offset(cx + c * tickInner, cy + s * tickInner),
                        end = Offset(cx + c * tickOuter, cy + s * tickOuter),
                        strokeWidth = 3.2f,
                        cap = StrokeCap.Round
                    )
                }
            }

            // 4. Matte vinyl disc body
            val vinylR = outerR * 0.875f
            drawCircle(color = vinylBase, radius = vinylR, center = center)

            // 5. Technics-style rotating outer strobe dots (2 trig calls/frame via precomputed table)
            val strobeR = vinylR * 0.945f
            val dotRadius = (minDim * 0.0085f).coerceIn(1.2f, 2.8f)
            val majorDotRadius = dotRadius * 1.25f
            val rotRad = rotationDeg * DEG_TO_RAD
            val cosR = cos(rotRad)
            val sinR = sin(rotRad)
            for (i in 0 until STROBE_DOT_COUNT) {
                val uCos = strobeUnitCos[i]
                val uSin = strobeUnitSin[i]
                val dx = cx + (uCos * cosR - uSin * sinR) * strobeR
                val dy = cy + (uSin * cosR + uCos * sinR) * strobeR
                val isMajor = (i % 5 == 0)
                drawCircle(
                    color = if (isMajor) stripeColor else strobeDotColor,
                    radius = if (isMajor) majorDotRadius else dotRadius,
                    center = Offset(dx, dy)
                )
            }

            // 6. Concentric matte vinyl grooves (no gradients/blur)
            for (g in 0 until VINYL_GROOVE_COUNT) {
                drawCircle(
                    color = vinylGrooveColor,
                    radius = vinylR * grooveRatios[g],
                    center = center,
                    style = grooveStroke
                )
            }

            // 7. Segmented 3-stem level arcs (Drums / Harmonics / Vocals) around inner collar
            val stemR = vinylR * 0.445f
            val stemTopLeft = Offset(cx - stemR, cy - stemR)
            val stemSize = Size(stemR * 2f, stemR * 2f)
            // Background tracks for the 3 x 106-deg stem segments
            drawArc(mutedTrackColor, -143f, 106f, false, stemTopLeft, stemSize, style = stemArcStroke)
            drawArc(mutedTrackColor, -23f, 106f, false, stemTopLeft, stemSize, style = stemArcStroke)
            drawArc(mutedTrackColor, 97f, 106f, false, stemTopLeft, stemSize, style = stemArcStroke)
            // Active stem level arcs
            val drumsNorm = if (currentDeck.drumsMuted) 0f else (currentDeck.drumsGain / 1.5f).coerceIn(0f, 1f)
            val harmNorm = if (currentDeck.harmonicsMuted) 0f else (currentDeck.harmonicsGain / 1.5f).coerceIn(0f, 1f)
            val vocalsNorm = if (currentDeck.vocalsMuted) 0f else (currentDeck.vocalsGain / 1.5f).coerceIn(0f, 1f)
            if (drumsNorm > 0.01f) {
                drawArc(drumsArcColor, -143f, 106f * drumsNorm, false, stemTopLeft, stemSize, style = stemArcStroke)
            }
            if (harmNorm > 0.01f) {
                drawArc(harmArcColor, -23f, 106f * harmNorm, false, stemTopLeft, stemSize, style = stemArcStroke)
            }
            if (vocalsNorm > 0.01f) {
                drawArc(vocalsArcColor, 97f, 106f * vocalsNorm, false, stemTopLeft, stemSize, style = stemArcStroke)
            }

            // 8. High-contrast rotating platter position stripe (rotates at 33.3 RPM scaled by tempo)
            val stripeAngleRad = (-90f + rotationDeg) * DEG_TO_RAD
            val sc = cos(stripeAngleRad)
            val ss = sin(stripeAngleRad)
            val stripeStart = vinylR * 0.48f
            val stripeEnd = vinylR * 0.89f
            drawLine(
                color = if (currentDeck.vinylBrakeActive) needleColor else stripeColor,
                start = Offset(cx + sc * stripeStart, cy + ss * stripeStart),
                end = Offset(cx + sc * stripeEnd, cy + ss * stripeEnd),
                strokeWidth = (minDim * 0.022f).coerceIn(3f, 6f),
                cap = StrokeCap.Round
            )

            // 9. Fixed 12 o'clock reference needle on top housing bezel
            drawLine(
                color = needleColor,
                start = Offset(cx, cy - outerR * 1.01f),
                end = Offset(cx, cy - vinylR * 0.87f),
                strokeWidth = (minDim * 0.018f).coerceIn(2.5f, 4.5f),
                cap = StrokeCap.Round
            )

            // 10. Center matte vinyl label + subtle beat-reactive ring
            val labelR = vinylR * 0.37f
            drawCircle(color = labelBg, radius = labelR, center = center)
            val beatPulse = if (currentDeck.isPlaying && !currentDeck.vinylBrakeActive) {
                (1f - beatPulsePhase).coerceIn(0f, 1f) * 0.55f + currentPeak * 0.45f
            } else {
                0f
            }
            val beatRingAlpha = if (currentDeck.isPlaying) {
                (0.45f + beatPulse * 0.55f).coerceIn(0.35f, 1f)
            } else {
                1.0f
            }
            drawCircle(
                color = if (currentDeck.isPlaying) accentColor else housingBorder,
                radius = labelR,
                center = center,
                alpha = beatRingAlpha,
                style = beatRingStroke
            )
        }

        // Center Matte Label (double-tap center label -> Play / Pause)
        Box(
            modifier = Modifier
                .fillMaxSize(0.34f)
                .pointerInput(deck.deckId) {
                    detectTapGestures(
                        onDoubleTap = { latestTogglePlay() }
                    )
                }
                .testTag("turntable_label_${deck.deckId.shortLabel}"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(2.dp)
            ) {
                Text(
                    text = "DECK ${deck.deckId.shortLabel}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        letterSpacing = 0.6.sp
                    ),
                    color = accentColor,
                    maxLines = 1,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = String.format(Locale.US, "%.1f", deck.effectiveBpm),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = when {
                        deck.vinylBrakeActive -> "BRAKE"
                        deck.isSynced -> "SYNC"
                        deck.isPlaying -> "33 RPM"
                        else -> "2× PLAY"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 8.sp
                    ),
                    color = when {
                        deck.vinylBrakeActive -> studioColors.bypassAmber
                        deck.isSynced -> studioColors.liveEmerald
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
