package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audio.StudioAudioRuntime
import com.example.model.AudioTarget
import com.example.model.BAND_FREQUENCIES
import com.example.model.BAND_FREQUENCIES_15
import com.example.model.BAND_LABELS
import com.example.model.BAND_LABELS_15
import com.example.model.DeviceCategory100M
import com.example.model.DevicePresetMatch100M
import com.example.model.EqBandHelper
import com.example.model.EqMode
import com.example.model.PeqBand
import com.example.model.PeqFilterType
import com.example.model.StudioEqUiState
import com.example.ui.components.MatteEnhancerPill
import com.example.ui.components.MatteQuickStepChip
import com.example.ui.components.MatteSegmentedPill
import com.example.ui.components.MatteStatusDot
import com.example.ui.components.MatteStudioCard
import com.example.ui.components.MatteStudioSlider
import com.example.ui.components.SectionAiHeaderControls
import com.example.ui.theme.LocalStudioColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun EqConsoleScreen(
    state: StudioEqUiState,
    onSelectTarget: (AudioTarget) -> Unit,
    onSetBandGain: (Int, Float) -> Unit,
    onResetBand: (Int) -> Unit,
    onResetFlat: () -> Unit,
    onSetPreamp: (Float) -> Unit,
    onNudgePreamp: (Float) -> Unit,
    onToggleBypass: () -> Unit,
    onToggleAiAutoEq: () -> Unit,
    onToggleAutoTune: () -> Unit,
    onGenerateSongIq: () -> Unit,
    onApplySmartAuto: () -> Unit,
    onToggleBassBoost: () -> Unit,
    onToggleVocalClarity: () -> Unit,
    onToggleTrebleAir: () -> Unit,
    onToggleSpeakerProtect: () -> Unit,
    onSetSpatialEnabled: (Boolean) -> Unit,
    onSetSpatialWidth: (Float) -> Unit,
    onToggleBackgroundService: () -> Unit = {},
    onSearchDevicePresets: (String) -> Unit = {},
    onClearDeviceSearch: () -> Unit = {},
    onApplyDevicePreset100M: (DevicePresetMatch100M) -> Unit = {},
    onSetEqMode: (EqMode) -> Unit = {},
    onToggleRtaOverlay: () -> Unit = {},
    onToggleLoudnessMatchedBypass: () -> Unit = {},
    onSetBandGain15: (Int, Float) -> Unit = { _, _ -> },
    onResetBand15: (Int) -> Unit = {},
    onUpdatePeqBand: (Int, Int?, Float?, Float?, PeqFilterType?, Boolean?) -> Unit = { _, _, _, _, _, _ -> },
    onResetPeqBand: (Int) -> Unit = {},
    onToggleAiTenBand: (Boolean) -> Unit = {},
    onUnlockTenBandOverrides: () -> Unit = {},
    onToggleAiFifteenBand: (Boolean) -> Unit = {},
    onUnlockFifteenBandOverrides: () -> Unit = {},
    onToggleAiPeq: (Boolean) -> Unit = {},
    onUnlockPeqOverrides: () -> Unit = {},
    onToggleAiEnhancers: (Boolean) -> Unit = {},
    onUnlockEnhancersOverrides: () -> Unit = {},
    onChangeDeviceType: (DeviceCategory100M) -> Unit = {},
    onResetDeviceTypeOverride: () -> Unit = {},
    isLandscape: Boolean = false,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val profile = state.profile
    val primaryColor = MaterialTheme.colorScheme.primary
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    var eqSearchExpanded by rememberSaveable { mutableStateOf(false) }
    var deviceTypePickerExpanded by rememberSaveable { mutableStateOf(false) }

    val bandGainCallbacks = remember(onSetBandGain) {
        Array(10) { idx -> { g: Float -> onSetBandGain(idx, g) } }
    }
    val bandResetCallbacks = remember(onResetBand) {
        Array(10) { idx -> { onResetBand(idx) } }
    }
    val bandGain15Callbacks = remember(onSetBandGain15) {
        Array(15) { idx -> { g: Float -> onSetBandGain15(idx, g) } }
    }
    val bandReset15Callbacks = remember(onResetBand15) {
        Array(15) { idx -> { onResetBand15(idx) } }
    }

    val displayBands = remember(
        state.bypass,
        profile.bands,
        profile.bassBoost,
        profile.vocalClarity,
        profile.trebleAir,
        profile.speakerProtection
    ) {
        if (state.bypass) {
            List(10) { 0f }
        } else {
            List(10) { idx ->
                val rawBand = profile.bands.getOrElse(idx) { 0f }
                var g = if (rawBand.isFinite()) rawBand else 0f
                if (profile.bassBoost && idx == 0) g += 3.2f
                if (profile.bassBoost && idx == 1) g += 4.5f
                if (profile.bassBoost && idx == 2) g += 1.6f
                if (profile.vocalClarity && idx == 5) g += 1.8f
                if (profile.vocalClarity && idx == 6) g += 2.6f
                if (profile.vocalClarity && idx == 7) g += 1.6f
                if (profile.trebleAir && idx == 8) g += 2.2f
                if (profile.trebleAir && idx == 9) g += 3.5f
                if (profile.speakerProtection && idx == 0) g -= 2.0f
                g.coerceIn(-12f, 12f)
            }
        }
    }

    val displayBands15 = remember(
        state.bypass,
        profile.bands15,
        profile.bassBoost,
        profile.vocalClarity,
        profile.trebleAir,
        profile.speakerProtection
    ) {
        if (state.bypass) {
            List(15) { 0f }
        } else {
            List(15) { idx ->
                val rawBand = profile.bands15.getOrElse(idx) { 0f }
                var g = if (rawBand.isFinite()) rawBand else 0f
                if (profile.bassBoost) {
                    g += when (idx) {
                        0 -> 2.8f
                        1 -> 3.6f
                        2 -> 4.2f
                        3 -> 2.0f
                        else -> 0f
                    }
                }
                if (profile.vocalClarity) {
                    g += when (idx) {
                        8 -> 1.8f
                        9 -> 2.4f
                        10 -> 2.5f
                        11 -> 1.6f
                        else -> 0f
                    }
                }
                if (profile.trebleAir) {
                    g += when (idx) {
                        12 -> 1.8f
                        13 -> 2.6f
                        14 -> 3.5f
                        else -> 0f
                    }
                }
                if (profile.speakerProtection && idx <= 1) g -= if (idx == 0) 2.2f else 1.2f
                g.coerceIn(-12f, 12f)
            }
        }
    }

    val displayCurvePoints = remember(
        state.bypass,
        profile.eqMode,
        displayBands,
        displayBands15,
        profile.peqBands,
        profile.bassBoost,
        profile.vocalClarity,
        profile.trebleAir,
        profile.speakerProtection
    ) {
        if (state.bypass) {
            List(15) { 0f }
        } else {
            when (profile.eqMode) {
                EqMode.TEN_BAND -> displayBands
                EqMode.FIFTEEN_BAND -> displayBands15
                EqMode.PARAMETRIC -> List(15) { idx ->
                    var g = EqBandHelper.evaluatePeqGainAtHz(profile.peqBands, BAND_FREQUENCIES_15[idx].toFloat())
                    if (profile.bassBoost && idx in 1..3) g += 3.2f
                    if (profile.vocalClarity && idx in 8..11) g += 2.0f
                    if (profile.trebleAir && idx >= 12) g += 2.6f
                    if (profile.speakerProtection && idx <= 1) g -= 1.8f
                    g.coerceIn(-12f, 12f)
                }
            }
        }
    }

    @Composable
    fun HeaderCardContent() {
        MatteStudioCard(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            verticalSpacing = 10.dp
        ) {
            // Row 1: Now Playing + Inline Route Chip + Compact A/B LIVE Toggle Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        MatteStatusDot(
                            color = when {
                                state.bypass -> studioColors.bypassAmber
                                state.oemControlLost -> studioColors.bypassAmber
                                state.isHardwareDspAttached -> studioColors.liveEmerald
                                else -> primaryColor
                            },
                            size = 7.dp
                        )
                        Text(
                            text = state.activeMatchedPresetTitle ?: profile.profileName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            modifier = Modifier.widthIn(max = 132.dp)
                        ) {
                            Text(
                                text = state.liveDeviceName.ifBlank { state.activeTarget.label },
                                style = MaterialTheme.typography.labelSmall,
                                color = mutedColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                                    .testTag("eq_live_device_chip")
                            )
                        }

                        Text(
                            text = state.currentTrack.displayTitle.ifBlank { state.aiStatusText },
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Switch, onClick = onToggleLoudnessMatchedBypass)
                            .semantics { contentDescription = "Loudness-matched A/B bypass comparison" }
                            .testTag("match_ab_toggle")
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (state.loudnessMatchedBypass) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            border = BorderStroke(
                                0.5.dp,
                                if (state.loudnessMatchedBypass) primaryColor else studioColors.cardBorder
                            )
                        ) {
                            Text(
                                text = "Match A/B",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (state.loudnessMatchedBypass) primaryColor else mutedColor,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)
                            )
                        }
                    }

                    val bypassDesc = stringResource(R.string.cd_bypass)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Switch, onClick = onToggleBypass)
                            .semantics { contentDescription = bypassDesc }
                            .testTag("bypass_toggle_button")
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (state.bypass) {
                                studioColors.bypassAmberContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            border = BorderStroke(
                                0.5.dp,
                                if (state.bypass) studioColors.bypassAmber else primaryColor
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                MatteStatusDot(
                                    color = if (state.bypass) studioColors.bypassAmber else studioColors.liveEmerald,
                                    size = 6.dp
                                )
                                Text(
                                    text = if (state.bypass) "BYPASS" else "A/B LIVE",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (state.bypass) studioColors.bypassAmber else primaryColor
                                )
                            }
                        }
                    }
                }
            }

            // Row 2: Single-Row AI Bar (Auto-EQ | Song IQ | Smart | Generate)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MatteSegmentedPill(
                    label = "Auto-EQ",
                    active = state.aiAutoEqEnabled,
                    onClick = onToggleAiAutoEq,
                    contentDesc = stringResource(R.string.cd_ai_auto_eq),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_auto_eq_button")
                )
                MatteSegmentedPill(
                    label = "Song IQ",
                    active = state.autoTuneEnabled,
                    onClick = onToggleAutoTune,
                    contentDesc = stringResource(R.string.cd_auto_tune),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("auto_tune_button")
                )
                MatteSegmentedPill(
                    label = "Smart",
                    active = state.smartAutoActive && state.aiAccessEnabled,
                    onClick = onApplySmartAuto,
                    contentDesc = "Apply Smart Auto EQ and DSP",
                    modifier = Modifier
                        .weight(1f)
                        .testTag("smart_auto_button")
                )
                MatteSegmentedPill(
                    label = "Generate",
                    active = false,
                    showDot = false,
                    leadingIcon = Icons.Filled.AutoAwesome,
                    onClick = onGenerateSongIq,
                    contentDesc = stringResource(R.string.cd_generate_eq),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("generate_eq_button")
                )
            }

            if (state.isDolbySynergyActive) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(0.5.dp, primaryColor),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dolby_synergy_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MatteStatusDot(
                            color = studioColors.liveEmerald,
                            size = 6.dp
                        )
                        Text(
                            text = if (state.dolbySynergyAutoEngaged) {
                                "Dolby Atmos Synergy • Auto-ON (${state.dolbyAtmosName.ifBlank { "Phone Dolby" }})"
                            } else {
                                "Dolby Atmos Synergy • Active"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            state.activePerAppRuleLabel?.let { perAppLabel ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(0.5.dp, studioColors.liveEmerald),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("eq_per_app_rule_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MatteStatusDot(
                            color = studioColors.liveEmerald,
                            size = 6.dp
                        )
                        Text(
                            text = "Per-App Auto Profile • $perAppLabel",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Row 3: Background Hardware DSP Service Button
            val serviceToggleDesc = stringResource(R.string.cd_service_toggle)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onToggleBackgroundService)
                    .semantics { contentDescription = serviceToggleDesc }
                    .testTag("toggle_service_button")
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (state.isServiceRunning) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    border = BorderStroke(
                        0.5.dp,
                        if (state.isServiceRunning) primaryColor else studioColors.cardBorder
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        if (state.isServiceRunning) {
                            MatteStatusDot(
                                color = studioColors.liveEmerald,
                                size = 6.dp
                            )
                            Spacer(Modifier.width(7.dp))
                        }
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = if (state.isServiceRunning) primaryColor else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = if (state.isServiceRunning) {
                                "Background Hardware DSP: Active"
                            } else {
                                "Start Background Hardware DSP Service"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.isServiceRunning) primaryColor else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun TargetMemoryAndSearchStrip() {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AudioTarget.entries.forEach { target ->
                    val selected = state.activeTarget == target
                    val isHardwareLive = state.liveDetectedTarget == target
                    val shortDisplayLabel = when (target) {
                        AudioTarget.AUTO -> "Auto-Route"
                        AudioTarget.PHONE_SPEAKER -> "Phone"
                        AudioTarget.BLUETOOTH -> "Bluetooth"
                        AudioTarget.WIRED_USB -> "Wired"
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Tab) { onSelectTarget(target) }
                            .semantics { contentDescription = target.label }
                            .testTag("target_chip_${target.id}")
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            border = BorderStroke(
                                0.5.dp,
                                if (selected) primaryColor else studioColors.cardBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(38.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = when (target) {
                                        AudioTarget.AUTO -> Icons.Filled.GraphicEq
                                        AudioTarget.PHONE_SPEAKER -> Icons.Filled.Speaker
                                        AudioTarget.BLUETOOTH -> Icons.Filled.BluetoothAudio
                                        AudioTarget.WIRED_USB -> Icons.Filled.Headphones
                                    },
                                    contentDescription = null,
                                    tint = if (selected) primaryColor else mutedColor,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = shortDisplayLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) primaryColor else mutedColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isHardwareLive) {
                                    Spacer(Modifier.width(4.dp))
                                    MatteStatusDot(
                                        color = studioColors.liveEmerald,
                                        size = 5.dp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Compact Matched 100M Device Badge + Expandable 100M Device Quick Search Trigger
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                eqSearchExpanded = !eqSearchExpanded
                                if (eqSearchExpanded && state.deviceSearchResults.isEmpty()) {
                                    onSearchDevicePresets(state.deviceSearchQuery)
                                }
                            }
                            .testTag("eq_device_search_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MatteStatusDot(
                                color = if (state.matched100MBadge != null) studioColors.liveEmerald else primaryColor,
                                size = 6.dp
                            )
                            Text(
                                text = state.matched100MBadge ?: "100M Device Calibration • Tap to Search",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (state.matched100MBadge != null) primaryColor else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("eq_matched_100m_badge")
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = "Search 100M device presets",
                                tint = primaryColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Icon(
                                imageVector = if (eqSearchExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = if (eqSearchExpanded) "Collapse device search" else "Expand device search",
                                tint = mutedColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = state.liveDeviceName,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("eq_live_device_name")
                            )
                            Text(
                                text = buildString {
                                    append(state.activeDeviceCategoryLabel)
                                    if (state.activeDeviceTypeManualOverride) append(" • Manual")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.activeDeviceTypeManualOverride) primaryColor else mutedColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("eq_active_device_type_badge")
                            )
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button) {
                                    deviceTypePickerExpanded = !deviceTypePickerExpanded
                                }
                                .testTag("change_device_type_button")
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (deviceTypePickerExpanded || state.activeDeviceTypeManualOverride) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                border = BorderStroke(
                                    0.5.dp,
                                    if (deviceTypePickerExpanded || state.activeDeviceTypeManualOverride) primaryColor else studioColors.cardBorder
                                ),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "Change Type",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (deviceTypePickerExpanded || state.activeDeviceTypeManualOverride) primaryColor else MaterialTheme.colorScheme.onSurface
                                    )
                                    Icon(
                                        imageVector = if (deviceTypePickerExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                        contentDescription = "Change connected device type",
                                        tint = if (deviceTypePickerExpanded || state.activeDeviceTypeManualOverride) primaryColor else mutedColor,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = deviceTypePickerExpanded) {
                        val typeOptions = remember {
                            listOf(
                                DeviceCategory100M.PARTY_SPEAKER to ("BT Speaker" to "bt_speaker"),
                                DeviceCategory100M.TWS_EARBUDS to ("Earbuds/TWS" to "earbuds_tws"),
                                DeviceCategory100M.OVER_EAR_IEM to ("Headphones" to "headphones"),
                                DeviceCategory100M.CAR_AUDIO to ("Car Audio" to "car_audio"),
                                DeviceCategory100M.BUS_PA_SYSTEM to ("Bus / PA" to "bus_pa"),
                                DeviceCategory100M.HOME_THEATER to ("Home Theater" to "home_theater")
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            typeOptions.forEach { (category, labelAndTag) ->
                                val (optionLabel, tagSuffix) = labelAndTag
                                val isCurrent = state.matched100MCategory == category
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(role = Role.RadioButton) {
                                            onChangeDeviceType(category)
                                            deviceTypePickerExpanded = false
                                        }
                                        .testTag("device_type_option_$tagSuffix")
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isCurrent) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                        border = BorderStroke(
                                            0.5.dp,
                                            if (isCurrent) primaryColor else studioColors.cardBorder
                                        ),
                                        modifier = Modifier.height(34.dp)
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 10.dp)
                                        ) {
                                            Text(
                                                text = optionLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (isCurrent) primaryColor else MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                            if (state.activeDeviceTypeManualOverride) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(role = Role.Button) {
                                            onResetDeviceTypeOverride()
                                            deviceTypePickerExpanded = false
                                        }
                                        .testTag("device_type_option_auto_reset")
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        border = BorderStroke(0.5.dp, studioColors.cardBorder),
                                        modifier = Modifier.height(34.dp)
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 10.dp)
                                        ) {
                                            Text(
                                                text = "Auto",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = mutedColor,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = eqSearchExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = state.deviceSearchQuery,
                                onValueChange = onSearchDevicePresets,
                                placeholder = {
                                    Text(
                                        text = "Search AirPods, JBL PartyBox, Car, Bus PA, Sony...",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Search,
                                        contentDescription = "Search devices",
                                        tint = primaryColor,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                trailingIcon = {
                                    if (state.deviceSearchQuery.isNotEmpty()) {
                                        IconButton(
                                            onClick = onClearDeviceSearch,
                                            modifier = Modifier.testTag("eq_device_search_clear")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Close,
                                                contentDescription = "Clear search"
                                            )
                                        }
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("eq_device_search_input")
                            )

                            val topMatches = state.deviceSearchResults.take(6)
                            topMatches.forEach { match ->
                                key(match.presetId) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(
                                            0.5.dp,
                                            if (state.matched100MPresetId == match.presetId) primaryColor else studioColors.cardBorder
                                        ),
                                        modifier = Modifier.fillMaxWidth()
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
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(
                                                    text = match.deviceName,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${match.categoryLabel} • ${match.formattedPresetId} • ${match.tuningSummary}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = mutedColor,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Button(
                                                onClick = { onApplyDevicePreset100M(match) },
                                                shape = RoundedCornerShape(8.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                                modifier = Modifier
                                                    .height(48.dp)
                                                    .testTag("eq_apply_100m_${match.presetId}")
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

    @Composable
    fun EqHeroCardContent(fillVerticalHeight: Boolean) {
        MatteStudioCard(
            modifier = if (fillVerticalHeight) Modifier.fillMaxHeight() else Modifier,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            verticalSpacing = 8.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when (profile.eqMode) {
                            EqMode.TEN_BAND -> "10-BAND EQ"
                            EqMode.FIFTEEN_BAND -> "15-BAND EQ"
                            EqMode.PARAMETRIC -> "PARAMETRIC PEQ"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (state.bypass) {
                            if (state.loudnessMatchedBypass) "BYPASSED (MATCHED A/B)" else "BYPASSED • 0.0 dB"
                        } else {
                            "${profile.masterDsp.label} • ${String.format(Locale.US, "%+.1f dB", profile.preampDb)}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.bypass) studioColors.bypassAmber else mutedColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Switch, onClick = onToggleRtaOverlay)
                            .semantics { contentDescription = "Toggle live RTA FFT overlay" }
                            .testTag("rta_toggle_button")
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (state.showRtaOverlay) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            border = BorderStroke(
                                0.5.dp,
                                if (state.showRtaOverlay) primaryColor else studioColors.cardBorder
                            )
                        ) {
                            Text(
                                text = "RTA",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (state.showRtaOverlay) primaryColor else mutedColor,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                            )
                        }
                    }

                    val resetFlatDesc = stringResource(R.string.cd_reset_flat)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onResetFlat)
                            .semantics { contentDescription = resetFlatDesc }
                            .testTag("reset_flat_button")
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(0.5.dp, studioColors.cardBorder)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    tint = primaryColor,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "Flat",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = primaryColor
                                )
                            }
                        }
                    }
                }
            }

            // Switchable 10-Band / 15-Band / PEQ Mode Pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EqMode.entries.forEach { mode ->
                    val selected = profile.eqMode == mode
                    MatteSegmentedPill(
                        label = mode.label,
                        active = selected,
                        onClick = { onSetEqMode(mode) },
                        contentDesc = "Switch EQ mode to ${mode.label}",
                        modifier = Modifier
                            .weight(1f)
                            .testTag("eq_mode_${mode.id}")
                    )
                }
            }

            // Dedicated 10-Band / 15-Band / PEQ Per-Mode AI Toggle Buttons
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("eq_modes_ai_buttons_row"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val ai10On = state.aiAccessEnabled && state.aiTenBandEnabled
                val ai15On = state.aiAccessEnabled && state.aiFifteenBandEnabled
                val aiPeqOn = state.aiAccessEnabled && state.aiPeqEnabled
                MatteSegmentedPill(
                    label = if (ai10On) "10B AI: ON" else "10B AI: OFF",
                    active = ai10On,
                    leadingIcon = Icons.Filled.AutoAwesome,
                    onClick = { onToggleAiTenBand(!state.aiTenBandEnabled) },
                    contentDesc = "Toggle AI Access for 10-Band EQ",
                    modifier = Modifier
                        .weight(1f)
                        .testTag("eq_ai_btn_10_band")
                )
                MatteSegmentedPill(
                    label = if (ai15On) "15B AI: ON" else "15B AI: OFF",
                    active = ai15On,
                    leadingIcon = Icons.Filled.AutoAwesome,
                    onClick = { onToggleAiFifteenBand(!state.aiFifteenBandEnabled) },
                    contentDesc = "Toggle AI Access for 15-Band EQ",
                    modifier = Modifier
                        .weight(1f)
                        .testTag("eq_ai_btn_15_band")
                )
                MatteSegmentedPill(
                    label = if (aiPeqOn) "PEQ AI: ON" else "PEQ AI: OFF",
                    active = aiPeqOn,
                    leadingIcon = Icons.Filled.AutoAwesome,
                    onClick = { onToggleAiPeq(!state.aiPeqEnabled) },
                    contentDesc = "Toggle AI Access for Parametric PEQ",
                    modifier = Modifier
                        .weight(1f)
                        .testTag("eq_ai_btn_peq")
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (fillVerticalHeight) 76.dp else 94.dp)
            ) {
                if (state.showRtaOverlay && !state.bypass && state.isAudioActive && state.isScreenInteractive) {
                    EqRtaOverlayCanvas(
                        barColor = primaryColor,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                EqSplineCurveCanvas(
                    bands = displayCurvePoints,
                    accentColor = if (state.bypass) studioColors.bypassAmber else primaryColor,
                    gridColor = studioColors.cardBorder,
                    surfaceColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxSize()
                )
            }

            HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

            when (profile.eqMode) {
                EqMode.TEN_BAND -> {
                    val locked10Count = state.userLockedBands10.size
                    val is10Locked = state.userOverrodeTenBand || locked10Count > 0
                    SectionAiHeaderControls(
                        sectionKey = "10_band",
                        title = "10-BAND GRAPHIC EQ",
                        subtitle = when {
                            locked10Count > 0 -> "$locked10Count band locked • AI tunes unlocked bands"
                            state.aiAccessEnabled && state.aiTenBandEnabled -> "AI tunes 10-band curve across 236 presets & live song sections"
                            else -> "Manual 10-Band Control"
                        },
                        masterAiEnabled = state.aiAccessEnabled,
                        sectionAiEnabled = state.aiTenBandEnabled,
                        manualLocked = is10Locked,
                        onToggleSectionAi = onToggleAiTenBand,
                        onUnlockForAi = onUnlockTenBandOverrides
                    )
                    Row(
                        modifier = if (fillVerticalHeight) {
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(top = 4.dp)
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                        },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (i in 0 until 10) {
                            VerticalEqFader(
                                bandIndex = i,
                                freqLabel = BAND_LABELS[i],
                                gainDb = profile.bands.getOrElse(i) { 0f },
                                accentColor = if (state.bypass) studioColors.bypassAmber else primaryColor,
                                trackColor = studioColors.meterTrack,
                                thumbFillColor = MaterialTheme.colorScheme.surface,
                                onGainChange = bandGainCallbacks[i],
                                onDoubleTapReset = bandResetCallbacks[i],
                                fillAvailableHeight = fillVerticalHeight,
                                modifier = if (fillVerticalHeight) {
                                    Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                } else {
                                    Modifier.weight(1f)
                                }
                            )
                        }
                    }
                }

                EqMode.FIFTEEN_BAND -> {
                    val locked15Count = state.userLockedBands15.size
                    val is15Locked = state.userOverrodeFifteenBand || locked15Count > 0
                    SectionAiHeaderControls(
                        sectionKey = "15_band",
                        title = "15-BAND ISO GRAPHIC EQ",
                        subtitle = when {
                            locked15Count > 0 -> "$locked15Count band locked • AI tunes unlocked bands"
                            state.aiAccessEnabled && state.aiFifteenBandEnabled -> "AI tunes 15-band 2/3-octave curve across 236 presets"
                            else -> "Manual 15-Band Control"
                        },
                        masterAiEnabled = state.aiAccessEnabled,
                        sectionAiEnabled = state.aiFifteenBandEnabled,
                        manualLocked = is15Locked,
                        onToggleSectionAi = onToggleAiFifteenBand,
                        onUnlockForAi = onUnlockFifteenBandOverrides
                    )
                    BoxWithConstraints(
                        modifier = if (fillVerticalHeight) {
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(top = 4.dp)
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                        }
                    ) {
                        val useScroll = maxWidth < 540.dp
                        val rowMod = if (useScroll) {
                            Modifier
                                .fillMaxWidth()
                                .then(if (fillVerticalHeight) Modifier.fillMaxHeight() else Modifier)
                                .horizontalScroll(rememberScrollState())
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .then(if (fillVerticalHeight) Modifier.fillMaxHeight() else Modifier)
                        }
                        Row(
                            modifier = rowMod,
                            horizontalArrangement = if (useScroll) Arrangement.spacedBy(2.dp) else Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            for (i in 0 until 15) {
                                VerticalEqFader(
                                    bandIndex = i,
                                    freqLabel = BAND_LABELS_15[i],
                                    gainDb = profile.bands15.getOrElse(i) { 0f },
                                    accentColor = if (state.bypass) studioColors.bypassAmber else primaryColor,
                                    trackColor = studioColors.meterTrack,
                                    thumbFillColor = MaterialTheme.colorScheme.surface,
                                    onGainChange = bandGain15Callbacks[i],
                                    onDoubleTapReset = bandReset15Callbacks[i],
                                    fillAvailableHeight = fillVerticalHeight,
                                    testTagPrefix = "eq15_band_slider",
                                    modifier = if (useScroll) {
                                        if (fillVerticalHeight) Modifier.width(38.dp).fillMaxHeight()
                                        else Modifier.width(38.dp)
                                    } else {
                                        if (fillVerticalHeight) Modifier.weight(1f).fillMaxHeight()
                                        else Modifier.weight(1f)
                                    }
                                )
                            }
                        }
                    }
                }

                EqMode.PARAMETRIC -> {
                    ParametricEqEditor(
                        peqBands = profile.peqBands,
                        bypass = state.bypass,
                        accentColor = if (state.bypass) studioColors.bypassAmber else primaryColor,
                        aiAccessEnabled = state.aiAccessEnabled,
                        aiPeqEnabled = state.aiPeqEnabled,
                        lockedPeqBands = state.userLockedPeqBands,
                        onToggleAiPeq = onToggleAiPeq,
                        onUnlockPeqOverrides = onUnlockPeqOverrides,
                        onUpdatePeqBand = onUpdatePeqBand,
                        onResetPeqBand = onResetPeqBand,
                        scrollable = fillVerticalHeight,
                        modifier = if (fillVerticalHeight) {
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        } else {
                            Modifier.fillMaxWidth()
                        }
                    )
                }
            }
        }
    }

    @Composable
    fun PreampAndEnhancersCard() {
        val enhancersLocked = state.userOverrodeEnhancers ||
            state.userLockedPreamp ||
            state.userPinnedBassBoost ||
            state.userPinnedVocalClarity ||
            state.userPinnedTrebleAir ||
            state.userPinnedSpeakerProtection
        MatteStudioCard(
            contentPadding = PaddingValues(14.dp),
            verticalSpacing = 12.dp
        ) {
            SectionAiHeaderControls(
                sectionKey = "enhancers",
                title = "PREAMP & QUICK ENHANCERS",
                subtitle = if (enhancersLocked) {
                    "Pinned • AI builds around it"
                } else {
                    "Zero-Drop Preamp (-2.0..0.0 dB) & AI Smart Enhancers"
                },
                masterAiEnabled = state.aiAccessEnabled,
                sectionAiEnabled = state.aiEnhancersEnabled,
                manualLocked = enhancersLocked,
                onToggleSectionAi = onToggleAiEnhancers,
                onUnlockForAi = onUnlockEnhancersOverrides
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PREAMP (ZERO-DROP)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = String.format(Locale.US, "%+.1f dB", profile.preampDb),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryColor,
                        textAlign = TextAlign.End,
                        modifier = Modifier.testTag("preamp_readout_text")
                    )
                }

                MatteStudioSlider(
                    value = profile.preampDb.coerceIn(-2.0f, 0.0f),
                    onValueChange = onSetPreamp,
                    valueRange = -2.0f..0.0f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("preamp_slider")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MatteQuickStepChip(
                        label = "-2.0",
                        highlighted = abs(profile.preampDb - (-2.0f)) < 0.05f,
                        onClick = { onSetPreamp(-2.0f) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("preamp_btn_min")
                    )
                    MatteQuickStepChip(
                        label = "-0.6",
                        onClick = { onNudgePreamp(-0.6f) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("preamp_btn_minus_06")
                    )
                    MatteQuickStepChip(
                        label = "+0.3",
                        onClick = { onNudgePreamp(0.3f) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("preamp_btn_plus_03")
                    )
                    MatteQuickStepChip(
                        label = "+0.5",
                        onClick = { onNudgePreamp(0.5f) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("preamp_btn_plus_05")
                    )
                    MatteQuickStepChip(
                        label = "0.0",
                        highlighted = abs(profile.preampDb) < 0.05f,
                        onClick = { onSetPreamp(0.0f) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("preamp_btn_reset_flat")
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MatteEnhancerPill(
                        label = "Punch Bass",
                        active = profile.bassBoost,
                        pinned = state.userPinnedBassBoost,
                        onClick = onToggleBassBoost,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("toggle_bass_boost")
                    )
                    MatteEnhancerPill(
                        label = "Vocal Clarity",
                        active = profile.vocalClarity,
                        pinned = state.userPinnedVocalClarity,
                        onClick = onToggleVocalClarity,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("toggle_vocal_clarity")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MatteEnhancerPill(
                        label = "High Air",
                        active = profile.trebleAir,
                        pinned = state.userPinnedTrebleAir,
                        onClick = onToggleTrebleAir,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("toggle_treble_air")
                    )
                    MatteEnhancerPill(
                        label = "Spk Protect",
                        active = profile.speakerProtection,
                        pinned = state.userPinnedSpeakerProtection,
                        onClick = onToggleSpeakerProtect,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("toggle_speaker_protect")
                    )
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SurroundSound,
                            contentDescription = "3D Spatial",
                            tint = if (profile.spatializerEnabled) primaryColor else mutedColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "3D Spatial",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Width ${String.format(Locale.US, "%.2fx", profile.spatialWidth)} • Mono <${profile.subMonoCutoffHz}Hz",
                                style = MaterialTheme.typography.labelSmall,
                                color = mutedColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Switch(
                        checked = profile.spatializerEnabled,
                        onCheckedChange = onSetSpatialEnabled,
                        modifier = Modifier.testTag("eq_spatial_switch")
                    )
                }
                MatteStudioSlider(
                    value = profile.spatialWidth.coerceIn(0.5f, 2.0f),
                    onValueChange = onSetSpatialWidth,
                    enabled = profile.spatializerEnabled,
                    valueRange = 0.5f..2.0f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("eq_spatial_width_slider")
                )
            }
        }
    }

    if (isLandscape) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag("eq_console_screen"),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Left Pane (58%): Full-height Unified 10-Band Spline + Vertical Faders
            Box(
                modifier = Modifier
                    .weight(0.58f)
                    .fillMaxHeight()
            ) {
                EqHeroCardContent(fillVerticalHeight = true)
            }

            // Right Pane (42%): Scrollable Top AI/Service Strip, Target + 100M Search, Preamp + Pin-ON + 3D
            LazyColumn(
                modifier = Modifier
                    .weight(0.42f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "header_card") {
                    HeaderCardContent()
                }
                item(key = "target_selector") {
                    TargetMemoryAndSearchStrip()
                }
                item(key = "preamp_enhancers") {
                    PreampAndEnhancersCard()
                }
            }
        }
    } else {
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .testTag("eq_console_screen"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item(key = "header_card") {
                HeaderCardContent()
            }
            item(key = "target_selector") {
                TargetMemoryAndSearchStrip()
            }
            item(key = "eq_hero_card") {
                EqHeroCardContent(fillVerticalHeight = false)
            }
            item(key = "preamp_enhancers") {
                PreampAndEnhancersCard()
            }
        }
    }
}

@Composable
private fun EqRtaOverlayCanvas(
    barColor: Color,
    modifier: Modifier = Modifier
) {
    val rtaBins by StudioAudioRuntime.rtaBins.collectAsStateWithLifecycle()
    Canvas(modifier = modifier.testTag("eq_rta_overlay_canvas")) {
        val count = 15
        val gap = 3.dp.toPx()
        val cellW = size.width / count
        val barW = (cellW - gap).coerceAtLeast(2.dp.toPx())
        val padBottom = 4.dp.toPx()
        val maxBarH = (size.height - padBottom * 2f).coerceAtLeast(1f)

        for (i in 0 until count) {
            val rawMag = rtaBins.getOrElse(i) { 0f }
            val mag = if (rawMag.isFinite()) rawMag.coerceIn(0f, 1f) else 0f
            if (mag <= 0.01f) continue
            val barH = mag * maxBarH
            val left = i * cellW + (cellW - barW) * 0.5f
            val top = size.height - padBottom - barH
            drawRoundRect(
                color = barColor.copy(alpha = 0.20f),
                topLeft = Offset(left, top),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            )
            drawLine(
                color = barColor.copy(alpha = 0.42f),
                start = Offset(left, top),
                end = Offset(left + barW, top),
                strokeWidth = 1.2.dp.toPx()
            )
        }
    }
}

@Composable
private fun EqSplineCurveCanvas(
    bands: List<Float>,
    accentColor: Color,
    gridColor: Color,
    surfaceColor: Color,
    modifier: Modifier = Modifier
) {
    val linePath = remember { Path() }
    val fillPath = remember { Path() }
    val dashedEffect = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) }
    val xsScratch = remember { FloatArray(16) }
    val ysScratch = remember { FloatArray(16) }

    Canvas(modifier = modifier) {
        val count = bands.size.coerceIn(2, xsScratch.size)
        val w = size.width
        val h = size.height
        val padY = 10.dp.toPx()
        val usableH = (h - padY * 2f).coerceAtLeast(1f)
        val midY = padY + usableH * 0.5f
        val colW = w / count.toFloat()

        val topGuideY = padY + usableH * 0.25f
        val botGuideY = padY + usableH * 0.75f
        drawLine(
            color = gridColor.copy(alpha = 0.4f),
            start = Offset(0f, topGuideY),
            end = Offset(w, topGuideY),
            strokeWidth = 0.75f
        )
        drawLine(
            color = gridColor.copy(alpha = 0.4f),
            start = Offset(0f, botGuideY),
            end = Offset(w, botGuideY),
            strokeWidth = 0.75f
        )

        drawLine(
            color = gridColor.copy(alpha = 0.9f),
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1.dp.toPx(),
            pathEffect = dashedEffect
        )

        for (i in 0 until count) {
            val rawG = bands.getOrElse(i) { 0f }
            val g = if (rawG.isFinite()) rawG.coerceIn(-12f, 12f) else 0f
            xsScratch[i] = colW * (i + 0.5f)
            ysScratch[i] = midY - (g / 12f) * (usableH * 0.5f)
        }

        linePath.reset()
        fillPath.reset()
        linePath.moveTo(xsScratch[0], ysScratch[0])
        fillPath.moveTo(xsScratch[0], midY)
        fillPath.lineTo(xsScratch[0], ysScratch[0])

        for (i in 0 until count - 1) {
            val midX = (xsScratch[i] + xsScratch[i + 1]) * 0.5f
            linePath.cubicTo(midX, ysScratch[i], midX, ysScratch[i + 1], xsScratch[i + 1], ysScratch[i + 1])
            fillPath.cubicTo(midX, ysScratch[i], midX, ysScratch[i + 1], xsScratch[i + 1], ysScratch[i + 1])
        }
        fillPath.lineTo(xsScratch[count - 1], midY)
        fillPath.close()

        drawPath(
            path = fillPath,
            color = accentColor.copy(alpha = 0.10f)
        )
        drawPath(
            path = linePath,
            color = accentColor,
            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
        )

        val dotRadius = if (count > 12) 2.6.dp.toPx() else 3.2.dp.toPx()
        for (i in 0 until count) {
            drawCircle(
                color = surfaceColor,
                radius = dotRadius,
                center = Offset(xsScratch[i], ysScratch[i])
            )
            drawCircle(
                color = accentColor,
                radius = dotRadius,
                center = Offset(xsScratch[i], ysScratch[i]),
                style = Stroke(width = 1.4.dp.toPx())
            )
        }
    }
}

@Composable
private fun VerticalEqFader(
    bandIndex: Int,
    freqLabel: String,
    gainDb: Float,
    accentColor: Color,
    trackColor: Color,
    thumbFillColor: Color,
    onGainChange: (Float) -> Unit,
    onDoubleTapReset: () -> Unit,
    fillAvailableHeight: Boolean = false,
    testTagPrefix: String = "eq_band_slider",
    modifier: Modifier = Modifier
) {
    var trackHeightPx by remember { mutableFloatStateOf(148f) }
    val latestOnGainChange by rememberUpdatedState(onGainChange)
    val latestOnDoubleTapReset by rememberUpdatedState(onDoubleTapReset)

    Column(
        modifier = modifier.testTag("${testTagPrefix}_$bandIndex"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = freqLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Spacer(Modifier.height(4.dp))

        Box(
            modifier = (if (fillAvailableHeight) {
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
            } else {
                Modifier
                    .fillMaxWidth()
                    .height(148.dp)
            })
                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
                .pointerInput(bandIndex, testTagPrefix) {
                    detectTapGestures(
                        onDoubleTap = { latestOnDoubleTapReset() },
                        onTap = { offset ->
                            val safeH = trackHeightPx.coerceAtLeast(1f)
                            val rawNorm = 1f - (offset.y / safeH)
                            val norm = if (rawNorm.isFinite()) rawNorm.coerceIn(0f, 1f) else 0.5f
                            val db = ((norm * 24f - 12f) * 2f).roundToInt() / 2f
                            latestOnGainChange(db)
                        }
                    )
                }
                .pointerInput(bandIndex, testTagPrefix) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        val safeH = trackHeightPx.coerceAtLeast(1f)
                        val rawNorm = 1f - (change.position.y / safeH)
                        val norm = if (rawNorm.isFinite()) rawNorm.coerceIn(0f, 1f) else 0.5f
                        val db = ((norm * 24f - 12f) * 10f).roundToInt() / 10f
                        latestOnGainChange(db)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width * 0.5f
                val pad = 9.dp.toPx()
                val usableH = (size.height - pad * 2f).coerceAtLeast(1f)
                val midY = pad + usableH * 0.5f
                val safeGain = if (gainDb.isFinite()) gainDb.coerceIn(-12f, 12f) else 0f
                val norm = ((safeGain + 12f) / 24f)
                val thumbY = pad + usableH * (1f - norm)
                val trackW = 3.dp.toPx()
                val halfTrackW = trackW * 0.5f

                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(cx - halfTrackW, pad),
                    size = Size(trackW, usableH),
                    cornerRadius = CornerRadius(halfTrackW)
                )

                drawLine(
                    color = accentColor.copy(alpha = 0.4f),
                    start = Offset(cx - 5.dp.toPx(), midY),
                    end = Offset(cx + 5.dp.toPx(), midY),
                    strokeWidth = 1.dp.toPx()
                )

                val topY = minOf(midY, thumbY)
                val barH = abs(thumbY - midY).coerceAtLeast(1f)
                drawRoundRect(
                    color = accentColor,
                    topLeft = Offset(cx - halfTrackW, topY),
                    size = Size(trackW, barH),
                    cornerRadius = CornerRadius(halfTrackW)
                )

                val thumbW = minOf(size.width - 4.dp.toPx(), 16.dp.toPx()).coerceAtLeast(10.dp.toPx())
                val thumbH = 8.dp.toPx()
                val thumbTopLeft = Offset(cx - thumbW * 0.5f, thumbY - thumbH * 0.5f)
                drawRoundRect(
                    color = thumbFillColor,
                    topLeft = thumbTopLeft,
                    size = Size(thumbW, thumbH),
                    cornerRadius = CornerRadius(4.dp.toPx())
                )
                drawRoundRect(
                    color = accentColor,
                    topLeft = thumbTopLeft,
                    size = Size(thumbW, thumbH),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = String.format(Locale.US, "%+.1f", gainDb),
            style = MaterialTheme.typography.labelSmall,
            color = if (abs(gainDb) >= 0.05f) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun ParametricEqEditor(
    peqBands: List<PeqBand>,
    bypass: Boolean,
    accentColor: Color,
    aiAccessEnabled: Boolean,
    aiPeqEnabled: Boolean,
    lockedPeqBands: Set<Int>,
    onToggleAiPeq: (Boolean) -> Unit,
    onUnlockPeqOverrides: () -> Unit,
    onUpdatePeqBand: (Int, Int?, Float?, Float?, PeqFilterType?, Boolean?) -> Unit,
    onResetPeqBand: (Int) -> Unit,
    scrollable: Boolean = false,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val bandCount = peqBands.size.coerceAtLeast(1)
    var selectedIdx by rememberSaveable { mutableIntStateOf(0) }
    val safeIdx = selectedIdx.coerceIn(0, bandCount - 1)
    val band = peqBands.getOrElse(safeIdx) {
        PeqBand(centerHz = BAND_FREQUENCIES.getOrElse(safeIdx) { 1000 })
    }
    val selectedBandLocked = safeIdx in lockedPeqBands

    val containerModifier = if (scrollable) {
        modifier
            .verticalScroll(rememberScrollState())
            .testTag("parametric_eq_editor")
    } else {
        modifier.testTag("parametric_eq_editor")
    }

    Column(
        modifier = containerModifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionAiHeaderControls(
            sectionKey = "peq",
            title = "PARAMETRIC PEQ",
            subtitle = when {
                lockedPeqBands.isNotEmpty() -> "${lockedPeqBands.size} band locked • AI tunes unlocked bands"
                aiAccessEnabled && aiPeqEnabled -> "AI tunes Hz, Gain, Q & Filter Type"
                else -> "Manual Parametric Control"
            },
            masterAiEnabled = aiAccessEnabled,
            sectionAiEnabled = aiPeqEnabled,
            manualLocked = lockedPeqBands.isNotEmpty(),
            onToggleSectionAi = onToggleAiPeq,
            onUnlockForAi = onUnlockPeqOverrides
        )

        // Scrollable Band Selector Strip B1..BN
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            peqBands.forEachIndexed { idx, b ->
                val isSelected = idx == safeIdx
                val isLocked = idx in lockedPeqBands
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { selectedIdx = idx }
                        .testTag("peq_band_chip_$idx")
                ) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        border = BorderStroke(
                            0.5.dp,
                            when {
                                isSelected -> accentColor
                                isLocked -> studioColors.bypassAmber
                                else -> studioColors.cardBorder
                            }
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                if (isLocked) {
                                    MatteStatusDot(
                                        color = studioColors.bypassAmber,
                                        size = 4.dp
                                    )
                                }
                                Text(
                                    text = "B${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (!b.enabled) {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    } else if (isSelected) {
                                        accentColor
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                            }
                            Text(
                                text = if (b.centerHz >= 1000) {
                                    String.format(Locale.US, "%.1fk", b.centerHz / 1000f)
                                } else {
                                    "${b.centerHz}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Selected Parametric Band Parameters
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(0.5.dp, studioColors.cardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Band ${safeIdx + 1} • ${band.filterType.apoCode}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (bypass) studioColors.bypassAmber else MaterialTheme.colorScheme.onSurface
                        )
                        if (selectedBandLocked) {
                            Surface(
                                color = studioColors.bypassAmberContainer,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(0.5.dp, studioColors.bypassAmber),
                                modifier = Modifier.testTag("peq_band_locked_badge")
                            ) {
                                Text(
                                    text = "LOCKED",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = studioColors.bypassAmber,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onResetPeqBand(safeIdx) },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("peq_reset_band_button")
                        ) {
                            Text("Reset", style = MaterialTheme.typography.labelSmall)
                        }
                        Switch(
                            checked = band.enabled,
                            onCheckedChange = { enabled ->
                                onUpdatePeqBand(safeIdx, null, null, null, null, enabled)
                            },
                            modifier = Modifier.testTag("peq_band_enable_switch")
                        )
                    }
                }

                // Filter Type Pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PeqFilterType.entries.forEach { type ->
                        val activeType = band.filterType == type
                        MatteSegmentedPill(
                            label = type.label,
                            active = activeType,
                            showDot = false,
                            onClick = { onUpdatePeqBand(safeIdx, null, null, null, type, null) },
                            contentDesc = "Select ${type.label} filter",
                            modifier = Modifier
                                .weight(1f)
                                .testTag("peq_type_${type.id}")
                        )
                    }
                }

                // Logarithmic Center Frequency Slider (20 Hz .. 20,000 Hz)
                val logNorm = (ln(band.centerHz.coerceIn(20, 20000) / 20.0) / ln(1000.0)).toFloat().coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Frequency", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = if (band.centerHz >= 1000) {
                                String.format(Locale.US, "%.2f kHz", band.centerHz / 1000f)
                            } else {
                                "${band.centerHz} Hz"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor
                        )
                    }
                    MatteStudioSlider(
                        value = logNorm,
                        onValueChange = { norm ->
                            val safeNorm = if (norm.isFinite()) norm.coerceIn(0f, 1f) else 0.5f
                            val hz = (20.0 * 1000.0.pow(safeNorm.toDouble())).roundToInt().coerceIn(20, 20000)
                            onUpdatePeqBand(safeIdx, hz, null, null, null, null)
                        },
                        enabled = band.enabled,
                        valueRange = 0f..1f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("peq_freq_slider")
                    )
                }

                // Gain Slider (-12..+12 dB)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Gain", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = String.format(Locale.US, "%+.1f dB", if (band.gainDb.isFinite()) band.gainDb else 0f),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor
                        )
                    }
                    MatteStudioSlider(
                        value = (if (band.gainDb.isFinite()) band.gainDb else 0f).coerceIn(-12f, 12f),
                        onValueChange = { g -> onUpdatePeqBand(safeIdx, null, g, null, null, null) },
                        enabled = band.enabled,
                        valueRange = -12f..12f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("peq_gain_slider")
                    )
                }

                // Q Factor Slider (0.30 .. 8.00)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Q Bandwidth", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = String.format(Locale.US, "Q %.2f", if (band.q.isFinite()) band.q else 1.41f),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor
                        )
                    }
                    MatteStudioSlider(
                        value = (if (band.q.isFinite()) band.q else 1.41f).coerceIn(0.30f, 8.0f),
                        onValueChange = { q -> onUpdatePeqBand(safeIdx, null, null, q, null, null) },
                        enabled = band.enabled,
                        valueRange = 0.30f..8.0f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("peq_q_slider")
                    )
                }
            }
        }
    }
}
