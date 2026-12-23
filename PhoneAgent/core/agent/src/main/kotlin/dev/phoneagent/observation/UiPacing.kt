package dev.phoneagent.observation

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Event-driven replacement for a fixed sleep after an action: returns as soon as
 * [eventWait] reports a UI event newer than [revision], and never later than
 * [capMs]. With no event source it is a plain delay. A hint, not verification.
 */
suspend fun awaitUiUpdate(
    revision: Long,
    capMs: Long,
    eventWait: (suspend (revision: Long, timeoutMs: Long) -> Boolean)?,
) {
    if (capMs <= 0) return
    if (eventWait == null) {
        delay(capMs)
        return
    }
    withTimeoutOrNull(capMs) {
        if (!eventWait(revision, capMs)) awaitCancellation()
    }
}
