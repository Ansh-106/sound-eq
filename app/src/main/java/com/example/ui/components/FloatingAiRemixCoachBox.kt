package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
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
import com.example.model.AiMixChatMessage
import com.example.model.AiRemixCoachState
import com.example.model.AiRemixQuickAction
import com.example.ui.theme.LocalStudioColors
import kotlin.math.roundToInt

/**
 * Draggable, collapsible matte studio floating box for AI Remix Coaching in Song Mixer (Beta).
 *
 * Provides:
 * - Live EQ (Low/Mid/High) & LPF/HPF auto-sync toggle when VOC/DRM/HRM stems change.
 * - Exact numeric suggestions for what & how much to change on Deck 1 and Deck 2.
 * - 1-tap quick-apply suggestion buttons (Apply AI Mix, Vocal Mashup, Drum Swap, Clean Blend, Drop Build, Reset).
 * - Interactive AI Chat tab with 1-tap "Apply" actions on replies and a clear notice when Firebase AI Logic is disabled.
 */
@Composable
fun FloatingAiRemixCoachBox(
    coachState: AiRemixCoachState,
    maxContainerWidth: Dp,
    maxContainerHeight: Dp,
    onToggleAutoSync: (Boolean) -> Unit,
    onSetExpanded: (Boolean) -> Unit,
    onSelectTab: (Int) -> Unit,
    onRefreshSuggestion: () -> Unit,
    onApplyQuickAction: (AiRemixQuickAction) -> Unit,
    onSendChatMessage: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val primaryAccent = MaterialTheme.colorScheme.primary
    val emeraldAccent = studioColors.liveEmerald
    val density = LocalDensity.current

    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    val panelWidth = (maxContainerWidth * 0.44f).coerceIn(268.dp, 368.dp)
    val panelMaxHeight = (maxContainerHeight - 64.dp).coerceIn(220.dp, 380.dp)
    val maxDragLeftPx = with(density) { (maxContainerWidth - panelWidth - 16.dp).coerceAtLeast(0.dp).toPx() }
    val maxDragDownPx = with(density) { (maxContainerHeight - 120.dp).coerceAtLeast(0.dp).toPx() }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (coachState.autoEqFilterSyncEnabled) primaryAccent else studioColors.cardBorder),
        shadowElevation = 6.dp,
        modifier = modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .then(
                if (coachState.isExpanded) {
                    Modifier
                        .widthIn(min = 268.dp, max = panelWidth)
                        .heightIn(max = panelMaxHeight)
                } else {
                    Modifier.widthIn(min = 200.dp, max = 260.dp)
                }
            )
            .testTag("floating_ai_remix_box")
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Draggable Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(maxDragLeftPx, maxDragDownPx) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            offsetX = (offsetX + dragAmount.x).coerceIn(-maxDragLeftPx, 0f)
                            offsetY = (offsetY + dragAmount.y).coerceIn(0f, maxDragDownPx)
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.DragIndicator,
                    contentDescription = "Drag AI Remix panel",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = primaryAccent,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "AI REMIX",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )

                Spacer(modifier = Modifier.weight(1f))

                // EQ / LPF-HPF Auto-Sync Toggle Pill
                Surface(
                    color = if (coachState.autoEqFilterSyncEnabled) {
                        emeraldAccent.copy(alpha = 0.2f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(
                        0.6.dp,
                        if (coachState.autoEqFilterSyncEnabled) emeraldAccent else studioColors.cardBorder
                    ),
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onToggleAutoSync(!coachState.autoEqFilterSyncEnabled) }
                        .testTag("ai_remix_sync_toggle")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (coachState.autoEqFilterSyncEnabled) "EQ SYNC ON" else "SYNC OFF",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = if (coachState.autoEqFilterSyncEnabled) emeraldAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }

                IconButton(
                    onClick = { onSetExpanded(!coachState.isExpanded) },
                    modifier = Modifier
                        .size(28.dp)
                        .testTag("ai_remix_collapse_button")
                ) {
                    Icon(
                        imageVector = if (coachState.isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = if (coachState.isExpanded) "Collapse AI Remix box" else "Expand AI Remix box",
                        modifier = Modifier.size(16.dp)
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(28.dp)
                        .testTag("ai_remix_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close AI Remix box",
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            if (coachState.isExpanded) {
                // Short In-App Firebase Notice
                Surface(
                    color = studioColors.bypassAmberContainer,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.5.dp, studioColors.bypassAmber.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_remix_firebase_notice")
                ) {
                    Text(
                        text = coachState.requiresFirebaseNotice,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                        color = studioColors.bypassAmber,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                    )
                }

                // SUGGEST | CHAT Tabs + Refresh
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CoachTabPill(
                        label = "SUGGEST",
                        selected = coachState.activeTab == 0,
                        accent = primaryAccent,
                        border = studioColors.cardBorder,
                        onClick = { onSelectTab(0) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ai_remix_tab_suggest")
                    )
                    CoachTabPill(
                        label = "AI CHAT",
                        selected = coachState.activeTab == 1,
                        accent = primaryAccent,
                        border = studioColors.cardBorder,
                        onClick = { onSelectTab(1) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ai_remix_tab_chat")
                    )
                    IconButton(
                        onClick = onRefreshSuggestion,
                        modifier = Modifier
                            .size(28.dp)
                            .testTag("ai_remix_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Refresh AI mix suggestion",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

                if (coachState.activeTab == 0) {
                    SuggestTabBody(
                        coachState = coachState,
                        primaryAccent = primaryAccent,
                        emeraldAccent = emeraldAccent,
                        cardBorder = studioColors.cardBorder,
                        onApplyQuickAction = onApplyQuickAction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                    )
                } else {
                    ChatTabBody(
                        messages = coachState.chatMessages,
                        isSending = coachState.isSendingChat,
                        primaryAccent = primaryAccent,
                        cardBorder = studioColors.cardBorder,
                        onSendChatMessage = onSendChatMessage,
                        onApplyQuickAction = onApplyQuickAction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                    )
                }
            } else if (!coachState.lastSyncSummary.isNullOrBlank()) {
                Text(
                    text = coachState.lastSyncSummary,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    ),
                    color = emeraldAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SuggestTabBody(
    coachState: AiRemixCoachState,
    primaryAccent: Color,
    emeraldAccent: Color,
    cardBorder: Color,
    onApplyQuickAction: (AiRemixQuickAction) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (!coachState.lastSyncSummary.isNullOrBlank()) {
            Text(
                text = coachState.lastSyncSummary,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp
                ),
                color = emeraldAccent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("ai_remix_sync_summary")
            )
        }

        val suggestion = coachState.currentSuggestion
        if (suggestion != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(0.5.dp, cardBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_remix_suggestion_card")
            ) {
                Column(
                    modifier = Modifier.padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = suggestion.headline,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = suggestion.reason,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    suggestion.deltaLines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.5.sp
                            ),
                            color = primaryAccent
                        )
                    }
                }
            }

            // Quick-Apply Suggestion Buttons (horizontal row of tactile studio buttons)
            Text(
                text = "QUICK APPLY",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                suggestion.quickActions.forEachIndexed { idx, action ->
                    if (idx == 0) {
                        Button(
                            onClick = { onApplyQuickAction(action) },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .testTag("ai_quick_action_${action.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = 1
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onApplyQuickAction(action) },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(0.8.dp, cardBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .testTag("ai_quick_action_${action.id}")
                        ) {
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                text = "Adjust VOC, DRM, or HRM on either deck to get live EQ + LPF/HPF matching suggestions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ChatTabBody(
    messages: List<AiMixChatMessage>,
    isSending: Boolean,
    primaryAccent: Color,
    cardBorder: Color,
    onSendChatMessage: (String) -> Unit,
    onApplyQuickAction: (AiRemixQuickAction) -> Unit,
    modifier: Modifier = Modifier
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (messages.isEmpty()) {
            // Starter quick chat prompts
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 90.dp, max = 160.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Tell the AI how you want to blend Deck 1 & Deck 2:",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Vocal mashup", "Fix muddy bass", "Build drop", "Clean blend").forEach { prompt ->
                        OutlinedButton(
                            onClick = { onSendChatMessage(prompt) },
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(0.6.dp, cardBorder),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 32.dp)
                        ) {
                            Text(
                                text = prompt,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 100.dp, max = 185.dp)
                    .testTag("ai_chat_list")
            ) {
                items(messages, key = { it.id }) { msg ->
                    ChatMessageBubble(
                        message = msg,
                        primaryAccent = primaryAccent,
                        cardBorder = cardBorder,
                        onApplyQuickAction = onApplyQuickAction
                    )
                }
            }
        }

        // Chat Input Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = {
                    Text(
                        text = "Ask AI (e.g. boost D1 vocals, cut bass)…",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (draft.isNotBlank() && !isSending) {
                            onSendChatMessage(draft)
                            draft = ""
                        }
                    }
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("ai_chat_input")
            )
            IconButton(
                onClick = {
                    if (draft.isNotBlank() && !isSending) {
                        onSendChatMessage(draft)
                        draft = ""
                    }
                },
                enabled = draft.isNotBlank() && !isSending,
                modifier = Modifier.testTag("ai_chat_send_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Send AI remix chat message",
                    tint = if (draft.isNotBlank()) primaryAccent else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: AiMixChatMessage,
    primaryAccent: Color,
    cardBorder: Color,
    onApplyQuickAction: (AiRemixQuickAction) -> Unit
) {
    val bubbleBg = if (message.isFromUser) {
        primaryAccent.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Surface(
        color = bubbleBg,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(0.5.dp, if (message.isFromUser) primaryAccent else cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = MaterialTheme.colorScheme.onSurface
            )
            val action = message.suggestedAction
            if (!message.isFromUser && action != null) {
                OutlinedButton(
                    onClick = { onApplyQuickAction(action) },
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.8.dp, primaryAccent),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = primaryAccent),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 32.dp)
                        .testTag("ai_chat_apply_${message.id}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Apply: ${action.label}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun CoachTabPill(
    label: String,
    selected: Boolean,
    accent: Color,
    border: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = if (selected) accent.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(if (selected) 0.8.dp else 0.5.dp, if (selected) accent else border),
        modifier = modifier
            .height(28.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 10.sp
                ),
                color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}
