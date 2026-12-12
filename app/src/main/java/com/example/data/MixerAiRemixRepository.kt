package com.example.data

import com.example.dsp.SongMixerBetaEngine
import com.example.model.AiMixChatMessage
import com.example.model.AiRemixQuickAction
import com.example.model.AiRemixSuggestion
import com.example.model.DeckMixTarget
import com.example.model.DeckUiState
import com.example.model.MixerDeckId
import com.example.model.SongMixerBetaState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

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
 * Single repository boundary for all Song Mixer (Beta) AI Remix Coaching & Chat calls.
 *
 * When Firebase AI Logic is enabled, a Gemini-backed implementation can plug into this interface
 * with zero UI or ViewModel refactoring. When Firebase is not enabled, [PlaceholderMixerAiRemixRepository]
 * provides live on-device complementary EQ/LPF/HPF sync and clearly labeled sample AI responses.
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
 * Local/placeholder implementation used when Firebase AI Logic is not enabled.
 * Performs deterministic DSP EQ & LPF/HPF complementary matching on-device and returns
 * clearly labeled sample AI remix guidance and chat responses.
 */
class PlaceholderMixerAiRemixRepository : MixerAiRemixRepository {

    override val isCloudGeminiConnected: Boolean = false

    override fun computeLiveEqFilterSync(
        deckA: DeckUiState,
        deckB: DeckUiState,
        changedDeck: MixerDeckId,
        changedSlot: SongMixerBetaEngine.StemSlot
    ): LiveEqFilterSyncResult {
        val active = if (changedDeck == MixerDeckId.DECK_A) deckA else deckB
        val other = if (changedDeck == MixerDeckId.DECK_A) deckB else deckA

        val activeVoc = effectiveStemLevel(active, SongMixerBetaEngine.StemSlot.VOCALS)
        val activeDrm = effectiveStemLevel(active, SongMixerBetaEngine.StemSlot.DRUMS)
        val activeHrm = effectiveStemLevel(active, SongMixerBetaEngine.StemSlot.HARMONICS)

        val otherVoc = effectiveStemLevel(other, SongMixerBetaEngine.StemSlot.VOCALS)
        val otherDrm = effectiveStemLevel(other, SongMixerBetaEngine.StemSlot.DRUMS)
        val otherHrm = effectiveStemLevel(other, SongMixerBetaEngine.StemSlot.HARMONICS)

        var aLow = sanitizeGain(active.eqLowGain)
        var aMid = sanitizeGain(active.eqMidGain)
        var aHigh = sanitizeGain(active.eqHighGain)
        var aFilter = sanitizeFilter(active.filterPosition)

        var oLow = sanitizeGain(other.eqLowGain)
        var oMid = sanitizeGain(other.eqMidGain)
        var oHigh = sanitizeGain(other.eqHighGain)
        var oFilter = sanitizeFilter(other.filterPosition)

        val summary: String
        when (changedSlot) {
            SongMixerBetaEngine.StemSlot.DRUMS -> {
                if (activeDrm >= 0.75f) {
                    // Active deck carries the kick/sub groove -> carve opposite deck sub-bass & apply clean HPF
                    val push = ((activeDrm - 0.75f) / 0.75f).coerceIn(0f, 1f)
                    aLow = (1.02f + 0.14f * push).coerceIn(0.85f, 1.25f)
                    if (aFilter > 0.08f) aFilter = 0.0f
                    oLow = if (otherDrm > 0.25f) (0.72f - 0.37f * push).coerceIn(0.30f, 0.80f) else 0.85f
                    oFilter = (0.14f + 0.20f * push).coerceIn(0.10f, 0.38f)
                    summary = "Synced EQ+HPF: ${active.deckId.label} kick locked, ${other.deckId.label} Low ${formatPct(oLow)} & HPF +${formatFilter(oFilter)}"
                } else {
                    // Active deck pulled drums back -> restore opposite deck sub-bass punch and clear HPF
                    aLow = (0.45f + activeDrm * 0.6f).coerceIn(0.35f, 0.90f)
                    aFilter = (0.24f * (1f - activeDrm / 0.75f)).coerceIn(0.08f, 0.30f)
                    oLow = 1.08f
                    if (oFilter > 0f) oFilter = 0.0f
                    summary = "Synced EQ+HPF: ${active.deckId.label} HPF +${formatFilter(aFilter)}, ${other.deckId.label} Low restored to ${formatPct(oLow)}"
                }
            }

            SongMixerBetaEngine.StemSlot.VOCALS -> {
                if (activeVoc >= 0.75f) {
                    // Active deck vocal spotlight -> carve complementary Mid pocket & subtle LPF on opposite deck
                    val push = ((activeVoc - 0.75f) / 0.75f).coerceIn(0f, 1f)
                    aMid = (1.06f + 0.12f * push).coerceIn(0.95f, 1.22f)
                    aFilter = if (activeDrm < 0.35f) (0.10f + 0.08f * push) else 0.0f
                    oMid = if (otherVoc > 0.20f) (0.78f - 0.22f * push).coerceIn(0.50f, 0.85f) else 0.88f
                    oHigh = (0.94f - 0.10f * push).coerceIn(0.78f, 0.98f)
                    oFilter = (-0.10f - 0.14f * push).coerceIn(-0.30f, -0.06f)
                    summary = "Synced EQ+LPF: ${active.deckId.label} vocal pocket +${formatDeltaPct(aMid - 1f)}, ${other.deckId.label} Mid ${formatPct(oMid)} & LPF ${formatFilter(oFilter)}"
                } else {
                    // Active deck vocals ducked/muted -> open opposite deck Mid clarity
                    aMid = (0.72f + activeVoc * 0.32f).coerceIn(0.60f, 0.96f)
                    oMid = 1.08f
                    oHigh = 1.04f
                    if (oFilter < 0f) oFilter = 0.0f
                    summary = "Synced EQ+Filter: ${active.deckId.label} Mid trimmed, ${other.deckId.label} vocal pocket opened (${formatPct(oMid)})"
                }
            }

            SongMixerBetaEngine.StemSlot.HARMONICS -> {
                if (activeHrm >= 0.75f) {
                    // Active deck synths/chords forward -> trim opposite deck highs & add velvet LPF
                    val push = ((activeHrm - 0.75f) / 0.75f).coerceIn(0f, 1f)
                    aHigh = (1.04f + 0.12f * push).coerceIn(0.95f, 1.20f)
                    oHigh = if (otherHrm > 0.25f) (0.86f - 0.18f * push).coerceIn(0.62f, 0.90f) else 0.92f
                    oFilter = (-0.08f - 0.14f * push).coerceIn(-0.26f, -0.05f)
                    summary = "Synced EQ+LPF: ${active.deckId.label} HRM shimmer ${formatPct(aHigh)}, ${other.deckId.label} High ${formatPct(oHigh)} & LPF ${formatFilter(oFilter)}"
                } else {
                    aHigh = (0.70f + activeHrm * 0.35f).coerceIn(0.62f, 0.96f)
                    oHigh = 1.06f
                    if (oFilter < 0f) oFilter = 0.0f
                    summary = "Synced EQ+Filter: ${active.deckId.label} HRM tamed, ${other.deckId.label} High opened to ${formatPct(oHigh)}"
                }
            }
        }

        return if (changedDeck == MixerDeckId.DECK_A) {
            LiveEqFilterSyncResult(
                deckAEqLow = aLow,
                deckAEqMid = aMid,
                deckAEqHigh = aHigh,
                deckAFilter = aFilter,
                deckBEqLow = oLow,
                deckBEqMid = oMid,
                deckBEqHigh = oHigh,
                deckBFilter = oFilter,
                summary = summary
            )
        } else {
            LiveEqFilterSyncResult(
                deckAEqLow = oLow,
                deckAEqMid = oMid,
                deckAEqHigh = oHigh,
                deckAFilter = oFilter,
                deckBEqLow = aLow,
                deckBEqMid = aMid,
                deckBEqHigh = aHigh,
                deckBFilter = aFilter,
                summary = summary
            )
        }
    }

