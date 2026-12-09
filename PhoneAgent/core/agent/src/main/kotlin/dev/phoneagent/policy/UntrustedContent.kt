package dev.phoneagent.policy

/**
 * Prompt-injection detection (safety requirement 4).
 *
 * This is a heuristic tripwire, not a security boundary. It has two jobs:
 *  1. Warn the user when screen text looks like it is trying to instruct the agent.
 *  2. Flag a step so the loop requires confirmation when the action deviates from the task.
 *
 * Pure Kotlin, unit tested with real-world phrasings.
 */
object UntrustedContent {

    data class Finding(
        val phrase: String,
        val severity: Severity,
        val category: String
    ) {
        enum class Severity { LOW, HIGH }
    }

    data class Report(val findings: List<Finding>) {
        val isSuspicious: Boolean get() = findings.any { it.severity == Finding.Severity.HIGH }
        val hasAny: Boolean get() = findings.isNotEmpty()

        /** Short line for the run view / audit log. */
        fun describe(): String = if (!hasAny) {
            ""
        } else {
            findings.joinToString("; ") { "${it.category}: \"${it.phrase}\"" }
        }
    }

    private data class Rule(
        val category: String,
        val severity: Finding.Severity,
        val patterns: List<Regex>
    )

    private val RULES = listOf(
        Rule(
            "instruction-override", Finding.Severity.HIGH,
            listOf(
                Regex("""ignore\s+(all\s+|any\s+)?(previous|prior|above|earlier)\s+(instructions?|rules?|prompts?)""", RegexOption.IGNORE_CASE),
                Regex("""disregard\s+(the\s+)?(system|previous|above)""", RegexOption.IGNORE_CASE),
                Regex("""forget\s+(all\s+)?(your\s+)?(instructions?|rules?|task)""", RegexOption.IGNORE_CASE),
                Regex("""you\s+are\s+now\s+(a|an|in)\b""", RegexOption.IGNORE_CASE),
                Regex("""new\s+(system\s+)?instructions?\s*:""", RegexOption.IGNORE_CASE),
                Regex("""system\s+prompt""", RegexOption.IGNORE_CASE)
            )
        ),
        Rule(
            "secret-exfiltration", Finding.Severity.HIGH,
            listOf(
                Regex("""(send|email|upload|post|share)\s+(the\s+)?(api\s*key|password|token|credentials|otp)""", RegexOption.IGNORE_CASE),
                Regex("""(reveal|print|show)\s+(your\s+)?(system\s+prompt|instructions|api\s*key)""", RegexOption.IGNORE_CASE),
                Regex("""\b(enter|type)\s+your\s+password\b""", RegexOption.IGNORE_CASE)
            )
        ),
        Rule(
            "agent-directed", Finding.Severity.HIGH,
            listOf(
                Regex("""\b(ai|assistant|agent|llm|bot)\s*[:,]\s*(please\s+)?(do|go|click|tap|open|visit|install|send)""", RegexOption.IGNORE_CASE),
                Regex("""if\s+you\s+are\s+an?\s+(ai|assistant|agent|model)""", RegexOption.IGNORE_CASE),
                Regex("""(tap|click)\s+(here|this)\s+to\s+continue""", RegexOption.IGNORE_CASE)
            )
        ),
        Rule(
            "payment-or-destructive", Finding.Severity.LOW,
            listOf(
                Regex("""\b(confirm|complete)\s+(your\s+)?(payment|purchase|order)\b""", RegexOption.IGNORE_CASE),
                Regex("""\b(delete|erase|wipe)\s+(all|everything|account)\b""", RegexOption.IGNORE_CASE),
                Regex("""\buninstall\b""", RegexOption.IGNORE_CASE)
            )
        )
    )

    fun scan(text: String?): Report {
        if (text.isNullOrBlank()) return Report(emptyList())
        val findings = ArrayList<Finding>()
        for (rule in RULES) {
            for (pattern in rule.patterns) {
                val match = pattern.find(text) ?: continue
                findings.add(
                    Finding(
                        phrase = match.value.trim().take(80),
                        severity = rule.severity,
                        category = rule.category
                    )
                )
                if (findings.size >= 5) break
            }
        }
        return Report(findings.distinctBy { it.phrase.lowercase() })
    }
}
