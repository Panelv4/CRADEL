package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TaskSlotsTest {

    @Test
    fun `whatsapp send extracts recipient and body`() {
        val s = TaskSlots.parse("a", "Send WhatsApp to Shreya saying hi")
        assertEquals(TaskSlots.Kind.MESSAGE, s.kind)
        assertEquals("Shreya", s.recipient)
        assertEquals("hi", s.body)
    }

    @Test
    fun `message on whatsapp colon body`() {
        val s = TaskSlots.parse("b", "Message Shreya on WhatsApp: hi")
        assertEquals("Shreya", s.recipient)
        assertEquals("hi", s.body)
    }

    @Test
    fun `shreya and ray are isolated by runId`() {
        val shreya = TaskSlots.isolate("run-shreya", "Send WhatsApp to Shreya saying hi")
        val ray = TaskSlots.isolate("run-ray", "Send WhatsApp to Ray saying hello")
        assertEquals("Shreya", TaskSlots.get("run-shreya")!!.recipient)
        assertEquals("Ray", TaskSlots.get("run-ray")!!.recipient)
        assertNotEquals(shreya.body, ray.body)
        TaskSlots.release("run-shreya")
        TaskSlots.release("run-ray")
        assertNull(TaskSlots.get("run-shreya"))
    }

    @Test
    fun `alarm 4 PM stores 16 00`() {
        val s = TaskSlots.parse("c", "Set an alarm for 4:00 PM")
        assertEquals(TaskSlots.Kind.ALARM, s.kind)
        assertEquals("16:00", s.time!!.display24())
        assertTrue(s.timeAmbiguous.not())
    }

    @Test
    fun `calendar event keeps title and evening time`() {
        val s = TaskSlots.parse("d", "Create a calendar event titled hi today at 7:00 PM")
        assertEquals(TaskSlots.Kind.CALENDAR, s.kind)
        assertEquals("hi", s.title)
        assertEquals(19, s.time!!.hour24)
    }
}
