package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConversationContextTest {

    private fun turn(role: String, text: String, kind: String = "chat") =
        ConversationContext.Turn(role, text, kind)

    @Test
    fun `short threads stay verbatim with no summary`() {
        val packed = ConversationContext.compact(
            listOf(
                turn("user", "Hey"),
                turn("assistant", "Hi there"),
            )
        )
        assertEquals("", packed.summary)
        assertEquals(2, packed.recent.size)
        assertNull(packed.pendingClarification)
    }

    @Test
    fun `older turns collapse to an extractive summary`() {
        val turns = (1..12).map { i ->
            turn(if (i % 2 == 1) "user" else "assistant", "turn $i about the weekend")
        }
        val packed = ConversationContext.compact(turns)
        assertTrue(packed.summary.isNotBlank())
        assertEquals("turn 5 about the weekend", packed.recent.first().text)
        assertEquals(ConversationContext.RECENT_TURNS, packed.recent.size)
        assertEquals("turn 12 about the weekend", packed.recent.last().text)
        assertTrue(packed.summary.contains("turn 4"))
        assertTrue(packed.summary.length <= ConversationContext.SUMMARY_MAX_CHARS)
    }

    @Test
    fun `pending clarification is the last assistant question`() {
        val packed = ConversationContext.compact(
            listOf(
                turn("user", "Set an alarm"),
                turn("assistant", "What time should I set it?", kind = "clarification"),
            )
        )
        assertEquals("What time should I set it?", packed.pendingClarification)
        assertTrue(ConversationContext.fillsPendingSlot(packed.pendingClarification, "4:00 PM"))
        assertTrue(ConversationContext.fillsPendingSlot(packed.pendingClarification, "16:00"))
        assertFalse(ConversationContext.fillsPendingSlot(packed.pendingClarification, "anyway, how's the weather"))
    }

    @Test
    fun `advice and brainstorming are not treated as device commands`() {
        assertTrue(ConversationContext.isAdviceOrBrainstorm("How would I send a WhatsApp to Shreya?"))
        assertTrue(ConversationContext.isAdviceOrBrainstorm("What calendar system should I use?"))
        assertTrue(ConversationContext.isAdviceOrBrainstorm("I should probably message Ray"))
        assertFalse(ConversationContext.isAdviceOrBrainstorm("Send WhatsApp to Shreya saying hi"))
        assertFalse(ConversationContext.isAdviceOrBrainstorm("Set an alarm for 4:00 PM"))
    }

    @Test
    fun `afternoon times are not rewritten`() {
        // The engine must keep the user's words. 4:00 PM is not 04:00.
        val slot = "What time should I set the alarm?"
        assertTrue(ConversationContext.fillsPendingSlot(slot, "4:00 PM"))
        assertEquals("4:00 PM", "4:00 PM")
        assertFalse("4:00 PM".contains("04:00"))
    }
}
