package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.model.StudioPreset
import com.example.ui.theme.LocalStudioColors
import kotlin.math.hypot

/**
 * Interactive 2-column minimalist matte preset grid for `INDUSTRY & USER PRESETS`:
 * - Short tap applies any preset immediately.
 * - Flat matte `#1C202A` tiles (`#1E2D3D` fill + `#38BDF8` hairline border when active).
 * - User presets always expose a subtle trash icon for quick deletion, and long-pressing
 *   any preset opens full 2D drag reordering & delete mode across all cards.
 */
@Composable
fun ReorderablePresetsGrid(
    presets: List<StudioPreset>,
    activeMatchedPresetTitle: String?,
    smartAutoActive: Boolean,
    currentProfileName: String,
    userOverrodePresets: Boolean,
    isArrangeMode: Boolean,
    focusedPresetId: String?,
    onEnterArrangeMode: (String) -> Unit,
    onApplyPreset: (StudioPreset) -> Unit,
    onRequestDeletePreset: (StudioPreset) -> Unit,
    onReorderPreset: (draggedId: String, targetId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current

    var gridRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val cardBounds = remember { mutableStateMapOf<String, Rect>() }

    var draggingPresetId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var hoverTargetId by remember { mutableStateOf<String?>(null) }

    val latestPresets by rememberUpdatedState(presets)
    val latestOnEnterArrange by rememberUpdatedState(onEnterArrangeMode)
    val latestOnReorder by rememberUpdatedState(onReorderPreset)

    fun resolveDropTarget(draggedId: String, currentOffset: Offset): String? {
        val origin = cardBounds[draggedId] ?: return null
        val draggedCenter = origin.center + currentOffset
        val visibleIds = latestPresets.map { it.id }

        for (candidateId in visibleIds) {
            if (candidateId == draggedId) continue
            val rect = cardBounds[candidateId] ?: continue
            if (rect.contains(draggedCenter)) return candidateId
        }

        if (hypot(currentOffset.x, currentOffset.y) < 28f) return null
        var bestId: String? = null
        var bestDist = Float.MAX_VALUE
        val maxSnapDist = (origin.width.coerceAtLeast(120f)) * 2.1f
        for (candidateId in visibleIds) {
            if (candidateId == draggedId) continue
            val rect = cardBounds[candidateId] ?: continue
            val d = hypot(draggedCenter.x - rect.center.x, draggedCenter.y - rect.center.y)
            if (d < bestDist && d <= maxSnapDist) {
                bestDist = d
                bestId = candidateId
            }
        }
        return bestId
    }

    fun startDrag(presetId: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        latestOnEnterArrange(presetId)
        draggingPresetId = presetId
        dragOffset = Offset.Zero
        hoverTargetId = null
    }

    fun updateDrag(presetId: String, delta: Offset) {
        if (draggingPresetId != presetId) return
        val nextOffset = dragOffset + delta
        dragOffset = nextOffset
        val nextHover = resolveDropTarget(presetId, nextOffset)
        if (nextHover != hoverTargetId) {
            hoverTargetId = nextHover
            if (nextHover != null) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    fun finishDrag(presetId: String, commit: Boolean) {
        if (draggingPresetId != presetId) return
        val target = hoverTargetId
        if (commit && target != null && target != presetId) {
            latestOnReorder(presetId, target)
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        draggingPresetId = null
        dragOffset = Offset.Zero
        hoverTargetId = null
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords -> gridRootCoords = coords }
            .testTag("reorderable_presets_grid")
    ) {
        val rowPairs = remember(presets) { presets.chunked(2) }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            rowPairs.forEach { pair ->
                val rowHasDragging = pair.any { it.id == draggingPresetId }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (rowHasDragging) 10f else 0f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { preset ->
                        androidx.compose.runtime.key(preset.id) {
                        val isActive = activeMatchedPresetTitle == preset.title ||
                            (!smartAutoActive && currentProfileName == preset.title)
                        val isAiChosen = isActive && smartAutoActive && !userOverrodePresets
                        val isDragging = draggingPresetId == preset.id
                        val isDropTarget = hoverTargetId == preset.id
                        val isFocused = isArrangeMode && focusedPresetId == preset.id

                        val animatedScale by animateFloatAsState(
                            targetValue = when {
                                isDragging -> 1.03f
                                isDropTarget -> 0.97f
                                else -> 1.0f
                            },
                            animationSpec = spring(stiffness = 450f, dampingRatio = 0.8f),
                            label = "preset_card_scale"
                        )

                        val accentColor = if (isAiChosen) studioColors.liveEmerald else MaterialTheme.colorScheme.primary
                        val containerColor = when {
                            isDragging -> MaterialTheme.colorScheme.primaryContainer
                            isAiChosen -> studioColors.liveEmeraldContainer.copy(alpha = 0.78f)
                            isActive -> MaterialTheme.colorScheme.primaryContainer
                            isDropTarget -> studioColors.liveEmeraldContainer
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        }
                        val borderColor = when {
                            isDragging -> MaterialTheme.colorScheme.primary
                            isAiChosen -> studioColors.liveEmerald
                            isActive -> accentColor
                            isDropTarget -> studioColors.liveEmerald
                            isFocused -> MaterialTheme.colorScheme.error
                            isArrangeMode -> studioColors.bypassAmber.copy(alpha = 0.7f)
                            else -> studioColors.cardBorder
                        }
                        val borderWidth = when {
                            isAiChosen -> 1.25.dp
                            isDragging || isDropTarget || isFocused || isActive -> 0.75.dp
                            else -> 0.5.dp
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .zIndex(if (isDragging) 20f else 0f)
                                .onGloballyPositioned { coords ->
                                    val root = gridRootCoords
                                    if (root != null && root.isAttached && coords.isAttached) {
                                        cardBounds[preset.id] = root.localBoundingBoxOf(coords, clipBounds = false)
                                    }
                                }
                                .graphicsLayer {
                                    if (isDragging) {
                                        translationX = dragOffset.x
                                        translationY = dragOffset.y
                                        shadowElevation = 12f
                                        alpha = 0.96f
                                    }
                                    scaleX = animatedScale
                                    scaleY = animatedScale
                                }
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = containerColor,
                                border = BorderStroke(borderWidth, borderColor),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pointerInput(preset.id) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { startDrag(preset.id) },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                updateDrag(preset.id, dragAmount)
                                            },
                                            onDragEnd = { finishDrag(preset.id, commit = true) },
                                            onDragCancel = { finishDrag(preset.id, commit = false) }
                                        )
                                    }
                                    .clickable {
                                        if (!isArrangeMode) {
                                            onApplyPreset(preset)
                                        } else {
                                            onEnterArrangeMode(preset.id)
                                        }
                                    }
                                    .testTag("preset_${preset.id}")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    // Top Row: Status dot + Title + Lock
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (isActive) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(6.dp)
                                                        .clip(CircleShape)
                                                        .background(studioColors.liveEmerald)
                                                )
                                            }
                                            Text(
                                                text = preset.title,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isActive || isDragging) accentColor else MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (isAiChosen && !isArrangeMode) {
                                            Spacer(Modifier.width(4.dp))
                                            Surface(
                                                color = studioColors.liveEmerald.copy(alpha = 0.16f),
                                                shape = RoundedCornerShape(999.dp),
                                                border = BorderStroke(0.5.dp, studioColors.liveEmerald.copy(alpha = 0.65f)),
                                                modifier = Modifier.testTag("ai_chosen_badge_${preset.id}")
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.AutoAwesome,
                                                        contentDescription = "AI chosen preset",
                                                        tint = studioColors.liveEmerald,
                                                        modifier = Modifier.size(10.dp)
                                                    )
                                                    Text(
                                                        text = "AI",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = studioColors.liveEmerald
                                                    )
                                                }
                                            }
                                        } else if (isActive && userOverrodePresets && !isArrangeMode) {
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                imageVector = Icons.Filled.Lock,
                                                contentDescription = "Manual preset lock",
                                                tint = studioColors.bypassAmber,
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }
                                    }

                                    Text(
                                        text = if (isDropTarget) "Drop here to place" else preset.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isDropTarget) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = if (isDropTarget) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    // Bottom Row: Category tag + Subtle Trash on User Presets / Arrange Mode Handles
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (preset.isUserPreset) "USER" else preset.category.uppercase(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (preset.isUserPreset) {
                                                accentColor
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                                            }
                                        )

                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            AnimatedVisibility(
                                                visible = isArrangeMode,
                                                enter = fadeIn(),
                                                exit = fadeOut()
                                            ) {
                                                Box(
                                                    contentAlignment = Alignment.Center,
                                                    modifier = Modifier
                                                        .size(48.dp)
                                                        .pointerInput(preset.id) {
                                                            detectDragGestures(
                                                                onDragStart = { startDrag(preset.id) },
                                                                onDrag = { change, dragAmount ->
                                                                    change.consume()
                                                                    updateDrag(preset.id, dragAmount)
                                                                },
                                                                onDragEnd = { finishDrag(preset.id, commit = true) },
                                                                onDragCancel = { finishDrag(preset.id, commit = false) }
                                                            )
                                                        }
                                                        .testTag("drag_preset_${preset.id}")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.DragIndicator,
                                                        contentDescription = "Drag to move ${preset.title}",
                                                        tint = accentColor,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }

                                            if (isArrangeMode || preset.isUserPreset) {
                                                IconButton(
                                                    onClick = { onRequestDeletePreset(preset) },
                                                    modifier = Modifier
                                                        .size(48.dp)
                                                        .testTag("delete_preset_${preset.id}")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.DeleteOutline,
                                                        contentDescription = "Delete preset ${preset.title}",
                                                        tint = if (isArrangeMode) {
                                                            MaterialTheme.colorScheme.error
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurfaceVariant
                                                        },
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
