package dev.phoneagent.actions

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Wraps `dispatchGesture` in a suspend function so the agent loop can await completion.
 *
 * Cancellation: Android has no "cancel gesture" API. Dispatching a new gesture cancels any
 * in-flight one, so [cancelInFlight] dispatches a 1 ms no-op stroke at a harmless point.
 * That is the fastest reliable way to abort a swipe mid-drag when the user presses STOP.
 */
class GestureController(
    private val service: AccessibilityService
) {
    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var inFlight = false

    suspend fun tap(x: Int, y: Int, durationMs: Long = 40): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return dispatch(build(path, 0, maxOf(durationMs, 1)))
    }

    suspend fun longPress(x: Int, y: Int, durationMs: Long = 700): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return dispatch(build(path, 0, durationMs))
    }

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 300): Boolean {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        return dispatch(build(path, 0, maxOf(durationMs, 50)))
    }

    /** Cancel whatever gesture is running, if any. Safe to call from any thread. */
    fun cancelInFlight() {
        if (!inFlight) return
        handler.post {
            val path = Path().apply { moveTo(0f, 0f) }
            runCatching {
                service.dispatchGesture(build(path, 0, 1), null, null)
            }
            inFlight = false
        }
    }

    private fun build(path: Path, start: Long, duration: Long): GestureDescription {
        val stroke = GestureDescription.StrokeDescription(path, start, duration)
        return GestureDescription.Builder().addStroke(stroke).build()
    }

    private suspend fun dispatch(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(description: GestureDescription?) {
                    inFlight = false
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(description: GestureDescription?) {
                    inFlight = false
                    if (cont.isActive) cont.resume(false)
                }
            }
            inFlight = true
            val accepted = runCatching {
                service.dispatchGesture(gesture, callback, handler)
            }.getOrDefault(false)

            if (!accepted) {
                inFlight = false
                if (cont.isActive) cont.resume(false)
            } else {
                cont.invokeOnCancellation { cancelInFlight() }
            }
        }
}
