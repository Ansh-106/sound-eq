package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.BetaDspMode
import com.example.model.DevicePresetMatch100M
import com.example.model.MasterDspMode
import com.example.model.SpatialRenderMode
import com.example.model.StudioEqUiState
import com.example.model.StudioPreset
import com.example.model.WorldGenrePresetLibrary
import com.example.ui.components.DeviceSearch100MSection
import com.example.ui.components.ReorderablePresetsGrid
import com.example.ui.components.SectionAiHeaderControls
import com.example.ui.theme.LocalStudioColors
import java.util.Locale

private enum class DspSubTab(val id: String, val label: String) {
    RACK("rack", "Rack"),
    MODES("modes", "Modes"),
    SPATIAL_3D("3d", "3D"),
    PRESETS("presets", "Presets")
}

private data class QuickControlTile(
    val id: String,
    val badge: String,
    val valueText: String,
    val active: Boolean,
    val contentDesc: String,
    val onClick: () -> Unit
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DspStudioScreen(
    state: StudioEqUiState,
    onToggleAiIndustryRack: (Boolean) -> Unit,
    onUnlockIndustryRack: () -> Unit,
    onSetMsImagerEnabled: (Boolean) -> Unit,
    onSetMsImagerWidth: (Float) -> Unit,
    onToggleAiMsImager: (Boolean) -> Unit,
    onUnlockMsImager: () -> Unit,
    onResetMsImager: () -> Unit,
    onSetSubExciterEnabled: (Boolean) -> Unit,
    onSetSubExciterAmount: (Float) -> Unit,
    onToggleAiSubExciter: (Boolean) -> Unit,
    onUnlockSubExciter: () -> Unit,
    onSetMultibandGlueEnabled: (Boolean) -> Unit,
    onSetMultibandGlueAmount: (Float) -> Unit,
    onSetTransientPunchAmount: (Float) -> Unit,
    onToggleAiMultibandGlue: (Boolean) -> Unit,
    onUnlockMultibandGlue: () -> Unit,
    onSetTruePeakLimiterEnabled: (Boolean) -> Unit,
    onSetLimiterCeilingDb: (Float) -> Unit,
    onToggleAiTruePeakLimiter: (Boolean) -> Unit,
    onUnlockTruePeakLimiter: () -> Unit,
    onToggleAiMasterDsp: (Boolean) -> Unit,
    onUnlockMasterDsp: () -> Unit,
    onSelectMasterDsp: (MasterDspMode) -> Unit,
    onToggleAiBetaDsp: (Boolean) -> Unit,
    onUnlockBetaDsp: () -> Unit,
    onSelectBetaDsp: (BetaDspMode) -> Unit,
    onSetStereoVocalCenterFocus: (Float) -> Unit,
    onSetSpatialDeHarshAmount: (Float) -> Unit,
    onToggleAiSpatial3d: (Boolean) -> Unit,
    onUnlockSpatialOverride: () -> Unit,
    onSetSpatialEnabled: (Boolean) -> Unit,
    onSetSpatialWidth: (Float) -> Unit,
    onSetSpatialDepth: (Float) -> Unit,
    onSetSpatialRoomSize: (Float) -> Unit,
    onSetSpatialMode: (SpatialRenderMode) -> Unit,
    onToggleSpatialHrtfLayer: (Boolean) -> Unit,
    onToggleSpatialXtcLayer: (Boolean) -> Unit,
    onToggleAiPresets: (Boolean) -> Unit,
    onToggleSmartAutoMode: (Boolean) -> Unit,
    onUnlockPresets: () -> Unit,
    onApplyPreset: (StudioPreset) -> Unit,
    onSaveUserPreset: (String) -> Unit,
    onRemovePreset: (String) -> Unit,
    onReorderPreset: (draggedId: String, targetId: String) -> Unit,
    onRestoreHiddenPresets: () -> Unit,
    onOpenBalanceSettings: () -> Unit,
    onCycleMidShiftSensitivity: () -> Unit,
    onResetFlat: () -> Unit,
    onToggleClippingGuard: () -> Unit,
    onToggleDarkTheme: () -> Unit,
    onSearchDevicePresets: (String) -> Unit = {},
    onClearDeviceSearch: () -> Unit = {},
    onApplyDevicePreset100M: (DevicePresetMatch100M) -> Unit = {},
    onRequestImportApoTxt: () -> Unit = {},
    onRequestExportApoTxt: () -> Unit = {},
    onOpenSongMixerBeta: () -> Unit = {},
    isLandscape: Boolean = false,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val profile = state.profile
    var selectedSubTab by rememberSaveable(
        stateSaver = Saver(
            save = { it.id },
            restore = { id -> DspSubTab.entries.firstOrNull { it.id == id } ?: DspSubTab.RACK }
        )
    ) { mutableStateOf(DspSubTab.RACK) }
    var quickControlsExpanded by rememberSaveable { mutableStateOf(true) }
    var showSaveDialog by rememberSaveable { mutableStateOf(false) }
    var presetNameInput by rememberSaveable { mutableStateOf("") }
    var presetPendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var presetCategoryFilter by rememberSaveable { mutableStateOf("All") }
    var presetSearchQuery by rememberSaveable { mutableStateOf("") }
    var allViewLimit by rememberSaveable { mutableIntStateOf(24) }
    var isPresetArrangeMode by rememberSaveable { mutableStateOf(false) }
    var focusedArrangePresetId by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = isPresetArrangeMode) {
        isPresetArrangeMode = false
        focusedArrangePresetId = null
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save Custom Preset") },
            text = {
                OutlinedTextField(
                    value = presetNameInput,
                    onValueChange = { presetNameInput = it },
                    label = { Text("Preset Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_preset_name_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSaveUserPreset(presetNameInput)
                        presetNameInput = ""
                        showSaveDialog = false
                    },
                    modifier = Modifier.testTag("confirm_save_preset_button")
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    val deletingPreset = remember(presetPendingDeleteId, state.userPresets, state.presetOrderIds, state.hiddenBuiltInPresetIds) {
        val targetId = presetPendingDeleteId ?: return@remember null
        state.orderedVisiblePresets().firstOrNull { it.id == targetId }
    }
    if (deletingPreset != null) {
        AlertDialog(
            onDismissRequest = { presetPendingDeleteId = null },
            title = {
                Text(if (deletingPreset.isUserPreset) "Delete User Preset?" else "Remove Preset?")
            },
            text = {
                Text(
                    if (deletingPreset.isUserPreset) {
                        "Permanently delete \"${deletingPreset.title}\" from your saved presets?"
                    } else {
                        "Remove \"${deletingPreset.title}\" from INDUSTRY & USER PRESETS? You can restore built-in presets anytime."
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRemovePreset(deletingPreset.id)
                        presetPendingDeleteId = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("confirm_delete_preset_button")
                ) {
                    Text(if (deletingPreset.isUserPreset) "Delete" else "Remove")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { presetPendingDeleteId = null },
                    modifier = Modifier.testTag("cancel_delete_preset_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    val balPct = (profile.lrBalance * 100f).toInt()
    val balText = when {
        balPct == 0 -> "Center"
        balPct < 0 -> "L ${-balPct}%"
        else -> "R $balPct%"
    }
    val betaShortValue = when (profile.betaDsp) {
        BetaDspMode.BINAURAL_HRTF_3D -> "HRTF 3D"
        BetaDspMode.ANALOG_TUBE_WARMTH -> "Tube Warmth"
        BetaDspMode.VOCAL_AIR_EXCITER -> "Vocal Air"
        BetaDspMode.DYNAMIC_PHASE_BASS -> "Phase Bass"
        BetaDspMode.MICRO_HAAS_360 -> "Micro-Haas"
        BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH -> "Transient"
    }
    val quickTiles = listOf(
        QuickControlTile(
            id = "master",
            badge = "MASTER",
            valueText = profile.masterDsp.label,
            active = true,
            contentDesc = "Jump to 7 Master DSP Modes",
            onClick = { selectedSubTab = DspSubTab.MODES }
        ),
        QuickControlTile(
            id = "beta",
            badge = "BETA",
            valueText = betaShortValue,
            active = true,
            contentDesc = "Jump to 6 Beta DSP Modes",
            onClick = { selectedSubTab = DspSubTab.MODES }
        ),
        QuickControlTile(
            id = "ms_imager",
            badge = "M/S Imager",
            valueText = if (profile.msImagerEnabled) String.format(Locale.US, "%.2fx", profile.msImagerWidth) else "OFF",
            active = profile.msImagerEnabled,
            contentDesc = "Toggle M/S Imager",
            onClick = { onSetMsImagerEnabled(!profile.msImagerEnabled) }
        ),
        QuickControlTile(
            id = "sub_exciter",
            badge = "SUB Exciter",
            valueText = if (profile.subExciterEnabled) "${(profile.subExciterAmount * 100).toInt()}%" else "OFF",
            active = profile.subExciterEnabled,
            contentDesc = "Toggle Sub-Bass Exciter",
            onClick = { onSetSubExciterEnabled(!profile.subExciterEnabled) }
        ),
        QuickControlTile(
            id = "glue_punch",
            badge = "GLUE Punch",
            valueText = if (profile.multibandGlueEnabled) "${(profile.transientPunchAmount * 100).toInt()}%" else "OFF",
            active = profile.multibandGlueEnabled,
            contentDesc = "Toggle Multiband Glue and Transient Punch",
            onClick = { onSetMultibandGlueEnabled(!profile.multibandGlueEnabled) }
        ),
        QuickControlTile(
            id = "limiter",
            badge = "LIMITER",
            valueText = if (profile.truePeakLimiterEnabled) {
                String.format(Locale.US, "%.1f dBTP", profile.limiterCeilingDb)
            } else {
                "OFF"
            },
            active = profile.truePeakLimiterEnabled,
            contentDesc = "Toggle True-Peak Limiter",
            onClick = { onSetTruePeakLimiterEnabled(!profile.truePeakLimiterEnabled) }
        ),
        QuickControlTile(
            id = "balance",
            badge = "BALANCE",
            valueText = balText,
            active = balPct != 0,
            contentDesc = "Open L/R Balance Controls",
            onClick = onOpenBalanceSettings
        ),
        QuickControlTile(
            id = "sens_shift",
            badge = "SHIFT",
            valueText = state.midShiftSensitivity.label,
            active = state.aiAutoEqEnabled,
            contentDesc = "Cycle Mid-Shift Sensitivity",
            onClick = onCycleMidShiftSensitivity
        ),
        QuickControlTile(
            id = "clip_guard",
            badge = "CLIP GUARD",
            valueText = if (state.clippingGuard) "ON" else "OFF",
            active = state.clippingGuard,
            contentDesc = "Toggle Clipping Guard",
            onClick = onToggleClippingGuard
        ),
        QuickControlTile(
            id = "user_save",
            badge = "SAVE",
            valueText = "${state.userPresets.size} saved",
            active = false,
            contentDesc = "Save Current Curve as User Preset",
            onClick = { showSaveDialog = true }
        ),
        QuickControlTile(
            id = "user_load",
            badge = "LOAD",
            valueText = state.activeMatchedPresetTitle ?: "Presets",
            active = state.activeMatchedPresetTitle != null,
            contentDesc = "Jump to Industry and User Presets",
            onClick = { selectedSubTab = DspSubTab.PRESETS }
        ),
        QuickControlTile(
            id = "flat_reset",
            badge = "RESET 0dB",
            valueText = String.format(Locale.US, "%+.1f dB", profile.preampDb),
            active = profile.bands.all { it == 0f } && profile.preampDb == 0f,
            contentDesc = "Reset EQ and Preamp Flat to 0.0 dB",
            onClick = onResetFlat
        ),
        QuickControlTile(
            id = "theme_toggle",
            badge = "THEME",
            valueText = if (state.darkTheme) "Dark" else "Light",
            active = state.darkTheme,
            contentDesc = "Toggle Studio Theme",
            onClick = onToggleDarkTheme
        )
    )

    val primaryColor = MaterialTheme.colorScheme.primary
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedLabelColor = primaryColor
    )
    val chipBorder = { selected: Boolean ->
        BorderStroke(
            width = 0.5.dp,
            color = if (selected) primaryColor else studioColors.cardBorder
        )
    }

    fun androidx.compose.foundation.lazy.LazyListScope.masterQuickControlsItem() {
        item(key = "master_quick_controls") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp)
                    .testTag("master_quick_controls_card")
            ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Header Row with Collapse / Expand Chevron on the Right (Default Expanded)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { quickControlsExpanded = !quickControlsExpanded }
                                .testTag("toggle_quick_controls_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(studioColors.liveEmerald)
                                )
                                Text(
                                    text = "MASTER DSP ENHANCERS & CONTROLS",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = if (quickControlsExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = if (quickControlsExpanded) {
                                    "Collapse Master DSP Enhancers and Controls"
                                } else {
                                    "Expand Master DSP Enhancers and Controls"
                                },
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        // Slim 1-line Matte [AUTO-TUNE] 100% Offline Local DSP Ready Status Pill
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dsp_autotune_status_line")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(studioColors.liveEmerald)
                                    )
                                    Text(
                                        text = "[AUTO-TUNE] 1B/100M Local AI • Offline DSP Ready",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = state.dspSource.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = primaryColor,
                                    maxLines = 1
                                )
                            }
                        }

                        // Collapsible 3-Column Wrapped Grid of All 13 Controls (Zero Horizontal Scroll)
                        AnimatedVisibility(visible = quickControlsExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("master_quick_tiles_row"),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                quickTiles.chunked(3).forEach { rowTiles ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        rowTiles.forEach { tile ->
                                            Surface(
                                                onClick = tile.onClick,
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (tile.active) {
                                                    MaterialTheme.colorScheme.primaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.surfaceVariant
                                                },
                                                border = BorderStroke(
                                                    width = 0.5.dp,
                                                    color = if (tile.active) primaryColor else studioColors.cardBorder
                                                ),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                                    .semantics { contentDescription = tile.contentDesc }
                                                    .testTag("quick_tile_${tile.id}")
                                            ) {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(5.dp)
                                                                .clip(CircleShape)
                                                                .background(
                                                                    if (tile.active) studioColors.liveEmerald
                                                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                                                )
                                                        )
                                                        Text(
                                                            text = tile.badge,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = if (tile.active) primaryColor else MaterialTheme.colorScheme.onSurface,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    Text(
                                                        text = tile.valueText,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                        repeat(3 - rowTiles.size) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
            }
        }
    }

    fun androidx.compose.foundation.lazy.LazyListScope.subTabBarItem() {
        item(key = "dsp_song_mixer_beta_launch") {
            Surface(
                onClick = onOpenSongMixerBeta,
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(0.5.dp, studioColors.betaViolet.copy(alpha = 0.65f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp)
                    .heightIn(min = 48.dp)
                    .testTag("open_song_mixer_beta_button")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SurroundSound,
                                contentDescription = "Open Song Mixer Beta",
                                tint = studioColors.betaViolet,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "Song Mixer (Beta)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Surface(
                                        color = studioColors.betaVioletContainer,
                                        shape = RoundedCornerShape(5.dp),
                                        border = BorderStroke(0.5.dp, studioColors.betaViolet)
                                    ) {
                                        Text(
                                            text = "BETA",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = studioColors.betaViolet,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "Dual Decks • 3-Stem Neural EQ • Automix AI",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(0.5.dp, primaryColor)
                        ) {
                            Text(
                                text = "Open",
                                style = MaterialTheme.typography.labelMedium,
                                color = primaryColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }

                    Surface(
                        color = studioColors.bypassAmberContainer,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(0.5.dp, studioColors.bypassAmber.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mixer_high_ram_warning_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = "High RAM mode warning",
                                tint = studioColors.bypassAmber,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "High RAM Mode (up to 1 GB): Neural AI stem separation uses extra RAM while Mixer is open and wipes all mixer memory automatically on exit.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
        item(key = "dsp_subtab_bar_item") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp)
                    .testTag("dsp_subtab_bar")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DspSubTab.entries.forEach { tab ->
                        val isSelected = selectedSubTab == tab
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Tab) { selectedSubTab = tab }
                                .testTag("dsp_subtab_${tab.id}")
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                border = if (isSelected) {
                                    BorderStroke(0.5.dp, primaryColor)
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (isSelected) primaryColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun androidx.compose.foundation.lazy.LazyListScope.industryRackItems() {
        item(key = "industry_dsp_panel") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 680.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                SectionAiHeaderControls(
                                    sectionKey = "industry_rack",
                                    title = "INDUSTRY DSP RACK",
                                    subtitle = "DynamicsProcessing Hardware Stage",
                                    masterAiEnabled = state.aiAccessEnabled,
                                    sectionAiEnabled = state.aiIndustryRackEnabled,
                                    manualLocked = state.userOverrodeIndustryRack,
                                    onToggleSectionAi = onToggleAiIndustryRack,
                                    onUnlockForAi = onUnlockIndustryRack
                                )

                                // Module A: M/S Imager
                                DspModuleRow(
                                    title = "M/S Imager",
                                    subtitle = "${profile.stereoLayoutName} • Mono <${profile.subMonoCutoffHz} Hz",
                                    checked = profile.msImagerEnabled,
                                    onCheckedChange = onSetMsImagerEnabled,
                                    switchTag = "dsp_ms_imager_switch",
                                    aiKey = "ms_imager",
                                    aiMasterEnabled = state.aiAccessEnabled && state.aiIndustryRackEnabled,
                                    aiEnabled = state.aiMsImagerEnabled,
                                    manualLocked = state.userOverrodeMsImager,
                                    onToggleAi = onToggleAiMsImager,
                                    onUnlockAi = onUnlockMsImager
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Stereo Width",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    text = String.format(Locale.US, "%.2fx", profile.msImagerWidth),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                TextButton(
                                                    onClick = onResetMsImager,
                                                    modifier = Modifier
                                                        .height(48.dp)
                                                        .testTag("reset_ms_imager_button"),
                                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                                ) {
                                                    Text("1.0x", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                        }
                                        MatteSlider(
                                            value = profile.msImagerWidth.coerceIn(0.6f, 1.5f),
                                            onValueChange = onSetMsImagerWidth,
                                            enabled = profile.msImagerEnabled,
                                            valueRange = 0.6f..1.5f,
                                            modifier = Modifier.testTag("dsp_ms_imager_slider")
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Vocal Center Focus",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = "${(profile.stereoVocalCenterFocus * 100).toInt()}%",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        MatteSlider(
                                            value = profile.stereoVocalCenterFocus.coerceIn(0.40f, 0.95f),
                                            onValueChange = onSetStereoVocalCenterFocus,
                                            enabled = profile.msImagerEnabled,
                                            valueRange = 0.40f..0.95f,
                                            modifier = Modifier.testTag("dsp_vocal_focus_slider")
                                        )
                                    }
                                }

                                // Module B: Sub-Bass Exciter
                                DspModuleRow(
                                    title = "Sub-Bass Exciter",
                                    subtitle = "2nd/3rd Harmonic Punch",
                                    checked = profile.subExciterEnabled,
                                    onCheckedChange = onSetSubExciterEnabled,
                                    switchTag = "dsp_sub_exciter_switch",
                                    aiKey = "sub_exciter",
                                    aiMasterEnabled = state.aiAccessEnabled && state.aiIndustryRackEnabled,
                                    aiEnabled = state.aiSubExciterEnabled,
                                    manualLocked = state.userOverrodeSubExciter,
                                    onToggleAi = onToggleAiSubExciter,
                                    onUnlockAi = onUnlockSubExciter
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "Drive Amount",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = "${(profile.subExciterAmount * 100).toInt()}%",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        MatteSlider(
                                            value = profile.subExciterAmount.coerceIn(0f, 1f),
                                            onValueChange = onSetSubExciterAmount,
                                            enabled = profile.subExciterEnabled,
                                            valueRange = 0f..1f,
                                            modifier = Modifier.testTag("dsp_sub_exciter_slider")
                                        )
                                    }
                                }

                                // Module C: Multiband Glue & Transient Punch
                                DspModuleRow(
                                    title = "Multiband Glue & Transient Punch",
                                    subtitle = "4-Band Compression & Attack Shaping",
                                    checked = profile.multibandGlueEnabled,
                                    onCheckedChange = onSetMultibandGlueEnabled,
                                    switchTag = "dsp_multiband_glue_switch",
                                    aiKey = "multiband_glue",
                                    aiMasterEnabled = state.aiAccessEnabled && state.aiIndustryRackEnabled,
                                    aiEnabled = state.aiMultibandGlueEnabled,
                                    manualLocked = state.userOverrodeMultibandGlue,
                                    onToggleAi = onToggleAiMultibandGlue,
                                    onUnlockAi = onUnlockMultibandGlue
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "Bus Glue",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = "${(profile.multibandGlueAmount * 100).toInt()}%",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        MatteSlider(
                                            value = profile.multibandGlueAmount.coerceIn(0f, 1f),
                                            onValueChange = onSetMultibandGlueAmount,
                                            enabled = profile.multibandGlueEnabled,
                                            valueRange = 0f..1f,
                                            modifier = Modifier.testTag("dsp_multiband_glue_slider")
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "Transient Punch",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = "${(profile.transientPunchAmount * 100).toInt()}%",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        MatteSlider(
                                            value = profile.transientPunchAmount.coerceIn(0f, 1f),
                                            onValueChange = onSetTransientPunchAmount,
                                            enabled = profile.multibandGlueEnabled,
                                            valueRange = 0f..1f,
                                            modifier = Modifier.testTag("dsp_transient_punch_slider")
                                        )
                                    }
                                }

                                // Module D: True-Peak Limiter
                                DspModuleRow(
                                    title = "True-Peak Limiter",
                                    subtitle = "Zero Inter-Sample Clipping Protection",
                                    checked = profile.truePeakLimiterEnabled,
                                    onCheckedChange = onSetTruePeakLimiterEnabled,
                                    switchTag = "dsp_limiter_switch",
                                    aiKey = "true_peak_limiter",
                                    aiMasterEnabled = state.aiAccessEnabled && state.aiIndustryRackEnabled,
                                    aiEnabled = state.aiTruePeakLimiterEnabled,
                                    manualLocked = state.userOverrodeTruePeakLimiter,
                                    onToggleAi = onToggleAiTruePeakLimiter,
                                    onUnlockAi = onUnlockTruePeakLimiter
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "Output Ceiling",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = "${String.format(Locale.US, "%.1f", profile.limiterCeilingDb)} dBTP",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        MatteSlider(
                                            value = profile.limiterCeilingDb.coerceIn(-2.0f, -0.1f),
                                            onValueChange = onSetLimiterCeilingDb,
                                            enabled = profile.truePeakLimiterEnabled,
                                            valueRange = -2.0f..-0.1f,
                                            modifier = Modifier.testTag("dsp_limiter_slider")
                                        )
                                    }
                                }
                            }
            }
        }
    }

    fun androidx.compose.foundation.lazy.LazyListScope.modesItems() {
        item(key = "master_dsp_modes") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 680.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                SectionAiHeaderControls(
                                    sectionKey = "master_dsp",
                                    title = "7 MASTER DSP MODES",
                                    subtitle = "Tap any mode to lock manually",
                                    masterAiEnabled = state.aiAccessEnabled,
                                    sectionAiEnabled = state.aiMasterDspEnabled,
                                    manualLocked = state.userOverrodeMasterDsp,
                                    onToggleSectionAi = onToggleAiMasterDsp,
                                    onUnlockForAi = onUnlockMasterDsp
                                )

                                MasterDspMode.entries.chunked(2).forEach { pair ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        pair.forEach { mode ->
                                            val selected = profile.masterDsp == mode
                                            ModeSelectCard(
                                                title = mode.label,
                                                subtitle = mode.subtitle,
                                                selected = selected,
                                                locked = selected && state.userOverrodeMasterDsp,
                                                onClick = { onSelectMasterDsp(mode) },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("master_dsp_${mode.id}")
                                            )
                                        }
                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    item(key = "beta_dsp_modes") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 680.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                SectionAiHeaderControls(
                                    sectionKey = "beta_dsp",
                                    title = "6 BETA DSP MODES",
                                    subtitle = "Experimental spatial & harmonic processors",
                                    masterAiEnabled = state.aiAccessEnabled,
                                    sectionAiEnabled = state.aiBetaDspEnabled,
                                    manualLocked = state.userOverrodeBetaDsp,
                                    onToggleSectionAi = onToggleAiBetaDsp,
                                    onUnlockForAi = onUnlockBetaDsp
                                )
                                BetaDspMode.entries.chunked(2).forEach { pair ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        pair.forEach { mode ->
                                            val selected = profile.betaDsp == mode
                                            ModeSelectCard(
                                                title = mode.label,
                                                subtitle = mode.subtitle,
                                                selected = selected,
                                                locked = selected && state.userOverrodeBetaDsp,
                                                onClick = { onSelectBetaDsp(mode) },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("beta_dsp_${mode.id}")
                                            )
                                        }
                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
            }
        }
    }

    fun androidx.compose.foundation.lazy.LazyListScope.spatial3dItems() {
        item(key = "spatial_3d_card") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 680.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                SectionAiHeaderControls(
                                    sectionKey = "spatial_3d",
                                    title = "3D SPATIAL SOUNDSTAGE & 1M STEREO",
                                    subtitle = state.spatialJudgeSummary,
                                    masterAiEnabled = state.aiAccessEnabled,
                                    sectionAiEnabled = state.aiSpatial3dEnabled,
                                    manualLocked = state.userOverrodeSpatial || state.userOverrodeStereoLayout,
                                    onToggleSectionAi = onToggleAiSpatial3d,
                                    onUnlockForAi = onUnlockSpatialOverride
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.SurroundSound,
                                            contentDescription = "3D Soundstage",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Column {
                                            Text(
                                                text = "Enable 3D Spatial Engine",
                                                style = MaterialTheme.typography.titleSmall
                                            )
                                            Text(
                                                text = profile.stereoLayoutName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Switch(
                                        checked = profile.spatializerEnabled,
                                        onCheckedChange = onSetSpatialEnabled,
                                        modifier = Modifier.testTag("dsp_spatial_switch")
                                    )
                                }

                                if (state.phoneManifold5MActive && state.phoneManifold5MSummary.isNotBlank()) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("phone_manifold_5m_badge")
                                    ) {
                                        Text(
                                            text = state.phoneManifold5MSummary,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        )
                                    }
                                }

                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    SpatialRenderMode.entries.forEach { renderMode ->
                                        val isSelected = profile.spatialMode == renderMode
                                        FilterChip(
                                            selected = isSelected,
                                            onClick = { onSetSpatialMode(renderMode) },
                                            enabled = profile.spatializerEnabled,
                                            label = { Text(renderMode.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            colors = chipColors,
                                            border = chipBorder(isSelected),
                                            modifier = Modifier
                                                .height(48.dp)
                                                .testTag("spatial_mode_${renderMode.id}")
                                        )
                                    }
                                }

                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    FilterChip(
                                        selected = profile.spatialMode.usesBinauralHrtf,
                                        onClick = { onToggleSpatialHrtfLayer(!profile.spatialMode.usesBinauralHrtf) },
                                        enabled = profile.spatializerEnabled,
                                        label = {
                                            Text(
                                                if (profile.spatialMode.usesBinauralHrtf) "HRTF Layer: ON" else "HRTF Layer: OFF",
                                                maxLines = 1
                                            )
                                        },
                                        colors = chipColors,
                                        border = chipBorder(profile.spatialMode.usesBinauralHrtf),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("spatial_layer_hrtf")
                                    )
                                    FilterChip(
                                        selected = profile.spatialMode.usesSpeakerXtc,
                                        onClick = { onToggleSpatialXtcLayer(!profile.spatialMode.usesSpeakerXtc) },
                                        enabled = profile.spatializerEnabled,
                                        label = {
                                            Text(
                                                if (profile.spatialMode.usesSpeakerXtc) "XTC Layer: ON" else "XTC Layer: OFF",
                                                maxLines = 1
                                            )
                                        },
                                        colors = chipColors,
                                        border = chipBorder(profile.spatialMode.usesSpeakerXtc),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("spatial_layer_xtc")
                                    )
                                }

                                SpatialSliderRow(
                                    label = "Soundstage Width (Mono <${profile.subMonoCutoffHz} Hz)",
                                    valueText = String.format(Locale.US, "%.2fx", profile.spatialWidth),
                                    value = profile.spatialWidth.coerceIn(0.5f, 2.0f),
                                    valueRange = 0.5f..2.0f,
                                    enabled = profile.spatializerEnabled,
                                    onValueChange = onSetSpatialWidth,
                                    sliderTag = "dsp_spatial_width_slider"
                                )
                                SpatialSliderRow(
                                    label = "Front-Back Depth",
                                    valueText = "${(profile.spatialDepth * 100).toInt()}%",
                                    value = profile.spatialDepth.coerceIn(0f, 1f),
                                    valueRange = 0f..1f,
                                    enabled = profile.spatializerEnabled,
                                    onValueChange = onSetSpatialDepth,
                                    sliderTag = "dsp_spatial_depth_slider"
                                )
                                SpatialSliderRow(
                                    label = "Hall / Room Reflections",
                                    valueText = "${(profile.spatialRoomSize * 100).toInt()}%",
                                    value = profile.spatialRoomSize.coerceIn(0f, 1f),
                                    valueRange = 0f..1f,
                                    enabled = profile.spatializerEnabled,
                                    onValueChange = onSetSpatialRoomSize,
                                    sliderTag = "dsp_spatial_room_slider"
                                )
                                SpatialSliderRow(
                                    label = "Upper-Mid De-Harshing (2.5–6.5 kHz)",
                                    valueText = "${(profile.spatialDeHarshAmount * 100).toInt()}%",
                                    value = profile.spatialDeHarshAmount.coerceIn(0f, 1f),
                                    valueRange = 0f..1f,
                                    enabled = profile.spatializerEnabled,
                                    onValueChange = onSetSpatialDeHarshAmount,
                                    sliderTag = "dsp_spatial_deharsh_slider"
                                )
                            }
            }
        }
    }

    fun androidx.compose.foundation.lazy.LazyListScope.presetsItems() {
        item(key = "presets_library") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 680.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                SectionAiHeaderControls(
                                    sectionKey = "presets",
                                    title = "INDUSTRY & USER PRESETS",
                                    subtitle = if (state.smartAutoActive) {
                                        "Smart Auto Active (${state.activeMatchedPresetTitle ?: "Matching"})"
                                    } else {
                                        "AI selects Industry & User presets or tap any to lock"
                                    },
                                    masterAiEnabled = state.aiAccessEnabled,
                                    sectionAiEnabled = state.aiPresetsEnabled,
                                    manualLocked = state.userOverrodePresets,
                                    onToggleSectionAi = onToggleAiPresets,
                                    onUnlockForAi = onUnlockPresets,
                                    aiSelectedPresetName = if (state.smartAutoActive) state.activeMatchedPresetTitle else null,
                                    aiMatchReason = state.aiMatchReason.ifBlank { null },
                                    aiMatchConfidence = state.aiMatchConfidence.takeIf { it > 0f },
                                    evaluatedPresetCount = state.aiEvaluatedPresetCount
                                )

                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(
                                        0.5.dp,
                                        if (state.smartAutoActive) MaterialTheme.colorScheme.primary else studioColors.cardBorder
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.AutoAwesome,
                                                contentDescription = "Smart Auto-Matching",
                                                tint = if (state.smartAutoActive) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Column {
                                                Text(
                                                    text = if (state.smartAutoActive) {
                                                        "Smart Auto: ${state.activeMatchedPresetTitle ?: "Matching"}"
                                                    } else {
                                                        "Smart Auto: OFF"
                                                    },
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "Scores all 236 World, Industry, Master, 1M Stereo & User presets",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Switch(
                                            checked = state.smartAutoActive,
                                            enabled = state.aiAccessEnabled && state.aiPresetsEnabled,
                                            onCheckedChange = onToggleSmartAutoMode,
                                            modifier = Modifier.testTag("presets_smart_auto_switch")
                                        )
                                    }
                                }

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
                                        if (state.activeMatchedPresetTitle != null) {
                                            Box(
                                                modifier = Modifier
                                                    .size(6.dp)
                                                    .clip(CircleShape)
                                                    .background(studioColors.liveEmerald)
                                            )
                                        }
                                        Text(
                                            text = if (state.activeMatchedPresetTitle != null) {
                                                "Active: ${state.activeMatchedPresetTitle}"
                                            } else {
                                                "Save current curve as User Preset"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    OutlinedButton(
                                        onClick = { showSaveDialog = true },
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("open_save_preset_button"),
                                        contentPadding = PaddingValues(horizontal = 12.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Add,
                                            contentDescription = "Save current preset",
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("Save")
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = onRequestImportApoTxt,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(0.5.dp, studioColors.cardBorder),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("import_apo_txt_button"),
                                        contentPadding = PaddingValues(horizontal = 10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Upload,
                                            contentDescription = "Import Equalizer APO or AutoEQ .txt preset",
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = "Import .txt",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = onRequestExportApoTxt,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(0.5.dp, studioColors.cardBorder),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("export_apo_txt_button"),
                                        contentPadding = PaddingValues(horizontal = 10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Download,
                                            contentDescription = "Export current preset as Equalizer APO .txt",
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = "Export .txt",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                AnimatedVisibility(visible = isPresetArrangeMode) {
                                    Surface(
                                        color = studioColors.bypassAmberContainer,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(0.5.dp, studioColors.bypassAmber),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("preset_arrange_mode_banner")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                modifier = Modifier.weight(1f),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.DragIndicator,
                                                    contentDescription = "Arrange presets mode",
                                                    tint = studioColors.bypassAmber,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Column {
                                                    Text(
                                                        text = "Arrange & Delete Mode",
                                                        style = MaterialTheme.typography.labelLarge,
                                                        fontWeight = FontWeight.Bold,
                                                        color = studioColors.bypassAmber
                                                    )
                                                    Text(
                                                        text = "Drag any preset or tap trash to remove",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Button(
                                                onClick = {
                                                    isPresetArrangeMode = false
                                                    focusedArrangePresetId = null
                                                },
                                                modifier = Modifier
                                                    .height(48.dp)
                                                    .testTag("preset_arrange_done_button"),
                                                contentPadding = PaddingValues(horizontal = 12.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Check,
                                                    contentDescription = "Finish arranging presets",
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text("Done")
                                            }
                                        }
                                    }
                                }

                                if (!isPresetArrangeMode) {
                                    Text(
                                        text = "Long-press any preset to reorder or remove",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                DeviceSearch100MSection(
                                    query = state.deviceSearchQuery,
                                    results = state.deviceSearchResults,
                                    searchDurationMs = state.deviceSearchDurationMs,
                                    matchedBadge = state.matched100MBadge,
                                    matchedPresetId = state.matched100MPresetId,
                                    onSearchQueryChange = onSearchDevicePresets,
                                    onClearSearch = onClearDeviceSearch,
                                    onApplyMatch = onApplyDevicePreset100M
                                )

                                val unifiedOrdered = remember(state.userPresets, state.presetOrderIds, state.hiddenBuiltInPresetIds) {
                                    state.orderedVisiblePresets()
                                }
                                val categoryCounts = remember(unifiedOrdered) {
                                    val map = HashMap<String, Int>(24)
                                    map["All"] = unifiedOrdered.size
                                    var userCount = 0
                                    for (p in unifiedOrdered) {
                                        if (p.isUserPreset) userCount++
                                        map[p.category] = (map[p.category] ?: 0) + 1
                                    }
                                    map["User"] = userCount
                                    map
                                }

                                // World Genre & Sound Preset Instant Search
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "WORLD GENRE & SOUND LIBRARY",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "${unifiedOrdered.size} Presets",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.testTag("preset_library_total_count")
                                        )
                                    }
                                    OutlinedTextField(
                                        value = presetSearchQuery,
                                        onValueChange = { presetSearchQuery = it },
                                        singleLine = true,
                                        placeholder = {
                                            Text(
                                                text = "Search any genre (Pahari, K-Pop, Phonk, Jazz, IMAX...)",
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Filled.Search,
                                                contentDescription = "Search sound and genre presets",
                                                modifier = Modifier.size(18.dp)
                                            )
                                        },
                                        trailingIcon = if (presetSearchQuery.isNotEmpty()) {
                                            {
                                                IconButton(
                                                    onClick = { presetSearchQuery = "" },
                                                    modifier = Modifier
                                                        .size(48.dp)
                                                        .testTag("preset_library_search_clear")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.Close,
                                                        contentDescription = "Clear preset search",
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        } else null,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("preset_library_search_input")
                                    )
                                }

                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("preset_category_filter_row")
                                ) {
                                    items(WorldGenrePresetLibrary.allCategories, key = { it }) { cat ->
                                        val selected = presetCategoryFilter == cat
                                        val count = categoryCounts[cat] ?: 0
                                        val chipTag = "preset_filter_${cat.lowercase(Locale.US).replace(" & ", "_").replace(" ", "_")}"
                                        FilterChip(
                                            selected = selected,
                                            onClick = {
                                                presetCategoryFilter = cat
                                                if (cat == "All") allViewLimit = 24
                                            },
                                            label = {
                                                Text(
                                                    text = if (cat == "All" || count > 0) "$cat ($count)" else cat,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            },
                                            colors = chipColors,
                                            border = chipBorder(selected),
                                            modifier = Modifier
                                                .height(48.dp)
                                                .testTag(chipTag)
                                        )
                                    }
                                    if (state.hiddenBuiltInPresetIds.isNotEmpty()) {
                                        item(key = "restore_hidden_presets") {
                                            OutlinedButton(
                                                onClick = onRestoreHiddenPresets,
                                                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                                                modifier = Modifier
                                                    .height(48.dp)
                                                    .testTag("restore_hidden_presets_button"),
                                                contentPadding = PaddingValues(horizontal = 10.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Restore,
                                                    contentDescription = "Restore removed presets",
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text("Restore (${state.hiddenBuiltInPresetIds.size})")
                                            }
                                        }
                                    }
                                }

                                val normalizedQuery = remember(presetSearchQuery) {
                                    presetSearchQuery.trim().lowercase(Locale.US)
                                }
                                val filtered = remember(unifiedOrdered, presetCategoryFilter, normalizedQuery) {
                                    unifiedOrdered.filter { preset ->
                                        val matchesCat = when (presetCategoryFilter) {
                                            "All" -> true
                                            "User" -> preset.isUserPreset
                                            else -> preset.category == presetCategoryFilter
                                        }
                                        matchesCat && WorldGenrePresetLibrary.matchesQuery(preset, normalizedQuery)
                                    }
                                }
                                val shouldPaginate = presetCategoryFilter == "All" && normalizedQuery.isEmpty() && filtered.size > allViewLimit
                                val displayedPresets = remember(filtered, shouldPaginate, allViewLimit) {
                                    if (shouldPaginate) filtered.take(allViewLimit) else filtered
                                }

                                if (filtered.isEmpty()) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(0.5.dp, studioColors.cardBorder),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = when {
                                                normalizedQuery.isNotEmpty() ->
                                                    "No presets match \"$presetSearchQuery\". Try another genre, instrument, or region."
                                                presetCategoryFilter == "User" ->
                                                    "No saved User Presets yet — tap Save to create one."
                                                else ->
                                                    "No presets in this category. Tap Restore to bring back removed presets."
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(14.dp)
                                        )
                                    }
                                } else {
                                    ReorderablePresetsGrid(
                                        presets = displayedPresets,
                                        activeMatchedPresetTitle = state.activeMatchedPresetTitle,
                                        smartAutoActive = state.smartAutoActive,
                                        currentProfileName = profile.profileName,
                                        userOverrodePresets = state.userOverrodePresets,
                                        isArrangeMode = isPresetArrangeMode,
                                        focusedPresetId = focusedArrangePresetId,
                                        onEnterArrangeMode = { presetId ->
                                            isPresetArrangeMode = true
                                            focusedArrangePresetId = presetId
                                        },
                                        onApplyPreset = onApplyPreset,
                                        onRequestDeletePreset = { preset -> presetPendingDeleteId = preset.id },
                                        onReorderPreset = onReorderPreset
                                    )

                                    if (shouldPaginate) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            OutlinedButton(
                                                onClick = { allViewLimit = (allViewLimit + 36).coerceAtMost(filtered.size) },
                                                shape = RoundedCornerShape(10.dp),
                                                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(48.dp)
                                                    .testTag("preset_show_more_button")
                                            ) {
                                                Text(
                                                    text = "Load More (${displayedPresets.size}/${filtered.size})",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            OutlinedButton(
                                                onClick = { allViewLimit = filtered.size },
                                                shape = RoundedCornerShape(10.dp),
                                                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                                                modifier = Modifier
                                                    .height(48.dp)
                                                    .testTag("preset_show_all_button")
                                            ) {
                                                Text(
                                                    text = "All (${filtered.size})",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    maxLines = 1
                                                )
                                            }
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
                .testTag("dsp_studio_screen"),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Left Pane (42%): Master 13-control 3-col Grid + 7 Master Modes + 6 Beta Modes
            LazyColumn(
                modifier = Modifier
                    .weight(0.42f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                masterQuickControlsItem()
                modesItems()
            }

            // Right Pane (58%): Sub-tab switcher + Rack / 3D / Presets (+ 100M Device Auto-Search)
            LazyColumn(
                modifier = Modifier
                    .weight(0.58f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                subTabBarItem()
                when (selectedSubTab) {
                    DspSubTab.RACK -> industryRackItems()
                    DspSubTab.MODES -> {
                        item(key = "landscape_modes_hint") {
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "7 Master DSP & 6 Beta DSP Modes are pinned open in the left console. Showing Industry DSP Rack below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                        industryRackItems()
                    }
                    DspSubTab.SPATIAL_3D -> spatial3dItems()
                    DspSubTab.PRESETS -> presetsItems()
                }
            }
        }
    } else {
        Column(
            modifier = modifier
                .fillMaxSize()
                .testTag("dsp_studio_screen"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                masterQuickControlsItem()
                subTabBarItem()
                when (selectedSubTab) {
                    DspSubTab.RACK -> industryRackItems()
                    DspSubTab.MODES -> modesItems()
                    DspSubTab.SPATIAL_3D -> spatial3dItems()
                    DspSubTab.PRESETS -> presetsItems()
                }
            }
        }
    }
}

@Composable
private fun DspModuleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTag: String,
    aiKey: String? = null,
    aiMasterEnabled: Boolean = true,
    aiEnabled: Boolean = true,
    manualLocked: Boolean = false,
    onToggleAi: ((Boolean) -> Unit)? = null,
    onUnlockAi: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val studioColors = LocalStudioColors.current
    val aiChipActive = aiMasterEnabled && aiEnabled
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, studioColors.cardBorder)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Single compact header row: Title + AI pill chip + Power Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (aiKey != null && onToggleAi != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(
                                enabled = aiMasterEnabled,
                                role = Role.Switch
                            ) { onToggleAi(!aiEnabled) }
                            .semantics { contentDescription = "Toggle AI Access for $title" }
                            .testTag("ai_toggle_$aiKey")
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (aiChipActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            border = BorderStroke(
                                0.5.dp,
                                if (aiChipActive) MaterialTheme.colorScheme.primary else studioColors.cardBorder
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
                                            if (aiChipActive) studioColors.liveEmerald
                                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                        )
                                )
                                Text(
                                    text = if (aiChipActive) "AI ON" else "OFF",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (aiChipActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                }

                Switch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    modifier = Modifier.testTag(switchTag)
                )
            }

            // Concise subtitle + optional manual lock / unlock inline row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (aiKey != null && manualLocked && onUnlockAi != null) {
                    Spacer(Modifier.width(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Surface(
                            color = studioColors.bypassAmberContainer,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(0.5.dp, studioColors.bypassAmber.copy(alpha = 0.7f)),
                            modifier = Modifier.testTag("manual_lock_pill_$aiKey")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = "Manual override locked",
                                    tint = studioColors.bypassAmber,
                                    modifier = Modifier.size(10.dp)
                                )
                                Text(
                                    text = "Locked",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = studioColors.bypassAmber
                                )
                            }
                        }
                        TextButton(
                            onClick = onUnlockAi,
                            contentPadding = PaddingValues(horizontal = 6.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("unlock_ai_button_$aiKey")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.LockOpen,
                                contentDescription = "Unlock $title for AI",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = "Unlock",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            content()
        }
    }
}

@Composable
private fun SpatialSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    sliderTag: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        MatteSlider(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            valueRange = valueRange,
            modifier = Modifier.testTag(sliderTag)
        )
    }
}

@Composable
private fun MatteSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    enabled: Boolean,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val safeValue = if (value.isFinite()) {
        value.coerceIn(valueRange.start, valueRange.endInclusive)
    } else {
        valueRange.start
    }
    Slider(
        value = safeValue,
        onValueChange = onValueChange,
        enabled = enabled,
        valueRange = valueRange,
        colors = SliderDefaults.colors(
            thumbColor = MaterialTheme.colorScheme.primary,
            activeTrackColor = MaterialTheme.colorScheme.primary,
            inactiveTrackColor = studioColors.meterTrack,
            disabledThumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            disabledActiveTrackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f),
            disabledInactiveTrackColor = studioColors.meterTrack.copy(alpha = 0.5f)
        ),
        modifier = modifier
    )
}

@Composable
private fun ModeSelectCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    locked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            width = if (selected) 0.75.dp else 0.5.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else studioColors.cardBorder
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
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
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(studioColors.liveEmerald)
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (locked) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = "Manual override locked",
                        tint = studioColors.bypassAmber,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
