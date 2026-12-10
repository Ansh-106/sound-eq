package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.dsp.SongMixerBetaEngine
import com.example.model.CrossfaderCurve
import com.example.model.DeckControlMode
import com.example.model.DeckUiState
import com.example.model.MixerDeckId
import com.example.model.OnlineTrackCandidate
import com.example.model.SongMixerBetaState
import com.example.ui.theme.LocalStudioColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 100% local, offline "Song Mixer (Beta)" hardware console inspired by djay Pro.
 *
 * - Portrait: compact stacked Deck A -> Master Crossfader & Automix AI -> Deck B.
 * - Landscape / Tablets: 3-column hardware console (Deck A | Center Mixer | Deck B).
 * - Matte, high-contrast studio-hardware aesthetic (zero decorative gradients or neon glow).
 */
@Composable
fun SongMixerBetaScreen(
    state: SongMixerBetaState,
    onRequestLoadTrack: (MixerDeckId) -> Unit,
    onTogglePlayPause: (MixerDeckId) -> Unit,
    onSeekMs: (MixerDeckId, Long) -> Unit,
    onSetDeckControlMode: (MixerDeckId, DeckControlMode) -> Unit,
    onSetStemGain: (MixerDeckId, SongMixerBetaEngine.StemSlot, Float) -> Unit,
    onToggleStemMute: (MixerDeckId, SongMixerBetaEngine.StemSlot) -> Unit,
    onToggleStemSolo: (MixerDeckId, SongMixerBetaEngine.StemSlot) -> Unit,
    onSetMuteFxEchoEnabled: (MixerDeckId, Boolean) -> Unit,
    onSetClassicEqGain: (MixerDeckId, SongMixerBetaEngine.EqSlot, Float) -> Unit,
    onSetFilterPosition: (MixerDeckId, Float) -> Unit,
    onResetFilter: (MixerDeckId) -> Unit,
    onSetTempoPercent: (MixerDeckId, Float) -> Unit,
    onResetTempo: (MixerDeckId) -> Unit,
    onSyncDeckBpm: (MixerDeckId) -> Unit,
    onTriggerHotCue: (MixerDeckId, Int) -> Unit,
    onClearHotCue: (MixerDeckId, Int) -> Unit,
    onToggleAutoLoop: (MixerDeckId, Int) -> Unit,
    onSetCrossfader: (Float) -> Unit,
    onSetCrossfaderCurve: (CrossfaderCurve) -> Unit,
    onSetAutomixEnabled: (Boolean) -> Unit,
    onTriggerMixNow: () -> Unit,
    onBackToStudio: () -> Unit,
    isLandscape: Boolean,
    modifier: Modifier = Modifier,
    onSearchOnlineTracks: (String) -> Unit = {},
    onLoadOnlineCandidate: (MixerDeckId, OnlineTrackCandidate) -> Unit = { _, _ -> },
    onLoadTrackFromUrl: (MixerDeckId, String) -> Unit = { _, _ -> },
    onRequestMixSuggestion: () -> Unit = {},
    onApplyMixSuggestion: () -> Unit = {},
    onRefreshConnectivity: () -> Unit = {}
) {
    // Preserve deck mode, curve & online panel state across configuration changes via rememberSaveable
    var savedDeckAModeId by rememberSaveable { mutableStateOf(state.deckA.controlMode.id) }
    var savedDeckBModeId by rememberSaveable { mutableStateOf(state.deckB.controlMode.id) }
    var savedCurveId by rememberSaveable { mutableStateOf(state.crossfaderCurve.id) }
    var savedAutomixOn by rememberSaveable { mutableStateOf(state.automixEnabled) }
    var showOnlinePanel by rememberSaveable { mutableStateOf(false) }
    var onlineSearchQuery by rememberSaveable { mutableStateOf("") }
    var directHttpsUrl by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(Unit) {
        onRefreshConnectivity()
        val restoredA = DeckControlMode.fromId(savedDeckAModeId)
        val restoredB = DeckControlMode.fromId(savedDeckBModeId)
        val restoredCurve = CrossfaderCurve.fromId(savedCurveId)
        if (restoredA != state.deckA.controlMode) onSetDeckControlMode(MixerDeckId.DECK_A, restoredA)
        if (restoredB != state.deckB.controlMode) onSetDeckControlMode(MixerDeckId.DECK_B, restoredB)
        if (restoredCurve != state.crossfaderCurve) onSetCrossfaderCurve(restoredCurve)
        if (savedAutomixOn != state.automixEnabled) onSetAutomixEnabled(savedAutomixOn)
    }

    val handleDeckModeChange: (MixerDeckId, DeckControlMode) -> Unit = { deck, mode ->
        if (deck == MixerDeckId.DECK_A) savedDeckAModeId = mode.id else savedDeckBModeId = mode.id
        onSetDeckControlMode(deck, mode)
    }
    val handleCurveChange: (CrossfaderCurve) -> Unit = { curve ->
        savedCurveId = curve.id
        onSetCrossfaderCurve(curve)
    }
    val handleAutomixChange: (Boolean) -> Unit = { enabled ->
        savedAutomixOn = enabled
        onSetAutomixEnabled(enabled)
    }

    val deckAAccent = MaterialTheme.colorScheme.primary
    val deckBAccent = MaterialTheme.colorScheme.tertiary

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("song_mixer_beta_screen")
    ) {
        val useSideBySide = isLandscape || maxWidth >= 720.dp

        if (useSideBySide) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MixerStatusHeader(
                    state = state,
                    showOnlinePanel = showOnlinePanel,
                    onToggleOnlinePanel = {
                        onRefreshConnectivity()
                        showOnlinePanel = !showOnlinePanel
                    },
                    onBackToStudio = onBackToStudio
                )
                if (showOnlinePanel) {
                    OnlineTrackLoaderCard(
                        state = state,
                        searchQuery = onlineSearchQuery,
                        onSearchQueryChange = { onlineSearchQuery = it },
                        onSearchSubmit = { onSearchOnlineTracks(onlineSearchQuery) },
                        onLoadCandidate = onLoadOnlineCandidate,
                        directUrl = directHttpsUrl,
                        onDirectUrlChange = { directHttpsUrl = it },
                        onLoadDirectUrl = { deck -> onLoadTrackFromUrl(deck, directHttpsUrl) }
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                    ) {
                        MixerDeckCard(
                            deck = state.deckA,
                            accentColor = deckAAccent,
                            onRequestLoadTrack = { onRequestLoadTrack(MixerDeckId.DECK_A) },
                            onTogglePlayPause = { onTogglePlayPause(MixerDeckId.DECK_A) },
                            onSeekMs = { onSeekMs(MixerDeckId.DECK_A, it) },
                            onSetMode = { handleDeckModeChange(MixerDeckId.DECK_A, it) },
                            onSetStemGain = { slot, g -> onSetStemGain(MixerDeckId.DECK_A, slot, g) },
                            onToggleStemMute = { onToggleStemMute(MixerDeckId.DECK_A, it) },
                            onToggleStemSolo = { onToggleStemSolo(MixerDeckId.DECK_A, it) },
                            onSetMuteFxEcho = { onSetMuteFxEchoEnabled(MixerDeckId.DECK_A, it) },
                            onSetEqGain = { slot, g -> onSetClassicEqGain(MixerDeckId.DECK_A, slot, g) },
                            onSetFilter = { onSetFilterPosition(MixerDeckId.DECK_A, it) },
                            onResetFilter = { onResetFilter(MixerDeckId.DECK_A) },
                            onSetTempo = { onSetTempoPercent(MixerDeckId.DECK_A, it) },
                            onResetTempo = { onResetTempo(MixerDeckId.DECK_A) },
                            onSyncBpm = { onSyncDeckBpm(MixerDeckId.DECK_A) },
                            onTriggerCue = { onTriggerHotCue(MixerDeckId.DECK_A, it) },
                            onClearCue = { onClearHotCue(MixerDeckId.DECK_A, it) },
                            onToggleLoop = { onToggleAutoLoop(MixerDeckId.DECK_A, it) }
                        )
                    }

                    Column(
                        modifier = Modifier
                            .width(268.dp)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                    ) {
                        MasterCrossfaderAndAutomixCard(
                            state = state,
                            onSetCrossfader = onSetCrossfader,
                            onSetCurve = handleCurveChange,
                            onSetAutomixEnabled = handleAutomixChange,
                            onTriggerMixNow = onTriggerMixNow,
                            onRequestMixSuggestion = onRequestMixSuggestion,
                            onApplyMixSuggestion = onApplyMixSuggestion
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                    ) {
                        MixerDeckCard(
                            deck = state.deckB,
                            accentColor = deckBAccent,
                            onRequestLoadTrack = { onRequestLoadTrack(MixerDeckId.DECK_B) },
                            onTogglePlayPause = { onTogglePlayPause(MixerDeckId.DECK_B) },
                            onSeekMs = { onSeekMs(MixerDeckId.DECK_B, it) },
                            onSetMode = { handleDeckModeChange(MixerDeckId.DECK_B, it) },
                            onSetStemGain = { slot, g -> onSetStemGain(MixerDeckId.DECK_B, slot, g) },
                            onToggleStemMute = { onToggleStemMute(MixerDeckId.DECK_B, it) },
                            onToggleStemSolo = { onToggleStemSolo(MixerDeckId.DECK_B, it) },
                            onSetMuteFxEcho = { onSetMuteFxEchoEnabled(MixerDeckId.DECK_B, it) },
                            onSetEqGain = { slot, g -> onSetClassicEqGain(MixerDeckId.DECK_B, slot, g) },
                            onSetFilter = { onSetFilterPosition(MixerDeckId.DECK_B, it) },
                            onResetFilter = { onResetFilter(MixerDeckId.DECK_B) },
                            onSetTempo = { onSetTempoPercent(MixerDeckId.DECK_B, it) },
                            onResetTempo = { onResetTempo(MixerDeckId.DECK_B) },
                            onSyncBpm = { onSyncDeckBpm(MixerDeckId.DECK_B) },
                            onTriggerCue = { onTriggerHotCue(MixerDeckId.DECK_B, it) },
                            onClearCue = { onClearHotCue(MixerDeckId.DECK_B, it) },
                            onToggleLoop = { onToggleAutoLoop(MixerDeckId.DECK_B, it) }
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "mixer_header") {
                    MixerStatusHeader(
                        state = state,
                        showOnlinePanel = showOnlinePanel,
                        onToggleOnlinePanel = {
                            onRefreshConnectivity()
                            showOnlinePanel = !showOnlinePanel
                        },
                        onBackToStudio = onBackToStudio
                    )
                }
                if (showOnlinePanel) {
                    item(key = "online_track_loader") {
                        OnlineTrackLoaderCard(
                            state = state,
                            searchQuery = onlineSearchQuery,
                            onSearchQueryChange = { onlineSearchQuery = it },
                            onSearchSubmit = { onSearchOnlineTracks(onlineSearchQuery) },
                            onLoadCandidate = onLoadOnlineCandidate,
                            directUrl = directHttpsUrl,
                            onDirectUrlChange = { directHttpsUrl = it },
                            onLoadDirectUrl = { deck -> onLoadTrackFromUrl(deck, directHttpsUrl) }
                        )
                    }
                }
                item(key = "deck_a") {
                    MixerDeckCard(
                        deck = state.deckA,
                        accentColor = deckAAccent,
                        onRequestLoadTrack = { onRequestLoadTrack(MixerDeckId.DECK_A) },
                        onTogglePlayPause = { onTogglePlayPause(MixerDeckId.DECK_A) },
                        onSeekMs = { onSeekMs(MixerDeckId.DECK_A, it) },
                        onSetMode = { handleDeckModeChange(MixerDeckId.DECK_A, it) },
                        onSetStemGain = { slot, g -> onSetStemGain(MixerDeckId.DECK_A, slot, g) },
                        onToggleStemMute = { onToggleStemMute(MixerDeckId.DECK_A, it) },
                        onToggleStemSolo = { onToggleStemSolo(MixerDeckId.DECK_A, it) },
                        onSetMuteFxEcho = { onSetMuteFxEchoEnabled(MixerDeckId.DECK_A, it) },
                        onSetEqGain = { slot, g -> onSetClassicEqGain(MixerDeckId.DECK_A, slot, g) },
                        onSetFilter = { onSetFilterPosition(MixerDeckId.DECK_A, it) },
                        onResetFilter = { onResetFilter(MixerDeckId.DECK_A) },
                        onSetTempo = { onSetTempoPercent(MixerDeckId.DECK_A, it) },
                        onResetTempo = { onResetTempo(MixerDeckId.DECK_A) },
                        onSyncBpm = { onSyncDeckBpm(MixerDeckId.DECK_A) },
                        onTriggerCue = { onTriggerHotCue(MixerDeckId.DECK_A, it) },
                        onClearCue = { onClearHotCue(MixerDeckId.DECK_A, it) },
                        onToggleLoop = { onToggleAutoLoop(MixerDeckId.DECK_A, it) }
                    )
                }
                item(key = "master_crossfader") {
                    MasterCrossfaderAndAutomixCard(
                        state = state,
                        onSetCrossfader = onSetCrossfader,
                        onSetCurve = handleCurveChange,
                        onSetAutomixEnabled = handleAutomixChange,
                        onTriggerMixNow = onTriggerMixNow,
                        onRequestMixSuggestion = onRequestMixSuggestion,
                        onApplyMixSuggestion = onApplyMixSuggestion
                    )
                }
                item(key = "deck_b") {
                    MixerDeckCard(
                        deck = state.deckB,
                        accentColor = deckBAccent,
                        onRequestLoadTrack = { onRequestLoadTrack(MixerDeckId.DECK_B) },
                        onTogglePlayPause = { onTogglePlayPause(MixerDeckId.DECK_B) },
                        onSeekMs = { onSeekMs(MixerDeckId.DECK_B, it) },
                        onSetMode = { handleDeckModeChange(MixerDeckId.DECK_B, it) },
                        onSetStemGain = { slot, g -> onSetStemGain(MixerDeckId.DECK_B, slot, g) },
                        onToggleStemMute = { onToggleStemMute(MixerDeckId.DECK_B, it) },
                        onToggleStemSolo = { onToggleStemSolo(MixerDeckId.DECK_B, it) },
                        onSetMuteFxEcho = { onSetMuteFxEchoEnabled(MixerDeckId.DECK_B, it) },
                        onSetEqGain = { slot, g -> onSetClassicEqGain(MixerDeckId.DECK_B, slot, g) },
                        onSetFilter = { onSetFilterPosition(MixerDeckId.DECK_B, it) },
                        onResetFilter = { onResetFilter(MixerDeckId.DECK_B) },
                        onSetTempo = { onSetTempoPercent(MixerDeckId.DECK_B, it) },
                        onResetTempo = { onResetTempo(MixerDeckId.DECK_B) },
                        onSyncBpm = { onSyncDeckBpm(MixerDeckId.DECK_B) },
                        onTriggerCue = { onTriggerHotCue(MixerDeckId.DECK_B, it) },
                        onClearCue = { onClearHotCue(MixerDeckId.DECK_B, it) },
                        onToggleLoop = { onToggleAutoLoop(MixerDeckId.DECK_B, it) }
                    )
                }
                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun MixerStatusHeader(
    state: SongMixerBetaState,
    showOnlinePanel: Boolean,
    onToggleOnlinePanel: () -> Unit,
    onBackToStudio: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.5.dp, studioColors.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.mixer_beta_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        color = if (state.isOnlineAvailable) studioColors.liveEmeraldContainer else studioColors.betaVioletContainer,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(
                            0.5.dp,
                            if (state.isOnlineAvailable) studioColors.liveEmerald else studioColors.betaViolet
                        )
                    ) {
                        Text(
                            text = if (state.isOnlineAvailable) "ONLINE 48kHz" else "OFFLINE 48kHz",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (state.isOnlineAvailable) studioColors.liveEmerald else studioColors.betaViolet,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                val sessionInfo = state.statusMessage ?: if (state.audioSessionId > 0) {
                    "DSP Route: AudioTrack Session #${state.audioSessionId}"
                } else {
                    stringResource(R.string.mixer_beta_subtitle)
                }
                Text(
                    text = sessionInfo,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FilterChip(
                selected = showOnlinePanel,
                onClick = onToggleOnlinePanel,
                leadingIcon = {
                    Icon(
                        imageVector = if (state.isOnlineAvailable) Icons.Filled.Cloud else Icons.Filled.CloudOff,
                        contentDescription = stringResource(R.string.cd_mixer_online_toggle),
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = "Online",
                        style = MaterialTheme.typography.labelMedium
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("mixer_online_loader_toggle")
            )
            OutlinedButton(
                onClick = onBackToStudio,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("mixer_back_to_studio_button")
            ) {
                Text("EQ", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun OnlineTrackLoaderCard(
    state: SongMixerBetaState,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onLoadCandidate: (MixerDeckId, OnlineTrackCandidate) -> Unit,
    directUrl: String,
    onDirectUrlChange: (String) -> Unit,
    onLoadDirectUrl: (MixerDeckId) -> Unit
) {
    val studioColors = LocalStudioColors.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.5.dp, studioColors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mixer_online_loader_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.mixer_online_panel_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (state.isOnlineAvailable) "HTTPS Ready" else "Offline Fallback Active",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (state.isOnlineAvailable) studioColors.liveEmerald else studioColors.bypassAmber
                )
            }

            // Online Track Preview Search Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.mixer_online_search_placeholder),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mixer_online_search_input")
                )
                Button(
                    onClick = onSearchSubmit,
                    enabled = !state.onlineSearchLoading && searchQuery.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("mixer_online_search_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = stringResource(R.string.cd_mixer_search_online),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (state.onlineSearchLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                )
            }

            if (state.onlineSearchResults.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.onlineSearchResults.take(5).forEachIndexed { idx, candidate ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(0.5.dp, studioColors.cardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = candidate.title,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${candidate.artist} • 30s HTTPS preview",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                OutlinedButton(
                                    onClick = { onLoadCandidate(MixerDeckId.DECK_A, candidate) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("mixer_online_result_a_$idx")
                                ) {
                                    Text("A", style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(
                                    onClick = { onLoadCandidate(MixerDeckId.DECK_B, candidate) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("mixer_online_result_b_$idx")
                                ) {
                                    Text("B", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

            // Direct HTTPS Audio URL Loader Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = directUrl,
                    onValueChange = onDirectUrlChange,
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.mixer_online_url_placeholder),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mixer_https_url_input")
                )
                OutlinedButton(
                    onClick = { onLoadDirectUrl(MixerDeckId.DECK_A) },
                    enabled = directUrl.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("mixer_https_url_load_a")
                ) {
                    Text("→ A", style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = { onLoadDirectUrl(MixerDeckId.DECK_B) },
                    enabled = directUrl.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("mixer_https_url_load_b")
                ) {
                    Text("→ B", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MixerDeckCard(
    deck: DeckUiState,
    accentColor: Color,
    onRequestLoadTrack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekMs: (Long) -> Unit,
    onSetMode: (DeckControlMode) -> Unit,
    onSetStemGain: (SongMixerBetaEngine.StemSlot, Float) -> Unit,
    onToggleStemMute: (SongMixerBetaEngine.StemSlot) -> Unit,
    onToggleStemSolo: (SongMixerBetaEngine.StemSlot) -> Unit,
    onSetMuteFxEcho: (Boolean) -> Unit,
    onSetEqGain: (SongMixerBetaEngine.EqSlot, Float) -> Unit,
    onSetFilter: (Float) -> Unit,
    onResetFilter: () -> Unit,
    onSetTempo: (Float) -> Unit,
    onResetTempo: () -> Unit,
    onSyncBpm: () -> Unit,
    onTriggerCue: (Int) -> Unit,
    onClearCue: (Int) -> Unit,
    onToggleLoop: (Int) -> Unit
) {
    val studioColors = LocalStudioColors.current
    val tagPrefix = if (deck.deckId == MixerDeckId.DECK_A) "deck_a" else "deck_b"

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.5.dp, if (deck.isPlaying) accentColor else studioColors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Header: Deck badge, Track Title, Monospace BPM, Load Track button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = accentColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.5.dp, accentColor)
                ) {
                    Text(
                        text = deck.deckId.label.uppercase(Locale.US),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = when {
                                deck.isLoading -> "Decoding audio..."
                                deck.isLoaded -> deck.trackTitle
                                else -> stringResource(R.string.mixer_empty_deck_hint)
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (deck.isLoaded && deck.isOnlineSource) {
                            Surface(
                                color = studioColors.liveEmeraldContainer,
                                shape = RoundedCornerShape(4.dp),
                                border = BorderStroke(0.5.dp, studioColors.liveEmerald)
                            ) {
                                Text(
                                    text = "WEB",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = studioColors.liveEmerald,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = String.format(
                            Locale.US,
                            "%.1f BPM (%+.1f%%)",
                            deck.effectiveBpm,
                            deck.tempoPercent
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (deck.isSynced) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedButton(
                    onClick = onRequestLoadTrack,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${tagPrefix}_load_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.FolderOpen,
                        contentDescription = stringResource(R.string.cd_mixer_load_track, deck.deckId.label),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Load", style = MaterialTheme.typography.labelMedium)
                }
            }

            if (deck.isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = accentColor
                )
            }

            // Transport, Timeline & Peak Meter
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onTogglePlayPause,
                    enabled = deck.isLoaded && !deck.isLoading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (deck.isPlaying) studioColors.liveEmerald else accentColor,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("${tagPrefix}_play_pause_button")
                ) {
                    Icon(
                        imageVector = if (deck.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(R.string.cd_mixer_play_pause, deck.deckId.label),
                        modifier = Modifier.size(20.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatClockMs(deck.positionMs),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val remainingMs = (deck.durationMs - deck.positionMs).coerceAtLeast(0L)
                        Text(
                            text = "-${formatClockMs(remainingMs)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (deck.isLoaded && remainingMs in 1L..12_000L) {
                                studioColors.bypassAmber
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    val safeProgress = if (deck.durationMs > 0L) {
                        (deck.positionMs.toFloat() / deck.durationMs.toFloat()).let {
                            if (it.isFinite()) it.coerceIn(0f, 1f) else 0f
                        }
                    } else {
                        0f
                    }
                    Slider(
                        value = safeProgress,
                        onValueChange = { frac ->
                            if (deck.durationMs > 0L && frac.isFinite()) {
                                onSeekMs((frac.coerceIn(0f, 1f) * deck.durationMs).toLong())
                            }
                        },
                        enabled = deck.isLoaded,
                        colors = SliderDefaults.colors(
                            thumbColor = accentColor,
                            activeTrackColor = accentColor,
                            inactiveTrackColor = studioColors.meterTrack
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                            .testTag("${tagPrefix}_scrub_slider")
                    )
                    // Compact Hardware Level Meter
                    val safePeak = if (deck.peakLevel.isFinite()) deck.peakLevel.coerceIn(0f, 1f) else 0f
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(studioColors.meterTrack)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(safePeak)
                                .background(
                                    if (safePeak > 0.90f) MaterialTheme.colorScheme.error
                                    else accentColor
                                )
                        )
                    }
                }
            }

            // Tempo (±16%) + BPM Sync Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "TEMPO",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val safeTempo = if (deck.tempoPercent.isFinite()) {
                    deck.tempoPercent.coerceIn(-16f, 16f)
                } else {
                    0f
                }
                Slider(
                    value = safeTempo,
                    onValueChange = { onSetTempo(it) },
                    valueRange = -16f..16f,
                    colors = SliderDefaults.colors(
                        thumbColor = accentColor,
                        activeTrackColor = accentColor,
                        inactiveTrackColor = studioColors.meterTrack
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(30.dp)
                        .testTag("${tagPrefix}_tempo_slider")
                )
                FilterChip(
                    selected = abs(safeTempo) < 0.1f,
                    onClick = onResetTempo,
                    label = {
                        Text(
                            text = "0%",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    },
                    modifier = Modifier.testTag("${tagPrefix}_tempo_reset_chip")
                )
                FilterChip(
                    selected = deck.isSynced,
                    onClick = onSyncBpm,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Sync,
                            contentDescription = stringResource(R.string.cd_mixer_sync_bpm, deck.deckId.label),
                            modifier = Modifier.size(14.dp)
                        )
                    },
                    label = {
                        Text(
                            text = "SYNC",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = studioColors.liveEmeraldContainer,
                        selectedLabelColor = studioColors.liveEmerald,
                        selectedLeadingIconColor = studioColors.liveEmerald
                    ),
                    modifier = Modifier.testTag("${tagPrefix}_sync_button")
                )
            }

            HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

            // Mode Toggle: 3-Stem Isolator vs Classic 3-Band DJ EQ (+ Mute FX toggle)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DeckControlMode.entries.forEach { mode ->
                        FilterChip(
                            selected = deck.controlMode == mode,
                            onClick = { onSetMode(mode) },
                            label = {
                                Text(
                                    text = if (mode == DeckControlMode.STEMS) "3-Stem AI" else "3-Band EQ",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            modifier = Modifier.testTag("${tagPrefix}_mode_${mode.id}")
                        )
                    }
                }
                if (deck.controlMode == DeckControlMode.STEMS) {
                    FilterChip(
                        selected = deck.muteFxEchoEnabled,
                        onClick = { onSetMuteFxEcho(!deck.muteFxEchoEnabled) },
                        label = {
                            Text(
                                text = "Mute FX",
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        modifier = Modifier.testTag("${tagPrefix}_mute_fx_chip")
                    )
                }
            }

            // 3-Stem Neural-Mix Faders OR Classic 3-Band EQ Faders
            if (deck.controlMode == DeckControlMode.STEMS) {
                StemFaderRow(
                    label = "DRUMS",
                    gain = deck.drumsGain,
                    muted = deck.drumsMuted,
                    solo = deck.drumsSolo,
                    accentColor = accentColor,
                    tagBase = "${tagPrefix}_stem_drums",
                    onGainChange = { onSetStemGain(SongMixerBetaEngine.StemSlot.DRUMS, it) },
                    onToggleMute = { onToggleStemMute(SongMixerBetaEngine.StemSlot.DRUMS) },
                    onToggleSolo = { onToggleStemSolo(SongMixerBetaEngine.StemSlot.DRUMS) }
                )
                StemFaderRow(
                    label = "HARM",
                    gain = deck.harmonicsGain,
                    muted = deck.harmonicsMuted,
                    solo = deck.harmonicsSolo,
                    accentColor = accentColor,
                    tagBase = "${tagPrefix}_stem_harmonics",
                    onGainChange = { onSetStemGain(SongMixerBetaEngine.StemSlot.HARMONICS, it) },
                    onToggleMute = { onToggleStemMute(SongMixerBetaEngine.StemSlot.HARMONICS) },
                    onToggleSolo = { onToggleStemSolo(SongMixerBetaEngine.StemSlot.HARMONICS) }
                )
                StemFaderRow(
                    label = "VOCAL",
                    gain = deck.vocalsGain,
                    muted = deck.vocalsMuted,
                    solo = deck.vocalsSolo,
                    accentColor = accentColor,
                    tagBase = "${tagPrefix}_stem_vocals",
                    onGainChange = { onSetStemGain(SongMixerBetaEngine.StemSlot.VOCALS, it) },
                    onToggleMute = { onToggleStemMute(SongMixerBetaEngine.StemSlot.VOCALS) },
                    onToggleSolo = { onToggleStemSolo(SongMixerBetaEngine.StemSlot.VOCALS) }
                )
            } else {
                ClassicEqFaderRow(
                    label = "LOW",
                    gain = deck.eqLowGain,
                    accentColor = accentColor,
                    tagBase = "${tagPrefix}_eq_low",
                    onGainChange = { onSetEqGain(SongMixerBetaEngine.EqSlot.LOW, it) }
                )
                ClassicEqFaderRow(
                    label = "MID",
                    gain = deck.eqMidGain,
                    accentColor = accentColor,
                    tagBase = "${tagPrefix}_eq_mid",
                    onGainChange = { onSetEqGain(SongMixerBetaEngine.EqSlot.MID, it) }
                )
                ClassicEqFaderRow(
                    label = "HIGH",
                    gain = deck.eqHighGain,
                    accentColor = accentColor,
                    tagBase = "${tagPrefix}_eq_high",
                    onGainChange = { onSetEqGain(SongMixerBetaEngine.EqSlot.HIGH, it) }
                )
            }

            // Dual-Mode Resonant Filter Sweep (Left = LPF, Center = OFF, Right = HPF)
            val safeFilter = if (deck.filterPosition.isFinite()) deck.filterPosition.coerceIn(-1f, 1f) else 0f
            val filterReadout = when {
                safeFilter < -SongMixerBetaEngine.FILTER_DEADZONE -> "LPF ${(-safeFilter * 100f).roundToInt()}%"
                safeFilter > SongMixerBetaEngine.FILTER_DEADZONE -> "HPF ${(safeFilter * 100f).roundToInt()}%"
                else -> "OFF"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "FILTER",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(46.dp)
                )
                Slider(
                    value = safeFilter,
                    onValueChange = { onSetFilter(it) },
                    valueRange = -1f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = if (abs(safeFilter) > SongMixerBetaEngine.FILTER_DEADZONE) studioColors.bypassAmber else accentColor,
                        activeTrackColor = studioColors.bypassAmber,
                        inactiveTrackColor = studioColors.meterTrack
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(30.dp)
                        .testTag("${tagPrefix}_filter_slider")
                )
                FilterChip(
                    selected = abs(safeFilter) > SongMixerBetaEngine.FILTER_DEADZONE,
                    onClick = onResetFilter,
                    label = {
                        Text(
                            text = filterReadout,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    },
                    modifier = Modifier.testTag("${tagPrefix}_filter_reset_chip")
                )
            }

            HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

            // 4 Hot Cue Pads (tap to set/jump, long-press to clear)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (slot in 0 until 4) {
                    val cueMs = deck.hotCuesMs.getOrNull(slot)
                    val isSet = cueMs != null
                    Surface(
                        color = if (isSet) accentColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(0.5.dp, if (isSet) accentColor else studioColors.cardBorder),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .combinedClickable(
                                enabled = deck.isLoaded,
                                onClick = { onTriggerCue(slot) },
                                onLongClick = { onClearCue(slot) }
                            )
                            .testTag("${tagPrefix}_hot_cue_${slot + 1}")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "CUE ${slot + 1}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = if (isSet) accentColor else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (cueMs != null) formatClockMs(cueMs) else "SET",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // Auto-Loop Chips (1, 2, 4, 8 beats)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Loop,
                    contentDescription = stringResource(R.string.cd_mixer_loop, deck.deckId.label),
                    tint = if (deck.activeLoopBeats != null) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "LOOP",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                listOf(1, 2, 4, 8).forEach { beats ->
                    val selected = deck.activeLoopBeats == beats
                    FilterChip(
                        selected = selected,
                        onClick = { onToggleLoop(beats) },
                        enabled = deck.isLoaded,
                        label = {
                            Text(
                                text = "${beats}B",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = studioColors.liveEmeraldContainer,
                            selectedLabelColor = studioColors.liveEmerald
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("${tagPrefix}_loop_${beats}")
                    )
                }
            }
        }
    }
}

@Composable
private fun StemFaderRow(
    label: String,
    gain: Float,
    muted: Boolean,
    solo: Boolean,
    accentColor: Color,
    tagBase: String,
    onGainChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    val safeGain = if (gain.isFinite()) gain.coerceIn(0f, SongMixerBetaEngine.MAX_STEM_GAIN) else 1f
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(46.dp)
        )
        Slider(
            value = safeGain,
            onValueChange = onGainChange,
            valueRange = 0f..SongMixerBetaEngine.MAX_STEM_GAIN,
            colors = SliderDefaults.colors(
                thumbColor = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else accentColor,
                activeTrackColor = if (muted) studioColors.meterTrack else accentColor,
                inactiveTrackColor = studioColors.meterTrack
            ),
            modifier = Modifier
                .weight(1f)
                .height(28.dp)
                .testTag("${tagBase}_slider")
        )
        Text(
            text = String.format(Locale.US, "%.1fx", safeGain),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(34.dp)
        )
        Surface(
            color = if (muted) MaterialTheme.colorScheme.error.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(0.5.dp, if (muted) MaterialTheme.colorScheme.error else studioColors.cardBorder),
            onClick = onToggleMute,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("${tagBase}_mute")
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "M",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (muted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
            }
        }
        Surface(
            color = if (solo) studioColors.bypassAmberContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(0.5.dp, if (solo) studioColors.bypassAmber else studioColors.cardBorder),
            onClick = onToggleSolo,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("${tagBase}_solo")
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "S",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (solo) studioColors.bypassAmber else MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun ClassicEqFaderRow(
    label: String,
    gain: Float,
    accentColor: Color,
    tagBase: String,
    onGainChange: (Float) -> Unit
) {
    val studioColors = LocalStudioColors.current
    val safeGain = if (gain.isFinite()) gain.coerceIn(0f, SongMixerBetaEngine.MAX_STEM_GAIN) else 1f
    val killed = safeGain < 0.02f
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(46.dp)
        )
        Slider(
            value = safeGain,
            onValueChange = onGainChange,
            valueRange = 0f..SongMixerBetaEngine.MAX_STEM_GAIN,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = studioColors.meterTrack
            ),
            modifier = Modifier
                .weight(1f)
                .height(28.dp)
                .testTag("${tagBase}_slider")
        )
        Surface(
            color = if (killed) MaterialTheme.colorScheme.error.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(0.5.dp, if (killed) MaterialTheme.colorScheme.error else studioColors.cardBorder),
            onClick = { onGainChange(if (killed) 1.0f else 0.0f) },
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("${tagBase}_kill")
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (killed) "ON" else "KILL",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (killed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun MasterCrossfaderAndAutomixCard(
    state: SongMixerBetaState,
    onSetCrossfader: (Float) -> Unit,
    onSetCurve: (CrossfaderCurve) -> Unit,
    onSetAutomixEnabled: (Boolean) -> Unit,
    onTriggerMixNow: () -> Unit,
    onRequestMixSuggestion: () -> Unit,
    onApplyMixSuggestion: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    val safeCf = if (state.crossfader.isFinite()) state.crossfader.coerceIn(-1f, 1f) else 0f
    val safeMasterPeak = if (state.masterPeakLevel.isFinite()) state.masterPeakLevel.coerceIn(0f, 1f) else 0f

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            0.5.dp,
            if (state.isAutomixing) studioColors.liveEmerald else studioColors.cardBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("master_crossfader_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "MASTER CROSSFADER",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = when {
                        safeCf < -0.15f -> "A ${((-safeCf) * 100f).roundToInt()}%"
                        safeCf > 0.15f -> "B ${(safeCf * 100f).roundToInt()}%"
                        else -> "CENTER"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Master Peak Bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(studioColors.meterTrack)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(safeMasterPeak)
                        .background(
                            if (safeMasterPeak > 0.90f) MaterialTheme.colorScheme.error
                            else studioColors.liveEmerald
                        )
                )
            }

            // Crossfader Slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "A",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.primary
                )
                Slider(
                    value = safeCf,
                    onValueChange = onSetCrossfader,
                    valueRange = -1f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.onSurface,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("master_crossfader_slider")
                )
                Text(
                    text = "B",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            // Curve Selector (Smooth / Fast Cut / Bass-Swap)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CrossfaderCurve.entries.forEach { curve ->
                    FilterChip(
                        selected = state.crossfaderCurve == curve,
                        onClick = { onSetCurve(curve) },
                        label = {
                            Text(
                                text = curve.label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("crossfader_curve_${curve.id}")
                    )
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

            // Automix AI (Beta) Switch + Mix Now Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = stringResource(R.string.cd_mixer_automix_ai),
                        tint = if (state.automixEnabled) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "Automix AI (Beta)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "8s bass-swap at final 12s outro",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Switch(
                    checked = state.automixEnabled,
                    onCheckedChange = onSetAutomixEnabled,
                    modifier = Modifier.testTag("automix_ai_switch")
                )
            }

            if (state.isAutomixing) {
                val safeProgress = if (state.automixProgress.isFinite()) {
                    state.automixProgress.coerceIn(0f, 1f)
                } else {
                    0f
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Mixing to ${state.automixTargetDeck?.label ?: "Next Deck"} (${(safeProgress * 100f).roundToInt()}%)",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = studioColors.liveEmerald
                    )
                    LinearProgressIndicator(
                        progress = { safeProgress },
                        color = studioColors.liveEmerald,
                        trackColor = studioColors.meterTrack,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                    )
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

            // Mix Helper (Cloud-Assisted with Automatic Local Offline Fallback)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.mixer_helper_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (state.isOnlineAvailable) {
                            "Online BPM + stem swap advice"
                        } else {
                            "Local offline beat & curve fallback"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = onRequestMixSuggestion,
                    enabled = !state.mixSuggestionLoading,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mixer_suggest_mix_button")
                ) {
                    Text(
                        text = if (state.mixSuggestionLoading) "Analyzing..." else "Suggest",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            if (state.mixSuggestionLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                )
            }

            state.activeMixSuggestion?.let { suggestion ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(0.5.dp, studioColors.cardBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mixer_suggestion_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = suggestion.sourceLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = if (suggestion.isOnlineEnriched) studioColors.liveEmerald else studioColors.betaViolet
                            )
                            Text(
                                text = "${suggestion.bpmCompatibilityScore}% match • ${suggestion.recommendedCurve.label} (${suggestion.recommendedTransitionSec}s)",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text(
                            text = suggestion.stemTransitionHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = onApplyMixSuggestion,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("mixer_apply_suggestion_button")
                        ) {
                            Text(
                                text = "Apply ${suggestion.recommendedCurve.label} (${suggestion.recommendedTransitionSec}s) & Sync BPM",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }

            val canMixNow = (state.deckA.isLoaded && state.deckB.isLoaded)
            val transitionSec = state.activeMixSuggestion?.recommendedTransitionSec ?: 8
            Button(
                onClick = onTriggerMixNow,
                enabled = canMixNow,
                colors = ButtonDefaults.buttonColors(
                    containerColor = studioColors.liveEmerald,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("automix_mix_now_button")
            ) {
                Text(
                    text = if (state.isAutomixing) "Mixing..." else "Mix Now (${transitionSec}s ${state.crossfaderCurve.label})",
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

private fun formatClockMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