    override suspend fun suggestRemixAdjustments(
        state: SongMixerBetaState,
        changedDeck: MixerDeckId?,
        changedSlot: SongMixerBetaEngine.StemSlot?
    ): AiRemixSuggestion {
        val d1 = state.deckA
        val d2 = state.deckB
        val d1Voc = effectiveStemLevel(d1, SongMixerBetaEngine.StemSlot.VOCALS)
        val d1Drm = effectiveStemLevel(d1, SongMixerBetaEngine.StemSlot.DRUMS)
        val d1Hrm = effectiveStemLevel(d1, SongMixerBetaEngine.StemSlot.HARMONICS)
        val d2Voc = effectiveStemLevel(d2, SongMixerBetaEngine.StemSlot.VOCALS)
        val d2Drm = effectiveStemLevel(d2, SongMixerBetaEngine.StemSlot.DRUMS)
        val d2Hrm = effectiveStemLevel(d2, SongMixerBetaEngine.StemSlot.HARMONICS)

        val focusDeck = changedDeck ?: if (state.crossfader <= 0f) MixerDeckId.DECK_A else MixerDeckId.DECK_B

        // Compute ideal target mix for the current two-song state
        val recommendedPair: Pair<DeckMixTarget, DeckMixTarget>
        val headline: String
        val reason: String

        when {
            changedSlot == SongMixerBetaEngine.StemSlot.VOCALS || (d1Voc > 0.7f && d2Voc > 0.7f) -> {
                val leadIsA = focusDeck == MixerDeckId.DECK_A
                val leadTarget = DeckMixTarget(
                    vocalsGain = 1.18f,
                    drumsGain = 0.25f,
                    harmonicsGain = 0.72f,
                    eqLowGain = 0.55f,
                    eqMidGain = 1.14f,
                    eqHighGain = 1.05f,
                    filterPosition = 0.14f
                )
                val bedTarget = DeckMixTarget(
                    vocalsGain = 0.12f,
                    drumsGain = 1.12f,
                    harmonicsGain = 1.04f,
                    eqLowGain = 1.08f,
                    eqMidGain = 0.74f,
                    eqHighGain = 0.92f,
                    filterPosition = -0.14f
                )
                recommendedPair = if (leadIsA) leadTarget to bedTarget else bedTarget to leadTarget
                val leadLabel = if (leadIsA) "Deck 1" else "Deck 2"
                val bedLabel = if (leadIsA) "Deck 2" else "Deck 1"
                headline = "Vocal Pocket Mashup ($leadLabel Lead)"
                reason = "Carves competing vocals on $bedLabel (-88%) and aligns Mid EQ + HPF/LPF so $leadLabel vocals ride cleanly over $bedLabel's groove."
            }

            changedSlot == SongMixerBetaEngine.StemSlot.DRUMS || (d1Drm > 0.75f && d2Drm > 0.75f) -> {
                val kickIsA = focusDeck == MixerDeckId.DECK_A
                val kickTarget = DeckMixTarget(
                    vocalsGain = 0.85f,
                    drumsGain = 1.18f,
                    harmonicsGain = 0.92f,
                    eqLowGain = 1.10f,
                    eqMidGain = 0.96f,
                    eqHighGain = 1.02f,
                    filterPosition = 0.0f
                )
                val topTarget = DeckMixTarget(
                    vocalsGain = 1.08f,
                    drumsGain = 0.15f,
                    harmonicsGain = 1.02f,
                    eqLowGain = 0.35f,
                    eqMidGain = 1.08f,
                    eqHighGain = 1.05f,
                    filterPosition = 0.26f
                )
                recommendedPair = if (kickIsA) kickTarget to topTarget else topTarget to kickTarget
                val kickLabel = if (kickIsA) "Deck 1" else "Deck 2"
                val topLabel = if (kickIsA) "Deck 2" else "Deck 1"
                headline = "Zero-Clash Kick & Bass Lock ($kickLabel Drums)"
                reason = "Pulls $topLabel Drums to 15% with Low EQ 35% + HPF +0.26 so only $kickLabel drives the sub-bass."
            }

            else -> {
                val leadIsA = focusDeck == MixerDeckId.DECK_A
                val primaryTarget = DeckMixTarget(
                    vocalsGain = 1.10f,
                    drumsGain = 1.05f,
                    harmonicsGain = 1.08f,
                    eqLowGain = 1.04f,
                    eqMidGain = 1.06f,
                    eqHighGain = 1.06f,
                    filterPosition = 0.0f
                )
                val blendTarget = DeckMixTarget(
                    vocalsGain = 0.25f,
                    drumsGain = 0.55f,
                    harmonicsGain = 0.92f,
                    eqLowGain = 0.48f,
                    eqMidGain = 0.82f,
                    eqHighGain = 0.84f,
                    filterPosition = 0.18f
                )
                recommendedPair = if (leadIsA) primaryTarget to blendTarget else blendTarget to primaryTarget
                headline = "Harmonic Dual-Track Glue"
                reason = "Matches Low/Mid/High EQ & HPF across both decks so harmonics layer smoothly without phase mud."
            }
        }

        val (targetA, targetB) = recommendedPair
        val deltaLines = buildDeltaLines(d1, d2, targetA, targetB, d1Voc, d1Drm, d1Hrm, d2Voc, d2Drm, d2Hrm)
        val quickActions = buildQuickActions(targetA, targetB)

        return AiRemixSuggestion(
            headline = headline,
            reason = reason,
            deltaLines = deltaLines,
            deckATarget = targetA,
            deckBTarget = targetB,
            quickActions = quickActions,
            isSamplePlaceholder = true
        )
    }

