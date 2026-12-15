package dev.phoneagent.llm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SseChatParserTest {

    @Test
    fun `assembles progressive tokens and ignores done`() {
        val sse = """
            data: {"choices":[{"delta":{"content":"Hel"},"finish_reason":null}]}

            data: {"choices":[{"delta":{"content":"lo"},"finish_reason":null}]}

            data: {"choices":[{"delta":{},"finish_reason":"stop"}]}

            data: [DONE]
        """.trimIndent()
        val (text, reason) = SseChatParser.assemble(sse)
        assertEquals("Hello", text)
        assertEquals("stop", reason)
    }

    @Test
    fun `blank and comments are ignored`() {
        assertNull(SseChatParser.payload(""))
        assertNull(SseChatParser.payload(": keep-alive"))
        assertNull(SseChatParser.payload("data: [DONE]"))
    }
}
