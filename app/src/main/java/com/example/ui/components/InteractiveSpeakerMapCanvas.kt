package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audio.StudioAudioRuntime
import com.example.dsp.CoreTenBandDspEngine
import com.example.dsp.Master360MotionEngine
import com.example.model.MasterOrbitMode
import com.example.model.SpeakerCoordinate
import com.example.model.SpeakerNode
import com.example.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val RING_RATIOS = floatArrayOf(0.25f, 0.50f, 0.75f, 1.0f)
private val CACHED_PCT_LABELS = Array(101) { "$it%" }

/**
 * Dedicated 360-Degree Interactive Speaker Map Component built on Compose [Canvas].
 *
 * Minimalist matte studio aesthetic:
 * - Zero neon glow haloes or bloom circles; crisp 0.5dp–1.5dp vector geometry and matte plates.
 * - Subtle pipe-squeezing/unsqueezing line motion when audio plays.
 * - Collects 30 FPS telemetry directly at this leaf composable so parent screens never recompose at 30 FPS.
 * - Strict 30 FPS cap (`delay(33L)`) ONLY when audio is active and screen is interactive (`0% CPU` idle).
 */
@Composable
fun InteractiveSpeakerMapCanvas(
    persistedPositions: Map<String, SpeakerCoordinate>,
    customRoute: List<String>,
    speakerLevels: List<Float>,
    speakerDbs: List<Float>,
    masterPeakDb: Float,
    spatialWidth: Float,
    spatialDepth: Float,
    shouldAnimate: Boolean,
    onToggleRouteNode: (String) -> Unit,
    onCommitSpeakerPosition: (String, Float, Float) -> Unit,
    modifier: Modifier = Modifier,
    speakerNodeGains: Map<String, Float> = SpeakerNode.defaultNodeGains(),
    speakerNodePercentages: Map<String, Int> = SpeakerNode.defaultNodePercentages(),
    acousticFocusPoint: SpeakerCoordinate = SpeakerCoordinate(0.5f, 0.5f),
    lockedNodes: Set<String> = emptySet(),
    master360OrbitEnabled: Boolean = true,
    masterOrbitMode: MasterOrbitMode = MasterOrbitMode.AI_SMART,
    masterOrbitSpeed: Float = 0.55f,
    masterOrbitRadius: Float = 0.24f,
    liveMasterPosition: SpeakerCoordinate = SpeakerCoordinate(0.5f, 0.5f),
    isServiceRunning: Boolean = false,
    isBypassed: Boolean = false,
    masterAiEffectivePattern: MasterOrbitMode = MasterOrbitMode.STATIC_CENTER,
    masterTeleportNonce: Long = 0L,
    masterTeleportOrigin: SpeakerCoordinate? = null,
    onLiveMasterPositionTick: (Float, Float) -> Unit = { _, _ -> },
    collectLiveRuntimeTelemetry: Boolean = true
) {
    val rtSpeakerLevels by StudioAudioRuntime.speakerLevels.collectAsStateWithLifecycle()
    val rtSpeakerDbs by StudioAudioRuntime.speakerDbs.collectAsStateWithLifecycle()
    val rtMasterPeakDb by StudioAudioRuntime.masterPeakDb.collectAsStateWithLifecycle()
    val rtAcousticFocusPoint by StudioAudioRuntime.acousticFocusPoint.collectAsStateWithLifecycle()
    val rtLiveMasterPosition by StudioAudioRuntime.liveMasterPosition.collectAsStateWithLifecycle()

    val activeSpeakerLevels = if (collectLiveRuntimeTelemetry) rtSpeakerLevels else speakerLevels
    val activeSpeakerDbs = if (collectLiveRuntimeTelemetry) rtSpeakerDbs else speakerDbs
    val activeMasterPeakDb = if (collectLiveRuntimeTelemetry) rtMasterPeakDb else masterPeakDb
    val activeAcousticFocusPoint = if (collectLiveRuntimeTelemetry) rtAcousticFocusPoint else acousticFocusPoint
    val activeLiveMasterPosition = if (collectLiveRuntimeTelemetry) rtLiveMasterPosition else liveMasterPosition

    val studioColors = LocalStudioColors.current
    val nodes = SpeakerNode.entries
    val density = LocalDensity.current
    val minTouchRadiusPx = with(density) { 24.dp.toPx() }

    val localPositions = remember {
        mutableStateMapOf<String, SpeakerCoordinate>().apply {
            putAll(SpeakerNode.defaultNormalizedPositions())
            putAll(persistedPositions)
        }
    }

    var draggingNodeKey by remember { mutableStateOf<String?>(null) }
    var inspectedNodeKey by rememberSaveable { mutableStateOf<String?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }

    val effectiveOrbitPattern = if (masterOrbitMode == MasterOrbitMode.AI_SMART) {
        masterAiEffectivePattern
    } else {
        masterOrbitMode
    }

    val isMasterOrbitActive = shouldAnimate &&
        master360OrbitEnabled &&
        effectiveOrbitPattern != MasterOrbitMode.STATIC_CENTER &&
        !isBypassed &&
        draggingNodeKey != SpeakerNode.MASTER.key

    LaunchedEffect(persistedPositions, draggingNodeKey, shouldAnimate) {
        if (draggingNodeKey == null) {
            val defaults = SpeakerNode.defaultNormalizedPositions()
            if (!shouldAnimate) {
                for (node in nodes) {
                    localPositions[node.key] = persistedPositions[node.key]
                        ?: defaults[node.key]
                        ?: SpeakerCoordinate(0.5f, 0.5f)
                }
            } else {
                val startMap = nodes.associate { node ->
                    node.key to (localPositions[node.key] ?: defaults[node.key] ?: SpeakerCoordinate(0.5f, 0.5f))
                }
                val steps = 6
                for (step in 1..steps) {
                    val t = step.toFloat() / steps.toFloat()
                    for (node in nodes) {
                        val s = startMap[node.key] ?: SpeakerCoordinate(0.5f, 0.5f)
                        val e = persistedPositions[node.key] ?: defaults[node.key] ?: SpeakerCoordinate(0.5f, 0.5f)
                        localPositions[node.key] = SpeakerCoordinate(
                            x = s.x + (e.x - s.x) * t,
                            y = s.y + (e.y - s.y) * t
                        )
                    }
                    if (step < steps) delay(16L)
                }
            }
        }
    }

    val latestOnToggle by rememberUpdatedState(onToggleRouteNode)
    val latestOnCommit by rememberUpdatedState(onCommitSpeakerPosition)
    val latestOnMasterTick by rememberUpdatedState(onLiveMasterPositionTick)
    val latestLiveMasterPos by rememberUpdatedState(activeLiveMasterPosition)
    val latestEffectivePattern by rememberUpdatedState(effectiveOrbitPattern)
    val latestOrbitSpeed by rememberUpdatedState(masterOrbitSpeed)
    val latestOrbitRadius by rememberUpdatedState(masterOrbitRadius)
    val latestFocusPoint by rememberUpdatedState(activeAcousticFocusPoint)

    val trailLen = 6
    val trailX = remember { FloatArray(trailLen) { 0.5f } }
    val trailY = remember { FloatArray(trailLen) { 0.5f } }
    var trailCount by remember { mutableIntStateOf(0) }
    var localOrbitMaster by remember { mutableStateOf(activeLiveMasterPosition) }
    var orbitPhaseRad by remember { mutableFloatStateOf(0f) }
    var warpProgress by remember { mutableFloatStateOf(1f) }
    var warpOrigin by remember { mutableStateOf<SpeakerCoordinate?>(null) }
    var localTeleportHoldFrames by remember { mutableIntStateOf(0) }

    LaunchedEffect(masterTeleportNonce, shouldAnimate) {
        if (masterTeleportNonce <= 0L || !shouldAnimate) {
            warpProgress = 1f
            warpOrigin = null
            return@LaunchedEffect
        }
        localOrbitMaster = latestLiveMasterPos
        trailCount = 0
        localTeleportHoldFrames = 36
        warpOrigin = masterTeleportOrigin
        warpProgress = 0f
        for (step in 1..13) {
            delay(33L)
            warpProgress = step / 13f
        }
        warpProgress = 1f
        warpOrigin = null
    }

    var pulsePhase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(shouldAnimate, isMasterOrbitActive, isServiceRunning) {
        if (!shouldAnimate) {
            trailCount = 0
            localTeleportHoldFrames = 0
            localOrbitMaster = localPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.50f, 0.50f)
            return@LaunchedEffect
        }
        var dspAccumMs = 0L
        var trailFrame = 0
        while (true) {
            pulsePhase = (pulsePhase + 0.045f) % 1.0f

            if (isMasterOrbitActive) {
                val anchor = localPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.50f, 0.50f)
                val nextPos = if (localTeleportHoldFrames > 0) {
                    localTeleportHoldFrames--
                    latestLiveMasterPos
                } else if (isServiceRunning) {
                    val target = latestLiveMasterPos
                    SpeakerCoordinate(
                        x = localOrbitMaster.x + (target.x - localOrbitMaster.x) * 0.42f,
                        y = localOrbitMaster.y + (target.y - localOrbitMaster.y) * 0.42f
                    )
                } else {
                    orbitPhaseRad = Master360MotionEngine.advancePhase(
                        currentPhaseRad = orbitPhaseRad,
                        deltaMs = 33L,
                        speed = latestOrbitSpeed
                    )
                    val computed = Master360MotionEngine.computePosition(
                        phaseRad = orbitPhaseRad,
                        mode = latestEffectivePattern,
                        orbitRadius = latestOrbitRadius,
                        anchor = anchor,
                        audioFocus = latestFocusPoint,
                        aiResolvedPattern = latestEffectivePattern
                    )
                    dspAccumMs += 33L
                    if (dspAccumMs >= 80L) {
                        dspAccumMs = 0L
                        latestOnMasterTick(computed.x, computed.y)
                    }
                    computed
                }
                localOrbitMaster = nextPos

                trailFrame++
                if (trailFrame >= 2 && localTeleportHoldFrames == 0) {
                    trailFrame = 0
                    for (idx in (trailLen - 1) downTo 1) {
                        trailX[idx] = trailX[idx - 1]
                        trailY[idx] = trailY[idx - 1]
                    }
                    trailX[0] = nextPos.x
                    trailY[0] = nextPos.y
                    if (trailCount < trailLen) trailCount++
                }
            } else if (trailCount > 0) {
                trailCount = 0
            }

            delay(33L)
        }
    }

    val activeMasterNorm = when {
        draggingNodeKey == SpeakerNode.MASTER.key -> localPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.5f, 0.5f)
        isMasterOrbitActive -> localOrbitMaster
        else -> localPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.5f, 0.5f)
    }
    val latestActiveMasterNorm by rememberUpdatedState(activeMasterNorm)

    val envelopePath = remember { Path() }
    val orbitGuidePath = remember { Path() }
    val labelPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
        }
    }
    val pctPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
        }
    }
    val compassPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
        }
    }
    val objectTagPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
        }
    }
    // Pre-allocated zero-GC scratch arrays for live decoded sound-object markers (5 roles)
    val decodedObjX = remember { FloatArray(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.COUNT) }
    val decodedObjY = remember { FloatArray(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.COUNT) }
    val decodedObjConf = remember { FloatArray(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.COUNT) }
    val decodedObjGate = remember { BooleanArray(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.COUNT) }
    val decodedObjNodeOrd = remember { IntArray(com.example.dsp.InstrumentPositionDecoder.InstrumentRole.COUNT) }
    val musicObjShortTags = remember { arrayOf("BASS", "VOC", "INST", "AIR", "PAD") }
    val movieObjShortTags = remember { arrayOf("LFE", "DLG", "SFX", "ATM", "SCR") }

    val primaryColor = MaterialTheme.colorScheme.primary
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface
    val surfaceColor = MaterialTheme.colorScheme.surface
    val surfaceVariantColor = MaterialTheme.colorScheme.surfaceVariant
    val bgColor = MaterialTheme.colorScheme.background
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val emeraldColor = studioColors.liveEmerald
    val amberColor = studioColors.bypassAmber
    val borderColor = studioColors.cardBorder
    val mapDesc = stringResource(R.string.cd_speaker_map)

    val activeHudKey = draggingNodeKey ?: inspectedNodeKey

    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1.0f)
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(0.5.dp, borderColor, RoundedCornerShape(12.dp))
            .onSizeChanged { canvasSize = it }
            .semantics { contentDescription = mapDesc }
            .testTag("flow_map_canvas")
            .pointerInput(minTouchRadiusPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val hitKey = findHitSpeaker(
                        touch = down.position,
                        canvasSize = canvasSize,
                        positions = localPositions,
                        masterOverride = latestActiveMasterNorm,
                        minTouchRadiusPx = minTouchRadiusPx
                    ) ?: return@awaitEachGesture

                    inspectedNodeKey = hitKey
                    var isDragging = false
                    val startPos = down.position
                    val slop = viewConfiguration.touchSlop
                    var lastCoord = if (hitKey == SpeakerNode.MASTER.key) {
                        latestActiveMasterNorm
                    } else {
                        localPositions[hitKey] ?: SpeakerCoordinate(0.5f, 0.5f)
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                if (isDragging) {
                                    draggingNodeKey = null
                                    latestOnCommit(hitKey, lastCoord.x, lastCoord.y)
                                } else {
                                    latestOnToggle(hitKey)
                                }
                                break
                            }

                            val deltaFromStart = change.position - startPos
                            if (!isDragging && hypot(deltaFromStart.x, deltaFromStart.y) > slop) {
                                isDragging = true
                                draggingNodeKey = hitKey
                            }

                            if (isDragging) {
                                change.consume()
                                val w = canvasSize.width.toFloat().coerceAtLeast(1f)
                                val h = canvasSize.height.toFloat().coerceAtLeast(1f)
                                val nx = (change.position.x / w).coerceIn(0.08f, 0.92f)
                                val ny = (change.position.y / h).coerceIn(0.08f, 0.92f)
                                lastCoord = SpeakerCoordinate(nx, ny)
                                localPositions[hitKey] = lastCoord
                            }
                        }
                    } finally {
                        if (draggingNodeKey == hitKey) {
                            draggingNodeKey = null
                        }
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val maxRadius = min(w, h) * 0.415f

            // 1. Concentric Polar Distance Rings (25%, 50%, 75%, 100%) - crisp 0.5dp-1dp hairlines
            for (rIdx in RING_RATIOS.indices) {
                val r = maxRadius * RING_RATIOS[rIdx]
                drawCircle(
                    color = borderColor.copy(alpha = if (rIdx == 3) 0.9f else 0.55f),
                    radius = r,
                    center = Offset(cx, cy),
                    style = Stroke(width = if (rIdx == 3) 1.2f else 0.8f)
                )
            }

            // Polar cardinal & 45-degree acoustic axes
            for (deg in 0 until 180 step 45) {
                val rad = deg * (PI / 180.0)
                val dx = (maxRadius * cos(rad)).toFloat()
                val dy = (maxRadius * sin(rad)).toFloat()
                drawLine(
                    color = borderColor.copy(alpha = if (deg % 90 == 0) 0.65f else 0.35f),
                    start = Offset(cx - dx, cy - dy),
                    end = Offset(cx + dx, cy + dy),
                    strokeWidth = if (deg % 90 == 0) 1.0f else 0.75f
                )
            }

            // Compass degree labels (270° L and 90° R pushed outward & offset above midline so L/R node circles never overlap)
            compassPaint.textSize = 8.5.dp.toPx()
            compassPaint.color = mutedColor.copy(alpha = 0.75f).toArgbInt()
            val compassOffset = maxRadius + 15.dp.toPx()
            val sideLabelY = cy - 23.dp.toPx()
            drawContext.canvas.nativeCanvas.drawText("0° FRONT", cx, (cy - compassOffset).coerceAtLeast(11.dp.toPx()), compassPaint)
            drawContext.canvas.nativeCanvas.drawText("180° REAR", cx, (cy + compassOffset + 3.dp.toPx()).coerceAtMost(h - 4.dp.toPx()), compassPaint)
            drawContext.canvas.nativeCanvas.drawText("90° R", (cx + compassOffset + 2.dp.toPx()).coerceAtMost(w - 15.dp.toPx()), sideLabelY, compassPaint)
            drawContext.canvas.nativeCanvas.drawText("270° L", (cx - compassOffset - 2.dp.toPx()).coerceAtLeast(16.dp.toPx()), sideLabelY, compassPaint)

            val anchorNorm = localPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.5f, 0.5f)
            val anchorPt = Offset(anchorNorm.x * w, anchorNorm.y * h)
            val masterNorm = activeMasterNorm
            val masterPt = Offset(masterNorm.x * w, masterNorm.y * h)
            val routeFilterOn = customRoute.isNotEmpty()

            // 2. Matte 360° Soundstage Envelope Polygon
            envelopePath.reset()
            val widthScale = (0.76f + (spatialWidth.coerceIn(0.5f, 2.0f) - 0.5f) * 0.22f).coerceIn(0.75f, 1.15f)
            val depthScale = (0.85f + spatialDepth.coerceIn(0f, 1f) * 0.20f).coerceIn(0.85f, 1.08f)
            var startedPoly = false
            for (node in nodes) {
                if (node == SpeakerNode.MASTER || node.ring != 2) continue
                val isRouted = !routeFilterOn || customRoute.contains(node.key)
                if (!isRouted) continue
                val norm = localPositions[node.key] ?: continue
                val px = anchorPt.x + ((norm.x * w) - anchorPt.x) * widthScale
                val py = anchorPt.y + ((norm.y * h) - anchorPt.y) * depthScale
                if (!startedPoly) {
                    envelopePath.moveTo(px.coerceIn(0f, w), py.coerceIn(0f, h))
                    startedPoly = true
                } else {
                    envelopePath.lineTo(px.coerceIn(0f, w), py.coerceIn(0f, h))
                }
            }
            if (startedPoly) {
                envelopePath.close()
                drawPath(
                    path = envelopePath,
                    color = primaryColor.copy(alpha = 0.05f)
                )
                drawPath(
                    path = envelopePath,
                    color = primaryColor.copy(alpha = 0.24f),
                    style = Stroke(width = 1.dp.toPx())
                )
            }

            // 2b. Clean Matte Orbital Trajectory Guide & Crisp Path History (Zero Glow)
            if (isMasterOrbitActive) {
                if (effectiveOrbitPattern == MasterOrbitMode.FIGURE_8) {
                    orbitGuidePath.reset()
                    val steps = 48
                    val twoPi = (2.0 * PI).toFloat()
                    for (s in 0..steps) {
                        val p = (s.toFloat() / steps.toFloat()) * twoPi
                        val ptNorm = Master360MotionEngine.computePosition(
                            phaseRad = p,
                            mode = MasterOrbitMode.FIGURE_8,
                            orbitRadius = masterOrbitRadius,
                            anchor = anchorNorm
                        )
                        val ox = ptNorm.x * w
                        val oy = ptNorm.y * h
                        if (s == 0) orbitGuidePath.moveTo(ox, oy) else orbitGuidePath.lineTo(ox, oy)
                    }
                    orbitGuidePath.close()
                    drawPath(
                        path = orbitGuidePath,
                        color = primaryColor.copy(alpha = 0.25f),
                        style = Stroke(width = 1.dp.toPx())
                    )
                } else {
                    val rPx = masterOrbitRadius.coerceIn(0.08f, 0.34f) * min(w, h)
                    drawCircle(
                        color = primaryColor.copy(alpha = 0.25f),
                        radius = rPx,
                        center = anchorPt,
                        style = Stroke(width = 1.dp.toPx())
                    )
                }

                // Subtle anchor center crosshair dot
                drawCircle(
                    color = mutedColor.copy(alpha = 0.55f),
                    radius = 2.4.dp.toPx(),
                    center = anchorPt
                )

                // Clean crisp polyline motion history (zero soft bloom circles)
                if (trailCount > 1) {
                    for (tIdx in (trailCount - 1) downTo 1) {
                        val frac = 1f - (tIdx.toFloat() / trailLen.toFloat())
                        val startPt = Offset(trailX[tIdx] * w, trailY[tIdx] * h)
                        val endPt = Offset(trailX[tIdx - 1] * w, trailY[tIdx - 1] * h)
                        drawLine(
                            color = primaryColor.copy(alpha = (frac * 0.38f).coerceIn(0.08f, 0.38f)),
                            start = startPt,
                            end = endPt,
                            strokeWidth = (1.0f + frac * 1.4f).dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }

            // Clean Vector Teleport Transfer Line (zero burst bloom)
            val activeWarpOrigin = warpOrigin
            if (warpProgress < 1f && activeWarpOrigin != null) {
                val fade = (1f - warpProgress).coerceIn(0f, 1f)
                val originPt = Offset(activeWarpOrigin.x * w, activeWarpOrigin.y * h)
                drawLine(
                    color = primaryColor.copy(alpha = fade * 0.7f),
                    start = originPt,
                    end = masterPt,
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // 3. Subtle Pipe-Squeezing/Unsqueezing Audio Lines (zero glowing circles)
            val audioPowerLive = shouldAnimate && activeMasterPeakDb >= -75f
            val isMasterDisplaced = isMasterOrbitActive ||
                draggingNodeKey == SpeakerNode.MASTER.key ||
                hypot(masterNorm.x - 0.50f, masterNorm.y - 0.50f) > 0.04f
            val decoderActive = shouldAnimate &&
                !isBypassed &&
                StudioAudioRuntime.aiAutoEqActive &&
                StudioAudioRuntime.activeProfileSnapshot.soundSeparationEnabled
            val decoder = StudioAudioRuntime.instrumentDecoder
            for (i in nodes.indices) {
                val node = nodes[i]
                if (node == SpeakerNode.MASTER) continue
                val norm = localPositions[node.key] ?: continue
                val pt = Offset(norm.x * w, norm.y * h)
                val isRouted = !routeFilterOn || customRoute.contains(node.key)
                val isLocked = lockedNodes.contains(node.key)
                val basePct = (speakerNodePercentages[node.key] ?: 85).coerceIn(0, 100)
                val proxPct = Master360MotionEngine.computeProximityNodePercentage(
                    nodeKey = node.key,
                    masterX = masterNorm.x,
                    masterY = masterNorm.y,
                    speakerX = norm.x,
                    speakerY = norm.y,
                    basePct = basePct,
                    isRouted = isRouted,
                    isLocked = isLocked
                )
                val decodedPctDelta = if (decoderActive && isRouted && !isLocked) {
                    decoder.getNodePercentageDelta(node)
                } else {
                    0
                }
                val decodedBoost = if (decoderActive && isRouted && !isLocked) {
                    decoder.getNodeActivityBoost(node)
                } else {
                    0f
                }
                val pipeNodePct = (proxPct + decodedPctDelta).coerceIn(0, 100)
                val level = activeSpeakerLevels.getOrElse(i) { 0f }
                val nodeDb = activeSpeakerDbs.getOrElse(i) { -75f }
                val nodeLive = audioPowerLive && nodeDb >= -75f && pipeNodePct > 0
                val proximity = if (isMasterDisplaced && isRouted && pipeNodePct > 0) {
                    Master360MotionEngine.speakerProximityBoost(
                        masterX = masterNorm.x,
                        masterY = masterNorm.y,
                        speakerX = norm.x,
                        speakerY = norm.y
                    )
                } else {
                    0f
                }

                // Subtle squeeze/unsqueeze line thickness modulation when audio plays (boosted by decoded instrument activity)
                val squeezeMod = if ((nodeLive || isMasterOrbitActive || decodedBoost > 0.1f) && isRouted && pipeNodePct > 0) {
                    1.0f + 0.34f * sin((pulsePhase * 6.283185f) + i * 0.7f) * (0.28f + level + proximity * 0.4f + decodedBoost * 0.35f)
                } else {
                    1.0f
                }
                val pipeStroke = when {
                    !isRouted -> 0.8f
                    pipeNodePct == 0 -> 1.0f
                    else -> (1.6f + level * 3.0f + proximity * 2.2f + decodedBoost * 1.4f) * squeezeMod
                }
                val lineColor = when {
                    !isRouted -> borderColor.copy(alpha = 0.4f)
                    pipeNodePct == 0 -> borderColor.copy(alpha = 0.75f)
                    proximity > 0.52f -> emeraldColor.copy(alpha = (0.45f + proximity * 0.45f).coerceAtMost(0.9f))
                    else -> primaryColor.copy(alpha = (0.28f + level * 0.48f + proximity * 0.25f).coerceAtMost(0.88f))
                }
                drawLine(
                    color = lineColor,
                    start = masterPt,
                    end = pt,
                    strokeWidth = pipeStroke,
                    cap = StrokeCap.Round
                )

                // Subtle inline signal pulse bead moving along active pipes
                if ((nodeLive || (isMasterOrbitActive && proximity > 0.32f)) && isRouted && pipeNodePct > 0) {
                    val t = (pulsePhase + i * 0.08f) % 1.0f
                    val px = masterPt.x + (pt.x - masterPt.x) * t
                    val py = masterPt.y + (pt.y - masterPt.y) * t
                    drawCircle(
                        color = primaryColor.copy(alpha = (0.55f + proximity * 0.35f).coerceAtMost(0.9f)),
                        radius = (1.8f + level * 1.1f).dp.toPx(),
                        center = Offset(px, py)
                    )
                }
            }

            // 4. All 13 Interactive Matte Speaker Plates + Clean dB Meter Arcs (Zero Glow Haloes)
            val baseRadiusPx = 19.0.dp.toPx()
            val masterRadiusPx = 24.0.dp.toPx()
            labelPaint.textSize = 9.5.dp.toPx()
            pctPaint.textSize = 7.8.dp.toPx()

            for (i in nodes.indices) {
                val node = nodes[i]
                val isMaster = node == SpeakerNode.MASTER
                val norm = if (isMaster) masterNorm else (localPositions[node.key] ?: continue)
                val pt = Offset(norm.x * w, norm.y * h)
                val isRouted = !routeFilterOn || customRoute.contains(node.key)
                val isLocked = lockedNodes.contains(node.key)
                val basePct = (speakerNodePercentages[node.key] ?: 85).coerceIn(0, 100)
                val proxPct = Master360MotionEngine.computeProximityNodePercentage(
                    nodeKey = node.key,
                    masterX = masterNorm.x,
                    masterY = masterNorm.y,
                    speakerX = norm.x,
                    speakerY = norm.y,
                    basePct = basePct,
                    isRouted = isRouted,
                    isLocked = isLocked
                )
                val decodedPctDelta = if (!isMaster && decoderActive && isRouted && !isLocked) {
                    decoder.getNodePercentageDelta(node)
                } else {
                    0
                }
                val nodePct = (proxPct + decodedPctDelta).coerceIn(0, 100)
                val isConnectedActive = isRouted && nodePct > 0
                val isDragged = draggingNodeKey == node.key
                val isInspected = inspectedNodeKey == node.key
                val level = activeSpeakerLevels.getOrElse(i) { 0f }
                val nodeDb = activeSpeakerDbs.getOrElse(i) { -75f }
                val radius = if (isMaster) masterRadiusPx else baseRadiusPx
                val proximity = if (!isMaster && isMasterDisplaced && isConnectedActive) {
                    Master360MotionEngine.speakerProximityBoost(
                        masterX = masterNorm.x,
                        masterY = masterNorm.y,
                        speakerX = norm.x,
                        speakerY = norm.y
                    )
                } else {
                    0f
                }

                // Crisp hairline ring for active inspection/drag (zero blurred glow)
                if (isDragged || isInspected) {
                    drawCircle(
                        color = primaryColor,
                        radius = radius + 4.dp.toPx(),
                        center = pt,
                        style = Stroke(width = 1.dp.toPx())
                    )
                }

                val fillColor = when {
                    isDragged -> primaryColor
                    isMaster -> if (isConnectedActive) primaryContainer else surfaceVariantColor
                    proximity > 0.52f -> primaryContainer
                    isConnectedActive -> surfaceVariantColor
                    else -> surfaceColor
                }
                val strokeCol = when {
                    isDragged -> onSurfaceColor
                    isMaster -> if (isMasterOrbitActive) emeraldColor else primaryColor
                    proximity > 0.52f -> emeraldColor
                    isConnectedActive -> primaryColor
                    else -> borderColor
                }
                val strokeWidthPx = when {
                    isDragged || isMaster || proximity > 0.52f -> 1.5.dp.toPx()
                    isConnectedActive -> 1.0.dp.toPx()
                    else -> 0.75.dp.toPx()
                }

                drawCircle(color = fillColor, radius = radius, center = pt)
                drawCircle(
                    color = strokeCol,
                    radius = radius,
                    center = pt,
                    style = Stroke(width = strokeWidthPx)
                )

                // Crisp circular dB meter arc
                if (audioPowerLive && isConnectedActive && nodeDb >= -75f && level > 0.02f) {
                    val arcRadius = radius + 2.8.dp.toPx()
                    val sweep = level.coerceIn(0f, 1f) * 360f
                    drawArc(
                        color = if (isMaster || proximity > 0.52f) emeraldColor else primaryColor,
                        startAngle = -90f,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = Offset(pt.x - arcRadius, pt.y - arcRadius),
                        size = Size(arcRadius * 2f, arcRadius * 2f),
                        style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                // Crisp amber lock ring on manually locked speaker nodes
                if (lockedNodes.contains(node.key)) {
                    drawCircle(
                        color = amberColor,
                        radius = radius + 4.5.dp.toPx(),
                        center = pt,
                        style = Stroke(width = 1.dp.toPx())
                    )
                    drawCircle(
                        color = amberColor,
                        radius = 2.8.dp.toPx(),
                        center = Offset(pt.x + radius * 0.72f, pt.y - radius * 0.72f)
                    )
                }

                labelPaint.color = when {
                    isDragged -> android.graphics.Color.BLACK
                    isMaster && isConnectedActive -> primaryColor.toArgbInt()
                    isConnectedActive -> onSurfaceColor.toArgbInt()
                    else -> mutedColor.copy(alpha = 0.6f).toArgbInt()
                }
                pctPaint.color = when {
                    isDragged -> android.graphics.Color.BLACK
                    isConnectedActive -> emeraldColor.toArgbInt()
                    else -> mutedColor.copy(alpha = 0.55f).toArgbInt()
                }

                val pctLabel = if (!isRouted) "OFF" else CACHED_PCT_LABELS[nodePct.coerceIn(0, 100)]
                drawContext.canvas.nativeCanvas.drawText(
                    node.key,
                    pt.x,
                    pt.y - 1.0.dp.toPx(),
                    labelPaint
                )
                drawContext.canvas.nativeCanvas.drawText(
                    pctLabel,
                    pt.x,
                    pt.y + 8.8.dp.toPx(),
                    pctPaint
                )
            }

            // 5. Crisp Acoustic Focus Marker (zero glowing orb)
            val safeFocusX = if (activeAcousticFocusPoint.x.isFinite()) activeAcousticFocusPoint.x.coerceIn(0.08f, 0.92f) else 0.50f
            val safeFocusY = if (activeAcousticFocusPoint.y.isFinite()) activeAcousticFocusPoint.y.coerceIn(0.08f, 0.92f) else 0.50f
            val focusPt = Offset(
                x = safeFocusX * w,
                y = safeFocusY * h
            )
            if (audioPowerLive) {
                drawLine(
                    color = primaryColor.copy(alpha = 0.45f),
                    start = masterPt,
                    end = focusPt,
                    strokeWidth = 1.2.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = primaryColor,
                    radius = 5.dp.toPx(),
                    center = focusPt,
                    style = Stroke(width = 1.2.dp.toPx())
                )
                drawCircle(
                    color = emeraldColor,
                    radius = 2.2.dp.toPx(),
                    center = focusPt
                )

                // 6. Live Decoded Sound-Object Position Markers (Music + Movie/Cinema 3D placement)
                val decoder = StudioAudioRuntime.instrumentDecoder
                decoder.copyActiveObjectPositionsInto(
                    outX = decodedObjX,
                    outY = decodedObjY,
                    outConf = decodedObjConf,
                    outGate = decodedObjGate,
                    outNodeOrd = decodedObjNodeOrd
                )
                val tags = if (decoder.isMovieContextActive) movieObjShortTags else musicObjShortTags
                objectTagPaint.textSize = 7.5.dp.toPx()
                objectTagPaint.color = onSurfaceColor.toArgbInt()
                val markerRadius = 4.2.dp.toPx()
                for (rIdx in 0 until com.example.dsp.InstrumentPositionDecoder.InstrumentRole.COUNT) {
                    if (!decodedObjGate[rIdx] || decodedObjConf[rIdx] < com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE) {
                        continue
                    }
                    val rawOx = decodedObjX[rIdx]
                    val rawOy = decodedObjY[rIdx]
                    val ox = (if (rawOx.isFinite()) rawOx.coerceIn(0.08f, 0.92f) else 0.50f) * w
                    val oy = (if (rawOy.isFinite()) rawOy.coerceIn(0.08f, 0.92f) else 0.50f) * h
                    val objPt = Offset(ox, oy)
                    val markerColor = when (rIdx) {
                        1 -> emeraldColor // Vocals / Movie Dialogue (Center)
                        0 -> amberColor   // Sub / Kick / Movie LFE Explosion
                        else -> primaryColor
                    }
                    drawCircle(
                        color = surfaceColor,
                        radius = markerRadius + 1.2.dp.toPx(),
                        center = objPt
                    )
                    drawCircle(
                        color = markerColor,
                        radius = markerRadius,
                        center = objPt
                    )
                    drawContext.canvas.nativeCanvas.drawText(
                        tags[rIdx],
                        ox,
                        oy - markerRadius - 2.5.dp.toPx(),
                        objectTagPaint
                    )
                }
            }
        }

        // Floating Live Azimuth & Distance Gain HUD Pill during touch drag / inspection
        if (activeHudKey != null) {
            val masterNorm = activeMasterNorm
            val nodeNorm = if (activeHudKey == SpeakerNode.MASTER.key) masterNorm else localPositions[activeHudKey]
            val nodeInfo = nodes.firstOrNull { it.key == activeHudKey }
            if (nodeNorm != null && nodeInfo != null) {
                val dx = nodeNorm.x - masterNorm.x
                val dy = nodeNorm.y - masterNorm.y
                val distNorm = hypot(dx, dy)
                val azDeg = if (nodeInfo == SpeakerNode.MASTER) 0f else CoreTenBandDspEngine.computeAzimuthDegrees(dx, dy)
                val distGainDb = if (nodeInfo == SpeakerNode.MASTER) 0f else CoreTenBandDspEngine.computeDistanceGainDb(distNorm)
                val isNodeRouted = customRoute.isEmpty() || customRoute.contains(activeHudKey)
                val basePct = (speakerNodePercentages[activeHudKey] ?: 85).coerceIn(0, 100)
                val nodePct = Master360MotionEngine.computeProximityNodePercentage(
                    nodeKey = activeHudKey,
                    masterX = masterNorm.x,
                    masterY = masterNorm.y,
                    speakerX = nodeNorm.x,
                    speakerY = nodeNorm.y,
                    basePct = basePct,
                    isRouted = isNodeRouted,
                    isLocked = lockedNodes.contains(activeHudKey)
                )
                val nodeAllocText = if (!isNodeRouted) "OFF" else "$nodePct%"
                val distPct = ((distNorm / 0.42f).coerceIn(0f, 1.25f) * 100f).toInt()
                val hudText = if (nodeInfo == SpeakerNode.MASTER) {
                    val anchor = localPositions[SpeakerNode.MASTER.key] ?: SpeakerCoordinate(0.5f, 0.5f)
                    val cues = Master360MotionEngine.computeSurroundCues(nodeNorm.x, nodeNorm.y, anchor)
                    val dirLabel = Master360MotionEngine.formatDirectionLabel(cues.azimuthDeg, isMasterOrbitActive)
                    "MASTER $nodeAllocText • $dirLabel • X ${(nodeNorm.x * 100).toInt()}% Y ${(nodeNorm.y * 100).toInt()}%"
                } else {
                    String.format(
                        Locale.US,
                        "%s %s • %+.0f° Az • %d%% • %+.1f dB",
                        nodeInfo.key,
                        nodeAllocText,
                        azDeg,
                        distPct,
                        distGainDb
                    )
                }
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp, start = 12.dp, end = 12.dp)
                        .testTag("speaker_map_hud_pill"),
                    shape = RoundedCornerShape(999.dp),
                    color = surfaceColor,
                    border = BorderStroke(
                        0.5.dp,
                        if (draggingNodeKey != null) emeraldColor else primaryColor
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (draggingNodeKey != null) "MOVING" else "NODE",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (draggingNodeKey != null) emeraldColor else primaryColor
                        )
                        Text(
                            text = hudText,
                            style = MaterialTheme.typography.labelSmall,
                            color = onSurfaceColor
                        )
                    }
                }
            }
        }
    }
}

private fun findHitSpeaker(
    touch: Offset,
    canvasSize: IntSize,
    positions: Map<String, SpeakerCoordinate>,
    masterOverride: SpeakerCoordinate?,
    minTouchRadiusPx: Float
): String? {
    val w = canvasSize.width.toFloat().coerceAtLeast(1f)
    val h = canvasSize.height.toFloat().coerceAtLeast(1f)
    val hitRadius = max(min(w, h) * 0.085f, minTouchRadiusPx)
    var closestKey: String? = null
    var closestDist = Float.MAX_VALUE

    for ((key, rawNorm) in positions) {
        val norm = if (key == SpeakerNode.MASTER.key && masterOverride != null) masterOverride else rawNorm
        val dx = touch.x - (norm.x * w)
        val dy = touch.y - (norm.y * h)
        val d = hypot(dx, dy)
        if (d <= hitRadius && d < closestDist) {
            closestDist = d
            closestKey = key
        }
    }
    return closestKey
}

private fun Color.toArgbInt(): Int {
    val a = (alpha * 255f).toInt().coerceIn(0, 255)
    val r = (red * 255f).toInt().coerceIn(0, 255)
    val g = (green * 255f).toInt().coerceIn(0, 255)
    val b = (blue * 255f).toInt().coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}
