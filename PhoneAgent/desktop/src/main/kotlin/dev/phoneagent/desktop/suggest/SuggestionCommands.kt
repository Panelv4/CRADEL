package dev.phoneagent.desktop.suggest

/** Pure parser for terminal commands — no I/O, fully unit-testable. */
object SuggestionCommands {

    fun parse(line: String): SuggestionCommand {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return SuggestionCommand.Unknown(raw = "")
        val parts = trimmed.split(Regex("\\s+"))
        val verb = parts[0].lowercase()
        val id = parts.getOrNull(1)
        return when (verb) {
            "accept", "a" -> SuggestionCommand.Accept(id)
            "dismiss", "d" -> SuggestionCommand.Dismiss(id)
            "defer" -> SuggestionCommand.Defer(id)
            "evidence", "ev" -> SuggestionCommand.Evidence(id)
            "why" -> SuggestionCommand.Why(id)
            "follow-up", "followup", "fu" -> SuggestionCommand.FollowUp(id)
            "pause" -> SuggestionCommand.Pause
            "resume" -> SuggestionCommand.Resume
            "mute" -> SuggestionCommand.Mute(parts.getOrNull(1)?.toLongOrNull())
            "unmute" -> SuggestionCommand.Unmute
            "list", "ls" -> SuggestionCommand.ListSuggestions
            "help", "?" -> SuggestionCommand.Help
            "quit", "exit", "q" -> SuggestionCommand.Quit
            else -> SuggestionCommand.Unknown(raw = trimmed)
        }
    }

    const val HELP_TEXT: String =
        "commands: accept [id] | dismiss [id] | defer [id] | evidence [id] | " +
            "why [id] | follow-up [id] | pause | resume | mute [minutes] | unmute | " +
            "list | help | quit — nothing runs until you approve a prepared proposal"
}
