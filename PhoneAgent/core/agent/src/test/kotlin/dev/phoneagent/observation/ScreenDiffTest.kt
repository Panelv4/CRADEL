package dev.phoneagent.observation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenDiffTest {

    private val wifiOn = """
        n0 Screen "Settings"
        n1 Toggle "Wi-Fi" #wifi [10,10][100,100] tap off
        n2 Text "Connected" [10,120][200,160]
    """.trimIndent()

    private val wifiOff = """
        n0 Screen "Settings"
        n1 Toggle "Wi-Fi" #wifi [10,10][100,100] tap on
        n2 Text "Disconnected" [10,120][200,160]
    """.trimIndent()

    @Test
    fun `identical trees produce no detail`() {
        assertNull(ScreenDiff.summarize(wifiOn, wifiOn))
    }

    @Test
    fun `the changed node lines are named`() {
        val detail = ScreenDiff.summarize(wifiOn, wifiOff)!!
        assertTrue(detail, detail.contains("gone:"))
        assertTrue(detail, detail.contains("new:"))
        // The toggle line changed, so it must appear in the summary.
        assertTrue(detail, detail.contains("Wi-Fi"))
        assertTrue("detail=$detail", detail.contains("2 node lines changed") || detail.contains("gone:"))
    }

    @Test
    fun `detail is hard-capped so prompts and audit lines stay small`() {
        val big1 = (1..500).joinToString("\n") { "n$it Text \"old $it\"" }
        val big2 = (1..500).joinToString("\n") { "n$it Text \"new $it\"" }
        val detail = ScreenDiff.summarize(big1, big2)!!
        assertTrue(detail.length <= ScreenDiff.MAX_DETAIL_CHARS)
        assertTrue(detail, detail.contains("node lines changed"))
    }

    @Test
    fun `reordered but identical node lines are reported honestly`() {
        val a = "n1 A\nn2 B"
        val b = "n2 B\nn1 A"
        val detail = ScreenDiff.summarize(a, b)!!
        assertTrue(detail, detail.contains("layout reordered"))
        assertEquals("layout reordered (2 node lines)", detail)
    }
}
