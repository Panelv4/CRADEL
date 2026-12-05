package dev.phoneagent.observation

/**
 * Node-level change summary for the verify step (Phase 1 task P1-4).
 *
 * The flat tree text is one line per node (`n3 Toggle "Wi-Fi" …`), so a line diff says
 * WHICH node changed — not merely that a hash moved. Hash equality still short-circuits
 * (identical text cannot produce a diff); this only runs when something did change, and
 * the answer travels into the step's result (audit + model history) and the run view.
 */
object ScreenDiff {

    /** Hard cap so a diff can never bloat a prompt line or an audit record. */
    const val MAX_DETAIL_CHARS = 140

    /** Compact description of the change from [before] to [after], or null if identical. */
    fun summarize(before: String, after: String): String? {
        if (before == after) return null
        val b = before.lines().filter { it.isNotBlank() }.toSet()
        val a = after.lines().filter { it.isNotBlank() }.toSet()
        val removed = b - a
        val added = a - b
        if (removed.isEmpty() && added.isEmpty()) {
            // Same node lines, different raw text: ordering or whitespace only.
            return "layout reordered (${b.size} node lines)"
        }
        val total = removed.size + added.size
        val head = if (total > 2) "$total node lines changed; " else ""
        val parts = buildList {
            removed.firstOrNull()?.let { add("gone: ${compact(it)}") }
            added.firstOrNull()?.let { add("new: ${compact(it)}") }
        }
        return (head + parts.joinToString(", ")).take(MAX_DETAIL_CHARS)
    }

    private fun compact(line: String): String =
        if (line.length <= 60) line else line.take(57) + "..."
}
