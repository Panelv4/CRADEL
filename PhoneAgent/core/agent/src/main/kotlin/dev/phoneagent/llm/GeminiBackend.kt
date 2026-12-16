package dev.phoneagent.llm

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Google Gemini native API backend (`…/models/{model}:generateContent`), behind the
 * SAME [LlmBackend] seam as [OpenAiCompatBackend]: the agent loop, ActionParser and
 * the approval path do not know which wire protocol produced the reply.
 *
 * Protocol mapping:
 * - system prompt → `systemInstruction`, turns → `contents` with roles `user`/`model`;
 * - screenshots → `inlineData` parts (base64) so vision works without data-URLs;
 * - `tools[]` (tool-calls experiment on) carries the SAME action schema as
 *   `functionDeclarations[].parameters`; replies with `functionCall` parts are mapped
 *   into OpenAI-shaped `tool_calls` so [ChatCompletionResponse.actionJsonText] and
 *   ActionParser validate them exactly like any other provider;
 * - `generationConfig.responseMimeType/responseSchema` (schemaConstrained on, tools
 *   off) is Gemini's structured-output rung; dropped for the run if the server rejects
 *   it, mirroring [OpenAiCompatBackend]'s capability fallback. The two rungs never go
 *   out together (same exclusivity rule as `currentSchema` — the function declaration
 *   already embeds the action schema).
 *
 * Auth travels in the `x-goog-api-key` HEADER, never in the URL, so the key cannot
 * leak through request logs (R10). Concurrency matches [OpenAiCompatBackend]: OkHttp
 * async + suspendCancellableCoroutine, so STOP/timeout cancels the in-flight call.
 */