    override suspend fun sendChatMessage(
        userMessage: String,
        state: SongMixerBetaState,
        history: List<AiMixChatMessage>
    ): AiMixChatReply {
        val q = userMessage.trim().lowercase(Locale.US)
        val d1Name = state.deckA.trackTitle.ifBlank { "Deck 1" }
        val d2Name = state.deckB.trackTitle.ifBlank { "Deck 2" }
        val bpmNote = if (state.deckA.isLoaded && state.deckB.isLoaded) {
            val diff = abs(state.deckA.effectiveBpm - state.deckB.effectiveBpm)
            if (diff > 1.5f) {
                " Tip: Tap SYNC first (${state.deckA.effectiveBpm.roundToInt()} vs ${state.deckB.effectiveBpm.roundToInt()} BPM)."
            } else {
                " BPMs are tightly aligned (~${state.deckA.effectiveBpm.roundToInt()} BPM)."
            }
        } else {
            ""
        }

        val (body, action) = when {
            q.contains("reset") || q.contains("flat") || q.contains("normal") || q.contains("clear") -> {
                val resetAction = buildResetAction()
                "Resetting both \"$d1Name\" and \"$d2Name\" back to unity 100% VOC/DRM/HRM, flat EQ, and centered 0.0 filter gives you a clean slate.$bpmNote" to resetAction
            }

            q.contains("vocal") || q.contains("acapella") || q.contains("mashup") || q.contains("sing") -> {
                val deck2Lead = q.contains("deck 2") || q.contains("d2") || q.contains("second")
                val actionVocal = buildVocalMashupAction(leadIsDeckA = !deck2Lead)
                val lead = if (deck2Lead) d2Name else d1Name
                val bed = if (deck2Lead) d1Name else d2Name
                "To make \"$lead\" vocals pop over \"$bed\": boost lead VOC to 120% with HPF +0.16 to clear rumble, cut bed VOC to 10%, dip bed Mid EQ to 72%, and keep bed DRM at 112% for punch.$bpmNote" to actionVocal
            }

            q.contains("bass") || q.contains("mud") || q.contains("kick") || q.contains("drum") || q.contains("punch") -> {
                val deck1Drums = q.contains("deck 1") || q.contains("d1") || q.contains("first")
                val actionDrums = buildDrumSwapAction(drumsOnDeckA = deck1Drums)
                val drumDeck = if (deck1Drums) d1Name else d2Name
                val topDeck = if (deck1Drums) d2Name else d1Name
                "To eliminate muddy low-end clash: lock \"$drumDeck\" DRM at 118% (Low EQ 110%, Filter 0.0) and pull \"$topDeck\" DRM down to 12% with Low EQ 32% and HPF +0.28.$bpmNote" to actionDrums
            }

            q.contains("drop") || q.contains("build") || q.contains("tension") || q.contains("hype") || q.contains("filter") || q.contains("hpf") || q.contains("lpf") -> {
                val dropAction = buildDropBuildAction()
                "For a festival-style build into the drop: sweep Deck 1 HPF up to +0.42 while holding VOC at 115% and cutting Low EQ to 40%, while warming Deck 2 HRM at 105% with gentle LPF -0.18 ready to slam in.$bpmNote" to dropAction
            }

            else -> {
                val blendAction = buildSmoothBlendAction()
                "For a clean, club-ready remix of \"$d1Name\" + \"$d2Name\": keep Deck 1 VOC 110% / DRM 105% / HRM 95%, duck Deck 2 VOC to 20% and Low EQ to 48% with HPF +0.20 so melodies weave smoothly without colliding.$bpmNote" to blendAction
            }
        }

        return AiMixChatReply(
            text = "[Sample AI • Enable Firebase for live Gemini]\n$body",
            suggestedAction = action,
            isSamplePlaceholder = true
        )
    }

