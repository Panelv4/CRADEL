package dev.phoneagent.desktop.proactive

/**
 * Stage 1 of the pipeline: gate for loop events, task state, provider deltas,
 * and agent messages with **per-key debouncing** — the same logical signal
 * re-fired inside the window is dropped so downstream stages never see the
 * burst (AC4 noise suppression starts here).
 */
class SignalIntake(
    private val debounceMs: Long = 1_000,
) {
    private val lastAccepted = HashMap<String, Long>()

    /**
     * Returns the signal when it passes the debounce window for its identity
     * (kind + source + id), or null when the SAME signal is re-fired inside
     * the window. Distinct events that merely share a groupKey (repeated
     * blockers) are NOT debounced — the rules need to see them.
     * Time is injected so tests never sleep.
     */
    fun offer(signal: Signal, nowMs: Long): Signal? {
        val key = "${signal.kind}:${signal.source}:${signal.id}"
        val previous = lastAccepted[key]
        if (previous != null && nowMs - previous < debounceMs) {
            return null
        }
        lastAccepted[key] = nowMs
        return signal
    }

    /** Keeps the map bounded across long runs. */
    fun forget(olderThanMs: Long) {
        lastAccepted.entries.removeIf { it.value < olderThanMs }
    }
}
