package dev.phoneagent.agent

/**
 * Whole-utterance match for a command that one native call fully satisfies.
 * Deliberately narrow: anything compound, dated or unusual goes back to the model.
 */
object SingleCommand {
    private val ALARM = Regex(
        """(?i)^\s*(?:(?:hey\s+)?cradel[,\s]+)?(?:(?:please|can you|could you)\s+)?""" +
            """(?:set\s+(?:an?\s+|the\s+|my\s+)?alarm\s+(?:for|at)|wake\s+me(?:\s+up)?\s+at)\s+""" +
            """\d{1,2}(?:[:.]\d{2})?\s*(?:a\.?\s?m\.?|p\.?\s?m\.?)?(?:\s+please)?\s*[.!]?\s*$""",
    )

    fun isPlainAlarm(task: String): Boolean = ALARM.matches(task)

    private val OPEN = Regex(
        """(?i)^\s*(?:(?:hey\s+)?cradel[,\s]+)?(?:(?:please|can you|could you)\s+)?""" +
            """(?:open|launch|start)\s+(?:(?:the|my)\s+)?(.+?)(?:\s+app)?(?:\s+please)?\s*[.!?]?\s*$""",
    )
    private val QUALIFIER = Regex("""(?i)\s(?:on|in|at|from)\b""")

    /** The app named by a bare "open <app>", or null when the request asks for anything more. */
    fun plainOpenTarget(task: String): String? {
        val name = OPEN.matchEntire(task)?.groupValues?.get(1)?.trim() ?: return null
        if (name.length !in 2..24 || QUALIFIER.containsMatchIn(name)) return null
        if (SpeculativeStart.EXTRA_CLAUSE.containsMatchIn(name)) return null
        return name
    }

    /** True when [launched] (label or requested name) is exactly the app the task named. */
    fun isSameApp(target: String, launched: String?): Boolean {
        fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        return launched != null && key(target) == key(launched)
    }
}
