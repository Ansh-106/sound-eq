package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.YouTubeAudioTrack
import com.example.dsp.SongMixerBetaEngine
import com.example.model.BeatFxDivision
import com.example.model.CrossfaderCurve
import com.example.model.DeckBeatFxType
import com.example.model.DeckControlMode
import com.example.model.DeckUiState
import com.example.model.HybridMixerMode
import com.example.model.LiveStemFocus
import com.example.model.MixerDeckId
import com.example.model.RemixQuickAction
import com.example.model.RemixSuggestionPlan
import com.example.model.SongMixerBetaState
import com.example.model.YouTubeSearchTab
import com.example.ui.components.DeckTurntableDisc
import com.example.ui.components.MixerAiCopilotOverlay
import com.example.ui.components.YouTubeSearchModalOverlay
import com.example.ui.theme.LocalStudioColors
import com.example.viewmodel.SongMixerBetaViewModel
import java.util.Locale
import kotlin.math.abs

/**
 * Fullscreen Auto-Landscape 50/50 Hybrid "Song Mixer (Beta)" DJ Console inspired by djay Pro.
 *
 * - **Slim Top Strip:** Compact Back/Exit button (top-left), `LIVE FX` | `DUAL DECK` switcher,
 *   and compact YouTube Audio search button launching a modal overlay (never pushes decks off screen).
 * - **Fixed 50/50 Dual-Deck Split (Zero Vertical Scrolling):**
 *   - Left Half (Deck 1): Large animated [DeckTurntableDisc] on left + mirrored channel strip on right.
 *   - Right Half (Deck 2): Mirrored channel strip on left + equally large [DeckTurntableDisc] on right.
 * - **Bottom Anchor:** Master Crossfader (`Deck 1 <-> Deck 2`), Curve selector (`Smooth` / `Cut` / `Bass-Swap`),
 *   Automix AI switch, and Mix Now button.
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
    onScrubRelativeMs: (MixerDeckId, Long) -> Unit = { _, _ -> },
    onNudgePitchBend: (MixerDeckId, Float) -> Unit = { _, _ -> },
    onSetVinylBrake: (MixerDeckId, Boolean) -> Unit = { _, _ -> },
    onSetHybridMode: (HybridMixerMode) -> Unit = {},
    onSetLiveFilterSweep: (Float) -> Unit = {},
    onResetLiveFilterSweep: () -> Unit = {},
    onToggleLiveKillLow: () -> Unit = {},
    onToggleLiveKillMid: () -> Unit = {},
    onToggleLiveKillHigh: () -> Unit = {},
    onSetLiveMomentaryKillLow: (Boolean) -> Unit = {},
    onSetLiveMomentaryKillMid: (Boolean) -> Unit = {},
    onSetLiveMomentaryKillHigh: (Boolean) -> Unit = {},
    onSelectLiveStemFocus: (LiveStemFocus) -> Unit = {},
    onResetLiveDjFx: () -> Unit = {},
    onUpdateYouTubeQuery: (String) -> Unit = {},
    onSearchYouTube: (String) -> Unit = {},
    onClearYouTubeSearch: () -> Unit = {},
    onLoadYouTubeTrack: (MixerDeckId, YouTubeAudioTrack, () -> Unit) -> Unit = { _, _, _ -> },
    onSetNeuralStemsEnabled: (Boolean) -> Unit = {},
    onSetPreferHqMdxModel: ((Boolean) -> Unit)? = null,
    onClearNeuralAiModel: () -> Unit = {},
    onYouTubeSearchOpened: (() -> Unit)? = null,
    onYouTubeSearchClosed: (() -> Unit)? = null,
    onSelectYouTubeTab: ((YouTubeSearchTab) -> Unit)? = null,
    onToggleSaveYouTubeTrack: ((YouTubeAudioTrack) -> Unit)? = null,
    onTogglePreviewYouTubeTrack: ((YouTubeAudioTrack) -> Unit)? = null,
    onToggleYouTubePreviewPlayPause: (() -> Unit)? = null,
    onToggleAiFullAccess: ((Boolean) -> Unit)? = null,
    onToggleAiDj: ((Boolean) -> Unit)? = null,
    onSetCopilotExpanded: ((Boolean) -> Unit)? = null,
    onToggleCopilotChat: (() -> Unit)? = null,
    onApplyCopilotQuickAction: ((RemixQuickAction) -> Unit)? = null,
    onApplyCopilotPlan: ((RemixSuggestionPlan) -> Unit)? = null,
    onSendCopilotChatMessage: ((String) -> Unit)? = null,
    onCalibrateAiWeights: (() -> Unit)? = null,
    onResetAiWeights: (() -> Unit)? = null,
    onSaveByokConfig: ((String, String, String, String) -> Unit)? = null,
    onClearByokConfig: (() -> Unit)? = null,
    onSetDeckBeatFxType: ((MixerDeckId, DeckBeatFxType) -> Unit)? = null,
    onSetDeckBeatFxWet: ((MixerDeckId, Float) -> Unit)? = null,
    onSetDeckBeatFxDivision: ((MixerDeckId, BeatFxDivision) -> Unit)? = null,
    onSetDeckSlipMode: ((MixerDeckId, Boolean) -> Unit)? = null,
    onSetMasterStereoWidth: ((Float) -> Unit)? = null,
    onSetMasterClubBoost: ((Float) -> Unit)? = null
) {
    // Preserve hybrid mode, deck mode & curve toggles across configuration changes via rememberSaveable
    var savedHybridModeId by rememberSaveable { mutableStateOf(state.mode.id) }
    var savedDeckAModeId by rememberSaveable { mutableStateOf(state.deckA.controlMode.id) }
    var savedDeckBModeId by rememberSaveable { mutableStateOf(state.deckB.controlMode.id) }
    var savedCurveId by rememberSaveable { mutableStateOf(state.crossfaderCurve.id) }
    var savedAutomixOn by rememberSaveable { mutableStateOf(state.automixEnabled) }
    var showYouTubeOverlay by rememberSaveable { mutableStateOf(false) }

    var hasRestoredSaveableState by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val restoredMode = HybridMixerMode.fromId(savedHybridModeId)
        val restoredA = DeckControlMode.fromId(savedDeckAModeId)
        val restoredB = DeckControlMode.fromId(savedDeckBModeId)
        val restoredCurve = CrossfaderCurve.fromId(savedCurveId)
        if (restoredMode != state.mode) onSetHybridMode(restoredMode)
        if (restoredA != state.deckA.controlMode) onSetDeckControlMode(MixerDeckId.DECK_A, restoredA)
        if (restoredB != state.deckB.controlMode) onSetDeckControlMode(MixerDeckId.DECK_B, restoredB)
        if (restoredCurve != state.crossfaderCurve) onSetCrossfaderCurve(restoredCurve)
        if (savedAutomixOn != state.automixEnabled) onSetAutomixEnabled(savedAutomixOn)
        hasRestoredSaveableState = true
    }

    LaunchedEffect(
        hasRestoredSaveableState,
        state.mode,
        state.deckA.controlMode,
        state.deckB.controlMode,
        state.crossfaderCurve,
        state.automixEnabled
    ) {
        if (hasRestoredSaveableState) {
            savedHybridModeId = state.mode.id
            savedDeckAModeId = state.deckA.controlMode.id
            savedDeckBModeId = state.deckB.controlMode.id
            savedCurveId = state.crossfaderCurve.id
            savedAutomixOn = state.automixEnabled
        }
    }

    val latestState by rememberUpdatedState(state)
    val latestOnSetHybridMode by rememberUpdatedState(onSetHybridMode)
    val latestOnSetDeckControlMode by rememberUpdatedState(onSetDeckControlMode)
    val latestOnSetCrossfaderCurve by rememberUpdatedState(onSetCrossfaderCurve)
    val latestOnSetAutomixEnabled by rememberUpdatedState(onSetAutomixEnabled)
    val latestOnSetNeuralStemsEnabled by rememberUpdatedState(onSetNeuralStemsEnabled)
    val latestOnRequestLoadTrack by rememberUpdatedState(onRequestLoadTrack)
    val latestOnTogglePlayPause by rememberUpdatedState(onTogglePlayPause)
    val latestOnScrubRelativeMs by rememberUpdatedState(onScrubRelativeMs)
    val latestOnNudgePitchBend by rememberUpdatedState(onNudgePitchBend)
    val latestOnSetVinylBrake by rememberUpdatedState(onSetVinylBrake)
    val latestOnSetStemGain by rememberUpdatedState(onSetStemGain)
    val latestOnToggleStemMute by rememberUpdatedState(onToggleStemMute)
    val latestOnToggleStemSolo by rememberUpdatedState(onToggleStemSolo)
    val latestOnSetMuteFxEchoEnabled by rememberUpdatedState(onSetMuteFxEchoEnabled)
    val latestOnSetClassicEqGain by rememberUpdatedState(onSetClassicEqGain)
    val latestOnSetFilterPosition by rememberUpdatedState(onSetFilterPosition)
    val latestOnResetFilter by rememberUpdatedState(onResetFilter)
    val latestOnSetTempoPercent by rememberUpdatedState(onSetTempoPercent)
    val latestOnResetTempo by rememberUpdatedState(onResetTempo)
    val latestOnSyncDeckBpm by rememberUpdatedState(onSyncDeckBpm)
    val latestOnTriggerHotCue by rememberUpdatedState(onTriggerHotCue)
    val latestOnClearHotCue by rememberUpdatedState(onClearHotCue)
    val latestOnToggleAutoLoop by rememberUpdatedState(onToggleAutoLoop)

    // Strip fast-ticking telemetry (positionMs, peakLevel, masterPeakLevel) so 10 Hz updates
    // invalidate only the leaf Canvas in DeckTurntableDisc and never recompose outer console rows.
    val staticDeckA = remember(state.deckA.copy(positionMs = 0L, peakLevel = 0f)) {
        state.deckA.copy(positionMs = 0L, peakLevel = 0f)
    }
    val staticDeckB = remember(state.deckB.copy(positionMs = 0L, peakLevel = 0f)) {
        state.deckB.copy(positionMs = 0L, peakLevel = 0f)
    }
    val staticState = remember(
        state.copy(deckA = staticDeckA, deckB = staticDeckB, masterPeakLevel = 0f)
    ) {
        state.copy(deckA = staticDeckA, deckB = staticDeckB, masterPeakLevel = 0f)
    }

    val handleModeChange: (HybridMixerMode) -> Unit = remember {
        { nextMode ->
            savedHybridModeId = nextMode.id
            latestOnSetHybridMode(nextMode)
        }
    }
    val handleDeckModeChange: (MixerDeckId, DeckControlMode) -> Unit = remember {
        { deck, mode ->
            if (deck == MixerDeckId.DECK_A) savedDeckAModeId = mode.id else savedDeckBModeId = mode.id
            latestOnSetDeckControlMode(deck, mode)
        }
    }
    val handleCurveChange: (CrossfaderCurve) -> Unit = remember {
        { curve ->
            savedCurveId = curve.id
            latestOnSetCrossfaderCurve(curve)
        }
    }
    val handleAutomixChange: (Boolean) -> Unit = remember {
        { enabled ->
            savedAutomixOn = enabled
            latestOnSetAutomixEnabled(enabled)
        }
    }
    val handleToggleNeuralStems: () -> Unit = remember {
        { latestOnSetNeuralStemsEnabled(!latestState.neuralStemsEnabled) }
    }
    val latestOnSetPreferHqMdxModel by rememberUpdatedState(onSetPreferHqMdxModel)
    val latestOnSetDeckBeatFxType by rememberUpdatedState(onSetDeckBeatFxType)
    val latestOnSetDeckBeatFxWet by rememberUpdatedState(onSetDeckBeatFxWet)
    val latestOnSetDeckBeatFxDivision by rememberUpdatedState(onSetDeckBeatFxDivision)
    val latestOnSetDeckSlipMode by rememberUpdatedState(onSetDeckSlipMode)
    val latestOnSetMasterStereoWidth by rememberUpdatedState(onSetMasterStereoWidth)
    val latestOnSetMasterClubBoost by rememberUpdatedState(onSetMasterClubBoost)
    val handleTogglePreferHqMdx: () -> Unit = remember {
        {
            val next = !latestState.preferHqMdxModel
            val cb = latestOnSetPreferHqMdxModel
            if (cb != null) {
                cb(next)
            } else {
                SongMixerBetaViewModel.activeInstance?.setPreferHqMdxModel(next)
            }
        }
    }
    val handleSetDeckBeatFxType: (MixerDeckId, DeckBeatFxType) -> Unit = remember {
        { deck, type ->
            val cb = latestOnSetDeckBeatFxType
            if (cb != null) cb(deck, type) else SongMixerBetaViewModel.activeInstance?.setDeckBeatFxType(deck, type)
        }
    }
    val handleCycleDeckBeatFxDivision: (MixerDeckId) -> Unit = remember {
        { deck ->
            val current = if (deck == MixerDeckId.DECK_A) latestState.deckA.beatFxDivision else latestState.deckB.beatFxDivision
            val next = when (current) {
                BeatFxDivision.QUARTER -> BeatFxDivision.HALF
                BeatFxDivision.HALF -> BeatFxDivision.THREE_QUARTER
                BeatFxDivision.THREE_QUARTER -> BeatFxDivision.ONE_BEAT
                BeatFxDivision.ONE_BEAT -> BeatFxDivision.QUARTER
            }
            val cb = latestOnSetDeckBeatFxDivision
            if (cb != null) cb(deck, next) else SongMixerBetaViewModel.activeInstance?.setDeckBeatFxDivision(deck, next)
        }
    }
    val handleCycleDeckBeatFxWet: (MixerDeckId) -> Unit = remember {
        { deck ->
            val current = if (deck == MixerDeckId.DECK_A) latestState.deckA.beatFxWet else latestState.deckB.beatFxWet
            val next = when {
                current < 0.45f -> 0.55f
                current < 0.70f -> 0.80f
                else -> 0.35f
            }
            val cb = latestOnSetDeckBeatFxWet
            if (cb != null) cb(deck, next) else SongMixerBetaViewModel.activeInstance?.setDeckBeatFxWet(deck, next)
        }
    }
    val handleToggleDeckSlipMode: (MixerDeckId) -> Unit = remember {
        { deck ->
            val current = if (deck == MixerDeckId.DECK_A) latestState.deckA.slipModeEnabled else latestState.deckB.slipModeEnabled
            val cb = latestOnSetDeckSlipMode
            if (cb != null) cb(deck, !current) else SongMixerBetaViewModel.activeInstance?.setDeckSlipMode(deck, !current)
        }
    }
    val handleCycleMasterStereoWidth: () -> Unit = remember {
        {
            val cur = latestState.masterStereoWidth
            val next = when {
                cur < 0.95f -> 1.00f
                cur < 1.15f -> 1.25f
                cur < 1.35f -> 1.45f
                else -> 0.85f
            }
            val cb = latestOnSetMasterStereoWidth
            if (cb != null) cb(next) else SongMixerBetaViewModel.activeInstance?.setMasterStereoWidth(next)
        }
    }
    val handleCycleMasterClubBoost: () -> Unit = remember {
        {
            val cur = latestState.masterClubBoost
            val next = when {
                cur < 0.25f -> 0.50f
                cur < 0.70f -> 0.85f
                else -> 0.0f
            }
            val cb = latestOnSetMasterClubBoost
            if (cb != null) cb(next) else SongMixerBetaViewModel.activeInstance?.setMasterClubBoost(next)
        }
    }
    val handleOpenYouTubeOverlay: () -> Unit = remember {
        { showYouTubeOverlay = true }
    }

    val deckAProgressProvider: () -> Float = remember {
        {
            val d = latestState.deckA
            if (d.durationMs > 0L) (d.positionMs.toFloat() / d.durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        }
    }
    val deckAPeakProvider: () -> Float = remember { { latestState.deckA.peakLevel } }
    val deckBProgressProvider: () -> Float = remember {
        {
            val d = latestState.deckB
            if (d.durationMs > 0L) (d.positionMs.toFloat() / d.durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        }
    }
    val deckBPeakProvider: () -> Float = remember { { latestState.deckB.peakLevel } }

    val deckAActions = remember {
        DeckConsoleActions(
            onRequestLocalLoad = { latestOnRequestLoadTrack(MixerDeckId.DECK_A) },
            onRequestOnlineLoad = { showYouTubeOverlay = true },
            onTogglePlayPause = { latestOnTogglePlayPause(MixerDeckId.DECK_A) },
            onScrubRelativeMs = { latestOnScrubRelativeMs(MixerDeckId.DECK_A, it) },
            onNudgePitchBend = { latestOnNudgePitchBend(MixerDeckId.DECK_A, it) },
            onSetVinylBrake = { latestOnSetVinylBrake(MixerDeckId.DECK_A, it) },
            onSetMode = { handleDeckModeChange(MixerDeckId.DECK_A, it) },
            onSetStemGain = { slot, g -> latestOnSetStemGain(MixerDeckId.DECK_A, slot, g) },
            onToggleStemMute = { latestOnToggleStemMute(MixerDeckId.DECK_A, it) },
            onToggleStemSolo = { latestOnToggleStemSolo(MixerDeckId.DECK_A, it) },
            onSetMuteFxEcho = { latestOnSetMuteFxEchoEnabled(MixerDeckId.DECK_A, it) },
            onSetEqGain = { slot, g -> latestOnSetClassicEqGain(MixerDeckId.DECK_A, slot, g) },
            onSetFilter = { latestOnSetFilterPosition(MixerDeckId.DECK_A, it) },
            onResetFilter = { latestOnResetFilter(MixerDeckId.DECK_A) },
            onSetTempo = { latestOnSetTempoPercent(MixerDeckId.DECK_A, it) },
            onResetTempo = { latestOnResetTempo(MixerDeckId.DECK_A) },
            onSyncBpm = { latestOnSyncDeckBpm(MixerDeckId.DECK_A) },
            onTriggerCue = { latestOnTriggerHotCue(MixerDeckId.DECK_A, it) },
            onClearCue = { latestOnClearHotCue(MixerDeckId.DECK_A, it) },
            onToggleLoop = { latestOnToggleAutoLoop(MixerDeckId.DECK_A, it) },
            onSetBeatFxType = { handleSetDeckBeatFxType(MixerDeckId.DECK_A, it) },
            onCycleBeatFxDivision = { handleCycleDeckBeatFxDivision(MixerDeckId.DECK_A) },
            onCycleBeatFxWet = { handleCycleDeckBeatFxWet(MixerDeckId.DECK_A) },
            onToggleSlipMode = { handleToggleDeckSlipMode(MixerDeckId.DECK_A) }
        )
    }
    val deckBActions = remember {
        DeckConsoleActions(
            onRequestLocalLoad = { latestOnRequestLoadTrack(MixerDeckId.DECK_B) },
            onRequestOnlineLoad = { showYouTubeOverlay = true },
            onTogglePlayPause = { latestOnTogglePlayPause(MixerDeckId.DECK_B) },
            onScrubRelativeMs = { latestOnScrubRelativeMs(MixerDeckId.DECK_B, it) },
            onNudgePitchBend = { latestOnNudgePitchBend(MixerDeckId.DECK_B, it) },
            onSetVinylBrake = { latestOnSetVinylBrake(MixerDeckId.DECK_B, it) },
            onSetMode = { handleDeckModeChange(MixerDeckId.DECK_B, it) },
            onSetStemGain = { slot, g -> latestOnSetStemGain(MixerDeckId.DECK_B, slot, g) },
            onToggleStemMute = { latestOnToggleStemMute(MixerDeckId.DECK_B, it) },
            onToggleStemSolo = { latestOnToggleStemSolo(MixerDeckId.DECK_B, it) },
            onSetMuteFxEcho = { latestOnSetMuteFxEchoEnabled(MixerDeckId.DECK_B, it) },
            onSetEqGain = { slot, g -> latestOnSetClassicEqGain(MixerDeckId.DECK_B, slot, g) },
            onSetFilter = { latestOnSetFilterPosition(MixerDeckId.DECK_B, it) },
            onResetFilter = { latestOnResetFilter(MixerDeckId.DECK_B) },
            onSetTempo = { latestOnSetTempoPercent(MixerDeckId.DECK_B, it) },
            onResetTempo = { latestOnResetTempo(MixerDeckId.DECK_B) },
            onSyncBpm = { latestOnSyncDeckBpm(MixerDeckId.DECK_B) },
            onTriggerCue = { latestOnTriggerHotCue(MixerDeckId.DECK_B, it) },
            onClearCue = { latestOnClearHotCue(MixerDeckId.DECK_B, it) },
            onToggleLoop = { latestOnToggleAutoLoop(MixerDeckId.DECK_B, it) },
            onSetBeatFxType = { handleSetDeckBeatFxType(MixerDeckId.DECK_B, it) },
            onCycleBeatFxDivision = { handleCycleDeckBeatFxDivision(MixerDeckId.DECK_B) },
            onCycleBeatFxWet = { handleCycleDeckBeatFxWet(MixerDeckId.DECK_B) },
            onToggleSlipMode = { handleToggleDeckSlipMode(MixerDeckId.DECK_B) }
        )
    }

    val studioColors = LocalStudioColors.current
    val deck1Accent = MaterialTheme.colorScheme.primary
    val deck2Accent = MaterialTheme.colorScheme.tertiary

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("song_mixer_beta_screen")
    ) {
        val isCompactWidth = maxWidth < 560.dp
        val isUltraNarrow = maxWidth < 400.dp
        val useSideBySideLiveFx = maxWidth >= 560.dp && maxHeight >= 300.dp
        val useSideBySideDecks = maxWidth >= 560.dp && maxWidth >= maxHeight * 1.05f && maxHeight >= 300.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // 1. Slim Fullscreen Top Strip (Exit | LIVE FX / DUAL DECK | AI & 100T AI | YouTube Audio Search)
            val handleToggleCopilot: () -> Unit = {
                val expandCb = onSetCopilotExpanded
                if (expandCb != null) {
                    expandCb(!latestState.aiCopilot.isFloatingBoxExpanded)
                } else {
                    SongMixerBetaViewModel.activeInstance?.toggleCopilotFloatingBoxExpanded()
                }
            }
            val handleToggleAiDj: (Boolean) -> Unit = { enabled ->
                val djCb = onToggleAiDj
                if (djCb != null) {
                    djCb(enabled)
                } else {
                    SongMixerBetaViewModel.activeInstance?.setAiDjAutonomousEnabled(enabled)
                }
            }
            SlimConsoleTopStrip(
                state = staticState,
                isCompactWidth = isCompactWidth,
                isUltraNarrow = isUltraNarrow,
                onSelectMode = handleModeChange,
                onToggleNeuralStems = handleToggleNeuralStems,
                onTogglePreferHqMdx = handleTogglePreferHqMdx,
                onClearNeuralAiModel = onClearNeuralAiModel,
                onToggleCopilot = handleToggleCopilot,
                onToggleAiDj = { handleToggleAiDj(!latestState.aiCopilot.aiDjAutonomousEnabled) },
                onOpenYouTubeSearch = handleOpenYouTubeOverlay,
                onBackToStudio = onBackToStudio
            )

            if (staticState.isDownloadingNeuralModel) {
                LinearProgressIndicator(
                    progress = { staticState.neuralModelDownloadProgress.coerceIn(0f, 1f) },
                    color = studioColors.bypassAmber,
                    trackColor = studioColors.meterTrack,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .testTag("neural_model_download_progress")
                )
            }

            // 2. Main Console Body
            if (staticState.mode == HybridMixerMode.LIVE_FX) {
                LiveDjFxConsoleSection(
                    fx = staticState.liveDjFx,
                    useSideBySide = useSideBySideLiveFx,
                    onSetFilterSweep = onSetLiveFilterSweep,
                    onResetFilterSweep = onResetLiveFilterSweep,
                    onToggleKillLow = onToggleLiveKillLow,
                    onToggleKillMid = onToggleLiveKillMid,
                    onToggleKillHigh = onToggleLiveKillHigh,
                    onSetMomentaryKillLow = onSetLiveMomentaryKillLow,
                    onSetMomentaryKillMid = onSetLiveMomentaryKillMid,
                    onSetMomentaryKillHigh = onSetLiveMomentaryKillHigh,
                    onSelectStemFocus = onSelectLiveStemFocus,
                    onResetAllFx = onResetLiveDjFx,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            } else {
                if (useSideBySideDecks) {
                    // Fixed 50/50 Dual-Deck Split (Zero Vertical Scrolling on Landscape / Wide Displays)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("dual_deck_landscape_row"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // Left Half: Deck 1 (Disc on outer left, Channel Strip toward center)
                        DeckHalfConsole(
                            deck = staticDeckA,
                            accentColor = deck1Accent,
                            discOnLeft = true,
                            compactStacked = false,
                            harmonicKeyMatch = staticState.harmonicKeyMatch,
                            actions = deckAActions,
                            progressProvider = deckAProgressProvider,
                            peakLevelProvider = deckAPeakProvider,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )

                        VerticalDivider(
                            thickness = 0.5.dp,
                            color = studioColors.cardBorder,
                            modifier = Modifier.fillMaxHeight()
                        )

                        // Right Half: Deck 2 (Mirrored — Channel Strip toward center, Disc on outer right)
                        DeckHalfConsole(
                            deck = staticDeckB,
                            accentColor = deck2Accent,
                            discOnLeft = false,
                            compactStacked = false,
                            harmonicKeyMatch = staticState.harmonicKeyMatch,
                            actions = deckBActions,
                            progressProvider = deckBProgressProvider,
                            peakLevelProvider = deckBPeakProvider,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }
                } else {
                    // Android 17 Adaptive Stacked Dual-Deck Layout (Portrait / Split-Screen / Foldable / Short Window)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .testTag("dual_deck_stacked_column"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DeckHalfConsole(
                            deck = staticDeckA,
                            accentColor = deck1Accent,
                            discOnLeft = true,
                            compactStacked = true,
                            harmonicKeyMatch = staticState.harmonicKeyMatch,
                            actions = deckAActions,
                            progressProvider = deckAProgressProvider,
                            peakLevelProvider = deckAPeakProvider,
                            modifier = Modifier
                                .fillMaxWidth()
                                .wrapContentHeight()
                        )

                        DeckHalfConsole(
                            deck = staticDeckB,
                            accentColor = deck2Accent,
                            discOnLeft = false,
                            compactStacked = true,
                            harmonicKeyMatch = staticState.harmonicKeyMatch,
                            actions = deckBActions,
                            progressProvider = deckBProgressProvider,
                            peakLevelProvider = deckBPeakProvider,
                            modifier = Modifier
                                .fillMaxWidth()
                                .wrapContentHeight()
                        )
                    }
                }

                // 3. Adaptive Bottom Master Crossfader & Automix AI Anchor
                BottomMasterCrossfaderBar(
                    state = staticState,
                    isCompactWidth = isCompactWidth,
                    onSetCrossfader = onSetCrossfader,
                    onSetCurve = handleCurveChange,
                    onSetAutomixEnabled = handleAutomixChange,
                    onTriggerMixNow = onTriggerMixNow,
                    onCycleMasterStereoWidth = handleCycleMasterStereoWidth,
                    onCycleMasterClubBoost = handleCycleMasterClubBoost
                )
            }
        }

        // Full-Screen Free-Draggable, Collapsible Matte 100T AI Remix Copilot Overlay
        // Sits inside the top-most full-screen Box above all decks & padding so it drags freely
        // anywhere on screen and never clips off bottom/edges.
        if (staticState.mode == HybridMixerMode.DUAL_DECK) {
            val handleMasterAccess: (Boolean) -> Unit = onToggleAiFullAccess ?: { enabled ->
                SongMixerBetaViewModel.activeInstance?.setAiFullAccessEnabled(enabled)
            }
            val handleAiDj: (Boolean) -> Unit = onToggleAiDj ?: { enabled ->
                SongMixerBetaViewModel.activeInstance?.setAiDjAutonomousEnabled(enabled)
            }
            val handleSetExpanded: (Boolean) -> Unit = onSetCopilotExpanded ?: { expanded ->
                SongMixerBetaViewModel.activeInstance?.setCopilotFloatingBoxExpanded(expanded)
            }
            val handleToggleChat: () -> Unit = onToggleCopilotChat ?: {
                SongMixerBetaViewModel.activeInstance?.toggleCopilotChatOpen()
            }
            val handleApplyQuick: (RemixQuickAction) -> Unit = onApplyCopilotQuickAction ?: { action ->
                SongMixerBetaViewModel.activeInstance?.applyCopilotQuickAction(action)
            }
            val handleApplyPlan: (RemixSuggestionPlan) -> Unit = onApplyCopilotPlan ?: { plan ->
                SongMixerBetaViewModel.activeInstance?.applyCopilotPlan(plan)
            }
            val handleSendChat: (String) -> Unit = onSendCopilotChatMessage ?: { prompt ->
                SongMixerBetaViewModel.activeInstance?.sendCopilotChatMessage(prompt)
            }
            val handleCalibrateWeights: () -> Unit = onCalibrateAiWeights ?: {
                SongMixerBetaViewModel.activeInstance?.calibrateCopilotWeights()
            }
            val handleResetWeights: () -> Unit = onResetAiWeights ?: {
                SongMixerBetaViewModel.activeInstance?.resetCopilotWeights()
            }
            val handleSaveByok: (String, String, String, String) -> Unit = onSaveByokConfig ?: { p, k, m, e ->
                SongMixerBetaViewModel.activeInstance?.saveByokCloudAiConfig(p, k, m, e)
            }
            val handleClearByok: () -> Unit = onClearByokConfig ?: {
                SongMixerBetaViewModel.activeInstance?.clearByokCloudAiConfig()
            }

            val screenMaxWidth = maxWidth
            val screenMaxHeight = maxHeight
            Box(modifier = Modifier.fillMaxSize()) {
                MixerAiCopilotOverlay(
                    copilotState = staticState.aiCopilot,
                    maxContainerWidth = screenMaxWidth,
                    maxContainerHeight = screenMaxHeight,
                    onToggleMasterAiAccess = handleMasterAccess,
                    onToggleAiDj = handleAiDj,
                    onSetExpanded = handleSetExpanded,
                    onToggleChatOpen = handleToggleChat,
                    onApplyQuickAction = handleApplyQuick,
                    onApplyPlan = handleApplyPlan,
                    onSendChatMessage = handleSendChat,
                    onCalibrateWeights = handleCalibrateWeights,
                    onResetWeights = handleResetWeights,
                    onSaveByokConfig = handleSaveByok,
                    onClearByokConfig = handleClearByok,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    if (showYouTubeOverlay) {
        val handleOverlayOpened: () -> Unit = onYouTubeSearchOpened ?: {
            SongMixerBetaViewModel.activeInstance?.onYouTubeSearchOpened()
        }
        val handleOverlayClosed: () -> Unit = onYouTubeSearchClosed ?: {
            SongMixerBetaViewModel.activeInstance?.onYouTubeSearchClosed()
        }
        val handleSelectTab: (YouTubeSearchTab) -> Unit = onSelectYouTubeTab ?: { tab ->
            SongMixerBetaViewModel.activeInstance?.selectYouTubeTab(tab)
        }
        val handleToggleSave: (YouTubeAudioTrack) -> Unit = onToggleSaveYouTubeTrack ?: { track ->
            SongMixerBetaViewModel.activeInstance?.toggleSaveYouTubeTrack(track)
        }
        val handleTogglePreview: (YouTubeAudioTrack) -> Unit = onTogglePreviewYouTubeTrack ?: { track ->
            SongMixerBetaViewModel.activeInstance?.togglePreviewYouTubeTrack(track)
        }
        val handleTogglePreviewPlayPause: () -> Unit = onToggleYouTubePreviewPlayPause ?: {
            SongMixerBetaViewModel.activeInstance?.toggleYouTubePreviewPlayPause()
        }

        YouTubeSearchModalOverlay(
            query = staticState.youtubeQuery,
            results = staticState.youtubeResults,
            isSearching = staticState.isSearchingYouTube,
            resolvingTrackId = staticState.resolvingYouTubeTrackId,
            errorMessage = staticState.youtubeError,
            isOffline = staticState.isOffline,
            onQueryChange = onUpdateYouTubeQuery,
            onSearch = { onSearchYouTube(latestState.youtubeQuery) },
            onClear = onClearYouTubeSearch,
            onLoadToDeck = onLoadYouTubeTrack,
            onDismiss = {
                handleOverlayClosed()
                showYouTubeOverlay = false
            },
            activeTab = staticState.youtubeActiveTab,
            savedTrackIds = staticState.youtubeSavedIds,
            previewTrack = staticState.youtubePreviewTrack,
            isPreviewLoading = staticState.isYouTubePreviewLoading,
            isPreviewPlaying = staticState.isYouTubePreviewPlaying,
            previewError = staticState.youtubePreviewError,
            onOverlayOpened = handleOverlayOpened,
            onOverlayClosed = handleOverlayClosed,
            onSelectTab = handleSelectTab,
            onToggleSaveTrack = handleToggleSave,
            onTogglePreviewTrack = handleTogglePreview,
            onTogglePreviewPlayPause = handleTogglePreviewPlayPause
        )
    }
}

@Composable
private fun SlimConsoleTopStrip(
    state: SongMixerBetaState,
    isCompactWidth: Boolean,
    isUltraNarrow: Boolean,
    onSelectMode: (HybridMixerMode) -> Unit,
    onToggleNeuralStems: () -> Unit,
    onTogglePreferHqMdx: () -> Unit,
    onClearNeuralAiModel: () -> Unit,
    onToggleCopilot: () -> Unit,
    onToggleAiDj: () -> Unit,
    onOpenYouTubeSearch: () -> Unit,
    onBackToStudio: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isCompactWidth) 4.dp else 8.dp)
    ) {
        // Top-left Exit / Back button
        OutlinedButton(
            onClick = onBackToStudio,
            border = BorderStroke(0.5.dp, studioColors.cardBorder),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = if (isUltraNarrow) 6.dp else 8.dp, vertical = 2.dp),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .height(34.dp)
                .testTag("song_mixer_back_button")
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.cd_mixer_exit),
                modifier = Modifier.size(15.dp)
            )
            if (!isUltraNarrow) {
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.mixer_exit_console),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                )
            }
        }

        // Center-left LIVE FX | DUAL DECK segmented switcher
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(0.5.dp, studioColors.cardBorder),
            modifier = Modifier
                .height(34.dp)
                .testTag("hybrid_mode_switcher")
        ) {
            Row(
                modifier = Modifier.padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                HybridMixerMode.entries.forEach { mode ->
                    val selected = state.mode == mode
                    val activeAccent = if (mode == HybridMixerMode.LIVE_FX) studioColors.liveEmerald else MaterialTheme.colorScheme.primary
                    Surface(
                        color = if (selected) activeAccent.copy(alpha = 0.22f) else Color.Transparent,
                        shape = RoundedCornerShape(6.dp),
                        border = if (selected) BorderStroke(0.8.dp, activeAccent) else null,
                        modifier = Modifier
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onSelectMode(mode) }
                            .testTag("hybrid_mode_${mode.id}")
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = if (isCompactWidth) 8.dp else 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = if (selected) activeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // Matte Neural AI toggle + optional Clear AI Model chip
        if (state.mode == HybridMixerMode.DUAL_DECK) {
            Surface(
                color = if (state.neuralStemsEnabled) studioColors.liveEmerald.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(0.6.dp, if (state.neuralStemsEnabled) studioColors.liveEmerald else studioColors.cardBorder),
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleNeuralStems)
                    .testTag("neural_ai_stems_toggle")
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (state.neuralStemsEnabled) "AI ON" else "AI OFF",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (state.neuralStemsEnabled) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            // Compact Fast (Spleeter) / HQ (MDX-Net Kim_Vocal_2) Neural Model pill
            val hqSelected = state.preferHqMdxModel
            val qualityAccent = MaterialTheme.colorScheme.primary
            Surface(
                color = if (hqSelected) qualityAccent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(0.6.dp, if (hqSelected) qualityAccent else studioColors.cardBorder),
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onTogglePreferHqMdx)
                    .testTag("neural_ai_quality_toggle")
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (hqSelected) "HQ" else "Fast",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (hqSelected) qualityAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            // Floating 100T AI Remix Copilot expand/collapse button
            val copilotExpanded = state.aiCopilot.isFloatingBoxExpanded
            val copilotAccessOn = state.aiCopilot.aiFullAccessEnabled
            val copilotAccent = if (copilotAccessOn) studioColors.liveEmerald else MaterialTheme.colorScheme.primary
            Surface(
                color = if (copilotExpanded || copilotAccessOn) copilotAccent.copy(alpha = 0.20f) else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(0.8.dp, if (copilotExpanded || copilotAccessOn) copilotAccent else studioColors.cardBorder),
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleCopilot)
                    .testTag("open_ai_remix_coach_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = "Toggle 100T AI Remix Copilot",
                        tint = if (copilotExpanded || copilotAccessOn) copilotAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = when {
                            state.aiCopilot.isCloudAiControlling -> "CLOUD ON"
                            copilotAccessOn -> "100T ON"
                            else -> "100T AI"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (copilotExpanded || copilotAccessOn) copilotAccent else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
            }
            // Dedicated Autonomous 100T / Cloud AI DJ toggle chip in top bar
            val aiDjOn = state.aiCopilot.aiDjAutonomousEnabled
            Surface(
                color = if (aiDjOn) studioColors.bypassAmber.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(0.8.dp, if (aiDjOn) studioColors.bypassAmber else studioColors.cardBorder),
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleAiDj)
                    .testTag("ai_dj_top_toggle")
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when {
                            aiDjOn && state.aiCopilot.isCloudAiControlling -> "CLOUD DJ"
                            aiDjOn -> "AI DJ ON"
                            else -> "AI DJ"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (aiDjOn) studioColors.bypassAmber else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
            }
            if (state.isNeuralModelDownloaded && !isUltraNarrow) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(0.6.dp, studioColors.bypassAmber.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .height(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onClearNeuralAiModel)
                        .testTag("clear_ai_model_button")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isCompactWidth) "Clr AI" else "Clear AI Model",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = studioColors.bypassAmber,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Compact status readout (hidden on compact widths so Exit/Mode/Search never clip)
        if (!isCompactWidth) {
            Text(
                text = state.statusMessage ?: if (state.mode == HybridMixerMode.LIVE_FX) {
                    if (state.liveDjFx.isActive) "LIVE FX ACTIVE" else "READY • SPOTIFY / YT"
                } else {
                    "48kHz STEREO • <=1GB"
                },
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = if (state.liveDjFx.isActive && state.mode == HybridMixerMode.LIVE_FX) {
                    studioColors.liveEmerald
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }

        // Top-right Compact Online Search (YouTube Audio) button
        OutlinedButton(
            onClick = onOpenYouTubeSearch,
            border = BorderStroke(0.8.dp, studioColors.betaViolet),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = studioColors.betaVioletContainer.copy(alpha = 0.45f),
                contentColor = studioColors.betaViolet
            ),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = if (isUltraNarrow) 8.dp else 10.dp, vertical = 2.dp),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .height(34.dp)
                .testTag("open_youtube_search_button")
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = stringResource(R.string.cd_mixer_online_search),
                modifier = Modifier.size(14.dp)
            )
            if (!isUltraNarrow) {
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (isCompactWidth) "YouTube" else stringResource(R.string.mixer_online_search_button),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
            }
        }
    }
}

@Immutable
private class DeckConsoleActions(
    val onRequestLocalLoad: () -> Unit,
    val onRequestOnlineLoad: () -> Unit,
    val onTogglePlayPause: () -> Unit,
    val onScrubRelativeMs: (Long) -> Unit,
    val onNudgePitchBend: (Float) -> Unit,
    val onSetVinylBrake: (Boolean) -> Unit,
    val onSetMode: (DeckControlMode) -> Unit,
    val onSetStemGain: (SongMixerBetaEngine.StemSlot, Float) -> Unit,
    val onToggleStemMute: (SongMixerBetaEngine.StemSlot) -> Unit,
    val onToggleStemSolo: (SongMixerBetaEngine.StemSlot) -> Unit,
    val onSetMuteFxEcho: (Boolean) -> Unit,
    val onSetEqGain: (SongMixerBetaEngine.EqSlot, Float) -> Unit,
    val onSetFilter: (Float) -> Unit,
    val onResetFilter: () -> Unit,
    val onSetTempo: (Float) -> Unit,
    val onResetTempo: () -> Unit,
    val onSyncBpm: () -> Unit,
    val onTriggerCue: (Int) -> Unit,
    val onClearCue: (Int) -> Unit,
    val onToggleLoop: (Int) -> Unit,
    val onSetBeatFxType: (DeckBeatFxType) -> Unit,
    val onCycleBeatFxDivision: () -> Unit,
    val onCycleBeatFxWet: () -> Unit,
    val onToggleSlipMode: () -> Unit
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeckHalfConsole(
    deck: DeckUiState,
    accentColor: Color,
    discOnLeft: Boolean,
    compactStacked: Boolean,
    harmonicKeyMatch: Boolean,
    actions: DeckConsoleActions,
    progressProvider: () -> Float,
    peakLevelProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val tagPrefix = "deck_${deck.deckId.shortLabel.lowercase(Locale.US)}"

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(0.5.dp, if (deck.isPlaying) accentColor else studioColors.cardBorder),
        modifier = modifier.testTag("${tagPrefix}_card")
    ) {
        Column(
            modifier = Modifier
                .then(if (compactStacked) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
                .padding(horizontal = 6.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Top micro-header: Deck badge, Track title, Local/Online load, Play/Pause, BPM + SYNC
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    color = accentColor.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(5.dp),
                    border = BorderStroke(0.5.dp, accentColor)
                ) {
                    Text(
                        text = "D${deck.deckId.shortLabel}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        ),
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }

                if (deck.isLoaded && deck.detectedCamelotKey.isNotBlank()) {
                    val keyAccent = if (harmonicKeyMatch) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                    Surface(
                        color = if (harmonicKeyMatch) studioColors.liveEmerald.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(5.dp),
                        border = BorderStroke(0.5.dp, if (harmonicKeyMatch) studioColors.liveEmerald else studioColors.cardBorder),
                        modifier = Modifier.testTag("${tagPrefix}_camelot_key_badge")
                    ) {
                        Text(
                            text = deck.detectedCamelotKey,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.sp
                            ),
                            color = keyAccent,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }

                Text(
                    text = when {
                        deck.isLoading -> "Decoding…"
                        deck.isLoaded -> deck.trackTitle
                        else -> stringResource(R.string.mixer_empty_deck_hint)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (deck.isLoaded) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                // Local file load icon
                IconButton(
                    onClick = actions.onRequestLocalLoad,
                    modifier = Modifier
                        .size(28.dp)
                        .testTag("${tagPrefix}_load_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.FolderOpen,
                        contentDescription = stringResource(R.string.cd_mixer_load_track, deck.deckId.label),
                        tint = accentColor,
                        modifier = Modifier.size(16.dp)
                    )
                }

                // Online YouTube Audio load icon
                IconButton(
                    onClick = actions.onRequestOnlineLoad,
                    modifier = Modifier
                        .size(28.dp)
                        .testTag("${tagPrefix}_online_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudQueue,
                        contentDescription = stringResource(R.string.cd_mixer_online_search),
                        tint = studioColors.betaViolet,
                        modifier = Modifier.size(16.dp)
                    )
                }

                // Play / Pause transport
                Surface(
                    color = if (deck.isPlaying) accentColor else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.5.dp, accentColor),
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = deck.isLoaded) { actions.onTogglePlayPause() }
                        .testTag("${tagPrefix}_play_button")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (deck.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.cd_mixer_play_pause, deck.deckId.label),
                            tint = if (deck.isPlaying) MaterialTheme.colorScheme.onPrimary else accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // CDJ Slip Mode toggle chip (ghost timeline tracking during loops & Beat Repeat)
                Surface(
                    color = if (deck.slipModeEnabled) studioColors.bypassAmber.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.5.dp, if (deck.slipModeEnabled) studioColors.bypassAmber else studioColors.cardBorder),
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = deck.isLoaded) { actions.onToggleSlipMode() }
                        .testTag("${tagPrefix}_slip_toggle")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "SLIP",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = if (deck.slipModeEnabled) studioColors.bypassAmber else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // 1-Tap SYNC button
                Surface(
                    color = if (deck.isSynced) studioColors.liveEmerald.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.5.dp, if (deck.isSynced) studioColors.liveEmerald else studioColors.cardBorder),
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = deck.isLoaded) { actions.onSyncBpm() }
                        .testTag("${tagPrefix}_sync_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Sync,
                            contentDescription = stringResource(R.string.cd_mixer_sync_bpm, deck.deckId.label),
                            tint = if (deck.isSynced) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "SYNC",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = if (deck.isSynced) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            if (deck.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
            }

            if (deck.isSeparatingStems) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("${tagPrefix}_stem_progress"),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = deck.stemSeparationLabel ?: String.format(
                            Locale.US,
                            "Separating Stems with Neural AI... %d%%",
                            (deck.stemSeparationProgress * 100f).toInt().coerceIn(0, 100)
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp
                        ),
                        color = studioColors.bypassAmber,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = { deck.stemSeparationProgress.coerceIn(0f, 1f) },
                        color = studioColors.bypassAmber,
                        trackColor = studioColors.meterTrack,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                }
            }

            // Main Deck Row: Mirrored [Disc | Controls] for Deck 1 and [Controls | Disc] for Deck 2
            val deckRowModifier = if (compactStacked) {
                Modifier.fillMaxWidth().wrapContentHeight()
            } else {
                Modifier.fillMaxWidth().weight(1f)
            }
            Row(
                modifier = deckRowModifier,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (discOnLeft) {
                    Box(
                        modifier = if (compactStacked) {
                            Modifier.size(132.dp)
                        } else {
                            Modifier.weight(0.47f).fillMaxHeight()
                        },
                        contentAlignment = Alignment.Center
                    ) {
                        DeckTurntableDisc(
                            deck = deck,
                            accentColor = accentColor,
                            onTogglePlayPause = actions.onTogglePlayPause,
                            onPitchBendChange = actions.onNudgePitchBend,
                            onScrubRelativeMs = actions.onScrubRelativeMs,
                            onVinylBrakeChange = actions.onSetVinylBrake,
                            progressProvider = progressProvider,
                            peakLevelProvider = peakLevelProvider
                        )
                    }
                }

                // Channel Strip: Mode/FX row, 3 Stems/EQ faders, Filter & Tempo sliders, 4 Hot Cues + Loops
                Column(
                    modifier = if (compactStacked) {
                        Modifier.weight(1f).wrapContentHeight()
                    } else {
                        Modifier.weight(0.53f).fillMaxHeight()
                    },
                    verticalArrangement = if (compactStacked) {
                        Arrangement.spacedBy(4.dp)
                    } else {
                        Arrangement.SpaceBetween
                    }
                ) {
                    // Row A: Stems / EQ Mode + Mute FX toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CompactModePill(
                            label = "STEMS",
                            selected = deck.controlMode == DeckControlMode.STEMS,
                            accent = accentColor,
                            onClick = { actions.onSetMode(DeckControlMode.STEMS) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("${tagPrefix}_mode_stems")
                        )
                        CompactModePill(
                            label = "EQ",
                            selected = deck.controlMode == DeckControlMode.CLASSIC_EQ,
                            accent = accentColor,
                            onClick = { actions.onSetMode(DeckControlMode.CLASSIC_EQ) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("${tagPrefix}_mode_eq")
                        )
                        if (deck.controlMode == DeckControlMode.STEMS) {
                            CompactModePill(
                                label = "FX",
                                selected = deck.muteFxEchoEnabled,
                                accent = studioColors.betaViolet,
                                onClick = { actions.onSetMuteFxEcho(!deck.muteFxEchoEnabled) },
                                modifier = Modifier.testTag("${tagPrefix}_mute_fx_toggle")
                            )
                            Surface(
                                color = if (deck.neuralStemsReady) {
                                    studioColors.liveEmerald.copy(alpha = 0.18f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                shape = RoundedCornerShape(5.dp),
                                border = BorderStroke(
                                    0.5.dp,
                                    if (deck.neuralStemsReady) studioColors.liveEmerald else studioColors.cardBorder
                                ),
                                modifier = Modifier
                                    .height(22.dp)
                                    .testTag("${tagPrefix}_stem_engine_badge")
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 5.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (deck.neuralStemsReady) "NEURAL" else "STFT",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = if (deck.neuralStemsReady) {
                                            studioColors.liveEmerald
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    // Row B: 3 Compact Faders (Stems or Classic 3-Band EQ)
                    if (deck.controlMode == DeckControlMode.STEMS) {
                        CompactStemSliderRow(
                            label = "DRM",
                            value = deck.drumsGain,
                            muted = deck.drumsMuted,
                            solo = deck.drumsSolo,
                            accent = studioColors.bypassAmber,
                            tagPrefix = "${tagPrefix}_stem_drums",
                            onValueChange = { actions.onSetStemGain(SongMixerBetaEngine.StemSlot.DRUMS, it) },
                            onToggleMute = { actions.onToggleStemMute(SongMixerBetaEngine.StemSlot.DRUMS) },
                            onToggleSolo = { actions.onToggleStemSolo(SongMixerBetaEngine.StemSlot.DRUMS) }
                        )
                        CompactStemSliderRow(
                            label = "HRM",
                            value = deck.harmonicsGain,
                            muted = deck.harmonicsMuted,
                            solo = deck.harmonicsSolo,
                            accent = accentColor,
                            tagPrefix = "${tagPrefix}_stem_harm",
                            onValueChange = { actions.onSetStemGain(SongMixerBetaEngine.StemSlot.HARMONICS, it) },
                            onToggleMute = { actions.onToggleStemMute(SongMixerBetaEngine.StemSlot.HARMONICS) },
                            onToggleSolo = { actions.onToggleStemSolo(SongMixerBetaEngine.StemSlot.HARMONICS) }
                        )
                        CompactStemSliderRow(
                            label = "VOC",
                            value = deck.vocalsGain,
                            muted = deck.vocalsMuted,
                            solo = deck.vocalsSolo,
                            accent = studioColors.betaViolet,
                            tagPrefix = "${tagPrefix}_stem_vocals",
                            onValueChange = { actions.onSetStemGain(SongMixerBetaEngine.StemSlot.VOCALS, it) },
                            onToggleMute = { actions.onToggleStemMute(SongMixerBetaEngine.StemSlot.VOCALS) },
                            onToggleSolo = { actions.onToggleStemSolo(SongMixerBetaEngine.StemSlot.VOCALS) }
                        )
                    } else {
                        CompactEqSliderRow("LOW", deck.eqLowGain, accentColor, "${tagPrefix}_eq_low") {
                            actions.onSetEqGain(SongMixerBetaEngine.EqSlot.LOW, it)
                        }
                        CompactEqSliderRow("MID", deck.eqMidGain, accentColor, "${tagPrefix}_eq_mid") {
                            actions.onSetEqGain(SongMixerBetaEngine.EqSlot.MID, it)
                        }
                        CompactEqSliderRow("HI", deck.eqHighGain, accentColor, "${tagPrefix}_eq_high") {
                            actions.onSetEqGain(SongMixerBetaEngine.EqSlot.HIGH, it)
                        }
                    }

                    // Row C: Per-Deck Filter (LPF/HPF) + Tempo (±16%) compact sliders
                    CompactBipolarSliderRow(
                        label = when {
                            deck.filterPosition < -0.02f -> "LPF"
                            deck.filterPosition > 0.02f -> "HPF"
                            else -> "FLT"
                        },
                        value = deck.filterPosition,
                        valueRange = -1f..1f,
                        isActive = abs(deck.filterPosition) >= 0.02f,
                        accent = studioColors.bypassAmber,
                        tag = "${tagPrefix}_filter_slider",
                        onValueChange = actions.onSetFilter,
                        onReset = actions.onResetFilter
                    )
                    CompactBipolarSliderRow(
                        label = String.format(Locale.US, "%+.0f%%", deck.tempoPercent),
                        value = deck.tempoPercent,
                        valueRange = -SongMixerBetaEngine.MAX_TEMPO_PERCENT..SongMixerBetaEngine.MAX_TEMPO_PERCENT,
                        isActive = abs(deck.tempoPercent) >= 0.1f,
                        accent = accentColor,
                        tag = "${tagPrefix}_tempo_slider",
                        onValueChange = actions.onSetTempo,
                        onReset = actions.onResetTempo
                    )

                    // Row D: 4 Hot Cue pads (tap set/jump, long-press clear)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        for (slot in 0 until 4) {
                            val isSet = deck.hotCuesMs.getOrNull(slot) != null
                            Surface(
                                color = if (isSet) accentColor.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(5.dp),
                                border = BorderStroke(0.6.dp, if (isSet) accentColor else studioColors.cardBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .combinedClickable(
                                        enabled = deck.isLoaded,
                                        onClick = { actions.onTriggerCue(slot) },
                                        onLongClick = { actions.onClearCue(slot) }
                                    )
                                    .testTag("${tagPrefix}_cue_${slot + 1}")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "C${slot + 1}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = if (isSet) accentColor else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    // Row E: Auto-Loop chips (1 / 2 / 4 / 8 beats)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        val loopSizes = intArrayOf(1, 2, 4, 8)
                        for (beats in loopSizes) {
                            val active = deck.activeLoopBeats == beats
                            Surface(
                                color = if (active) studioColors.liveEmerald.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(5.dp),
                                border = BorderStroke(0.6.dp, if (active) studioColors.liveEmerald else studioColors.cardBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(22.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .clickable(enabled = deck.isLoaded) { actions.onToggleLoop(beats) }
                                    .testTag("${tagPrefix}_loop_$beats")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "${beats}B",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp,
                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                                        ),
                                        color = if (active) studioColors.liveEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    // Row F: Pro DJ BPM-Synced Beat FX Unit (ECHO / ROLL / VERB / FLNG + Beat Div & Wet)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val fxChoices = listOf(
                            DeckBeatFxType.DUB_ECHO,
                            DeckBeatFxType.BEAT_REPEAT,
                            DeckBeatFxType.HALL_REVERB,
                            DeckBeatFxType.JET_FLANGER
                        )
                        for (fx in fxChoices) {
                            val selected = deck.beatFxType == fx
                            Surface(
                                color = if (selected) studioColors.betaViolet.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(5.dp),
                                border = BorderStroke(0.6.dp, if (selected) studioColors.betaViolet else studioColors.cardBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(21.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .clickable(enabled = deck.isLoaded) {
                                        actions.onSetBeatFxType(if (selected) DeckBeatFxType.OFF else fx)
                                    }
                                    .testTag("${tagPrefix}_beat_fx_${fx.id}")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = fx.shortLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 8.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        ),
                                        color = if (selected) studioColors.betaViolet else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        if (deck.beatFxType != DeckBeatFxType.OFF) {
                            Surface(
                                color = studioColors.bypassAmber.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(5.dp),
                                border = BorderStroke(0.6.dp, studioColors.bypassAmber),
                                modifier = Modifier
                                    .height(21.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .clickable { actions.onCycleBeatFxDivision() }
                                    .testTag("${tagPrefix}_beat_fx_division")
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = deck.beatFxDivision.label,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = studioColors.bypassAmber,
                                        maxLines = 1
                                    )
                                }
                            }
                            Surface(
                                color = accentColor.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(5.dp),
                                border = BorderStroke(0.6.dp, accentColor),
                                modifier = Modifier
                                    .height(21.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .clickable { actions.onCycleBeatFxWet() }
                                    .testTag("${tagPrefix}_beat_fx_wet")
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "${(deck.beatFxWet * 100f).toInt()}%",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = accentColor,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                if (!discOnLeft) {
                    Box(
                        modifier = if (compactStacked) {
                            Modifier.size(132.dp)
                        } else {
                            Modifier.weight(0.47f).fillMaxHeight()
                        },
                        contentAlignment = Alignment.Center
                    ) {
                        DeckTurntableDisc(
                            deck = deck,
                            accentColor = accentColor,
                            onTogglePlayPause = actions.onTogglePlayPause,
                            onPitchBendChange = actions.onNudgePitchBend,
                            onScrubRelativeMs = actions.onScrubRelativeMs,
                            onVinylBrakeChange = actions.onSetVinylBrake,
                            progressProvider = progressProvider,
                            peakLevelProvider = peakLevelProvider
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactModePill(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    Surface(
        color = if (selected) accent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(5.dp),
        border = BorderStroke(0.5.dp, if (selected) accent else studioColors.cardBorder),
        modifier = modifier
            .height(22.dp)
            .clip(RoundedCornerShape(5.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CompactStemSliderRow(
    label: String,
    value: Float,
    muted: Boolean,
    solo: Boolean,
    accent: Color,
    tagPrefix: String,
    onValueChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold
            ),
            color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else accent,
            modifier = Modifier.width(26.dp)
        )
        Slider(
            value = value.coerceIn(0f, SongMixerBetaEngine.MAX_STEM_GAIN),
            onValueChange = onValueChange,
            valueRange = 0f..SongMixerBetaEngine.MAX_STEM_GAIN,
            colors = SliderDefaults.colors(
                thumbColor = if (muted) MaterialTheme.colorScheme.outline else accent,
                activeTrackColor = if (muted) MaterialTheme.colorScheme.outline else accent,
                inactiveTrackColor = studioColors.meterTrack
            ),
            modifier = Modifier
                .weight(1f)
                .testTag("${tagPrefix}_slider")
        )
        Surface(
            color = if (muted) MaterialTheme.colorScheme.error.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(4.dp),
            border = BorderStroke(0.5.dp, if (muted) MaterialTheme.colorScheme.error else studioColors.cardBorder),
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(4.dp))
                .clickable(onClick = onToggleMute)
                .testTag("${tagPrefix}_mute")
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "M",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 9.sp),
                    color = if (muted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Surface(
            color = if (solo) studioColors.bypassAmber.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(4.dp),
            border = BorderStroke(0.5.dp, if (solo) studioColors.bypassAmber else studioColors.cardBorder),
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(4.dp))
                .clickable(onClick = onToggleSolo)
                .testTag("${tagPrefix}_solo")
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "S",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 9.sp),
                    color = if (solo) studioColors.bypassAmber else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CompactEqSliderRow(
    label: String,
    value: Float,
    accent: Color,
    tag: String,
    onValueChange: (Float) -> Unit
) {
    val studioColors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold
            ),
            color = accent,
            modifier = Modifier.width(26.dp)
        )
        Slider(
            value = value.coerceIn(0f, SongMixerBetaEngine.MAX_STEM_GAIN),
            onValueChange = onValueChange,
            valueRange = 0f..SongMixerBetaEngine.MAX_STEM_GAIN,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = studioColors.meterTrack
            ),
            modifier = Modifier
                .weight(1f)
                .testTag(tag)
        )
        Text(
            text = String.format(Locale.US, "%d%%", (value * 100f).toInt()),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 9.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(32.dp),
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun CompactBipolarSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    isActive: Boolean,
    accent: Color,
    tag: String,
    onValueChange: (Float) -> Unit,
    onReset: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium
            ),
            color = if (isActive) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .width(34.dp)
                .clickable(onClick = onReset)
        )
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = if (isActive) accent else MaterialTheme.colorScheme.outline,
                activeTrackColor = accent,
                inactiveTrackColor = studioColors.meterTrack
            ),
            modifier = Modifier
                .weight(1f)
                .testTag(tag)
        )
    }
}

@Composable
private fun BottomMasterCrossfaderBar(
    state: SongMixerBetaState,
    isCompactWidth: Boolean,
    onSetCrossfader: (Float) -> Unit,
    onSetCurve: (CrossfaderCurve) -> Unit,
    onSetAutomixEnabled: (Boolean) -> Unit,
    onTriggerMixNow: () -> Unit,
    onCycleMasterStereoWidth: () -> Unit,
    onCycleMasterClubBoost: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    val deck1Accent = MaterialTheme.colorScheme.primary
    val deck2Accent = MaterialTheme.colorScheme.tertiary

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, if (state.isAutomixing) studioColors.betaViolet else studioColors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isCompactWidth) Modifier.wrapContentHeight() else Modifier.height(50.dp))
            .testTag("master_crossfader_bar")
    ) {
        if (isCompactWidth) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Row 1: Full-width Master Crossfader
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "D1",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = deck1Accent
                    )
                    Slider(
                        value = state.crossfader.coerceIn(-1f, 1f),
                        onValueChange = onSetCrossfader,
                        valueRange = -1f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.onSurface,
                            activeTrackColor = deck1Accent,
                            inactiveTrackColor = deck2Accent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("master_crossfader_slider")
                    )
                    Text(
                        text = "D2",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = deck2Accent
                    )
                }

                // Row 2: Curve pills + Automix switch + Mix Now
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                        CrossfaderCurve.entries.forEach { curve ->
                            val selected = state.crossfaderCurve == curve
                            CompactModePill(
                                label = curve.label.uppercase(Locale.US),
                                selected = selected,
                                accent = MaterialTheme.colorScheme.primary,
                                onClick = { onSetCurve(curve) },
                                modifier = Modifier
                                    .height(26.dp)
                                    .testTag("crossfader_curve_${curve.id}")
                            )
                        }
                        val wideActive = abs(state.masterStereoWidth - 1.0f) > 0.04f
                        CompactModePill(
                            label = if (wideActive) String.format(Locale.US, "W%.1f", state.masterStereoWidth) else "WIDE",
                            selected = wideActive,
                            accent = studioColors.liveEmerald,
                            onClick = onCycleMasterStereoWidth,
                            modifier = Modifier
                                .height(26.dp)
                                .testTag("master_stereo_width_toggle")
                        )
                        val maxActive = state.masterClubBoost > 0.05f
                        CompactModePill(
                            label = if (maxActive) "M${(state.masterClubBoost * 100f).toInt()}" else "MAX",
                            selected = maxActive,
                            accent = studioColors.bypassAmber,
                            onClick = onCycleMasterClubBoost,
                            modifier = Modifier
                                .height(26.dp)
                                .testTag("master_club_boost_toggle")
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "AUTO",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            color = if (state.automixEnabled) studioColors.betaViolet else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Switch(
                            checked = state.automixEnabled,
                            onCheckedChange = onSetAutomixEnabled,
                            modifier = Modifier.testTag("automix_ai_switch")
                        )
                        Button(
                            onClick = onTriggerMixNow,
                            enabled = state.deckA.isLoaded && state.deckB.isLoaded,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = studioColors.betaViolet,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier
                                .height(32.dp)
                                .testTag("automix_mix_now_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = stringResource(R.string.cd_mixer_automix_ai),
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = if (state.isAutomixing) "${(state.automixProgress * 100).toInt()}%" else "Mix",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Left: Crossfader Curve Selector + Pro Master Bus (WIDE / MAX / KEY MATCH)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CrossfaderCurve.entries.forEach { curve ->
                        val selected = state.crossfaderCurve == curve
                        CompactModePill(
                            label = curve.label.uppercase(Locale.US),
                            selected = selected,
                            accent = MaterialTheme.colorScheme.primary,
                            onClick = { onSetCurve(curve) },
                            modifier = Modifier
                                .height(28.dp)
                                .testTag("crossfader_curve_${curve.id}")
                        )
                    }
                    val wideActive = abs(state.masterStereoWidth - 1.0f) > 0.04f
                    CompactModePill(
                        label = if (wideActive) String.format(Locale.US, "W %.2fx", state.masterStereoWidth) else "WIDE",
                        selected = wideActive,
                        accent = studioColors.liveEmerald,
                        onClick = onCycleMasterStereoWidth,
                        modifier = Modifier
                            .height(28.dp)
                            .testTag("master_stereo_width_toggle")
                    )
                    val maxActive = state.masterClubBoost > 0.05f
                    CompactModePill(
                        label = if (maxActive) "MAX ${(state.masterClubBoost * 100f).toInt()}%" else "MAX",
                        selected = maxActive,
                        accent = studioColors.bypassAmber,
                        onClick = onCycleMasterClubBoost,
                        modifier = Modifier
                            .height(28.dp)
                            .testTag("master_club_boost_toggle")
                    )
                    if (state.harmonicKeyMatch) {
                        Surface(
                            color = studioColors.liveEmerald.copy(alpha = 0.18f),
                            shape = RoundedCornerShape(5.dp),
                            border = BorderStroke(0.5.dp, studioColors.liveEmerald),
                            modifier = Modifier
                                .height(28.dp)
                                .testTag("harmonic_key_match_badge")
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "KEY MATCH",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = studioColors.liveEmerald,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Center: Master Crossfader (Deck 1 <-> Deck 2)
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "D1",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = deck1Accent
                    )
                    Slider(
                        value = state.crossfader.coerceIn(-1f, 1f),
                        onValueChange = onSetCrossfader,
                        valueRange = -1f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.onSurface,
                            activeTrackColor = deck1Accent,
                            inactiveTrackColor = deck2Accent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("master_crossfader_slider")
                    )
                    Text(
                        text = "D2",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = deck2Accent
                    )
                }

                // Right: Automix AI toggle + Mix Now button
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "AUTO",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (state.automixEnabled) studioColors.betaViolet else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Switch(
                        checked = state.automixEnabled,
                        onCheckedChange = onSetAutomixEnabled,
                        modifier = Modifier.testTag("automix_ai_switch")
                    )
                    Button(
                        onClick = onTriggerMixNow,
                        enabled = state.deckA.isLoaded && state.deckB.isLoaded,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = studioColors.betaViolet,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .height(34.dp)
                            .testTag("automix_mix_now_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = stringResource(R.string.cd_mixer_automix_ai),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (state.isAutomixing) "${(state.automixProgress * 100).toInt()}%" else "Mix Now",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
