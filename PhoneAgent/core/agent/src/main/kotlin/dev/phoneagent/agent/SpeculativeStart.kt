package dev.phoneagent.agent

import dev.phoneagent.actions.Action

/**
 * First-step fast path: if the accessibility tree has **exactly one**
 * tappable node whose label (or resource id) matches a content word from
 * the task, return that tap without waiting on the model.
 *
 * Unique-match only — two candidates means the model has to choose.
 * Never types, never presses system buttons, never opens URLs.
 */
object SpeculativeStart {
    private val STOP = setOf(
        "the", "and", "for", "turn", "on", "off", "to", "a", "an", "of", "in",
        "please", "tap", "click", "press", "then", "with", "from", "into",
        "my", "me", "i", "you", "it", "this", "that", "open", "launch", "start",
        "enable", "disable", "set", "go", "now", "want", "need", "make",
    )
    private val NODE = Regex("""^\s*(n\d+)\s+\S+""")
    private val QUOTED = Regex("\"([^\"]+)\"")
    private val RES_ID = Regex("""#([A-Za-z0-9_./]+)""")
    private val OPEN = Regex("""^(?i)(open|launch|start)\s+(.+)$""")

    /** Connectors, punctuation, or an action verb after the first word ("Play Store" is fine). */
    internal val EXTRA_CLAUSE = Regex(
        """(?i)[,;:\n]|[.!?]\s|&\s|\b(?:and|then|to|for|with|so|after|before)\b|""" +
            """(?<=\S\s)(?:say|send|type|search|tell|ask|write|call|message|text|play)\b""" +
            """(?!\s+(?:store|games|music|books)\b)""",
    )

    fun propose(task: String, treeText: String): Action? {
        val trimmed = task.trim()
        if (trimmed.isEmpty() || treeText.isBlank()) return null

        OPEN.matchEntire(trimmed)?.let { m ->
            val name = m.groupValues[2].trim().trimEnd('.', '!', '?')
            // A compound request goes to the model whole: no app name, no guessed tap.
            if (EXTRA_CLAUSE.containsMatchIn(name)) return null
            if (name.length in 2..24) return Action.OpenApp(name)
        }

        val tokens = tokens(trimmed)
        if (tokens.isEmpty()) return null
        val tapLines = treeText.lineSequence().filter { isTappable(it) }.toList()
        if (tapLines.isEmpty()) return null

        val hits = LinkedHashMap<String, String>() // nodeId -> label
        for (line in tapLines) {
            val id = NODE.find(line)?.groupValues?.get(1) ?: continue
            val label = QUOTED.find(line)?.groupValues?.get(1).orEmpty()
            val rid = RES_ID.find(line)?.groupValues?.get(1).orEmpty()
            val hay = (label + " " + rid).lowercase()
            if (tokens.any { it.length >= 3 && hay.contains(it) }) {
                hits[id] = label.ifBlank { rid }
            }
        }
        if (hits.size != 1) return null
        val (id, _) = hits.entries.first()
        return Action.TapNode(id)
    }

    internal fun tokens(task: String): List<String> =
        task.lowercase()
            .split(Regex("[^a-z0-9+]+"))
            .filter { it.length >= 3 && it !in STOP }

    private fun isTappable(line: String): Boolean {
        val flags = line.substringAfterLast(']', missingDelimiterValue = "")
        return "tap" in flags.split(',').map { it.trim() }
    }
}
