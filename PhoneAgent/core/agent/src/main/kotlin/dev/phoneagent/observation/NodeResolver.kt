package dev.phoneagent.observation

/**
 * Resolves raw tap coordinates to an accessibility node when one clearly contains the
 * point (spec: prefer node actions over raw coordinates).
 *
 * This is NOT guessing: the model supplied a real screen point, and we only upgrade the
 * action when a *tappable* node's bounds provably contain it. If no node matches, the
 * original coordinate tap is kept. Vision-mode taps are rescaled to screen coordinates
 * by the loop before this runs, so bounds comparison uses the same coordinate space.
 *
 * Pure Kotlin: the tree line format is produced by [UiTreeFormatter] and unit tested here.
 */
object NodeResolver {

    private val BOUNDS = Regex("""\[-?\d+,-?\d+]\[-?\d+,-?\d+]""")
    private val NODE_ID = Regex("""^\s*n(\d+)\b""")

    /**
     * Returns the node id of the smallest tappable node whose bounds contain (x, y),
     * or null when no node claims the point.
     *
     * A node is "tappable" when its flag segment (text after the last `]`) lists `tap`
     * (the formatter only writes flags for interactive nodes).
     */
    fun tapUpgrade(treeText: String, x: Int, y: Int): String? {
        var bestId: String? = null
        var bestArea = Long.MAX_VALUE
        for (line in treeText.lineSequence()) {
            val idMatch = NODE_ID.find(line) ?: continue
            val boundsMatch = BOUNDS.find(line) ?: continue
            val flags = line.substringAfterLast(']', missingDelimiterValue = "")
                .split(',').map { it.trim() }
            if ("tap" !in flags) continue
            val nums = boundsMatch.value
                .trim('[', ']').split("][")
                .flatMap { it.split(',').mapNotNull(String::toIntOrNull) }
            if (nums.size != 4) continue
            val (l, t, r, b) = nums
            if (x < l || x > r || y < t || y > b) continue
            val area = (r.toLong() - l) * (b.toLong() - t)
            if (area in 0 until bestArea) {
                bestArea = area
                bestId = "n${idMatch.groupValues[1]}"
            }
        }
        return bestId
    }
}
