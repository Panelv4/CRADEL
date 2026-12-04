package dev.phoneagent.actions

/**
 * Tolerant parser for the single-JSON-action protocol:
 *
 *   {"thought": "...", "action": "tap_node", "params": {"node_id": "n3"}}
 *
 * Why hand-written instead of kotlinx.serialization: small local models wrap JSON in
 * ```json fences, add prose before it, use `node`/`nodeId`/`element` interchangeably, send
 * numbers as strings, or emit `params` as a bare value. A strict serializer would reject all
 * of that and burn the retry budget. This parser accepts the variance and reports a precise
 * error when it genuinely cannot proceed, so the retry prompt can quote it back.
 *
 * Pure Kotlin (no android.*, no kotlinx) so it runs in JVM unit tests.
 */
object ActionParser {

    data class Parsed(val thought: String?, val action: Action)

    /**
     * Machine-readable failure taxonomy (spec: error taxonomy). The message stays the
     * user/model-facing text; the kind lets the loop choose a minimal correction hint
     * instead of resending the same generic retry prompt.
     */
    enum class ErrorKind {
        /** Empty or whitespace-only model reply. */
        EMPTY,
        /** A '{' was seen but the object never closed — almost always the token limit. */
        TRUNCATED,
        /** No JSON object, or JSON that could not be read at all. */
        MALFORMED,
        /** JSON object present but no action/name/type field. */
        MISSING_ACTION,
        /** Action is known but a required parameter is absent. */
        MISSING_FIELD,
        /** Action name is not in the supported vocabulary. */
        UNSUPPORTED_ACTION,
        /** Parameter present but with an invalid value (bad direction, non-http url, ...). */
        INVALID_VALUE,
        UNKNOWN
    }

    sealed interface Result {
        data class Ok(val value: Parsed) : Result
        data class Error(
            val message: String,
            val kind: ErrorKind = ErrorKind.UNKNOWN
        ) : Result
    }

    val ACTION_NAMES = listOf(
        "tap", "tap_node", "swipe", "scroll", "type_text", "press",
        "open_app", "open_url", "wait", "ask_user", "done", "fail"
    )

