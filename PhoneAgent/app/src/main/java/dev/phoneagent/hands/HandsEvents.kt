package dev.phoneagent.hands

/**
 * The miniature-hands feature observes what the agent ACTUALLY did — nothing else.
 *
 * Every [HandActionEvent] is constructed AFTER a real device action completed (or a real
 * run lifecycle transition happened) and carries the real screen coordinates / element
 * bounds that the execution path used. There is deliberately no API that creates an event
 * for an action that did not run: the only emitters are
 *  - `dev.phoneagent.actions.ActionExecutor` (post-success, with the coordinates the OS
 *    actually received), and
 *  - `dev.phoneagent.actions.TextInput` (post-success, with the real field bounds),
 *  - `dev.phoneagent.service.AgentService` (real run started / finished).
 *
 * These types are pure Kotlin (no Android imports) so the coordinate mapping is
 * JVM-unit-tested in CI.
 */

/** A real rectangle on the physical screen, in screen pixels (same space as node bounds). */
data class ScreenRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    companion object {
        fun at(x: Int, y: Int): ScreenRect = ScreenRect(x, y, x, y)
    }
}

/** What kind of real action was performed. Each kind has its own hand animation. */
enum class HandActionKind {
    /** An app was launched: fingers emerge from behind the icon, grip its top, press. */
    APP_OPEN,

    /** A tap was performed: a fingertip gently presses the target. */
    TAP,

    /** Text was typed into a real field: tiny fingers alternate, synced to the characters. */
    TYPE,

    /** The screen was scrolled: fingers perform natural swipes along the real gesture. */
    SCROLL,

    /** A raw swipe gesture ran: the finger traces the real gesture vector. */
    SWIPE,

    /** A navigation action ran (back/home/recents/url): an appropriate edge swipe. */
    NAVIGATE,

    /** A field was selected/focused: a subtle selection gesture. */
    SELECT,

    /** A real clipboard copy/paste ran: hands move between source and destination. */
    COPY_TRANSFER,

    /** The run is active but nothing is happening: hands stay hidden. */
    IDLE,

    /** The real run finished: hands retract naturally. */
    COMPLETE,
}

/**
 * One performed agent action with the real geometry it used.
 *
 * [bounds] is the real element bounds when the action targeted a node; [x]/[y] is the
 * real target coordinate (element centre or exact gesture point); [endX]/[endY] is the
 * real gesture end for swipes/scrolls/navigation; [charCount] is the number of characters
 * actually typed; [packageName] is the package that was really launched.
 */
data class HandActionEvent(
    val kind: HandActionKind,
    val x: Int = 0,
    val y: Int = 0,
    val endX: Int = 0,
    val endY: Int = 0,
    val bounds: ScreenRect? = null,
    val charCount: Int = 0,
    val packageName: String? = null,
    val amount: Int = 1,
)

/**
 * Pure constructors used by the execution path. Keeping the mapping
 * "real action arguments -> event geometry" here (instead of inline in the executor)
 * means CI unit tests verify the coordinates the hands will animate are exactly the
 * coordinates the device action used.
 */
object HandEvents {

    fun tapAt(x: Int, y: Int, bounds: ScreenRect? = null): HandActionEvent = HandActionEvent(
        kind = HandActionKind.TAP,
        x = bounds?.centerX ?: x,
        y = bounds?.centerY ?: y,
        bounds = bounds,
    )

    fun swipeGesture(x1: Int, y1: Int, x2: Int, y2: Int): HandActionEvent = HandActionEvent(
        kind = HandActionKind.SWIPE,
        x = x1,
        y = y1,
        endX = x2,
        endY = y2,
    )

    fun scrollGesture(x1: Int, y1: Int, x2: Int, y2: Int, amount: Int): HandActionEvent =
        HandActionEvent(
            kind = HandActionKind.SCROLL,
            x = x1,
            y = y1,
            endX = x2,
            endY = y2,
            amount = amount.coerceAtLeast(1),
        )

    fun scrollNode(bounds: ScreenRect, amount: Int): HandActionEvent = HandActionEvent(
        kind = HandActionKind.SCROLL,
        x = bounds.centerX,
        y = bounds.centerY,
        bounds = bounds,
        amount = amount.coerceAtLeast(1),
    )

    fun typedText(bounds: ScreenRect?, charCount: Int): HandActionEvent = HandActionEvent(
        kind = HandActionKind.TYPE,
        x = bounds?.centerX ?: 0,
        y = bounds?.bottom ?: 0,
        bounds = bounds,
        charCount = charCount.coerceAtLeast(0),
    )

    fun appOpen(iconBounds: ScreenRect?, packageName: String): HandActionEvent = HandActionEvent(
        kind = HandActionKind.APP_OPEN,
        x = iconBounds?.centerX ?: 0,
        y = iconBounds?.centerY ?: 0,
        bounds = iconBounds,
        packageName = packageName,
    )

    fun navigation(x1: Int, y1: Int, x2: Int, y2: Int): HandActionEvent = HandActionEvent(
        kind = HandActionKind.NAVIGATE,
        x = x1,
        y = y1,
        endX = x2,
        endY = y2,
    )

    fun fieldSelected(bounds: ScreenRect?): HandActionEvent = HandActionEvent(
        kind = HandActionKind.SELECT,
        x = bounds?.centerX ?: 0,
        y = bounds?.centerY ?: 0,
        bounds = bounds,
    )

    fun copyTransfer(bounds: ScreenRect?): HandActionEvent = HandActionEvent(
        kind = HandActionKind.COPY_TRANSFER,
        x = bounds?.centerX ?: 0,
        y = bounds?.centerY ?: 0,
        bounds = bounds,
    )

    fun idle(): HandActionEvent = HandActionEvent(kind = HandActionKind.IDLE)

    fun complete(): HandActionEvent = HandActionEvent(kind = HandActionKind.COMPLETE)
}
