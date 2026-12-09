package dev.phoneagent.desktop.proactive

/**
 * Stage 3 of the pipeline: evidence refs + freshness with honest wording.
 *
 * AC3 semantics: when there is no evidence (or none of it is fresh) the
 * assessor says so in plain words — downstream wording can never claim more
 * than the refs support.
 */
class EvidenceAssessor(
    private val freshMs: Long = 300_000,
) {
    fun assess(candidate: Candidate, nowMs: Long): AssessedCandidate {
        val refs = candidate.evidenceRefs
        if (refs.isEmpty()) {
            return AssessedCandidate(
                candidate = candidate,
                evidenceQuality = 0.0,
                evidenceFresh = false,
                evidenceNote = NO_EVIDENCE_NOTE,
            )
        }
        val freshCount = refs.count { nowMs - it.observedAtMs in 0..freshMs }
        val quality = freshCount.toDouble() / refs.size
        val allFresh = freshCount == refs.size
        val note = when {
            freshCount == 0 -> STALE_EVIDENCE_NOTE
            !allFresh -> "evidence partially stale: $freshCount of ${refs.size} ref(s) fresh"
            else -> "evidence: ${refs.size} ref(s), all fresh"
        }
        return AssessedCandidate(
            candidate = candidate,
            evidenceQuality = quality,
            evidenceFresh = allFresh,
            evidenceNote = note,
        )
    }

    companion object {
        /** Pinned AC3 wording — asserted by test, appears in jsonl rows. */
        const val NO_EVIDENCE_NOTE = "can't find evidence for this suggestion"
        const val STALE_EVIDENCE_NOTE =
            "can't find evidence: every cited reference is stale"
    }
}