    private fun buildDeltaLines(
        d1: DeckUiState,
        d2: DeckUiState,
        targetA: DeckMixTarget,
        targetB: DeckMixTarget,
        curD1Voc: Float,
        curD1Drm: Float,
        curD1Hrm: Float,
        curD2Voc: Float,
        curD2Drm: Float,
        curD2Hrm: Float
    ): List<String> {
        val d1Line = String.format(
            Locale.US,
            "D1: VOC %s (%d%%) • DRM %s (%d%%) • HRM %s (%d%%) • %s",
            formatDeltaPct(targetA.vocalsGain - curD1Voc),
            (targetA.vocalsGain * 100f).roundToInt(),
            formatDeltaPct(targetA.drumsGain - curD1Drm),
            (targetA.drumsGain * 100f).roundToInt(),
            formatDeltaPct(targetA.harmonicsGain - curD1Hrm),
            (targetA.harmonicsGain * 100f).roundToInt(),
            formatFilterLabel(targetA.filterPosition)
        )
        val d2Line = String.format(
            Locale.US,
            "D2: VOC %s (%d%%) • DRM %s (%d%%) • HRM %s (%d%%) • %s",
            formatDeltaPct(targetB.vocalsGain - curD2Voc),
            (targetB.vocalsGain * 100f).roundToInt(),
            formatDeltaPct(targetB.drumsGain - curD2Drm),
            (targetB.drumsGain * 100f).roundToInt(),
            formatDeltaPct(targetB.harmonicsGain - curD2Hrm),
            (targetB.harmonicsGain * 100f).roundToInt(),
            formatFilterLabel(targetB.filterPosition)
        )
        val eqLine = String.format(
            Locale.US,
            "EQ Sync: D1 L/M/H %d/%d/%d%%  |  D2 L/M/H %d/%d/%d%%",
            (targetA.eqLowGain * 100f).roundToInt(),
            (targetA.eqMidGain * 100f).roundToInt(),
            (targetA.eqHighGain * 100f).roundToInt(),
            (targetB.eqLowGain * 100f).roundToInt(),
            (targetB.eqMidGain * 100f).roundToInt(),
            (targetB.eqHighGain * 100f).roundToInt()
        )
        return listOf(d1Line, d2Line, eqLine)
    }

