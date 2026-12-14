package com.example.model

import androidx.compose.runtime.Immutable
import com.example.data.YouTubeAudioTrack

enum class HybridMixerMode(val id: String, val label: String) {
    LIVE_FX("live_fx", "LIVE FX"),
    DUAL_DECK("dual_deck", "DUAL DECK");

    companion object {
        fun fromId(id: String?): HybridMixerMode =
            entries.firstOrNull { it.id == id } ?: DUAL_DECK
    }
}

enum class LiveStemFocus(val id: String, val label: String, val shortHint: String) {
    FULL("full", "Full Mix", "Neutral 0 dB pass-through"),
    DRUMS("drums", "Drums", "Isolates kick, sub & percussion"),
    INSTRUMENTS("instruments", "Instruments", "Carves center vocals for karaoke"),
    VOCALS("vocals", "Vocals", "Isolates center voice & trims bass");

    companion object {
        fun fromId(id: String?): LiveStemFocus =
            entries.firstOrNull { it.id == id } ?: FULL
    }
}

@Immutable
data class LiveDjFxState(
    val filterSweep: Float = 0.0f,
    val killLowLatched: Boolean = false,
    val killMidLatched: Boolean = false,
    val killHighLatched: Boolean = false,
    val killLowMomentary: Boolean = false,
    val killMidMomentary: Boolean = false,
    val killHighMomentary: Boolean = false,
    val stemFocus: LiveStemFocus = LiveStemFocus.FULL
) {
    val effectiveKillLow: Boolean get() = killLowLatched || killLowMomentary
    val effectiveKillMid: Boolean get() = killMidLatched || killMidMomentary
    val effectiveKillHigh: Boolean get() = killHighLatched || killHighMomentary

    val isActive: Boolean
        get() = kotlin.math.abs(filterSweep) >= 0.02f ||
            effectiveKillLow ||
            effectiveKillMid ||
            effectiveKillHigh ||
            stemFocus != LiveStemFocus.FULL
}

enum class MixerDeckId(val label: String, val shortLabel: String) {
    DECK_A("Deck 1", "1"),
    DECK_B("Deck 2", "2");

    fun opposite(): MixerDeckId = if (this == DECK_A) DECK_B else DECK_A
}

enum class DeckControlMode(val id: String, val label: String) {
    STEMS("stems", "Stems"),
    CLASSIC_EQ("eq", "EQ");

    companion object {
        fun fromId(id: String?): DeckControlMode =
            entries.firstOrNull { it.id == id } ?: STEMS
    }
}

enum class CrossfaderCurve(val id: String, val label: String) {
    CONSTANT_POWER("power", "Smooth"),
    FAST_CUT("cut", "Cut"),
    BASS_SWAP("bass_swap", "Bass-Swap");

    companion object {
        fun fromId(id: String?): CrossfaderCurve =
            entries.firstOrNull { it.id == id } ?: CONSTANT_POWER
    }
}

enum class DeckBeatFxType(val id: String, val label: String, val shortLabel: String) {
    OFF("off", "Off", "OFF"),
    DUB_ECHO("dub_echo", "Dub Echo", "ECHO"),
    BEAT_REPEAT("beat_repeat", "Beat Roll", "ROLL"),
    HALL_REVERB("hall_reverb", "Hall Verb", "VERB"),
    JET_FLANGER("jet_flanger", "Jet Flanger", "FLNG");

    companion object {
        fun fromId(id: String?): DeckBeatFxType {
            val clean = id?.trim()?.lowercase(java.util.Locale.US) ?: return OFF
            return when {
                clean == "off" || clean == "none" || clean.isEmpty() -> OFF
                clean.contains("echo") || clean.contains("delay") || clean.contains("dub") -> DUB_ECHO
                clean.contains("roll") || clean.contains("repeat") || clean.contains("stutter") -> BEAT_REPEAT
                clean.contains("verb") || clean.contains("space") || clean.contains("hall") -> HALL_REVERB
                clean.contains("flang") || clean.contains("jet") || clean.contains("flng") -> JET_FLANGER
                else -> entries.firstOrNull { it.id == clean } ?: OFF
            }
        }
    }
}

enum class BeatFxDivision(val beats: Float, val label: String) {
    QUARTER(0.25f, "1/4"),
    HALF(0.50f, "1/2"),
    THREE_QUARTER(0.75f, "3/4"),
    ONE_BEAT(1.00f, "1B");

