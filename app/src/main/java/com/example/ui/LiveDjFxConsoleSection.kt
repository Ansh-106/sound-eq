package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.dsp.HardwareDspController
import com.example.model.LiveDjFxState
import com.example.model.LiveStemFocus
import com.example.ui.theme.LocalStudioColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Mode 1: Single-screen 50/50 Live DJ FX Console routed non-destructively through Studio EQ's
 * hardware `DynamicsProcessing` engine — works live over Spotify, YouTube, YouTube Music, or any
 * playing app with zero vertical scrolling in landscape.
 */
@Composable
internal fun LiveDjFxConsoleSection(
    fx: LiveDjFxState,
    useSideBySide: Boolean,
    onSetFilterSweep: (Float) -> Unit,
    onResetFilterSweep: () -> Unit,
    onToggleKillLow: () -> Unit,
    onToggleKillMid: () -> Unit,
    onToggleKillHigh: () -> Unit,
    onSetMomentaryKillLow: (Boolean) -> Unit,
    onSetMomentaryKillMid: (Boolean) -> Unit,
    onSetMomentaryKillHigh: (Boolean) -> Unit,
    onSelectStemFocus: (LiveStemFocus) -> Unit,
    onResetAllFx: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (useSideBySide) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .testTag("live_dj_fx_console"),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LiveFxBannerAndResetCard(
                    fx = fx,
                    onResetAllFx = onResetAllFx
                )
                LiveMasterFilterSweepCard(
                    filterSweep = fx.filterSweep,
                    fillHeight = true,
                    onSetFilterSweep = onSetFilterSweep,
                    onResetFilterSweep = onResetFilterSweep,
                    modifier = Modifier.weight(1f)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LiveThreeBandKillCard(
                    fx = fx,
                    fillHeight = true,
                    onToggleKillLow = onToggleKillLow,
                    onToggleKillMid = onToggleKillMid,
                    onToggleKillHigh = onToggleKillHigh,
                    onSetMomentaryKillLow = onSetMomentaryKillLow,
                    onSetMomentaryKillMid = onSetMomentaryKillMid,
                    onSetMomentaryKillHigh = onSetMomentaryKillHigh,
                    modifier = Modifier.weight(1f)
                )
                LiveStemIsolatorCard(
                    selectedFocus = fx.stemFocus,
                    onSelectFocus = onSelectStemFocus
                )
            }
        }
    } else {
        Column(
            modifier = modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .testTag("live_dj_fx_console"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LiveFxBannerAndResetCard(fx = fx, onResetAllFx = onResetAllFx)
            LiveMasterFilterSweepCard(
                filterSweep = fx.filterSweep,
                fillHeight = false,
                onSetFilterSweep = onSetFilterSweep,
                onResetFilterSweep = onResetFilterSweep
            )
            LiveThreeBandKillCard(
                fx = fx,
                fillHeight = false,
                onToggleKillLow = onToggleKillLow,
                onToggleKillMid = onToggleKillMid,
                onToggleKillHigh = onToggleKillHigh,
                onSetMomentaryKillLow = onSetMomentaryKillLow,
                onSetMomentaryKillMid = onSetMomentaryKillMid,
                onSetMomentaryKillHigh = onSetMomentaryKillHigh
            )
            LiveStemIsolatorCard(
                selectedFocus = fx.stemFocus,
                onSelectFocus = onSelectStemFocus
            )
        }
    }
}

@Composable
private fun LiveFxBannerAndResetCard(
    fx: LiveDjFxState,
    onResetAllFx: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            0.5.dp,
            if (fx.isActive) studioColors.liveEmerald else studioColors.cardBorder
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.GraphicEq,
                contentDescription = null,
                tint = if (fx.isActive) studioColors.liveEmerald else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = if (fx.isActive) "LIVE DJ FX ENGAGED" else "SPOTIFY / YT / SYSTEM AUDIO",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (fx.isActive) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.mixer_live_fx_banner),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = onResetAllFx,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (fx.isActive) studioColors.bypassAmber else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (fx.isActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("live_fx_reset_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = stringResource(R.string.cd_mixer_reset_live_fx),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.mixer_live_reset_fx),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                )
            }
        }
    }
}

