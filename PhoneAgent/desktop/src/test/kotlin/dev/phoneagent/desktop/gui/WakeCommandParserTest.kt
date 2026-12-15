package dev.phoneagent.desktop.gui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WakeCommandParserTest {

    @Test
    fun `cradel do strips the wake phrase`() {
        assertEquals("open notepad", WakeCommandParser.parse("CRADEL do open notepad"))
        assertEquals("open notepad", WakeCommandParser.parse("cradel do open notepad"))
        assertEquals("click Save", WakeCommandParser.parse("Hey CRADEL, click Save"))
        assertEquals("turn wifi on", WakeCommandParser.parse("  okay cradle please turn wifi on  "))
        assertEquals("open chrome", WakeCommandParser.parse("hey cradle open chrome"))
    }

    @Test
    fun `without a task the wake word is ignored`() {
        assertNull(WakeCommandParser.parse("CRADEL"))
        assertNull(WakeCommandParser.parse("cradle do"))
        assertNull(WakeCommandParser.parse("hey cradel"))
        assertNull(WakeCommandParser.parse(""))
    }

    @Test
    fun `speech without the wake word never starts a run`() {
        assertNull(WakeCommandParser.parse("open notepad"))
        assertNull(WakeCommandParser.parse("what's the weather"))
        assertNull(WakeCommandParser.parse("credit card"))
    }
}
