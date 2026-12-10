package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.StudioAudioRuntime
import com.example.dsp.CoreTenBandDspEngine
import com.example.dsp.Master360MotionEngine
import com.example.model.MasterOrbitMode
import com.example.model.SoundSeparationMode
import com.example.model.SpeakerNode
import com.example.model.StudioEqUiState
import com.example.ui.components.InteractiveSpeakerMapCanvas
import com.example.ui.components.SectionAiHeaderControls
import com.example.ui.theme.LocalStudioColors
import java.util.Locale
import kotlin.math.abs

private val FLOW_SEP_TAG_LABELS = listOf(
    "Z1 SUB -> SUB",
    "Z2 KICK -> SUB",
    "Z3 VOCAL -> C",
    "Z4 INST -> L/R",
    "Z5 PERC -> SL/SR",
    "Z6 AIR -> BL/BR"
)

/**
 * Minimalist Matte Studio [FLOW] 360° Speaker Map Screen.
 *
 * - Isolates 30 FPS telemetry (`masterPeakDb`, `liveMasterAzimuthDeg`) into small leaf composables
 *   collecting directly from [StudioAudioRuntime] so outer UI does not recompose at 30 FPS.
 * - Portrait: single scrollable vertical layout.
 * - Landscape (`isLandscape = true`): balanced two-pane console with square radar map pinned on
 *   the left and scrollable motion/geometry/channel matrix controls on the right.
 */
