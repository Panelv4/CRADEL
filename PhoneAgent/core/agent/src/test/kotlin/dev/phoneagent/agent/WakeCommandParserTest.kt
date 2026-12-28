package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WakeCommandParserTest {

    @Test
    fun `cradel do strips the wake phrase`() {
        assertEquals("open notepad", WakeCommandParser.parse("CRADEL do open notepad"))
        assertEquals("open notepad", WakeCommandParser.parse("cradel do open notepad"))
        assertEquals("click Save", WakeCommandParser.parse("Hey CRADEL, click Save"))
        assertEquals("turn wifi on", WakeCommandParser.parse("  okay cradle please turn wifi on  "))
        assertEquals("open chrome", WakeCommandParser.parse("hey cradle open chrome"))
        assertEquals("open notepad", WakeCommandParser.parse("um CRADEL open notepad"))
        assertEquals("set an alarm", WakeCommandParser.parse("please cradle set an alarm"))
    }

    @Test
    fun `stt mishearings still wake`() {
        assertEquals("open settings", WakeCommandParser.parse("kradel open settings"))
        assertEquals("set an alarm for 4 PM", WakeCommandParser.parse("Cradle, set an alarm for 4 PM"))
        assertEquals("open chrome", WakeCommandParser.parse("hey craydell open chrome"))
        assertEquals("open clock", WakeCommandParser.parse("cray del open clock"))
        assertTrue(WakeCommandParser.isWakeToken("kradel"))
        assertTrue(WakeCommandParser.isWakeToken("cradle"))
        assertFalse(WakeCommandParser.isWakeToken("credit"))
        assertFalse(WakeCommandParser.isWakeToken("create"))
    }

    @Test
    fun `without a task the wake word is ignored`() {
        assertNull(WakeCommandParser.parse("CRADEL"))
        assertNull(WakeCommandParser.parse("cradle do"))
        assertNull(WakeCommandParser.parse("hey cradel"))
        assertNull(WakeCommandParser.parse(""))
        assertTrue(WakeCommandParser.isWakeOnly("CRADEL"))
        assertTrue(WakeCommandParser.isWakeOnly("hey cradle"))
        assertFalse(WakeCommandParser.isWakeOnly("CRADEL open settings"))
    }

    @Test
    fun `speech without the wake word never starts a run`() {
        assertNull(WakeCommandParser.parse("open notepad"))
        assertNull(WakeCommandParser.parse("what's the weather"))
        assertNull(WakeCommandParser.parse("credit card"))
    }

    @Test
    fun `credit is not a wake word`() {
        assertEquals(3, WakeCommandParser.editDistance("credit", "cradel"))
        assertNull(WakeCommandParser.parse("credit card"))
    }

    @Test
    fun `casual mentions of cradle do not start a task`() {
        assertNull(WakeCommandParser.parse("cradle is broken"))
        assertNull(WakeCommandParser.parse("cradle was really loud"))
        assertNull(WakeCommandParser.parse("cradle of civilization"))
        assertNull(WakeCommandParser.parse("cradle for the baby"))
        assertNull(WakeCommandParser.parse("cradle holder on my desk"))
        assertNull(WakeCommandParser.parse("hey cradle uh um"))
        assertNull(WakeCommandParser.parse("cradel do um"))
        assertTrue(WakeCommandParser.isWakeOnly("hey cradle uh um"))
    }
}
