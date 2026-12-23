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
}