    fun parse(raw: String?): Result {
        if (raw.isNullOrBlank()) {
            return Result.Error("Empty response. Reply with one JSON object.", ErrorKind.EMPTY)
        }

        val candidate = extractJsonObject(raw)
            ?: return if (raw.contains('{')) {
                // A '{' with no matching '}' almost always means the response was cut off
                // (token limit hit mid-object), so say that instead of "no JSON found".
                Result.Error(
                    "Invalid JSON: unbalanced braces — the response was cut off before the " +
                        "object closed. Reply with one short, complete object.",
                    ErrorKind.TRUNCATED
                )
            } else {
                Result.Error(
                    "No JSON object found. Reply with exactly one object like " +
                        "{\"thought\":\"...\",\"action\":\"tap_node\",\"params\":{\"node_id\":\"n3\"}}",
                    ErrorKind.MALFORMED
                )
            }

        val map = try {
            MiniJson.parseObject(candidate)
        } catch (e: Exception) {
            return Result.Error("Invalid JSON: ${e.message}", ErrorKind.MALFORMED)
        }

        val thought = (map["thought"] as? String)?.trim()

        val actionName = ((map["action"] ?: map["name"] ?: map["type"]) as? String)
            ?.trim()?.lowercase()
            ?: return Result.Error(
                "Missing \"action\". Use one of: ${ACTION_NAMES.joinToString(", ")}",
                ErrorKind.MISSING_ACTION
            )

        val params: Map<String, Any?> = when (val p = map["params"] ?: map["args"] ?: map["arguments"]) {
            null -> map.filterKeys { it !in setOf("thought", "action", "name", "type", "params", "args") }
            is Map<*, *> -> @Suppress("UNCHECKED_CAST") (p as Map<String, Any?>)
            else -> return Result.Error(
                "\"params\" must be a JSON object, got: ${typeName(p)}",
                ErrorKind.INVALID_VALUE
            )
        }

        val action: Action? = when (actionName) {
            "tap" -> {
                val x = params.int("x", "x1")
                val y = params.int("y", "y1")
                if (x == null || y == null) {
                    return Result.Error("tap needs numeric \"x\" and \"y\".", ErrorKind.MISSING_FIELD)
                }
                Action.Tap(x, y)
            }
            "tap_node" -> {
                val id = params.str("node_id", "node", "nodeId", "id", "element")
                if (id.isNullOrBlank()) {
                    return Result.Error("tap_node needs \"node_id\", e.g. \"n3\".", ErrorKind.MISSING_FIELD)
                }
                Action.TapNode(normalizeNodeId(id))
            }
            "swipe" -> {
                val x1 = params.int("x1", "start_x", "from_x")
                val y1 = params.int("y1", "start_y", "from_y")
                val x2 = params.int("x2", "end_x", "to_x")
                val y2 = params.int("y2", "end_y", "to_y")
                if (x1 == null || y1 == null || x2 == null || y2 == null) {
                    return Result.Error("swipe needs x1,y1,x2,y2.", ErrorKind.MISSING_FIELD)
                }
                Action.Swipe(x1, y1, x2, y2, params.long("duration", "duration_ms") ?: 300L)
            }
            "scroll" -> {
                val dir = (params.str("direction", "dir") ?: "down").lowercase()
                if (dir !in setOf("up", "down", "left", "right")) {
                    return Result.Error("scroll direction must be up, down, left or right.", ErrorKind.INVALID_VALUE)
                }
                Action.Scroll(
                    nodeId = params.str("node_id", "node", "nodeId", "id")?.let { normalizeNodeId(it) },
                    direction = dir,
                    amount = (params.int("amount", "times") ?: 1).coerceIn(1, 10)
                )
            }
            "type_text", "set_text", "input", "type" -> {
                val text = params.str("text", "value", "content", "input")
                    ?: return Result.Error("type_text needs \"text\".", ErrorKind.MISSING_FIELD)
                Action.TypeText(
                    text = text,
                    nodeId = params.str("node_id", "node", "nodeId", "id")?.let { normalizeNodeId(it) }
                )
            }
            "press" -> {
                val raw = params.str("button", "key", "name")
                    ?: return Result.Error(
                        "press needs \"button\": back|home|recents|notifications|quick_settings|lock.",
                        ErrorKind.MISSING_FIELD
                    )
                val button = normalizeButton(raw)
                    ?: return Result.Error(
                        "Unknown press button \"$raw\". Use back, home, recents, notifications, " +
                            "quick_settings or lock.",
                        ErrorKind.INVALID_VALUE
                    )
                Action.Press(button)
            }
            "open_app" -> {
                val target = params.str("package", "app", "package_name", "name", "app_name")
                    ?: return Result.Error("open_app needs \"app\" (name or package).", ErrorKind.MISSING_FIELD)
                Action.OpenApp(target)
            }
            "open_url" -> {
                val url = params.str("url", "link", "uri")
                    ?: return Result.Error("open_url needs \"url\".", ErrorKind.MISSING_FIELD)
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    return Result.Error("open_url only accepts http(s) URLs.", ErrorKind.INVALID_VALUE)
                }
                Action.OpenUrl(url)
            }
            "wait" -> Action.Wait((params.long("ms", "duration", "duration_ms") ?: 800L).coerceIn(100, 10_000))
            "ask_user" -> Action.AskUser(
                params.str("question", "text", "message") ?: "The agent needs your input to continue."
            )
            "done", "finish", "complete" -> Action.Done(
                params.str("summary", "result", "message") ?: "Task complete."
            )
            "fail", "abort" -> Action.Fail(
                params.str("reason", "error", "message") ?: "The agent reported failure."
            )
            else -> null
        }

