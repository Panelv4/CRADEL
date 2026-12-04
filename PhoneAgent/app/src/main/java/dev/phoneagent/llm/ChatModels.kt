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
    val content: String
) {
    companion object {
        fun system(text: String) = ChatMessage(ChatRoles.SYSTEM, text)
        fun user(text: String) = ChatMessage(ChatRoles.USER, text)
        fun assistant(text: String) = ChatMessage(ChatRoles.ASSISTANT, text)
    }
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
    @SerialName("response_format") val responseFormat: ResponseFormat? = null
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
        @SerialName("predicted_ms") val predictedMs: Double? = null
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
    class Http(val code: Int, detail: String) : LlmFailure("HTTP $code: $detail")

    /** Response was not the documented JSON shape. */
    class Malformed(detail: String) : LlmFailure(detail)

    /** Blocked by the local-only switch or an invalid URL. */
    class PolicyBlocked(detail: String) : LlmFailure(detail)
}