    companion object {
        fun fromBeats(beats: Float): BeatFxDivision {
            if (!beats.isFinite()) return HALF
            return entries.minByOrNull { kotlin.math.abs(it.beats - beats) } ?: HALF
        }
    }
}

enum class YouTubeSearchTab(val id: String, val label: String) {
    FOR_YOU("for_you", "For You"),
    TRENDING("trending", "Trending"),
    SAVED("saved", "Saved"),
    RECENT("recent", "Recent");

    companion object {
        fun fromId(id: String?): YouTubeSearchTab =
            entries.firstOrNull { it.id == id } ?: FOR_YOU
    }
}

@Immutable
data class DeckUiState(
    val deckId: MixerDeckId,
    val trackTitle: String = "",
    val isLoaded: Boolean = false,
    val isLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val isOnlineSource: Boolean = false,
    val vinylBrakeActive: Boolean = false,
    val pitchBendPercent: Float = 0.0f,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val detectedBpm: Float = 120.0f,
    val tempoPercent: Float = 0.0f,
    val isSynced: Boolean = false,
    val controlMode: DeckControlMode = DeckControlMode.STEMS,
    val drumsGain: Float = 1.0f,
    val harmonicsGain: Float = 1.0f,
    val vocalsGain: Float = 1.0f,
    val drumsMuted: Boolean = false,
    val harmonicsMuted: Boolean = false,
    val vocalsMuted: Boolean = false,
    val drumsSolo: Boolean = false,
    val harmonicsSolo: Boolean = false,
    val vocalsSolo: Boolean = false,
    val muteFxEchoEnabled: Boolean = true,
    val eqLowGain: Float = 1.0f,
    val eqMidGain: Float = 1.0f,
    val eqHighGain: Float = 1.0f,
    val filterPosition: Float = 0.0f,
    val hotCuesMs: List<Long?> = listOf(null, null, null, null),
    val activeLoopBeats: Int? = null,
    val peakLevel: Float = 0.0f,
    val neuralStemsReady: Boolean = false,
    val isSeparatingStems: Boolean = false,
    val stemSeparationProgress: Float = 0.0f,
    val stemSeparationLabel: String? = null,
    val waveformPreview: FloatArray = EMPTY_WAVEFORM,
    val detectedCamelotKey: String = "",
    val slipModeEnabled: Boolean = false,
    val beatFxType: DeckBeatFxType = DeckBeatFxType.OFF,
    val beatFxWet: Float = 0.0f,
    val beatFxDivision: BeatFxDivision = BeatFxDivision.HALF
) {
    val effectiveBpm: Float
        get() = (detectedBpm * (1.0f + tempoPercent / 100.0f)).coerceIn(50f, 220f)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DeckUiState) return false
        return deckId == other.deckId &&
            trackTitle == other.trackTitle &&
            isLoaded == other.isLoaded &&
            isLoading == other.isLoading &&
            isPlaying == other.isPlaying &&
            isOnlineSource == other.isOnlineSource &&
            vinylBrakeActive == other.vinylBrakeActive &&
            pitchBendPercent == other.pitchBendPercent &&
            durationMs == other.durationMs &&
            positionMs == other.positionMs &&
            detectedBpm == other.detectedBpm &&
            tempoPercent == other.tempoPercent &&
            isSynced == other.isSynced &&
            controlMode == other.controlMode &&
            drumsGain == other.drumsGain &&
            harmonicsGain == other.harmonicsGain &&
            vocalsGain == other.vocalsGain &&
            drumsMuted == other.drumsMuted &&
            harmonicsMuted == other.harmonicsMuted &&
            vocalsMuted == other.vocalsMuted &&
            drumsSolo == other.drumsSolo &&
            harmonicsSolo == other.harmonicsSolo &&
            vocalsSolo == other.vocalsSolo &&
            muteFxEchoEnabled == other.muteFxEchoEnabled &&
            eqLowGain == other.eqLowGain &&
            eqMidGain == other.eqMidGain &&
            eqHighGain == other.eqHighGain &&
            filterPosition == other.filterPosition &&
            hotCuesMs == other.hotCuesMs &&
            activeLoopBeats == other.activeLoopBeats &&
            peakLevel == other.peakLevel &&
            neuralStemsReady == other.neuralStemsReady &&
            isSeparatingStems == other.isSeparatingStems &&
            stemSeparationProgress == other.stemSeparationProgress &&
            stemSeparationLabel == other.stemSeparationLabel &&
            waveformPreview.contentEquals(other.waveformPreview) &&
            detectedCamelotKey == other.detectedCamelotKey &&
            slipModeEnabled == other.slipModeEnabled &&
            beatFxType == other.beatFxType &&
            beatFxWet == other.beatFxWet &&
            beatFxDivision == other.beatFxDivision
    }

    override fun hashCode(): Int {
        var result = deckId.hashCode()
        result = 31 * result + trackTitle.hashCode()
        result = 31 * result + isLoaded.hashCode()
        result = 31 * result + isLoading.hashCode()
        result = 31 * result + isPlaying.hashCode()
        result = 31 * result + isOnlineSource.hashCode()
        result = 31 * result + vinylBrakeActive.hashCode()
        result = 31 * result + pitchBendPercent.hashCode()
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + positionMs.hashCode()
        result = 31 * result + detectedBpm.hashCode()
        result = 31 * result + tempoPercent.hashCode()
        result = 31 * result + isSynced.hashCode()
        result = 31 * result + controlMode.hashCode()
        result = 31 * result + drumsGain.hashCode()
        result = 31 * result + harmonicsGain.hashCode()
        result = 31 * result + vocalsGain.hashCode()
        result = 31 * result + drumsMuted.hashCode()
        result = 31 * result + harmonicsMuted.hashCode()
        result = 31 * result + vocalsMuted.hashCode()
        result = 31 * result + drumsSolo.hashCode()
        result = 31 * result + harmonicsSolo.hashCode()
        result = 31 * result + vocalsSolo.hashCode()
        result = 31 * result + muteFxEchoEnabled.hashCode()
        result = 31 * result + eqLowGain.hashCode()
        result = 31 * result + eqMidGain.hashCode()
        result = 31 * result + eqHighGain.hashCode()
        result = 31 * result + filterPosition.hashCode()
        result = 31 * result + hotCuesMs.hashCode()
        result = 31 * result + (activeLoopBeats ?: 0)
        result = 31 * result + peakLevel.hashCode()
        result = 31 * result + neuralStemsReady.hashCode()
        result = 31 * result + isSeparatingStems.hashCode()
        result = 31 * result + stemSeparationProgress.hashCode()
        result = 31 * result + (stemSeparationLabel?.hashCode() ?: 0)
        result = 31 * result + waveformPreview.contentHashCode()
        result = 31 * result + detectedCamelotKey.hashCode()
        result = 31 * result + slipModeEnabled.hashCode()
        result = 31 * result + beatFxType.hashCode()
        result = 31 * result + beatFxWet.hashCode()
        result = 31 * result + beatFxDivision.hashCode()
        return result
    }

    companion object {
        const val MAX_WAVEFORM_BARS = 96
        val EMPTY_WAVEFORM = FloatArray(0)
    }
}