class GeminiBackend(
    private val baseUrl: String,
    private val apiKey: String?,
    private val modelName: String,
    private val localOnly: Boolean,
    /**
     * Send `generationConfig.responseMimeType: application/json` + `responseSchema`
     * (AppSettings.schemaConstrained; default on). Suppressed whenever
     * [toolCallsEnabled] attaches `tools[]`.
     */
    private val schemaEnabled: Boolean = true,
    /** P2-5 experiment (AppSettings.toolCallsExperiment): attach the action function. */
    private val toolCallsEnabled: Boolean = false,
    readTimeoutMs: Long = 180_000,
    private val ioClient: OkHttpClient = OpenAiCompatBackend.defaultClient(readTimeoutMs),
) : LlmBackend {

    override val description: String
        get() = "$modelName @ ${EndpointClassifier.classify(baseUrl)?.host ?: baseUrl}"

    /** `…/v1beta/models/<model>:generateContent` — model may arrive with a `models/` prefix. */
    private val generateUrl: String =
        baseUrl.trimEnd('/') + "/models/" + modelName.removePrefix("models/") + ":generateContent"

    @Volatile
    override var lastTtfbMs: Long? = null
        private set

    @Volatile
    override var lastDurationMs: Long? = null
        private set

    /** Set when the server rejected the structured-output rung once; further requests omit it. */
    @Volatile
    private var schemaDisabled = false

    @Volatile
    override var lastFinishReason: String? = null
        private set

    @Volatile
    override var lastConstraintsSent: Boolean = false
        private set

    @Volatile
    override var lastRung: String = "prompt_only"
        private set

    @Volatile
    override var lastRequestHash: String? = null
        private set

    @Volatile
    override var lastRequestChars: Int = 0
        private set

    @Volatile
    override var lastRequestBodyRedacted: String? = null
        private set

    @Volatile
    override var lastSerializeMs: Long? = null
        private set

    override suspend fun complete(
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int
    ): ChatCompletionResponse {
        val systemText = messages
            .filter { it.role == ChatRoles.SYSTEM }
            .joinToString("\n\n") { it.content.orEmpty() }
        val contents = messages
            .filter { it.role != ChatRoles.SYSTEM }
            .mapNotNull { msg ->
                when (msg.role) {
                    ChatRoles.USER -> GeminiContent(
                        role = "user",
                        parts = listOf(GeminiPart(text = msg.content ?: return@mapNotNull null)),
                    )
                    ChatRoles.ASSISTANT -> GeminiContent(role = "model", parts = assistantParts(msg))
                    else -> null
                }
            }
        return generate(systemText, contents, temperature, maxTokens)
    }

    override suspend fun completeVision(
        systemPrompt: String,
        userPrompt: String,
        jpegBase64: String,
        temperature: Double,
        maxTokens: Int
    ): ChatCompletionResponse {
        val parts = listOf(
            GeminiPart(inlineData = GeminiInlineData(mimeType = "image/jpeg", data = jpegBase64)),
            GeminiPart(text = userPrompt),
        )
        return generate(
            systemPrompt,
            listOf(GeminiContent(role = "user", parts = parts)),
            temperature,
            maxTokens,
        )
    }

    /** A prior assistant turn: text when present, else its tool calls replayed as functionCall parts. */
    private fun assistantParts(msg: ChatMessage): List<GeminiPart> {
        val text = msg.content
        if (!text.isNullOrBlank()) return listOf(GeminiPart(text = text))
        return msg.toolCalls.orEmpty().mapNotNull { call ->
            val fn = call.function ?: return@mapNotNull null
            val name = fn.name ?: return@mapNotNull null
            val parsed = try {
                fn.arguments?.let { Json.parseToJsonElement(it) as? JsonObject }
            } catch (_: Exception) {
                null
            }
            GeminiPart(functionCall = GeminiFunctionCall(name = name, args = parsed))
        }
    }

    private suspend fun generate(
        systemText: String,
        contents: List<GeminiContent>,
        temperature: Double,
        maxTokens: Int
    ): ChatCompletionResponse {
        fun payload(withSchema: Boolean, sendTools: Boolean = toolCallsEnabled) = GeminiRequest(
            systemInstruction = systemText
                .takeIf { it.isNotBlank() }
                ?.let { GeminiContent(parts = listOf(GeminiPart(text = it))) },
            contents = contents,
            tools = if (sendTools) listOf(
                GeminiTools(listOf(actionFunctionDeclaration()))
            ) else null,
            generationConfig = GeminiGenerationConfig(
                temperature = temperature,
                maxOutputTokens = maxTokens,
                responseMimeType = if (withSchema) "application/json" else null,
                responseSchema = if (withSchema) actionResponseSchema() else null,
            ),
        )
        // Structured-output rung: schema on, tools off (tools carry the schema instead —
        // the Groq exclusivity rule from currentSchema, applied here too).
        val schemaActive = schemaEnabled && !schemaDisabled && !toolCallsEnabled
        return try {
            val text = post(serialize(payload(schemaActive)), schemaActive)
            parseResponse(text)
        } catch (h: LlmFailure.Http) {
            // Capability detection, mirroring OpenAiCompatBackend: on an explicit
            // structured-output rejection, drop ONLY that rung for the rest of the run
            // and retry once. ActionParser still validates the reply either way.
            val msg = h.message ?: ""
            if (schemaActive && (h.code == 400 || h.code == 500) &&
                looksSchemaRejection(msg)
            ) {
                schemaDisabled = true
                val text = post(serialize(payload(false)), schemaActive = false)
                parseResponse(text)
            } else if (h.code == 400 && ActionGrammar.looksToolContractError(msg)) {
                val text = post(serialize(payload(false, sendTools = false)), schemaActive = false)
                parseResponse(text)
            } else {
                throw h
            }
        }
    }

    /** Encodes the request and records serialization time + the exact bytes sent (audit). */
    private fun serialize(request: GeminiRequest): String {
        val startedAt = System.nanoTime()
        val body = json.encodeToString(GeminiRequest.serializer(), request)
        lastSerializeMs = (System.nanoTime() - startedAt) / 1_000_000
        noteRequestBody(body)
        return body
    }

    /** Records which constraint rung THIS request actually carried. */
    private fun noteConstraints(schemaActive: Boolean) {
        lastConstraintsSent = schemaActive || toolCallsEnabled
        lastRung = when {
            // tools[] embed the SAME action schema as functionDeclarations.parameters,
            // so a tool-calls request is constrained even with responseSchema omitted.
            toolCallsEnabled -> "tool_calls"
            schemaActive -> "json_schema"
            else -> "prompt_only"
        }
    }

    /** Identity of the exact bytes we are about to post (audit: hash + size + redacted body). */
    private fun noteRequestBody(body: String) {
        lastRequestChars = body.length
        lastRequestHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(body.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { byte -> "%02x".format(byte) }
        lastRequestBodyRedacted = redactLlmRequestBody(body)
    }

    /** True when the server rejected the structured-output fields (narrow on purpose). */
    private fun looksSchemaRejection(message: String): Boolean {
        val m = message.lowercase()
        return "responseschema" in m ||
            "response_schema" in m ||
            "responsemimetype" in m ||
            "response_mime_type" in m ||
            ("generationconfig" in m && "schema" in m)
    }

    /** The action schema as Gemini's `functionDeclarations[].parameters`. */
    private fun actionFunctionDeclaration(): GeminiFunctionDeclaration =
        GeminiFunctionDeclaration(
            name = ActionJsonSchema.NAME,
            description = "Return the next UI action as JSON with thought/action/params.",
            parameters = geminiSchema(),
        )

    /** The action schema as Gemini's `generationConfig.responseSchema`. */
    private fun actionResponseSchema(): JsonObject = geminiSchema()

    /**
     * Gemini's Schema is a subset of JSON Schema: `additionalProperties` is not part of
     * it (dropping the root `false` does not weaken validation — ActionParser still
     * reads only thought/action/params and rejects anything else client-side; dropping
     * `params: true` is a no-op, an absent `properties` keeps params free-form).
     * Capability mapping, not weaker validation (R3).
     */
    private fun geminiSchema(): JsonObject {
        val root = Json.parseToJsonElement(ActionJsonSchema.SCHEMA_JSON).jsonObject
        // The schema root is an object by construction, so stripping it inline keeps
        // the JsonObject return type without a cast; nested values recurse.
        return JsonObject(
            root.filterKeys { it != "additionalProperties" }
                .mapValues { (_, value) -> stripAdditionalProperties(value) },
        )
    }

    private fun stripAdditionalProperties(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element
                .filterKeys { it != "additionalProperties" }
                .mapValues { (_, value) -> stripAdditionalProperties(value) }
        )
        is JsonArray -> JsonArray(element.map { stripAdditionalProperties(it) })
        else -> element
    }

    private suspend fun post(jsonBody: String, schemaActive: Boolean): String {
        when (val verdict = LocalOnlyPolicy.check(baseUrl, localOnly)) {
            is EndpointVerdict.Blocked -> throw LlmFailure.PolicyBlocked(verdict.reason)
            is EndpointVerdict.Allowed -> Unit
        }
        // Gemini always needs a key (unlike llama.cpp). Fail fast with an actionable
        // message instead of letting the server echo a cryptic INVALID_ARGUMENT.
        if (apiKey.isNullOrBlank()) {
            throw LlmFailure.Http(
                401,
                "Gemini API key is not set — add it for this provider in Settings → Model endpoint."
            )
        }
        noteConstraints(schemaActive)

        val requestBuilder = Request.Builder()
            .url(generateUrl)
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            // Header, never the URL: a key in the query string would end up in logs (R10).
            .header("x-goog-api-key", apiKey)

        val startedAt = System.nanoTime()
        val call = ioClient.newCall(requestBuilder.build())
        val response = try {
            suspendCancellableCoroutine<Response> { cont ->
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onResponse(call: Call, response: Response) {
                        if (cont.isActive) cont.resume(response) else response.close()
                    }

                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                })
            }
        } catch (io: IOException) {
            throw LlmFailure.Unreachable(unreachableHint(io), io)
        }

        val ttfbMs = response.receivedResponseAtMillis - response.sentRequestAtMillis
        response.use { resp ->
            val text = try {
                resp.body?.string().orEmpty()
            } catch (io: IOException) {
                throw LlmFailure.Unreachable(
                    "Connection to ${hostLabel()} dropped while reading the response — " +
                        "the model may have crashed mid-generation. Details: ${io.message}",
                    io
                )
            }
            lastDurationMs = (System.nanoTime() - startedAt) / 1_000_000
            lastTtfbMs = ttfbMs

            if (!resp.isSuccessful) {
                throw LlmFailure.Http(resp.code, parseGeminiError(text), retryHeaders(resp))
            }
            return text
        }
    }

    private fun parseResponse(text: String): ChatCompletionResponse {
        val parsed = try {
            json.decodeFromString(GeminiResponse.serializer(), text)
        } catch (parse: Exception) {
            throw LlmFailure.Malformed(
                "Response was not valid Gemini JSON (${parse.message})."
            )
        }

        val candidate = parsed.candidates?.firstOrNull()
        if (candidate == null) {
            val blockReason = parsed.promptFeedback?.blockReason
            throw LlmFailure.Malformed(
                if (blockReason != null) {
                    "Gemini blocked this prompt ($blockReason) — nothing was generated."
                } else {
                    "Gemini returned no candidates — nothing to parse."
                }
            )
        }

        // Thought parts (Gemini 2.5+/3.x thinking) are reasoning, not the reply.
        val parts = candidate.content?.parts.orEmpty().filter { it.thought != true }
        val functionCalls = parts.mapNotNull { it.functionCall }
        val plainText = parts.mapNotNull { it.text }.joinToString("")

        val toolCalls = functionCalls.mapIndexed { index, call ->
            ToolCall(
                id = "gemini_call_$index",
                type = "function",
                function = ToolCall.Function(
                    name = call.name,
                    arguments = call.args?.toString() ?: "{}",
                ),
            )
        }
        if (toolCalls.isEmpty() && plainText.isBlank()) {
            throw LlmFailure.Malformed(
                "Gemini returned an empty reply (finishReason=${candidate.finishReason ?: "unknown"})."
            )
        }

        lastFinishReason = mappedFinishReason(candidate.finishReason, toolCalls.isNotEmpty())

        return ChatCompletionResponse(
            id = "chatcmpl-gemini",
            model = modelName,
            choices = listOf(
                ChatCompletionResponse.Choice(
                    index = 0,
                    message = ChatMessage(
                        role = ChatRoles.ASSISTANT,
                        // Function calls win over any co-emitted preamble text:
                        // actionJsonText() reads content first, and a preamble would
                        // shadow the tool arguments ActionParser needs.
                        content = if (toolCalls.isEmpty()) plainText else null,
                        toolCalls = toolCalls.ifEmpty { null },
                    ),
                    finishReason = lastFinishReason,
                ),
            ),
            usage = parsed.usageMetadata?.let { meta ->
                ChatCompletionResponse.Usage(
                    promptTokens = meta.promptTokenCount ?: 0,
                    completionTokens = meta.candidatesTokenCount ?: 0,
                    totalTokens = meta.totalTokenCount ?: 0,
                )
            },
            // Gemini reports no llama.cpp-style token timings — never invented (R5).
            timings = null,
        )
    }

    /** Gemini finishReason → the OpenAI vocabulary the run view already understands. */
    private fun mappedFinishReason(raw: String?, hasToolCalls: Boolean): String {
        if (hasToolCalls) return "tool_calls"
        return when (raw?.uppercase()) {
            null, "STOP" -> "stop"
            "MAX_TOKENS" -> "length"
            "SAFETY", "RECITATION", "PROHIBITED_CONTENT", "SPII", "BLOCKLIST" -> "content_filter"
            else -> raw.lowercase()
        }
    }

    private fun parseGeminiError(body: String): String = try {
        json.decodeFromString(GeminiErrorEnvelope.serializer(), body).error?.message
            ?.takeIf { it.isNotBlank() }
            ?: body.take(300)
    } catch (_: Exception) {
        body.take(300)
    }

    private fun hostLabel(): String = EndpointClassifier.classify(baseUrl)?.host ?: baseUrl

    private fun unreachableHint(io: IOException): String {
        val host = hostLabel()
        return when (io) {
            is java.net.SocketTimeoutException ->
                "Reached $host but it did not respond within the timeout. Gemini can be " +
                    "slow on long prompts — retry, or raise the model timeout in Settings. " +
                    "Details: ${io.message}"
            else ->
                "Could not reach $host. Check the network connection (Gemini needs " +
                    "internet access) and that the base URL is " +
                    "https://generativelanguage.googleapis.com/v1beta. Details: ${io.message}"
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            // nulls (absent optional fields) are omitted — Gemini rejects unknown/extra
            // keys, so the wire body must carry only what we set.
            explicitNulls = false
        }
    }
}

