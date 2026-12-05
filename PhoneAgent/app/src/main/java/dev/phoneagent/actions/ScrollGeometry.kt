package dev.phoneagent.actions

/**
 * Pure scroll geometry — the direction contract lives here so it can be unit tested
 * without a device (master prompt §17.1 and the §30 regression
 * `scroll_up_and_scroll_down_move_opposite_directions`).
 *
 * The convention is about CONTENT movement (what the user asked to see):
 *   scroll down = content moves down the screen  = the FINGER DRAGS UP (y decreases)
 *   scroll up   = content moves up the screen    = the finger drags DOWN (y increases)
 * The accessibility node path in [ActionExecutor] uses ACTION_SCROLL_FORWARD for "down"
 * (forward in reading order = reveals content below) and ACTION_SCROLL_BACKWARD for "up" —
 * the same convention, which is why both paths agree.
 *
 * Directions are validated by ActionParser (up/down/left/right); "else" keeps the
 * historical mapping for anything that slips through.
 */
object ScrollGeometry {

    /** A swipe from (x1,y1) to (x2,y2) in screen pixels. */
    data class Gesture(val x1: Int, val y1: Int, val x2: Int, val y2: Int)

    fun scrollToGesture(direction: String, cx: Int, cy: Int, span: Int): Gesture =
        when (direction) {
            "down" -> Gesture(cx, cy + span, cx, cy - span) // finger moves up
            "up" -> Gesture(cx, cy - span, cx, cy + span) // finger moves down
            "right" -> Gesture(cx - span, cy, cx + span, cy) // finger moves right
            else -> Gesture(cx + span, cy, cx - span, cy) // left (parser-validated)
        }
}
