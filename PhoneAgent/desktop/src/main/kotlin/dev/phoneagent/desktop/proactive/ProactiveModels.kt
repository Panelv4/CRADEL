package dev.phoneagent.desktop.proactive

/**
 * CHECKPOINT 3 data model (directive §6/§7): the opportunity pipeline's
 * staged, immutable records. Every stage transforms one of these into the
 * next, so each stage is separately testable and every decision is a value
 * that can be written to `suggestions.jsonl` verbatim.
 *
 * Pure JVM — no `android.*` imports (desktop gate).
 */

/** What produced a signal. */
enum class SignalKind {
    /** Loop lifecycle/event lines (includes check-pending / blocker markers). */
    LOOP_EVENT,
    /** Task-state snapshot deltas. */
    TASK_STATE,
    /** Context-provider changes (Stage 1 records appearing/changing). */
    PROVIDER_DELTA,
    /** Cross-device or local agent messages (Stage 4 substrate). */
    AGENT_MESSAGE,
}

/**
 * One observed event worth considering. [groupKey] lets rules correlate
 * related signals (repeated blockers, check pairs) independently of ids.
 */
data class Signal(
    val id: String,
    val kind: SignalKind,
    val source: String,
    val observedAtMs: Long,
    val payload: String,
    val groupKey: String = id,
)

/** A provenance pointer into something that already exists (AC8 evidence). */
data class EvidenceRef(
    /** "context-record" | "signal" | "contract-file" | "outcome" … */
    val kind: String,
    val id: String,
    val observedAtMs: Long,
    val summary: String,
)

/** Deterministic rule output, before evidence/policy/decision stages. */
data class Candidate(
    /** Stable identity for dedup/dismissal memory: ruleId + subject. */
    val id: String,
    val ruleId: String,
    val category: String,
    val title: String,
    val detail: String,
    val evidenceRefs: List<EvidenceRef>,
    val generatedAtMs: Long,
    /** Prior confidence: deterministic rules = 1.0; model reasoning < 1.0. */
    val reliability: Double,
    /** True when produced by the optional model reasoner (labeled, AC6). */
    val fromModel: Boolean = false,
)

/** Evidence stage output: quality + freshness + the honest wording (AC3). */
data class AssessedCandidate(
    val candidate: Candidate,
    /** Fraction of evidence refs still fresh, 0..1. */
    val evidenceQuality: Double,
    /** All refs present AND fresh. */
    val evidenceFresh: Boolean,
    /** Human wording; carries the "can't find evidence" semantics. */
    val evidenceNote: String,
)

/** Decision reason codes (directive §7 vocabulary). */
enum class ReasonCode(val decision: String) {
    SURFACED("surfaced"),
    DEFERRED_QUIET_HOURS("deferred"),
    DEFERRED_COOLDOWN("deferred"),
    SUPPRESSED_DUPLICATE("suppressed"),
    SUPPRESSED_DISMISSED_BEFORE("suppressed"),
    SUPPRESSED_FOCUS_MODE("suppressed"),
    SUPPRESSED_CATEGORY_DISABLED("suppressed"),
    SUPPRESSED_POLICY("suppressed"),
    SUPPRESSED_LOW_SCORE("suppressed"),
    EXPIRED_STALE_CONTEXT("expired_stale_context"),
}

/** One pipeline decision — the row shape written to suggestions.jsonl. */
data class Decision(
    val suggestionId: String,
    val candidateId: String,
    val ruleId: String,
    val category: String,
    val title: String,
    val detail: String,
    val evidenceRefs: List<EvidenceRef>,
    val evidenceNote: String,
    val reasonCode: ReasonCode,
    val score: Double,
    val decidedAtMs: Long,
    val fromModel: Boolean,
)

/** What the user (or silence) did with a surfaced suggestion. */
enum class OutcomeKind { ACCEPTED, DISMISSED, DEFERRED, IGNORED }

data class OutcomeRecord(
    val suggestionId: String,
    val candidateId: String,
    val category: String,
    val kind: OutcomeKind,
    val atMs: Long,
)

/** Everything a pipeline run reads — constructed by the caller, testable. */
data class PipelineInput(
    val nowMs: Long,
    val signals: List<Signal> = emptyList(),
    /** Current Stage 1 context records (stale ones should already be filtered). */
    val context: List<dev.phoneagent.desktop.context.ContextRecord> = emptyList(),
    /** Contract files present on disk (name → present), for contract-drift. */
    val contractFilesPresent: Set<String> = emptySet(),
    /** Contract files the desktop shell expects, for contract-drift. */
    val contractFilesExpected: Set<String> = emptySet(),
)

/** Tunables for the decision stage (directive §7). */
data class EngineConfig(
    val scoreThreshold: Double = 0.6,
    val cooldownMs: Long = 300_000,
    val dedupWindowMs: Long = 600_000,
    /** Hours (0..23, local) during which nothing is surfaced. */
    val quietHours: Set<Int> = emptySet(),
    val focusMode: Boolean = false,
    val disabledCategories: Set<String> = emptySet(),
    /** Evidence freshness window for the assessor. */
    val evidenceFreshMs: Long = 300_000,
)
