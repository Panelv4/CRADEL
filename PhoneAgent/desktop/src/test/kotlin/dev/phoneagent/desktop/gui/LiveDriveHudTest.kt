package dev.phoneagent.desktop.gui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiveDriveHudTest {
    @Test
    fun `hud constructs headless and stop fires`() {
        var stopped = 0
        val hud = LiveDriveHud { stopped++ }
        assertEquals("CRADEL Live", hud.status.text)
        hud.stop.doClick()
        assertEquals(1, stopped)
        assertTrue(hud.panel.componentCount >= 2)
    }
}
