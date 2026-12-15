package dev.phoneagent.agent

/**
 * Hey-Google-style wake phrase for phone and desktop. Only a line that
 * starts with CRADEL (common mishearings included) becomes a task.
 *
 * "CRADEL do open notepad" → "open notepad"
 */
object WakeCommandParser {

    private val WAKE = Regex(
        """^(?:(?:hey|ok|okay|hi)\s+)?(?:cradel|cradle|craydel)\b(?:\s+(?:do|please))?\s*[,:]?\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(raw: String): String? {
        val t = raw.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return null
        val rest = WAKE.matchEntire(t)?.groupValues?.get(1)?.trim().orEmpty()
        val cmd = rest.trimStart(',', '.', ':', '-', '—').trim()
        return cmd.takeIf { it.length >= 2 }
    }
}
