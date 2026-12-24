package dev.phoneagent.llm

import java.io.IOException
import java.util.concurrent.TimeUnit
import dev.phoneagent.recovery.ProviderRetryPolicy
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import kotlinx.serialization.json.Json

/**
 * The seam that lets a Termux llama.cpp server, a hosted provider, and (later) an
 * on-device engine swap behind the identical agent loop.
 */
interface LlmBackend {
    suspend fun complete(
        messages: List<ChatMessage>,
        temperature: Double = 0.2,
        maxTokens: Int = 512
    ): ChatCompletionResponse

    /**
     * Token streaming. Default: one-shot [complete] then a single delta.
     * Chat UI uses this; the agent loop stays on [complete] (JSON actions).
     */
    suspend fun completeStreaming(
        messages: List<ChatMessage>,
        temperature: Double = 0.2,
        maxTokens: Int = 512,
        onDelta: (String) -> Unit,
    ): ChatCompletionResponse {
        val response = complete(messages, temperature, maxTokens)
        val text = response.choices.firstOrNull()?.message?.content.orEmpty()
        if (text.isNotEmpty()) onDelta(text)
        return response
    }

    /**
     * Vision request. Default implementation reports "not supported" so text-only backends
     * (and old code) keep working without a flag day.
     */
    suspend fun completeVision(
        systemPrompt: String,
        userPrompt: String,
        jpegBase64: String,
        temperature: Double = 0.2,
        maxTokens: Int = 400
    ): ChatCompletionResponse = throw LlmFailure.Malformed(
        "This model endpoint does not support images."
    )

    /** Human-readable identity for the run view and audit log. */
    val description: String

    /** Time-to-first-byte of the most recent request in ms, when measurable (else null). */
    val lastTtfbMs: Long?
        get() = null

    /** Wall-clock duration of the most recent request in ms, when measurable (else null). */
    val lastDurationMs: Long?
        get() = null

    /** finish_reason of the most recent reply ("stop", "length", "tool_calls", …). */
    val lastFinishReason: String?
        get() = null

    /**
     * True when the most recent request actually carried grammar/response_format
     * constraints — or a `tools[]` definition embedding the same action schema as
     * `function.parameters` (the tool-calls rung, which replaces response_format so
     * Groq's "json mode cannot be combined with tool/function calling" cannot fire).
     * False means the run is unconstrained — recorded in the audit log so
     * "schema never reached the server" is visible after the fact.
     */
    val lastConstraintsSent: Boolean
        get() = false

    /**
     * Which constraint rung the most recent request actually used (§19.1):
     * "prompt_only" | "json_schema" | "grammar" | "grammar+json_schema".
     */
    val lastRung: String
        get() = if (lastConstraintsSent) "json_schema" else "prompt_only"

    /** sha-256 prefix (16 hex chars) of the exact request body just sent, when measurable. */
    val lastRequestHash: String?
        get() = null

    /** Size in characters of the exact request body just sent (0 when not measurable). */
    val lastRequestChars: Int
        get() = 0

    /**
     * The exact request body just sent, with image data-URLs replaced by a placeholder
     * and capped in size. NEVER contains credentials (the Authorization header is not
     * part of the body) — safe to write to the audit log.
     */
    val lastRequestBodyRedacted: String?
        get() = null

    /** Client-side JSON serialization time of the most recent request (ms). */
    val lastSerializeMs: Long?
        get() = null
}

/**
 * OpenAI-compatible `/chat/completions` client.
 *
 * Works with llama.cpp's server (Termux, loopback), OpenRouter, Groq, Together, HF
 * Inference Router, and anything else speaking this protocol. Non-streaming on purpose:
 * one complete JSON action per step is easier to validate and retry.
 *
 * Vision support is a separate request shape (content parts) so a text-only server never
 * receives an array where it expects a string.
 *
 * Concurrency: requests are launched through OkHttp's async queue and suspended with
 * [suspendCancellableCoroutine], so cancelling the coroutine (STOP, timeout, run cancel)
 * cancels the underlying HTTP call immediately instead of waiting out the read timeout.
 */
