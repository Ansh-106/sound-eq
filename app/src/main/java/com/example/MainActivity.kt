package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.StudioAudioRuntime
import com.example.data.StudioStorageRepository
import com.example.model.AppTab
import com.example.model.MixerDeckId
import com.example.ui.DspStudioScreen
import com.example.ui.EqConsoleScreen
import com.example.ui.FlowSpeakerMapScreen
import com.example.ui.SettingsScreen
import com.example.ui.SongMixerBetaScreen
import com.example.ui.components.openBatteryOptimizationSettingsSafely
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.StudioEqTheme
import com.example.viewmodel.SongMixerBetaViewModel
import com.example.viewmodel.StudioEqViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

class MainActivity : ComponentActivity() {

    private val viewModel: StudioEqViewModel by viewModels()
    private val mixerViewModelLazy: Lazy<SongMixerBetaViewModel> = viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            // Sync edge-to-edge system bar icon contrast with Dark/Light theme
            LaunchedEffect(state.darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (state.darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            Color(0x22000000).toArgb()
                        )
                    },
                    navigationBarStyle = if (state.darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            Color(0x22000000).toArgb()
                        )
                    }
                )
            }

            StudioEqTheme(darkTheme = state.darkTheme) {
                StudioEqAppShell(
                    viewModel = viewModel,
                    mixerViewModelProvider = { mixerViewModelLazy.value }
                )
            }
        }
    }

    companion object {
        const val EXTRA_START_DSP_FROM_TILE = "com.example.EXTRA_START_DSP_FROM_TILE"
    }
}

/**
 * Reads a UTF-8 stream in bounded chunks up to [maxBytes] (512 KB default) so malformed or
 * oversized Equalizer APO preset files cannot exhaust the < 25 MB Java heap. Returns `null`
 * if the stream exceeds [maxBytes].
 */
