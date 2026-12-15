package dev.phoneagent.agent

/**
 * Gate on [dev.phoneagent.actions.Action.Done]: irreversible claims
 * (sent / created / scheduled) require evidence in the accessibility tree.
 * Opening an app or tapping Send is not proof.
 */
object DonePostcondition {

    sealed interface Verdict {
        val summary: String
        data class Verified(override val summary: String) : Verdict
        data class Unverified(override val summary: String) : Verdict
    }

    fun evaluate(
        task: String,
        summary: String,
        treeText: String,
        slots: TaskSlots,
    ): Verdict {
        val claim = summary.trim()
        val tree = treeText
        val messageClaim = CLAIMS_SENT.containsMatchIn(claim) ||
            (slots.kind == TaskSlots.Kind.MESSAGE && CLAIMS_DONE.containsMatchIn(claim))
        val eventClaim = CLAIMS_EVENT.containsMatchIn(claim) ||
            (slots.kind == TaskSlots.Kind.CALENDAR && CLAIMS_DONE.containsMatchIn(claim))
        val alarmClaim = CLAIMS_ALARM.containsMatchIn(claim) ||
            (slots.kind == TaskSlots.Kind.ALARM && CLAIMS_DONE.containsMatchIn(claim))
        return when {
            messageClaim ->
                if (messageVerified(slots, tree)) Verdict.Verified(claim)
                else Verdict.Unverified(unverifiedLine("message send", claim))
            eventClaim ->
                if (calendarVerified(slots, tree)) Verdict.Verified(claim)
                else Verdict.Unverified(unverifiedLine("calendar event", claim))
            alarmClaim ->
                if (alarmVerified(slots, tree)) Verdict.Verified(claim)
                else Verdict.Unverified(unverifiedLine("alarm", claim))
            else -> Verdict.Verified(claim)
        }
    }

    fun messageVerified(slots: TaskSlots, tree: String): Boolean {
        val body = slots.body?.takeIf { it.isNotBlank() } ?: return false
        val who = slots.recipient?.takeIf { it.isNotBlank() } ?: return false
        if (!containsIgnoreCase(tree, body)) return false
        if (!containsIgnoreCase(tree, who)) return false
        return SENT_MARK.containsMatchIn(tree)
    }

    fun calendarVerified(slots: TaskSlots, tree: String): Boolean {
        val title = slots.title
        if (!title.isNullOrBlank() && !containsIgnoreCase(tree, title)) return false
        val time = slots.time ?: return false
        return treeHasClock(tree, time)
    }

    fun alarmVerified(slots: TaskSlots, tree: String): Boolean {
        val time = slots.time ?: return false
        if (wrongMeridiem(tree, time)) return false
        return treeHasClock(tree, time)
    }

    private fun treeHasClock(tree: String, time: ClockTime.Hms): Boolean {
        if (tree.contains(time.display24())) return true
        if (containsIgnoreCase(tree, time.display12())) return true
        val h12 = if (time.hour24 % 12 == 0) 12 else time.hour24 % 12
        val compact = "%d:%02d".format(h12, time.minute)
        val suffix = if (time.hour24 < 12) "AM" else "PM"
        return containsIgnoreCase(tree, compact) && containsIgnoreCase(tree, suffix)
    }

    /** 4:00 PM task must not be "verified" by a 04:00 / 4:00 AM row. */
    private fun wrongMeridiem(tree: String, expected: ClockTime.Hms): Boolean {
        if (expected.hour24 >= 12) {
            val am = ClockTime.Hms(expected.hour24 - 12, expected.minute)
            if (tree.contains(am.display24()) && !tree.contains(expected.display24())) return true
            if (containsIgnoreCase(tree, am.display12()) &&
                !containsIgnoreCase(tree, expected.display12())
            ) return true
        }
        return false
    }

    private fun unverifiedLine(what: String, original: String): String =
        "Attempted; $what outcome not verified. The screen does not confirm it. " +
            "Not treating this as done. (Model said: ${original.take(120)})"

    private fun containsIgnoreCase(hay: String, needle: String): Boolean =
        hay.indexOf(needle, ignoreCase = true) >= 0

    private val CLAIMS_SENT = Regex(
        """(?i)\b(i('ve| have) sent\b|sent the (message|mail)|message has been sent|delivered)\b""",
    )
    private val CLAIMS_EVENT = Regex(
        """(?i)\b(event is (created|set|scheduled)|created the event|scheduled the event)\b""",
    )
    private val CLAIMS_ALARM = Regex(
        """(?i)\b(alarm is (set|scheduled|created)|set the alarm)\b""",
    )
    private val CLAIMS_DONE = Regex(
        """(?i)\b(it's done|task is complete|all done|finished)\b""",
    )
    private val SENT_MARK = Regex(
        """(?i)\b(delivered|message sent|sent just now|today \d|read |✓✓|✔)\b""",
    )
}