@Immutable
data class DeckMixTarget(
    val vocalsGain: Float = 1.0f,
    val drumsGain: Float = 1.0f,
    val harmonicsGain: Float = 1.0f,
    val vocalsMuted: Boolean = false,
    val drumsMuted: Boolean = false,
    val harmonicsMuted: Boolean = false,
    val eqLowGain: Float = 1.0f,
    val eqMidGain: Float = 1.0f,
    val eqHighGain: Float = 1.0f,
    val filterPosition: Float = 0.0f
)

@Immutable
data class AiRemixQuickAction(
    val id: String,
    val label: String,
    val deltaSummary: String,
    val deckATarget: DeckMixTarget,
    val deckBTarget: DeckMixTarget
)

@Immutable
data class AiRemixSuggestion(
    val headline: String,
    val reason: String,
    val deltaLines: List<String>,
    val deckATarget: DeckMixTarget,
    val deckBTarget: DeckMixTarget,
    val quickActions: List<AiRemixQuickAction>,
    val isSamplePlaceholder: Boolean = true
)

@Immutable
data class AiMixChatMessage(
    val id: String,
    val isFromUser: Boolean,
    val text: String,
    val suggestedAction: AiRemixQuickAction? = null,
    val isSamplePlaceholder: Boolean = false
)

