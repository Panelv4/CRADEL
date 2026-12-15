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
            armedUntilMs = nowMs + WINDOW_MS
            return Decision.Listening
        }
        if (nowMs < armedUntilMs) {
            disarm()
            return Decision.StartTask(text)
        }
        val direct = SpokenTask.direct(text)
        if (direct != null) return Decision.StartTask(direct)
        return Decision.Pass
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
}
