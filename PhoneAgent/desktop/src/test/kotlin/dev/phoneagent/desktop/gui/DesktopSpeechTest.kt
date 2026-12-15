package dev.phoneagent.desktop.gui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopSpeechTest {

    @Test
    fun `supported os is windows only`() {
        assertTrue(DesktopSpeech.supportedOs("Windows 11"))
        assertTrue(DesktopSpeech.supportedOs("Windows 10"))
        assertTrue(DesktopSpeech.supportedOs("win"))
        assertFalse(DesktopSpeech.supportedOs("Linux"))
        assertFalse(DesktopSpeech.supportedOs("Mac OS X"))
        assertFalse(DesktopSpeech.supportedOs(""))
    }

    @Test
    fun `parseListenOutput keeps recognised text`() {
        val r = DesktopSpeech.parseListenOutput("  open notes  ", "", 0)
        assertEquals("open notes", r.text)
        assertNull(r.error)
    }

    @Test
    fun `parseListenOutput empty is no speech`() {
        val r = DesktopSpeech.parseListenOutput("  ", "", 0)
        assertNull(r.text)
        assertEquals("No speech was recognised.", r.error)
    }

    @Test
    fun `parseListenOutput failed exit uses stderr`() {
        val r = DesktopSpeech.parseListenOutput("", "No default audio device", 2)
        assertNull(r.text)
        assertTrue(r.error!!.contains("No default audio device"))
    }

    @Test
    fun `parseListenOutput failed exit without stderr`() {
        val r = DesktopSpeech.parseListenOutput("", "", 1)
        assertNull(r.text)
        assertTrue(r.error!!.contains("exit 1"))
    }

    @Test
    fun `wake worker script is packaged`() {
        val stream = DesktopSpeech::class.java.getResourceAsStream("wake-worker.ps1")
        assertTrue(stream != null, "wake-worker.ps1 missing")
        stream!!.bufferedReader().use { reader ->
            val text = reader.readText()
            assertTrue(text.contains("SpeechRecognitionEngine"), text.take(80))
            assertTrue(text.contains("RecognizeAsync"))
        }
    }

    @Test
    fun `parseListenOutput prefers text even if exit is non-zero`() {
        val r = DesktopSpeech.parseListenOutput("click send", "warn", 1)
        assertEquals("click send", r.text)
        assertNull(r.error)
    }
}
