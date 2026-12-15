package dev.phoneagent.observation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeFormatterTest {

    private fun node(
        id: String,
        cls: String = "android.widget.Button",
        text: String? = null,
        desc: String? = null,
        resId: String? = null,
        bounds: Rect2 = Rect2(0, 0, 100, 100),
        clickable: Boolean = false,
        editable: Boolean = false,
        scrollable: Boolean = false,
        checked: Boolean = false,
        enabled: Boolean = true,
        children: List<UiNode> = emptyList()
    ) = UiNode(
        nodeId = id, className = cls, text = text, contentDescription = desc,
        resourceId = resId, bounds = bounds, clickable = clickable, editable = editable,
        scrollable = scrollable, checked = checked, enabled = enabled, children = children
    )

    @Test
    fun `null root produces an empty result`() {
        val r = UiTreeFormatter.flatten(null)
        assertTrue(r.isEmpty)
        assertEquals("empty", r.hash)
        assertEquals("", r.text)
    }

    @Test
    fun `layout wrappers are skipped but children are kept`() {
        val tree = node(
            "n0", cls = "android.widget.FrameLayout", bounds = Rect2(0, 0, 1080, 2400),
            children = listOf(
                node("n1", text = "Wi-Fi", clickable = true),
                node("n2", cls = "android.widget.LinearLayout", children = listOf(
                    node("n3", text = "Bluetooth", clickable = true)
                ))
            )
        )
        val r = UiTreeFormatter.flatten(tree)
        assertEquals(2, r.nodes.size)
        assertEquals(listOf("n1", "n3"), r.nodes.map { it.nodeId })
        assertTrue(r.text.contains("\"Wi-Fi\""))
        assertTrue(r.text.contains("tap"))
    }

    @Test
    fun `uninteresting wrappers do not add indentation`() {
        val tree = node("n0", text = "outer", children = listOf(
            node("n1", cls = "android.widget.LinearLayout", children = listOf(
                node("n2", text = "inner")
            ))
        ))
        val r = UiTreeFormatter.flatten(tree)
        assertEquals(listOf("n0", "n2"), r.nodes.map { it.nodeId })
        // Both are direct children of the interesting node n0: the wrapper between them
        // must not push n2 deeper.
        assertEquals(1, r.nodes[1].depth)
        assertEquals(0, r.nodes[0].depth)
    }

    @Test
    fun `a deep chain of wrappers stays shallow`() {
        var current: UiNode = node("n99", text = "deep")
        repeat(30) { i ->
            current = node("w$i", cls = "android.widget.FrameLayout", children = listOf(current))
        }
        val r = UiTreeFormatter.flatten(node("n0", text = "top", children = listOf(current)))
        assertEquals(2, r.nodes.size)
        // Indentation is capped, so 30 wrappers cannot produce a 30-deep line.
        assertTrue(r.nodes[1].depth <= 6)
    }

    @Test
    fun `node cap truncates and reports it`() {
        val children = (0 until 300).map { node("n$it", text = "item $it") }
        val r = UiTreeFormatter.flatten(node("n0", cls = "android.widget.FrameLayout", children = children), maxNodes = 10)
        assertEquals(10, r.nodes.size)
        assertTrue(r.truncated)
    }

    @Test
    fun `character cap truncates and reports it`() {
        val children = (0 until 50).map { node("n$it", text = "x".repeat(100)) }
        val r = UiTreeFormatter.flatten(
            node("n0", cls = "android.widget.FrameLayout", children = children),
            maxChars = 400
        )
        assertTrue(r.truncated)
        assertTrue(r.text.length <= 400)
    }

    @Test
    fun `hash is stable for identical trees`() {
        val a = UiTreeFormatter.flatten(node("n0", text = "Settings", clickable = true))
        val b = UiTreeFormatter.flatten(node("n0", text = "Settings", clickable = true))
        assertEquals(a.hash, b.hash)
    }

    @Test
    fun `hash changes when the screen changes`() {
        val before = UiTreeFormatter.flatten(node("n0", text = "Wi-Fi off", clickable = true))
        val after = UiTreeFormatter.flatten(node("n0", text = "Wi-Fi on", clickable = true))
        assertNotEquals(before.hash, after.hash)
    }

    @Test
    fun `checked state participates in the hash`() {
        val off = UiTreeFormatter.flatten(node("n0", text = "Wi-Fi", checked = false))
        val on = UiTreeFormatter.flatten(node("n0", text = "Wi-Fi", checked = true))
        assertNotEquals(off.hash, on.hash)
    }

    @Test
    fun `simple class and short resource id are compact`() {
        val n = node(
            "n0",
            cls = "androidx.appcompat.widget.AppCompatButton",
            resId = "com.android.settings:id/search"
        )
        assertEquals("AppCompatButton", n.simpleClass)
        assertEquals("search", n.shortResourceId)
    }

    @Test
    fun `empty labels never become interesting on their own`() {
        val r = UiTreeFormatter.flatten(
            node("n0", cls = "android.view.View", text = "   ")
        )
        assertTrue(r.nodes.isEmpty())
    }

    @Test
    fun `disabled nodes are marked in the rendered line`() {
        val r = UiTreeFormatter.flatten(node("n0", text = "Apply", clickable = true, enabled = false))
        assertTrue(r.text.contains("disabled"))
    }
}
