package dev.phoneagent.observation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NodeResolverTest {

    private val tree = """
        n1 Switch "Wi-Fi" #wifi [10,10][200,80] tap
        n2 TextView "Connected to home network" [10,90][400,140]
        n3 Button "OK" #ok [150,300][350,380] tap
        n4 LinearLayout "row" [0,250][500,400]
        n5 Button "Cancel" #cancel [150,300][350,380] tap
    """.trimIndent()

    @Test
    fun `upgrades to the smallest tappable node containing the point`() {
        // (200, 340) is inside both n3 and n5 (identical bounds) and inside n4 (not tappable).
        val id = NodeResolver.tapUpgrade(tree, 200, 340)
        // n3 and n5 have the same area; first one wins deterministically.
        assertEquals("n3", id)
    }

    @Test
    fun `keeps the coordinate tap when no tappable node claims the point`() {
        // Inside n4 (non-interactive) only.
        assertNull(NodeResolver.tapUpgrade(tree, 480, 390))
        // Far outside everything.
        assertNull(NodeResolver.tapUpgrade(tree, 9999, 9999))
    }

    @Test
    fun `never matches non-tappable nodes`() {
        // Centre of n2 (TextView, no tap flag).
        assertNull(NodeResolver.tapUpgrade(tree, 100, 110))
    }

    @Test
    fun `tiniest containing node wins over a larger parent`() {
        val nested = """
            n1 FrameLayout "parent" [0,0][1000,1000] tap
            n2 Button "child" [400,400][500,500] tap
        """.trimIndent()
        assertEquals("n2", NodeResolver.tapUpgrade(nested, 450, 450))
    }

    @Test
    fun `handles negative coordinates in bounds`() {
        val treeWithNeg = """n9 Button "edge" [-50,-50][50,50] tap"""
        assertEquals("n9", NodeResolver.tapUpgrade(treeWithNeg, 0, 0))
        assertNull(NodeResolver.tapUpgrade(treeWithNeg, 60, 0))
    }

    @Test
    fun `tolerates lines without bounds or flags`() {
        val messy = """
            n1 TextView "no bounds here"
            n2 Button "with bounds" [10,10][50,50]
            n3 Button "flagged" [10,10][50,50] tap
        """.trimIndent()
        assertEquals("n3", NodeResolver.tapUpgrade(messy, 20, 20))
    }
}
