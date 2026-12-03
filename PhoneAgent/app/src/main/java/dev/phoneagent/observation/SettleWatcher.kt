package dev.phoneagent.observation

import dev.phoneagent.service.PhoneAgentAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Waits for the UI to stop changing before the next observation.
 *
 * Debounce rule: after an action, wait until no accessibility event has arrived for
 * [quietMs], with a hard [maxWaitMs] ceiling. This is what stops the agent from reading a
 * half-drawn screen and concluding "nothing happened".
 */
object SettleWatcher {

    suspend fun awaitSettled(quietMs: Long = 250, maxWaitMs: Long = 3000) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        withTimeoutOrNull(maxWaitMs) {
            while (System.currentTimeMillis() < deadline) {
                val last = PhoneAgentAccessibilityService.lastEventAt.value
                val since = System.currentTimeMillis() - last
                if (since >= quietMs) return@withTimeoutOrNull
                delay(50)
            }
        }
    }
}
