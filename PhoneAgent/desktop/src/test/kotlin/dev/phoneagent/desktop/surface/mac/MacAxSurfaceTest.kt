package dev.phoneagent.desktop.surface.mac

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacAxSurfaceTest {

    @Test
    fun `parseObserve builds tap_node grammar`() {
        val raw = """
            app=Safari
            window=Inbox
            n0|Button|Compose|10|20|80|24
            n1|TextField|Search|100|20|200|24
        """.trimIndent()
        val snap = MacAxSurface.parseObserve(raw)!!
        assertEquals("Safari", snap.app)
        assertEquals("Inbox", snap.window)
        assertEquals(2, snap.nodes.size)
        val tree = MacAxSurface.buildTree(snap.nodes)
        assertTrue(tree.contains("n0 Button \"Compose\""), tree)
        assertTrue(tree.contains(" tap"), tree)
    }

    @Test
    fun `disabled surface is honest`() {
        val s = MacAxSurface(runner = { "nope" }, enabled = false)
        assertNull(kotlinx.coroutines.runBlocking { s.observe() })
    }
}