    private fun buildQuickActions(
        liveTargetA: DeckMixTarget,
        liveTargetB: DeckMixTarget
    ): List<AiRemixQuickAction> = listOf(
        AiRemixQuickAction(
            id = "apply_live_sync",
            label = "Apply AI Mix",
            deltaSummary = "Applies exact recommended VOC/DRM/HRM + EQ + LPF/HPF sync",
            deckATarget = liveTargetA,
            deckBTarget = liveTargetB
        ),
        buildVocalMashupAction(leadIsDeckA = true),
        buildDrumSwapAction(drumsOnDeckA = false),
        buildSmoothBlendAction(),
        buildDropBuildAction(),
        buildResetAction()
    )

    private fun buildVocalMashupAction(leadIsDeckA: Boolean): AiRemixQuickAction {
        val lead = DeckMixTarget(
            vocalsGain = 1.20f,
            drumsGain = 0.18f,
            harmonicsGain = 0.65f,
            eqLowGain = 0.45f,
            eqMidGain = 1.15f,
            eqHighGain = 1.06f,
            filterPosition = 0.16f
        )
        val bed = DeckMixTarget(
            vocalsGain = 0.10f,
            drumsGain = 1.12f,
            harmonicsGain = 1.05f,
            eqLowGain = 1.08f,
            eqMidGain = 0.72f,
            eqHighGain = 0.92f,
            filterPosition = -0.14f
        )
        return AiRemixQuickAction(
            id = if (leadIsDeckA) "vocal_mashup_d1" else "vocal_mashup_d2",
            label = if (leadIsDeckA) "Vocal Mashup" else "D2 Vocal Lead",
            deltaSummary = if (leadIsDeckA) "D1 VOC 120% + HPF • D2 Inst 112% + LPF" else "D2 VOC 120% + HPF • D1 Inst 112% + LPF",
            deckATarget = if (leadIsDeckA) lead else bed,
            deckBTarget = if (leadIsDeckA) bed else lead
        )
    }

