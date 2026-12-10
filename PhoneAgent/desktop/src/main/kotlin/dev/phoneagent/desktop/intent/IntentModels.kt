package dev.phoneagent.desktop.intent

import dev.phoneagent.desktop.proactive.EvidenceRef

/**
 * CHECKPOINT 6 data model (directive §10): the intent guardian — ONE
 * registry of typed intent records, nothing else. Every record states who
 * established it (user-confirmed vs inference) so drift findings can be
 * traced back to their basis. Pure JVM, no `android.*` (desktop gate).
 */

/** Who established the record — the §10 honesty distinction. */
enum class Provenance { USER_CONFIRMED, INFERENCE }

enum class IntentKind { OBJECTIVE, DECISION, CONSTRAINT }

enum class IntentStatus { ACTIVE, SUPERSEDED, COMPLETED, WITHDRAWN }

data class IntentRecord(
    val id: String,
    val kind: IntentKind,
    val text: String,
    val provenance: Provenance,
    val status: IntentStatus,
    val createdAtMs: Long,
    val updatedAtMs: Long = createdAtMs,
    /** Evidence backing the record itself (who confirmed, what showed it). */
    val evidenceRefs: List<EvidenceRef> = emptyList(),
    /** Ids of ACTIVE constraints this record declares conflict with. */
    val conflictsWith: Set<String> = emptySet(),
    /** Set when this record replaced an earlier one. */
    val supersedes: String? = null,
    /** Where the record came from (suggestion id, message id, user utterance). */
    val sourceRef: String? = null,
) {
    fun label(): String = "[${kind.name}/$provenance/${status.name}] $text"
}

/** A traceable drift detection — always carries evidence refs (AC8-style). */
data class DriftFinding(
    /** One of DriftDetector.RULE_*. */
    val ruleId: String,
    val summary: String,
    val evidenceRefs: List<EvidenceRef>,
    val detectedAtMs: Long,
    val involvedIntentIds: List<String>,
)
