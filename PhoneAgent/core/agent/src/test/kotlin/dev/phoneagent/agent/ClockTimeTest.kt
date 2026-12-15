package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClockTimeTest {

    @Test
    fun `4 PM is 16 00 never 04 00`() {
        val t = ClockTime.parse("4:00 PM")!!
        assertEquals(16, t.hour24)
        assertEquals(0, t.minute)
        assertEquals("16:00", t.display24())
        assertEquals("4:00 PM", t.display12())
        assertFalse(t.display24().startsWith("04"))
    }

    @Test
    fun `4 AM is 04 00`() {
        val t = ClockTime.parse("4:00 AM")!!
        assertEquals(4, t.hour24)
        assertEquals("04:00", t.display24())
    }

    @Test
    fun `16 00 is unambiguous 24h`() {
        assertEquals(16, ClockTime.parse("16:00")!!.hour24)
    }

    @Test
    fun `bare 4 00 is ambiguous`() {
        assertTrue(ClockTime.isAmbiguous("set an alarm for 4:00"))
        assertNull(ClockTime.parse("4:00"))
    }

    @Test
    fun `4pm compact form`() {
        assertEquals(16, ClockTime.parse("4pm")!!.hour24)
    }

    @Test
    fun `typing 4 AM conflicts with 4 PM task`() {
        val expected = ClockTime.parse("4:00 PM")!!
        assertTrue(ClockTime.conflicts(expected, "4:00 AM"))
        assertTrue(ClockTime.conflicts(expected, "04:00"))
        assertFalse(ClockTime.conflicts(expected, "4:00 PM"))
        assertFalse(ClockTime.conflicts(expected, "16:00"))
    }
}
