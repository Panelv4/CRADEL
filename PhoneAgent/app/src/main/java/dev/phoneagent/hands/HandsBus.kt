package dev.phoneagent.hands

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Fire-and-forget bus carrying [HandActionEvent]s from the real execution path to the
 * hands overlay.
 *
 * Invariants (covered by unit tests):
 *  - [emit] never throws and never blocks the caller: device execution must NEVER be
 *    delayed by decorative animation work.
 *  - Events are delivered to listeners synchronously in emission order; the Android
 *    listener immediately posts to the main thread, so the agent thread does no UI work.
 *  - There is no replay buffer: a listener attached later does not receive old events,
 *    so the hands can never animate an action that finished before they existed.
 *
 * The ONLY callers of [emit] are the real execution path (ActionExecutor / TextInput,
 * after the OS call succeeded) and the real run lifecycle (AgentService). Nothing else
 * may emit — that is the structural guarantee that the hands never simulate an action
 * the agent has not performed.
 */
object HandsBus {

    private val listeners = CopyOnWriteArrayList<(HandActionEvent) -> Unit>()

    fun addListener(listener: (HandActionEvent) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (HandActionEvent) -> Unit) {
        listeners.remove(listener)
    }

    /** Emit a real performed-action event. Safe from any thread, never throws. */
    fun emit(event: HandActionEvent) {
        for (listener in listeners) {
            try {
                listener(event)
            } catch (_: Throwable) {
                // A broken listener must never break device execution.
            }
        }
    }

    /** Test seam: number of attached listeners. */
    fun listenerCount(): Int = listeners.size
}
