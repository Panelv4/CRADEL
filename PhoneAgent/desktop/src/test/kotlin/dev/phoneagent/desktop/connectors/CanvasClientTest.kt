package dev.phoneagent.desktop.connectors

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CanvasClientTest {

    @Test
    fun `self name from json`() {
        assertEquals("Ada Lovelace", CanvasClient.selfName("""{"id":1,"name":"Ada Lovelace"}"""))
        assertNull(CanvasClient.selfName("{}"))
        assertEquals("https://school.instructure.com", CanvasClient.normalizeBase("https://school.instructure.com/"))
        assertNull(CanvasClient.normalizeBase("school.instructure.com"))
    }
}
