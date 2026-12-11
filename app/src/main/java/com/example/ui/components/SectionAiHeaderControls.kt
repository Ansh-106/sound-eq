package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalStudioColors

/**
 * Reusable minimalist matte section header showing:
 * 1. Section title + muted status dot & active AI/Manual status subtitle
 * 2. Compact per-section `AI ON / OFF` pill chip (honors Master `masterAiEnabled`, >= 48dp touch target)
 * 3. `Manual Lock` pill + 1-tap `Unlock for AI` button whenever the user manually tweaked this card
 */
@Composable
fun SectionAiHeaderControls(
    sectionKey: String,
    title: String,
    subtitle: String,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    masterAiEnabled: Boolean,
    sectionAiEnabled: Boolean,
    manualLocked: Boolean,
    onToggleSectionAi: (Boolean) -> Unit,
    onUnlockForAi: () -> Unit,
    modifier: Modifier = Modifier,
    aiSelectedPresetName: String? = null,
    aiMatchReason: String? = null,
    aiMatchConfidence: Float? = null,
    evaluatedPresetCount: Int = 236
) {
    val studioColors = LocalStudioColors.current
    val effectiveAiOn = masterAiEnabled && sectionAiEnabled && !manualLocked
    val isAiSwitchOn = masterAiEnabled && sectionAiEnabled

    val dotColor = when {
        manualLocked -> studioColors.bypassAmber
        effectiveAiOn -> studioColors.liveEmerald
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    }

    val statusText = when {
        !masterAiEnabled -> "Master AI OFF • $subtitle"
        manualLocked -> if (subtitle.startsWith("Pinned", ignoreCase = true) ||
            subtitle.startsWith("Manual", ignoreCase = true)
        ) {
            subtitle
        } else {
            "Pinned • $subtitle"
        }
        sectionAiEnabled -> subtitle
        else -> "Manual • $subtitle"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (manualLocked) studioColors.bypassAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Compact clickable AI pill chip with full 48dp touch target
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(
                        enabled = masterAiEnabled,
                        role = Role.Switch
                    ) { onToggleSectionAi(!sectionAiEnabled) }
                    .semantics { contentDescription = "Toggle AI Access for $title" }
                    .testTag("ai_toggle_$sectionKey")
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isAiSwitchOn) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    border = BorderStroke(
                        0.5.dp,
                        if (isAiSwitchOn) MaterialTheme.colorScheme.primary else studioColors.cardBorder
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isAiSwitchOn) studioColors.liveEmerald
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                )
                        )
                        Text(
                            text = if (isAiSwitchOn) "AI ON" else "AI OFF",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isAiSwitchOn) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        }

        if (effectiveAiOn && !aiSelectedPresetName.isNullOrBlank()) {
            val confidencePct = aiMatchConfidence
                ?.takeIf { it.isFinite() && it > 0f }
                ?.let { (it.coerceIn(0f, 1f) * 100f).toInt() }
            Surface(
                color = studioColors.liveEmeraldContainer.copy(alpha = 0.72f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(0.5.dp, studioColors.liveEmerald.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_match_badge_$sectionKey")
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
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
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = "AI selected preset",
                                tint = studioColors.liveEmerald,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "AI ($evaluatedPresetCount) • $aiSelectedPresetName",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (confidencePct != null) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "$confidencePct%",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = studioColors.liveEmerald
                            )
                        }
                    }
                    if (!aiMatchReason.isNullOrBlank()) {
                        Text(
                            text = aiMatchReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("ai_match_reason_$sectionKey")
                        )
                    }
                }
            }
        }

        if (manualLocked) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = studioColors.bypassAmberContainer,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(0.5.dp, studioColors.bypassAmber.copy(alpha = 0.7f)),
                    modifier = Modifier.testTag("manual_lock_pill_$sectionKey")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = "Manual override pinned",
                            tint = studioColors.bypassAmber,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = if (sectionKey == "presets") "Manual • Paused for song" else "Pinned",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = studioColors.bypassAmber,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip
                        )
                    }
                }

                Spacer(Modifier.weight(1f))

                OutlinedButton(
                    onClick = onUnlockForAi,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("unlock_ai_button_$sectionKey"),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    border = BorderStroke(0.5.dp, studioColors.cardBorder)
                ) {
                    Icon(
                        imageVector = Icons.Filled.LockOpen,
                        contentDescription = "Unlock $title for AI",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "Unlock for AI",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
