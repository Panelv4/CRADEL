package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActionOrderTest {

    private val sendTree = """
        n0 Text "Shreya" [0,0][40,40]
        n1 EditText "Type a message" [0,50][200,80]
        n2 Button "Send" [210,50][260,80] tap
    """.trimIndent()

    @Test
    fun `send is blocked until the body is typed`() {
        val slots = TaskSlots.parse("r", "Send WhatsApp to Shreya saying hi")
        val order = ActionOrder(slots)
        val blocked = order.block(Action.TapNode("n2"), sendTree)
        assertNotNull(blocked)
        assertTrue(blocked.contains("Type the message"), blocked)
    }

    @Test
    fun `send is blocked when typed body is not on screen`() {
        val slots = TaskSlots.parse("r", "Send WhatsApp to Shreya saying hi")
        val order = ActionOrder(slots)
        order.note(Action.TypeText("hi"), sendTree)
        val emptyComposer = """
            n0 Text "Shreya" [0,0][40,40]
            n2 Button "Send" [210,50][260,80] tap
        """.trimIndent()
        val blocked = order.block(Action.TapNode("n2"), emptyComposer)
        assertNotNull(blocked)
        assertTrue(blocked.contains("not visible"), blocked)
    }

    @Test
    fun `send proceeds when recipient and body are visible`() {
        val slots = TaskSlots.parse("r", "Send WhatsApp to Shreya saying hi")
        val order = ActionOrder(slots)
        order.note(Action.TapNode("n0"), sendTree)
        order.note(Action.TypeText("hi"), sendTree)
        val composed = sendTree + "\nn3 Text \"hi\" [0,90][40,110]"
        assertNull(order.block(Action.TapNode("n2"), composed))
    }

    @Test
    fun `refuses typing 4 AM for a 4 PM alarm`() {
        val slots = TaskSlots.parse("r", "Set an alarm for 4:00 PM")
        val order = ActionOrder(slots)
        val blocked = order.block(Action.TypeText("4:00 AM"), "n0 EditText")
        assertNotNull(blocked)
        assertTrue(blocked.contains("16:00"), blocked)
        assertNull(order.block(Action.TypeText("4:00 PM"), "n0 EditText"))
    }
    @Test
    fun `node lookup never matches a longer id`() {
        val tree = "n10 Button \"Send\"\nn1 Button \"Cancel\""
        assertEquals("Cancel", ActionOrder.nodeQuoted(tree, "n1"))
        assertNull(ActionOrder.nodeQuoted("n10 Button \"Send\"", "n1"))
    }

}
