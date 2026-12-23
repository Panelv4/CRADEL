package dev.phoneagent.actions

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Calendar
import dev.phoneagent.hands.HandEvents
import dev.phoneagent.hands.HandsBus
import dev.phoneagent.hands.ScreenRect
import dev.phoneagent.observation.Rect2
import dev.phoneagent.observation.UiTreeBuilder
import dev.phoneagent.shizuku.ShizukuPolicy
import dev.phoneagent.shizuku.ShizukuSupport
import kotlinx.coroutines.delay
import dev.phoneagent.observation.awaitUiUpdate
import dev.phoneagent.service.PhoneAgentAccessibilityService

/**
 * Turns an [Action] into a device side effect and reports what happened.
 *
 * Every result says which strategy actually fired, because "tap_node fell back to raw
 * coordinates" is exactly the kind of thing the audit log must record (raw taps are the least
 * reliable action type).
 *
 * The executor never decides whether an action is *allowed*; policy runs before this class.
 *
 * Miniature hands: after every REAL successful device action, a fire-and-forget event is
 * emitted on [HandsBus] carrying the exact coordinates/bounds the OS received. The emit is
 * non-blocking and can never delay or change execution, and it happens strictly after the
 * action ran — the hands never depict an action that was not performed.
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
        // Tier-1 tools: the native tool layer runs these through OS APIs/intents. If the
        // router handed one to this executor the tool layer is not registered — fail
        // honestly instead of attempting UI traversal for a non-UI action.
        is Action.SearchContacts, is Action.SendSms, is Action.SendWhatsApp -> Result.Failed(
            "${action.name} is handled by the native tool layer, not the accessibility executor."
        )
        is Action.SetAlarm -> setAlarm(action)
        is Action.CreateEvent -> createEvent(action)
    }

    // ---------------------------------------------------------------- taps and gestures

    private suspend fun tap(x: Int, y: Int): Result {
        if (!inScreen(x, y)) {
            return Result.Failed("tap ($x,$y) is outside the screen ${screenWidth()}x${screenHeight()}.")
        }
        val ok = gestures.tap(x, y)
        if (ok) HandsBus.emit(HandEvents.tapAt(x, y))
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
            val b = nodeBounds(node)
            HandsBus.emit(HandEvents.tapAt(b.centerX, b.centerY, b.toScreenRect()))
            return Result.Ok("clicked node $nodeId via ACTION_CLICK")
        }

        // Not clickable itself: walk up to the nearest clickable ancestor, which is how
        // list rows and cards usually behave.
        var parent = node.parent
        var hops = 0
        while (parent != null && hops < 6) {
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                val b = nodeBounds(parent)
                HandsBus.emit(HandEvents.tapAt(b.centerX, b.centerY, b.toScreenRect()))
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
        if (ok) HandsBus.emit(HandEvents.tapAt(b.centerX, b.centerY, b.toScreenRect()))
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
        if (ok) HandsBus.emit(HandEvents.swipeGesture(a.x1, a.y1, a.x2, a.y2))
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
            if (ok) {
                val b = nodeBounds(node)
                if (!b.isEmpty) HandsBus.emit(HandEvents.scrollNode(b.toScreenRect(), a.amount))
                return Result.Ok("scrolled ${a.nodeId} ${a.direction} x${a.amount} via ACTION_SCROLL")
            }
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
            val revision = PhoneAgentAccessibilityService.windowChanges.revisions.value.number
            if (!gestures.swipe(gesture.x1, gesture.y1, gesture.x2, gesture.y2, 260)) allOk = false
            // Next repeat as soon as the list reports it moved, at most 120 ms.
            awaitUiUpdate(revision, 120) { r, t ->
                PhoneAgentAccessibilityService.windowChanges.awaitAfter(r, t)
            }
        }
        if (allOk) {
            HandsBus.emit(
                HandEvents.scrollGesture(gesture.x1, gesture.y1, gesture.x2, gesture.y2, a.amount)
            )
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
            emitNavigation(button)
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
            emitEnterPress(focused)
            return Result.Ok("pressed enter (IME action on the focused field)", changedScreen = true)
        }
        val validation = ShizukuPolicy.validateKeyEvent("enter")
        if (validation is ShizukuPolicy.Validation.Ok) {
            val out = ShizukuSupport.runCommand(validation.command.argv)
            if (out != null) {
                focused?.let { emitEnterPress(it) }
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
                HandsBus.emit(HandEvents.appOpen(iconBoundsFor(r.label), r.packageName))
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
        if (launcher.openUrl(url)) {
            HandsBus.emit(HandEvents.appOpen(null, url.substringBefore(':')))
            Result.Ok("opened $url", changedScreen = true)
        } else Result.Failed("No app could handle $url.")

    /**
     * AlarmClock intent. EXTRA_SKIP_UI is a hint — OEMs may still show Clock.
     * Launching the intent is not proof the alarm exists.
     */
    private fun setAlarm(a: Action.SetAlarm): Result {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, a.hour24)
            putExtra(AlarmClock.EXTRA_MINUTES, a.minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            a.message?.takeIf { it.isNotBlank() }?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startExternal(intent, "set_alarm ${a.hour24}:${"%02d".format(a.minute)}")
    }

    /**
     * Pre-filled calendar editor. Does not silently write without the user
     * (or the OEM) confirming save. Tree proof still required for Done.
     */
    private fun createEvent(a: Action.CreateEvent): Result {
        val begin = eventBeginMillis(a.hour24, a.minute)
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, a.title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + 60L * 60L * 1000L)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startExternal(intent, "create_event \"${a.title.take(40)}\"")
    }

    private fun eventBeginMillis(hour24: Int, minute: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, hour24)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis < System.currentTimeMillis() - 60_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun startExternal(intent: Intent, label: String): Result {
        return try {
            service.startActivity(intent)
            Result.Ok("launched $label", changedScreen = true)
        } catch (_: ActivityNotFoundException) {
            Result.Failed("No app on this phone handles $label.")
        } catch (e: SecurityException) {
            Result.Failed("$label was refused: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- hands

    /**
     * The hand swipe that matches the real global navigation just performed, using the
     * real screen's dimensions: back swipes in from the right edge, home/recents swipe up
     * from the bottom, notification surfaces swipe down from the top. Lock has no on-screen
     * gesture — no event is emitted for it (the hands never depict what did not happen).
     */
    private fun emitNavigation(button: String) {
        val w = screenWidth()
        val h = screenHeight()
        val event = when (button) {
            "back" -> HandEvents.navigation(w - 6, h / 2, (w * 0.7).toInt(), h / 2)
            "home" -> HandEvents.navigation(w / 2, h - 6, w / 2, (h * 0.8).toInt())
            "recents" -> HandEvents.navigation(w / 2, h - 6, w / 2, (h * 0.62).toInt())
            "notifications", "quick_settings" ->
                HandEvents.navigation((w * 0.35).toInt(), 6, (w * 0.35).toInt(), (h * 0.45).toInt())
            else -> null
        } ?: return
        HandsBus.emit(event)
    }

    /** A gentle press on the real focused field that just received Enter. */
    private fun emitEnterPress(focused: AccessibilityNodeInfo) {
        val b = nodeBounds(focused)
        if (!b.isEmpty) HandsBus.emit(HandEvents.tapAt(b.centerX, b.centerY, b.toScreenRect()))
    }

    /**
     * The on-screen bounds of a launcher icon whose label matches the app just launched,
     * taken from the real observation snapshot — so the hands grip the REAL icon's upper
     * edge. Null when the icon is not visible on the current screen.
     */
    private fun iconBoundsFor(label: String): ScreenRect? {
        val match = treeBuilder.lastIndex.values.firstOrNull { node ->
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            text.equals(label, ignoreCase = true) || desc.equals(label, ignoreCase = true)
        } ?: return null
        val b = nodeBounds(match)
        return if (b.isEmpty) null else b.toScreenRect()
    }

    private fun Rect2.toScreenRect(): ScreenRect = ScreenRect(left, top, right, bottom)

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
