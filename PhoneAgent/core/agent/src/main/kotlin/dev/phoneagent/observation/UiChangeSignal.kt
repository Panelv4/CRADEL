package dev.phoneagent.observation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bounded, conflated invalidation signal. It carries no UI contents or node handles.
 * A revision is a hint that a previously read snapshot may be stale, not proof that
 * the UI changed (platform events can be noisy or missing).
 */
class UiChangeSignal(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    data class Revision(val number: Long, val eventAtMs: Long?)

    private val mutable = MutableStateFlow(Revision(0, null))
    val revisions: StateFlow<Revision> = mutable.asStateFlow()

    /** Called for relevant platform events and connection lifecycle changes. */
    @Synchronized
    fun invalidate() {
        val previous = mutable.value
        mutable.value = Revision(previous.number + 1, nowMs())
    }

    /** False means a new event has arrived; true is not a guarantee of freshness. */
    fun isCurrent(revision: Revision): Boolean = mutable.value.number == revision.number

    /** Wake when a newer event arrives, including one emitted before subscription. */
    suspend fun awaitAfter(number: Long, timeoutMs: Long): Boolean {
        require(timeoutMs > 0)
        return withTimeoutOrNull(timeoutMs) {
            revisions.first { it.number != number }
            true
        } ?: false
    }

    enum class QuietResult { QUIET, TIMED_OUT }

    /**
     * Wait until no event has arrived for quietMs, or until maxWaitMs elapses. No
     * polling task or per-event queue is created. Callers must still obtain a fresh
     * snapshot, apply screen policy, and validate an action against the current state.
     */
    suspend fun awaitQuiet(quietMs: Long, maxWaitMs: Long): QuietResult {
        require(quietMs >= 0 && maxWaitMs > 0)
        return withTimeoutOrNull(maxWaitMs) {
            while (true) {
                val revision = mutable.value
                val last = revision.eventAtMs ?: return@withTimeoutOrNull QuietResult.QUIET
                val since = (nowMs() - last).coerceAtLeast(0L)
                val remaining = quietMs - since
                if (remaining <= 0) {
                    // An event can arrive between the read and the clock check.
                    if (isCurrent(revision)) return@withTimeoutOrNull QuietResult.QUIET
                    continue
                }
                withTimeoutOrNull(remaining) {
                    revisions.first { it.number != revision.number }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            QuietResult.QUIET
        } ?: QuietResult.TIMED_OUT
    }
}
