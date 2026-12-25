package dev.phoneagent.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatGptResponsesBackendTest {
    private val messages = listOf(
        ChatMessage(role = "system", content = "be brief"),
        ChatMessage(role = "user", content = "open the clock"),
    )

    @Test
    fun `request body sets store false and stream true`() {
        val body = ChatGptResponsesBackend.buildBody("gpt-5", messages)
        assertFalse(body["store"]!!.toString().toBoolean())
        assertTrue(body["stream"]!!.toString().toBoolean())
        assertEquals("be brief", body["instructions"]!!.toString().trim('"'))
    }

    @Test
    fun `request body never carries temperature top_p or max_tokens`() {
        val body = ChatGptResponsesBackend.buildBody("gpt-5", messages).toString()
        assertFalse(body.contains("temperature"))
        assertFalse(body.contains("top_p"))
        assertFalse(body.contains("max_tokens"))
    }

    @Test
    fun `system messages become instructions and the rest become input`() {
        val body = ChatGptResponsesBackend.buildBody("gpt-5", messages)
        val input = body["input"].toString()
        assertTrue(input.contains("open the clock"))
        assertFalse(input.contains("be brief"))
    }

    @Test
    fun `text delta events are parsed`() {
        val ev = ChatGptResponsesBackend.parseSseLine(
            """data: {"type":"response.output_text.delta","delta":"Hi"}""",
        )
        assertEquals("Hi", (ev as ChatGptResponsesBackend.SseEvent.Delta).text)
    }

    @Test
    fun `completed event carries usage`() {
        val ev = ChatGptResponsesBackend.parseSseLine(
            """data: {"type":"response.completed","response":{"usage":{"input_tokens":3,"output_tokens":4}}}""",
        ) as ChatGptResponsesBackend.SseEvent.Done
        assertEquals(7, ev.usage!!.totalTokens)
    }

    @Test
    fun `keep-alives and DONE markers are ignored`() {
        assertNull(ChatGptResponsesBackend.parseSseLine(": ping"))
        assertNull(ChatGptResponsesBackend.parseSseLine("data: [DONE]"))
    }
}