// ---------------------------------------------------------------------------
// Gemini GenerateContent wire format (the subset this app uses)
// ---------------------------------------------------------------------------

@Serializable
data class GeminiRequest(
    @SerialName("systemInstruction") val systemInstruction: GeminiContent? = null,
    val contents: List<GeminiContent>,
    val tools: List<GeminiTools>? = null,
    @SerialName("generationConfig") val generationConfig: GeminiGenerationConfig? = null,
)

@Serializable
data class GeminiContent(
    val role: String? = null,
    val parts: List<GeminiPart>,
)

@Serializable
data class GeminiPart(
    val text: String? = null,
    @SerialName("inlineData") val inlineData: GeminiInlineData? = null,
    @SerialName("functionCall") val functionCall: GeminiFunctionCall? = null,
    /** Response-only thinking marker; null on requests (explicitNulls omits it). */
    val thought: Boolean? = null,
)

@Serializable
data class GeminiInlineData(
    @SerialName("mimeType") val mimeType: String,
    val data: String,
)

@Serializable
data class GeminiFunctionCall(
    val name: String,
    /** A JSON object on the wire; serialized back to a string for ToolCall.arguments. */
    val args: JsonObject? = null,
)

@Serializable
data class GeminiTools(
    @SerialName("functionDeclarations") val functionDeclarations: List<GeminiFunctionDeclaration>,
)

