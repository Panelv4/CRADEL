package dev.phoneagent.actions

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import dev.phoneagent.observation.Rect2
import dev.phoneagent.observation.UiTreeBuilder
import dev.phoneagent.shizuku.ShizukuPolicy
import dev.phoneagent.shizuku.ShizukuSupport
import kotlinx.coroutines.delay

/**
 * Turns an [Action] into a device side effect and reports what happened.
 *
 * Every result says which strategy actually fired, because "tap_node fell back to raw
 * coordinates" is exactly the kind of thing the audit log must record (raw taps are the least
 * reliable action type).
 *
 * The executor never decides whether an action is *allowed*; policy runs before this class.
 */
class ActionExecutor(
    private val service: AccessibilityService,
    private val treeBuilder: UiTreeBuilder,
    private val launcher: AppLauncher
) {
    val gestures = GestureController(service)
    val textInput = TextInput(service)

    sealed interface Result {
        data class Ok(val detail: String, val changedScreen: Boolean = false) : Result
        data class Failed(val reason: String) : Result
        data object Cancelled : Result
    }

    suspend fun execute(action: Action): Result = when (action) {
        is Action.Tap -> tap(action.x, action.y)
        is Action.TapNode -> tapNode(action.nodeId)
        is Action.Swipe -> swipe(action)
        is Action.Scroll -> scroll(action)
        is Action.TypeText -> typeText(action)
        is Action.Press -> press(action.button)
        is Action.OpenApp -> openApp(action.packageOrName)
        is Action.OpenUrl -> openUrl(action.url)
        is Action.Wait -> { delay(action.ms); Result.Ok("Waited ${action.ms} ms") }
        is Action.AskUser -> Result.Ok("Awaiting user input: ${action.question}")
        is Action.Done -> Result.Ok("Task finished: ${action.summary}")
        is Action.Fail -> Result.Ok("Task failed: ${action.reason}")
        // P5-3: not a device action — the loop handles the capture via its hook;
        // reaching the executor means the hook already fired (no gesture to run).
        is Action.RequestScreenshot -> Result.Ok("Screenshot will be captured for the next observation")
        // P4: read_file never touches the accessibility tree — AgentRuntime routes it
        // to the file-inspection path before this executor. Reaching here is a wiring bug.
        is Action.ReadFile -> Result.Failed(
            "read_file is handled by the file-inspection path, not the accessibility executor."
        )
    }

    // ---------------------------------------------------------------- taps and gestures

    private suspend fun tap(x: Int, y: Int): Result {
        if (!inScreen(x, y)) {
            return Result.Failed("tap ($x,$y) is outside the screen ${screenWidth()}x${screenHeight()}.")
        }
        val ok = gestures.tap(x, y)
        return if (ok) Result.Ok("tapped raw coordinates ($x,$y)")
        else Result.Failed("The system rejected the tap gesture (another gesture in flight?).")
    }

    /** Preferred path: resolve the node id from the last snapshot and click it directly. */
    private suspend fun tapNode(nodeId: String): Result {
        val node = treeBuilder.lastIndex[nodeId]
            ?: return Result.Failed(
                "Node $nodeId is not in the current snapshot. Re-read the screen and use a node id " +
                    "from the latest list (ids change when the screen changes)."
            )

        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return Result.Ok("clicked node $nodeId via ACTION_CLICK")
        }

        // Not clickable itself: walk up to the nearest clickable ancestor, which is how
        // list rows and cards usually behave.
        var parent = node.parent
        var hops = 0
        while (parent != null && hops < 6) {
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return Result.Ok("clicked clickable ancestor of node $nodeId (ACTION_CLICK)")
            }
            parent = parent.parent
            hops += 1
        }

        // Last resort: tap its centre. Still better than asking the model for coordinates.
        val b: Rect2 = nodeBounds(node)
        if (b.isEmpty) {
            return Result.Failed("Node $nodeId has no usable bounds; cannot tap it.")
        }
        val ok = gestures.tap(b.centerX, b.centerY)
        return if (ok) {
            Result.Ok("ACTION_CLICK rejected, tapped node $nodeId centre (${b.centerX},${b.centerY})")
        } else {
            Result.Failed("Could not activate node $nodeId (click rejected, gesture failed).")
        }
    }

    private suspend fun swipe(a: Action.Swipe): Result {
        if (!inScreen(a.x1, a.y1) || !inScreen(a.x2, a.y2)) {
            return Result.Failed("swipe coordinates are outside the screen ${screenWidth()}x${screenHeight()}.")
        }
        val ok = gestures.swipe(a.x1, a.y1, a.x2, a.y2, a.durationMs)
        return if (ok) Result.Ok("swiped (${a.x1},${a.y1}) -> (${a.x2},${a.y2}) in ${a.durationMs} ms")
        else Result.Failed("The system rejected the swipe gesture.")
    }

    private suspend fun scroll(a: Action.Scroll): Result {
        val node = a.nodeId?.let { treeBuilder.lastIndex[it] }
        val virtual = when (a.direction) {
            "down" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "up" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> null
        }

        if (node != null && virtual != null && node.isScrollable) {
            var ok = true
            repeat(a.amount) {
                if (!node.performAction(virtual)) ok = false
            }
            if (ok) return Result.Ok("scrolled ${a.nodeId} ${a.direction} x${a.amount} via ACTION_SCROLL")
        }

        // Gesture fallback: a drag across the middle of the screen. The direction
        // semantics live in ScrollGeometry so the contract is JVM-unit-tested (§30).
        val w = screenWidth()
        val h = screenHeight()
        val cx = w / 2
        val cy = h / 2
        val span = (h * 0.28).toInt()
        val gesture = ScrollGeometry.scrollToGesture(a.direction, cx, cy, span)
        var allOk = true
        repeat(a.amount) {
            if (!gestures.swipe(gesture.x1, gesture.y1, gesture.x2, gesture.y2, 260)) allOk = false
            delay(120)
        }
        return if (allOk) Result.Ok("scrolled screen ${a.direction} x${a.amount} by drag gesture")
        else Result.Failed("Swipe gesture for scrolling was rejected.")
    }

    // ---------------------------------------------------------------- text

    private fun typeText(a: Action.TypeText): Result {
        val target = a.nodeId?.let { treeBuilder.lastIndex[it] }
        return when (val outcome = textInput.setText(target, a.text)) {
            is TextInput.Outcome.Success -> Result.Ok(
                "typed ${a.text.length} chars into ${a.nodeId ?: "the focused field"}"
            )
            is TextInput.Outcome.Failure -> Result.Failed(outcome.reason)
        }
    }

    // ---------------------------------------------------------------- global actions

    private fun press(button: String): Result {
        if (button == "enter") return pressEnter()
        val globalAction = when (button) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "lock" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            else -> return Result.Failed("Unknown press button \"$button\".")
        }
        return if (service.performGlobalAction(globalAction)) {
            Result.Ok("pressed $button", changedScreen = true)
        } else {
            Result.Failed("The system refused the $button global action.")
        }
    }

    /**
     * Enter has no GLOBAL_ACTION_* equivalent. Two explicit paths, and the result says
     * which one fired (never a silent no-op):
     *  1. ACTION_IME_ENTER on the focused field — the normal "type a query, hit enter" flow.
     *  2. Shizuku `input keyevent 66` — allow-listed by ShizukuPolicy, only when granted.
     */
    private fun pressEnter(): Result {
        val focused = service.rootInActiveWindow
            ?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        // ACTION_IME_ENTER exists only as an AccessibilityAction (added API 30 = minSdk).
        val imeEnter = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        if (focused != null && focused.performAction(imeEnter)) {
            return Result.Ok("pressed enter (IME action on the focused field)", changedScreen = true)
        }
        val validation = ShizukuPolicy.validateKeyEvent("enter")
        if (validation is ShizukuPolicy.Validation.Ok) {
            val out = ShizukuSupport.runCommand(validation.command.argv)
            if (out != null) {
                return Result.Ok("pressed enter (Shizuku keyevent)", changedScreen = true)
            }
        }
        return Result.Failed(
            "Enter could not be delivered: no focused field accepted the IME action and " +
                "Shizuku is not available. Tap the input field first, or set up Shizuku."
        )
    }

    private fun openApp(target: String): Result = when (val r = launcher.resolve(target)) {
        is AppLauncher.Resolution.Found ->
            if (launcher.launch(r.packageName)) {
                Result.Ok("launched ${r.label} (${r.packageName})", changedScreen = true)
            } else {
                Result.Failed("Found ${r.label} but it refused to launch.")
            }
        is AppLauncher.Resolution.Ambiguous ->
            Result.Failed(
                "Several apps match \"$target\": ${r.candidates.joinToString(", ")}. " +
                    "Use a more specific name or the package id."
            )
        AppLauncher.Resolution.NotFound ->
            Result.Failed("No launchable app matches \"$target\".")
    }

    private fun openUrl(url: String): Result =
        if (launcher.openUrl(url)) Result.Ok("opened $url", changedScreen = true)
        else Result.Failed("No app could handle $url.")

    // ---------------------------------------------------------------- helpers

    private fun nodeBounds(node: AccessibilityNodeInfo): Rect2 {
        val r = android.graphics.Rect()
        node.getBoundsInScreen(r)
        return Rect2(r.left, r.top, r.right, r.bottom)
    }

    private fun screenWidth(): Int = service.resources.displayMetrics.widthPixels

    private fun screenHeight(): Int = service.resources.displayMetrics.heightPixels

    private fun inScreen(x: Int, y: Int): Boolean =
        x in 0..screenWidth() && y in 0..screenHeight()

    /** Monotonic clock used by tests/diagnostics to reason about gesture serialization. */
    fun now(): Long = SystemClock.uptimeMillis()
}
