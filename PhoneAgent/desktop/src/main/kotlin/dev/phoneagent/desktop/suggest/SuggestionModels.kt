package dev.phoneagent.desktop.suggest

import dev.phoneagent.desktop.proactive.Decision
import dev.phoneagent.desktop.proactive.EvidenceRef
import dev.phoneagent.desktop.proactive.OutcomeRecord
import dev.phoneagent.desktop.proactive.Signal

/**
 * CHECKPOINT 4 data model (directive §8): text-first suggestion surface.
 *
 * Standing invariant (AC5): **a suggestion never authorizes action** — the
 * only response to `accept` is a [PreparedProposal] with
 * `requiresApproval = true`; nothing in this package can execute anything
 * (no surface, no runner, no backend references by construction).
 */
data class SurfaceConfig(
    /** Hours (0..23, local) the surface itself stays silent. */
    val quietHours: Set<Int> = emptySet(),
    /** Max suggestions shown per rolling window (frequency control, §8). */
    val maxPerWindow: Int = 3,
    val windowMs: Long = 3_600_000,
    /** Default mute length when the user does not give minutes. */
    val defaultMuteMs: Long = 30 * 60_000,
)

/** Parsed user commands (terminal surface, §8). */
sealed interface SuggestionCommand {
    data class Accept(val suggestionId: String? = null) : SuggestionCommand
    data class Dismiss(val suggestionId: String? = null) : SuggestionCommand
    data class Defer(val suggestionId: String? = null) : SuggestionCommand
    data class Evidence(val suggestionId: String? = null) : SuggestionCommand
    data class Why(val suggestionId: String? = null) : SuggestionCommand
    data class FollowUp(val suggestionId: String? = null) : SuggestionCommand
    data object Pause : SuggestionCommand
    data object Resume : SuggestionCommand
    data class Mute(val minutes: Long? = null) : SuggestionCommand
    data object Unmute : SuggestionCommand
    data object ListSuggestions : SuggestionCommand
    data object Help : SuggestionCommand
    data object Quit : SuggestionCommand
    data class Unknown(val raw: String) : SuggestionCommand
}

/**
 * The prepare-only artifact of `accept` (AC5): a review plan routed through
 * the existing approval flow. ALWAYS requires approval — there is no
 * code path in this package that turns a proposal into an executed action.
 */
data class PreparedProposal(
    val suggestionId: String,
    val candidateId: String,
    val title: String,
    val summary: String,
    val plan: List<String>,
    val evidenceRefs: List<EvidenceRef>,
    val requiresApproval: Boolean = true,
    val preparedAtMs: Long,
)

/** One command's effect: text back to the user plus optional bookkeeping. */
data class CommandResponse(
    val text: String,
    val outcome: OutcomeRecord? = null,
    val proposal: PreparedProposal? = null,
    val followUpSignal: Signal? = null,
    val stateChanged: Boolean = false,
    val quit: Boolean = false,
)

/** Result of one pipeline pass through the surface. */
data class SurfaceTurn(
    val rendered: List<String>,
    val heldCount: Int,
    val decisions: List<Decision>,
) {
    val hasSuggestions: Boolean get() = rendered.isNotEmpty()
}