@Serializable
data class GeminiFunctionDeclaration(
    val name: String,
    val description: String? = null,
    val parameters: JsonObject? = null,
)

@Serializable
data class GeminiGenerationConfig(
    val temperature: Double? = null,
    @SerialName("maxOutputTokens") val maxOutputTokens: Int? = null,
    @SerialName("responseMimeType") val responseMimeType: String? = null,
    @SerialName("responseSchema") val responseSchema: JsonObject? = null,
)

@Serializable
data class GeminiResponse(
    val candidates: List<GeminiCandidate>? = null,
    @SerialName("usageMetadata") val usageMetadata: GeminiUsage? = null,
    @SerialName("promptFeedback") val promptFeedback: GeminiPromptFeedback? = null,
)

@Serializable
data class GeminiCandidate(
    val content: GeminiContent? = null,
    @SerialName("finishReason") val finishReason: String? = null,
)

@Serializable
data class GeminiUsage(
    @SerialName("promptTokenCount") val promptTokenCount: Int? = null,
    @SerialName("candidatesTokenCount") val candidatesTokenCount: Int? = null,
    @SerialName("totalTokenCount") val totalTokenCount: Int? = null,
)

@Serializable
data class GeminiPromptFeedback(
    @SerialName("blockReason") val blockReason: String? = null,
)

/** Gemini's error envelope: `{"error":{"code":400,"message":"…","status":"…"}}`. */
@Serializable
data class GeminiErrorEnvelope(val error: GeminiError? = null)

@Serializable
data class GeminiError(
    val code: Int? = null,
    val message: String? = null,
    val status: String? = null,
)

private fun retryHeaders(response: okhttp3.Response): Map<String, String> =
    dev.phoneagent.recovery.ProviderRetryPolicy.headerNames.mapNotNull { name ->
        response.header(name)?.let { name to it }
    }.toMap()
