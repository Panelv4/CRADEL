package dev.phoneagent.agent

import java.util.concurrent.ConcurrentHashMap

/**
 * Typed slots for one device run, keyed by [runId].
 * Shreya and Ray never share a map entry. Released when the run finishes.
 *
 * Extracted from the task string with conservative regex — no model call,
 * no invented recipient/body/time.
 */
data class TaskSlots(
    val runId: String,
    val kind: Kind,
    val recipient: String? = null,
    val body: String? = null,
    val title: String? = null,
    val time: ClockTime.Hms? = null,
    val timeAmbiguous: Boolean = false,
    val app: String? = null,
) {
    enum class Kind { MESSAGE, CALENDAR, ALARM, OTHER }

    companion object {
        private val live = ConcurrentHashMap<String, TaskSlots>()

        fun isolate(runId: String, task: String): TaskSlots {
            val slots = parse(runId, task)
            live[runId] = slots
            return slots
        }

        fun get(runId: String): TaskSlots? = live[runId]

        fun release(runId: String) {
            live.remove(runId)
        }

        fun parse(runId: String, task: String): TaskSlots {
            val t = task.trim()
            val time = ClockTime.parse(t)
            val ambiguous = time == null && ClockTime.isAmbiguous(t)
            val app = when {
                WHATSAPP.containsMatchIn(t) -> "WhatsApp"
                CLOCK.containsMatchIn(t) -> "Clock"
                CALENDAR.containsMatchIn(t) -> "Calendar"
                else -> null
            }
            message(t)?.let { (who, body) ->
                return TaskSlots(
                    runId = runId,
                    kind = Kind.MESSAGE,
                    recipient = who,
                    body = body,
                    time = time,
                    timeAmbiguous = ambiguous,
                    app = app ?: "WhatsApp",
                )
            }
            if (ALARM.containsMatchIn(t)) {
                return TaskSlots(
                    runId = runId,
                    kind = Kind.ALARM,
                    time = time,
                    timeAmbiguous = ambiguous,
                    app = app ?: "Clock",
                )
            }
            if (CALENDAR_CREATE.containsMatchIn(t)) {
                val title = TITLE.find(t)?.groupValues
                    ?.drop(1)
                    ?.firstOrNull { it.isNotBlank() }
                    ?.trim()
                    ?: quoted(t)
                return TaskSlots(
                    runId = runId,
                    kind = Kind.CALENDAR,
                    title = title,
                    time = time,
                    timeAmbiguous = ambiguous,
                    app = app ?: "Calendar",
                )
            }
            return TaskSlots(
                runId = runId,
                kind = Kind.OTHER,
                time = time,
                timeAmbiguous = ambiguous,
                app = app,
            )
        }

        private fun message(t: String): Pair<String, String?>? {
            if (!MESSAGE_HINT.containsMatchIn(t)) return null
            val who = sequenceOf(TO_NAME, MESSAGE_NAME)
                .mapNotNull { re -> re.find(t)?.groupValues?.getOrNull(1)?.trim() }
                .firstOrNull { it.lowercase() !in APP_WORDS }
                ?: return null
            val after = t.indexOf(who, ignoreCase = true).let { idx ->
                if (idx < 0) t else t.substring(idx + who.length)
            }
            return who to bodyOf(after, 0)
        }

        private fun bodyOf(t: String, from: Int): String? {
            val rest = VIA_APP_END.replace(t.substring(from.coerceAtMost(t.length)).trim(), "")
                .let { VIA_APP_START.replace(it, "") }
                .trim()
            SAYING.find(rest)?.let { return it.groupValues[1].trim().ifBlank { null } }
            if (rest.startsWith(":")) return rest.drop(1).trim().ifBlank { null }
            quoted(rest)?.let { return it }
            // Bare text after the name: "Ritu didi hi" greets "Ritu didi" with "hi".
            val bare = HONORIFICS.replace(rest, "").trim()
            return bare.takeIf { it.isNotBlank() && it.length <= 80 }
        }

        private fun quoted(t: String): String? =
            QUOTED.find(t)?.groupValues?.getOrNull(1)?.trim()?.ifBlank { null }

        private val WHATSAPP = Regex("""(?i)\bwhats?app\b""")
        private val CLOCK = Regex("""(?i)\b(?:clock|alarm)\b""")
        private val CALENDAR = Regex("""(?i)\bcalendar\b""")
        private val ALARM = Regex("""(?i)\b(?:set|create|make)\s+(?:an?\s+)?alarm\b""")
        private val CALENDAR_CREATE = Regex(
            """(?i)\b(?:create|add|make|schedule)\s+(?:a\s+)?(?:calendar\s+)?event\b""",
        )
        private val MESSAGE_HINT = Regex("""(?i)\b(?:message|text|whats?app|sms|send)\b""")
        private val TO_NAME = Regex("""(?i)\bto\s+(?:my\s+)?([A-Za-z][A-Za-z0-9]+)\b""")
        private val MESSAGE_NAME = Regex("""(?i)\b(?:message|text)\s+([A-Za-z][A-Za-z0-9]+)\b""")
        private val VIA_APP_END =
            Regex("""(?i)(?:^|\s+)(?:on|via|through|in|using)\s+whats\s?app\s*[.!]?$""")
        private val VIA_APP_START = Regex("""(?i)^(?:on|via|through|in|using)\s+whats\s?app\b""")
        private val HONORIFICS = Regex(
            """(?i)^(?:(?:didi|di|bhaiya|bhai|ji|sir|madam|ma'am|maam|aunty|auntie|uncle)\b[\s,]*)+""",
        )
        private val APP_WORDS = setOf(
            "whatsapp", "telegram", "signal", "clock", "calendar", "gmail",
            "messages", "sms", "app", "phone",
        )
        private val SAYING = Regex("""(?i)(?:saying|that says|:)\s*[\"']?(.+?)[\"']?\s*$""")
        private val TITLE = Regex("""(?i)(?:titled|called|title)\s+(?:[\"']([^\"']+)[\"']|(\S+))""")
        private val QUOTED = Regex("""[\"']([^\"']{1,80})[\"']""")
    }
}
