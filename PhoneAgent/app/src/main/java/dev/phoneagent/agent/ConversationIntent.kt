package dev.phoneagent.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Parsed response from the assistant's chat-or-device-task intent turn. */
data class ConversationIntent(
    val kind: Kind,
    val reply: String,
    val task: String? = null
) {
    enum class Kind { CONVERSATION, TASK }
}

/**
 * Models are not always strict JSON emitters. Parse the intended envelope when present,
 * and use conservative action-verb detection only as a fallback for obvious commands.
 */
object ConversationIntentParser {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }
    private val actionStart = Regex(
        "(?i)^\\s*(?:(?:please|can you|could you|would you|will you|help me|I want you to)\\s+)*" +
            "(?:open|launch|start|tap|click|press|swipe|scroll|type|enter|search|find|look up|" +
            "set|turn|switch|enable|disable|connect|disconnect|create|delete|remove|install|" +
            "uninstall|send|call|message|go to|navigate to)\\b"
    )

    fun parse(modelText: String, userText: String): ConversationIntent {
        val candidate = modelText.trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val objectText = candidate.substringAfter('{', "").let { body ->
            if (body.isEmpty()) "" else "{$body".substringBeforeLast('}') + "}"
        }
        val envelope = runCatching { json.parseToJsonElement(objectText).jsonObject }.getOrNull()
        fun stringField(name: String): String? = runCatching {
            envelope?.get(name)?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        val mode = stringField("intent") ?: stringField("mode")
        val reply = stringField("reply") ?: stringField("response")
        val task = stringField("task")

        if (mode.equals("task", ignoreCase = true)) {
            return ConversationIntent(
                ConversationIntent.Kind.TASK,
                reply?.takeIf(String::isNotBlank) ?: "On it. I'll work through that now.",
                task?.takeIf(String::isNotBlank) ?: userText.trim()
            )
        }
        if (mode.equals("conversation", ignoreCase = true) || mode.equals("chat", ignoreCase = true)) {
            return ConversationIntent(
                ConversationIntent.Kind.CONVERSATION,
                reply?.takeIf(String::isNotBlank) ?: "I'm here. What would you like to talk about?"
            )
        }

        // If a model ignored the response envelope, do not turn ordinary chat into a device
        // action. Only clear, imperative device-control requests use the safe fallback.
        return if (actionStart.containsMatchIn(userText)) {
            ConversationIntent(
                ConversationIntent.Kind.TASK,
                "I understand. I'll start that as a device task.",
                userText.trim()
            )
        } else {
            ConversationIntent(
                ConversationIntent.Kind.CONVERSATION,
                candidate.takeIf { it.isNotBlank() && !it.startsWith("{") }
                    ?: "I'm here with you. What would you like to talk about?"
            )
        }
    }
}
