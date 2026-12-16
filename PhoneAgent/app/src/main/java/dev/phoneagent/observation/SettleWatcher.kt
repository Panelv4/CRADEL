package dev.phoneagent.observation

import dev.phoneagent.service.PhoneAgentAccessibilityService

/** Event-driven quiet-window wait with a hard ceiling; a quiet UI is not proof of success. */
object SettleWatcher {
    suspend fun awaitSettled(quietMs: Long = 250, maxWaitMs: Long = 3000) {
        PhoneAgentAccessibilityService.uiChanges.awaitQuiet(quietMs, maxWaitMs)
    }
}
