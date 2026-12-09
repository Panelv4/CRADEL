package dev.phoneagent.observation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P6 — node-generation validation. Every structural invariant the address
 * chain (tap_node -> index -> AccessibilityNodeInfo) depends on is asserted
 * here; the Android builder fails closed when any of these would be violated.
 */
class TreeValidatorTest {

    private fun node(
        id: String,
        cls: String = "Button",
        bounds: Rect2 = Rect2(0, 0, 100, 50),
        children: List<UiNode> = emptyList()
    ) = UiNode(nodeId = id, className = cls, bounds = bounds, children = children)

    private fun validate(root: UiNode?): List<String> =
        TreeValidator.violations(root, UiTreeFormatter.flatten(root))

    @Test
    fun `valid tree with children passes`() {
        val tree = node(
            "n0",
            children = listOf(
                node("n1", cls = "TextView", bounds = Rect2(0, 0, 200, 40)),
                node("n2", bounds = Rect2(10, 60, 90, 120))
            )
        )
        assertEquals(emptyList<String>(), validate(tree))
    }

    @Test
    fun `duplicate ids in the tree are violations`() {
        val tree = node("n0", children = listOf(node("n0")))
        val v = validate(tree)
        assertTrue("expected duplicate, got $v", v.any { it.contains("duplicate id in tree") })
    }

    @Test
    fun `bad id format is a violation`() {
        val v = validate(node("x9"))
        assertTrue("expected format violation, got $v", v.any { it.contains("bad id format") })
    }

    @Test
    fun `degenerate bounds on an addressable node are violations`() {
        // zero width and inverted (left > right) both collapse to isEmpty
        val zero = validate(node("n0", bounds = Rect2(10, 10, 10, 50)))
        assertTrue("expected empty-bounds, got $zero", zero.any { it.contains("empty bounds") })
        val inverted = validate(node("n0", bounds = Rect2(100, 0, 10, 50)))
        assertTrue("expected empty-bounds, got $inverted", inverted.any { it.contains("empty bounds") })
    }

    @Test
    fun `flat id not present in the tree is a violation`() {
        val tree = node("n0")
        val flat = UiTreeFormatter.flatten(tree)
        assertTrue("fixture must emit n0", flat.nodes.any { it.nodeId == "n0" })
        val ghost = UiTreeFormatter.FlatNode(
            nodeId = "n7", depth = 0, simpleClass = "Button", label = "ghost",
            resourceId = null, bounds = Rect2(0, 0, 10, 10),
            clickable = true, editable = false, scrollable = false,
            checked = false, enabled = true
        )
        val v = TreeValidator.violations(tree, flat.copy(nodes = flat.nodes + ghost))
        assertTrue("expected not-in-tree, got $v", v.any { it.contains("not present in tree") })
    }

    @Test
    fun `duplicate flat ids are violations`() {
        val tree = node("n0", children = listOf(node("n1")))
        val flat = UiTreeFormatter.flatten(tree)
        assertTrue("fixture must emit both nodes", flat.nodes.size >= 2)
        val v = TreeValidator.violations(tree, flat.copy(nodes = flat.nodes + flat.nodes))
        assertTrue("expected flat duplicate, got $v", v.any { it.contains("duplicate id in flat") })
    }

    @Test
    fun `empty-id wrapper lines are legal noise, not violations`() {
        // The builder marks non-addressable wrappers with "" — the formatter may
        // emit such lines; they must never fail validation.
        val tree = node("", cls = "TextView") // labelled wrapper -> interesting -> flat line
        assertEquals(emptyList<String>(), validate(tree))
    }

    @Test
    fun `synthetic multi-root wrapper with empty id is valid`() {
        // Mirrors the fixed builder: WindowRoot wrapper takes "", children hold n0/n1.
        val tree = node(
            "",
            cls = "WindowRoot",
            children = listOf(node("n0"), node("n1", bounds = Rect2(5, 5, 50, 50)))
        )
        assertEquals(emptyList<String>(), validate(tree))
    }

    @Test
    fun `null root is the honest empty snapshot and passes`() {
        assertEquals(emptyList<String>(), TreeValidator.violations(null, UiTreeFormatter.flatten(null)))
    }

    @Test
    fun `the legacy duplicate-n0 synthetic root would have been caught`() {
        // Regression net for the actual builder bug P6 fixed: WindowRoot taking "n0"
        // while the first visible child already owns "n0".
        val tree = node(
            "n0",
            cls = "WindowRoot",
            children = listOf(node("n0"), node("n1"))
        )
        val v = validate(tree)
        assertTrue("expected duplicate, got $v", v.any { it.contains("duplicate id in tree") })
    }
}
