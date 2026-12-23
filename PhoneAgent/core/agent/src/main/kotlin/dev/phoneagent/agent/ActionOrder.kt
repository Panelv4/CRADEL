package dev.phoneagent.agent

import dev.phoneagent.actions.Action

/**
 * Hard dependencies for messaging / timed tasks.
 * Select recipient → type body → body visible on screen → send.
 * Typing 04:00 for a 4:00 PM alarm is rejected.
 */
class ActionOrder(private val slots: TaskSlots) {

    var recipientSelected: Boolean = false
        private set
    var bodyTyped: Boolean = false
        private set
    var bodyVisible: Boolean = false
        private set

    private var prefilled = false

    /** A native send tool placed recipient and body in the chat; nothing is left to type. */
    fun markPrefilled() {
        prefilled = true
        recipientSelected = true
        bodyTyped = true
    }

    /**
     * If non-null, the action must not execute. The reason is fed back to the model.
     */
    fun block(action: Action, treeText: String): String? {
        // Tier-1 tool sends carry their own typed recipient + body — the pre-send UI
        // ordering gates (select recipient → type body → body visible) do not apply.
        // Policy approval binds the confirmation to those resolved parameters instead.
        if (action is Action.SendSms || action is Action.SendWhatsApp) return null
        if (action is Action.TypeText && slots.time != null) {
            if (ClockTime.conflicts(slots.time, action.text)) {
                return "Refusing to type \"${action.text}\": the task time is " +
                    "${slots.time.display12()} (${slots.time.display24()}), not 04:00."
            }
        }
        if (prefilled || slots.kind != TaskSlots.Kind.MESSAGE) return null
        if (!looksLikeSend(action, treeText)) return null
        val who = slots.recipient
        val body = slots.body
        if (!who.isNullOrBlank() && !recipientSelected && !containsIgnoreCase(treeText, who)) {
            return "Select recipient \"$who\" before sending. Do not send to someone else."
        }
        if (!body.isNullOrBlank() && !bodyTyped) {
            return "Type the message body before tapping Send. Body: \"$body\"."
        }
        if (!body.isNullOrBlank() && !containsIgnoreCase(treeText, body)) {
            return "Entered message is not visible on screen. Verify the body before Send."
        }
        return null
    }

    fun refresh(treeText: String) {
        val body = slots.body
        if (!body.isNullOrBlank() && treeText.indexOf(body, ignoreCase = true) >= 0) {
            bodyVisible = true
        }
    }

    fun note(action: Action, treeText: String) {
        val who = slots.recipient
        val body = slots.body
        if (action is Action.TypeText) {
            if (body != null && action.text.contains(body, ignoreCase = true)) {
                bodyTyped = true
            }
            if (body == null && action.text.isNotBlank()) bodyTyped = true
        }
        if (!who.isNullOrBlank() && looksLikeRecipientTap(action, treeText, who)) {
            recipientSelected = true
        }
        if (!body.isNullOrBlank() && containsIgnoreCase(treeText, body)) {
            bodyVisible = true
        }
        if (!who.isNullOrBlank() && containsIgnoreCase(treeText, who)) {
            // Chat header showing the name counts as recipient in view.
            if (recipientSelected.not() && action is Action.TapNode) recipientSelected = true
        }
    }

    companion object {
        fun looksLikeSend(action: Action, treeText: String): Boolean {
            val label = when (action) {
                is Action.TapNode -> nodeQuoted(treeText, action.nodeId).orEmpty()
                else -> action.describe()
            }
            return SEND.containsMatchIn(label)
        }

        fun looksLikeRecipientTap(action: Action, treeText: String, recipient: String): Boolean {
            if (action !is Action.TapNode) return false
            val label = nodeQuoted(treeText, action.nodeId) ?: return false
            return label.contains(recipient, ignoreCase = true)
        }

        fun nodeQuoted(treeText: String, nodeId: String): String? {
            val id = if (nodeId.startsWith("n")) nodeId else "n$nodeId"
            for (line in treeText.lineSequence()) {
                val trimmed = line.trimStart()
                if (!trimmed.startsWith(id) || trimmed.length == id.length || !trimmed[id.length].isWhitespace()) continue
                return QUOTED.find(line)?.groupValues?.getOrNull(1)
            }
            return null
        }

        private fun containsIgnoreCase(hay: String, needle: String): Boolean =
            hay.indexOf(needle, ignoreCase = true) >= 0

        private val SEND = Regex("""(?i)\b(send|enviar|paper plane)\b""")
        private val QUOTED = Regex("\"([^\"]+)\"")
    }
}
