package dev.phoneagent.agent

/**
 * Hey-Google-style wake phrase. Speech engines almost never emit "CRADEL"
 * letter-perfect, so we accept phonetic neighbours — not English words like
 * "credit" or "create".
 *
 * "CRADEL do open notepad" → "open notepad"
 * "Cradle, set an alarm" → "set an alarm"
 */
object WakeCommandParser {

    private val FILLER = Regex(
        """^(?:(?:hey|ok|okay|hi|yo|hello|um+|uh+|ah+|please|so|well)\s+)+""",
        RegexOption.IGNORE_CASE,
    )
    private val TRAIL = Regex("""^(?:do|please|now)(?:\s+|$)""", RegexOption.IGNORE_CASE)
    private val PUNCT = Regex("""^[,.:;!\-—]+""")
    private val FILLER_ONLY = Regex(
        """^(?:(?:um+|uh+|ah+|eh+|er+|hm+|hmm+|like|just|well|so|oh+)\s*)+$""",
        RegexOption.IGNORE_CASE,
    )
    /**
     * Third-person / noun-phrase continuations where the speaker is talking *about*
     * a cradle rather than addressing CRADEL (e.g. "the cradle is broken",
     * "cradle of civilization", "cradle for the baby").
     */
    private val NON_ADDRESS_CONTINUATION = Regex(
        """^(?:is|was|are|were|has|had|of|for|in|on|at|with|without|looks|seems|feels|sounds|rocking|holder|stand|dock|mount|grave)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val EXACT = setOf(
        "cradel", "cradle", "craydel", "kradel", "cradell", "craydell",
        "cradl", "kreidel", "kradle", "craddle", "credle", "cradil",
        "graydel", "greydel", "greydell", "craydle", "kraydel", "cradelle",
        "cradels", "cradles",
    )

    private val SPLIT_A = setOf("cray", "grey", "gray", "krey", "kray", "crae")
    private val SPLIT_B = setOf("del", "dell", "dale", "dal")

    fun parse(raw: String): String? {
        val rest = stripWake(normalize(raw)) ?: return null
        return commandOf(rest)
    }

    /** Bare "CRADEL" / "hey cradle" with no task — arm listening, don't start a run. */
    fun isWakeOnly(raw: String): Boolean {
        val rest = stripWake(normalize(raw)) ?: return false
        return commandOf(rest) == null
    }

    internal fun isWakeToken(raw: String): Boolean {
        val w = raw.lowercase().trim(',', '.', '!', '?', ';', ':')
        if (w.length < 5 || w.length > 9) return false
        if (w in EXACT) return true
        if (editDistance(w, "cradel") <= 2) return true
        if (editDistance(w, "cradle") <= 1) return true
        return false
    }

    internal fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = row[0]
            row[0] = i
            for (j in 1..b.length) {
                val cur = row[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                row[j] = minOf(row[j] + 1, row[j - 1] + 1, prev + cost)
                prev = cur
            }
        }
        return row[b.length]
    }

    private fun stripWake(t: String): String? {
        if (t.isEmpty()) return null
        val afterFiller = FILLER.replace(t, "").trim()
        val tokens = afterFiller.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        if (tokens.size >= 2 && isSplitWake(tokens[0], tokens[1])) {
            return tokens.drop(2).joinToString(" ")
        }
        if (isWakeToken(tokens[0])) {
            return tokens.drop(1).joinToString(" ")
        }
        return null
    }

    private fun isSplitWake(a: String, b: String): Boolean {
        val left = a.lowercase().trim(',', '.', '!', '?')
        val right = b.lowercase().trim(',', '.', '!', '?')
        return left in SPLIT_A && right in SPLIT_B
    }

    private fun commandOf(rest: String): String? {
        var cmd = PUNCT.replaceFirst(rest.trim(), "").trim()
        val hadExplicitCue = TRAIL.containsMatchIn(cmd)
        if (hadExplicitCue) {
            cmd = TRAIL.replaceFirst(cmd, "").trim()
            cmd = PUNCT.replaceFirst(cmd, "").trim()
        }
        if (cmd.length < 2) return null
        if (FILLER_ONLY.matches(cmd)) return null
        if (!hadExplicitCue && NON_ADDRESS_CONTINUATION.containsMatchIn(cmd)) return null
        return cmd
    }

    private fun normalize(raw: String): String =
        raw.trim()
            .replace(Regex("""[,!?]"""), " ")
            .replace(Regex("""\s+"""), " ")
}
