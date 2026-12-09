package dev.phoneagent.observation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetOfMarksTest {

    private val mapper = CoordinateMapper(540, 1200, 1080, 2400)

    private fun node(
        id: String,
        text: String? = null,
        bounds: Rect2 = Rect2(0, 0, 200, 100),
        clickable: Boolean = false,
        editable: Boolean = false
    ) = UiTreeFormatter.FlatNode(
        nodeId = id,
        depth = 0,
        simpleClass = "Button",
        label = text,
        resourceId = null,
        bounds = bounds,
        clickable = clickable,
        editable = editable,
        scrollable = false,
        checked = false,
        enabled = true
    )

    @Test
    fun `clickable nodes are marked before plain labels`() {
        val marks = SetOfMarks.build(
            listOf(
                node("n1", "label one", Rect2(0, 0, 300, 200)),
                node("n2", "button", Rect2(0, 400, 300, 500), clickable = true)
            ),
            mapper
        )
        assertEquals("n2", marks.first().nodeId)
        assertEquals(1, marks.first().index)
    }

    @Test
    fun `mark indices are one-based and contiguous`() {
        val nodes = (0 until 5).map {
            node("n$it", "item $it", Rect2(0, it * 200, 300, it * 200 + 100), clickable = true)
        }
        val marks = SetOfMarks.build(nodes, mapper)
        assertEquals(listOf(1, 2, 3, 4, 5), marks.map { it.index })
    }

    @Test
    fun `tiny nodes are skipped`() {
        val marks = SetOfMarks.build(listOf(node("n1", "tiny", Rect2(0, 0, 3, 3))), mapper)
        assertTrue(marks.isEmpty())
    }

    @Test
    fun `max marks is respected`() {
        val nodes = (0 until 100).map {
            node("n$it", "item $it", Rect2(0, it * 50, 300, it * 50 + 40), clickable = true)
        }
        assertEquals(10, SetOfMarks.build(nodes, mapper, maxMarks = 10).size)
    }

    @Test
    fun `nearby nodes do not stack labels`() {
        val nodes = listOf(
            node("n1", "a", Rect2(0, 100, 300, 140), clickable = true),
            node("n2", "b", Rect2(0, 102, 300, 142), clickable = true)
        )
        val marks = SetOfMarks.build(nodes, mapper, minSpacingPx = 50)
        assertEquals(1, marks.size)
    }

    @Test
    fun `mark labels are converted into image space`() {
        val marks = SetOfMarks.build(
            listOf(node("n1", "button", Rect2(200, 600, 600, 800), clickable = true)),
            mapper
        )
        // Screen 200..600 x 600..800 at 0.5x -> image 100..300 x 300..400
        assertEquals(Rect2(100, 300, 300, 400), marks.first().bounds)
    }

    @Test
    fun `describe maps numbers to node ids and labels`() {
        val marks = SetOfMarks.build(
            listOf(node("n7", "Wi-Fi", Rect2(0, 0, 300, 100), clickable = true)),
            mapper
        )
        val text = SetOfMarks.describe(marks)
        assertTrue(text.contains("1 -> n7"))
        assertTrue(text.contains("Wi-Fi"))
    }

    @Test
    fun `describe handles no marks`() {
        assertEquals("(no marks)", SetOfMarks.describe(emptyList()))
    }

    @Test
    fun `node id resolution accepts number spellings`() {
        val marks = SetOfMarks.build(
            listOf(
                node("n7", "a", Rect2(0, 0, 300, 100), clickable = true),
                node("n8", "b", Rect2(0, 400, 300, 500), clickable = true)
            ),
            mapper
        )
        assertEquals("n7", SetOfMarks.nodeIdFor(marks, "1"))
        assertEquals("n8", SetOfMarks.nodeIdFor(marks, "mark 2"))
        assertEquals("n8", SetOfMarks.nodeIdFor(marks, "#2"))
        assertNull(SetOfMarks.nodeIdFor(marks, "99"))
        assertNull(SetOfMarks.nodeIdFor(marks, "none"))
    }

    @Test
    fun `empty node list produces no marks`() {
        assertTrue(SetOfMarks.build(emptyList(), mapper).isEmpty())
    }
}
