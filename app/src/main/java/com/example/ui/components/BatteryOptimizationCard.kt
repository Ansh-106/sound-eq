package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.ui.theme.LocalStudioColors

/**
 * Checks [PowerManager.isIgnoringBatteryOptimizations] safely across Android 8.0–17+ (API 26+).
 */
fun isAppIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return runCatching {
        powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)
}

/**
 * Builds a Play-policy-compliant Intent to open the system Battery Optimization list,
 * with automatic fallback to App Details if an OEM ROM omits the battery optimization activity.
 */
fun createBatteryOptimizationSettingsIntent(context: Context): Intent {
    val batteryListIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val canResolve = context.packageManager?.resolveActivity(batteryListIntent, 0) != null
    return if (canResolve) {
        batteryListIntent
    } else {
        createAppDetailsSettingsIntent(context)
    }
}

fun createAppDetailsSettingsIntent(context: Context): Intent {
    return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/**
 * Launches the system Battery Optimization settings inside a try/catch block,
 * falling back cleanly to App Details settings if an OEM ROM throws on the primary intent.
 */
fun openBatteryOptimizationSettingsSafely(context: Context) {
    try {
        context.startActivity(createBatteryOptimizationSettingsIntent(context))
    } catch (_: Throwable) {
        runCatching {
            context.startActivity(createAppDetailsSettingsIntent(context))
        }
    }
}

/**
 * Self-contained Material 3 settings component that monitors
 * [PowerManager.isIgnoringBatteryOptimizations] (auto-refreshing on ON_RESUME) and lets users on
 * aggressive OEM ROMs open system battery optimization settings with one tap to whitelist the app.
 */
@Composable
fun BatteryOptimizationCard(
    modifier: Modifier = Modifier,
    onStatusRefreshed: (Boolean) -> Unit = {},
    onOpenSettingsClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val studioColors = LocalStudioColors.current

    var isIgnoringOptimizations by remember {
        mutableStateOf(isAppIgnoringBatteryOptimizations(context))
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val updated = isAppIgnoringBatteryOptimizations(context)
                isIgnoringOptimizations = updated
                onStatusRefreshed(updated)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val statusColor = if (isIgnoringOptimizations) {
        studioColors.liveEmerald
    } else {
        studioColors.bypassAmber
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("battery_optimization_card"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(0.5.dp, studioColors.cardBorder),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Stacked header so "OEM Battery Optimization" and status badge never collide or wrap mid-word
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (isIgnoringOptimizations) {
                            Icons.Filled.BatteryChargingFull
                        } else {
                            Icons.Filled.BatteryAlert
                        },
                        contentDescription = stringResource(R.string.cd_battery_opt_icon),
                        tint = statusColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.battery_opt_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(0.5.dp, studioColors.cardBorder),
                    modifier = Modifier.testTag("battery_optimization_status_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Text(
                            text = if (isIgnoringOptimizations) {
                                stringResource(R.string.battery_opt_status_exempt)
                            } else {
                                stringResource(R.string.battery_opt_status_restricted)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Text(
                text = if (isIgnoringOptimizations) {
                    stringResource(R.string.battery_opt_desc_exempt)
                } else {
                    stringResource(R.string.battery_opt_desc_restricted)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = {
                    if (onOpenSettingsClick != null) {
                        onOpenSettingsClick()
                    } else {
                        openBatteryOptimizationSettingsSafely(context)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("battery_optimization_settings_button"),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary
                ),
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary),
                contentPadding = PaddingValues(horizontal = 14.dp)
            ) {
                Text(
                    text = if (isIgnoringOptimizations) {
                        stringResource(R.string.battery_opt_manage_settings)
                    } else {
                        stringResource(R.string.battery_opt_open_settings)
                    },
                    style = MaterialTheme.typography.labelLarge
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
