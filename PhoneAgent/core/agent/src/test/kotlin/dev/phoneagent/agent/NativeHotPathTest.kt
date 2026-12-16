package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeHotPathTest {

    @Test
    fun `partial message opens WhatsApp and never sets an alarm`() {
        val action = NativeHotPath.speculate("message Shreya I'm running")
        assertTrue(action is Action.OpenApp)
        assertEquals("WhatsApp", (action as Action.OpenApp).packageOrName)
        assertNull(NativeHotPath.speculate("set an alarm for 4:00 PM") as? Action.SetAlarm)
        val warm = NativeHotPath.speculate("set an alarm for 4:00 PM")
        assertTrue(warm is Action.OpenApp)
        assertEquals("Clock", (warm as Action.OpenApp).packageOrName)
    }

    @Test
    fun `chit chat does not prefetch an app`() {
        assertNull(NativeHotPath.speculate("what's the weather"))
        assertNull(NativeHotPath.speculate("text me later"))
        assertNull(NativeHotPath.speculate("hello"))
    }

    @Test
    fun `committed 4 PM alarm is set_alarm 16 00`() {
        val slots = TaskSlots.parse("r1", "Set an alarm for 4:00 PM")
        val action = NativeHotPath.commit(slots)
        assertTrue(action is Action.SetAlarm)
        assertEquals(16, (action as Action.SetAlarm).hour24)
        assertEquals(0, action.minute)
    }

    @Test
    fun `ambiguous 4 00 does not guess 4 AM`() {
        val slots = TaskSlots.parse("r2", "Set an alarm for 4:00")
        val action = NativeHotPath.commit(slots)
        assertTrue(action is Action.OpenApp)
        assertEquals("Clock", (action as Action.OpenApp).packageOrName)
    }

    @Test
    fun `committed calendar event uses create_event`() {
        val slots = TaskSlots.parse("r3", "Create a calendar event titled hi today at 7:00 PM")
        val action = NativeHotPath.commit(slots)
        assertTrue(action is Action.CreateEvent)
        val ev = action as Action.CreateEvent
        assertEquals("hi", ev.title)
        assertEquals(19, ev.hour24)
    }

    @Test
    fun `committed WhatsApp still only opens the app`() {
        val slots = TaskSlots.parse("r4", "Send WhatsApp to Shreya saying hi")
        val action = NativeHotPath.commit(slots)
        assertTrue(action is Action.OpenApp)
        assertEquals("WhatsApp", (action as Action.OpenApp).packageOrName)
    }
}