        if (action == null) {
            return Result.Error(
                "\"$actionName\" is not a valid action. Use one of: ${ACTION_NAMES.joinToString(", ")}",
                ErrorKind.UNSUPPORTED_ACTION
            )
        }
        return Result.Ok(Parsed(thought, action))
    }

    /** "node 3", "N3", "#n3", "n3:" -> "n3" */
    fun normalizeNodeId(raw: String): String {
        val cleaned = raw.trim().removePrefix("#").removePrefix("[").removeSuffix("]")
        val digits = cleaned.filter { it.isDigit() }
        return if (digits.isNotEmpty() && cleaned.any { it == 'n' || it == 'N' }) "n$digits"
        else if (digits.isNotEmpty() && cleaned == digits) "n$digits"
        else cleaned.lowercase()
    }

    fun normalizeButton(raw: String): String? {
        val b = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
        return when (b) {
            "back", "go_back" -> "back"
            "home", "go_home" -> "home"
            "recents", "recent", "overview", "app_switch" -> "recents"
            "notifications", "notification_shade", "shade" -> "notifications"
            "quick_settings", "quicksettings", "qs" -> "quick_settings"
            "lock", "lock_screen", "sleep" -> "lock"
            else -> null
        }
    }

    /**
     * Finds the first balanced {...} block, tolerating ```json fences and surrounding prose,
     * and ignoring braces inside strings.
     */
    fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until raw.length) {
            val c = raw[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) return raw.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun typeName(v: Any?): String = when (v) {
        null -> "null"
        is String -> "string"
        is Number -> "number"
        is Boolean -> "boolean"
        is List<*> -> "array"
        else -> v::class.simpleName ?: "unknown"
    }

    private fun Map<String, Any?>.str(vararg keys: String): String? {
        for (k in keys) {
            when (val v = this[k]) {
                is String -> if (v.isNotBlank() || k == "text") return v
                is Number, is Boolean -> return v.toString()
            }
        }
        return null
    }

    private fun Map<String, Any?>.int(vararg keys: String): Int? = long(*keys)?.toInt()

    private fun Map<String, Any?>.long(vararg keys: String): Long? {
        for (k in keys) {
            when (val v = this[k]) {
                is Number -> return v.toLong()
                is String -> v.trim().toLongOrNull()?.let { return it }
                    ?: v.trim().toDoubleOrNull()?.toLong()?.let { return it }
            }
        }
        return null
    }
}

/**
 * Tiny JSON reader producing Map<String, Any?> / List<Any?> / String / Double / Boolean / null.
 * ~120 lines, no dependencies, lenient about trailing commas and unquoted lookalikes.
 */
internal object MiniJson {

    fun parseObject(text: String): Map<String, Any?> {
        val parsed = Parser(text).parseValue()
        @Suppress("UNCHECKED_CAST")
        return parsed as? Map<String, Any?>
            ?: throw IllegalArgumentException("expected a JSON object at the top level")
    }

    private class Parser(val s: String) {
        var i = 0

        fun parseValue(): Any? {
            skipWs()
            if (i >= s.length) throw IllegalArgumentException("unexpected end of input")
            return when (val c = s[i]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> parseString()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) parseNumber()
                else throw IllegalArgumentException("unexpected character '$c' at $i")
            }
        }

        private fun parseObj(): Map<String, Any?> {
            expect('{')
            val out = LinkedHashMap<String, Any?>()
            skipWs()
            if (peek() == '}') { i++; return out }
            while (true) {
                skipWs()
                if (peek() == '}') { i++; break }   // tolerate trailing comma
                val key = parseString()
                skipWs()
                expect(':')
                val value = parseValue()
                out[key] = value
                skipWs()
                when (peek()) {
                    ',' -> { i++ }
                    '}' -> { i++; break }
                    else -> throw IllegalArgumentException("expected ',' or '}' at $i")
                }
            }
            return out
        }

        private fun parseArr(): List<Any?> {
            expect('[')
            val out = ArrayList<Any?>()
            skipWs()
            if (peek() == ']') { i++; return out }
            while (true) {
                out.add(parseValue())
                skipWs()
                when (peek()) {
                    ',' -> { i++ }
                    ']' -> { i++; break }
                    else -> throw IllegalArgumentException("expected ',' or ']' at $i")
                }
            }
            return out
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (i < s.length) {
                when (val c = s[i]) {
                    '"' -> { i++; return sb.toString() }
                    '\\' -> {
                        i++
                        if (i >= s.length) break
                        when (val e = s[i]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                val hex = s.substring(i + 1, minOf(i + 5, s.length))
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: '?')
                                i += 4
                            }
                            else -> sb.append(e)
                        }
                        i++
                    }
                    else -> { sb.append(c); i++ }
                }
            }
            throw IllegalArgumentException("unterminated string")
        }

        private fun parseNumber(): Double {
            val start = i
            if (peek() == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' ||
                    s[i] == '+' || s[i] == '-')) i++
            return s.substring(start, i).toDoubleOrNull()
                ?: throw IllegalArgumentException("bad number '${s.substring(start, i)}'")
        }

        private fun literal(word: String, value: Any?): Any? {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("expected '$word' at $i")
            i += word.length
            return value
        }

        private fun expect(c: Char) {
            skipWs()
            if (i >= s.length || s[i] != c) {
                throw IllegalArgumentException("expected '$c' at $i but found '${if (i < s.length) s[i] else "EOF"}'")
            }
            i++
        }

        private fun peek(): Char = if (i < s.length) s[i] else '\u0000'

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }
    }
}
