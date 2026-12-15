package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JsonReplyStreamTest {

    @Test
    fun `partial reply is visible before the object closes`() {
        val buf = """{"intent":"conversation","reply":"Hello th"""
        assertEquals("Hello th", JsonReplyStream.replySoFar(buf))
    }

    @Test
    fun `complete reply stops at the closing quote`() {
        val buf = """{"intent":"conversation","reply":"Hello there.","task":""}"""
        assertEquals("Hello there.", JsonReplyStream.replySoFar(buf))
    }

    @Test
    fun `no reply key yet`() {
        assertNull(JsonReplyStream.replySoFar("""{"intent":"con"""))
    }
}
