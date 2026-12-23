package dev.phoneagent.observation

/**
 * Drops system-chrome (status/navigation bar, clock) and CRADEL overlay windows
 * before the tree is flattened. The focused window is always kept, so a pulled
 * notification shade or CRADEL's own activity stays readable when it IS the target.
 */
object UiNoiseFilter {
    private const val SYSTEM_UI = "com.android.systemui"

    /**
     * [isOverlay] marks non-application windows (voice orb, status banner, STOP pill).
     * CRADEL's own overlays are never targets while another app is on screen — not even
     * when a touch has made one of them the focused window.
     */
    fun filterRoots(
        roots: List<UiNode>,
        ownPackage: String,
        focusedPackage: String?,
        isOverlay: (UiNode) -> Boolean = { false },
    ): List<UiNode> {
        val controllingOtherApp = roots.any { it.packageName != ownPackage && it.packageName != SYSTEM_UI }
        return roots.filter {
            when {
                controllingOtherApp && it.packageName == ownPackage && isOverlay(it) -> false
                it.packageName == focusedPackage -> true
                else -> it.packageName != SYSTEM_UI && it.packageName != ownPackage
            }
        }.ifEmpty { roots }
    }

    /** Ids still present in [root] — anything filtered out must not stay addressable. */
    fun nodeIds(root: UiNode): Set<String> = buildSet {
        fun walk(node: UiNode) {
            if (node.nodeId.isNotEmpty()) add(node.nodeId)
            node.children.forEach(::walk)
        }
        walk(root)
    }

    private const val YOUTUBE = "com.google.android.youtube"

    /** Video metadata that only costs tokens: counters, timestamps, playback progress. */
    private val VIDEO_NOISE = Regex(
        """(?i)"[^"]*\b([\d.,]+\s?[KMB]? (views|subscribers|likes|comments)|\d+ (seconds?|minutes?|hours?|days?|weeks?|months?|years?) ago|\d+ minutes? \d+ seconds? of)\b[^"]*"""",
    )
    private val TIMESTAMP = Regex(""""\d{1,2}:\d{2}(:\d{2})?( / \d{1,2}:\d{2}(:\d{2})?)?"""")
    private val METADATA_TASK = Regex("""(?i)\b(views?|subscri\w*|likes?|comments?|ago|when|how (long|many|old)|duration|uploaded)\b""")
    private val ACTIONABLE = Regex(""" (tap|edit|scroll|checked)(,[a-z]+)*$""")
    private val LONG_LABEL = Regex(""""([^"]{80})[^"]+"""")

    /**
     * Prompt-only trim for YouTube. Controls are never removed (only their very long
     * labels are shortened), and metadata stays when the task asks about it. Policy and
     * verification keep reading the full tree.
     */
    fun trimPromptTree(tree: String, packageName: String?, task: String): String {
        if (packageName != YOUTUBE) return tree
        val keepMetadata = METADATA_TASK.containsMatchIn(task)
        return tree.lines().mapNotNull { line ->
            val noise = !keepMetadata && !ACTIONABLE.containsMatchIn(line) &&
                (VIDEO_NOISE.containsMatchIn(line) || TIMESTAMP.containsMatchIn(line))
            if (noise) null else LONG_LABEL.replace(line) { "\"${it.groupValues[1]}…\"" }
        }.joinToString("\n")
    }
}
