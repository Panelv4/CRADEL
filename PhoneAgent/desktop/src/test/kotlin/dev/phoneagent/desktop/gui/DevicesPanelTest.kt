package dev.phoneagent.desktop.gui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DevicesPanelTest {

    @Test
    fun `unbound devices panel constructs headless`() {
        val panel = DevicesPanel(null)
        assertEquals("collaboration offline in this session", panel.identityLabel.text)
        assertTrue(panel.statusLabel.text.contains("not paired"))
    }
}
