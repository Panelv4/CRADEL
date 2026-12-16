package dev.phoneagent.agent

/**
 * Two-shot wake: "CRADEL" arms a short window; the next utterance is the task.
 * Clear device commands (alarm / calendar / message / open…) start immediately
 * even without the wake word — speech should not wait on the chat model.
 */
object WakeArm {

    const val WINDOW_MS: Long = 12_000

    @Volatile
    private var armedUntilMs: Long = 0L

    sealed class Decision {
        data class StartTask(val task: String) : Decision()
        data object Listening : Decision()
        data object Pass : Decision()
    }

    fun decide(raw: String, nowMs: Long = System.currentTimeMillis()): Decision {
        val text = raw.trim()
        if (text.isEmpty()) return Decision.Pass

        val wakeTask = WakeCommandParser.parse(text)
        if (wakeTask != null) {
            disarm()
            return Decision.StartTask(wakeTask)
        }
        if (WakeCommandParser.isWakeOnly(text)) {
            arm(nowMs)
            return Decision.Listening
        }
        if (nowMs < armedUntilMs) {
            if (SpokenTask.looksLikeChat(text)) {
                disarm()
                return Decision.Pass
            }
            if (text.length < 4) return Decision.Listening
            disarm()
            return Decision.StartTask(text)
        }
        val direct = SpokenTask.direct(text)
        if (direct != null) return Decision.StartTask(direct)
        return Decision.Pass
    }

    /** Mic tap is the wake — the next utterance is the task. */
    fun arm(nowMs: Long = System.currentTimeMillis()) {
        armedUntilMs = nowMs + WINDOW_MS
    }

    fun disarm() {
        armedUntilMs = 0L
    }

    fun isArmed(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < armedUntilMs
}

/** Deterministic spoken tasklets — no model. Advice/brainstorm never matches. */
object SpokenTask {

    private val OPEN_APP = Regex(
        """(?i)^\s*(?:(?:please|can you|could you|would you)\s+)?(?:open|launch)\s+\w""",
    )

    fun direct(raw: String): String? {
        val t = raw.trim()
        if (t.length < 3) return null
        if (ConversationContext.isAdviceOrBrainstorm(t)) return null
        val slots = TaskSlots.parse("voice", t)
        when (slots.kind) {
            TaskSlots.Kind.MESSAGE -> if (!slots.recipient.isNullOrBlank()) return t
            TaskSlots.Kind.ALARM, TaskSlots.Kind.CALENDAR -> return t
            TaskSlots.Kind.OTHER -> Unit
        }
        if (OPEN_APP.containsMatchIn(t)) return t
        return null
    }

    fun looksLikeChat(raw: String): Boolean {
        val t = raw.trim()
        if (t.isEmpty()) return true
        if (ConversationContext.isAdviceOrBrainstorm(t)) return true
        if (direct(t) != null) return false
        if (WakeCommandParser.parse(t) != null) return false
        return CHAT.containsMatchIn(t)
    }

    private val CHAT = Regex(
        """(?i)^\s*(?:hi|hello|hey|thanks|thank you|good (?:morning|afternoon|night)|""" +
            """how are|how's your|how is your|what(?:'s| is| are| do you| would)|""" +
            """why |who |when |where |tell me\b|explain\b)""",
    )
}
