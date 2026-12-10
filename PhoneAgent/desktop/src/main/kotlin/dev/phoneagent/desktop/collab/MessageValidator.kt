package dev.phoneagent.desktop.collab

/**
 * Recipient-side validation (directive §9): the RECEIVER decides, never the
 * sender — version, addressing, expiry, sender permission, and size, in that
 * order, before anything touches the mailbox or ledger.
 */
object MessageValidator {

    fun validate(
        message: AgentMessage,
        raw: String,
        nowMs: Long,
        myId: String,
        allowedSenders: Set<String>,
    ): RejectCode? = when {
        message.from == myId -> RejectCode.SELF_MESSAGE
        message.to != myId -> RejectCode.NOT_ADDRESSED_TO_ME
        nowMs >= message.expiresAt -> RejectCode.EXPIRED
        message.from !in allowedSenders -> RejectCode.SENDER_DENIED
        MessageCodec.approxSize(raw) > MessageCodec.MAX_RAW_BYTES ->
            RejectCode.PAYLOAD_TOO_LARGE
        else -> null
    }
}
