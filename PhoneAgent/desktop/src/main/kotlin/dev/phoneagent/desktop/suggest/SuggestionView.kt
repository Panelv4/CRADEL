package dev.phoneagent.desktop.suggest

import dev.phoneagent.desktop.proactive.Decision
import dev.phoneagent.desktop.proactive.ReasonCode

/**
 * Text-first rendering with the §8 wording rules ENFORCED BY SHAPE and by
 * test: specific (title + detail + rule/category), evidence-based (refs or
 * the pinned can't-find-evidence note — never more than the refs support),
 * and asks before acting (the closing line states that nothing runs until
 * approval).
 */
object SuggestionView {

    fun render(decision: Decision): String = buildString {
        appendLine(
            "Suggestion ${decision.suggestionId} " +
                "[${decision.ruleId}/${decision.category}] " +
                "score=${"%.2f".format(decision.score)}",
        )
        appendLine("  ${decision.title}")
        appendLine("  ${decision.detail}")
        if (decision.evidenceRefs.isNotEmpty()) {
            appendLine("  Evidence (${decision.evidenceRefs.size}):")
            decision.evidenceRefs.forEach { ref ->
                appendLine("    - ${ref.kind} '${ref.id}': ${ref.summary}")
            }
        }
        appendLine("  ${decision.evidenceNote}")
        appendLine(
            "  Reply: accept | dismiss | defer | evidence | why | follow-up — " +
                "nothing runs until you approve a prepared proposal.",
        )
    }.trimEnd()

    fun renderHeld(count: Int, reason: String): String =
        if (count <= 0) {
            ""
        } else {
            "$count suggestion(s) held by surface control '$reason' " +
                "(pause/mute/quiet-hours/frequency)"
        }

    fun renderProposal(proposal: PreparedProposal): String = buildString {
        appendLine("Prepared proposal for ${proposal.suggestionId} (awaiting approval — no action taken):")
        appendLine("  ${proposal.summary}")
        proposal.plan.forEachIndexed { index, step ->
            appendLine("  ${index + 1}. $step")
        }
        append("  requiresApproval=${proposal.requiresApproval}")
    }.trimEnd()

    fun renderWhy(decision: Decision): String = buildString {
        append("why ${decision.suggestionId}: reason=${decision.reasonCode.name.lowercase()}")
        append(" decision=${decision.reasonCode.decision}")
        append(" score=${"%.2f".format(decision.score)}")
        append(" rule=${decision.ruleId}")
        if (decision.fromModel) append(" source=model(labeled)")
        append(" | ${decision.evidenceNote}")
        if (decision.reasonCode == ReasonCode.SURFACED) {
            append(" | evidence-backed and inside thresholds")
        }
    }
}
