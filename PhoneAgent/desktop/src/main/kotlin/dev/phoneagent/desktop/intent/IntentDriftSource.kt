package dev.phoneagent.desktop.intent

import dev.phoneagent.desktop.proactive.Candidate
import dev.phoneagent.desktop.proactive.CandidateSource
import dev.phoneagent.desktop.proactive.PipelineInput

/**
 * Bridge from guardian findings into the Stage 2 opportunity pipeline: every
 * [DriftFinding] becomes a deterministic [Candidate] whose evidence refs
 * point at the exact intent records — the "candidate source with evidence
 * refs" the plan requires, consumed by CandidateGenerator via
 * [CandidateSource] (additive: existing pipelines without this source are
 * unchanged).
 */
class IntentDriftSource(
    private val registry: IntentRegistry,
    private val inProgress: () -> Boolean = { false },
) : CandidateSource {

    override fun candidates(input: PipelineInput): List<Candidate> =
        DriftDetector.scan(registry, inProgress(), input.nowMs).map { finding ->
            Candidate(
                id = "intent-drift:${finding.ruleId}:${finding.involvedIntentIds.joinToString(",")}",
                ruleId = "intent-drift:${finding.ruleId}",
                category = "intent",
                title = driftTitle(finding.ruleId),
                detail = finding.summary,
                evidenceRefs = finding.evidenceRefs,
                generatedAtMs = input.nowMs,
                reliability = 1.0,
            )
        }

    private fun driftTitle(ruleId: String): String = when (ruleId) {
        DriftDetector.RULE_CONSTRAINT_VIOLATION -> "Intent drift: constraint may be violated"
        DriftDetector.RULE_COMPLETION_NO_EVIDENCE -> "Intent drift: completion without evidence"
        DriftDetector.RULE_NEW_REQUIREMENT -> "Intent drift: new requirement during active work"
        else -> "Intent drift"
    }
}

/** Findings → the traceable candidate form (used by tests and the source). */
fun DriftFinding.toCandidate(nowMs: Long): Candidate = Candidate(
    id = "intent-drift:$ruleId:${involvedIntentIds.joinToString(",")}",
    ruleId = "intent-drift:$ruleId",
    category = "intent",
    title = when (ruleId) {
        DriftDetector.RULE_CONSTRAINT_VIOLATION -> "Intent drift: constraint may be violated"
        DriftDetector.RULE_COMPLETION_NO_EVIDENCE -> "Intent drift: completion without evidence"
        DriftDetector.RULE_NEW_REQUIREMENT -> "Intent drift: new requirement during active work"
        else -> "Intent drift"
    },
    detail = summary,
    evidenceRefs = evidenceRefs,
    generatedAtMs = nowMs,
    reliability = 1.0,
)
