package dev.phoneagent.agent

/**
 * Wall-clock times the user said. 4:00 PM is 16:00, never 04:00.
 * A bare "4:00" without am/pm is ambiguous — do not guess.
 */
object ClockTime {

    data class Hms(val hour24: Int, val minute: Int) {
        fun display24(): String = "%02d:%02d".format(hour24, minute)

        /** 4:00 PM / 4:00 AM form, for matching Clock/Calendar UI. */
        fun display12(): String {
            val h12 = when (hour24 % 12) {
                0 -> 12
                else -> hour24 % 12
            }
            val suffix = if (hour24 < 12) "AM" else "PM"
            return "$h12:%02d $suffix".format(minute)
        }
    }

    fun parse(raw: String): Hms? {
        val t = raw.trim()
        MERIDIEM.find(t)?.let { m ->
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].ifBlank { "0" }.toInt()
            val pm = m.groupValues[3].startsWith("p", ignoreCase = true)
            if (hour !in 1..12 || minute !in 0..59) return null
            val hour24 = when {
                pm && hour == 12 -> 12
                pm -> hour + 12
                hour == 12 -> 0
                else -> hour
            }
            return Hms(hour24, minute)
        }
        H24.find(t)?.let { m ->
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toInt()
            if (hour !in 0..23 || minute !in 0..59) return null
            // 13:00–23:59 is unambiguously 24h. 00:00 is midnight.
            if (hour >= 13 || hour == 0) return Hms(hour, minute)
            // 01:00–12:59 without am/pm is ambiguous — refuse to guess 04:00.
            return null
        }
        return null
    }

    fun isAmbiguous(raw: String): Boolean {
        val t = raw.trim()
        if (MERIDIEM.containsMatchIn(t)) return false
        val m = H24.find(t) ?: return false
        val hour = m.groupValues[1].toInt()
        return hour in 1..12
    }

    /** True when [typed] is a different clock time than [expected] (4 AM ≠ 4 PM). */
    fun conflicts(expected: Hms, typed: String): Boolean {
        val got = parse(typed) ?: return false
        return got != expected
    }

    private val MERIDIEM = Regex(
        """(?i)\b(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?)\b""",
    )
    private val H24 = Regex("""\b(\d{1,2}):(\d{2})\b""")
}
