package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpeculativeStartTest {

    private val tree = """
        n0 Switch "Wi-Fi" #wifi [10,10][100,100] tap
        n1 TextView "Bluetooth" #bt [10,110][100,200] tap
        n2 Button "Done" [10,210][100,260]
    """.trimIndent()

    @Test
    fun `unique labeled target becomes tap_node without the model`() {
        val action = SpeculativeStart.propose("turn on wifi", tree)
        assertTrue(action is Action.TapNode)
        assertEquals("n0", (action as Action.TapNode).nodeId)
    }

    @Test
    fun `two matching labels refuse to guess`() {
        val crowded = tree + "\nn3 Switch \"Wi-Fi Guest\" #wifi_guest [10,300][100,340] tap\n"
        assertNull(SpeculativeStart.propose("turn on wifi", crowded))
    }

    @Test
    fun `open App becomes open_app`() {
        val action = SpeculativeStart.propose("open Settings", tree)
        assertTrue(action is Action.OpenApp)
        assertEquals("Settings", (action as Action.OpenApp).packageOrName)
    }

    @Test
    fun `non-tappable Done is ignored`() {
        assertNull(SpeculativeStart.propose("press done", tree))
    }

    @Test
    fun `blank tree is a no-op`() {
        assertNull(SpeculativeStart.propose("turn on wifi", ""))
    }
}

class ActionSpeedTest {
    @Test
    fun `fastest has zero artificial wait and no vision`() {
        assertEquals(0L, ActionSpeed.FASTEST.delayAfterActionMs)
        assertEquals(0L, ActionSpeed.FASTEST.extraSettleMs)
        assertEquals(false, ActionSpeed.FASTEST.allowVision)
        assertEquals(false, ActionSpeed.FASTEST.extraVerifyPass)
    }

    @Test
    fun `fast is the product default and still skips the extra settle`() {
        assertEquals(ActionSpeed.FAST, ActionSpeed.DEFAULT)
        assertEquals(false, ActionSpeed.FAST.extraVerifyPass)
        assertTrue(ActionSpeed.FAST.delayAfterActionMs < ActionSpeed.BALANCED.delayAfterActionMs)
        assertTrue(ActionSpeed.FAST.verifyTimeoutMs < ActionSpeed.BALANCED.verifyTimeoutMs)
    }

    @Test
    fun `persisted names round trip`() {
        assertEquals(ActionSpeed.FASTEST, ActionSpeed.fromPersisted("FASTEST"))
        assertEquals(ActionSpeed.FAST, ActionSpeed.fromPersisted("nope"))
        assertEquals(ActionSpeed.FAST, ActionSpeed.fromPersisted(null))
    }
}
