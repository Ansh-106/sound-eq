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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dsp.RemixCopilotManifold100T
import com.example.model.MixerAiChatMessage
import com.example.model.MixerAiCopilotState
import com.example.model.RemixQuickAction
import com.example.model.RemixSuggestionPlan
import com.example.ui.theme.LocalStudioColors
import kotlin.math.roundToInt

/**
 * Draggable, collapsible Matte Studio-Hardware Floating Box for the 100T AI Remix Copilot.
 *
 * Design rules:
 * - Strictly matte dark hardware surface, `1.dp` subtle border, zero neon glow/blur.
 * - Collapses into a compact `"AI Remix • 100T"` pill that never blocks turntables or crossfader.
 * - Header includes the Master `AI Access: ON / OFF` toggle, Chat toggle icon, and Collapse (`—`) button.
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
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val density = LocalDensity.current

    val expandedWidth = (maxContainerWidth - 16.dp).coerceIn(256.dp, 380.dp)
    val maxBoxHeight = (maxContainerHeight - 88.dp).coerceAtLeast(172.dp)

    var offsetX by rememberSaveable { mutableFloatStateOf(0f) }
    var offsetY by rememberSaveable { mutableFloatStateOf(0f) }

    val maxDragLeftPx = with(density) { (maxContainerWidth - expandedWidth - 12.dp).coerceAtLeast(0.dp).toPx() }
    val maxDragDownPx = with(density) { (maxContainerHeight - 120.dp).coerceAtLeast(0.dp).toPx() }

    val dragModifier = Modifier.pointerInput(maxDragLeftPx, maxDragDownPx) {
        detectDragGestures { change, dragAmount ->
            change.consume()
            offsetX = (offsetX + dragAmount.x).coerceIn(-maxDragLeftPx, 8f)
            offsetY = (offsetY + dragAmount.y).coerceIn(-24f, maxDragDownPx)
        }
    }

    if (!copilotState.isFloatingBoxExpanded) {
        // Collapsed compact matte pill: never blocks turntables or crossfader
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
                1.dp,
                if (copilotState.aiFullAccessEnabled) studioColors.liveEmerald else studioColors.cardBorder
            ),
            modifier = modifier
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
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
                            if (copilotState.aiFullAccessEnabled) {
                                studioColors.liveEmerald
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                            }
                        )
                )
                Text(
                    text = "AI Remix • 100T",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                Text(
                    text = if (copilotState.aiFullAccessEnabled) "ON" else "OFF",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (copilotState.aiFullAccessEnabled) {
                        studioColors.liveEmerald
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1
                )
            }
        }
        return
    }

    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, studioColors.cardBorder),
        modifier = modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .widthIn(min = 256.dp, max = expandedWidth)
            .heightIn(max = maxBoxHeight)
            .testTag("ai_copilot_floating_box")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 1. Header Row (Draggable): Badge | Master AI Access ON/OFF | Chat Toggle | Collapse (—)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .then(dragModifier)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.DragIndicator,
                    contentDescription = "Drag AI Remix Copilot box",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )

                Text(
                    text = "AI Remix Copilot • 100T",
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
                        text = if (accessOn) "AI Access: ON" else "AI Access: OFF",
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

            // 2. Live Suggestion Readout
            val suggestion = copilotState.activeSuggestion
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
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
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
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
                            color = MaterialTheme.colorScheme.onSurface
                        )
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

                // 3. Quick Suggestion Buttons Row (Horizontal Scrollable Matte Chips)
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
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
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
                    onApplyPlan = onApplyPlan,
                    onSendChatMessage = onSendChatMessage
                )
            }
        }
    }
}

@Composable
private fun CopilotChatSection(
    messages: List<MixerAiChatMessage>,
    aiFullAccessEnabled: Boolean,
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
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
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
                    .heightIn(min = 56.dp, max = 128.dp)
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
