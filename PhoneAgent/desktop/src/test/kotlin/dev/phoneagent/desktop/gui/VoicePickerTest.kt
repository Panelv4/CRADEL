package dev.phoneagent.desktop.gui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VoicePickerTest {

    @Test
    fun `robotic defaults score zero`() {
        assertEquals(0, VoicePicker.score("Microsoft David Desktop"))
        assertEquals(0, VoicePicker.score("Microsoft Zira Desktop"))
        assertTrue(VoicePicker.score("Microsoft Aria Neural") > VoicePicker.score("Microsoft David Desktop"))
        assertTrue(VoicePicker.score("Microsoft Jenny Natural") >= 20)
    }

    @Test
    fun `seed picks a stable unique voice among natural ones`() {
        val voices = listOf("Microsoft David Desktop", "Microsoft Aria Neural", "Microsoft Jenny Natural")
        val a = VoicePicker.pick(voices, "alice")
        val b = VoicePicker.pick(voices, "alice")
        assertEquals(a, b)
        assertNotNull(a)
        assertTrue(a!!.contains("Aria") || a.contains("Jenny"))
    }
}
