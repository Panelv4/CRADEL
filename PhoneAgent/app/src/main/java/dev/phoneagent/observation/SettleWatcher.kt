package dev.phoneagent.observation

import dev.phoneagent.service.PhoneAgentAccessibilityService

/** Event-driven quiet-window wait with a hard ceiling; a quiet UI is not proof of success. */
object SettleWatcher {
    suspend fun awaitSettled(quietMs: Long = 50, maxWaitMs: Long = 400) {
        // A short debounce only: the post-action wait is already event-driven.
        PhoneAgentAccessibilityService.windowChanges.awaitQuiet(quietMs, maxWaitMs)
    }
}