class OpenAiCompatBackend(
    private val baseUrl: String,
    private val apiKey: String?,
    private val modelName: String,
    private val localOnly: Boolean,
    /** Optional GBNF grammar attached to every text request (opt-in; see [ActionGrammar]). */
    private val grammar: String? = null,
    /**
     * Send `response_format: json_schema` (AppSettings.schemaConstrained; default on).
     * Off is the diagnostic split for the grammar-vs-schema matrix (experiment E2).
     */
    private val schemaEnabled: Boolean = true,
    /**
     * P2-5 experiment (AppSettings.toolCallsExperiment; default OFF): attach the action
     * function as `tools[]` so the model can answer via native tool_calls. Off keeps the
     * request byte-identical to before this field existed.
     */
    private val toolCallsEnabled: Boolean = false,
    readTimeoutMs: Long = 180_000,
    private val ioClient: OkHttpClient = defaultClient(readTimeoutMs),
    /** Optional `reasoning_effort` for reasoning models; null is omitted from the wire. */
    private val reasoningEffort: String? = null,
) : LlmBackend {

    /** Set when the server rejected `reasoning_effort` once; further requests omit it. */
    @Volatile
    private var reasoningDisabled = false

    private fun currentEffort(): String? = if (reasoningDisabled) null else reasoningEffort

    private fun rejectedEffort(h: LlmFailure.Http): Boolean =
        h.code == 400 && currentEffort() != null && "reasoning_effort" in h.message.orEmpty()

    override val description: String
        get() = "$modelName @ ${EndpointClassifier.classify(baseUrl)?.host ?: baseUrl}"

    @Volatile
    override var lastTtfbMs: Long? = null
        private set

    @Volatile
    override var lastDurationMs: Long? = null
        private set

    /** Set when the server rejected the grammar field once; further requests omit it. */
    @Volatile
    private var grammarDisabled = false

    /**
     * Set when the server rejected `response_format`/`json_schema` once. Independent of
     * [grammarDisabled]: the schema must be attempted even when the user has GBNF off —
     * in the device incident the schema was never sent at all because it was gated on
     * the opt-in grammar, leaving the model unconstrained.
     */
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

    /** True when the most recent request actually carried `tools[]` (P2-5 experiment). */
    @Volatile
    var lastToolCallsSent: Boolean = false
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

    /** Records exactly which constraints went onto the wire (updated with constraintsSent). */
    private fun noteConstraints(grammarActive: Boolean, schemaActive: Boolean) {
        // tools[] embed the SAME action JSON schema as function.parameters, so a
        // tool_calls request is constrained even when response_format is omitted
        // (Groq rejects the combination) or schemaEnabled is off.
        lastConstraintsSent = grammarActive || schemaActive || lastToolCallsSent
        lastRung = when {
            // P2-5: when tools[] went out, the request's decisive rung is tool_calls
            lastToolCallsSent -> "tool_calls"
            grammarActive && schemaActive -> "grammar+json_schema"
            schemaActive -> "json_schema"
            grammarActive -> "grammar"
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
        lastRequestBodyRedacted = redactBody(body)
    }

    private fun redactBody(body: String): String = redactLlmRequestBody(body)

    /** Disables exactly the constraint the server complained about (or both if unclear). */
    private fun noteConstraintRejection(message: String) {
        val m = message.lowercase()
        val schemaHit = "response_format" in m || "json_schema" in m
        val grammarHit = "grammar" in m
        when {
            schemaHit && !grammarHit -> schemaDisabled = true
            grammarHit && !schemaHit -> grammarDisabled = true
            else -> {
                schemaDisabled = true
                grammarDisabled = true
            }
        }
    }

    private fun currentGrammar(): String? = if (grammarDisabled) null else grammar

    /**
     * The `response_format` for the next request, or null when none should go out.
     *
     * Suppressed whenever [toolCallsEnabled] attaches `tools[]`: Groq rejects the
     * combination with HTTP 400 "json mode cannot be combined with tool/function
     * calling" (OpenAI's JSON-mode rule too), and the SAME action schema already
     * travels as the tool's `function.parameters` ([ActionJsonSchema.toolDef]) —
     * ActionParser still validates every reply client-side either way. Requests
     * without tools keep the json_schema rung byte-identical to before.
     */
    private fun currentSchema(): ResponseFormat? =
        if (!schemaEnabled || schemaDisabled || toolCallsEnabled) null
        else ActionJsonSchema.responseFormat()

    override suspend fun complete(
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int
    ): ChatCompletionResponse {
        fun payload(
            g: String?,
            rf: ResponseFormat?,
            msgs: List<ChatMessage> = messages,
            sendTools: Boolean = toolCallsEnabled,
        ) = ChatCompletionRequest(
            model = modelName,
            messages = msgs,
            temperature = temperature,
            maxTokens = maxTokens,
            grammar = g,
            responseFormat = rf,
            tools = if (sendTools) listOf(ActionJsonSchema.toolDef()) else null,
            reasoningEffort = currentEffort(),
        )
        // The JSON schema is attached UNCONDITIONALLY (unless the server already proved it
        // cannot take it, or tools[] are attached — see currentSchema) — it must not
        // depend on the opt-in GBNF grammar setting.
        var activeGrammar = currentGrammar()
        var activeSchema = currentSchema()
        lastToolCallsSent = toolCallsEnabled
        noteConstraints(activeGrammar != null, activeSchema != null)
        return try {
            post(serialize(payload(activeGrammar, activeSchema)))
        } catch (h: LlmFailure.Http) {
            if (rejectedEffort(h)) {
                reasoningDisabled = true
                return complete(messages, temperature, maxTokens)
            }
            // Capability detection: llama.cpp builds differ (grammar vs --jinja,
            // response_format + thinking → 500 on builds before #31374). On an explicit
            // rejection, drop exactly the constraint(s) the message names and retry ONCE.
            val msg = h.message ?: ""
            if ((h.code == 400 || h.code == 500) &&
                ActionGrammar.looksUnsupported(msg) &&
                (activeGrammar != null || activeSchema != null || toolCallsEnabled)
            ) {
                noteConstraintRejection(msg)
                activeGrammar = currentGrammar()
                activeSchema = currentSchema()
                lastToolCallsSent = false
                noteConstraints(activeGrammar != null, activeSchema != null)
                post(serialize(payload(activeGrammar, activeSchema, sendTools = false)))
            } else if (h.code == 400 && ActionGrammar.looksToolContractError(msg)) {
                // Chat path (no schema/tools): provider still rejected a model tool
                // call. Retry once asking for content JSON only.
                lastToolCallsSent = false
                noteConstraints(grammarActive = false, schemaActive = false)
                val patched = messages + ChatMessage.user(
                    "Do not call tools or functions. Reply with a single JSON object in message content only.",
                )
                post(serialize(payload(null, null, msgs = patched, sendTools = false)))
            } else {
                throw h
            }
        }
    }

    override suspend fun completeStreaming(
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int,
        onDelta: (String) -> Unit,
    ): ChatCompletionResponse {
        val request = ChatCompletionRequest(
            model = modelName,
            messages = messages,
            temperature = temperature,
            maxTokens = maxTokens,
            stream = true,
            grammar = currentGrammar(),
            responseFormat = currentSchema(),
            tools = if (toolCallsEnabled) listOf(ActionJsonSchema.toolDef()) else null,
            reasoningEffort = currentEffort(),
        )
        lastToolCallsSent = toolCallsEnabled
        noteConstraints(currentGrammar() != null, currentSchema() != null)
        return try {
            postStream(serialize(request), onDelta)
        } catch (h: LlmFailure.Http) {
            // Do not turn a quota/auth/server failure into a second immediate request.
            if (h.code != 400 && h.code != 404 && h.code != 405 && h.code != 415) throw h
            val fallback = complete(messages, temperature, maxTokens)
            fallback.choices.firstOrNull()?.message?.content
                ?.takeIf { it.isNotEmpty() }
                ?.let(onDelta)
            fallback
        }
    }

    /** Encodes the request and records how long serialization took (requirement: timings). */
    private fun serialize(request: ChatCompletionRequest): String {
        val startedAt = System.nanoTime()
        val body = json.encodeToString(ChatCompletionRequest.serializer(), request)
        lastSerializeMs = (System.nanoTime() - startedAt) / 1_000_000
        noteRequestBody(body)
        return body
    }

    private fun serialize(request: VisionChatRequest): String {
        val startedAt = System.nanoTime()
        val body = VisionJson.json.encodeToString(VisionChatRequest.serializer(), request)
        lastSerializeMs = (System.nanoTime() - startedAt) / 1_000_000
        noteRequestBody(body)
        return body
    }

    override suspend fun completeVision(
        systemPrompt: String,
        userPrompt: String,
        jpegBase64: String,
        temperature: Double,
        maxTokens: Int
    ): ChatCompletionResponse {
        fun payload(g: String?, rf: ResponseFormat?) = VisionChatRequest(
            model = modelName,
            messages = listOf(
                VisionChatMessage(
                    role = ChatRoles.SYSTEM,
                    content = listOf(VisionContentPart.text(systemPrompt))
                ),
                VisionChatMessage(
                    role = ChatRoles.USER,
                    content = listOf(
                        VisionContentPart.image(jpegBase64),
                        VisionContentPart.text(userPrompt)
                    )
                )
            ),
            temperature = temperature,
            maxTokens = maxTokens,
            grammar = g,
            responseFormat = rf,
            tools = if (toolCallsEnabled) listOf(ActionJsonSchema.toolDef()) else null,
            reasoningEffort = currentEffort(),
        )
        var activeGrammar = currentGrammar()
        var activeSchema = currentSchema()
        lastToolCallsSent = toolCallsEnabled
        noteConstraints(activeGrammar != null, activeSchema != null)
        return try {
            post(serialize(payload(activeGrammar, activeSchema)))
        } catch (h: LlmFailure.Http) {
            if (rejectedEffort(h)) {
                reasoningDisabled = true
                return completeVision(systemPrompt, userPrompt, jpegBase64, temperature, maxTokens)
            }
            val msg = h.message ?: ""
            if ((h.code == 400 || h.code == 500) &&
                ActionGrammar.looksUnsupported(msg) &&
                (activeGrammar != null || activeSchema != null)
            ) {
                noteConstraintRejection(msg)
                activeGrammar = currentGrammar()
                activeSchema = currentSchema()
                noteConstraints(activeGrammar != null, activeSchema != null)
                post(serialize(payload(activeGrammar, activeSchema)))
            } else {
                throw h
            }
        }
    }

    /** One bounded retry of a short 429 cooldown; a second failure propagates. */
    private suspend fun <T> retryingRateLimit(send: suspend () -> T): T = try {
        send()
    } catch (h: LlmFailure.Http) {
        val wait = if (h.code == 429) {
            ProviderRetryPolicy.inlineRetryMs(h.retryHeaders, h.message.orEmpty(), System.currentTimeMillis())
        } else {
            null
        } ?: throw h
        delay(wait + 100)
        send()
    }

    private suspend fun post(jsonBody: String): ChatCompletionResponse =
        retryingRateLimit { postOnce(jsonBody) }

    private suspend fun postOnce(jsonBody: String): ChatCompletionResponse {
        when (val verdict = LocalOnlyPolicy.check(baseUrl, localOnly)) {
            is EndpointVerdict.Blocked -> throw LlmFailure.PolicyBlocked(verdict.reason)
            is EndpointVerdict.Allowed -> Unit
        }

        val requestBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/chat/completions")
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")

        // llama.cpp doesn't need a key; hosted providers do. Never log this header.
        if (!apiKey.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer $apiKey")
        }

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
            throw LlmFailure.Unreachable(unreachableHint(baseUrl, io), io)
        }

        val ttfbMs = response.receivedResponseAtMillis - response.sentRequestAtMillis
        response.use { resp ->
            // Reading the body can itself fail mid-stream when the server dies; that is an
            // unreachable endpoint, not a malformed response.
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
                throw LlmFailure.Http(resp.code, parseErrorMessage(text), retryHeaders(resp))
            }
            return try {
                val parsed =
                    json.decodeFromString(ChatCompletionResponse.serializer(), text)
                lastFinishReason = parsed.choices.firstOrNull()?.finishReason
                parsed
            } catch (parse: Exception) {
                throw LlmFailure.Malformed(
                    "Response was not valid chat-completion JSON (${parse.message})."
                )
            }
        }
    }

    private fun hostLabel(): String = EndpointClassifier.classify(baseUrl)?.host ?: baseUrl

    private fun parseErrorMessage(body: String): String = try {
        json.decodeFromString(ChatErrorEnvelope.serializer(), body).error?.message
            ?: body.take(300)
    } catch (_: Exception) {
        body.take(300)
    }

    private suspend fun postStream(
        jsonBody: String,
        onDelta: (String) -> Unit,
    ): ChatCompletionResponse = retryingRateLimit { postStreamOnce(jsonBody, onDelta) }

    private suspend fun postStreamOnce(
        jsonBody: String,
        onDelta: (String) -> Unit,
    ): ChatCompletionResponse {
        when (val verdict = LocalOnlyPolicy.check(baseUrl, localOnly)) {
            is EndpointVerdict.Blocked -> throw LlmFailure.PolicyBlocked(verdict.reason)
            is EndpointVerdict.Allowed -> Unit
        }
        val requestBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/chat/completions")
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
        if (!apiKey.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer $apiKey")
        }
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
            throw LlmFailure.Unreachable(unreachableHint(baseUrl, io), io)
        }
        lastTtfbMs = response.receivedResponseAtMillis - response.sentRequestAtMillis
        response.use { resp ->
            if (!resp.isSuccessful) {
                val text = try { resp.body?.string().orEmpty() } catch (_: IOException) { "" }
                throw LlmFailure.Http(resp.code, parseErrorMessage(text), retryHeaders(resp))
            }
            val assembled = StringBuilder()
            var reason: String? = null
            try {
                val reader = resp.body?.charStream()?.buffered()
                    ?: throw LlmFailure.Malformed("Empty stream body.")
                while (true) {
                    val line = reader.readLine() ?: break
                    val data = SseChatParser.payload(line) ?: continue
                    SseChatParser.contentDelta(data)?.let { piece ->
                        assembled.append(piece)
                        onDelta(piece)
                    }
                    SseChatParser.finishReason(data)?.let { reason = it }
                }
            } catch (io: IOException) {
                throw LlmFailure.Unreachable(
                    "Connection to ${hostLabel()} dropped mid-stream. Details: ${io.message}",
                    io,
                )
            }
            lastDurationMs = (System.nanoTime() - startedAt) / 1_000_000
            lastFinishReason = reason
            return ChatCompletionResponse(
                choices = listOf(
                    ChatCompletionResponse.Choice(
                        message = ChatMessage.assistant(assembled.toString()),
                        finishReason = reason,
                    )
                )
            )
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            explicitNulls = false
        }

        /**
         * One process-wide client: every backend shares its connection pool, so TLS
         * sessions and HTTP/2 connections are reused across runs and chat turns.
         */
        private val sharedClient: OkHttpClient by lazy { OkHttpClient() }

        fun defaultClient(readTimeoutMs: Long = 180_000): OkHttpClient =
            sharedClient.newBuilder()
                // Local models can take a while on the first token after model load.
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .callTimeout(readTimeoutMs + 20_000, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()

        /**
         * Turns a connection error into advice that matches the user's actual setup.
         * Internal (not private) so unit tests can assert the slow-vs-dead distinction.
         */
        fun unreachableHint(baseUrl: String, io: IOException): String {
            val info = EndpointClassifier.classify(baseUrl)
            val host = info?.host ?: baseUrl
            val port = info?.port ?: "?"
            return when (io) {
                is java.net.SocketTimeoutException ->
                    "Reached $host but it did not respond within the timeout. The model may " +
                        "still be loading, or generation is too slow for this device — check " +
                        "the llama.cpp log in Termux, try a smaller model, or raise the model " +
                        "timeout in Settings. Details: ${io.message}"
                is java.net.ConnectException, is java.net.UnknownHostException ->
                    "Could not reach $host. If this is the llama.cpp server in Termux, check " +
                        "it is still running, the port matches ($port), and Termux is not " +
                        "battery-restricted. Details: ${io.message}"
                else ->
                    "Could not reach $host. If this is the llama.cpp server in Termux, check " +
                        "it is still running, the port matches ($port), and Termux is not " +
                        "battery-restricted. For vision you also need a model with a vision " +
                        "projector loaded (--mmproj). Details: ${io.message}"
            }
        }
    }
}

