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

    fun requestPause() {
        _pauseEvents.value += 1
    }

    /** Called when a new run starts. */
    fun reset() {
        stopRequested = false
    }
}