@Composable
fun FlowSpeakerMapScreen(
    state: StudioEqUiState,
    onToggleAiFlowMap: (Boolean) -> Unit,
    onToggleFlowAiMode: (Boolean) -> Unit,
    onUnlockFlowMap: () -> Unit,
    onToggleRouteNode: (String) -> Unit,
    onClearCustomRoute: () -> Unit,
    onResetDefaultRoute: () -> Unit,
    onUpdateSpeakerPosition: (String, Float, Float) -> Unit,
    onResetSpeakerPositions: () -> Unit,
    onToggleMaster360Orbit: (Boolean) -> Unit = {},
    onSelectMasterOrbitMode: (MasterOrbitMode) -> Unit = {},
    onSetMasterOrbitSpeed: (Float) -> Unit = {},
    onSetMasterOrbitRadius: (Float) -> Unit = {},
    onToggleAiOrbitSpeed: (Boolean) -> Unit = {},
    onUnlockOrbitSpeed: () -> Unit = {},
    onToggleAiOrbitRadius: (Boolean) -> Unit = {},
    onUnlockOrbitRadius: () -> Unit = {},
    onLiveMasterPositionTick: (Float, Float) -> Unit = { _, _ -> },
    onToggleSoundSeparation: (Boolean) -> Unit = {},
    onSelectSoundSeparationMode: (SoundSeparationMode) -> Unit = {},
    onSetSoundSeparationStrength: (Float) -> Unit = {},
    onToggleAiSoundSeparation: (Boolean) -> Unit = {},
    onUnlockSoundSeparation: () -> Unit = {},
    onToggleAiSoundSeparationStrength: (Boolean) -> Unit = {},
    onUnlockSoundSeparationStrength: () -> Unit = {},
    modifier: Modifier = Modifier,
    isLandscape: Boolean = false
) {
    val studioColors = LocalStudioColors.current
    val profile = state.profile
    val nodes = SpeakerNode.entries
    val nodeRows = remember { nodes.chunked(3) }
    val shouldAnimate = state.isAudioActive && state.isScreenInteractive && !state.bypass
    val effectivePattern = if (state.masterOrbitMode == MasterOrbitMode.AI_SMART) {
        state.masterAiEffectivePattern
    } else {
        state.masterOrbitMode
    }
    val orbitMoving = shouldAnimate &&
        state.master360OrbitEnabled &&
        effectivePattern != MasterOrbitMode.STATIC_CENTER

    val primaryColor = MaterialTheme.colorScheme.primary
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val emeraldColor = studioColors.liveEmerald
    val borderColor = studioColors.cardBorder

    val matteSliderColors = SliderDefaults.colors(
        thumbColor = primaryColor,
        activeTrackColor = primaryColor,
        inactiveTrackColor = studioColors.meterTrack,
        disabledThumbColor = mutedColor.copy(alpha = 0.45f),
        disabledActiveTrackColor = mutedColor.copy(alpha = 0.25f),
        disabledInactiveTrackColor = studioColors.meterTrack.copy(alpha = 0.5f)
    )

    val routedLabel = remember(profile.customRoute) {
        if (profile.customRoute.isEmpty() || profile.customRoute.size == SpeakerNode.entries.size) {
            "ALL (13)"
        } else {
            "${profile.customRoute.size} / 13"
        }
    }

    val rendererLabel = when {
        shouldAnimate && orbitMoving -> "360° LIVE"
        shouldAnimate -> "30 FPS LIVE"
        else -> "IDLE 0% CPU"
    }

    val lockSuffix = if (state.lockedFlowNodes.isNotEmpty()) {
        " • ${state.lockedFlowNodes.size} locked"
    } else {
        ""
    }
    val routedCount = if (profile.customRoute.isEmpty()) SpeakerNode.entries.size else profile.customRoute.size
    val phoneTag = if (state.phoneManifold5MActive) " • 5M Phone-360" else ""

    @Composable
    fun FlowModeToggleRow() {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = state.flowAiMode,
                onClick = { onToggleFlowAiMode(true) },
                enabled = state.aiAccessEnabled && state.aiFlowMapEnabled,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = "FLOW AI positioning mode",
                        modifier = Modifier.size(15.dp)
                    )
                },
                label = { Text("AI Mode", maxLines = 1) },
                border = BorderStroke(
                    0.5.dp,
                    if (state.flowAiMode) primaryColor else borderColor
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("flow_mode_ai"),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    labelColor = mutedColor,
                    selectedContainerColor = primaryContainer,
                    selectedLabelColor = primaryColor,
                    selectedLeadingIconColor = primaryColor
                )
            )
            FilterChip(
                selected = !state.flowAiMode,
                onClick = { onToggleFlowAiMode(false) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = "FLOW Manual positioning mode",
                        modifier = Modifier.size(15.dp)
                    )
                },
                label = { Text("Manual", maxLines = 1) },
                border = BorderStroke(
                    0.5.dp,
                    if (!state.flowAiMode) primaryColor else borderColor
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("flow_mode_manual"),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    labelColor = mutedColor,
                    selectedContainerColor = primaryContainer,
                    selectedLabelColor = primaryColor,
                    selectedLeadingIconColor = primaryColor
                )
            )
        }
    }

    @Composable
    fun SoundSeparationToggleRow() {
        val selectedMode = state.soundSeparationMode
        val effectiveMode = state.effectiveSoundSeparationMode
        val activeSummary = if (selectedMode == SoundSeparationMode.AUTO_AI) {
            "Auto AI (${effectiveMode.label}): ${effectiveMode.tagSummary}"
        } else {
            selectedMode.tagSummary
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("flow_sound_separation_row"),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(0.5.dp, if (state.soundSeparationEnabled) primaryColor.copy(alpha = 0.55f) else borderColor)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SectionAiHeaderControls(
                    sectionKey = "sound_separation",
                    title = if (state.soundSeparationEnabled && state.activeMusicGenreLabel.isNotBlank()) {
                        "SOUND SEPARATION • ${state.activeMusicGenreLabel}"
                    } else {
                        "SOUND SEPARATION (SPATIAL SPLIT)"
                    },
                    subtitle = if (state.soundSeparationEnabled) {
                        activeSummary
                    } else {
                        "6-zone multi-band stem separation disabled"
                    },
                    masterAiEnabled = state.aiAccessEnabled,
                    sectionAiEnabled = state.aiSoundSeparationEnabled,
                    manualLocked = state.userOverrodeSoundSeparationMode,
                    onToggleSectionAi = onToggleAiSoundSeparation,
                    onUnlockForAi = onUnlockSoundSeparation
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (state.soundSeparationEnabled) {
                            "Enable 6-Zone Spatial Stem Separation"
                        } else {
                            "6-Zone Spatial Stem Separation: OFF"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = state.soundSeparationEnabled,
                        onCheckedChange = onToggleSoundSeparation,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("flow_sound_separation_switch")
                    )
                }

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("flow_sound_separation_mode_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(
                        items = SoundSeparationMode.entries,
                        key = { it.id }
                    ) { mode ->
                        val isSelected = selectedMode == mode
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectSoundSeparationMode(mode) },
                            enabled = state.soundSeparationEnabled && (mode != SoundSeparationMode.AUTO_AI || state.aiAccessEnabled),
                            label = {
                                Text(
                                    text = if (mode == SoundSeparationMode.AUTO_AI) {
                                        "Auto AI (${effectiveMode.label})"
                                    } else {
                                        mode.label
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1
                                )
                            },
                            border = BorderStroke(
                                0.5.dp,
                                if (isSelected) primaryColor else borderColor
                            ),
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                labelColor = mutedColor,
                                selectedContainerColor = primaryContainer,
                                selectedLabelColor = primaryColor
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("flow_sep_mode_${mode.id}")
                        )
                    }
                }

                val strengthAiMasterEnabled = state.aiAccessEnabled && state.aiSoundSeparationEnabled
                val strengthAiSwitchOn = strengthAiMasterEnabled && state.aiSoundSeparationStrengthEnabled
                val strengthAiActive = strengthAiSwitchOn && !state.userOverrodeSoundSeparationStrength
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("flow_sep_strength_block"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "Separation Strength",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Text(
                                text = String.format(Locale.US, "%.2fx", state.soundSeparationStrength),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (state.soundSeparationEnabled) primaryColor else mutedColor,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("flow_sep_strength_value")
                            )
                            if (state.userOverrodeSoundSeparationStrength && strengthAiSwitchOn) {
                                TextButton(
                                    onClick = onUnlockSoundSeparationStrength,
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("unlock_ai_button_sound_sep_strength"),
                                    contentPadding = PaddingValues(horizontal = 6.dp)
                                ) {
                                    Text(
                                        text = "Unlock",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = primaryColor,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(
                                    enabled = strengthAiMasterEnabled,
                                    role = Role.Switch
                                ) { onToggleAiSoundSeparationStrength(!state.aiSoundSeparationStrengthEnabled) }
                                .semantics { contentDescription = "Toggle AI for Separation Strength" }
                                .testTag("ai_toggle_sound_sep_strength")
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (strengthAiSwitchOn) primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(
                                    0.5.dp,
                                    if (strengthAiSwitchOn) primaryColor else borderColor
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (strengthAiActive) emeraldColor
                                                else if (strengthAiSwitchOn) studioColors.bypassAmber
                                                else mutedColor.copy(alpha = 0.45f)
                                            )
                                    )
                                    Text(
                                        text = if (strengthAiSwitchOn) "AI ON" else "OFF",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (strengthAiSwitchOn) primaryColor else mutedColor,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val strengthPresets = listOf(
                            Triple("Natural", 0.75f, "flow_sep_strength_natural"),
                            Triple("Studio", 1.00f, "flow_sep_strength_studio"),
                            Triple("Ultra", 1.30f, "flow_sep_strength_ultra")
                        )
                        strengthPresets.forEach { (chipLabel, targetVal, tag) ->
                            val isSelected = abs(state.soundSeparationStrength - targetVal) < 0.03f
                            Surface(
                                onClick = { onSetSoundSeparationStrength(targetVal) },
                                enabled = state.soundSeparationEnabled,
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSelected) primaryContainer else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(
                                    0.5.dp,
                                    if (isSelected) primaryColor else borderColor
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(tag)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = chipLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (!state.soundSeparationEnabled) {
                                            mutedColor.copy(alpha = 0.45f)
                                        } else if (isSelected) {
                                            primaryColor
                                        } else {
                                            mutedColor
                                        },
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Clip
                                    )
                                }
                            }
                        }
                    }

                    val safeStrength = (if (state.soundSeparationStrength.isFinite()) state.soundSeparationStrength else 1.0f)
                        .coerceIn(0.50f, 1.35f)
                    Slider(
                        value = safeStrength,
                        onValueChange = { onSetSoundSeparationStrength(it) },
                        valueRange = 0.50f..1.35f,
                        enabled = state.soundSeparationEnabled,
                        colors = matteSliderColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("flow_sep_strength_slider")
                    )
                }

                LiveSoundObjectsStrip(
                    soundSeparationEnabled = state.soundSeparationEnabled,
                    isAudioActive = state.isAudioActive,
                    bypass = state.bypass,
                    primaryColor = primaryColor,
                    emeraldColor = emeraldColor,
                    mutedColor = mutedColor,
                    borderColor = borderColor
                )
            }
        }
    }

    @Composable
    fun MotionAndActionsBlock() {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("master_360_orbit_panel"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.SurroundSound,
                        contentDescription = "360 degree moving master surround sound",
                        tint = if (orbitMoving) emeraldColor else primaryColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "360° MASTER MOTION",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        LiveOrbitDirectionSubtitle(
                            bypass = state.bypass,
                            master360OrbitEnabled = state.master360OrbitEnabled,
                            masterOrbitMode = state.masterOrbitMode,
                            isAudioActive = state.isAudioActive,
                            orbitMoving = orbitMoving,
                            directive = state.masterMotionDirective,
                            accentColor = if (orbitMoving) emeraldColor else mutedColor
                        )
                    }
                }
                Switch(
                    checked = state.master360OrbitEnabled && state.masterOrbitMode != MasterOrbitMode.STATIC_CENTER,
                    onCheckedChange = onToggleMaster360Orbit,
                    modifier = Modifier.testTag("master_orbit_switch")
                )
            }

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(MasterOrbitMode.entries, key = { it.id }) { mode ->
                    val selected = state.masterOrbitMode == mode &&
                        (mode == MasterOrbitMode.STATIC_CENTER || state.master360OrbitEnabled)
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectMasterOrbitMode(mode) },
                        label = {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        },
                        border = BorderStroke(
                            0.5.dp,
                            if (selected) primaryColor else borderColor
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("master_orbit_mode_${mode.id}"),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            labelColor = mutedColor,
                            selectedContainerColor = primaryContainer,
                            selectedLabelColor = primaryColor
                        )
                    )
                }
            }

            MotionParameterSliderRow(
                label = "Orbit Speed",
                valueText = String.format(Locale.US, "%.2fx", state.masterOrbitSpeed),
                value = state.masterOrbitSpeed,
                valueRange = 0.15f..1.50f,
                sliderEnabled = state.master360OrbitEnabled && state.masterOrbitMode != MasterOrbitMode.STATIC_CENTER,
                onValueChange = onSetMasterOrbitSpeed,
                sliderTag = "master_orbit_speed_slider",
                aiEnabled = state.aiOrbitSpeedEnabled,
                aiMasterEnabled = state.aiAccessEnabled,
                userOverrode = state.userOverrodeOrbitSpeed,
                onToggleAi = onToggleAiOrbitSpeed,
                onUnlockAi = onUnlockOrbitSpeed,
                aiToggleTag = "ai_toggle_orbit_speed",
                unlockTag = "unlock_ai_button_orbit_speed",
                sliderColors = matteSliderColors
            )

            MotionParameterSliderRow(
                label = "Sweep Radius",
                valueText = "${((state.masterOrbitRadius / 0.34f) * 100f).toInt().coerceIn(20, 100)}%",
                value = state.masterOrbitRadius,
                valueRange = 0.08f..0.34f,
                sliderEnabled = state.master360OrbitEnabled && state.masterOrbitMode != MasterOrbitMode.STATIC_CENTER,
                onValueChange = onSetMasterOrbitRadius,
                sliderTag = "master_orbit_radius_slider",
                aiEnabled = state.aiOrbitRadiusEnabled,
                aiMasterEnabled = state.aiAccessEnabled,
                userOverrode = state.userOverrodeOrbitRadius,
                onToggleAi = onToggleAiOrbitRadius,
                onUnlockAi = onUnlockOrbitRadius,
                aiToggleTag = "ai_toggle_orbit_radius",
                unlockTag = "unlock_ai_button_orbit_radius",
                sliderColors = matteSliderColors
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onClearCustomRoute,
                border = BorderStroke(0.5.dp, borderColor),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("clear_custom_route_button"),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.ClearAll,
                    contentDescription = "Clear custom route",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("All Open", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            OutlinedButton(
                onClick = onResetDefaultRoute,
                border = BorderStroke(0.5.dp, borderColor),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("default_custom_route_button"),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text("Default Route", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            OutlinedButton(
                onClick = onResetSpeakerPositions,
                border = BorderStroke(0.5.dp, borderColor),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("reset_layout_button"),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = "Reset speaker layout",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("Layout", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }

    @Composable
    fun GeometryCard(modifier: Modifier = Modifier) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .testTag("core_dsp_geometry_card"),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(0.5.dp, borderColor),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Memory,
                            contentDescription = "MappedByteBuffer 10-Band DSP",
                            tint = primaryColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "10-BAND MMAP DSP & GEOMETRY",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = if (state.coreDspMappedBytes > 0) {
                            String.format(Locale.US, "%.1f KB MMap", state.coreDspMappedBytes / 1024.0f)
                        } else {
                            "Init..."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = emeraldColor
                    )
                }

                LiveGeometryTelemetryBar(
                    positions = profile.speakerPositions,
                    customRoute = profile.customRoute,
                    nodeGains = profile.speakerNodeGains,
                    nodePercentages = profile.speakerNodePercentages,
                    lockedNodes = state.lockedFlowNodes,
                    bypass = state.bypass,
                    lookupUs = state.coreDspLookupUs,
                    primaryColor = primaryColor,
                    emeraldColor = emeraldColor,
                    borderColor = borderColor,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = buildString {
                        if (state.phoneManifold5MActive && state.phoneManifold5MSummary.isNotBlank()) {
                            append(state.phoneManifold5MSummary)
                            append(" • ")
                        }
                        append("Mono Sub <${profile.subMonoCutoffHz} Hz • Preamp ${String.format(Locale.US, "%+.1f dB", profile.preampDb)} • Limiter ${String.format(Locale.US, "%.1f dBTP", profile.limiterCeilingDb)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = mutedColor
                )
            }
        }
    }

    @Composable
    fun ChannelMatrixCard(modifier: Modifier = Modifier) {
        Card(
            modifier = modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(0.5.dp, borderColor),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val routeModeLabel = when {
                    state.autoRouteMode -> "AI AUTO"
                    state.userOverrodeFlowMap -> "MANUAL LOCK"
                    else -> "MANUAL"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "CHANNEL MATRIX",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = routeModeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.autoRouteMode) emeraldColor else primaryColor,
                        maxLines = 1
                    )
                }

                val defaultNodePositions = remember { SpeakerNode.defaultNormalizedPositions() }
                val fallbackMasterPos = profile.speakerPositions[SpeakerNode.MASTER.key]

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    nodeRows.forEach { rowNodes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowNodes.forEach { node ->
                                val selected = profile.customRoute.isEmpty() || profile.customRoute.contains(node.key)
                                val basePct = (profile.speakerNodePercentages[node.key] ?: 85).coerceIn(0, 100)
                                val coord = profile.speakerPositions[node.key] ?: defaultNodePositions[node.key]
                                ChannelMatrixNodeChip(
                                    node = node,
                                    selected = selected,
                                    basePct = basePct,
                                    speakerX = coord?.x ?: 0.50f,
                                    speakerY = coord?.y ?: 0.50f,
                                    fallbackMasterX = fallbackMasterPos?.x ?: 0.50f,
                                    fallbackMasterY = fallbackMasterPos?.y ?: 0.50f,
                                    bypass = state.bypass,
                                    isLocked = state.lockedFlowNodes.contains(node.key),
                                    primaryColor = primaryColor,
                                    primaryContainer = primaryContainer,
                                    emeraldColor = emeraldColor,
                                    mutedColor = mutedColor,
                                    borderColor = borderColor,
                                    onToggleRouteNode = onToggleRouteNode,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat(3 - rowNodes.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }

    if (isLandscape) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag("flow_speaker_map_screen"),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Left Pane (48%): Centered Square 360° Speaker Radar Canvas + AI/Manual Switch
            Card(
                modifier = Modifier
                    .weight(0.48f)
                    .fillMaxHeight(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(0.5.dp, borderColor),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    FlowModeToggleRow()
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        val canvasSquareSize = minOf(maxWidth, maxHeight)
                        InteractiveSpeakerMapCanvas(
                            persistedPositions = profile.speakerPositions,
                            customRoute = profile.customRoute,
                            speakerLevels = state.speakerLevels,
                            speakerDbs = state.speakerDbs,
                            masterPeakDb = state.masterPeakDb,
                            spatialWidth = profile.spatialWidth,
                            spatialDepth = profile.spatialDepth,
                            shouldAnimate = shouldAnimate,
                            onToggleRouteNode = onToggleRouteNode,
                            onCommitSpeakerPosition = onUpdateSpeakerPosition,
                            speakerNodeGains = profile.speakerNodeGains,
                            speakerNodePercentages = profile.speakerNodePercentages,
                            acousticFocusPoint = state.acousticFocusPoint,
                            lockedNodes = state.lockedFlowNodes,
                            master360OrbitEnabled = state.master360OrbitEnabled,
                            masterOrbitMode = state.masterOrbitMode,
                            masterOrbitSpeed = state.masterOrbitSpeed,
                            masterOrbitRadius = state.masterOrbitRadius,
                            liveMasterPosition = state.liveMasterPosition,
                            isServiceRunning = state.isServiceRunning,
                            isBypassed = state.bypass,
                            masterAiEffectivePattern = state.masterAiEffectivePattern,
                            masterTeleportNonce = state.masterTeleportNonce,
                            masterTeleportOrigin = state.masterTeleportOrigin,
                            onLiveMasterPositionTick = onLiveMasterPositionTick,
                            modifier = Modifier.size(canvasSquareSize)
                        )
                    }
                }
            }

            // Right Pane (52%): Scrollable Telemetry, Sound Separation, 360° Motion Controls, MMAP Geometry & 3-col Matrix
            LazyColumn(
                modifier = Modifier
                    .weight(0.52f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "flow_stats") {
                    FlowTopTelemetryBar(
                        shouldAnimate = shouldAnimate,
                        routedLabel = routedLabel,
                        rendererLabel = rendererLabel,
                        soundSeparationEnabled = state.soundSeparationEnabled,
                        emeraldColor = emeraldColor,
                        amberColor = studioColors.bypassAmber,
                        mutedColor = mutedColor,
                        primaryColor = primaryColor,
                        borderColor = borderColor,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item(key = "flow_sound_sep") {
                    SoundSeparationToggleRow()
                }

                item(key = "flow_motion_card") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(0.5.dp, borderColor),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SectionAiHeaderControls(
                                sectionKey = "flow_map",
                                title = "FLOW 360° SPEAKER MAP",
                                subtitle = if (state.autoRouteMode) {
                                    "AI Dynamic ($routedCount/13)$phoneTag$lockSuffix"
                                } else {
                                    "Tap to route • Drag to place$phoneTag$lockSuffix"
                                },
                                masterAiEnabled = state.aiAccessEnabled,
                                sectionAiEnabled = state.aiFlowMapEnabled,
                                manualLocked = state.userOverrodeFlowMap,
                                onToggleSectionAi = onToggleAiFlowMap,
                                onUnlockForAi = onUnlockFlowMap
                            )
                            MotionAndActionsBlock()
                        }
                    }
                }

                item(key = "core_dsp_geometry_card") {
                    GeometryCard()
                }

                item(key = "flow_route_chips") {
                    ChannelMatrixCard()
                }
            }
        }
    } else {
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .testTag("flow_speaker_map_screen"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item(key = "flow_stats") {
                FlowTopTelemetryBar(
                    shouldAnimate = shouldAnimate,
                    routedLabel = routedLabel,
                    rendererLabel = rendererLabel,
                    soundSeparationEnabled = state.soundSeparationEnabled,
                    emeraldColor = emeraldColor,
                    amberColor = studioColors.bypassAmber,
                    mutedColor = mutedColor,
                    primaryColor = primaryColor,
                    borderColor = borderColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 680.dp)
                )
            }

            item(key = "flow_canvas_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 680.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(0.5.dp, borderColor),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionAiHeaderControls(
                            sectionKey = "flow_map",
                            title = "FLOW 360° SPEAKER MAP",
                            subtitle = if (state.autoRouteMode) {
                                "AI Dynamic ($routedCount/13)$phoneTag$lockSuffix"
                            } else {
                                "Tap to route • Drag to place$phoneTag$lockSuffix"
                            },
                            masterAiEnabled = state.aiAccessEnabled,
                            sectionAiEnabled = state.aiFlowMapEnabled,
                            manualLocked = state.userOverrodeFlowMap,
                            onToggleSectionAi = onToggleAiFlowMap,
                            onUnlockForAi = onUnlockFlowMap
                        )

                        FlowModeToggleRow()
                        SoundSeparationToggleRow()

                        InteractiveSpeakerMapCanvas(
                            persistedPositions = profile.speakerPositions,
                            customRoute = profile.customRoute,
                            speakerLevels = state.speakerLevels,
                            speakerDbs = state.speakerDbs,
                            masterPeakDb = state.masterPeakDb,
                            spatialWidth = profile.spatialWidth,
                            spatialDepth = profile.spatialDepth,
                            shouldAnimate = shouldAnimate,
                            onToggleRouteNode = onToggleRouteNode,
                            onCommitSpeakerPosition = onUpdateSpeakerPosition,
                            speakerNodeGains = profile.speakerNodeGains,
                            speakerNodePercentages = profile.speakerNodePercentages,
                            acousticFocusPoint = state.acousticFocusPoint,
                            lockedNodes = state.lockedFlowNodes,
                            master360OrbitEnabled = state.master360OrbitEnabled,
                            masterOrbitMode = state.masterOrbitMode,
                            masterOrbitSpeed = state.masterOrbitSpeed,
                            masterOrbitRadius = state.masterOrbitRadius,
                            liveMasterPosition = state.liveMasterPosition,
                            isServiceRunning = state.isServiceRunning,
                            isBypassed = state.bypass,
                            masterAiEffectivePattern = state.masterAiEffectivePattern,
                            masterTeleportNonce = state.masterTeleportNonce,
                            masterTeleportOrigin = state.masterTeleportOrigin,
                            onLiveMasterPositionTick = onLiveMasterPositionTick
                        )

                        HorizontalDivider(thickness = 0.5.dp, color = borderColor)

                        MotionAndActionsBlock()
                    }
                }
            }

            item(key = "core_dsp_geometry_card") {
                GeometryCard(modifier = Modifier.widthIn(max = 680.dp))
            }

            item(key = "flow_route_chips") {
                ChannelMatrixCard(modifier = Modifier.widthIn(max = 680.dp))
            }
        }
    }
}

