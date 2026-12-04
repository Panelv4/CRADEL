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
        root   ::= ws "{" ws thought ws "," ws action ws "," ws params ws "}" ws
        ws     ::= [ \t\n\r]*
        thought ::= "\"thought\"" ws ":" ws str
        action ::= "\"action\"" ws ":" ws aname
        params ::= "\"params\"" ws ":" ws obj
        aname  ::= ("\"tap\"" | "\"tap_node\"" | "\"swipe\"" | "\"scroll\"" | "\"type_text\"" |
                    "\"press\"" | "\"open_app\"" | "\"open_url\"" | "\"wait\"" | "\"ask_user\"" |
                    "\"done\"" | "\"fail\"")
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
            "unknown field" in m ||
            "unrecognized" in m ||
            "unexpected keyword" in m ||
            "not allowed" in m
    }
}
