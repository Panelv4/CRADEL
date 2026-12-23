package dev.phoneagent.llm

/**
 * Optional llama.cpp GBNF grammar constraining the model to exactly one action JSON
 * object (spec: grammar-constrained JSON as an evaluated capability).
 *
 * Capabilities and limits — documented, not assumed:
 *  - llama-server accepts a `grammar` body field on /v1/chat/completions (confirmed in
 *    llama.cpp grammars/README: "passed as the `grammar` body field" for completion
 *    endpoints, which includes the chat-completions route).
 *  - Enabling `--jinja` on the server DISABLES the `grammar` field for chat completions.
 *    The Termux start command therefore omits --jinja when the user turns grammar on
 *    (see TermuxGuide.startCommand(jinja = ...)).
 *  - The grammar only constrains token structure; semantics (valid node ids, on-screen
 *    coordinates) are still validated by ActionParser — never bypassed.
 *  - If the server rejects the field (HTTP 400), the backend falls back to an
 *    unconstrained request for the rest of the run instead of failing the task.
 *
 * Key order is fixed to the order the prompt teaches: thought, action, params. Param
 * values stay open-ended JSON because params differ per action; the parser validates them.
 */
object ActionGrammar {

    /** Compact GBNF. ~900 chars, sent only when the user opts in. */
    val GBNF: String = """
        # One PhoneAgent action object. Whitespace-tolerant, order-fixed, JSON-safe strings.
        root   ::= ws "{" ws (thought ws "," ws)? action ws "," ws params ws "}" ws
        ws     ::= [ \t\n\r]*
        thought ::= "\"thought\"" ws ":" ws str
        action ::= "\"action\"" ws ":" ws aname
        params ::= "\"params\"" ws ":" ws obj
        aname  ::= ("\"tap\"" | "\"tap_node\"" | "\"swipe\"" | "\"scroll\"" | "\"type_text\"" |
                    "\"press\"" | "\"open_app\"" | "\"open_url\"" | "\"wait\"" | "\"ask_user\"" |
                    "\"done\"" | "\"fail\"" | "\"request_screenshot\"" | "\"set_alarm\"" |
                    "\"create_event\"" | "\"search_contacts\"" | "\"send_sms\"" | "\"send_whatsapp\"")
        obj    ::= "{" ws (pair (ws "," ws pair)*)? ws "}"
        pair   ::= str ws ":" ws val
        val    ::= str | num | obj | arr | "true" | "false" | "null"
        arr    ::= "[" ws (val (ws "," ws val)*)? ws "]"
        str    ::= "\"" char* "\""
        char   ::= [^"\\\x00-\x1F] | "\\" ["\\/bfnrt] | "\\" "u" [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F]
        num    ::= "-"? int ("." int)? ([eE] [+-]? int)?
        int    ::= [0-9]+
    """.trimIndent()

    /**
     * True when an HTTP error message suggests the server does not accept the `grammar`
     * field (unsupported parameter, unknown field, or an explicit grammar complaint).
     * Used to degrade gracefully instead of failing the run.
     */
    fun looksUnsupported(message: String): Boolean {
        val m = message.lowercase()
        return "grammar" in m ||
            "response_format" in m ||
            "json_schema" in m ||
            "unknown field" in m ||
            "unrecognized" in m ||
            "unexpected keyword" in m ||
            "not allowed" in m
    }

    /**
     * Observed in device recordings (2026-12-15):
     *  - HTTP 400 "Tool choice is none, but model called a tool"
     *  - HTTP 400 "attempted to call tool 'json' which was not in request.tools"
     *
     * These are provider rejections of a tool call we did not advertise.
     * The next request must drop tools/schema and ask for content JSON only.
     */
    fun looksToolContractError(message: String): Boolean {
        val m = message.lowercase()
        return "tool choice is none" in m ||
            "not in request.tools" in m ||
            "attempted to call tool" in m ||
            "tool 'json'" in m ||
            "tool \"json\"" in m ||
            ("called a tool" in m && "none" in m)
    }
}

/**
 * OpenAI `json_schema` companion to [ActionGrammar.GBNF]: the schema requires `action`
 * (constrained to the supported vocabulary) and `params`, so a model CANNOT omit the
 * action key when the server honours it. `thought` is optional on both layers — the
 * parser accepts its absence. `params.additionalProperties` is explicit because
 * llama.cpp's converter defaults additionalProperties to false (closed objects).
 */
object ActionJsonSchema {
    const val NAME: String = "phoneagent_action"

    val SCHEMA_JSON: String = """
        {"type":"object","properties":{"thought":{"type":"string"},"action":{"type":"string","enum":["tap","tap_node","swipe","scroll","type_text","press","open_app","open_url","wait","ask_user","done","fail","request_screenshot","read_file","set_alarm","create_event","search_contacts","send_sms","send_whatsapp"]},"params":{"type":"object","additionalProperties":true}},"required":["action","params"],"additionalProperties":false}
    """.trimIndent()

    fun responseFormat(): ResponseFormat = ResponseFormat(
        type = "json_schema",
        jsonSchema = ResponseFormat.JsonSchemaSpec(
            name = NAME,
            schema = kotlinx.serialization.json.Json.parseToJsonElement(SCHEMA_JSON)
                as kotlinx.serialization.json.JsonObject
        )
    )

    /** The same schema as a `tools[].function.parameters` object (P2-5 rung). */
    fun toolDef(): ToolDef = ToolDef(
        function = ToolDef.FunctionDef(
            name = NAME,
            description = "Return the next UI action as JSON with thought/action/params.",
            parameters = kotlinx.serialization.json.Json.parseToJsonElement(SCHEMA_JSON)
                as kotlinx.serialization.json.JsonObject
        )
    )
}
