package dev.phoneagent.observation

/**
 * Set-of-marks: numbers drawn on the screenshot so the model can say "tap mark 4" instead of
 * guessing pixel coordinates.
 *
 * This file only *decides* which nodes get a mark and where it goes (pure, testable). Drawing
 * happens in [ScreenshotCapturer] on the Android side.
 *
 * Rules that make marks useful rather than noisy:
 *  - Only visible, addressable nodes with a meaningful size get a mark.
 *  - At most [maxMarks], preferring clickable/editable nodes over plain labels.
 *  - Marks are placed at the node's left-centre, and a small minimum spacing is enforced so the
 *    numbers do not stack into an unreadable blob.
 *  - The mark index is what the model types; the node id is what `tap_node` needs, so the prompt
 *    carries the mapping and both routes remain valid.
 */
object SetOfMarks {

    data class Mark(
        val index: Int,
        val nodeId: String,
        /** Where the number is drawn, in image coordinates. */
        val labelAt: Rect2,
        /** The node's box in image coordinates (useful for debugging and for drawing a border). */
        val bounds: Rect2,
        val label: String?
    )

    const val DEFAULT_MAX_MARKS = 40

    fun build(
        nodes: List<UiTreeFormatter.FlatNode>,
        mapper: CoordinateMapper,
        maxMarks: Int = DEFAULT_MAX_MARKS,
        minSpacingPx: Int = 18
    ): List<Mark> {
        if (nodes.isEmpty()) return emptyList()

        // Interaction first: a model can tap a label, but it should prefer real controls.
        val ordered = nodes
            .filter { it.bounds.width > 6 && it.bounds.height > 6 }
            .sortedWith(
                compareByDescending<UiTreeFormatter.FlatNode> { it.clickable || it.editable }
                    .thenByDescending { it.bounds.area }
            )

        val marks = ArrayList<Mark>(maxMarks)
        val taken = ArrayList<Pair<Int, Int>>(maxMarks)

        for (node in ordered) {
            if (marks.size >= maxMarks) break
            val imageBounds = mapper.toImage(node.bounds)
            // Centre of the node's left edge, kept inside the image.
            val x = imageBounds.left.coerceIn(2, mapper.imageWidth - 2)
            val y = (imageBounds.centerY).coerceIn(2, mapper.imageHeight - 2)

            if (taken.any { (tx, ty) ->
                    kotlin.math.abs(tx - x) < minSpacingPx && kotlin.math.abs(ty - y) < minSpacingPx
                }
            ) {
                continue
            }
            taken.add(x to y)

            marks.add(
                Mark(
                    index = marks.size + 1,
                    nodeId = node.nodeId,
                    labelAt = Rect2(x, y, x, y),
                    bounds = imageBounds,
                    label = node.label
                )
            )
        }
        return marks
    }

    /**
     * Text block describing the marks, used in the vision prompt so a model can map a number to
     * a node id without the image carrying that information.
     */
    fun describe(marks: List<Mark>): String {
        if (marks.isEmpty()) return "(no marks)"
        return marks.joinToString("\n") { mark ->
            val label = mark.label?.let { " \"${it.take(40)}\"" } ?: ""
            "${mark.index} -> ${mark.nodeId}$label"
        }
    }

    /** Resolves "4" or "mark 4" or "n4" to a node id, for `tap` actions that used a mark. */
    fun nodeIdFor(marks: List<Mark>, raw: String): String? {
        val digits = raw.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        val index = digits.toIntOrNull() ?: return null
        return marks.firstOrNull { it.index == index }?.nodeId
    }
}
