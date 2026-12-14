package com.example.ui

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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.KnownMediaAppCatalog
import com.example.model.MidShiftSensitivity
import com.example.model.StudioEqUiState
import com.example.ui.theme.LocalStudioColors
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    state: StudioEqUiState,
    onToggleAiAccess: () -> Unit,
    onSetLrBalance: (Float) -> Unit,
    onToggleAiLrBalance: (Boolean) -> Unit,
    onUnlockLrBalance: () -> Unit,
    onSetMidShiftSensitivity: (MidShiftSensitivity) -> Unit,
    onToggleClippingGuard: () -> Unit,
    onToggleDarkTheme: () -> Unit,
    onRequestRecordAudioPermission: () -> Unit,
    onRequestPostNotificationsPermission: () -> Unit,
    onRequestBluetoothConnectPermission: () -> Unit = {},
    onOpenBatteryUnrestrictedSettings: () -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onToggleDolbySynergy: () -> Unit = {},
    onTogglePerAppAutoProfiles: () -> Unit = {},
    onUpsertPerAppRule: (packageName: String, appLabel: String, presetIdOrMode: String, displayLabel: String) -> Unit = { _, _, _, _ -> },
    onRemovePerAppRule: (packageName: String) -> Unit = {},
    onResetLearnedTaste: () -> Unit = {},
    onToggleAiTenBand: (Boolean) -> Unit = {},
    onToggleAiFifteenBand: (Boolean) -> Unit = {},
    onToggleAiPeq: (Boolean) -> Unit = {},
    onToggleAiEnhancers: (Boolean) -> Unit = {},
    onToggleAiSoundSeparation: (Boolean) -> Unit = {},
    onToggleAiSoundSeparationStrength: (Boolean) -> Unit = {},
    onToggleAiPresets: (Boolean) -> Unit = {},
    onUnlockAllAiOverrides: () -> Unit = {},
    onSaveByokConfig: (providerId: String, apiKey: String, modelName: String, endpointUrl: String) -> Unit = { _, _, _, _ -> },
    onClearByokConfig: () -> Unit = {},
    isLandscape: Boolean = false,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val profile = state.profile
    var showBindAppDialog by rememberSaveable { mutableStateOf(false) }
    var bindPkgInput by rememberSaveable { mutableStateOf("") }
    var bindLabelInput by rememberSaveable { mutableStateOf("") }
    var bindTargetKey by rememberSaveable { mutableStateOf("ai_auto_eq") }
    var bindTargetLabel by rememberSaveable { mutableStateOf("AI Auto-EQ") }

    if (showBindAppDialog) {
        val visiblePresets = remember(state.userPresets, state.presetOrderIds, state.hiddenBuiltInPresetIds) {
            state.orderedVisiblePresets()
        }
        val modeOptions = remember(visiblePresets) {
            buildList {
                add("ai_auto_eq" to "AI Auto-EQ")
                add("master:3" to "Vocal Clarity")
                add("master:5" to "Cinema Surround")
                add("master:1" to "Club Punch")
                visiblePresets.take(8).forEach { preset ->
                    add(preset.id to preset.title)
                }
            }.distinctBy { it.first }
        }
        val suggestedApps = remember(state.observedMediaPackages) {
            val catalogByPkg = KnownMediaAppCatalog.popularApps.associateBy { it.packageName }
            val extraObserved = state.observedMediaPackages
                .filter { !catalogByPkg.containsKey(it) }
                .map { pkg ->
                    val short = pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
                    KnownMediaAppCatalog.KnownApp(pkg, short, "Recent")
                }
            extraObserved + KnownMediaAppCatalog.popularApps
        }

        AlertDialog(
            onDismissRequest = { showBindAppDialog = false },
            title = { Text("Bind App Audio Profile") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Pick a recent or popular media/game app, or enter its package name:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(suggestedApps, key = { it.packageName }) { app ->
                            val selected = bindPkgInput == app.packageName
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    bindPkgInput = app.packageName
                                    bindLabelInput = app.appLabel
                                },
                                label = {
                                    Text(
                                        text = "${app.appLabel} (${app.categoryHint})",
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1
                                    )
                                },
                                modifier = Modifier.height(48.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = bindPkgInput,
                        onValueChange = { bindPkgInput = it },
                        label = { Text("App Package (e.g. com.spotify.music)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("per_app_package_input")
                    )
                    OutlinedTextField(
                        value = bindLabelInput,
                        onValueChange = { bindLabelInput = it },
                        label = { Text("Display Name (optional)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("per_app_label_input")
                    )
                    Text(
                        text = "Preset / Mode to auto-apply:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(modeOptions, key = { it.first }) { (key, label) ->
                            val selected = bindTargetKey == key
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    bindTargetKey = key
                                    bindTargetLabel = label
                                },
                                label = {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1
                                    )
                                },
                                modifier = Modifier.height(48.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pkg = bindPkgInput.trim()
                        if (pkg.isNotEmpty()) {
                            val label = bindLabelInput.trim().ifBlank {
                                KnownMediaAppCatalog.popularApps
                                    .firstOrNull { it.packageName.equals(pkg, ignoreCase = true) }
                                    ?.appLabel
                                    ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
                            }
                            onUpsertPerAppRule(pkg, label, bindTargetKey, bindTargetLabel)
                            bindPkgInput = ""
                            bindLabelInput = ""
                            showBindAppDialog = false
                        }
                    },
                    modifier = Modifier.testTag("confirm_bind_per_app_button")
                ) {
                    Text("Save Rule")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showBindAppDialog = false },
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    val matteSliderColors = SliderDefaults.colors(
        thumbColor = MaterialTheme.colorScheme.primary,
        activeTrackColor = MaterialTheme.colorScheme.primary,
        inactiveTrackColor = studioColors.meterTrack
    )

    fun LazyListScope.aiAccessCardItem() {
        // 0. Master AI Access & Local Offline 1B/100M AI Control Card
        item(key = "ai_access_settings") {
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
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "AI ACCESS & 1B/100M LOCAL ENGINE",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (state.aiAccessEnabled) studioColors.liveEmerald else studioColors.bypassAmber
                                        )
                                )
                                Text(
                                    text = if (state.aiAccessEnabled) "AI ON" else "AI OFF",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (state.aiAccessEnabled) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        studioColors.bypassAmber
                                    }
                                )
                            }
                        }
                    }

                    // Master AI Access Switch (100% Local Offline 1B/100M/5M Engine)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = "Master AI Access",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("AI Access (100% Local Offline)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = if (state.aiAccessEnabled) {
                                        "Master switch for 10B/15B/PEQ, Presets, DSP, Sound Separation & FLOW 360°"
                                    } else {
                                        "All automatic AI adjustments paused"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Switch(
                            checked = state.aiAccessEnabled,
                            onCheckedChange = { onToggleAiAccess() },
                            modifier = Modifier.testTag("ai_access_switch")
                        )
                    }

                    HorizontalDivider(color = studioColors.cardBorder, thickness = 0.5.dp)

                    // Per-Module AI ON/OFF Quick Toggles + One-Tap Unlock All Manual Locks
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Module AI Access Toggles",
                                style = MaterialTheme.typography.titleSmall
                            )
                            OutlinedButton(
                                onClick = onUnlockAllAiOverrides,
                                enabled = state.aiAccessEnabled,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_unlock_all_ai_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.LockOpen,
                                    contentDescription = "Unlock all manual locks for AI",
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "Unlock All",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }

                        val moduleToggles = listOf(
                            Triple("10B EQ AI", state.aiTenBandEnabled, "settings_ai_chip_10_band") to { onToggleAiTenBand(!state.aiTenBandEnabled) },
                            Triple("15B EQ AI", state.aiFifteenBandEnabled, "settings_ai_chip_15_band") to { onToggleAiFifteenBand(!state.aiFifteenBandEnabled) },
                            Triple("PEQ AI", state.aiPeqEnabled, "settings_ai_chip_peq") to { onToggleAiPeq(!state.aiPeqEnabled) },
                            Triple("Enhancers AI", state.aiEnhancersEnabled, "settings_ai_chip_enhancers") to { onToggleAiEnhancers(!state.aiEnhancersEnabled) },
                            Triple("Sound Separation AI", state.aiSoundSeparationEnabled, "settings_ai_chip_sound_sep") to { onToggleAiSoundSeparation(!state.aiSoundSeparationEnabled) },
                            Triple("Sep Strength AI", state.aiSoundSeparationEnabled && state.aiSoundSeparationStrengthEnabled, "settings_ai_chip_sound_sep_strength") to { onToggleAiSoundSeparationStrength(!state.aiSoundSeparationStrengthEnabled) },
                            Triple("236 Presets AI", state.aiPresetsEnabled, "settings_ai_chip_presets") to { onToggleAiPresets(!state.aiPresetsEnabled) }
                        )

                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_module_ai_chips_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            items(moduleToggles, key = { it.first.third }) { (info, action) ->
                                val (label, active, tag) = info
                                val effectiveOn = state.aiAccessEnabled && active
                                val chipEnabled = state.aiAccessEnabled &&
                                    (tag != "settings_ai_chip_sound_sep_strength" || state.aiSoundSeparationEnabled)
                                FilterChip(
                                    selected = effectiveOn,
                                    onClick = action,
                                    enabled = chipEnabled,
                                    label = {
                                        Text(
                                            text = "$label: ${if (effectiveOn) "ON" else "OFF"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1
                                        )
                                    },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag(tag)
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = studioColors.cardBorder, thickness = 0.5.dp)

                    // Per-Device Preference Residual Learning + One-Tap Reset
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp)
                        ) {
                            Text(
                                text = "Per-Device Taste Learning",
                                style = MaterialTheme.typography.titleSmall
                            )
                            val tasteDevice = state.learnedTasteDeviceLabel.ifBlank { state.liveDeviceName }
                            Text(
                                text = if (state.learnedTasteSampleCount > 0) {
                                    "${state.learnedTasteSampleCount} tweaks learned for $tasteDevice (+30% blend)"
                                } else {
                                    "Learns subtle EQ & width taste locally for $tasteDevice"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onResetLearnedTaste,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("reset_learned_taste_button")
                        ) {
                            Text(
                                text = "Reset Learned Taste",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }
        }
    }

    fun LazyListScope.proAudioSettingsItem() {
        // 1. Pro Audio & Engine Controls
        item(key = "pro_audio_settings") {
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
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "PRO AUDIO & ENGINE SETTINGS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    // L/R Channel Balance
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val safeLrBal = if (profile.lrBalance.isFinite()) profile.lrBalance.coerceIn(-1f, 1f) else 0f
                        val balPct = (safeLrBal * 100f).roundToInt()
                        val balText = when {
                            balPct < 0 -> "L ${-balPct}%"
                            balPct > 0 -> "R $balPct%"
                            else -> "0% Center"
                        }
                        val lrAiOn = state.aiAccessEnabled && state.aiLrBalanceEnabled
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp)
                            ) {
                                Text("L / R Channel Balance", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "$balText • AI micro-centering (-6%..+6%)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(
                                        enabled = state.aiAccessEnabled,
                                        role = Role.Switch
                                    ) { onToggleAiLrBalance(!state.aiLrBalanceEnabled) }
                                    .semantics { contentDescription = "Toggle AI Access for L/R Channel Balance" }
                                    .testTag("ai_toggle_lr_balance")
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (lrAiOn) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    border = BorderStroke(
                                        0.5.dp,
                                        if (lrAiOn) MaterialTheme.colorScheme.primary else studioColors.cardBorder
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(5.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (lrAiOn && !state.userOverrodeLrBalance) studioColors.liveEmerald
                                                    else if (lrAiOn) studioColors.bypassAmber
                                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                                )
                                        )
                                        Text(
                                            text = if (lrAiOn) "AI ON" else "OFF",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (lrAiOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (state.userOverrodeLrBalance) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        color = studioColors.bypassAmberContainer,
                                        shape = RoundedCornerShape(999.dp),
                                        border = BorderStroke(0.5.dp, studioColors.bypassAmber.copy(alpha = 0.7f)),
                                        modifier = Modifier.testTag("manual_lock_pill_lr_balance")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Lock,
                                                contentDescription = "L/R Balance manual override locked",
                                                tint = studioColors.bypassAmber,
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Text(
                                                text = "Manual Lock",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = studioColors.bypassAmber
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = onUnlockLrBalance,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("unlock_ai_button_lr_balance"),
                                        contentPadding = PaddingValues(horizontal = 10.dp),
                                        border = BorderStroke(0.5.dp, studioColors.cardBorder)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.LockOpen,
                                            contentDescription = "Unlock L/R Balance for AI",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "Unlock",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            } else {
                                Spacer(Modifier.width(1.dp))
                            }

                            TextButton(
                                onClick = { onSetLrBalance(0.0f) },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("balance_center_button")
                            ) {
                                Text("Center")
                            }
                        }

                        val safeBalance = (if (profile.lrBalance.isFinite()) profile.lrBalance else 0f)
                            .coerceIn(-1.0f, 1.0f)
                        Slider(
                            value = safeBalance,
                            onValueChange = onSetLrBalance,
                            valueRange = -1.0f..1.0f,
                            colors = matteSliderColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("lr_balance_slider")
                        )
                    }

                    // Mid-Shift Sensitivity
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Mid-Song Shift Sensitivity", style = MaterialTheme.typography.titleSmall)
                        val safeBpm = (if (state.estimatedBpm.isFinite()) state.estimatedBpm else 120f).roundToInt()
                        Text(
                            text = if (state.midShiftSensitivity == MidShiftSensitivity.AUTO_BEAT && !state.userOverrodeMidShift) {
                                "Auto-Beat ($safeBpm BPM • ${state.lastShiftRampMs} ms ramp) — Beat-synced loudness-matched transitions"
                            } else {
                                "Manual Lock (${state.midShiftSensitivity.label}) — Select Auto-Beat to unlock beat-synced AI"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MidShiftSensitivity.entries.forEach { sens ->
                                val selected = state.midShiftSensitivity == sens
                                Surface(
                                    onClick = { onSetMidShiftSensitivity(sens) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    border = BorderStroke(
                                        0.5.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else studioColors.cardBorder
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("sensitivity_${sens.id.lowercase(Locale.US)}")
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 6.dp, vertical = 10.dp)
                                    ) {
                                        Text(
                                            text = sens.label,
                                            maxLines = 1,
                                            softWrap = false,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Dolby Atmos Synergy (Auto / OFF)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = "Dolby Atmos Synergy",
                                    tint = if (state.isDolbySynergyActive) {
                                        studioColors.liveEmerald
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = when {
                                            state.dolbyAtmosSynergyAuto && state.dolbySynergyAutoEngaged ->
                                                "Dolby Atmos Synergy: AUTO-ON"
                                            state.dolbyAtmosSynergyAuto ->
                                                "Dolby Atmos Synergy: ON"
                                            else ->
                                                "Dolby Atmos Synergy: AUTO STANDBY"
                                        },
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = when {
                                            state.isDolbySynergyActive && state.dolbySynergyAutoEngaged ->
                                                "Phone Dolby Atmos detected — Cooperative ±3.5 dB EQ • Mono <140Hz • Anti-double-3D"
                                            state.isDolbySynergyActive ->
                                                "Cooperative ±3.5 dB EQ • Mono <140Hz • Anti-double-3D scaling (65%)"
                                            else ->
                                                "Full Studio EQ Power active (wider 360° stage & punch) — auto-activates when phone Dolby Atmos turns ON"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = state.dolbyAtmosSynergyAuto,
                                onCheckedChange = { onToggleDolbySynergy() },
                                modifier = Modifier.testTag("dolby_synergy_switch")
                            )
                        }
                        if (state.isDolbySynergyActive) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("pro_dolby_synergy_badge")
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
                                        text = if (state.dolbySynergyAutoEngaged) {
                                            "Dolby Atmos Synergy • Auto-ON (${state.dolbyAtmosName.ifBlank { "Phone Dolby Atmos" }})"
                                        } else {
                                            "Dolby Atmos Synergy • Active"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // Clipping Guard
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = "Clipping Guard",
                                tint = studioColors.liveEmerald,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("Clipping Guard", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Auto-attenuates hardware input headroom on heavy EQ boosts",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = state.clippingGuard,
                            onCheckedChange = { onToggleClippingGuard() },
                            modifier = Modifier.testTag("clipping_guard_switch")
                        )
                    }

                    // Dark / Light Theme
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (state.darkTheme) Icons.Filled.DarkMode else Icons.Filled.LightMode,
                                contentDescription = stringResource(R.string.cd_theme_toggle),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = if (state.darkTheme) "Dark Studio Console" else "Daylight Studio Light",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "Minimalist matte studio theme",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = state.darkTheme,
                            onCheckedChange = { onToggleDarkTheme() },
                            modifier = Modifier.testTag("theme_toggle_switch")
                        )
                    }
                }
            }
        }
    }

    fun LazyListScope.diagnosticsCardItem() {
        // 2. Audio Engine & HAL Diagnostic Component
        item(key = "audio_engine_diagnostics") {
            com.example.ui.components.AudioEngineDiagnosticCard(
                state = state,
                onRefreshDiagnostics = onRefreshDiagnostics,
                modifier = Modifier.widthIn(max = 680.dp)
            )
        }
    }

    fun LazyListScope.permissionsCardItem() {
        // 3. Universal Multi-Brand Permissions
        item(key = "oneui_permissions") {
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
                    Text(
                        text = "ANDROID & OEM PERMISSIONS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(0.5.dp, studioColors.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("song_iq_local_engine_note")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = "Song IQ Local Engine",
                                tint = studioColors.liveEmerald,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Song IQ Auto-EQ (No Notification Access Needed)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Runs 100% locally via real-time FFT spectrum, BPM/onset detection, and Per-App Auto Profiles.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    PermissionActionRow(
                        icon = Icons.Filled.Mic,
                        title = "Live Audio Visualizer (FFT & FLOW)",
                        subtitle = "Optional — powers 30 FPS FLOW meters & mid-song shift FFT",
                        granted = state.hasRecordAudioPermission,
                        actionLabel = if (state.hasRecordAudioPermission) "Granted" else "Allow",
                        onClick = onRequestRecordAudioPermission,
                        testTag = "perm_record_audio_button"
                    )

                    PermissionActionRow(
                        icon = Icons.Filled.Memory,
                        title = "Persistent DSP Notification",
                        subtitle = "Required on Android 13+ for mediaPlayback Foreground Service",
                        granted = state.hasPostNotificationsPermission,
                        actionLabel = if (state.hasPostNotificationsPermission) "Granted" else "Grant",
                        onClick = onRequestPostNotificationsPermission,
                        testTag = "perm_post_notifications_button"
                    )

                    PermissionActionRow(
                        icon = Icons.Filled.Bluetooth,
                        title = "Nearby Devices (Bluetooth Audio)",
                        subtitle = "Reads connected Bluetooth speaker, earbuds & car names on Android 12+",
                        granted = state.hasBluetoothConnectPermission,
                        actionLabel = if (state.hasBluetoothConnectPermission) "Granted" else "Tap to Allow",
                        onClick = onRequestBluetoothConnectPermission,
                        testTag = "perm_bluetooth_connect_button"
                    )
                }
            }
        }
    }

    fun LazyListScope.perAppProfilesCardItem() {
        item(key = "per_app_auto_profiles") {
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Apps,
                                contentDescription = "Per-App Auto-Profiles",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = if (state.perAppAutoProfilesEnabled) {
                                        "Per-App Auto-Profiles: ON"
                                    } else {
                                        "Per-App Auto-Profiles: OFF"
                                    },
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "Auto-applies bound presets when Spotify, YouTube, Netflix or games play",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = state.perAppAutoProfilesEnabled,
                            onCheckedChange = { onTogglePerAppAutoProfiles() },
                            modifier = Modifier.testTag("per_app_profiles_switch")
                        )
                    }

                    state.activePerAppRuleLabel?.let { activeLabel ->
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Active Rule • $activeLabel",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

                    if (state.perAppProfileRules.isEmpty()) {
                        Text(
                            text = "No per-app bindings yet — tap + Bind App to link an app to a preset or AI mode.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        state.perAppProfileRules.forEach { rule ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${rule.appLabel} → ${rule.displayLabel}",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = rule.packageName,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemovePerAppRule(rule.packageName) },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("remove_per_app_${rule.packageName}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Delete,
                                            contentDescription = "Remove rule for ${rule.appLabel}",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { showBindAppDialog = true },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("add_per_app_rule_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "Bind app audio profile",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Bind App", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }

    fun LazyListScope.byokCloudAiCardItem() {
        item(key = "byok_cloud_ai_card") {
            var providerInput by rememberSaveable(state.byokProviderId) {
                mutableStateOf(state.byokProviderId)
            }
            var apiKeyInput by rememberSaveable { mutableStateOf("") }
            var modelInput by rememberSaveable(state.byokModelName) {
                mutableStateOf(state.byokModelName)
            }
            var endpointInput by rememberSaveable(state.byokEndpointUrl) {
                mutableStateOf(state.byokEndpointUrl)
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp)
                    .testTag("byok_cloud_ai_settings_card"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(0.5.dp, studioColors.cardBorder),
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "CLOUD AI DJ BRAIN (OPTIONAL BYOK)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Local 100T AI works 100% offline. Optionally add your own Gemini or OpenAI-compatible key.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = "Optional Cloud AI DJ Brain",
                            tint = if (state.hasByokApiKey) studioColors.liveEmerald else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(0.5.dp, studioColors.cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (state.hasByokApiKey) {
                                "Active Brain: Cloud BYOK (${state.byokModelName}) • Key ${state.byokMaskedKey}"
                            } else {
                                "Active Brain: Local 100T Manifold (100% Offline • No Key Required)"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.hasByokApiKey) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = providerInput == "gemini",
                            onClick = {
                                providerInput = "gemini"
                                modelInput = "gemini-2.5-flash"
                            },
                            label = { Text("Gemini") },
                            modifier = Modifier.testTag("settings_byok_provider_gemini")
                        )
                        FilterChip(
                            selected = providerInput == "openai_compat",
                            onClick = {
                                providerInput = "openai_compat"
                                modelInput = "gpt-4o-mini"
                            },
                            label = { Text("OpenAI-Compat") },
                            modifier = Modifier.testTag("settings_byok_provider_openai")
                        )
                    }

                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = {
                            Text(
                                if (state.hasByokApiKey) {
                                    "Replace API Key (saved: ${state.byokMaskedKey})"
                                } else {
                                    "Optional API Key (stored privately on device)"
                                }
                            )
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_byok_api_key_input")
                    )

                    OutlinedTextField(
                        value = modelInput,
                        onValueChange = { modelInput = it },
                        label = { Text("Model ID (e.g. gemini-2.5-flash or gpt-4o-mini)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_byok_model_input")
                    )

                    if (providerInput == "openai_compat") {
                        OutlinedTextField(
                            value = endpointInput,
                            onValueChange = { endpointInput = it },
                            label = { Text("Custom HTTPS Chat Completions URL (optional)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_byok_endpoint_input")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                onSaveByokConfig(
                                    providerInput,
                                    apiKeyInput,
                                    modelInput,
                                    endpointInput
                                )
                                apiKeyInput = ""
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("settings_byok_save_button")
                        ) {
                            Text("Save Key", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = {
                                apiKeyInput = ""
                                onClearByokConfig()
                            },
                            enabled = state.hasByokApiKey,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("settings_byok_clear_button")
                        ) {
                            Text("Clear Key", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }

    fun LazyListScope.batteryOptimizationCardItem() {
        // 4. Single Deduplicated OEM Battery Optimization Whitelist Component
        item(key = "battery_optimization_whitelist") {
            com.example.ui.components.BatteryOptimizationCard(
                modifier = Modifier.widthIn(max = 680.dp),
                onStatusRefreshed = { onRefreshDiagnostics() },
                onOpenSettingsClick = onOpenBatteryUnrestrictedSettings
            )
        }
    }

    if (isLandscape) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag("settings_screen"),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(0.5f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                aiAccessCardItem()
                proAudioSettingsItem()
                byokCloudAiCardItem()
            }
            LazyColumn(
                modifier = Modifier
                    .weight(0.5f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                perAppProfilesCardItem()
                diagnosticsCardItem()
                permissionsCardItem()
                batteryOptimizationCardItem()
            }
        }
    } else {
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .testTag("settings_screen"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            aiAccessCardItem()
            proAudioSettingsItem()
            byokCloudAiCardItem()
            perAppProfilesCardItem()
            diagnosticsCardItem()
            permissionsCardItem()
            batteryOptimizationCardItem()
        }
    }
}

@Composable
private fun PermissionActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
    testTag: String
) {
    val studioColors = LocalStudioColors.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, studioColors.cardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (granted) Icons.Filled.CheckCircle else icon,
                contentDescription = title,
                tint = if (granted) studioColors.liveEmerald else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = onClick,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                modifier = Modifier
                    .height(48.dp)
                    .testTag(testTag),
                contentPadding = PaddingValues(horizontal = 10.dp)
            ) {
                Text(actionLabel, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
