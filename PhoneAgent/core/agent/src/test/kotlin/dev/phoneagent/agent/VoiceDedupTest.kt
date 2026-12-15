package dev.phoneagent.agent

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VoiceDedupTest {

    @BeforeTest
    fun reset() {
        VoiceDedup.reset()
    }

    @Test
    fun `duplicate transcript inside the window is dropped`() {
        VoiceDedup.reset()
        assertTrue(VoiceDedup.accept("message Shreya hi", nowMs = 1_000))
        assertFalse(VoiceDedup.accept("message Shreya hi", nowMs = 1_400))
        assertFalse(VoiceDedup.accept("Message Shreya hi", nowMs = 2_000))
    }

    @Test
    fun `same words after the window are accepted`() {
        VoiceDedup.reset()
        assertTrue(VoiceDedup.accept("message Shreya hi", nowMs = 1_000))
        assertTrue(VoiceDedup.accept("message Shreya hi", nowMs = 1_000 + VoiceDedup.WINDOW_MS + 1))
    }

    @Test
    fun `a different utterance is not dropped`() {
        VoiceDedup.reset()
        assertTrue(VoiceDedup.accept("message Shreya hi", nowMs = 1_000))
        assertTrue(VoiceDedup.accept("message Ray hello", nowMs = 1_100))
    }
}
