package dev.phoneagent.observation

/**
 * Flattens a [UiNode] tree into the compact, line-per-node text the model sees.
 *
 * Rules that matter for small models:
 *  - Only "interesting" nodes are emitted (clickable, editable, scrollable, checkable,
 *    labelled, or a known interactive widget). Layout wrappers are noise.
 *  - Every line starts with the stable node id so `tap_node` can address it.
 *  - Output is capped by node count AND character count; the cap is reported, never silent.
 *
 * Pure Kotlin: no Android imports, so this is unit tested on the JVM.
 */
object UiTreeFormatter {

    const val DEFAULT_MAX_NODES = 120
    const val DEFAULT_MAX_CHARS = 6000
    private const val MAX_TEXT_CHARS = 120

    private val INTERACTIVE_CLASSES = setOf(
        "Button", "ImageButton", "EditText", "TextView", "Switch", "CheckBox", "RadioButton",
        "CompoundButton", "SeekBar", "Spinner", "Tab", "MenuItem", "ImageView", "CheckBox"
    )

    private val STRUCTURAL_CLASSES = setOf(
        "FrameLayout", "LinearLayout", "RelativeLayout", "ViewGroup", "View", "RecyclerView",
        "ListView", "ScrollView", "NestedScrollView", "ConstraintLayout", "CoordinatorLayout"
    )

    data class FlatNode(
        val nodeId: String,
        val depth: Int,
        val simpleClass: String,
        val label: String?,
        val resourceId: String?,
        val bounds: Rect2,
        val clickable: Boolean,
        val editable: Boolean,
        val scrollable: Boolean,
        val checked: Boolean,
        val enabled: Boolean
    )

    data class Result(
        val nodes: List<FlatNode>,
        val text: String,
        val hash: String,
        val truncated: Boolean,
        val visitedCount: Int
    ) {
        val isEmpty: Boolean get() = nodes.isEmpty()
    }

    fun flatten(
        root: UiNode?,
        maxNodes: Int = DEFAULT_MAX_NODES,
        maxChars: Int = DEFAULT_MAX_CHARS
    ): Result {
        if (root == null) return Result(emptyList(), "", "empty", false, 0)

        val flat = ArrayList<FlatNode>()
        var visited = 0
        var truncated = false

        fun visit(node: UiNode, depth: Int) {
            visited += 1
            if (isInteresting(node)) {
                if (flat.size >= maxNodes) {
                    truncated = true
                } else {
                    flat.add(
                        FlatNode(
                            nodeId = node.nodeId,
                            depth = depth,
                            simpleClass = node.simpleClass,
                            label = node.label?.take(MAX_TEXT_CHARS),
                            resourceId = node.shortResourceId,
                            bounds = node.bounds,
                            clickable = node.clickable,
                            editable = node.editable,
                            scrollable = node.scrollable,
                            checked = node.checked,
                            enabled = node.enabled
                        )
                    )
                }
            }
            // Depth for children only increments when the current node was interesting,
            // otherwise the indentation would balloon on deep layout wrappers.
            val childDepth = if (isInteresting(node)) depth + 1 else depth
            for (child in node.children) visit(child, childDepth)
        }
        visit(root, 0)

        val builder = StringBuilder()
        for (node in flat) {
            val line = render(node)
            if (builder.length + line.length + 1 > maxChars) {
                truncated = true
                break
            }
            builder.append(line).append('\n')
        }

        return Result(
            nodes = flat,
            text = builder.toString(),
            hash = TreeHasher.hash(flat),
            truncated = truncated,
            visitedCount = visited
        )
    }

    fun isInteresting(node: UiNode): Boolean {
        if (node.clickable || node.editable || node.scrollable || node.checkable) return true
        if (!node.label.isNullOrBlank()) return true
        val simple = node.simpleClass
        return simple in INTERACTIVE_CLASSES && simple !in STRUCTURAL_CLASSES
    }

    /** one line per node: `n3 Button "Wi-Fi" #wifi [540,860][900,980] tap` */
    private fun render(node: FlatNode): String {
        val sb = StringBuilder()
        sb.append("  ".repeat(node.depth.coerceAtMost(6)))
        sb.append(node.nodeId).append(' ')
        sb.append(node.simpleClass)

        node.label?.let { sb.append(" \"").append(it.replace('\n', ' ')).append('"') }
        node.resourceId?.let { sb.append(" #").append(it) }

        if (!node.bounds.isEmpty) {
            sb.append(" [").append(node.bounds.left).append(',')
                .append(node.bounds.top).append("][")
                .append(node.bounds.right).append(',')
                .append(node.bounds.bottom).append(']')
        }

        val flags = ArrayList<String>(3)
        if (node.clickable) flags.add("tap")
        if (node.editable) flags.add("edit")
        if (node.scrollable) flags.add("scroll")
        if (node.checked) flags.add("checked")
        if (!node.enabled) flags.add("disabled")
        if (flags.isNotEmpty()) sb.append(' ').append(flags.joinToString(","))

        return sb.toString()
    }
}

/**
 * Stable hash of a flattened tree, used to detect "nothing changed" between steps so the
 * loop can tell the model its last action had no visible effect.
 */
object TreeHasher {
    fun hash(nodes: List<UiTreeFormatter.FlatNode>): String {
        if (nodes.isEmpty()) return "empty"
        var h = 1125899906842597L // prime seed
        for (node in nodes) {
            h = 31 * h + node.nodeId.hashCode()
            h = 31 * h + node.simpleClass.hashCode()
            h = 31 * h + (node.label?.hashCode() ?: 0)
            h = 31 * h + (node.resourceId?.hashCode() ?: 0)
            h = 31 * h + node.bounds.hashCode()
            h = 31 * h + (if (node.checked) 1 else 0)
            h = 31 * h + (if (node.enabled) 2 else 0)
        }
        return h.toULong().toString(16)
    }
}
