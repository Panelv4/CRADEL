package dev.phoneagent.auth

/**
 * Removes credentials from any text before it reaches a JSONL audit log.
 *
 * Covers: JSON/query fields named like tokens or keys, `Authorization` headers, bearer tokens,
 * and raw JWT-looking strings. Applied on every audit write path so a future logging change
 * cannot leak secrets by accident.
 */
object AuditRedactor {
    private const val MASK = "[redacted]"

    private val sensitiveKeys = listOf(
        "access_token", "refresh_token", "id_token", "token", "api_key", "apikey", "api-key",
        "client_secret", "password", "code_verifier", "authorization",
    )

    // "key": "value"  or  key=value  (value = quoted string or non-space run)
    private val keyValue = Regex(
        "(?i)(\"?(?:${sensitiveKeys.joinToString("|")})\"?\\s*[:=]\\s*)(\"[^\"]*\"|[^\\s&,}]+)",
    )
    private val bearer = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+")
    private val jwt = Regex("eyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]*")
    // Word boundary: "desk-lamp-tools" must not be mistaken for a developer key.
    private val skKey = Regex("(?<![A-Za-z0-9])sk-[A-Za-z0-9_-]{8,}")

    fun redact(text: String): String {
        var out = keyValue.replace(text) { m ->
            val value = m.groupValues[2]
            val replacement = if (value.startsWith("\"")) "\"$MASK\"" else MASK
            m.groupValues[1] + replacement
        }
        out = bearer.replace(out) { it.groupValues[1] + MASK }
        out = jwt.replace(out, MASK)
        out = skKey.replace(out, MASK)
        return out
    }
}
