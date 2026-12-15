package dev.phoneagent.desktop.proactive

/**
 * Stage 6 of the pipeline: what happened to surfaced suggestions.
 *
 * Invariants (directive §7):
 *  - **silence ≠ consent** — a suggestion with no recorded outcome is
 *    PENDING, never accepted; only an explicit ACCEPTED record counts;
 *  - dismissal memory persists (bounded) and feeds SUPPRESSED_DISMISSED_BEFORE;
 *  - IGNORED is its own outcome, distinct from DISMISSED and from silence.
 */
class OutcomeTracker(
    private val maxEntries: Int = 500,
) {
    private val records = ArrayDeque<OutcomeRecord>()

    @Synchronized
    fun record(outcome: OutcomeRecord) {
        records.addLast(outcome)
        while (records.size > maxEntries) {
            records.removeFirst()
        }
    }

    @Synchronized
    fun outcomeFor(suggestionId: String): OutcomeRecord? =
        records.lastOrNull { it.suggestionId == suggestionId }

    /** Explicit-only: silence (no record) is NOT acceptance. */
    @Synchronized
    fun isAccepted(suggestionId: String): Boolean =
        outcomeFor(suggestionId)?.kind == OutcomeKind.ACCEPTED

    @Synchronized
    fun wasDismissed(candidateId: String): Boolean =
        records.any {
            it.candidateId == candidateId && it.kind == OutcomeKind.DISMISSED
        }

    @Synchronized
    fun snapshot(): List<OutcomeRecord> = records.toList()
}
