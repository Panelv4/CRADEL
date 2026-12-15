package dev.phoneagent.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Direction contract for scrolling (master prompt §17.1). The named regression test
 * [scroll_up_and_scroll_down_move_opposite_directions] is required by §30.
 */
class ScrollGeometryTest {

    @Test
    fun `scroll_up_and_scroll_down_move_opposite_directions`() {
        val cx = 540
        val cy = 1200
        val span = 300

        val down = ScrollGeometry.scrollToGesture("down", cx, cy, span)
        val up = ScrollGeometry.scrollToGesture("up", cx, cy, span)

        // scroll down = content moves down = the finger drags UP (y decreases).
        assertTrue("down gesture must move the finger up: $down", down.y1 > down.y2)
        // scroll up = content moves up = the finger drags DOWN (y increases).
        assertTrue("up gesture must move the finger down: $up", up.y1 < up.y2)

        // Mirror images: identical horizontal center, opposite vertical travel.
        assertEquals(cx, down.x1)
        assertEquals(down.x1, down.x2)
        assertEquals(down.y1, up.y2)
        assertEquals(down.y2, up.y1)

        // Both gestures start at the same point (same centre +/- span).
        assertEquals(cy + span, down.y1)
        assertEquals(cy - span, up.y1)
    }

    @Test
    fun `horizontal directions are opposite too`() {
        val right = ScrollGeometry.scrollToGesture("right", 100, 200, 50)
        val left = ScrollGeometry.scrollToGesture("left", 100, 200, 50)
        assertTrue(right.x1 < right.x2) // finger moves right
        assertTrue(left.x1 > left.x2)   // finger moves left
        assertEquals(right.x1, left.x2)
        assertEquals(right.x2, left.x1)
        assertEquals(200, right.y1)
        assertEquals(right.y1, right.y2)
    }

    @Test
    fun `gesture stays centred and spans exactly the requested distance`() {
        val g = ScrollGeometry.scrollToGesture("down", cx = 540, cy = 1200, span = 300)
        assertEquals(540, g.x1)
        assertEquals(1500, g.y1) // cy + span
        assertEquals(540, g.x2)
        assertEquals(900, g.y2)  // cy - span
        assertEquals(600, kotlin.math.abs(g.y1 - g.y2)) // 2 * span
    }

    @Test
    fun `unknown direction falls back to the historical left mapping`() {
        // ActionParser rejects unknown directions; this pins the executor's else-branch
        // so a future refactor cannot silently flip it.
        val fallback = ScrollGeometry.scrollToGesture("sideways", 100, 200, 50)
        val left = ScrollGeometry.scrollToGesture("left", 100, 200, 50)
        assertEquals(left, fallback)
    }
}