@Composable
private fun FlowTopTelemetryBar(
    shouldAnimate: Boolean,
    routedLabel: String,
    rendererLabel: String,
    soundSeparationEnabled: Boolean,
    emeraldColor: Color,
    amberColor: Color,
    mutedColor: Color,
    primaryColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, borderColor)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "PEAK",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    LivePeakMetricValue(
                        accent = if (shouldAnimate) emeraldColor else mutedColor
                    )
                }
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .fillMaxHeight()
                        .padding(vertical = 8.dp)
                        .background(borderColor)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "ROUTED",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    Text(
                        text = routedLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = primaryColor,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .fillMaxHeight()
                        .padding(vertical = 8.dp)
                        .background(borderColor)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "RENDERER",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    Text(
                        text = rendererLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (shouldAnimate) emeraldColor else amberColor,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = borderColor)
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("flow_sound_separation_tags"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val tagColor = if (soundSeparationEnabled) primaryColor else mutedColor.copy(alpha = 0.55f)
                items(
                    items = FLOW_SEP_TAG_LABELS,
                    key = { it }
                ) { tag ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (soundSeparationEnabled) 0.7f else 0.35f),
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(0.5.dp, if (soundSeparationEnabled) primaryColor.copy(alpha = 0.35f) else borderColor)
                    ) {
                        Text(
                            text = tag,
                            style = MaterialTheme.typography.labelSmall,
                            color = tagColor,
                            fontWeight = if (soundSeparationEnabled) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LivePeakMetricValue(accent: Color) {
    val peakDb by StudioAudioRuntime.masterPeakDb.collectAsStateWithLifecycle()
    Text(
        text = if (peakDb <= -68f) "-∞ dB" else String.format(Locale.US, "%.1f dB", peakDb),
        style = MaterialTheme.typography.labelLarge,
        color = accent,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun LiveOrbitDirectionSubtitle(
    bypass: Boolean,
    master360OrbitEnabled: Boolean,
    masterOrbitMode: MasterOrbitMode,
    isAudioActive: Boolean,
    orbitMoving: Boolean,
    directive: String,
    accentColor: Color
) {
    val azimuthDeg by StudioAudioRuntime.liveMasterAzimuthDeg.collectAsStateWithLifecycle()
    val statusBadge = when {
        bypass -> "BYPASSED • STANDBY"
        !master360OrbitEnabled || masterOrbitMode == MasterOrbitMode.STATIC_CENTER ->
            "CENTER FIXED"
        !isAudioActive ->
            "PAUSED • WAITING FOR AUDIO"
        orbitMoving -> {
            val dir = Master360MotionEngine.formatDirectionLabel(
                azimuthDeg = azimuthDeg,
                isMoving = true
            )
            "$directive • $dir"
        }
        else -> directive
    }
    Text(
        text = statusBadge,
        style = MaterialTheme.typography.labelSmall,
        color = accentColor,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("master_orbit_direction_badge")
    )
}

@Composable
private fun LiveGeometryTelemetryBar(
    positions: Map<String, com.example.model.SpeakerCoordinate>,
    customRoute: List<String>,
    nodeGains: Map<String, Float>,
    nodePercentages: Map<String, Int>,
    lockedNodes: Set<String>,
    bypass: Boolean,
    lookupUs: Float,
    primaryColor: Color,
    emeraldColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier
) {
    val liveMasterPos by StudioAudioRuntime.liveMasterPosition.collectAsStateWithLifecycle()
    val effectiveMasterPos = if (bypass) {
        positions["MASTER"] ?: com.example.model.SpeakerCoordinate(0.5f, 0.5f)
    } else {
        liveMasterPos
    }
    val geometry = remember(
        positions,
        customRoute,
        nodeGains,
        nodePercentages,
        effectiveMasterPos,
        lockedNodes
    ) {
        CoreTenBandDspEngine.computeSpatialGeometry(
            positions = positions,
            customRoute = customRoute,
            nodeGains = nodeGains,
            nodePercentages = nodePercentages,
            masterOverride = effectiveMasterPos,
            lockedNodes = lockedNodes
        )
    }
    val balanceLabel = when {
        abs(geometry.stageBalance) < 0.04f -> "CENTER"
        geometry.stageBalance < 0f -> String.format(Locale.US, "L %.0f%%", abs(geometry.stageBalance) * 100f)
        else -> String.format(Locale.US, "R %.0f%%", geometry.stageBalance * 100f)
    }
    UnifiedTelemetryBar(
        items = listOf(
            Triple("STAGE BAL", balanceLabel, primaryColor),
            Triple("360° SPREAD", String.format(Locale.US, "%.0f°", geometry.azimuthSpreadDeg), emeraldColor),
            Triple("LUT LOOKUP", String.format(Locale.US, "%.0f µs", lookupUs.coerceAtLeast(1f)), primaryColor)
        ),
        borderColor = borderColor,
        modifier = modifier
    )
}

@Composable
private fun UnifiedTelemetryBar(
    items: List<Triple<String, String, Color>>,
    borderColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { idx, (label, value, accent) ->
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    Text(
                        text = value,
                        style = MaterialTheme.typography.labelLarge,
                        color = accent,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (idx < items.lastIndex) {
                    Box(
                        modifier = Modifier
                            .width(0.5.dp)
                            .fillMaxHeight()
                            .padding(vertical = 8.dp)
                            .background(borderColor)
                    )
                }
            }
        }
    }
}

@Composable
private fun MotionParameterSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    sliderEnabled: Boolean,
    onValueChange: (Float) -> Unit,
    sliderTag: String,
    aiEnabled: Boolean,
    aiMasterEnabled: Boolean,
    userOverrode: Boolean,
    onToggleAi: (Boolean) -> Unit,
    onUnlockAi: () -> Unit,
    aiToggleTag: String,
    unlockTag: String,
    sliderColors: SliderColors
) {
    val studioColors = LocalStudioColors.current
    val aiActive = aiMasterEnabled && aiEnabled && !userOverrode
    val aiSwitchOn = aiMasterEnabled && aiEnabled

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false
                )
                if (userOverrode && aiSwitchOn) {
                    TextButton(
                        onClick = onUnlockAi,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag(unlockTag),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text(
                            text = "Unlock",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(
                        enabled = aiMasterEnabled,
                        role = Role.Switch
                    ) { onToggleAi(!aiEnabled) }
                    .semantics { contentDescription = "Toggle AI for $label" }
                    .testTag(aiToggleTag)
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (aiSwitchOn) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(
                        0.5.dp,
                        if (aiSwitchOn) MaterialTheme.colorScheme.primary else studioColors.cardBorder
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(
                                    if (aiActive) studioColors.liveEmerald
                                    else if (aiSwitchOn) studioColors.bypassAmber
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                )
                        )
                        Text(
                            text = if (aiSwitchOn) "AI ON" else "OFF",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (aiSwitchOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        val safeSliderVal = if (value.isFinite()) {
            value.coerceIn(valueRange.start, valueRange.endInclusive)
        } else {
            valueRange.start
        }
        Slider(
            value = safeSliderVal,
            onValueChange = onValueChange,
            valueRange = valueRange,
            enabled = sliderEnabled,
            colors = sliderColors,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(sliderTag)
        )
    }
}

@Composable
private fun ChannelMatrixNodeChip(
    node: SpeakerNode,
    selected: Boolean,
    basePct: Int,
    speakerX: Float,
    speakerY: Float,
    fallbackMasterX: Float,
    fallbackMasterY: Float,
    bypass: Boolean,
    isLocked: Boolean,
    primaryColor: Color,
    primaryContainer: Color,
    emeraldColor: Color,
    mutedColor: Color,
    borderColor: Color,
    onToggleRouteNode: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val liveMasterPos by StudioAudioRuntime.liveMasterPosition.collectAsStateWithLifecycle()
    val effectiveMasterX = if (bypass) fallbackMasterX else liveMasterPos.x
    val effectiveMasterY = if (bypass) fallbackMasterY else liveMasterPos.y
    val pct = Master360MotionEngine.computeProximityNodePercentage(
        nodeKey = node.key,
        masterX = effectiveMasterX,
        masterY = effectiveMasterY,
        speakerX = speakerX,
        speakerY = speakerY,
        basePct = basePct,
        isRouted = selected,
        isLocked = isLocked
    )
    val isLiveChannel = selected && pct > 0
    val valueText = if (!selected) "OFF" else "$pct%"

    Surface(
        onClick = { onToggleRouteNode(node.key) },
        shape = RoundedCornerShape(8.dp),
        color = if (isLiveChannel) primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            width = 0.5.dp,
            color = if (isLiveChannel) primaryColor else borderColor
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag("route_node_chip_${node.key}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isLiveChannel -> emeraldColor
                                selected -> mutedColor.copy(alpha = 0.55f)
                                else -> mutedColor.copy(alpha = 0.25f)
                            }
                        )
                )
                Text(
                    text = node.key,
                    style = if (node == SpeakerNode.MASTER) {
                        MaterialTheme.typography.labelSmall
                    } else {
                        MaterialTheme.typography.labelMedium
                    },
                    fontWeight = FontWeight.SemiBold,
                    color = if (isLiveChannel) primaryColor else mutedColor,
                    maxLines = 1,
                    overflow = TextOverflow.Clip
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall,
                color = if (isLiveChannel) MaterialTheme.colorScheme.onSurface else mutedColor,
                maxLines = 1
            )
        }
    }
}

private class SoundObjectStripCache(
    roleCount: Int,
    defaultNodeKeys: Array<String>
) {
    val activeFlags = BooleanArray(roleCount)
    val confidencePcts = IntArray(roleCount)
    val primaryNodeKeys = Array(roleCount) { idx -> defaultNodeKeys[idx] }
    var activeCount: Int = 0
    var isMovie: Boolean = false
    var lastUpdateMs: Long = 0L
}

@Composable
private fun LiveSoundObjectsStrip(
    soundSeparationEnabled: Boolean,
    isAudioActive: Boolean,
    bypass: Boolean,
    primaryColor: Color,
    emeraldColor: Color,
    mutedColor: Color,
    borderColor: Color
) {
    // Leaf observer: throttles 30 FPS telemetry pulses to ~4 Hz / >= 5% confidence delta
    // and reuses pre-allocated arrays (zero List allocation per tick).
    val pulseTick by StudioAudioRuntime.masterPeakDb.collectAsStateWithLifecycle()
    val decoder = StudioAudioRuntime.instrumentDecoder
    val roles = remember { com.example.dsp.InstrumentPositionDecoder.InstrumentRole.entries }
    val cache = remember {
        SoundObjectStripCache(
            roleCount = roles.size,
            defaultNodeKeys = Array(roles.size) { idx -> roles[idx].defaultNode.key }
        )
    }

    val tickAnchor = if (pulseTick.isFinite()) 0L else 0L
    val nowMs = android.os.SystemClock.uptimeMillis() + tickAnchor
    val liveIsMovie = decoder.isMovieContextActive
    var newActiveCount = 0
    var shouldRefresh = cache.lastUpdateMs == 0L ||
        (nowMs - cache.lastUpdateMs) >= 240L ||
        liveIsMovie != cache.isMovie
    for (i in roles.indices) {
        val est = decoder.getEstimate(roles[i])
        val active = soundSeparationEnabled &&
            !bypass &&
            est.isGateActive &&
            est.confidence >= com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE
        if (active) newActiveCount++
        val pct = (est.confidence * 100f).toInt()
        val nodeKey = est.primaryNode.key
        if (active != cache.activeFlags[i] ||
            nodeKey != cache.primaryNodeKeys[i] ||
            abs(pct - cache.confidencePcts[i]) >= 5
        ) {
            shouldRefresh = true
        }
    }
    if (shouldRefresh || newActiveCount != cache.activeCount) {
        for (i in roles.indices) {
            val est = decoder.getEstimate(roles[i])
            val active = soundSeparationEnabled &&
                !bypass &&
                est.isGateActive &&
                est.confidence >= com.example.dsp.InstrumentPositionDecoder.CONFIDENCE_GATE
            cache.activeFlags[i] = active
            cache.confidencePcts[i] = (est.confidence * 100f).toInt()
            cache.primaryNodeKeys[i] = est.primaryNode.key
        }
        cache.activeCount = newActiveCount
        cache.isMovie = liveIsMovie
        cache.lastUpdateMs = nowMs
    }
    val isMovie = cache.isMovie
    val activeCount = cache.activeCount

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("flow_live_sound_objects_strip"),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val headerLabel = when {
            !soundSeparationEnabled || bypass -> "SEPARATION OFF"
            isMovie -> "MOVIE 3D ($activeCount)"
            else -> "STAGE AI ($activeCount)"
        }
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = if (soundSeparationEnabled && !bypass && activeCount > 0) {
                emeraldColor.copy(alpha = 0.14f)
            } else {
                MaterialTheme.colorScheme.surface
            },
            border = BorderStroke(
                0.5.dp,
                if (soundSeparationEnabled && !bypass && activeCount > 0) emeraldColor else borderColor
            )
        ) {
            Text(
                text = headerLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (soundSeparationEnabled && !bypass && activeCount > 0) emeraldColor else mutedColor,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                maxLines = 1
            )
        }

        LazyRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(
                count = roles.size,
                key = { idx -> roles[idx].id }
            ) { idx ->
                val role = roles[idx]
                val isActive = soundSeparationEnabled && !bypass && cache.activeFlags[idx]
                val shortLabel = if (isMovie) {
                    when (role) {
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB -> "LFE"
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.LEAD_VOCALS -> "DIALOGUE"
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY -> "SFX"
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR -> "ATMOS"
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PADS_HARMONIUM_REVERB -> "SCORE"
                    }
                } else {
                    when (role) {
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.KICK_DHOL_SUB -> "BASS"
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.LEAD_VOCALS -> "VOCAL"
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.BANSURI_FLUTE_MELODY -> "INST"
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PERCUSSION_JHANJHAR_AIR -> "AIR"
                        com.example.dsp.InstrumentPositionDecoder.InstrumentRole.PADS_HARMONIUM_REVERB -> "PAD"
                    }
                }
                val nodeKey = cache.primaryNodeKeys[idx]
                val pctText = if (isActive) "${cache.confidencePcts[idx]}% -> $nodeKey" else "-> $nodeKey"
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (isActive) primaryColor.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(0.5.dp, if (isActive) primaryColor.copy(alpha = 0.65f) else borderColor),
                    modifier = Modifier.testTag("flow_sound_obj_${role.id}")
                ) {
                    Text(
                        text = "$shortLabel $pctText",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isActive) primaryColor else mutedColor,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        maxLines = 1
                    )
                }
            }
        }
    }
}
