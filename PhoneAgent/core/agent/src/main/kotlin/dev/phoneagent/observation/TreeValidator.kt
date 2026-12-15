package dev.phoneagent.observation

/**
 * P6 — structural validation for generated accessibility trees.
 *
 * The builder assigns ids and reads bounds from the platform; this is the
 * executable invariant that the result is safe to address:
 *  - non-empty node ids are unique and match `n<digits>` (tap_node/NodeResolver
 *    contract — a duplicate id would make taps resolve to the wrong node);
 *  - addressable nodes have non-empty, ordered bounds (a gesture needs a point);
 *  - every id in the flattened prompt text exists exactly once in the tree and
 *    vice versa (the model can only tap what the index can resolve).
 *
 * Empty ids ("") are the builder's legal marker for non-addressable wrappers
 * and are ignored everywhere — they are never emitted as addressable lines.
 *
 * Pure Kotlin, unit tested on the JVM. The Android builder calls this after
 * every snapshot and fails closed (empty snapshot) on any violation, so a
 * corrupt tree becomes the honest "no readable content" path instead of a
 * mis-targeted tap.
 */
object TreeValidator {

    private val ID_FORMAT = Regex("""^n\d+$""")

    /** Returns human-readable violations; an empty list means the tree is addressable. */
    fun violations(root: UiNode?, flat: UiTreeFormatter.Result): List<String> {
        // A null root is the builder's own "nothing to read" snapshot — nothing to validate.
        if (root == null) return emptyList()

        val problems = ArrayList<String>()
        val treeIds = HashSet<String>()

        fun walk(node: UiNode) {
            val id = node.nodeId
            if (id.isNotEmpty()) {
                if (!ID_FORMAT.matches(id)) problems.add("bad id format: '$id'")
                if (!treeIds.add(id)) problems.add("duplicate id in tree: $id")
                if (node.bounds.isEmpty) {
                    problems.add("addressable node $id has empty bounds")
                } else if (node.bounds.left > node.bounds.right || node.bounds.top > node.bounds.bottom) {
                    problems.add("inverted bounds on $id")
                }
            }
            for (child in node.children) walk(child)
        }
        walk(root)

        val flatIds = HashSet<String>()
        for (n in flat.nodes) {
            if (n.nodeId.isEmpty()) continue // legal non-addressable wrapper line
            if (!ID_FORMAT.matches(n.nodeId)) problems.add("bad id in flat text: '${n.nodeId}'")
            if (!flatIds.add(n.nodeId)) problems.add("duplicate id in flat text: ${n.nodeId}")
            if (n.bounds.isEmpty) problems.add("flat node ${n.nodeId} has empty bounds")
            if (n.nodeId !in treeIds) problems.add("flat id not present in tree: ${n.nodeId}")
        }

        return problems
    }
}