    private fun buildDrumSwapAction(drumsOnDeckA: Boolean): AiRemixQuickAction {
        val drumsDeck = DeckMixTarget(
            vocalsGain = 0.75f,
            drumsGain = 1.18f,
            harmonicsGain = 0.85f,
            eqLowGain = 1.10f,
            eqMidGain = 0.94f,
            eqHighGain = 1.02f,
            filterPosition = 0.0f
        )
        val topDeck = DeckMixTarget(
            vocalsGain = 1.10f,
            drumsGain = 0.12f,
            harmonicsGain = 1.05f,
            eqLowGain = 0.32f,
            eqMidGain = 1.08f,
            eqHighGain = 1.06f,
            filterPosition = 0.28f
        )
        return AiRemixQuickAction(
            id = if (drumsOnDeckA) "drum_swap_d1" else "drum_swap_d2",
            label = "Drum Swap",
            deltaSummary = if (drumsOnDeckA) "D1 DRM 118% • D2 DRM 12% + HPF +0.28" else "D2 DRM 118% • D1 DRM 12% + HPF +0.28",
            deckATarget = if (drumsOnDeckA) drumsDeck else topDeck,
            deckBTarget = if (drumsOnDeckA) topDeck else drumsDeck
        )
    }

    private fun buildSmoothBlendAction(): AiRemixQuickAction = AiRemixQuickAction(
        id = "smooth_blend",
        label = "Clean Blend",
        deltaSummary = "D1 Lead 110% • D2 VOC 20% + Low 48% + HPF +0.20",
        deckATarget = DeckMixTarget(
            vocalsGain = 1.10f,
            drumsGain = 1.05f,
            harmonicsGain = 0.95f,
            eqLowGain = 1.05f,
            eqMidGain = 1.04f,
            eqHighGain = 1.02f,
            filterPosition = 0.0f
        ),
        deckBTarget = DeckMixTarget(
            vocalsGain = 0.20f,
            drumsGain = 0.50f,
            harmonicsGain = 0.96f,
            eqLowGain = 0.48f,
            eqMidGain = 0.84f,
            eqHighGain = 0.88f,
            filterPosition = 0.20f
        )
    )

