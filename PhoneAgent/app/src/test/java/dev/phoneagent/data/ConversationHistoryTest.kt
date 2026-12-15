package dev.phoneagent.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P6.11: conversation and task histories stay independent — device-task exchanges and
 * transient notices never leak into the conversational context the assistant sees.
 */
class ConversationHistoryTest {

    private fun msg(id: Long, role: String, kind: String, text: String = "t$id") =
        ConversationMessage(id = id, role = role, text = text, kind = kind)

    private val transcript = listOf(
        msg(1, "user", "chat", "Hey, how are you?"),
        msg(2, "assistant", "chat", "Doing great!"),
        msg(3, "user", "chat", "Open WhatsApp and message Bob hi"),
        msg(4, "assistant", "task", "On it — starting that as a device task."),
        msg(5, "user", "chat", "Thanks. What's the weather like?"),
        msg(6, "assistant", "chat", "Looks sunny."),
        msg(7, "assistant", "notice", "Couldn't reach the assistant."),
        msg(8, "assistant", "clarification", "What exactly should I change?"),
        msg(9, "user", "chat", "Turn on dark mode"),
        msg(10, "assistant", "task", "Starting that now."),
    )

    @Test
    fun `task exchanges never enter conversation history`() {
        val history = ConversationRepository.conversationOnly(transcript)
        val texts = history.map { it.id }
        assertTrue(3L !in texts, "task request must be excluded")
        assertTrue(4L !in texts, "task acknowledgement must be excluded")
        assertTrue(9L !in texts, "second task request must be excluded")
        assertTrue(10L !in texts, "second task ack must be excluded")
    }

    @Test
    fun `notices never enter conversation history`() {
        val history = ConversationRepository.conversationOnly(transcript)
        assertTrue(7L !in history.map { it.id })
    }

    @Test
    fun `ordinary conversation and clarifications are preserved in order`() {
        val history = ConversationRepository.conversationOnly(transcript)
        assertEquals(listOf(1L, 2L, 5L, 6L, 8L), history.map { it.id })
    }

    @Test
    fun `user messages without a task ack stay in conversation`() {
        val history = ConversationRepository.conversationOnly(
            listOf(
                msg(1, "user", "chat", "hello"),
                msg(2, "assistant", "chat", "hi"),
            )
        )
        assertEquals(2, history.size)
    }
}