/**
 * Shared request-body redaction for the audit log (both backends): bulk image payloads
 * — OpenAI `data:` URLs and Gemini `inlineData` base64 fields — become a placeholder,
 * and the result is capped. NEVER contains credentials (auth headers are not in the
 * body); the sha-256 hash recorded alongside still identifies the exact bytes.
 */
fun redactLlmRequestBody(body: String): String {
    var redacted = IMAGE_DATA_URL.replace(body) { m ->
        "<image redacted: ${m.value.length} chars>"
    }
    redacted = INLINE_DATA_B64.replace(redacted) { m ->
        "<image redacted: ${m.value.length} chars>"
    }
    return if (redacted.length > MAX_REDACTED_BODY_CHARS) {
        redacted.take(MAX_REDACTED_BODY_CHARS) + "...[truncated]"
    } else {
        redacted
    }
}

/** data:image payloads inside a serialized request body (redacted before audit storage). */
private val IMAGE_DATA_URL = Regex("data:image/[a-zA-Z0-9.+-]+;base64,[A-Za-z0-9+/=]+")
/** Gemini's `inlineData.data` base64 field (no data: URL prefix). */
private val INLINE_DATA_B64 = Regex("\"data\"\\s*:\\s*\"[A-Za-z0-9+/=]{120,}\"")
private const val MAX_REDACTED_BODY_CHARS = 32_000

private fun retryHeaders(response: okhttp3.Response): Map<String, String> =
    dev.phoneagent.recovery.ProviderRetryPolicy.headerNames.mapNotNull { name ->
        response.header(name)?.let { name to it }
    }.toMap()
