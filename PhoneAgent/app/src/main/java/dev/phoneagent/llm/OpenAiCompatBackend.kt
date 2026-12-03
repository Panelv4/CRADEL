package dev.phoneagent.llm

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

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
 */
class OpenAiCompatBackend(
    private val baseUrl: String,
    private val apiKey: String?,
    private val modelName: String,
    private val localOnly: Boolean,
    private val ioClient: OkHttpClient = defaultClient()
) : LlmBackend {

    override val description: String
        get() = "$modelName @ ${EndpointClassifier.classify(baseUrl)?.host ?: baseUrl}"

    override suspend fun complete(
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int
    ): ChatCompletionResponse {
        val payload = ChatCompletionRequest(
            model = modelName,
            messages = messages,
            temperature = temperature,
            maxTokens = maxTokens
        )
        val body = json.encodeToString(ChatCompletionRequest.serializer(), payload)
        return post(body)
    }

    override suspend fun completeVision(
        systemPrompt: String,
        userPrompt: String,
        jpegBase64: String,
        temperature: Double,
        maxTokens: Int
    ): ChatCompletionResponse {
        val payload = VisionChatRequest(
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
            maxTokens = maxTokens
        )
        val body = VisionJson.json.encodeToString(VisionChatRequest.serializer(), payload)
        return post(body)
    }

    private suspend fun post(jsonBody: String): ChatCompletionResponse {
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

        val response = try {
            withContext(Dispatchers.IO) {
                ioClient.newCall(requestBuilder.build()).execute()
            }
        } catch (io: java.io.IOException) {
            throw LlmFailure.Unreachable(unreachableHint(io), io)
        }

        response.use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw LlmFailure.Http(resp.code, parseErrorMessage(text))
            }
            return try {
                json.decodeFromString(ChatCompletionResponse.serializer(), text)
            } catch (parse: Exception) {
                throw LlmFailure.Malformed(
                    "Response was not valid chat-completion JSON (${parse.message})."
                )
            }
        }
    }

    private fun parseErrorMessage(body: String): String = try {
        json.decodeFromString(ChatErrorEnvelope.serializer(), body).error?.message
            ?: body.take(300)
    } catch (_: Exception) {
        body.take(300)
    }

    /** Turns a connection error into advice that matches the user's actual setup. */
    private fun unreachableHint(io: java.io.IOException): String {
        val info = EndpointClassifier.classify(baseUrl)
        val host = info?.host ?: baseUrl
        return "Could not reach $host. " +
            "If this is the llama.cpp server in Termux, check it is still running, the port matches " +
            "(${info?.port ?: "?"}), and Termux is not battery-restricted. " +
            "For vision you also need a model with a vision projector loaded (--mmproj). " +
            "Details: ${io.message}"
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            explicitNulls = false
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            // Local models can take a while on the first token after model load.
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(200, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }
}
