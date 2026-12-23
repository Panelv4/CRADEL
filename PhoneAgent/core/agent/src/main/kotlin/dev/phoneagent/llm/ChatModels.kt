package dev.phoneagent.llm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Minimal subset of the OpenAI-compatible chat completions schema. Deliberately small:
 * every field we don't use is a field a local model can get wrong.
 */
object ChatRoles {
    const val SYSTEM = "system"
    const val USER = "user"
    const val ASSISTANT = "assistant"
}

@Serializable
data class ChatMessage(
    val role: String,
    /**
     * Nullable: OpenAI tool-calls responses carry `content: null` with the payload in
     * [toolCalls] — required so the experiment's response shape deserializes at all.
     * Readers use [ChatCompletionResponse.actionJsonText] (content first, tool args fallback).
     */
    val content: String? = null,
    /** P2-5 experiment: present when the model answered via a tool call instead of content. */
    @SerialName("tool_calls") val toolCalls: List<ToolCall>? = null
) {
    companion object {
        fun system(text: String) = ChatMessage(ChatRoles.SYSTEM, text)
        fun user(text: String) = ChatMessage(ChatRoles.USER, text)
        fun assistant(text: String) = ChatMessage(ChatRoles.ASSISTANT, text)
    }
}

/** One `tool_calls[]` entry as the OpenAI protocol defines it. */
@Serializable
data class ToolCall(
    val id: String? = null,
    val type: String? = null,
    val function: Function? = null
) {
    @Serializable
    data class Function(val name: String? = null, val arguments: String? = null)
}

/** A `tools[]` entry (function flavour) for the P2-5 native tool-calls rung. */
@Serializable
data class ToolDef(
    val type: String = "function",
    val function: FunctionDef
) {
    @Serializable
    data class FunctionDef(
        val name: String,
        val description: String? = null,
        val parameters: kotlinx.serialization.json.JsonObject
    )
}

@Serializable
data class ChatCompletionRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Double = 0.2,
    @SerialName("max_tokens") val maxTokens: Int = 512,
    val stream: Boolean = false,
    @SerialName("top_p") val topP: Double = 0.95,
    /**
     * Optional llama.cpp GBNF grammar (see [ActionGrammar]). Null is omitted from the
     * wire format entirely (explicitNulls = false), so default requests are byte-identical
     * to before this field existed.
     */
    val grammar: String? = null,
    /**
     * OpenAI-style structured output. llama-server converts `json_schema` to a grammar
     * server-side (documented in grammars/README); sent together with [grammar] when the
     * user opts into constrained output, dropped together if the server rejects either.
     */
    @SerialName("response_format") val responseFormat: ResponseFormat? = null,
    /**
     * P2-5 experiment (default-OFF flag): function tools for the native tool-calls rung.
     * Null is omitted entirely, so default requests stay byte-identical.
     */
    val tools: List<ToolDef>? = null,
    /** Reasoning models only ("low" / "medium" / "high"); null is omitted. */
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
)

/** OpenAI `response_format` object as llama-server documents it for /chat/completions. */
@Serializable
data class ResponseFormat(
    val type: String,
    @SerialName("json_schema") val jsonSchema: JsonSchemaSpec? = null
) {
    @Serializable
    data class JsonSchemaSpec(
        val name: String,
        val schema: kotlinx.serialization.json.JsonObject,
        val strict: Boolean = true
    )
}

@Serializable
data class ChatCompletionResponse(
    val id: String? = null,
    val model: String? = null,
    val choices: List<Choice> = emptyList(),
    val usage: Usage? = null,
    /**
     * llama.cpp server performance block (absent on other providers). `prompt_ms` is
     * prompt prefill, `predicted_ms` is token generation — the honest split the app's
     * own metrics could never make on a non-streaming connection.
     */
    val timings: Timings? = null
) {
    @Serializable
    data class Timings(
        @SerialName("prompt_n") val promptN: Long? = null,
        @SerialName("prompt_ms") val promptMs: Double? = null,
        @SerialName("predicted_n") val predictedN: Long? = null,
        @SerialName("predicted_ms") val predictedMs: Double? = null,
        /**
         * P4: llama.cpp KV-cache reuse — tokens served from cache and the time
         * they took. Null when the server does not report them (other providers,
         * older llama.cpp); never invented (R5).
         */
        @SerialName("cached_n") val cachedN: Long? = null,
        @SerialName("cached_ms") val cachedMs: Double? = null
    )

    @Serializable
    data class Choice(
        val index: Int = 0,
        val message: ChatMessage? = null,
        @SerialName("finish_reason") val finishReason: String? = null
    )

    @Serializable
    data class Usage(
        @SerialName("prompt_tokens") val promptTokens: Int = 0,
        @SerialName("completion_tokens") val completionTokens: Int = 0,
        @SerialName("total_tokens") val totalTokens: Int = 0
    )
}

/**
 * The action JSON the parser should see for this response: plain `content` when the
 * model answered in-band, else a tool call's `function.arguments` (P2-5 experiment).
 * When several tool calls come back, the call naming [ActionJsonSchema.NAME] wins —
 * the function name is part of the protocol, not decoration; a hallucinated tool
 * must not drive the agent. Falls back to the first call that carries arguments so
 * providers which omit or mangle the name keep working. Null when neither carries
 * a payload; whatever is returned still goes through ActionParser validation.
 */
fun ChatCompletionResponse.actionJsonText(): String? {
    val message = choices.firstOrNull()?.message ?: return null
    val fromContent = message.content?.takeIf { it.isNotBlank() }
    if (fromContent != null) return fromContent
    val calls = message.toolCalls.orEmpty()
        .filter { !it.function?.arguments.isNullOrBlank() }
    if (calls.isEmpty()) return null
    val chosen = calls.firstOrNull { it.function?.name == ActionJsonSchema.NAME } ?: calls.first()
    return chosen.function?.arguments
}

/** OpenAI-style error envelope, which most compatible servers reuse. */
@Serializable
data class ChatErrorEnvelope(val error: ChatError? = null) {
    @Serializable
    data class ChatError(
        val message: String? = null,
        val type: String? = null,
        val code: String? = null
    )
}

/** Failures the UI must distinguish, because the fix differs per case. */
sealed class LlmFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Server not reachable: llama.cpp died, wrong port, or Termux was frozen. */
    class Unreachable(detail: String, cause: Throwable? = null) :
        LlmFailure(detail, cause)

    /** Reached the endpoint but it returned an HTTP error. */
    class Http(val code: Int, detail: String, val retryHeaders: Map<String, String> = emptyMap()) : LlmFailure("HTTP $code: $detail")

    /** Response was not the documented JSON shape. */
    class Malformed(detail: String) : LlmFailure(detail)

    /** Blocked by the local-only switch or an invalid URL. */
    class PolicyBlocked(detail: String) : LlmFailure(detail)
}