@Composable
private fun LiveMasterFilterSweepCard(
    filterSweep: Float,
    fillHeight: Boolean,
    onSetFilterSweep: (Float) -> Unit,
    onResetFilterSweep: () -> Unit,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val safeSweep = if (filterSweep.isFinite()) filterSweep.coerceIn(-1f, 1f) else 0f
    val isActive = abs(safeSweep) >= HardwareDspController.LIVE_DJ_FX_FILTER_DEADZONE
    val readout = formatLiveFilterReadout(safeSweep)

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(0.5.dp, if (isActive) studioColors.bypassAmber else studioColors.cardBorder),
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_fx_filter_card")
    ) {
        Column(
            modifier = Modifier
                .then(if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth().wrapContentHeight())
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = if (fillHeight) Arrangement.SpaceBetween else Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.mixer_live_filter_title).uppercase(Locale.US),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = readout,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = if (isActive) studioColors.bypassAmber else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "LPF",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.primary
                )
                Slider(
                    value = safeSweep,
                    onValueChange = onSetFilterSweep,
                    valueRange = -1f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = if (isActive) studioColors.bypassAmber else MaterialTheme.colorScheme.primary,
                        activeTrackColor = studioColors.bypassAmber,
                        inactiveTrackColor = studioColors.meterTrack
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("live_fx_filter_slider")
                )
                Text(
                    text = "HPF",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = safeSweep <= -0.45f,
                    onClick = { onSetFilterSweep(-0.55f) },
                    label = {
                        Text(
                            text = "LPF 55%",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("live_fx_filter_lpf_preset")
                )
                FilterChip(
                    selected = !isActive,
                    onClick = onResetFilterSweep,
                    label = {
                        Text(
                            text = "CENTER 0.0",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("live_fx_filter_center_chip")
                )
                FilterChip(
                    selected = safeSweep >= 0.45f,
                    onClick = { onSetFilterSweep(0.55f) },
                    label = {
                        Text(
                            text = "HPF 55%",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("live_fx_filter_hpf_preset")
                )
            }
        }
    }
}

@Composable
private fun LiveThreeBandKillCard(
    fx: LiveDjFxState,
    fillHeight: Boolean,
    onToggleKillLow: () -> Unit,
    onToggleKillMid: () -> Unit,
    onToggleKillHigh: () -> Unit,
    onSetMomentaryKillLow: (Boolean) -> Unit,
    onSetMomentaryKillMid: (Boolean) -> Unit,
    onSetMomentaryKillHigh: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(0.5.dp, studioColors.cardBorder),
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_fx_kills_card")
    ) {
        Column(
            modifier = Modifier
                .then(if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth().wrapContentHeight())
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.mixer_live_kills_title).uppercase(Locale.US),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "TAP LATCH • HOLD PAD",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = if (fillHeight) {
                    Modifier.fillMaxWidth().weight(1f)
                } else {
                    Modifier.fillMaxWidth().height(104.dp)
                },
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                KillBandColumn(
                    label = "LOW",
                    latched = fx.killLowLatched,
                    momentary = fx.killLowMomentary,
                    tapTag = "live_fx_kill_low_tap",
                    holdTag = "live_fx_kill_low_hold",
                    onToggleLatch = onToggleKillLow,
                    onMomentaryChange = onSetMomentaryKillLow,
                    modifier = Modifier.weight(1f)
                )
                KillBandColumn(
                    label = "MID",
                    latched = fx.killMidLatched,
                    momentary = fx.killMidMomentary,
                    tapTag = "live_fx_kill_mid_tap",
                    holdTag = "live_fx_kill_mid_hold",
                    onToggleLatch = onToggleKillMid,
                    onMomentaryChange = onSetMomentaryKillMid,
                    modifier = Modifier.weight(1f)
                )
                KillBandColumn(
                    label = "HIGH",
                    latched = fx.killHighLatched,
                    momentary = fx.killHighMomentary,
                    tapTag = "live_fx_kill_high_tap",
                    holdTag = "live_fx_kill_high_hold",
                    onToggleLatch = onToggleKillHigh,
                    onMomentaryChange = onSetMomentaryKillHigh,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun KillBandColumn(
    label: String,
    latched: Boolean,
    momentary: Boolean,
    tapTag: String,
    holdTag: String,
    onToggleLatch: () -> Unit,
    onMomentaryChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val killed = latched || momentary
    Column(
        modifier = modifier.fillMaxHeight(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        OutlinedButton(
            onClick = onToggleLatch,
            border = BorderStroke(
                width = if (killed) 1.dp else 0.5.dp,
                color = if (killed) MaterialTheme.colorScheme.error else studioColors.cardBorder
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = if (latched) MaterialTheme.colorScheme.error.copy(alpha = 0.22f)
                else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (killed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            ),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag(tapTag)
        ) {
            Text(
                text = if (killed) "$label CUT" else "KILL $label",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1
            )
        }

        val latestOnMomentaryChange by rememberUpdatedState(onMomentaryChange)
        Surface(
            color = if (momentary) MaterialTheme.colorScheme.error.copy(alpha = 0.28f)
            else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(
                0.5.dp,
                if (momentary) MaterialTheme.colorScheme.error else studioColors.cardBorder
            ),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(8.dp))
                .pointerInput(holdTag) {
                    detectTapGestures(
                        onPress = {
                            latestOnMomentaryChange(true)
                            try {
                                tryAwaitRelease()
                            } finally {
                                latestOnMomentaryChange(false)
                            }
                        }
                    )
                }
                .testTag(holdTag)
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (momentary) "ACTIVE" else "HOLD",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (momentary) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun LiveStemIsolatorCard(
    selectedFocus: LiveStemFocus,
    onSelectFocus: (LiveStemFocus) -> Unit
) {
    val studioColors = LocalStudioColors.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            0.5.dp,
            if (selectedFocus != LiveStemFocus.FULL) MaterialTheme.colorScheme.primary else studioColors.cardBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("live_fx_stems_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.mixer_live_stems_title).uppercase(Locale.US),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = selectedFocus.shortHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LiveStemFocus.entries.forEach { focus ->
                    val selected = selectedFocus == focus
                    val chipLabel = if (focus == LiveStemFocus.INSTRUMENTS) "Music" else focus.label
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectFocus(focus) },
                        label = {
                            Text(
                                text = chipLabel,
                                style = MaterialTheme.typography.labelSmall,
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("live_fx_stem_${focus.id}")
                    )
                }
            }
        }
    }
}

private fun formatLiveFilterReadout(sweep: Float): String {
    if (!sweep.isFinite() || abs(sweep) < HardwareDspController.LIVE_DJ_FX_FILTER_DEADZONE) return "NEUTRAL (0.0)"
    return if (sweep < 0f) {
        val norm = ((-sweep - HardwareDspController.LIVE_DJ_FX_FILTER_DEADZONE) / (1f - HardwareDspController.LIVE_DJ_FX_FILTER_DEADZONE)).coerceIn(0f, 1f)
        val hz = (18000.0 * (140.0 / 18000.0).pow(norm.toDouble())).roundToInt()
        if (hz >= 1000) String.format(Locale.US, "LPF %.1f kHz", hz / 1000f) else "LPF $hz Hz"
    } else {
        val norm = ((sweep - HardwareDspController.LIVE_DJ_FX_FILTER_DEADZONE) / (1f - HardwareDspController.LIVE_DJ_FX_FILTER_DEADZONE)).coerceIn(0f, 1f)
        val hz = (45.0 * (8500.0 / 45.0).pow(norm.toDouble())).roundToInt()
        if (hz >= 1000) String.format(Locale.US, "HPF %.1f kHz", hz / 1000f) else "HPF $hz Hz"
    }
}
