package dev.phoneagent.agent

/**
 * Compact conversational context for the assistant turn.
 *
 * Do not dump the entire transcript into every request. Older turns collapse
 * to an extractive summary (data, not instructions). Recent turns stay
 * verbatim. Task/notice rows must already have been filtered by the caller
 * ([dev.phoneagent.data.ConversationRepository.conversationOnly] on Android).
 *
 * No model call, no invented memory.
 */
object ConversationContext {

    const val RECENT_TURNS = 8
    const val SUMMARY_MAX_CHARS = 400
    const val SUMMARY_SOURCE_TURNS = 6

    data class Turn(
        val role: String,
        val text: String,
        val kind: String = "chat",
    )

    data class Compact(
        val summary: String,
        val recent: List<Turn>,
        val pendingClarification: String?,
    )

    fun compact(turns: List<Turn>): Compact {
        val pending = pendingQuestion(turns)
        if (turns.size <= RECENT_TURNS) {
            return Compact(summary = "", recent = turns, pendingClarification = pending)
        }
        val older = turns.dropLast(RECENT_TURNS)
        val recent = turns.takeLast(RECENT_TURNS)
        return Compact(
            summary = summarize(older),
            recent = recent,
            pendingClarification = pending,
        )
    }

    /** Last assistant clarification still waiting on an answer. */
    fun pendingQuestion(turns: List<Turn>): String? {
        val last = turns.lastOrNull() ?: return null
        if (last.role != "assistant") return null
        if (last.kind != "clarification") return null
        return last.text.trim().takeIf { it.isNotEmpty() }
    }

    /**
     * A short follow-up that fills a slot the assistant just asked for
     * (date/time, message body, which app) — not a new topic.
     */
    fun fillsPendingSlot(pending: String?, userText: String): Boolean {
        val p = pending?.lowercase()?.trim().orEmpty()
        val u = userText.trim()
        if (p.isEmpty() || u.isEmpty() || u.length > 120) return false
        val asking = listOf(
            "date", "time", "when", "which", "what should i say", "say to",
            "what would you like me to say", "who", "title",
        )
        if (asking.none { it in p }) return false
        if (isTopicSwitch(u)) return false
        return true
    }

    fun isAdviceOrBrainstorm(userText: String): Boolean {
        val t = userText.trim()
        if (t.isEmpty()) return false
        return ADVICE.containsMatchIn(t) || BRAINSTORM.containsMatchIn(t)
    }

    fun isTopicSwitch(userText: String): Boolean {
        val t = userText.trim()
        return TOPIC_SWITCH.containsMatchIn(t)
    }

    private fun summarize(older: List<Turn>): String {
        val lines = older.takeLast(SUMMARY_SOURCE_TURNS).mapNotNull { turn ->
            val clip = turn.text.trim().replace('\n', ' ').take(80)
            if (clip.isEmpty()) null
            else "${turn.role}: $clip"
        }
        if (lines.isEmpty()) return ""
        return lines.joinToString(" · ").take(SUMMARY_MAX_CHARS)
    }

    private val ADVICE = Regex(
        """(?i)^(how (?:would|do|can|should) i\b|what (?:would you recommend|do you recommend|calendar system)|(?:what(?:'s| is) a good way)|should i \w)""",
    )
    private val BRAINSTORM = Regex(
        """(?i)^(i should probably\b|maybe i (?:should|could)\b|what if i\b|i was thinking\b|we could explore\b)""",
    )
    private val TOPIC_SWITCH = Regex(
        """(?i)^(anyway\b|unrelated\b|different topic\b|by the way\b|btw\b)""",
    )
}
