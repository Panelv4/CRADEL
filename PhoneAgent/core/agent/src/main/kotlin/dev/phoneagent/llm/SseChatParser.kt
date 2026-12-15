package dev.phoneagent.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * OpenAI-compatible SSE `data:` lines from `/chat/completions` with `stream: true`.
 * Does not invent tokens. Empty or `[DONE]` yields nothing.
 */
object SseChatParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun payload(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith(":")) return null
        if (!trimmed.startsWith("data:")) return null
        val data = trimmed.removePrefix("data:").trim()
        if (data.isEmpty() || data == "[DONE]") return null
        return data
    }

    fun contentDelta(dataJson: String): String? {
        val root = runCatching { json.parseToJsonElement(dataJson).jsonObject }.getOrNull()
            ?: return null
        val choices = root["choices"]?.jsonArray ?: return null
        val first = choices.firstOrNull()?.jsonObject ?: return null
        val delta = first["delta"]?.jsonObject ?: return null
        return delta["content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
    }

    fun finishReason(dataJson: String): String? {
        val root = runCatching { json.parseToJsonElement(dataJson).jsonObject }.getOrNull()
            ?: return null
        val choices = root["choices"]?.jsonArray ?: return null
        val first = choices.firstOrNull()?.jsonObject ?: return null
        return first["finish_reason"]?.jsonPrimitive?.contentOrNull
    }

    /** Fold SSE text into one assistant message. */
    fun assemble(sseBody: String): Pair<String, String?> {
        val text = StringBuilder()
        var reason: String? = null
        for (line in sseBody.lineSequence()) {
            val data = payload(line) ?: continue
            contentDelta(data)?.let { text.append(it) }
            finishReason(data)?.let { reason = it }
        }
        return text.toString() to reason
    }
}
