package dev.phoneagent.desktop.intent

import dev.phoneagent.desktop.proactive.EvidenceRef

/**
 * The three §10 drift rules, as a pure scan over [IntentRegistry] state.
 * Every finding names the exact records involved and carries one evidence
 * ref per record — that is what makes a finding traceable (CHECKPOINT AC).
 *
 * Rules:
 *  1. `constraint-violating-change` — an ACTIVE record declares conflict
 *     with an ACTIVE constraint, OR an INFERENCE superseded a
 *     USER_CONFIRMED constraint (user intent silently rewritten);
 *  2. `completion-without-evidence` — a COMPLETED record with zero evidence;
 *  3. `new-requirement-vs-in-progress` — a USER_CONFIRMED objective arrived
 *     while task work is in progress and another objective is still ACTIVE.
 */
object DriftDetector {
    const val RULE_CONSTRAINT_VIOLATION = "constraint-violating-change"
    const val RULE_COMPLETION_NO_EVIDENCE = "completion-without-evidence"
    const val RULE_NEW_REQUIREMENT = "new-requirement-vs-in-progress"

    fun scan(
        registry: IntentRegistry,
        inProgress: Boolean = false,
        nowMs: Long,
    ): List<DriftFinding> {
        val all = registry.all()
        return constraintViolations(all, nowMs) +
            completionsWithoutEvidence(all, nowMs) +
            newRequirementVsWork(all, inProgress, nowMs)
    }

    private fun ref(record: IntentRecord): EvidenceRef = EvidenceRef(
        kind = "intent-record",
        id = record.id,
        observedAtMs = record.createdAtMs,
        summary = record.label(),
    )

    private fun constraintViolations(all: List<IntentRecord>, nowMs: Long): List<DriftFinding> {
        val activeConstraints = all.filter {
            it.kind == IntentKind.CONSTRAINT && it.status == IntentStatus.ACTIVE
        }.associateBy { it.id }
        val findings = mutableListOf<DriftFinding>()

        // (a) explicit conflict against a still-active constraint.
        for (record in all) {
            if (record.status != IntentStatus.ACTIVE) continue
            val hits = record.conflictsWith.filter { it in activeConstraints }
            if (hits.isEmpty()) continue
            val involved = listOfNotNull(record) + hits.mapNotNull { activeConstraints[it] }
            findings += DriftFinding(
                ruleId = RULE_CONSTRAINT_VIOLATION,
                summary = "'${record.text}' (${record.provenance}) conflicts with active " +
                    "constraint(s): " + hits.joinToString(", ") { "'${activeConstraints[it]!!.text}'" },
                evidenceRefs = involved.map { ref(it) },
                detectedAtMs = nowMs,
                involvedIntentIds = involved.map { it.id },
            )
        }

        // (b) an inference rewrote a user-confirmed constraint.
        for (record in all) {
            if (record.status != IntentStatus.ACTIVE) continue
            if (record.provenance != Provenance.INFERENCE) continue
            val oldId = record.supersedes ?: continue
            val old = all.firstOrNull { it.id == oldId } ?: continue
            if (old.kind != IntentKind.CONSTRAINT) continue
            if (old.provenance != Provenance.USER_CONFIRMED) continue
            findings += DriftFinding(
                ruleId = RULE_CONSTRAINT_VIOLATION,
                summary = "inferred record '${record.text}' superseded user-confirmed " +
                    "constraint '${old.text}' — user intent was rewritten without confirmation",
                evidenceRefs = listOf(ref(record), ref(old)),
                detectedAtMs = nowMs,
                involvedIntentIds = listOf(record.id, old.id),
            )
        }
        return findings
    }

    private fun completionsWithoutEvidence(all: List<IntentRecord>, nowMs: Long): List<DriftFinding> =
        all.filter { it.status == IntentStatus.COMPLETED && it.evidenceRefs.isEmpty() }
            .map { record ->
                DriftFinding(
                    ruleId = RULE_COMPLETION_NO_EVIDENCE,
                    summary = "'${record.text}' marked COMPLETED without any evidence ref",
                    evidenceRefs = listOf(ref(record)),
                    detectedAtMs = nowMs,
                    involvedIntentIds = listOf(record.id),
                )
            }

    private fun newRequirementVsWork(
        all: List<IntentRecord>,
        inProgress: Boolean,
        nowMs: Long,
    ): List<DriftFinding> {
        if (!inProgress) return emptyList()
        val objectives = all.filter { it.kind == IntentKind.OBJECTIVE }
        val activeBefore = objectives.filter {
            it.status == IntentStatus.ACTIVE
        }
        return objectives
            .filter {
                it.status == IntentStatus.ACTIVE &&
                    it.provenance == Provenance.USER_CONFIRMED &&
                    activeBefore.any { other -> other.id != it.id && other.createdAtMs < it.createdAtMs }
            }
            .map { fresh ->
                val older = activeBefore.filter { it.id != fresh.id && it.createdAtMs < fresh.createdAtMs }
                DriftFinding(
                    ruleId = RULE_NEW_REQUIREMENT,
                    summary = "new user-confirmed objective '${fresh.text}' arrived while " +
                        "work is in progress and ${older.size} earlier objective(s) remain " +
                        "active: " + older.joinToString(", ") { "'${it.text}'" },
                    evidenceRefs = (older + fresh).map { ref(it) },
                    detectedAtMs = nowMs,
                    involvedIntentIds = (older + fresh).map { it.id },
                )
            }
    }
}
