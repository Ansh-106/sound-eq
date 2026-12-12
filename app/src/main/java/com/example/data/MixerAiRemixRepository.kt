package com.example.data

import com.example.dsp.RemixCopilotManifold100T
import com.example.dsp.SongMixerBetaEngine
import com.example.model.AiMixChatMessage
import com.example.model.AiRemixQuickAction
import com.example.model.AiRemixSuggestion
import com.example.model.DeckMixTarget
import com.example.model.DeckUiState
import com.example.model.MixerDeckId
import com.example.model.RemixDeckSettings
import com.example.model.RemixQuickAction
import com.example.model.SongMixerBetaState
import java.io.Closeable
import java.io.File

/**
 * Deterministic real-time complementary EQ (Low/Mid/High) + LPF/HPF filter sync result
 * computed whenever the user adjusts VOC, DRM, or HRM on either deck.
 */
data class LiveEqFilterSyncResult(
    val deckAEqLow: Float,
    val deckAEqMid: Float,
    val deckAEqHigh: Float,
    val deckAFilter: Float,
    val deckBEqLow: Float,
    val deckBEqMid: Float,
    val deckBEqHigh: Float,
    val deckBFilter: Float,
    val summary: String
)

data class AiMixChatReply(
    val text: String,
    val suggestedAction: AiRemixQuickAction?,
    val isSamplePlaceholder: Boolean
)

/**
 * Repository boundary for Song Mixer (Beta) AI Remix Coaching & Chat calls.
 *
 * Delegates all EQ/LPF/HPF sync, suggestions, and offline chat directly to
 * [RemixCopilotManifold100T] so there is a single local source of truth with zero cloud calls.
 */
interface MixerAiRemixRepository {
    val isCloudGeminiConnected: Boolean

    fun computeLiveEqFilterSync(
        deckA: DeckUiState,
        deckB: DeckUiState,
        changedDeck: MixerDeckId,
        changedSlot: SongMixerBetaEngine.StemSlot
    ): LiveEqFilterSyncResult

    suspend fun suggestRemixAdjustments(
        state: SongMixerBetaState,
        changedDeck: MixerDeckId?,
        changedSlot: SongMixerBetaEngine.StemSlot?
    ): AiRemixSuggestion

    suspend fun sendChatMessage(
        userMessage: String,
        state: SongMixerBetaState,
        history: List<AiMixChatMessage>
    ): AiMixChatReply
}

/**
 * Thin compatibility adapter backed by [RemixCopilotManifold100T].
 * Eliminates duplicate remix heuristics while preserving compatibility with existing unit tests.
 */
class PlaceholderMixerAiRemixRepository(
    injectedManifold: RemixCopilotManifold100T? = null
) : MixerAiRemixRepository, Closeable {

    private val manifoldLock = Any()

    @Volatile
    private var manifold: RemixCopilotManifold100T? = injectedManifold

    val isManifoldOpen: Boolean
        get() = manifold != null

    /**
     * Explicitly opens (or returns the already-open) local 100T remix manifold.
     * Avoids creating a `java.io.tmpdir` manifold eagerly during repository construction.
     */
    fun open(
        bankDir: File = File(System.getProperty("java.io.tmpdir") ?: ".", "studio_eq_remix_100t")
    ): RemixCopilotManifold100T = synchronized(manifoldLock) {
        manifold ?: RemixCopilotManifold100T(bankDir).also { manifold = it }
    }

    override val isCloudGeminiConnected: Boolean = false

    override fun computeLiveEqFilterSync(
        deckA: DeckUiState,
        deckB: DeckUiState,
        changedDeck: MixerDeckId,
        changedSlot: SongMixerBetaEngine.StemSlot
    ): LiveEqFilterSyncResult {
        val plan = open().solveRemixPlan(
            deckA = deckA,
            deckB = deckB,
            crossfader = 0f,
            changedDeck = changedDeck,
            changedSlot = changedSlot
        )
        return LiveEqFilterSyncResult(
            deckAEqLow = plan.deckATarget.eqLowGain,
            deckAEqMid = plan.deckATarget.eqMidGain,
            deckAEqHigh = plan.deckATarget.eqHighGain,
            deckAFilter = plan.deckATarget.filterPosition,
            deckBEqLow = plan.deckBTarget.eqLowGain,
            deckBEqMid = plan.deckBTarget.eqMidGain,
            deckBEqHigh = plan.deckBTarget.eqHighGain,
            deckBFilter = plan.deckBTarget.filterPosition,
            summary = plan.summary
        )
    }

    override suspend fun suggestRemixAdjustments(
        state: SongMixerBetaState,
        changedDeck: MixerDeckId?,
        changedSlot: SongMixerBetaEngine.StemSlot?
    ): AiRemixSuggestion {
        val plan = open().solveRemixPlan(
            deckA = state.deckA,
            deckB = state.deckB,
            crossfader = state.crossfader,
            changedDeck = changedDeck,
            changedSlot = changedSlot
        )
        val deckATarget = plan.deckATarget.toDeckMixTarget()
        val deckBTarget = plan.deckBTarget.toDeckMixTarget()
        val quickActions = plan.quickActions.map { it.toAiRemixQuickAction() }
        return AiRemixSuggestion(
            headline = plan.archetypeLabel,
            reason = plan.summary,
            deltaLines = plan.deltaLines,
            deckATarget = deckATarget,
            deckBTarget = deckBTarget,
            quickActions = quickActions,
            isSamplePlaceholder = false
        )
    }

    override suspend fun sendChatMessage(
        userMessage: String,
        state: SongMixerBetaState,
        history: List<AiMixChatMessage>
    ): AiMixChatReply {
        val resolution = open().parseRemixChatPrompt(
            rawPrompt = userMessage,
            deckA = state.deckA,
            deckB = state.deckB,
            crossfader = state.crossfader
        )
        val plan = resolution.plan
        val suggestedAction = AiRemixQuickAction(
            id = "apply_100t_${plan.presetId100T}",
            label = plan.archetypeLabel,
            deltaSummary = plan.summary,
            deckATarget = plan.deckATarget.toDeckMixTarget(),
            deckBTarget = plan.deckBTarget.toDeckMixTarget()
        )
        return AiMixChatReply(
            text = resolution.replyText,
            suggestedAction = suggestedAction,
            isSamplePlaceholder = false
        )
    }

    override fun close() {
        synchronized(manifoldLock) {
            runCatching { manifold?.close() }
            manifold = null
        }
    }

    private fun RemixDeckSettings.toDeckMixTarget(): DeckMixTarget = DeckMixTarget(
        vocalsGain = vocalsGain,
        drumsGain = drumsGain,
        harmonicsGain = harmonicsGain,
        vocalsMuted = vocalsMuted,
        drumsMuted = drumsMuted,
        harmonicsMuted = harmonicsMuted,
        eqLowGain = eqLowGain,
        eqMidGain = eqMidGain,
        eqHighGain = eqHighGain,
        filterPosition = filterPosition
    )

    private fun RemixQuickAction.toAiRemixQuickAction(): AiRemixQuickAction = AiRemixQuickAction(
        id = id,
        label = label,
        deltaSummary = shortSummary,
        deckATarget = deckATarget.toDeckMixTarget(),
        deckBTarget = deckBTarget.toDeckMixTarget()
    )
}
