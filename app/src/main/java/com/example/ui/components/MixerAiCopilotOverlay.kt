package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dsp.RemixCopilotManifold100T
import com.example.model.MixerAiChatMessage
import com.example.model.MixerAiCopilotState
import com.example.model.RemixQuickAction
import com.example.model.RemixSuggestionPlan
import com.example.ui.theme.LocalStudioColors
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Full-screen Free-Draggable, Collapsible Matte Studio-Hardware Floating Box for the 100T AI Remix Copilot.
 *
 * Design rules:
 * - Strictly matte dark hardware surface, `1.dp` subtle border, zero neon glow/blur.
 * - Sits in a full-screen `Box(Modifier.fillMaxSize())` above the mixer, measures both
 *   `containerSize` and `overlaySize` via `Modifier.onSizeChanged`, and clamps `(offsetX, offsetY)`
 *   to `0f..(containerSize - overlaySize)` on every drag AND on expand/collapse/chat transitions so
 *   it drags freely anywhere on screen and NEVER clips off the bottom or edges.
 * - Header includes the Autonomous `AI DJ` toggle, Master `AI Access` toggle, Chat toggle, and Collapse (`—`).
 */
@Composable
fun MixerAiCopilotOverlay(
    copilotState: MixerAiCopilotState,
    maxContainerWidth: Dp,
    maxContainerHeight: Dp,
    onToggleMasterAiAccess: (Boolean) -> Unit,
    onSetExpanded: (Boolean) -> Unit,
    onToggleChatOpen: () -> Unit,
    onApplyQuickAction: (RemixQuickAction) -> Unit,
    onApplyPlan: (RemixSuggestionPlan) -> Unit,
    onSendChatMessage: (String) -> Unit,
    onToggleAiDj: (Boolean) -> Unit = {},
    onCalibrateWeights: () -> Unit = {},
    onResetWeights: () -> Unit = {},
    onSaveByokConfig: (providerId: String, apiKey: String, modelName: String, endpointUrl: String) -> Unit = { _, _, _, _ -> },
    onClearByokConfig: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val density = LocalDensity.current

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var overlaySize by remember { mutableStateOf(IntSize.Zero) }
    var offsetX by rememberSaveable { mutableFloatStateOf(0f) }
    var offsetY by rememberSaveable { mutableFloatStateOf(0f) }
    var hasInitializedPosition by rememberSaveable { mutableStateOf(false) }

    val latestContainerSize by rememberUpdatedState(containerSize)
    val latestOverlaySize by rememberUpdatedState(overlaySize)

    val marginPx = with(density) { 8.dp.toPx() }
    val initialTopPx = with(density) { 46.dp.toPx() }

    // Initialize near top-right once measured, and dynamically re-clamp on any container/overlay resize
    // (including collapse/expand, chat open/close, and orientation changes) so nothing ever clips off screen.
    LaunchedEffect(
        containerSize,
        overlaySize,
        copilotState.isFloatingBoxExpanded,
        copilotState.isChatOpen
    ) {
        if (containerSize.width > 0 && containerSize.height > 0 && overlaySize.width > 0 && overlaySize.height > 0) {
            val maxX = (containerSize.width - overlaySize.width).coerceAtLeast(0).toFloat()
            val maxY = (containerSize.height - overlaySize.height).coerceAtLeast(0).toFloat()
            if (!hasInitializedPosition) {
                offsetX = (maxX - marginPx).coerceIn(0f, maxX)
                offsetY = initialTopPx.coerceIn(0f, maxY)
                hasInitializedPosition = true
            } else {
                offsetX = offsetX.coerceIn(0f, maxX)
                offsetY = offsetY.coerceIn(0f, maxY)
            }
        }
    }

    val measuredWidthDp = if (containerSize.width > 0) {
        with(density) { containerSize.width.toDp() }
    } else {
        maxContainerWidth
    }
    val measuredHeightDp = if (containerSize.height > 0) {
        with(density) { containerSize.height.toDp() }
    } else {
        maxContainerHeight
    }

    val expandedWidth = (measuredWidthDp - 16.dp).coerceIn(264.dp, 396.dp)
    val maxBoxHeight = (measuredHeightDp - 12.dp).coerceAtLeast(168.dp)
    val isShortLandscape = measuredHeightDp < 440.dp

    val dragModifier = Modifier.pointerInput(Unit) {
        detectDragGestures { change, dragAmount ->
            change.consume()
            val maxX = (latestContainerSize.width - latestOverlaySize.width).coerceAtLeast(0).toFloat()
            val maxY = (latestContainerSize.height - latestOverlaySize.height).coerceAtLeast(0).toFloat()
            offsetX = (offsetX + dragAmount.x).coerceIn(0f, maxX)
            offsetY = (offsetY + dragAmount.y).coerceIn(0f, maxY)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .testTag("ai_copilot_fullscreen_host")
    ) {
        if (!copilotState.isFloatingBoxExpanded) {
            // Collapsed compact matte pill: freely draggable anywhere on screen, taps expand cleanly
            val pillAccent = when {
                copilotState.aiDjAutonomousEnabled -> studioColors.bypassAmber
                copilotState.aiFullAccessEnabled -> studioColors.liveEmerald
                else -> studioColors.cardBorder
            }
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, pillAccent),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                    .onSizeChanged { overlaySize = it }
                    .then(dragModifier)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSetExpanded(true) }
                    .testTag("ai_copilot_collapsed_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    copilotState.aiDjAutonomousEnabled -> studioColors.bypassAmber
                                    copilotState.aiFullAccessEnabled -> studioColors.liveEmerald
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                }
                            )
                    )
                    Text(
                        text = if (copilotState.aiDjAutonomousEnabled) "AI DJ • 100T" else "AI Remix • 100T",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    Text(
                        text = when {
                            copilotState.aiDjAutonomousEnabled -> copilotState.aiDjPhase.shortTag
                            copilotState.aiFullAccessEnabled -> "ON"
                            else -> "OFF"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = when {
                            copilotState.aiDjAutonomousEnabled -> studioColors.bypassAmber
                            copilotState.aiFullAccessEnabled -> studioColors.liveEmerald
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1
                    )
                }
            }
            return@Box
        }

        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
                1.dp,
                if (copilotState.aiDjAutonomousEnabled) studioColors.bypassAmber else studioColors.cardBorder
            ),
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .onSizeChanged { overlaySize = it }
                .widthIn(min = 264.dp, max = expandedWidth)
                .heightIn(max = maxBoxHeight)
                .testTag("ai_copilot_floating_box")
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 1. Header Row (Draggable): Handle | Title | AI DJ | AI Access | Chat | Collapse
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .then(dragModifier)
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.DragIndicator,
                        contentDescription = "Drag AI Remix Copilot box",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )

                    Text(
                        text = "AI 100T",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    // Autonomous 100T AI DJ toggle chip
                    val aiDjOn = copilotState.aiDjAutonomousEnabled
                    Surface(
                        color = if (aiDjOn) {
                            studioColors.bypassAmber.copy(alpha = 0.22f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(
                            1.dp,
                            if (aiDjOn) studioColors.bypassAmber else studioColors.cardBorder
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onToggleAiDj(!aiDjOn) }
                            .testTag("ai_copilot_ai_dj_toggle")
                    ) {
                        Text(
                            text = if (aiDjOn) "AI DJ: ON" else "AI DJ",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = if (aiDjOn) {
                                studioColors.bypassAmber
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }

                    // Master AI Access ON / OFF toggle button
                    val accessOn = copilotState.aiFullAccessEnabled
                    Surface(
                        color = if (accessOn) {
                            studioColors.liveEmerald.copy(alpha = 0.20f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(
                            1.dp,
                            if (accessOn) studioColors.liveEmerald else studioColors.cardBorder
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onToggleMasterAiAccess(!accessOn) }
                            .testTag("ai_copilot_master_access_toggle")
                    ) {
                        Text(
                            text = if (accessOn) "Access: ON" else "Access: OFF",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = if (accessOn) {
                                studioColors.liveEmerald
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }

                    // Chat toggle icon
                    Surface(
                        color = if (copilotState.isChatOpen) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(
                            1.dp,
                            if (copilotState.isChatOpen) MaterialTheme.colorScheme.primary else studioColors.cardBorder
                        ),
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onToggleChatOpen)
                            .testTag("ai_copilot_chat_toggle")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Chat,
                                contentDescription = "Toggle AI Remix Chat",
                                tint = if (copilotState.isChatOpen) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    // Collapse (—) button
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, studioColors.cardBorder),
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onSetExpanded(false) }
                            .testTag("ai_copilot_collapse_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Remove,
                                contentDescription = "Collapse AI Remix Copilot",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = studioColors.cardBorder)

                // 2. Live 1-Line "AI Thinking" & Audio Ears Strip (visible when AI DJ is ON or active clash)
                val ears = copilotState.earsTelemetry
                val thinkingText = copilotState.aiThinkingLine.ifBlank {
                    if (ears.updateCounter > 0L) {
                        String.format(
                            Locale.US,
                            "Ears • BassClash %.2f • VocClash %.2f • Mud %.2f • Ep %d",
                            ears.bassClashScore,
                            ears.vocalClashScore,
                            ears.mudScore,
                            copilotState.trainingEpisodes
                        )
                    } else {
                        ""
                    }
                }
                if (thinkingText.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (copilotState.aiDjAutonomousEnabled) {
                                    studioColors.bypassAmber.copy(alpha = 0.12f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                }
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("ai_copilot_thinking_line"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (copilotState.aiDjAutonomousEnabled) {
                                        studioColors.bypassAmber
                                    } else {
                                        studioColors.liveEmerald
                                    }
                                )
                        )
                        Text(
                            text = thinkingText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = if (copilotState.aiDjAutonomousEnabled) {
                                studioColors.bypassAmber
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (copilotState.aiDjAutonomousEnabled) {
                            Text(
                                text = copilotState.aiDjStyle.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                                    .testTag("ai_copilot_style_badge")
                            )
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = studioColors.cardBorder)
                }

                // 3. Scrollable Body (keeps chat input strictly inside viewport on compact landscape screens)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    val suggestion = copilotState.activeSuggestion
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = if (isShortLandscape) 4.dp else 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Tune,
                                contentDescription = null,
                                tint = if (copilotState.aiFullAccessEnabled) {
                                    studioColors.liveEmerald
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = if (suggestion != null) {
                                    "${suggestion.archetypeLabel} • #${RemixCopilotManifold100T.formatPresetId(suggestion.presetId100T)}"
                                } else {
                                    "100T Remix Engine • Ready"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, studioColors.cardBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_copilot_suggestion_readout")
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = suggestion?.summary?.takeIf { it.isNotBlank() }
                                        ?: "Adjust VOC, DRM, or HRM to compute live complementary EQ & LPF/HPF settings.",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        lineHeight = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = if (isShortLandscape && copilotState.isChatOpen) 1 else 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!isShortLandscape || !copilotState.isChatOpen) {
                                    suggestion?.deltaLines?.take(2)?.forEach { line ->
                                        Text(
                                            text = line,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 9.sp,
                                                lineHeight = 12.sp
                                            ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        // Quick Suggestion Buttons Row (Horizontal Scrollable Matte Chips)
                        val quickActions = suggestion?.quickActions.orEmpty()
                        if (quickActions.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .testTag("ai_copilot_quick_chips_row"),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                quickActions.forEachIndexed { idx, action ->
                                    val isPrimary = idx == 0
                                    Surface(
                                        color = if (isPrimary) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                        shape = RoundedCornerShape(6.dp),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isPrimary) MaterialTheme.colorScheme.primary else studioColors.cardBorder
                                        ),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { onApplyQuickAction(action) }
                                            .testTag("ai_copilot_chip_${action.id}")
                                    ) {
                                        Text(
                                            text = action.label,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 9.sp,
                                                fontWeight = if (isPrimary) FontWeight.Bold else FontWeight.Medium
                                            ),
                                            color = if (isPrimary) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Compact Self-Training Critic Telemetry + Calibrate / Reset / Cloud BYOK Strip
                        var showByokDrawer by rememberSaveable { mutableStateOf(false) }
                        var byokProviderInput by rememberSaveable(copilotState.byokProviderId) {
                            mutableStateOf(copilotState.byokProviderId)
                        }
                        var byokKeyInput by rememberSaveable { mutableStateOf("") }
                        var byokModelInput by rememberSaveable(copilotState.byokModelName) {
                            mutableStateOf(copilotState.byokModelName)
                        }
                        var byokEndpointInput by rememberSaveable(copilotState.byokEndpointUrl) {
                            mutableStateOf(copilotState.byokEndpointUrl)
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = "Ep ${copilotState.trainingEpisodes} • Q ${(copilotState.lastMixQualityScore * 100f).toInt()}%",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("ai_copilot_weights_readout")
                            )
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(5.dp),
                                border = BorderStroke(1.dp, studioColors.cardBorder),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .clickable(onClick = onCalibrateWeights)
                                    .testTag("ai_copilot_calibrate_weights_button")
                            ) {
                                Text(
                                    text = "Calibrate",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = studioColors.liveEmerald,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(5.dp),
                                border = BorderStroke(1.dp, studioColors.cardBorder),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .clickable(onClick = onResetWeights)
                                    .testTag("ai_copilot_reset_weights_button")
                            ) {
                                Text(
                                    text = "Reset Wt",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 8.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                            Surface(
                                color = if (copilotState.hasByokKey) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                shape = RoundedCornerShape(5.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (copilotState.hasByokKey) MaterialTheme.colorScheme.primary else studioColors.cardBorder
                                ),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .clickable { showByokDrawer = !showByokDrawer }
                                    .testTag("ai_copilot_byok_toggle")
                            ) {
                                Text(
                                    text = if (copilotState.hasByokKey) {
                                        "BYOK: ${copilotState.byokProviderLabel}"
                                    } else {
                                        "Local 100T • +Key"
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = if (copilotState.hasByokKey) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }

                        if (showByokDrawer) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                                shape = RoundedCornerShape(7.dp),
                                border = BorderStroke(1.dp, studioColors.cardBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_copilot_byok_drawer")
                            ) {
                                Column(
                                    modifier = Modifier.padding(7.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        listOf("gemini" to "Gemini", "openai_compat" to "OpenAI-Compat").forEach { (id, label) ->
                                            val selected = byokProviderInput == id
                                            Surface(
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                                } else {
                                                    MaterialTheme.colorScheme.surface
                                                },
                                                shape = RoundedCornerShape(5.dp),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (selected) MaterialTheme.colorScheme.primary else studioColors.cardBorder
                                                ),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(5.dp))
                                                    .clickable {
                                                        byokProviderInput = id
                                                        byokModelInput = if (id == "gemini") "gemini-2.5-flash" else "gpt-4o-mini"
                                                    }
                                            ) {
                                                Text(
                                                    text = label,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 8.sp,
                                                        fontWeight = FontWeight.Bold
                                                    ),
                                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                                )
                                            }
                                        }
                                        if (copilotState.hasByokKey) {
                                            Text(
                                                text = copilotState.byokMaskedKey,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 8.sp
                                                ),
                                                color = studioColors.liveEmerald,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    // API key field (masked visually)
                                    Surface(
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = RoundedCornerShape(5.dp),
                                        border = BorderStroke(1.dp, studioColors.cardBorder),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(28.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(horizontal = 7.dp),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            if (byokKeyInput.isEmpty()) {
                                                Text(
                                                    text = if (copilotState.hasByokKey) {
                                                        "Saved: ${copilotState.byokMaskedKey} (enter to replace)"
                                                    } else {
                                                        "Paste optional API key (stored locally only)"
                                                    },
                                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            BasicTextField(
                                                value = byokKeyInput,
                                                onValueChange = { byokKeyInput = it },
                                                singleLine = true,
                                                visualTransformation = PasswordVisualTransformation(),
                                                textStyle = MaterialTheme.typography.labelSmall.copy(
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 10.sp
                                                ),
                                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .testTag("ai_copilot_byok_key_input")
                                            )
                                        }
                                    }

                                    // Model name field
                                    Surface(
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = RoundedCornerShape(5.dp),
                                        border = BorderStroke(1.dp, studioColors.cardBorder),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(26.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(horizontal = 7.dp),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            if (byokModelInput.isEmpty()) {
                                                Text(
                                                    text = "Model (e.g. gemini-2.5-flash / gpt-4o-mini)",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1
                                                )
                                            }
                                            BasicTextField(
                                                value = byokModelInput,
                                                onValueChange = { byokModelInput = it },
                                                singleLine = true,
                                                textStyle = MaterialTheme.typography.labelSmall.copy(
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 9.sp
                                                ),
                                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }

                                    if (byokProviderInput == "openai_compat") {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surface,
                                            shape = RoundedCornerShape(5.dp),
                                            border = BorderStroke(1.dp, studioColors.cardBorder),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(26.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .padding(horizontal = 7.dp),
                                                contentAlignment = Alignment.CenterStart
                                            ) {
                                                if (byokEndpointInput.isEmpty()) {
                                                    Text(
                                                        text = "HTTPS Endpoint (default api.openai.com/v1/chat/completions)",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                BasicTextField(
                                                    value = byokEndpointInput,
                                                    onValueChange = { byokEndpointInput = it },
                                                    singleLine = true,
                                                    textStyle = MaterialTheme.typography.labelSmall.copy(
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 9.sp
                                                    ),
                                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Surface(
                                            color = studioColors.liveEmerald.copy(alpha = 0.20f),
                                            shape = RoundedCornerShape(5.dp),
                                            border = BorderStroke(1.dp, studioColors.liveEmerald),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(5.dp))
                                                .clickable {
                                                    onSaveByokConfig(
                                                        byokProviderInput,
                                                        byokKeyInput,
                                                        byokModelInput,
                                                        byokEndpointInput
                                                    )
                                                    byokKeyInput = ""
                                                }
                                                .testTag("ai_copilot_byok_save_button")
                                        ) {
                                            Text(
                                                text = "Save Key",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold
                                                ),
                                                color = studioColors.liveEmerald,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }

                                        if (copilotState.hasByokKey) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.surface,
                                                shape = RoundedCornerShape(5.dp),
                                                border = BorderStroke(1.dp, studioColors.cardBorder),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(5.dp))
                                                    .clickable {
                                                        byokKeyInput = ""
                                                        onClearByokConfig()
                                                    }
                                                    .testTag("ai_copilot_byok_clear_button")
                                            ) {
                                                Text(
                                                    text = "Clear Key",
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 9.sp
                                                    ),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }

                                    copilotState.cloudReplyError?.let { err ->
                                        Text(
                                            text = err,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                                            color = studioColors.bypassAmber,
                                            maxLines = 2
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 4. Expandable Local AI Chat Panel
                    if (copilotState.isChatOpen) {
                        HorizontalDivider(thickness = 1.dp, color = studioColors.cardBorder)
                        CopilotChatSection(
                            messages = copilotState.chatHistory,
                            aiFullAccessEnabled = copilotState.aiFullAccessEnabled,
                            compactHeight = isShortLandscape,
                            isCloudLoading = copilotState.isCloudReplyLoading,
                            cloudNotice = copilotState.cloudReplyError,
                            onApplyPlan = onApplyPlan,
                            onSendChatMessage = onSendChatMessage
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CopilotChatSection(
    messages: List<MixerAiChatMessage>,
    aiFullAccessEnabled: Boolean,
    compactHeight: Boolean,
    isCloudLoading: Boolean = false,
    cloudNotice: String? = null,
    onApplyPlan: (RemixSuggestionPlan) -> Unit,
    onSendChatMessage: (String) -> Unit
) {
    val studioColors = LocalStudioColors.current
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    val starterPrompts = remember {
        listOf(
            "Deck 1 vocals with Deck 2 beat",
            "Smooth bass swap",
            "Less mud",
            "Build up",
            "Club drop",
            "Reset"
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = if (compactHeight) 4.dp else 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (messages.isEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                starterPrompts.forEach { prompt ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, studioColors.cardBorder),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onSendChatMessage(prompt) }
                    ) {
                        Text(
                            text = prompt,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp, max = if (compactHeight) 74.dp else 124.dp)
                    .testTag("ai_copilot_chat_list"),
                contentPadding = PaddingValues(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(items = messages, key = { it.id }) { msg ->
                    val isUser = msg.isFromUser
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                    ) {
                        Surface(
                            color = if (isUser) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(7.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isUser) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else studioColors.cardBorder
                            ),
                            modifier = Modifier.widthIn(max = 320.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = msg.text,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 10.sp,
                                        lineHeight = 13.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                val plan = msg.plan
                                if (!isUser && plan != null) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Surface(
                                            color = studioColors.liveEmerald.copy(alpha = 0.18f),
                                            shape = RoundedCornerShape(5.dp),
                                            border = BorderStroke(1.dp, studioColors.liveEmerald),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(5.dp))
                                                .clickable { onApplyPlan(plan) }
                                                .testTag("ai_copilot_chat_apply_${msg.id}")
                                        ) {
                                            Text(
                                                text = if (msg.autoApplied) "Re-Apply" else "Apply",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold
                                                ),
                                                color = studioColors.liveEmerald,
                                                maxLines = 1,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                            )
                                        }
                                        if (msg.autoApplied) {
                                            Text(
                                                text = "Auto-applied",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 8.sp
                                                ),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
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

        if (isCloudLoading) {
            Text(
                text = "Cloud BYOK thinking...",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.sp
                ),
                color = MaterialTheme.colorScheme.primary
            )
        } else if (!cloudNotice.isNullOrBlank()) {
            Text(
                text = cloudNotice,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.sp
                ),
                color = studioColors.bypassAmber,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Chat Input + Send Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, studioColors.cardBorder),
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = if (aiFullAccessEnabled) {
                                "Tell AI what to remix (auto-applies)..."
                            } else {
                                "Ask remix plan (e.g. Deck 1 vocals + Deck 2 beat)..."
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 11.sp
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                val text = draft.trim()
                                if (text.isNotEmpty()) {
                                    onSendChatMessage(text)
                                    draft = ""
                                }
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ai_copilot_chat_input")
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .clickable {
                        val text = draft.trim()
                        if (text.isNotEmpty()) {
                            onSendChatMessage(text)
                            draft = ""
                        }
                    }
                    .testTag("ai_copilot_chat_send")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send remix prompt",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}
