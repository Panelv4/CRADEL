package dev.phoneagent.ui.stop

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The kill switch, shared by the floating overlay, the notification, the run screen and the
 * guarded runner.
 *
 * Deliberately a plain object with a flag rather than a flow-only design: the guarded runner
 * needs a synchronous, allocation-free answer on the hot path.
 */
object StopStore {

    @Volatile
    private var stopRequested: Boolean = false

    private val _stopEvents = MutableStateFlow(0)
    /** Bumped on every STOP; collectors cancel their run when it changes. */
    val stopEvents: StateFlow<Int> = _stopEvents.asStateFlow()

    private val _pauseEvents = MutableStateFlow(0)
    val pauseEvents: StateFlow<Int> = _pauseEvents.asStateFlow()

    fun isStopRequested(): Boolean = stopRequested

    fun requestStop() {
        stopRequested = true
        _stopEvents.value += 1
    }

    @Volatile
    private var lastUserTouchMs: Long = 0L

    fun controlRevision(): Long = _pauseEvents.value.toLong()

    fun requestPause() {
        lastUserTouchMs = System.currentTimeMillis()
        _pauseEvents.value += 1
    }

    /** True for ~1.5s after the human grabbed the screen — agent yields the pointer. */
    fun userHasControl(): Boolean {
        val t = lastUserTouchMs
        return t > 0L && System.currentTimeMillis() - t < 1_500L
    }

    /** Called when a new run starts. */
    fun reset() {
        stopRequested = false
        lastUserTouchMs = 0L
    }
}
