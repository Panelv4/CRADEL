package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VoiceEchoTest {

    @Test
    fun `tts playback is not a new user turn`() {
        assertTrue(VoiceEcho.isEcho("Hello there.", "Hello there."))
        assertTrue(VoiceEcho.isEcho("hello there", "Hello there. How are you?"))
    }

    @Test
    fun `a real follow-up is kept`() {
        assertFalse(VoiceEcho.isEcho("message Shreya I'm late", "On it."))
        assertFalse(VoiceEcho.isEcho("", "Hello"))
    }
}
