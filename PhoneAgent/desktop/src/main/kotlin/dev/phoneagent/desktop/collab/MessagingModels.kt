package dev.phoneagent.desktop.collab

/**
 * CHECKPOINT 5 data model (directive §9): cross-device agent messaging.
 *
 * Design rules (all enforced by [MessageValidator]/[DelegationLedger] and
 * pinned by tests):
 *  - **12 message kinds** — handshake, delegation lifecycle, status, review,
 *    and a protocol-level error nack;
 *  - **idempotency** — [AgentMessage.id] is processed at most once;
 *  - **expiry** — `expiresAt` is checked before any state change;
 *  - **recipient-side permission** — `to` must be me and the sender must be
 *    on the allowed list;
 *  - **capability descriptor** — exchanged on hello so both sides know what
 *    the other supports before proposing work.
 *
 * Pure JVM, no `android.*` (desktop gate). Transport is deliberately NOT in
 * this package: sessions exchange raw strings, so file-drop/local-socket
 * transports plug in later without touching this code.
 */

/** The 12 contract kinds (agent-messaging.v1.json). */
enum class MessageKind(val wire: String) {
    HELLO("hello"),
    HELLO_ACK("hello_ack"),
    PROPOSE("propose"),
    ACCEPT("accept"),
    DECLINE("decline"),
    EVIDENCE("evidence"),
    COMPLETE("complete"),
    CANCEL("cancel"),
    STATUS("status"),
    REVIEW_REQUEST("review_request"),
    REVIEW_DECISION("review_decision"),
    ERROR("error");

    companion object {
        fun fromWire(raw: String): MessageKind? = entries.firstOrNull { it.wire == raw }
    }
}

/** What an agent advertises about itself on hello. */
data class CapabilityDescriptor(
    val agentId: String,
    val versions: List<Int> = listOf(1),
    val features: Set<String> = setOf("delegation", "review"),
)

/** One envelope. Payload values are strings in v1 (strict validation). */
data class AgentMessage(
    val v: Int,
    val id: String,
    val kind: MessageKind,
    val correlationId: String?,
    val delegationId: String?,
    val from: String,
    val to: String,
    val sentAt: Long,
    val expiresAt: Long,
    val capability: CapabilityDescriptor? = null,
    val payload: Map<String, String> = emptyMap(),
)

/** Why a message was refused — the AC9/AC10 vocabulary. */
enum class RejectCode {
    MALFORMED,
    UNSUPPORTED_VERSION,
    UNKNOWN_KIND,
    EXPIRED,
    NOT_ADDRESSED_TO_ME,
    SENDER_DENIED,
    SELF_MESSAGE,
    PAYLOAD_TOO_LARGE,
    DUPLICATE,
    QUEUE_FULL,
    PEER_UNAVAILABLE,
    ILLEGAL_TRANSITION,
    DELEGATION_CONFLICT,
    REVIEW_CONFLICT,
}

/** Delegation lifecycle: propose → accept/decline → evidence → complete. */
enum class DelegationState { PROPOSED, ACCEPTED, DECLINED, EVIDENCED, COMPLETED, CANCELLED }

enum class ReviewState { REQUESTED, APPROVED, REJECTED }

/** Result of feeding one raw inbound envelope into a session. */
data class ReceiveResult(
    val accepted: Boolean,
    val reject: RejectCode? = null,
    val message: AgentMessage? = null,
    /** Human transition note, e.g. "del-1: PROPOSED -> ACCEPTED". */
    val transition: String? = null,
) {
    companion object {
        fun rejected(code: RejectCode) = ReceiveResult(false, reject = code)
        fun ok(message: AgentMessage, transition: String?) =
            ReceiveResult(true, message = message, transition = transition)
    }
}

/** Result of building an outbound message. */
sealed interface SendResult {
    data class Ok(val raw: String, val message: AgentMessage) : SendResult
    data class Denied(val code: RejectCode) : SendResult
}

/** Session audit entries — every receive/send/reject/transition is logged. */
data class SessionAuditEntry(
    val atMs: Long,
    val event: String,
    val messageId: String?,
    val code: RejectCode? = null,
    val detail: String? = null,
)
