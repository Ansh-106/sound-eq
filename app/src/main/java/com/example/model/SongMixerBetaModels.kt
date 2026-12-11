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
    val stemSeparationLabel: String? = null
) {
    val effectiveBpm: Float
        get() = (detectedBpm * (1.0f + tempoPercent / 100.0f)).coerceIn(50f, 220f)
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
    val audioSessionId: Int = 0,
    val statusMessage: String? = null,
    val youtubeQuery: String = "",
    val youtubeResults: List<YouTubeAudioTrack> = emptyList(),
    val isSearchingYouTube: Boolean = false,
    val resolvingYouTubeTrackId: String? = null,
    val youtubeError: String? = null,
    val isOffline: Boolean = false,
    val neuralStemsEnabled: Boolean = true,
    val isNeuralModelDownloaded: Boolean = false,
    val isDownloadingNeuralModel: Boolean = false,
    val neuralModelDownloadProgress: Float = 0.0f
)
