package dev.phoneagent.llm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Multimodal message parts for OpenAI-compatible vision endpoints.
 *
 * The plain [ChatMessage] in ChatModels.kt stays `content: String` because that is what every
 * text-only server understands (llama.cpp without a vision projector will reject anything else).
 * Vision runs use these parts and a separate DTO, so text mode can never break a text server.
 */
@Serializable
data class ImageUrl(
    /** data:image/jpeg;base64,... — never a remote URL, the image must not leave the device
     *  anywhere except to the model endpoint the user configured. */
    val url: String,
    val detail: String = "auto"
)

@Serializable
data class VisionContentPart(
    val type: String,
    val text: String? = null,
    @SerialName("image_url") val imageUrl: ImageUrl? = null
) {
    companion object {
        fun text(value: String) = VisionContentPart(type = "text", text = value)
        fun image(jpegBase64: String) = VisionContentPart(
            type = "image_url",
            imageUrl = ImageUrl("data:image/jpeg;base64,$jpegBase64")
        )
    }
}

@Serializable
data class VisionChatMessage(
    val role: String,
    val content: List<VisionContentPart>
)

@Serializable
data class VisionChatRequest(
    val model: String,
    val messages: List<VisionChatMessage>,
    val temperature: Double = 0.2,
    @SerialName("max_tokens") val maxTokens: Int = 400,
    val stream: Boolean = false,
    /** Same opt-in enforcement as the text path — vision replies are actions too. */
    val grammar: String? = null,
    @SerialName("response_format") val responseFormat: ResponseFormat? = null,
    /** P2-5 experiment: same tools[] as the text path (default omitted). */
    val tools: List<ToolDef>? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
)

object VisionJson {
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        explicitNulls = false
    }
}