@Immutable
data class AiRemixCoachState(
    val isVisible: Boolean = false,
    val isExpanded: Boolean = true,
    val activeTab: Int = 0, // 0 = SUGGEST, 1 = CHAT
    val autoEqFilterSyncEnabled: Boolean = true,
    val isLoadingSuggestion: Boolean = false,
    val isSendingChat: Boolean = false,
    val lastSyncSummary: String? = null,
    val currentSuggestion: AiRemixSuggestion? = null,
    val chatMessages: List<AiMixChatMessage> = emptyList(),
    val requiresFirebaseNotice: String = "Cloud Gemini AI requires Firebase — using local EQ/filter sync & sample AI replies."
)

@Immutable
data class RemixDeckSettings(
    val vocalsGain: Float = 1.0f,
    val drumsGain: Float = 1.0f,
    val harmonicsGain: Float = 1.0f,
    val vocalsMuted: Boolean = false,
    val drumsMuted: Boolean = false,
    val harmonicsMuted: Boolean = false,
    val eqLowGain: Float = 1.0f,
    val eqMidGain: Float = 1.0f,
    val eqHighGain: Float = 1.0f,
    val filterPosition: Float = 0.0f,
    val beatFxType: DeckBeatFxType? = null,
    val beatFxWet: Float? = null,
    val beatFxDivision: BeatFxDivision? = null,
    val slipModeEnabled: Boolean? = null,
    val loopBeats: Int? = null,
    val triggerHotCueSlot: Int? = null,
    val vinylBrakeActive: Boolean? = null,
    val tempoPercent: Float? = null,
    val playState: Boolean? = null
)

@Immutable
data class RemixQuickAction(
    val id: String,
    val label: String,
    val shortSummary: String,
    val deckATarget: RemixDeckSettings,
    val deckBTarget: RemixDeckSettings,
    val crossfaderTarget: Float? = null,
    val syncBpmTargetDeck: MixerDeckId? = null,
    val applyStems: Boolean = true,
    val applyEqAndFilter: Boolean = true
)

@Immutable
data class RemixSuggestionPlan(
    val presetId100T: Long = 0L,
    val archetypeLabel: String = "100T Studio Blend",
    val summary: String = "",
    val deltaLines: List<String> = emptyList(),
    val deckATarget: RemixDeckSettings = RemixDeckSettings(),
    val deckBTarget: RemixDeckSettings = RemixDeckSettings(),
    val crossfaderTarget: Float? = null,
    val syncBpmTargetDeck: MixerDeckId? = null,
    val quickActions: List<RemixQuickAction> = emptyList(),
    val crossfaderCurveTarget: CrossfaderCurve? = null,
    val masterStereoWidthTarget: Float? = null,
    val masterClubBoostTarget: Float? = null
)

@Immutable
data class MixerAiChatMessage(
    val id: String,
    val isFromUser: Boolean,
    val text: String,
    val plan: RemixSuggestionPlan? = null,
    val autoApplied: Boolean = false
)

@Immutable
data class MixerAudioEarsTelemetry(
    val deckABassRms: Float = 0.0f,
    val deckAVocalRms: Float = 0.0f,
    val deckAHighRms: Float = 0.0f,
    val deckBBassRms: Float = 0.0f,
    val deckBVocalRms: Float = 0.0f,
    val deckBHighRms: Float = 0.0f,
    val masterBassRms: Float = 0.0f,
    val masterVocalRms: Float = 0.0f,
    val masterHighRms: Float = 0.0f,
    val masterPeak: Float = 0.0f,
    val masterHeadroomDb: Float = 18.0f,
    val beatOnsetEnergy: Float = 0.0f,
    val bassClashScore: Float = 0.0f,
    val vocalClashScore: Float = 0.0f,
    val mudScore: Float = 0.0f,
    val clipRiskScore: Float = 0.0f,
    val updateCounter: Long = 0L
)

enum class AiDjPhase(val label: String, val shortTag: String) {
    LEAD_GROOVE("Lead Groove", "GROOVE"),
    CREATIVE_MASHUP("Creative Mashup", "MASHUP"),
    HANDOFF_TRANSITION("Handoff", "HANDOFF"),
    COMPLETE_AND_SWAP("Complete & Swap", "SWAP")
}

