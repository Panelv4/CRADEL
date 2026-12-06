package dev.phoneagent.observation

import dev.phoneagent.service.PhoneAgentAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Waits for the UI to stop changing before the next observation.
 *
 * Debounce rule: after an action, wait until no accessibility event has arrived for
 * [quietMs], with a hard [maxWaitMs] ceiling. Waiting for the remaining quiet interval rather
 * than polling every 50 ms removes periodic wakeups without weakening the quiet-window check.
 */
object SettleWatcher {

    suspend fun awaitSettled(quietMs: Long = 250, maxWaitMs: Long = 3000) {
        if (quietMs <= 0 || maxWaitMs <= 0) return
        val deadline = System.currentTimeMillis() + maxWaitMs
        withTimeoutOrNull(maxWaitMs) {
            while (System.currentTimeMillis() < deadline) {
                val last = PhoneAgentAccessibilityService.lastEventAt.value
                val since = System.currentTimeMillis() - last
                if (since >= quietMs) return@withTimeoutOrNull
                val remaining = (quietMs - since).coerceAtLeast(1)
                val untilDeadline = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
                delay(minOf(remaining, untilDeadline))
            }
        }
    }

    /**
     * After an unchanged verification snapshot, wait briefly for a *new* accessibility event.
     * If one arrives, wait for the resulting UI transition to settle; otherwise skip a duplicate
     * tree walk. This is intentionally bounded because unchanged is a valid action outcome.
     */
    suspend fun awaitNewEvent(maxWaitMs: Long = 200, quietMs: Long = 250): Boolean {
        if (maxWaitMs <= 0) return false
        val baseline = PhoneAgentAccessibilityService.eventCount.value
        val eventArrived = withTimeoutOrNull(maxWaitMs) {
            PhoneAgentAccessibilityService.eventCount.first { it > baseline }
        } != null
        if (eventArrived) awaitSettled(quietMs = quietMs, maxWaitMs = 3000)
        return eventArrived
    }
}
