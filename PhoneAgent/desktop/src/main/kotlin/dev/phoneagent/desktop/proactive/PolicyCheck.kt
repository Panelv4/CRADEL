package dev.phoneagent.desktop.proactive

import dev.phoneagent.desktop.context.ContextPermissionRegistry

/**
 * Stage 4 of the pipeline: the existing observation-permission surface
 * (Stage 1 registry) gates whether a candidate may even be considered.
 * A candidate whose evidence cites a context provider that is no longer
 * permitted (never granted, revoked, or observe=false) is policy-blocked —
 * suggestions may not lean on data the user has withdrawn (AC1 carry-over).
 */
class PolicyCheck(
    private val permissions: ContextPermissionRegistry,
) {
    /** null = allowed; otherwise the block reason recorded in the decision. */
    fun check(candidate: Candidate, nowMs: Long): String? {
        for (ref in candidate.evidenceRefs) {
            if (ref.kind == "context-record") {
                val permission = permissions.get(ref.id)
                if (permission == null || !permission.permits(nowMs)) {
                    return "evidence provider '${ref.id}' is not permitted at $nowMs"
                }
            }
        }
        return null
    }
}
