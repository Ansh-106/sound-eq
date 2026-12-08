package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.StudioEqUiState
import com.example.ui.theme.LocalStudioColors
import java.util.Locale

/**
 * Dedicated Audio Engine Diagnostic Component comparing native `DynamicsProcessing` (API 28+)
 * vs. Legacy `Equalizer` (`API 26+` + BassBoost / Virtualizer / LoudnessEnhancer fallback),
 * audio session binding mode, output route & OEM control ownership, service status, and
 * 4 GB RAM / idle battery state.
 */
@Composable
fun AudioEngineDiagnosticCard(
    state: StudioEqUiState,
    onRefreshDiagnostics: () -> Unit,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val diag = state.engineDiagnostics

    val dotColor = when {
        state.bypass -> studioColors.bypassAmber
        diag.usingLegacyFallback -> studioColors.betaViolet
        diag.isAttached -> studioColors.liveEmerald
        else -> MaterialTheme.colorScheme.primary
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("audio_engine_diagnostic_card"),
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
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "AUDIO ENGINE & HAL DIAGNOSTICS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(
                    onClick = onRefreshDiagnostics,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("refresh_diagnostics_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Refresh audio engine diagnostics",
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Probe")
                }
            }

            // Active Engine Status Banner (Matte #1C202A + 0.5dp border + muted dot)
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(0.5.dp, studioColors.cardBorder),
                modifier = Modifier.testTag("active_engine_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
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
                                text = diag.activeEngineTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        val subStatus = when {
                            diag.vendorHalFallbackOccurred ->
                                "Vendor HAL rejected DynamicsProcessing → Legacy Equalizer active"
                            diag.usingLegacyFallback ->
                                "API ${diag.sdkInt} Legacy Equalizer + BassBoost + Virtualizer"
                            diag.dynamicsProcessingApiSupported ->
                                "API ${diag.sdkInt} 10-Band Pre-EQ + 4-Band MBC + Post-EQ + Limiter"
                            else ->
                                "API ${diag.sdkInt} Standard AudioEffect Pipeline"
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = subStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = if (diag.oemControlLost) Icons.Filled.Warning else Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = if (diag.oemControlLost) studioColors.bypassAmber else studioColors.liveEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Detailed Diagnostic Readout Grid (Fixed weights: 0.42f label, 0.58f right-aligned mono value)
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(0.5.dp, studioColors.cardBorder)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EngineDiagnosticRow(
                        label = "DynamicsProcessing",
                        value = when {
                            !diag.dynamicsProcessingApiSupported -> "Unsupported (API ${diag.sdkInt})"
                            diag.vendorHalFallbackOccurred -> "Fallback Active"
                            diag.isAttached && !diag.usingLegacyFallback -> "Hardware HAL"
                            else -> "Ready (API ${diag.sdkInt})"
                        },
                        valueColor = if (diag.dynamicsProcessingHalSupported) studioColors.liveEmerald else studioColors.bypassAmber
                    )
                    EngineDiagnosticRow(
                        label = "Legacy Stack",
                        value = if (diag.usingLegacyFallback) {
                            val modules = buildList {
                                if (diag.legacyEqualizerActive) add("EQ")
                                if (diag.legacyBassBoostActive) add("Bass")
                                if (diag.legacyVirtualizerActive) add("Virt")
                                if (diag.legacyLoudnessActive) add("Loud")
                            }.ifEmpty { listOf("EQ Ready") }.joinToString("+")
                            "ACTIVE ($modules)"
                        } else {
                            "Standby (EQ+Bass+Virt)"
                        }
                    )
                    EngineDiagnosticRow(
                        label = "Session Mode",
                        value = diag.sessionBindingLabel
                    )
                    EngineDiagnosticRow(
                        label = "Output Route",
                        value = "${state.activeTarget.shortLabel} → ${state.liveDeviceName}"
                    )
                    EngineDiagnosticRow(
                        label = "OEM Control",
                        value = if (state.oemControlLost) "Shared (OEM FX Active)" else "Exclusive DSP Owned",
                        valueColor = if (state.oemControlLost) studioColors.bypassAmber else studioColors.liveEmerald
                    )
                    EngineDiagnosticRow(
                        label = "Service / Sleep",
                        value = when {
                            !state.isServiceRunning -> "Foreground Console"
                            !state.isScreenInteractive -> "Screen-Off (0% CPU)"
                            !state.isAudioActive -> "Idle (FFT Paused)"
                            else -> "Active (30 FPS Cap)"
                        }
                    )
                    EngineDiagnosticRow(
                        label = "AI & MMap Bank",
                        value = "${state.dspSource.label} • ${state.bankRecordCount + state.eqLutRecordCount} (${
                            if (state.lastBankSearchMs > 0f) String.format(Locale.US, "%.2f ms", state.lastBankSearchMs) else "< 2 ms"
                        })"
                    )
                    EngineDiagnosticRow(
                        label = "RAM Footprint",
                        value = String.format(
                            Locale.US,
                            "%.1f MB%s",
                            state.estimatedRamMb,
                            if (state.isLowRamDevice) " (Low-RAM)" else ""
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun EngineDiagnosticRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.38f)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            color = valueColor,
            textAlign = TextAlign.End,
            maxLines = 2,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.62f)
        )
    }
}
