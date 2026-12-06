package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConversationIntentParserTest {
    @Test
    fun `greeting stays a conversation`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"conversation","reply":"I'm doing well! How's your day going?","task":""}""",
            "Hey, how are you?"
        )
        assertEquals(ConversationIntent.Kind.CONVERSATION, parsed.kind)
        assertTrue(parsed.reply.contains("day"))
    }

    @Test
    fun `explicit task carries normalized task`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"task","reply":"On it.","task":"Open Settings and turn on Wi-Fi"}""",
            "Please turn on Wi-Fi in Settings"
        )
        assertEquals(ConversationIntent.Kind.TASK, parsed.kind)
        assertEquals("Open Settings and turn on Wi-Fi", parsed.task)
    }

    @Test
    fun `imperative action fallback works when model ignores json`() {
        val parsed = ConversationIntentParser.parse("Sure, opening Settings now.", "Open Settings")
        assertEquals(ConversationIntent.Kind.TASK, parsed.kind)
        assertEquals("Open Settings", parsed.task)
    }

    @Test
    fun `polite device command is recognized when the model omits json`() {
        val parsed = ConversationIntentParser.parse("Sure, I'll do that.", "Could you open Settings?")
        assertEquals(ConversationIntent.Kind.TASK, parsed.kind)
        assertEquals("Could you open Settings?", parsed.task)
    }

    @Test
    fun `unstructured chat does not become a device action`() {
        val parsed = ConversationIntentParser.parse("That sounds like a lovely idea.", "What do you think about taking a walk?")
        assertEquals(ConversationIntent.Kind.CONVERSATION, parsed.kind)
        assertEquals("That sounds like a lovely idea.", parsed.reply)
    }
}
