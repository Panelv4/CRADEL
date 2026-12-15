package dev.phoneagent.collab

/**
 * Shared task context must never carry API keys, bearer tokens, or
 * identity private keys. Applied on every propose/evidence/complete path.
 *
 * `Authorization: Bearer <token>` is consumed as one credential — `\S+`
 * after the colon is not enough (it would leave the token).
 */
object SharedContextSanitizer {
    private val labeled = Regex(
        """(?i)((?:api[_-]?key|authorization|bearer|secret|private[_-]?key|token)\s*[:=]\s*)(?:bearer\s+)?\S+""",
    )
    private val leftoverLabeled = Regex(
        """(?i)(api[_-]?key|authorization|bearer|secret|private[_-]?key|token)\s*[:=]\s*(?:bearer\s+)?(?!\*{2,})\S+""",
    )
    private val bearer = Regex("""(?i)bearer\s+(?!\*{2,})\S+""")
    private val sk = Regex("""(?i)sk-(?!\*{3})[A-Za-z0-9_-]{8,}""")
    private val jwt = Regex("""eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""")

    const val MAX_CHARS = 4000

    fun sanitize(text: String): String {
        var t = labeled.replace(text, "$1***")
        t = bearer.replace(t, "***")
        t = sk.replace(t, "***")
        t = jwt.replace(t, "***")
        if (t.length > MAX_CHARS) t = t.take(MAX_CHARS) + "…"
        return t
    }

    fun containsSecret(text: String): Boolean =
        leftoverLabeled.containsMatchIn(text) ||
            bearer.containsMatchIn(text) ||
            sk.containsMatchIn(text) ||
            jwt.containsMatchIn(text)
}