enum class AiDjStyle(val label: String) {
    VOCAL_MASHUP("Vocal Mashup"),
    DRUM_SWAP("Drum & Bass Swap"),
    HARMONIC_LAYER("Harmonic Layer"),
    HOT_CUE_PHRASE_JUMP("Hot-Cue Phrase Jump"),
    TENSION_BUILD_DROP("Tension Build & Drop"),
    CLUB_DROP("Club Drop"),
    DEEP_FILTER_GROOVE("Deep Filter Groove"),
    HARD_CUT_SCRATCH("Hard Cut Scratch")
}

@Immutable
data class MixerAiCopilotState(
    val aiFullAccessEnabled: Boolean = false,
    val aiDjAutonomousEnabled: Boolean = false,
    val aiDjPhase: AiDjPhase = AiDjPhase.LEAD_GROOVE,
    val aiDjStyle: AiDjStyle = AiDjStyle.VOCAL_MASHUP,
    val isFloatingBoxExpanded: Boolean = true,
    val isChatOpen: Boolean = false,
    val isManifoldReady: Boolean = false,
    val manifoldMappedBytes: Int = 0,
    val lastAppliedSummary: String? = null,
    val aiThinkingLine: String = "",
    val earsTelemetry: MixerAudioEarsTelemetry = MixerAudioEarsTelemetry(),
    val trainingEpisodes: Int = 0,
    val lastMixQualityScore: Float = 0.0f,
    val activeSuggestion: RemixSuggestionPlan? = null,
    val chatHistory: List<MixerAiChatMessage> = emptyList(),
    val byokProviderId: String = "gemini",
    val byokProviderLabel: String = "Gemini",
    val hasByokKey: Boolean = false,
    val byokMaskedKey: String = "",
    val byokModelName: String = "gemini-2.5-flash",
    val byokEndpointUrl: String = "",
    val isCloudReplyLoading: Boolean = false,
    val isProbingCloudModels: Boolean = false,
    val cloudModelStatus: String? = null,
    val cloudReplyError: String? = null,
    val isCloudAiControlling: Boolean = false
) {
    val customAiModel: String get() = byokModelName
    val apiButtonLabel: String get() = if (hasByokKey) "Cloud AI" else "API"
}

@Immutable
data class SongMixerBetaState(
    val mode: HybridMixerMode = HybridMixerMode.DUAL_DECK,
    val liveDjFx: LiveDjFxState = LiveDjFxState(),
    val deckA: DeckUiState = DeckUiState(MixerDeckId.DECK_A),
    val deckB: DeckUiState = DeckUiState(MixerDeckId.DECK_B),
    val crossfader: Float = 0.0f,
    val crossfaderCurve: CrossfaderCurve = CrossfaderCurve.CONSTANT_POWER,
    val automixEnabled: Boolean = false,
    val isAutomixing: Boolean = false,
    val automixTargetDeck: MixerDeckId? = null,
    val automixProgress: Float = 0.0f,
    val masterPeakLevel: Float = 0.0f,
    val masterStereoWidth: Float = 1.0f,
    val masterClubBoost: Float = 0.0f,
    val harmonicKeyMatch: Boolean = false,
    val audioSessionId: Int = 0,
    val statusMessage: String? = null,
    val youtubeQuery: String = "",
    val youtubeActiveTab: YouTubeSearchTab = YouTubeSearchTab.FOR_YOU,
    val youtubeResults: List<YouTubeAudioTrack> = emptyList(),
    val youtubeSavedIds: Set<String> = emptySet(),
    val expandedPlaylistId: String? = null,
    val expandedPlaylistTracks: Map<String, List<YouTubeAudioTrack>> = emptyMap(),
    val loadingPlaylistIds: Set<String> = emptySet(),
    val youtubePreviewTrack: YouTubeAudioTrack? = null,
    val isYouTubePreviewLoading: Boolean = false,
    val isYouTubePreviewPlaying: Boolean = false,
    val youtubePreviewError: String? = null,
    val isSearchingYouTube: Boolean = false,
    val resolvingYouTubeTrackId: String? = null,
    val youtubeError: String? = null,
    val isOffline: Boolean = false,
    val neuralStemsEnabled: Boolean = true,
    val preferHqMdxModel: Boolean = false,
    val isNeuralModelDownloaded: Boolean = false,
    val isDownloadingNeuralModel: Boolean = false,
    val neuralModelDownloadProgress: Float = 0.0f,
    val aiRemixCoach: AiRemixCoachState = AiRemixCoachState(),
    val aiCopilot: MixerAiCopilotState = MixerAiCopilotState()
)