    private fun buildDropBuildAction(): AiRemixQuickAction = AiRemixQuickAction(
        id = "drop_build",
        label = "Drop Build",
        deltaSummary = "D1 VOC 115% + HPF +0.42 • D2 HRM 105% + LPF -0.18",
        deckATarget = DeckMixTarget(
            vocalsGain = 1.15f,
            drumsGain = 0.45f,
            harmonicsGain = 0.85f,
            eqLowGain = 0.40f,
            eqMidGain = 1.10f,
            eqHighGain = 1.08f,
            filterPosition = 0.42f
        ),
        deckBTarget = DeckMixTarget(
            vocalsGain = 0.15f,
            drumsGain = 0.90f,
            harmonicsGain = 1.05f,
            eqLowGain = 0.95f,
            eqMidGain = 0.82f,
            eqHighGain = 0.86f,
            filterPosition = -0.18f
        )
    )

    private fun buildResetAction(): AiRemixQuickAction = AiRemixQuickAction(
        id = "reset_unity",
        label = "Reset Mix",
        deltaSummary = "D1 & D2 VOC/DRM/HRM 100% • Flat EQ • Filter 0.0",
        deckATarget = DeckMixTarget(),
        deckBTarget = DeckMixTarget()
    )

    private fun effectiveStemLevel(deck: DeckUiState, slot: SongMixerBetaEngine.StemSlot): Float {
        val anySolo = deck.vocalsSolo || deck.drumsSolo || deck.harmonicsSolo
        return when (slot) {
            SongMixerBetaEngine.StemSlot.VOCALS -> when {
                deck.vocalsMuted -> 0f
                anySolo -> if (deck.vocalsSolo) deck.vocalsGain else 0f
                else -> deck.vocalsGain
            }
            SongMixerBetaEngine.StemSlot.DRUMS -> when {
                deck.drumsMuted -> 0f
                anySolo -> if (deck.drumsSolo) deck.drumsGain else 0f
                else -> deck.drumsGain
            }
            SongMixerBetaEngine.StemSlot.HARMONICS -> when {
                deck.harmonicsMuted -> 0f
                anySolo -> if (deck.harmonicsSolo) deck.harmonicsGain else 0f
                else -> deck.harmonicsGain
            }
        }.coerceIn(0f, SongMixerBetaEngine.MAX_STEM_GAIN)
    }

    private fun sanitizeGain(v: Float): Float =
        if (v.isFinite()) v.coerceIn(0.25f, 1.35f) else 1.0f

    private fun sanitizeFilter(v: Float): Float =
        if (v.isFinite()) v.coerceIn(-0.65f, 0.65f) else 0.0f

    private fun formatPct(v: Float): String = "${(v * 100f).roundToInt()}%"

    private fun formatDeltaPct(delta: Float): String {
        val pct = (delta * 100f).roundToInt()
        return if (pct >= 0) "+$pct%" else "$pct%"
    }

    private fun formatFilter(pos: Float): String =
        String.format(Locale.US, "%.2f", abs(pos))

    private fun formatFilterLabel(pos: Float): String = when {
        pos > 0.03f -> String.format(Locale.US, "HPF +%.2f", pos)
        pos < -0.03f -> String.format(Locale.US, "LPF -%.2f", abs(pos))
        else -> "FLT OFF"
    }
}
