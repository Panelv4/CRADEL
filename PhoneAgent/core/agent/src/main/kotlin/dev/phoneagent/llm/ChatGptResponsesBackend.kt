package dev.phoneagent.llm


import dev.phoneagent.auth.AuthConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Plan-usage inference through OpenAI's public Responses API, authenticated with the user's own
 * access token ("Connect with ChatGPT"). Sits behind the same [LlmBackend] seam as the others.
 *
 * Wire rules (enforced by [buildBody] and tested):
 *  - `store: false` and `stream: true` on every request.
 *  - NO `temperature`, `top_p`, or `max_tokens` — unsupported on this path.
 *  - Never falls back to any bundled or developer key; [tokenProvider] supplies only the
 *    signed-in user's token and the request fails if it returns null.
 */
class ChatGptResponsesBackend(
    private val config: AuthConfig,
    /** Supplies the signed-in user's access token (refreshing it when expired). Null = not connected. */
    private val tokenProvider: suspend () -> String?,
    private val modelName: String = config.planUsageModel,
    private val http: OkHttpClient = OpenAiCompatBackend.defaultClient(),
) : LlmBackend {
    override val description: String get() = "ChatGPT plan ($modelName)"

    override suspend fun complete(
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int,
    ): ChatCompletionResponse = completeStreaming(messages, temperature, maxTokens) { }

    override suspend fun completeStreaming(
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int,
        onDelta: (String) -> Unit,
    ): ChatCompletionResponse {
        // temperature / maxTokens are intentionally dropped: unsupported on this path.
        val token = tokenProvider()?.takeIf { it.isNotBlank() }
            ?: throw LlmFailure.PolicyBlocked("Connect with ChatGPT to use your plan (no token available).")
        val body = buildBody(modelName, messages).toString()
            .toRequestBody("application/json".toMediaType())
        val req = Request.Builder()
            .url(config.responsesEndpoint)
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .post(body)
            .build()
        val text = StringBuilder()
        var usage: ChatCompletionResponse.Usage? = null
        try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw LlmFailure.Http(resp.code, resp.body?.string().orEmpty().take(500))
                }
                val source = resp.body?.source() ?: throw LlmFailure.Malformed("empty stream")
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    val event = parseSseLine(line) ?: continue
                    when (event) {
                        is SseEvent.Delta -> { text.append(event.text); onDelta(event.text) }
                        is SseEvent.Done -> usage = event.usage ?: usage
                        is SseEvent.Failed -> throw LlmFailure.Http(502, event.message)
                    }
                }
            }
        } catch (e: IOException) {
            throw LlmFailure.Unreachable("Could not reach the ChatGPT service: ${e.message}", e)
        }
        return ChatCompletionResponse(
            model = modelName,
            choices = listOf(
                ChatCompletionResponse.Choice(
                    message = ChatMessage(role = "assistant", content = text.toString()),
                    finishReason = "stop",
                ),
            ),
            usage = usage,
        )
    }

    override suspend fun completeVision(
        systemPrompt: String,
        userPrompt: String,
        jpegBase64: String,
        temperature: Double,
        maxTokens: Int,
    ): ChatCompletionResponse = throw LlmFailure.Malformed(
        "Screenshots are not yet supported on ChatGPT plan usage. Use your own API key for vision.",
    )

    sealed class SseEvent {
        data class Delta(val text: String) : SseEvent()
        data class Done(val usage: ChatCompletionResponse.Usage?) : SseEvent()
        data class Failed(val message: String) : SseEvent()
    }

    companion object {
        private val lenientJson = Json { ignoreUnknownKeys = true }

        /** Build the Responses API request body. Pure, so it is unit-tested. */
        fun buildBody(model: String, messages: List<ChatMessage>): JsonObject {
            val instructions = messages.filter { it.role == "system" }
                .mapNotNull { it.content }
                .joinToString("\n\n")
            return buildJsonObject {
                put("model", model)
                put("store", false)
                put("stream", true)
                if (instructions.isNotEmpty()) put("instructions", instructions)
                putJsonArray("input") {
                    messages.filter { it.role != "system" }.forEach { m ->
                        addJsonObject {
                            put("role", m.role)
                            put("content", m.content.orEmpty())
                        }
                    }
                }
            }
        }

        /** Parse one SSE line. Returns null for keep-alives, comments and non-data lines. */
        fun parseSseLine(line: String): SseEvent? {
            if (!line.startsWith("data:")) return null
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") return null
            val obj = runCatching { lenientJson.parseToJsonElement(payload).jsonObject }.getOrNull()
                ?: return SseEvent.Failed("unreadable stream event")
            return when (obj["type"]?.jsonPrimitive?.content) {
                "response.output_text.delta" -> SseEvent.Delta(obj["delta"]?.jsonPrimitive?.content.orEmpty())
                "response.completed" -> SseEvent.Done(parseUsage(obj["response"]?.jsonObject))
                "response.failed", "error" -> SseEvent.Failed(
                    (obj["message"] ?: obj["error"])?.let { it.toString() } ?: "stream failed",
                )
                else -> null
            }
        }

        private fun parseUsage(response: JsonObject?): ChatCompletionResponse.Usage? {
            val u = response?.get("usage")?.jsonObject ?: return null
            val input = u["input_tokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            val output = u["output_tokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            return ChatCompletionResponse.Usage(input, output, input + output)
        }
    }
}
