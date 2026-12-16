package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpeechEndpointerTest {

    @Test
    fun `stable partial commits without a final result`() {
        val ep = SpeechEndpointer(stableMs = 900, afterEndMs = 450)
        assertEquals(900L, ep.onPartial("open settings", 0))
        assertEquals("open settings", ep.due(900))
        assertNull(ep.due(1_000))
    }

    @Test
    fun `growing partials wait for silence`() {
        val ep = SpeechEndpointer(stableMs = 900)
        ep.onPartial("open", 0)
        ep.onPartial("open set", 400)
        assertNull(ep.due(900))
        assertEquals("open set", ep.due(400 + 900))
    }

    @Test
    fun `end of speech commits the last partial`() {
        val ep = SpeechEndpointer(afterEndMs = 450)
        ep.onPartial("set an alarm", 0)
        assertEquals(550L, ep.onEndOfSpeech(100))
        assertNull(ep.due(500))
        assertEquals("set an alarm", ep.due(550))
    }

    @Test
    fun `no-match still delivers what we heard`() {
        val ep = SpeechEndpointer()
        ep.onPartial("open chrome", 0)
        assertEquals("open chrome", ep.onNoMatch())
    }

    @Test
    fun `duplicate finals are ignored`() {
        val ep = SpeechEndpointer()
        assertEquals("open chrome", ep.onResults("open chrome"))
        assertNull(ep.onResults("open chrome"))
        ep.resetUtterance()
        assertEquals("open chrome", ep.onResults("open chrome"))
    }
}
