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
        "open_app", "open_url", "wait", "ask_user", "done", "fail",
        "request_screenshot", "read_file", "set_alarm", "create_event",
        "search_contacts", "send_sms", "send_whatsapp",
    )

    fun parse(raw: String?): Result {
        if (raw.isNullOrBlank()) {
            return Result.Error("Empty response. Reply with one JSON object.", ErrorKind.EMPTY)
        }

        // LFM-family models wrap replies in <|tool_call_start|>/<|tool_call_end|> tags;
        // strip them before looking for JSON (the raw reply is captured by the loop).
        val stripped = stripToolTokens(raw)
        val candidate = extractJsonObject(stripped)

        val thought: String?
        val actionName: String
        val params: Map<String, Any?>

        if (candidate != null) {
            val map = try {
                MiniJson.parseObject(candidate)
            } catch (e: Exception) {
                return Result.Error("Invalid JSON: ${e.message}", ErrorKind.MALFORMED)
            }
            thought = (map["thought"] as? String)?.trim()
            when (val resolution = resolveFromJson(map)) {
                is Resolution.Found -> {
                    actionName = resolution.actionName
                    params = resolution.params
                }
                is Resolution.Failed -> return resolution.error
            }
        } else {
            // No JSON: accept only a COMPLETE, unambiguous Python-style call (LFM's native
            // format). Anything that cannot be read safely is rejected — never guessed.
            val py = pythonicParse(stripped, allowTrailingText = raw.contains("<|tool_call_end|>"))
                ?: return noJsonObjectError(raw, stripped)
            thought = null
            actionName = py.first
            params = py.second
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
            "request_screenshot" -> Action.RequestScreenshot
            "read_file", "inspect_file" -> {
                val path = params.str("path", "file", "target", "filename", "dir", "directory")
                    ?: return Result.Error(
                        "read_file needs \"path\" (absolute filesystem path).",
                        ErrorKind.MISSING_FIELD
                    )
                Action.ReadFile(
                    path = path,
                    query = params.str("query", "grep", "search", "contains", "filter"),
                )
            }
            "set_alarm" -> {
                val hour = params.int("hour", "hour24", "h")
                    ?: return Result.Error("set_alarm needs numeric \"hour\" (0-23).", ErrorKind.MISSING_FIELD)
                val minute = params.int("minute", "min", "m") ?: 0
                if (hour !in 0..23 || minute !in 0..59) {
                    return Result.Error("set_alarm hour must be 0-23 and minute 0-59.", ErrorKind.INVALID_VALUE)
                }
                Action.SetAlarm(
                    hour24 = hour,
                    minute = minute,
                    message = params.str("message", "label", "name"),
                )
            }
            "create_event" -> {
                val title = params.str("title", "name", "summary")
                    ?: return Result.Error("create_event needs \"title\".", ErrorKind.MISSING_FIELD)
                val hour = params.int("hour", "hour24", "h")
                    ?: return Result.Error("create_event needs numeric \"hour\" (0-23).", ErrorKind.MISSING_FIELD)
                val minute = params.int("minute", "min", "m") ?: 0
                if (hour !in 0..23 || minute !in 0..59) {
                    return Result.Error("create_event hour must be 0-23 and minute 0-59.", ErrorKind.INVALID_VALUE)
                }
                Action.CreateEvent(title = title, hour24 = hour, minute = minute)
            }
            "search_contacts" -> {
                val query = params.str("query", "name", "contact", "q")
                    ?: return Result.Error("search_contacts needs \"query\".", ErrorKind.MISSING_FIELD)
                Action.SearchContacts(query = query)
            }
            "send_sms" -> {
                val recipient = params.str("recipient", "to", "number", "phone", "contact")
                    ?: return Result.Error("send_sms needs \"recipient\" (name or number).", ErrorKind.MISSING_FIELD)
                val message = params.str("message", "text", "body")
                    ?: return Result.Error("send_sms needs \"message\".", ErrorKind.MISSING_FIELD)
                if (message.isBlank()) {
                    return Result.Error("send_sms \"message\" must not be blank.", ErrorKind.INVALID_VALUE)
                }
                Action.SendSms(recipient = recipient, message = message)
            }
            "send_whatsapp" -> {
                val recipient = params.str("recipient", "to", "number", "phone", "contact")
                    ?: return Result.Error("send_whatsapp needs \"recipient\" (name or number).", ErrorKind.MISSING_FIELD)
                val message = params.str("message", "text", "body")
                    ?: return Result.Error("send_whatsapp needs \"message\".", ErrorKind.MISSING_FIELD)
                if (message.isBlank()) {
                    return Result.Error("send_whatsapp \"message\" must not be blank.", ErrorKind.INVALID_VALUE)
                }
                Action.SendWhatsApp(recipient = recipient, message = message)
            }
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

    // ---------------------------------------------------------------- JSON schema resolution

    private sealed interface Resolution {
        data class Found(val actionName: String, val params: Map<String, Any?>) : Resolution
        data class Failed(val error: Result.Error) : Resolution
    }

    private sealed interface ParamsResult {
        data class Ok(val params: Map<String, Any?>) : ParamsResult
        data class Invalid(val got: String) : ParamsResult
    }

    /** Keys that may carry the action name (canonical first — precedence is significant). */
    private val ACTION_KEY_ALIASES = listOf(
        "action", "name", "type", "action_name", "actionname",
        "tool", "tool_name", "toolname", "cmd", "command"
    )

    /** One-level wrappers seen in drifted replies: {"response": {"action": ...}}. */
    private val WRAPPER_KEYS = listOf("response", "result", "output", "data", "message")

    /** Every identifier the action branches accept (vocabulary + documented aliases). */
    private val ALL_IDENTIFIERS: Set<String> =
        (ACTION_NAMES + listOf("set_text", "input", "type", "finish", "complete", "abort", "inspect_file"))
            .mapTo(HashSet()) { it.lowercase() }

    /** Bare-string values accepted in single-key form: {"type_text": "hello"}. */
    private val PRIMARY_STRING_PARAM = mapOf(
        "type_text" to "text", "set_text" to "text", "input" to "text",
        "done" to "summary", "finish" to "summary", "complete" to "summary",
        "fail" to "reason", "abort" to "reason",
        "ask_user" to "question",
        "open_app" to "app", "open_url" to "url"
    )

    private val META_KEYS: Set<String> =
        (ACTION_KEY_ALIASES + listOf("thought", "params", "args", "arguments"))
            .mapTo(HashSet()) { it.lowercase() }

    /**
     * Finds the action in a parsed JSON object, tolerating documented drift shapes:
     * extra aliases (tool/cmd), object-valued action, one-level wrappers, and the
     * action-as-key form ({"open_app": {"app": "Settings"}}). Returns null-calling
     * [Resolution.Failed] with diagnostics — an action is never invented.
     */
    private fun resolveFromJson(map: Map<String, Any?>): Resolution {
        directScan(map)?.let { return it }

        // Multiple actions are never executed — ask for exactly one.
        if (map["actions"] is List<*>) {
            return Resolution.Failed(
                Result.Error(
                    "Found an \"actions\" array. Send exactly ONE action object like " +
                        "{\"action\":\"open_app\",\"params\":{\"app\":\"Settings\"}}.",
                    ErrorKind.MALFORMED
                )
            )
        }

        for (key in WRAPPER_KEYS) {
            val inner = map[key] as? Map<*, *> ?: continue
            @Suppress("UNCHECKED_CAST")
            directScan(inner as Map<String, Any?>)?.let { return it }
        }

        val idKeys = map.keys.filter { it.lowercase() in ALL_IDENTIFIERS }
        when {
            idKeys.size > 1 -> return Resolution.Failed(
                Result.Error(
                    "Multiple action-like keys (${idKeys.joinToString(", ")}) — send exactly " +
                        "ONE action.",
                    ErrorKind.MALFORMED
                )
            )
            idKeys.size == 1 -> {
                val key = idKeys.first()
                val name = key.lowercase()
                return when (val v = map[key]) {
                    is Map<*, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        Resolution.Found(name, v as Map<String, Any?>)
                    }
                    is String -> {
                        val primary = PRIMARY_STRING_PARAM[name]
                        if (primary != null) {
                            Resolution.Found(name, mapOf(primary to v))
                        } else {
                            Resolution.Failed(
                                Result.Error(
                                    "\"$name\" needs a params object, not a bare value.",
                                    ErrorKind.INVALID_VALUE
                                )
                            )
                        }
                    }
                    is Number ->
                        if (name == "wait") {
                            Resolution.Found(name, mapOf("ms" to v))
                        } else {
                            Resolution.Failed(
                                Result.Error(
                                    "\"$name\" needs a params object, not a bare value.",
                                    ErrorKind.INVALID_VALUE
                                )
                            )
                        }
                    else -> Resolution.Failed(
                        Result.Error(
                            "\"$name\" needs a params object, not a bare value.",
                            ErrorKind.INVALID_VALUE
                        )
                    )
                }
            }
        }

        // Give up with the exact keys we saw — this is what the retry prompt quotes back.
        return Resolution.Failed(
            Result.Error(
                "Missing \"action\". Keys received: [${map.keys.joinToString(", ")}]. " +
                    "Use one of: ${ACTION_NAMES.joinToString(", ")}",
                ErrorKind.MISSING_ACTION
            )
        )
    }

    /** Direct alias scan in canonical order (action beats name beats type beats tool...). */
    private fun directScan(source: Map<String, Any?>): Resolution? {
        for (alias in ACTION_KEY_ALIASES) {
            val entry = source.entries.firstOrNull { it.key.lowercase() == alias } ?: continue
            when (val v = entry.value) {
                is String -> {
                    val name = v.trim().lowercase()
                    if (name.isEmpty()) continue
                    return when (val pr = extractParams(source)) {
                        is ParamsResult.Ok -> Resolution.Found(name, pr.params)
                        is ParamsResult.Invalid -> Resolution.Failed(paramsTypeError(pr.got))
                    }
                }
                is Map<*, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    val inner = v as Map<String, Any?>
                    val nestedName = listOf("action", "name", "type", "tool").firstNotNullOfOrNull { k ->
                        inner.entries.firstOrNull { it.key.lowercase() == k }?.value as? String
                    }
                    if (!nestedName.isNullOrBlank()) {
                        val explicit = listOf("params", "args", "arguments")
                            .firstNotNullOfOrNull { k -> inner[k] as? Map<String, Any?> }
                        val paramsMap = explicit ?: when (val pr = extractParams(inner)) {
                            is ParamsResult.Ok -> pr.params
                            is ParamsResult.Invalid -> return Resolution.Failed(paramsTypeError(pr.got))
                        }
                        return Resolution.Found(nestedName.trim().lowercase(), paramsMap)
                    }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun paramsTypeError(got: String): Result.Error = Result.Error(
        "\"params\" must be a JSON object, got: $got",
        ErrorKind.INVALID_VALUE
    )

    private fun extractParams(source: Map<String, Any?>): ParamsResult = when (val p =
        source["params"] ?: source["args"] ?: source["arguments"]) {
        is Map<*, *> -> {
            @Suppress("UNCHECKED_CAST")
            ParamsResult.Ok(p as Map<String, Any?>)
        }
        null -> ParamsResult.Ok(source.filterKeys { it.lowercase() !in META_KEYS })
        else -> ParamsResult.Invalid(typeName(p))
    }

    // ---------------------------------------------------------------- LFM Pythonic calls

    private val TOOL_CALL_TOKENS = listOf(
        "<|tool_call_start|>", "<|tool_call_end|>", "<|tool_sep|>", "<|call|>"
    )

    fun stripToolTokens(raw: String): String {
        var s = raw
        for (t in TOOL_CALL_TOKENS) s = s.replace(t, " ")
        return s.trim()
    }

    private val PY_CALL = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*\(""")

    /**
     * Reads a COMPLETE Python-style call: `open_app(app="Settings")`, optionally wrapped
     * in brackets/tags. Requires the call to end the reply (trailing prose allowed only
     * when the model used its native tool_call_end tag) so prose examples are never
     * executed. Returns null unless every argument is a plain literal — no expressions,
     * no lists, no guessing.
     */
    private fun pythonicParse(
        text: String,
        allowTrailingText: Boolean
    ): Pair<String, Map<String, Any?>>? {
        for (m in PY_CALL.findAll(text)) {
            val name = m.groupValues[1].lowercase()
            if (name !in ALL_IDENTIFIERS) continue
            val open = m.range.last // index of '('
            var depth = 0
            var inStr = false
            var quote = '\u0000'
            var esc = false
            var close = -1
            for (i in open until text.length) {
                val c = text[i]
                if (inStr) {
                    when {
                        esc -> esc = false
                        c == '\\' -> esc = true
                        c == quote -> inStr = false
                    }
                    continue
                }
                when (c) {
                    '"', '\'' -> {
                        inStr = true
                        quote = c
                    }
                    '(' -> depth++
                    ')' -> {
                        depth--
                        if (depth == 0) {
                            close = i
                            break
                        }
                    }
                }
            }
            if (close < 0) continue
            val tail = text.substring(close + 1).trim().trim(']').trim()
            if (tail.isNotEmpty() && !allowTrailingText) continue
            val argsText = text.substring(open + 1, close).trim()
            val params = if (argsText.isEmpty()) {
                emptyMap()
            } else {
                parsePythonKwargs(argsText)
                    ?: parsePythonPositional(name, argsText)
                    ?: continue
            }
            return name to params
        }
        return null
    }

    /** Splits on top-level commas, respecting quotes and nesting; null if unterminated. */
    private fun splitTopLevelCommas(s: String): List<String>? {
        val parts = ArrayList<String>()
        val sb = StringBuilder()
        var depth = 0
        var inStr = false
        var quote = '\u0000'
        var esc = false
        for (c in s) {
            if (inStr) {
                sb.append(c)
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == quote -> inStr = false
                }
                continue
            }
            when {
                c == '"' || c == '\'' -> {
                    inStr = true
                    quote = c
                    sb.append(c)
                }
                c == '(' || c == '[' || c == '{' -> {
                    depth++
                    sb.append(c)
                }
                c == ')' || c == ']' || c == '}' -> {
                    depth--
                    sb.append(c)
                }
                c == ',' && depth == 0 -> {
                    parts.add(sb.toString())
                    sb.clear()
                }
                else -> sb.append(c)
            }
        }
        if (inStr) return null
        if (sb.isNotBlank()) parts.add(sb.toString())
        return parts
    }

    private fun parsePythonKwargs(s: String): Map<String, Any?>? {
        val parts = splitTopLevelCommas(s) ?: return null
        if (parts.isEmpty()) return null
        val out = LinkedHashMap<String, Any?>()
        for (part in parts) {
            val eq = part.indexOf('=')
            if (eq <= 0) return null
            val key = part.substring(0, eq).trim()
            if (!key.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) return null
            when (val parsed = parsePythonLiteral(part.substring(eq + 1).trim())) {
                is Literal.Unreadable -> return null
                is Literal.Value -> out[key] = parsed.value
            }
        }
        return out
    }

    /**
     * Accepts ONLY the simple one-argument positional form when the action has a known
     * primary string parameter (e.g. `open_app('Settings')`). Mixed or multi-argument
     * positional calls are rejected rather than guessed.
     */
    private fun parsePythonPositional(name: String, argsText: String): Map<String, Any?>? {
        if (argsText.contains('=')) return null
        val primary = PRIMARY_STRING_PARAM[name] ?: return null
        val parts = splitTopLevelCommas(argsText) ?: return null
        if (parts.size != 1) return null
        when (val v = parsePythonLiteral(parts[0].trim())) {
            is Literal.Value -> return mapOf(primary to v.value)
            is Literal.Unreadable -> return null
        }
    }

    private sealed interface Literal {
        data class Value(val value: Any?) : Literal
        object Unreadable : Literal
    }

    private fun parsePythonLiteral(v: String): Literal {
        if (v.isEmpty()) return Literal.Unreadable
        if (v.length >= 2 && ((v.startsWith("\"") && v.endsWith("\"")) ||
                (v.startsWith("'") && v.endsWith("'")))
        ) {
            val body = v.substring(1, v.length - 1)
            return Literal.Value(
                body.replace("\\\"", "\"").replace("\\\\", "\\")
                    .replace("\\n", "\n").replace("\\t", "\t").replace("\\r", "\r")
            )
        }
        when (v) {
            "true" -> return Literal.Value(true)
            "false" -> return Literal.Value(false)
            "null" -> return Literal.Value(null)
        }
        v.toIntOrNull()?.let { return Literal.Value(it) }
        v.toLongOrNull()?.let { return Literal.Value(it) }
        if (v.matches(Regex("-?\\d+(\\.\\d+)?([eE][+-]?\\d+)?"))) {
            v.toDoubleOrNull()?.let { return Literal.Value(it) }
        }
        return Literal.Unreadable
    }

    private fun noJsonObjectError(raw: String, stripped: String): Result.Error = when {
        stripped.contains('{') ->
            Result.Error(
                "Invalid JSON: unbalanced braces — the response was cut off before the " +
                    "object closed. Reply with one short, complete object.",
                ErrorKind.TRUNCATED
            )
        PY_CALL.containsMatchIn(stripped) ->
            Result.Error(
                "Reply looked like a Python-style call but could not be read safely. " +
                    "Reply with exactly one JSON object like " +
                    "{\"thought\":\"...\",\"action\":\"open_app\",\"params\":{\"app\":\"Settings\"}}.",
                ErrorKind.MALFORMED
            )
        raw != stripped ->
            Result.Error(
                "Reply contained tool-call tags but no JSON object. Reply with exactly one " +
                    "JSON object like " +
                    "{\"thought\":\"...\",\"action\":\"open_app\",\"params\":{\"app\":\"Settings\"}}.",
                ErrorKind.MALFORMED
            )
        else ->
            Result.Error(
                "No JSON object found. Reply with exactly one object like " +
                    "{\"thought\":\"...\",\"action\":\"tap_node\",\"params\":{\"node_id\":\"n3\"}}",
                ErrorKind.MALFORMED
            )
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
            "enter", "return", "ime_enter" -> "enter"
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
object MiniJson {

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
