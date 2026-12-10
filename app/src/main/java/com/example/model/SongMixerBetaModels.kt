package com.example.model

import androidx.compose.runtime.Immutable

enum class MixerDeckId(val label: String, val shortLabel: String) {
    DECK_A("Deck A", "A"),
    DECK_B("Deck B", "B");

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
    FAST_CUT("cut", "Fast Cut"),
    BASS_SWAP("bass_swap", "Bass-Swap");

    companion object {
        fun fromId(id: String?): CrossfaderCurve =
            entries.firstOrNull { it.id == id } ?: CONSTANT_POWER
    }
}

@Immutable
data class OnlineTrackCandidate(
    val id: Long,
    val title: String,
    val artist: String,
    val previewUrl: String,
    val durationSec: Int = 30,
    val bpm: Float? = null
)

@Immutable
data class MixHelperSuggestion(
    val sourceLabel: String,
    val isOnlineEnriched: Boolean,
    val recommendedCurve: CrossfaderCurve,
    val recommendedTransitionSec: Int,
    val bpmCompatibilityScore: Int,
    val suggestedTempoSyncPercent: Float,
    val stemTransitionHint: String,
    val summary: String
)

@Immutable
data class DeckUiState(
    val deckId: MixerDeckId,
    val trackTitle: String = "",
    val isLoaded: Boolean = false,
    val isLoading: Boolean = false,
    val isOnlineSource: Boolean = false,
    val isPlaying: Boolean = false,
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
    val peakLevel: Float = 0.0f
) {
    val effectiveBpm: Float
        get() = (detectedBpm * (1.0f + tempoPercent / 100.0f)).coerceIn(50f, 220f)
}

@Immutable
data class SongMixerBetaState(
    val deckA: DeckUiState = DeckUiState(MixerDeckId.DECK_A),
    val deckB: DeckUiState = DeckUiState(MixerDeckId.DECK_B),
    val crossfader: Float = 0.0f,
    val crossfaderCurve: CrossfaderCurve = CrossfaderCurve.CONSTANT_POWER,
    val automixEnabled: Boolean = false,
    val isAutomixing: Boolean = false,
    val automixTargetDeck: MixerDeckId? = null,
    val automixProgress: Float = 0.0f,
    val masterPeakLevel: Float = 0.0f,
    val audioSessionId: Int = 0,
    val isOnlineAvailable: Boolean = false,
    val onlineSearchLoading: Boolean = false,
    val onlineSearchResults: List<OnlineTrackCandidate> = emptyList(),
    val mixSuggestionLoading: Boolean = false,
    val activeMixSuggestion: MixHelperSuggestion? = null,
    val statusMessage: String? = null
)
