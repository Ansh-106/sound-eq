package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.DevicePresetMatch100M
import com.example.ui.theme.LocalStudioColors
import java.util.Locale

/**
 * 100M Device Preset Auto-Search & Calibration Strip rendered inside `INDUSTRY & USER PRESETS`:
 * - Displays active hardware auto-match badge (`Matched: <Device> • <Category> #<ID>`).
 * - Provides < 20 ms matte device search (`AirPods`, `boAt`, `JBL PartyBox`, `Car`, `Bus PA`, `Soundbar`, `IEM`, `Phone`).
 * - Limits visible results to at most 20 matches with zero JVM heap bloat.
 */
@Composable
fun DeviceSearch100MSection(
    query: String,
    results: List<DevicePresetMatch100M>,
    searchDurationMs: Float,
    matchedBadge: String?,
    matchedPresetId: Int?,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onApplyMatch: (DevicePresetMatch100M) -> Unit,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    var browseExpanded by rememberSaveable { mutableStateOf(false) }

    val showResults = query.isNotBlank() || browseExpanded

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (matchedBadge != null) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(0.5.dp, primaryColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("matched_100m_badge")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(studioColors.liveEmerald)
                    )
                    Text(
                        text = matchedBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(0.5.dp, studioColors.cardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "100M DEVICE PRESETS",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val msText = if (searchDurationMs > 0f) {
                            String.format(Locale.US, "%.1f ms", searchDurationMs)
                        } else {
                            "<1 ms"
                        }
                        Text(
                            text = "100M • $msText",
                            style = MaterialTheme.typography.labelSmall,
                            color = studioColors.liveEmerald,
                            modifier = Modifier.testTag("device_search_latency")
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (browseExpanded) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                0.5.dp,
                                if (browseExpanded) primaryColor else studioColors.cardBorder
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    browseExpanded = !browseExpanded
                                    if (browseExpanded && results.isEmpty()) {
                                        onSearchQueryChange(query)
                                    }
                                }
                                .testTag("device_search_browse_toggle")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = if (browseExpanded) "Hide" else "Browse",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (browseExpanded) primaryColor else MaterialTheme.colorScheme.onSurface
                                )
                                Icon(
                                    imageVector = if (browseExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                    contentDescription = if (browseExpanded) "Hide 100M device list" else "Browse 100M devices",
                                    tint = if (browseExpanded) primaryColor else mutedColor,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = onSearchQueryChange,
                    placeholder = {
                        Text(
                            text = "Search device: AirPods, JBL PartyBox, Car, Bus PA, Sony...",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = "Search 100M device presets",
                            tint = primaryColor,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = onClearSearch,
                                modifier = Modifier.testTag("device_search_clear")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Clear device search"
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("device_search_input")
                )

                AnimatedVisibility(visible = showResults) {
                    val visibleMatches = remember(results) { results.take(20) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("device_search_results_list"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (visibleMatches.isEmpty()) {
                            Text(
                                text = "Type any speaker, headphone, car, or PA system name to match from 100M calibrations.",
                                style = MaterialTheme.typography.bodySmall,
                                color = mutedColor
                            )
                        } else {
                            visibleMatches.forEach { match ->
                                key(match.presetId) {
                                    val isSelected = matchedPresetId == match.presetId
                                    Surface(
                                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(
                                            0.5.dp,
                                            if (isSelected) primaryColor else studioColors.cardBorder
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("device_match_card_${match.presetId}")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(end = 8.dp),
                                                verticalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    if (isSelected) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(6.dp)
                                                                .clip(CircleShape)
                                                                .background(studioColors.liveEmerald)
                                                        )
                                                    }
                                                    Text(
                                                        text = match.deviceName,
                                                        style = MaterialTheme.typography.labelLarge,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (isSelected) primaryColor else MaterialTheme.colorScheme.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Surface(
                                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                                        shape = RoundedCornerShape(4.dp),
                                                        border = BorderStroke(0.5.dp, studioColors.cardBorder)
                                                    ) {
                                                        Text(
                                                            text = match.categoryLabel,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = primaryColor,
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                        )
                                                    }
                                                    Text(
                                                        text = match.formattedPresetId,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = mutedColor,
                                                        maxLines = 1
                                                    )
                                                    Text(
                                                        text = "${match.spatialMode.label} • ${String.format(Locale.US, "%+.1fdB", match.preampDb)}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = mutedColor,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                Text(
                                                    text = match.tuningSummary,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = mutedColor,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Spacer(Modifier.width(4.dp))
                                            Button(
                                                onClick = { onApplyMatch(match) },
                                                shape = RoundedCornerShape(8.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                                modifier = Modifier
                                                    .height(48.dp)
                                                    .testTag("apply_100m_${match.presetId}")
                                            ) {
                                                Text("Apply", style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
