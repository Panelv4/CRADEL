package dev.phoneagent.desktop.gui

/**
 * Hey-Google-style wake phrase: only a line that starts with CRADEL
 * (common mishearings included) becomes a task. Everything else is ignored
 * so background speech does not start a run.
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
