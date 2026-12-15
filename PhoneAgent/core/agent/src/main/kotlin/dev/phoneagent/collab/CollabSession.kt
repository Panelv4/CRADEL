package dev.phoneagent.collab

/**
 * One agent's messaging session: parse → validate → dedup → capability
 * capture → state machine → bounded mailbox, plus outbound builders that
 * apply the same machines locally. Transport-free by design — raw strings
 * in, raw strings out — so a file-drop or local-socket transport can be
 * plugged in later without touching this code (§9 pluggability).
 *
 * Not thread-safe: one session per peer connection.
 */
class CollabSession(
    val myId: String,
    val peerId: String,
    private val allowedSenders: Set<String> = setOf(peerId),
    private val mailbox: Mailbox = Mailbox(capacity = 100),
    private val ledger: DelegationLedger = DelegationLedger(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = 60_000,
    private val idGenerator: () -> String = { "msg-" + java.util.UUID.randomUUID() },
) {
    /** Peer capability once a hello/hello_ack arrived (else null). */
    var peerCapability: CapabilityDescriptor? = null
        private set

    /** Every receive/send/reject/transition, in order (AC9/AC10 audit). */
    val audit = mutableListOf<SessionAuditEntry>()

    private val outbound = ArrayDeque<String>()
    private val seenIds = HashSet<String>()

    fun inbox(): Mailbox = mailbox

    fun ledger(): DelegationLedger = ledger

    fun drainOutbound(): List<String> {
        val all = outbound.toList()
        outbound.clear()
        return all
    }

    // --------------------------------------------------------------- inbound

    /** Feeds one raw envelope. Never throws — rejects come back as codes. */
    fun receive(raw: String): ReceiveResult {
        val now = nowMs()
        val (message, parseCode) = MessageCodec.fromJson(raw)
        if (message == null) {
            val code = parseCode ?: RejectCode.MALFORMED
            audit += SessionAuditEntry(now, "REJECTED", null, code, raw.take(120))
            return ReceiveResult.rejected(code)
        }
        MessageValidator.validate(message, raw, now, myId, allowedSenders)?.let { code ->
            audit += SessionAuditEntry(now, "REJECTED", message.id, code)
            return ReceiveResult.rejected(code)
        }
        // Idempotency BEFORE any state change (AC10 dup story).
        if (message.id in seenIds) {
            audit += SessionAuditEntry(now, "REJECTED", message.id, RejectCode.DUPLICATE)
            return ReceiveResult.rejected(RejectCode.DUPLICATE)
        }

        if (message.kind == MessageKind.HELLO || message.kind == MessageKind.HELLO_ACK) {
            message.capability?.let { peerCapability = it }
        }

        val (transition, machineCode) = ledger.apply(message, now)
        if (machineCode != null) {
            audit += SessionAuditEntry(now, "REJECTED", message.id, machineCode, transition)
            return ReceiveResult.rejected(machineCode)
        }

        val enqueueCode = mailbox.enqueue(message, now)
        if (enqueueCode != null) {
            audit += SessionAuditEntry(now, "REJECTED", message.id, enqueueCode)
            return ReceiveResult.rejected(enqueueCode)
        }

        seenIds.add(message.id)
        audit += SessionAuditEntry(now, "RECEIVED", message.id, detail = transition)
        // Handshake convenience: a received hello is answered with hello_ack
        // so the peer's propose can proceed without extra wiring.
        if (message.kind == MessageKind.HELLO) {
            sendHelloAck()
        }
        return ReceiveResult.ok(message, transition)
    }

    // -------------------------------------------------------------- outbound

    fun sendHello(features: Set<String> = setOf("delegation", "review")): SendResult =
        build(
            kind = MessageKind.HELLO,
            payload = emptyMap(),
            capability = CapabilityDescriptor(agentId = myId, features = features),
        )

    fun sendHelloAck(): SendResult = build(
        kind = MessageKind.HELLO_ACK,
        payload = emptyMap(),
        capability = CapabilityDescriptor(agentId = myId),
    )

    /** Handshake required — proposing into the void is PEER_UNAVAILABLE. */
    fun sendPropose(delegationId: String, task: String): SendResult {
        if (peerCapability == null) {
            audit += SessionAuditEntry(nowMs(), "SEND_DENIED", null, RejectCode.PEER_UNAVAILABLE)
            return SendResult.Denied(RejectCode.PEER_UNAVAILABLE)
        }
        return build(
            kind = MessageKind.PROPOSE,
            delegationId = delegationId,
            payload = mapOf("task" to task),
        )
    }

    fun sendAccept(delegationId: String, correlationId: String?): SendResult =
        build(MessageKind.ACCEPT, delegationId, emptyMap(), correlationId)

    fun sendDecline(delegationId: String, correlationId: String?, reason: String): SendResult =
        build(MessageKind.DECLINE, delegationId, mapOf("reason" to reason), correlationId)

    fun sendEvidence(delegationId: String, correlationId: String?, summary: String): SendResult =
        build(MessageKind.EVIDENCE, delegationId, mapOf("summary" to summary), correlationId)

    fun sendComplete(delegationId: String, correlationId: String?, outcome: String): SendResult =
        build(MessageKind.COMPLETE, delegationId, mapOf("outcome" to outcome), correlationId)

    fun sendCancel(delegationId: String, correlationId: String?, reason: String): SendResult =
        build(MessageKind.CANCEL, delegationId, mapOf("reason" to reason), correlationId)

    fun sendStatus(
        correlationId: String?,
        payload: Map<String, String> = emptyMap(),
    ): SendResult = build(MessageKind.STATUS, null, payload, correlationId)

    /** Crash recovery: re-seed ids already processed so reconnect replay dedups. */
    fun rememberId(id: String) {
        seenIds.add(id)
    }

    fun sendReviewRequest(reviewId: String, subject: String): SendResult {
        if (peerCapability == null) {
            audit += SessionAuditEntry(nowMs(), "SEND_DENIED", null, RejectCode.PEER_UNAVAILABLE)
            return SendResult.Denied(RejectCode.PEER_UNAVAILABLE)
        }
        return build(
            kind = MessageKind.REVIEW_REQUEST,
            payload = mapOf("reviewId" to reviewId, "subject" to subject),
        )
    }

    fun sendReviewDecision(
        reviewId: String,
        decision: String,
        correlationId: String?,
        note: String = "",
    ): SendResult = build(
        kind = MessageKind.REVIEW_DECISION,
        payload = mapOf("reviewId" to reviewId, "decision" to decision, "note" to note),
        correlationId = correlationId,
    )

    fun sendError(
        correlationId: String?,
        code: String,
        message: String,
        delegationId: String? = null,
    ): SendResult = build(
        MessageKind.ERROR,
        delegationId,
        buildMap {
            put("code", code)
            put("message", message)
            if (delegationId != null) put("delegationId", delegationId)
        },
        correlationId,
    )

    // --------------------------------------------------------------- plumbing

    /**
     * Builds the envelope, applies it to OUR machines (a sender obeys the
     * same state machine it enforces on receive), queues the raw wire form.
     * Outbound messages are exempt from to-me/allowed-sender checks but NOT
     * from idempotency, expiry, or the state machine.
     */
    private fun build(
        kind: MessageKind,
        delegationId: String? = null,
        payload: Map<String, String> = emptyMap(),
        correlationId: String? = null,
        capability: CapabilityDescriptor? = null,
    ): SendResult {
        val now = nowMs()
        val message = AgentMessage(
            v = 1,
            id = idGenerator(),
            kind = kind,
            correlationId = correlationId,
            delegationId = delegationId,
            from = myId,
            to = peerId,
            sentAt = now,
            expiresAt = now + ttlMs,
            capability = capability,
            payload = payload,
        )
        if (message.id in seenIds) {
            audit += SessionAuditEntry(now, "SEND_DENIED", message.id, RejectCode.DUPLICATE)
            return SendResult.Denied(RejectCode.DUPLICATE)
        }
        if (now >= message.expiresAt) {
            audit += SessionAuditEntry(now, "SEND_DENIED", message.id, RejectCode.EXPIRED)
            return SendResult.Denied(RejectCode.EXPIRED)
        }
        val (transition, machineCode) = ledger.apply(message, now)
        if (machineCode != null) {
            audit += SessionAuditEntry(now, "SEND_DENIED", message.id, machineCode, transition)
            return SendResult.Denied(machineCode)
        }
        seenIds.add(message.id)
        val raw = MessageCodec.toJson(message)
        if (MessageCodec.approxSize(raw) > MessageCodec.MAX_RAW_BYTES) {
            seenIds.remove(message.id)
            audit += SessionAuditEntry(now, "SEND_DENIED", message.id, RejectCode.PAYLOAD_TOO_LARGE)
            return SendResult.Denied(RejectCode.PAYLOAD_TOO_LARGE)
        }
        outbound.addLast(raw)
        audit += SessionAuditEntry(now, "SENT", message.id, detail = transition)
        return SendResult.Ok(raw, message)
    }
}