internal fun readBoundedUtf8Text(
    inputStream: InputStream,
    maxBytes: Int = StudioStorageRepository.MAX_JSON_BYTES
): String? {
    val buffer = ByteArray(8192)
    val out = ByteArrayOutputStream(minOf(maxBytes, 16384))
    var total = 0
    while (true) {
        val read = inputStream.read(buffer)
        if (read <= 0) break
        total += read
        if (total > maxBytes) {
            return null
        }
        out.write(buffer, 0, read)
    }
    return out.toString(Charsets.UTF_8.name())
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private data class DrawerDestination(
    val tab: AppTab,
    val titleRes: Int,
    val subtitleRes: Int,
    val icon: ImageVector,
    val testTag: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioEqAppShell(
    viewModel: StudioEqViewModel,
    mixerViewModel: SongMixerBetaViewModel? = null,
    mixerViewModelProvider: (() -> SongMixerBetaViewModel)? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val studioColors = LocalStudioColors.current
    var showSongMixerBeta by rememberSaveable { mutableStateOf(false) }
    var mixerWasOpened by rememberSaveable { mutableStateOf(false) }
    var pendingMixerDeckName by rememberSaveable { mutableStateOf(MixerDeckId.DECK_A.name) }
    val activeMixerViewModel = remember(showSongMixerBeta, mixerViewModel) {
        if (showSongMixerBeta) {
            mixerViewModel ?: mixerViewModelProvider?.invoke()
        } else {
            null
        }
    }

    // After returning from Song Mixer Beta (which requests portrait on dispose on compact phones),
    // wait until configuration settles into portrait before releasing orientation back to UNSPECIFIED.
    // Reopening the mixer cancels any pending reset immediately because showSongMixerBeta is a key.
    // On Android 17 (API 37) large screens / multi-window, requestedOrientation is ignored cleanly.
    val currentOrientation = LocalConfiguration.current.orientation
    LaunchedEffect(showSongMixerBeta, currentOrientation) {
        if (showSongMixerBeta) {
            mixerWasOpened = true
        } else if (mixerWasOpened && currentOrientation == Configuration.ORIENTATION_PORTRAIT) {
            delay(150L)
            if (!showSongMixerBeta) {
                runCatching {
                    context.findActivity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                mixerWasOpened = false
            }
        }
    }

    // Pause background UI telemetry & FLOW map rendering immediately when app goes to background
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START,
                Lifecycle.Event.ON_RESUME -> {
                    StudioAudioRuntime.updateUiForeground(true)
                    viewModel.refreshPermissionsAndDiagnostics()
                }
                Lifecycle.Event.ON_STOP -> {
                    StudioAudioRuntime.updateUiForeground(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val exitSongMixerAndWipeMemory: () -> Unit = {
        if (showSongMixerBeta) {
            showSongMixerBeta = false
        }
    }

    // Predictive Back handling (API 33+ OnBackInvokedCallback & below API 33 fallback):
    // Closes slide bar drawer first if open, then closes & wipes Song Mixer (Beta), otherwise returns to EQ Console.
    BackHandler(enabled = drawerState.isOpen || showSongMixerBeta || state.selectedTab != AppTab.EQ) {
        when {
            drawerState.isOpen -> coroutineScope.launch { drawerState.close() }
            showSongMixerBeta -> exitSongMixerAndWipeMemory()
            else -> viewModel.selectTab(AppTab.EQ)
        }
    }

    // Snackbar feedback
    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    // Runtime permission launchers
    val recordAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissionsAndDiagnostics()
    }

    val postNotificationsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissionsAndDiagnostics()
    }

    val bluetoothConnectLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissionsAndDiagnostics()
        StudioAudioRuntime.refreshDetectedOutputFromSystem(context)
    }

    var pendingExportText by rememberSaveable { mutableStateOf("") }
    val importApoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val (displayName, text, tooLarge) = withContext(Dispatchers.IO) {
                    runCatching {
                        val name = context.contentResolver.query(
                            uri,
                            arrayOf(OpenableColumns.DISPLAY_NAME),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0) else null
                        }
                        val loaded = context.contentResolver.openInputStream(uri)?.use { stream ->
                            readBoundedUtf8Text(stream, StudioStorageRepository.MAX_JSON_BYTES)
                        }
                        Triple(name, loaded, loaded == null)
                    }.getOrElse {
                        Triple(null, "", false)
                    }
                }
                if (tooLarge) {
                    snackbarHostState.showSnackbar("APO file exceeds 512 KB limit.")
                } else if (!text.isNullOrBlank()) {
                    viewModel.importEqualizerApoPreset(text, displayName)
                }
            }
        }
    }

    val exportApoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val exportPayload = pendingExportText
        pendingExportText = ""
        if (uri != null && exportPayload.isNotEmpty()) {
            coroutineScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(exportPayload.toByteArray(Charsets.UTF_8))
                        }
                        true
                    }.getOrDefault(false)
                }
                if (!ok) {
                    snackbarHostState.showSnackbar("Failed to export APO preset file.")
                }
            }
        }
    }

    val loadMixerTrackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && activeMixerViewModel != null) {
            val deck = MixerDeckId.entries.firstOrNull { it.name == pendingMixerDeckName } ?: MixerDeckId.DECK_A
            activeMixerViewModel.loadTrackFromUri(deck, uri)
        }
    }

    val openBatterySettings = {
        openBatteryOptimizationSettingsSafely(context)
    }

    val navItems = remember {
        listOf(
            Triple(AppTab.EQ, R.string.nav_eq, Icons.Filled.Equalizer),
            Triple(AppTab.DSP, R.string.nav_dsp, Icons.Filled.GraphicEq),
            Triple(AppTab.FLOW, R.string.nav_flow, Icons.Filled.Radar),
            Triple(AppTab.PRO, R.string.nav_pro, Icons.Filled.Settings)
        )
    }

    val drawerDestinations = remember {
        listOf(
            DrawerDestination(
                tab = AppTab.EQ,
                titleRes = R.string.drawer_item_eq_title,
                subtitleRes = R.string.drawer_item_eq_subtitle,
                icon = Icons.Filled.Equalizer,
                testTag = "drawer_item_eq"
            ),
            DrawerDestination(
                tab = AppTab.FLOW,
                titleRes = R.string.drawer_item_flow_title,
                subtitleRes = R.string.drawer_item_flow_subtitle,
                icon = Icons.Filled.Radar,
                testTag = "drawer_item_flow"
            ),
            DrawerDestination(
                tab = AppTab.DSP,
                titleRes = R.string.drawer_item_dsp_title,
                subtitleRes = R.string.drawer_item_dsp_subtitle,
                icon = Icons.Filled.GraphicEq,
                testTag = "drawer_item_dsp"
            ),
            DrawerDestination(
                tab = AppTab.PRO,
                titleRes = R.string.drawer_item_pro_title,
                subtitleRes = R.string.drawer_item_pro_subtitle,
                icon = Icons.Filled.Settings,
                testTag = "drawer_item_pro"
            )
        )
    }

    if (showSongMixerBeta && activeMixerViewModel != null) {
        // Request Sensor Landscape on compact phones; on Android 17 (API 37) tablets, foldables,
        // and multi-window displays where orientation locks are ignored, SongMixerBetaScreen adapts
        // automatically via BoxWithConstraints without crashing or clipping.
        DisposableEffect(activeMixerViewModel) {
            val activity = context.findActivity()
            activeMixerViewModel.onMixerOpened()
            runCatching {
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            onDispose {
                val isConfigChange = activity?.isChangingConfigurations == true
                if (!isConfigChange) {
                    activeMixerViewModel.exitAndEraseAllRam()
                    coroutineScope.launch {
                        snackbarHostState.showSnackbar("Song Mixer closed — RAM & temp stems erased.")
                    }
                    runCatching {
                        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                }
            }
        }

        val mixerState by activeMixerViewModel.state.collectAsStateWithLifecycle()
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxSize()
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.displayCutout))
            ) {
                val windowIsLandscape = maxWidth >= 560.dp && maxWidth >= maxHeight
                SongMixerBetaScreen(
                    state = mixerState,
                    onRequestLoadTrack = { deck ->
                        pendingMixerDeckName = deck.name
                        loadMixerTrackLauncher.launch(arrayOf("audio/*"))
                    },
                    onTogglePlayPause = activeMixerViewModel::togglePlayPause,
                    onSeekMs = activeMixerViewModel::seekToMs,
                    onScrubRelativeMs = activeMixerViewModel::scrubRelativeMs,
                    onNudgePitchBend = activeMixerViewModel::nudgePitchBend,
                    onSetVinylBrake = activeMixerViewModel::setVinylBrake,
                    onSetDeckControlMode = activeMixerViewModel::setDeckControlMode,
                    onSetStemGain = activeMixerViewModel::setStemGain,
                    onToggleStemMute = activeMixerViewModel::toggleStemMute,
                    onToggleStemSolo = activeMixerViewModel::toggleStemSolo,
                    onSetMuteFxEchoEnabled = activeMixerViewModel::setMuteFxEchoEnabled,
                    onSetClassicEqGain = activeMixerViewModel::setClassicEqGain,
                    onSetFilterPosition = activeMixerViewModel::setFilterPosition,
                    onResetFilter = activeMixerViewModel::resetFilter,
                    onSetTempoPercent = activeMixerViewModel::setTempoPercent,
                    onResetTempo = activeMixerViewModel::resetTempo,
                    onSyncDeckBpm = activeMixerViewModel::syncDeckBpm,
                    onTriggerHotCue = activeMixerViewModel::triggerHotCue,
                    onClearHotCue = activeMixerViewModel::clearHotCue,
                    onToggleAutoLoop = activeMixerViewModel::toggleAutoLoop,
                    onSetCrossfader = activeMixerViewModel::setCrossfader,
                    onSetCrossfaderCurve = activeMixerViewModel::setCrossfaderCurve,
                    onSetAutomixEnabled = activeMixerViewModel::setAutomixEnabled,
                    onTriggerMixNow = activeMixerViewModel::triggerMixNow,
                    onBackToStudio = exitSongMixerAndWipeMemory,
                    isLandscape = windowIsLandscape,
                    onSetHybridMode = activeMixerViewModel::setHybridMode,
                    onSetLiveFilterSweep = activeMixerViewModel::setLiveFilterSweep,
                    onResetLiveFilterSweep = activeMixerViewModel::resetLiveFilterSweep,
                    onToggleLiveKillLow = activeMixerViewModel::toggleLiveKillLow,
                    onToggleLiveKillMid = activeMixerViewModel::toggleLiveKillMid,
                    onToggleLiveKillHigh = activeMixerViewModel::toggleLiveKillHigh,
                    onSetLiveMomentaryKillLow = activeMixerViewModel::setLiveMomentaryKillLow,
                    onSetLiveMomentaryKillMid = activeMixerViewModel::setLiveMomentaryKillMid,
                    onSetLiveMomentaryKillHigh = activeMixerViewModel::setLiveMomentaryKillHigh,
                    onSelectLiveStemFocus = activeMixerViewModel::selectLiveStemFocus,
                    onResetLiveDjFx = activeMixerViewModel::resetLiveDjFx,
                    onUpdateYouTubeQuery = activeMixerViewModel::updateYouTubeQuery,
                    onSearchYouTube = activeMixerViewModel::searchYouTube,
                    onClearYouTubeSearch = activeMixerViewModel::clearYouTubeSearch,
                    onLoadYouTubeTrack = activeMixerViewModel::loadYouTubeTrack,
                    onSetNeuralStemsEnabled = activeMixerViewModel::setNeuralStemsEnabled,
                    onSetPreferHqMdxModel = activeMixerViewModel::setPreferHqMdxModel,
                    onClearNeuralAiModel = activeMixerViewModel::clearDownloadedAiModel,
                    onYouTubeSearchOpened = activeMixerViewModel::onYouTubeSearchOpened,
                    onYouTubeSearchClosed = activeMixerViewModel::onYouTubeSearchClosed,
                    onSelectYouTubeTab = activeMixerViewModel::selectYouTubeTab,
                    onToggleSaveYouTubeTrack = activeMixerViewModel::toggleSaveYouTubeTrack,
                    onTogglePreviewYouTubeTrack = activeMixerViewModel::togglePreviewYouTubeTrack,
                    onToggleYouTubePreviewPlayPause = activeMixerViewModel::toggleYouTubePreviewPlayPause,
                    onToggleAiFullAccess = activeMixerViewModel::setAiFullAccessEnabled,
                    onToggleAiDj = activeMixerViewModel::setAiDjAutonomousEnabled,
                    onSetCopilotExpanded = activeMixerViewModel::setCopilotFloatingBoxExpanded,
                    onToggleCopilotChat = activeMixerViewModel::toggleCopilotChatOpen,
                    onApplyCopilotQuickAction = activeMixerViewModel::applyCopilotQuickAction,
                    onApplyCopilotPlan = { plan -> activeMixerViewModel.applyCopilotPlan(plan) },
                    onSendCopilotChatMessage = activeMixerViewModel::sendCopilotChatMessage,
                    onCalibrateAiWeights = activeMixerViewModel::calibrateCopilotWeights,
                    onResetAiWeights = activeMixerViewModel::resetCopilotWeights,
                    onSaveByokConfig = activeMixerViewModel::saveByokCloudAiConfig,
                    onClearByokConfig = activeMixerViewModel::clearByokCloudAiConfig,
                    onSetDeckBeatFxType = activeMixerViewModel::setDeckBeatFxType,
                    onSetDeckBeatFxWet = activeMixerViewModel::setDeckBeatFxWet,
                    onSetDeckBeatFxDivision = activeMixerViewModel::setDeckBeatFxDivision,
                    onSetDeckSlipMode = activeMixerViewModel::setDeckSlipMode,
                    onSetMasterStereoWidth = activeMixerViewModel::setMasterStereoWidth,
                    onSetMasterClubBoost = activeMixerViewModel::setMasterClubBoost,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        return
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier
                    .widthIn(max = 330.dp)
                    .testTag("studio_navigation_drawer"),
                drawerContainerColor = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Drawer Header Banner
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.5.dp, studioColors.cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Surface(
                                    color = if (state.bypass) {
                                        studioColors.bypassAmberContainer
                                    } else {
                                        MaterialTheme.colorScheme.primaryContainer
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(
                                        0.5.dp,
                                        if (state.bypass) studioColors.bypassAmber else MaterialTheme.colorScheme.primary
                                    )
                                ) {
                                    Text(
                                        text = if (state.bypass) "BYPASS" else "DSP LIVE",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (state.bypass) studioColors.bypassAmber else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.drawer_header_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Target: [${state.activeTarget.shortLabel}] ${state.activeTarget.label} • ${state.liveDeviceName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = state.engineDiagnostics.activeEngineTitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

                    // Slide Bar Navigation Items
                    drawerDestinations.forEach { dest ->
                        val selected = !showSongMixerBeta && state.selectedTab == dest.tab
                        val title = stringResource(dest.titleRes)
                        val subtitle = stringResource(dest.subtitleRes)
                        NavigationDrawerItem(
                            selected = selected,
                            onClick = {
                                showSongMixerBeta = false
                                viewModel.selectTab(dest.tab)
                                coroutineScope.launch { drawerState.close() }
                            },
                            icon = {
                                Icon(
                                    imageVector = dest.icon,
                                    contentDescription = title,
                                    modifier = Modifier.size(22.dp)
                                )
                            },
                            label = {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = NavigationDrawerItemDefaults.colors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(dest.testTag)
                        )
                    }

                    // Song Mixer (Beta) Console Entry in Slide Bar
                    val mixerTitle = stringResource(R.string.drawer_item_mixer_title)
                    val mixerSubtitle = stringResource(R.string.drawer_item_mixer_subtitle)
                    NavigationDrawerItem(
                        selected = showSongMixerBeta,
                        onClick = {
                            showSongMixerBeta = true
                            coroutineScope.launch { drawerState.close() }
                        },
                        icon = {
                            Icon(
                                imageVector = Icons.Filled.Tune,
                                contentDescription = mixerTitle,
                                modifier = Modifier.size(22.dp)
                            )
                        },
                        label = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = mixerTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = mixerSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = NavigationDrawerItemDefaults.colors(
                            selectedContainerColor = studioColors.betaVioletContainer,
                            selectedIconColor = studioColors.betaViolet,
                            selectedTextColor = studioColors.betaViolet
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("drawer_item_song_mixer_beta")
                    )

                    HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

                    // Quick A/B Bypass & Theme info footer inside Slide Bar
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.5.dp, studioColors.cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Triple-AI Banks: ${state.bankRecordCount} DSP + ${state.eqLutRecordCount} LUT + ${state.stereoPreLayoutRecordCount} Stereo • Preamp ${String.format(java.util.Locale.US, "%+.1f dB", state.profile.preampDb)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "AI Access: ${if (state.aiAccessEnabled) "ON" else "OFF"} • Local 1B/100M AI • [FLOW]: ${if (state.autoRouteMode) "AI" else "Manual"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.autoRouteMode) studioColors.liveEmerald else studioColors.bypassAmber
                            )
                        }
                    }
                }
            }
        }
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isLandscape = maxWidth >= 600.dp || (maxWidth > maxHeight && maxWidth >= 480.dp)
            val useNavigationRail = maxWidth >= 600.dp

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.displayCutout),
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                topBar = {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(
                                onClick = {
                                    coroutineScope.launch {
                                        if (drawerState.isOpen) {
                                            drawerState.close()
                                        } else {
                                            drawerState.open()
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("open_drawer_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Menu,
                                    contentDescription = stringResource(R.string.cd_open_drawer)
                                )
                            }
                        },
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = "[${state.activeTarget.shortLabel}]",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        },
                        actions = {
                            IconButton(
                                onClick = viewModel::toggleDarkTheme,
                                modifier = Modifier.testTag("top_theme_toggle_button")
                            ) {
                                Icon(
                                    imageVector = if (state.darkTheme) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                                    contentDescription = stringResource(R.string.cd_theme_toggle)
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                            titleContentColor = MaterialTheme.colorScheme.onBackground
                        )
                    )
                },
                bottomBar = {
                    if (!useNavigationRail) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surface,
                                tonalElevation = 0.dp
                            ) {
                                navItems.forEach { (tab, labelRes, icon) ->
                                    val label = stringResource(labelRes)
                                    NavigationBarItem(
                                        selected = !showSongMixerBeta && state.selectedTab == tab,
                                        onClick = {
                                            showSongMixerBeta = false
                                            viewModel.selectTab(tab)
                                        },
                                        icon = {
                                            Icon(
                                                imageVector = icon,
                                                contentDescription = label
                                            )
                                        },
                                        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                                    )
                                }
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useNavigationRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            navItems.forEach { (tab, labelRes, icon) ->
                                val label = stringResource(labelRes)
                                NavigationRailItem(
                                    selected = !showSongMixerBeta && state.selectedTab == tab,
                                    onClick = {
                                        showSongMixerBeta = false
                                        viewModel.selectTab(tab)
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = label
                                        )
                                    },
                                    label = { Text(label) },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag("nav_rail_${tab.name.lowercase()}")
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        when (state.selectedTab) {
                            AppTab.EQ -> EqConsoleScreen(
                                state = state,
                                onSelectTarget = viewModel::selectTarget,
                                onSetBandGain = viewModel::setBandGain,
                                onResetBand = viewModel::resetBand,
                                onResetFlat = viewModel::resetFlat,
                                onSetPreamp = viewModel::setPreamp,
                                onNudgePreamp = viewModel::nudgePreamp,
                                onToggleBypass = viewModel::toggleBypass,
                                onToggleAiAutoEq = viewModel::toggleAiAutoEq,
                                onToggleAutoTune = viewModel::toggleAutoTune,
                                onGenerateSongIq = { viewModel.generateSongIqEq(silentSnackbar = false) },
                                onApplySmartAuto = viewModel::applySmartAuto,
                                onToggleBassBoost = viewModel::toggleBassBoost,
                                onToggleVocalClarity = viewModel::toggleVocalClarity,
                                onToggleTrebleAir = viewModel::toggleTrebleAir,
                                onToggleSpeakerProtect = viewModel::toggleSpeakerProtection,
                                onSetSpatialEnabled = viewModel::setSpatializerEnabled,
                                onSetSpatialWidth = viewModel::setSpatialWidth,
                                onToggleBackgroundService = viewModel::toggleBackgroundService,
                                onSearchDevicePresets = viewModel::searchDevicePresets100M,
                                onClearDeviceSearch = viewModel::clearDeviceSearch100M,
                                onApplyDevicePreset100M = viewModel::applyDevicePreset100M,
                                onSetEqMode = viewModel::setEqMode,
                                onToggleRtaOverlay = viewModel::toggleRtaOverlay,
                                onToggleLoudnessMatchedBypass = viewModel::toggleLoudnessMatchedBypass,
                                onSetBandGain15 = viewModel::setBandGain15,
                                onResetBand15 = viewModel::resetBand15,
                                onUpdatePeqBand = viewModel::updatePeqBand,
                                onResetPeqBand = viewModel::resetPeqBand,
                                onToggleAiTenBand = viewModel::setSectionAiTenBand,
                                onUnlockTenBandOverrides = viewModel::unlockTenBandOverrides,
                                onToggleAiFifteenBand = viewModel::setSectionAiFifteenBand,
                                onUnlockFifteenBandOverrides = viewModel::unlockFifteenBandOverrides,
                                onToggleAiPeq = viewModel::setSectionAiPeq,
                                onUnlockPeqOverrides = viewModel::unlockAllPeqOverrides,
                                onToggleAiEnhancers = viewModel::setSectionAiEnhancers,
                                onUnlockEnhancersOverrides = viewModel::unlockEnhancersOverrides,
                                onChangeDeviceType = viewModel::setManualDeviceTypeOverride,
                                onResetDeviceTypeOverride = viewModel::clearManualDeviceTypeOverride,
                                isLandscape = isLandscape
                            )

                            AppTab.DSP -> DspStudioScreen(
                                state = state,
                                onToggleAiIndustryRack = viewModel::setSectionAiIndustryRack,
                                onUnlockIndustryRack = viewModel::unlockIndustryRackOverride,
                                onSetMsImagerEnabled = viewModel::setMsImagerEnabled,
                                onSetMsImagerWidth = viewModel::setMsImagerWidth,
                                onToggleAiMsImager = viewModel::setAiMsImagerEnabled,
                                onUnlockMsImager = viewModel::unlockMsImagerOverride,
                                onResetMsImager = viewModel::resetMsImagerWidth,
                                onSetSubExciterEnabled = viewModel::setSubExciterEnabled,
                                onSetSubExciterAmount = viewModel::setSubExciterAmount,
                                onToggleAiSubExciter = viewModel::setAiSubExciterEnabled,
                                onUnlockSubExciter = viewModel::unlockSubExciterOverride,
                                onSetMultibandGlueEnabled = viewModel::setMultibandGlueEnabled,
                                onSetMultibandGlueAmount = viewModel::setMultibandGlueAmount,
                                onSetTransientPunchAmount = viewModel::setTransientPunchAmount,
                                onToggleAiMultibandGlue = viewModel::setAiMultibandGlueEnabled,
                                onUnlockMultibandGlue = viewModel::unlockMultibandGlueOverride,
                                onSetTruePeakLimiterEnabled = viewModel::setTruePeakLimiterEnabled,
                                onSetLimiterCeilingDb = viewModel::setLimiterCeilingDb,
                                onToggleAiTruePeakLimiter = viewModel::setAiTruePeakLimiterEnabled,
                                onUnlockTruePeakLimiter = viewModel::unlockTruePeakLimiterOverride,
                                onToggleAiMasterDsp = viewModel::setSectionAiMasterDsp,
                                onUnlockMasterDsp = viewModel::unlockMasterDspOverride,
                                onSelectMasterDsp = viewModel::selectMasterDsp,
                                onToggleAiBetaDsp = viewModel::setSectionAiBetaDsp,
                                onUnlockBetaDsp = viewModel::unlockBetaDspOverride,
                                onSelectBetaDsp = viewModel::selectBetaDsp,
                                onSetStereoVocalCenterFocus = viewModel::setStereoVocalCenterFocus,
                                onSetSpatialDeHarshAmount = viewModel::setSpatialDeHarshAmount,
                                onToggleAiSpatial3d = viewModel::setSectionAiSpatial3d,
                                onUnlockSpatialOverride = viewModel::unlockSpatialOverride,
                                onSetSpatialEnabled = viewModel::setSpatializerEnabled,
                                onSetSpatialWidth = viewModel::setSpatialWidth,
                                onSetSpatialDepth = viewModel::setSpatialDepth,
                                onSetSpatialRoomSize = viewModel::setSpatialRoomSize,
                                onSetSpatialMode = viewModel::setSpatialMode,
                                onToggleSpatialHrtfLayer = viewModel::toggleSpatialHrtfLayer,
                                onToggleSpatialXtcLayer = viewModel::toggleSpatialXtcLayer,
                                onToggleAiPresets = viewModel::setSectionAiPresets,
                                onToggleSmartAutoMode = viewModel::setSmartAutoMode,
                                onUnlockPresets = viewModel::unlockPresetsOverride,
                                onApplyPreset = viewModel::applyPreset,
                                onSaveUserPreset = viewModel::saveCurrentAsUserPreset,
                                onRemovePreset = viewModel::removePresetFromLibrary,
                                onReorderPreset = viewModel::reorderPreset,
                                onRestoreHiddenPresets = viewModel::restoreHiddenBuiltInPresets,
                                onOpenBalanceSettings = { viewModel.selectTab(AppTab.PRO) },
                                onCycleMidShiftSensitivity = viewModel::cycleMidShiftSensitivity,
                                onResetFlat = viewModel::resetFlat,
                                onToggleClippingGuard = viewModel::toggleClippingGuard,
                                onToggleDarkTheme = viewModel::toggleDarkTheme,
                                onSearchDevicePresets = viewModel::searchDevicePresets100M,
                                onClearDeviceSearch = viewModel::clearDeviceSearch100M,
                                onApplyDevicePreset100M = viewModel::applyDevicePreset100M,
                                onRequestImportApoTxt = {
                                    importApoLauncher.launch(arrayOf("text/plain", "text/*", "*/*"))
                                },
                                onRequestExportApoTxt = {
                                    val (fileName, payload) = viewModel.buildEqualizerApoExportPayload()
                                    pendingExportText = payload
                                    exportApoLauncher.launch(fileName)
                                },
                                onOpenSongMixerBeta = { showSongMixerBeta = true },
                                isLandscape = isLandscape
                            )

                            AppTab.FLOW -> FlowSpeakerMapScreen(
                                state = state,
                                onToggleAiFlowMap = viewModel::setSectionAiFlowMap,
                                onToggleFlowAiMode = viewModel::setFlowAiMode,
                                onUnlockFlowMap = viewModel::unlockFlowMapOverride,
                                onToggleRouteNode = viewModel::toggleCustomRouteNode,
                                onClearCustomRoute = viewModel::clearCustomRoute,
                                onResetDefaultRoute = viewModel::resetDefaultCustomRoute,
                                onUpdateSpeakerPosition = viewModel::updateSpeakerPosition,
                                onResetSpeakerPositions = viewModel::resetSpeakerPositions,
                                onToggleMaster360Orbit = viewModel::setMaster360OrbitEnabled,
                                onSelectMasterOrbitMode = viewModel::setMasterOrbitMode,
                                onSetMasterOrbitSpeed = viewModel::setMasterOrbitSpeed,
                                onSetMasterOrbitRadius = viewModel::setMasterOrbitRadius,
                                onToggleAiOrbitSpeed = viewModel::setAiOrbitSpeedEnabled,
                                onUnlockOrbitSpeed = viewModel::unlockOrbitSpeedOverride,
                                onToggleAiOrbitRadius = viewModel::setAiOrbitRadiusEnabled,
                                onUnlockOrbitRadius = viewModel::unlockOrbitRadiusOverride,
                                onLiveMasterPositionTick = viewModel::publishCanvasMasterOrbitPosition,
                                onToggleSoundSeparation = viewModel::setSoundSeparationEnabled,
                                onSelectSoundSeparationMode = viewModel::setSoundSeparationMode,
                                onSetSoundSeparationStrength = viewModel::setSoundSeparationStrength,
                                onToggleAiSoundSeparation = viewModel::setSectionAiSoundSeparation,
                                onUnlockSoundSeparation = viewModel::unlockSoundSeparationOverride,
                                onToggleAiSoundSeparationStrength = viewModel::setAiSoundSeparationStrengthEnabled,
                                onUnlockSoundSeparationStrength = viewModel::unlockSoundSeparationStrengthOverride,
                                isLandscape = isLandscape
                            )

                            AppTab.PRO -> SettingsScreen(
                                state = state,
                                onToggleAiAccess = viewModel::toggleAiAccess,
                                onSetLrBalance = viewModel::setLrBalance,
                                onToggleAiLrBalance = viewModel::setAiLrBalanceEnabled,
                                onUnlockLrBalance = viewModel::unlockLrBalanceOverride,
                                onSetMidShiftSensitivity = viewModel::setMidShiftSensitivity,
                                onToggleClippingGuard = viewModel::toggleClippingGuard,
                                onToggleDarkTheme = viewModel::toggleDarkTheme,
                                onRequestRecordAudioPermission = {
                                    recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                },
                                onRequestPostNotificationsPermission = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        postNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        viewModel.refreshPermissionsAndDiagnostics()
                                    }
                                },
                                onRequestBluetoothConnectPermission = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        bluetoothConnectLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                                    } else {
                                        viewModel.refreshPermissionsAndDiagnostics()
                                    }
                                },
                                onOpenBatteryUnrestrictedSettings = { openBatterySettings() },
                                onRefreshDiagnostics = viewModel::refreshPermissionsAndDiagnostics,
                                onToggleDolbySynergy = viewModel::toggleDolbyAtmosSynergy,
                                onTogglePerAppAutoProfiles = viewModel::togglePerAppAutoProfiles,
                                onUpsertPerAppRule = viewModel::upsertPerAppRule,
                                onRemovePerAppRule = viewModel::removePerAppRule,
                                onResetLearnedTaste = viewModel::resetLearnedTasteForActiveDevice,
                                onToggleAiTenBand = viewModel::setSectionAiTenBand,
                                onToggleAiFifteenBand = viewModel::setSectionAiFifteenBand,
                                onToggleAiPeq = viewModel::setSectionAiPeq,
                                onToggleAiEnhancers = viewModel::setSectionAiEnhancers,
                                onToggleAiSoundSeparation = viewModel::setSectionAiSoundSeparation,
                                onToggleAiSoundSeparationStrength = viewModel::setAiSoundSeparationStrengthEnabled,
                                onToggleAiPresets = viewModel::setSectionAiPresets,
                                onUnlockAllAiOverrides = viewModel::unlockDspManualOverrides,
                                onSaveByokConfig = viewModel::saveByokCloudAiConfig,
                                onClearByokConfig = viewModel::clearByokCloudAiConfig,
                                isLandscape = isLandscape
                            )
                        }
                    }
                }
            }
        }
    }
}
