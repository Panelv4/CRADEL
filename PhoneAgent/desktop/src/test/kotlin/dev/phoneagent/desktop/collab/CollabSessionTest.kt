package dev.phoneagent.desktop.collab

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * CHECKPOINT 5 gate (directive §9 / AC9, AC10, AC12-labeled): contract
 * round-trips, untrusted-message rejection without state corruption (AC9),
 * collaboration safety — duplicate, unavailable, decline, conflict (AC10) —
 * and the MOCK phone-agent conversation (AC12-labeled mock, no device).
 */
class CollabSessionTest {

    private var now = 1_700_000_000_000L
    private var idCounter = 0

    private fun session(
        myId: String = "desktop",
        peerId: String = "phone",
        allowed: Set<String> = setOf(peerId),
        ttlMs: Long = 60_000,
        capacity: Int = 100,
    ) = CollabSession(
        myId = myId,
        peerId = peerId,
        allowedSenders = allowed,
        mailbox = Mailbox(capacity),
        nowMs = { now },
        ttlMs = ttlMs,
        idGenerator = { "m-${idCounter++}" },
    )

    private fun raw(
        from: String = "phone",
        to: String = "desktop",
        kind: MessageKind = MessageKind.STATUS,
        id: String = "x-${idCounter++}",
        delegationId: String? = null,
        expiresAt: Long = now + 60_000,
        payload: Map<String, String> = emptyMap(),
        v: Int = 1,
    ): String = MessageCodec.toJson(
        AgentMessage(
            v = v, id = id, kind = kind, correlationId = null,
            delegationId = delegationId, from = from, to = to,
            sentAt = now, expiresAt = expiresAt, payload = payload,
        ),
    )

    /** Handshake helper: completes hello/hello_ack between two sessions. */
    private fun handshake(a: CollabSession, b: CollabSession) {
        val hello = a.sendHello() as SendResult.Ok
        assertEquals(true, b.receive(hello.raw).accepted)
        val ack = b.drainOutbound().single()
        assertEquals(true, a.receive(ack).accepted)
        assertNotNull(a.peerCapability, " initiator must learn the peer capability")
        assertNotNull(b.peerCapability)
    }

    // -------------------------------------------------------- codec (12 kinds)

    @Test
    fun `codec round-trips all 12 message kinds`() {
        for (kind in MessageKind.entries) {
            val message = AgentMessage(
                v = 1, id = "rt-${kind.wire}", kind = kind,
                correlationId = "corr-1", delegationId = "del-1",
                from = "phone", to = "desktop",
                sentAt = now, expiresAt = now + 1_000,
                capability = if (kind == MessageKind.HELLO) {
                    CapabilityDescriptor("phone")
                } else {
                    null
                },
                payload = mapOf("task" to "check the door", "k" to "v"),
            )
            val raw = MessageCodec.toJson(message)
            val (parsed, code) = MessageCodec.fromJson(raw)
            assertNull(code, "$kind failed to parse: $code")
            assertEquals(message, parsed, "$kind round-trip mismatch")
        }
        assertEquals(12, MessageKind.entries.size, "contract pins exactly 12 kinds")
    }

    // ------------------------------------------------- AC9: untrusted input

    @Test
    fun `fuzzed messages are rejected with precise codes and no state corruption`() {
        val s = session()
        val oversized = raw(payload = mapOf("blob" to "x".repeat(100_000)))
        val fixtures = mapOf(
            "" to RejectCode.MALFORMED,
            "{not json" to RejectCode.MALFORMED,
            """{"v":1,"kind":"teleport","id":"f1","from":"phone","to":"desktop","sentAt":1,"expiresAt":9999999999999,"payload":{}}""" to
                RejectCode.UNKNOWN_KIND,
            """{"v":99,"kind":"status","id":"f2","from":"phone","to":"desktop","sentAt":1,"expiresAt":9999999999999,"payload":{}}""" to
                RejectCode.UNSUPPORTED_VERSION,
            """{"v":1,"kind":"status","from":"phone","to":"desktop","sentAt":1,"expiresAt":9999999999999,"payload":{}}""" to
                RejectCode.MALFORMED,
            raw(expiresAt = now - 1) to RejectCode.EXPIRED,
            raw(to = "tablet") to RejectCode.NOT_ADDRESSED_TO_ME,
            raw(from = "stranger") to RejectCode.SENDER_DENIED,
            oversized to RejectCode.PAYLOAD_TOO_LARGE,
        )
        for ((bad, expected) in fixtures) {
            val result = s.receive(bad)
            assertFalse(result.accepted, "fixture accepted: ${bad.take(40)}")
            assertEquals(expected, result.reject, "fixture: ${bad.take(40)}")
        }
        assertEquals(0, s.inbox().size(), "rejects must never reach the mailbox")
        assertEquals(0, s.ledger().delegationStates().size, "rejects must never mutate state")

        // AC9: a valid message still works after the fuzz barrage.
        assertEquals(true, s.receive(raw()).accepted, "session survived the fuzz")
    }

    @Test
    fun `expired and oversized messages are rejected on receive`() {
        val s = session()
        assertEquals(RejectCode.EXPIRED, s.receive(raw(expiresAt = now)).reject)
        val big = raw(payload = mapOf("blob" to "y".repeat(100_000)))
        assertEquals(RejectCode.PAYLOAD_TOO_LARGE, s.receive(big).reject)
        assertEquals(0, s.inbox().size())
    }

    // -------------------------------------------------------- AC10: dup/unavailable/decline/conflict

    @Test
    fun `duplicate ids are processed at most once`() {
        val s = session()
        val message = raw(kind = MessageKind.STATUS, id = "dup-1")
        assertEquals(true, s.receive(message).accepted)
        assertEquals(RejectCode.DUPLICATE, s.receive(message).reject)
        assertEquals(RejectCode.DUPLICATE, s.receive(message).reject)
        assertEquals(1, s.inbox().size(), "one delivery only")
    }

    @Test
    fun `proposing before the handshake is peer unavailable`() {
        val s = session()
        val result = s.sendPropose("del-1", "check notifications")
        assertTrue(result is SendResult.Denied, "no capability yet")
        assertEquals(RejectCode.PEER_UNAVAILABLE, (result as SendResult.Denied).code)
        assertTrue(s.drainOutbound().isEmpty(), "nothing was sent into the void")
    }

    @Test
    fun `decline path ends the delegation cleanly`() {
        val desktop = session()
        val mock = MockPhoneAgent(
            session = session(myId = "phone", peerId = "desktop"),
            autoComplete = false,
            declineNext = true,
        )
        handshake(desktop, mock.session)
        val propose = desktop.sendPropose("del-decline", "walk the dog") as SendResult.Ok
        val replies = mock.react(listOf(propose.raw))
        val accepted = replies.map { desktop.receive(it) }
        assertTrue(accepted.all { it.accepted }, "decline reply must be accepted")
        assertEquals(DelegationState.DECLINED, desktop.ledger().delegation("del-decline")!!.state)
    }

    @Test
    fun `illegal transitions are rejected without mutating the ledger`() {
        val s = session()
        // Sender-side: evidence before accept is refused before it is built.
        val evidence = s.sendEvidence("del-x", null, "too early")
        assertTrue(evidence is SendResult.Denied)
        assertEquals(RejectCode.DELEGATION_CONFLICT, (evidence as SendResult.Denied).code)

        // Receiver-side: accept for an unknown delegation is a conflict.
        val acceptRaw = raw(kind = MessageKind.ACCEPT, delegationId = "del-unknown")
        assertEquals(RejectCode.DELEGATION_CONFLICT, s.receive(acceptRaw).reject)

        // Receiver-side: complete before evidence is an illegal transition.
        val proposeRaw = raw(kind = MessageKind.PROPOSE, delegationId = "del-y", payload = mapOf("task" to "t"))
        assertEquals(true, s.receive(proposeRaw).accepted)
        val earlyComplete = raw(kind = MessageKind.COMPLETE, delegationId = "del-y", payload = mapOf("outcome" to "x"))
        assertEquals(RejectCode.ILLEGAL_TRANSITION, s.receive(earlyComplete).reject)
        assertEquals(DelegationState.PROPOSED, s.ledger().delegation("del-y")!!.state, "state untouched")
    }

    @Test
    fun `mailbox rejects beyond capacity and audits the rejection`() {
        val box = Mailbox(capacity = 2)
        for (i in 0 until 2) {
            val m = AgentMessage(
                v = 1, id = "q-$i", kind = MessageKind.STATUS, correlationId = null,
                delegationId = null, from = "phone", to = "desktop",
                sentAt = now, expiresAt = now + 60_000,
            )
            assertNull(box.enqueue(m, now))
        }
        val overflow = AgentMessage(
            v = 1, id = "q-overflow", kind = MessageKind.STATUS, correlationId = null,
            delegationId = null, from = "phone", to = "desktop",
            sentAt = now, expiresAt = now + 60_000,
        )
        assertEquals(RejectCode.QUEUE_FULL, box.enqueue(overflow, now))
        assertEquals(2, box.size())
        assertTrue(box.audit.any { it.messageId == "q-overflow" && it.code == RejectCode.QUEUE_FULL })
    }

    // ------------------------------------------------------ capability + review

    @Test
    fun `handshake exchanges capability descriptors both ways`() {
        val a = session()
        val b = session(myId = "phone", peerId = "desktop")
        handshake(a, b)
        assertEquals("phone", a.peerCapability!!.agentId)
        assertTrue("delegation" in a.peerCapability!!.features)
        assertEquals("desktop", b.peerCapability!!.agentId)
    }

    @Test
    fun `review flow approves once and conflicts on a second decision`() {
        val desktop = session()
        val mock = MockPhoneAgent(session = session(myId = "phone", peerId = "desktop"))
        handshake(desktop, mock.session)
        val request = desktop.sendReviewRequest("rev-1", "delete temp files") as SendResult.Ok
        val replies = mock.react(listOf(request.raw))
        val result = desktop.receive(replies.single())
        assertTrue(result.accepted, "review decision accepted")
        assertEquals(ReviewState.APPROVED, desktop.ledger().review("rev-1")!!.state)
        // A second decision for the same review is a conflict.
        val second = raw(kind = MessageKind.REVIEW_DECISION, payload = mapOf("reviewId" to "rev-1", "decision" to "reject"))
        assertEquals(RejectCode.REVIEW_CONFLICT, desktop.receive(second).reject)
        assertEquals(ReviewState.APPROVED, desktop.ledger().review("rev-1")!!.state, "conflict must not flip state")
    }

    // ------------------------------------------- AC12: MOCK end-to-end (labeled)

    @Test
    fun `MOCK phone agent completes a delegation end to end with correlation`() {
        // MOCK: in-process phone agent — no device, no transport (AC12-labeled).
        val desktop = session()
        val mock = MockPhoneAgent(session = session(myId = "phone", peerId = "desktop"))
        handshake(desktop, mock.session)

        val propose = desktop.sendPropose("del-1", "check the porch light") as SendResult.Ok
        val replies = mock.react(listOf(propose.raw))
        assertEquals(3, replies.size, "accept + evidence + complete")

        val results = replies.map { desktop.receive(it) }
        assertTrue(results.all { it.accepted }, "all mock replies accepted: $results")

        val delegation = desktop.ledger().delegation("del-1")!!
        assertEquals(DelegationState.COMPLETED, delegation.state)
        assertEquals(
            listOf("PROPOSED", "ACCEPTED", "EVIDENCED", "COMPLETED"),
            delegation.history,
            "evidence-first lifecycle",
        )

        // Correlation: every reply points back at the propose message.
        for (raw in replies) {
            val (msg, _) = MessageCodec.fromJson(raw)
            assertEquals(propose.message.id, msg!!.correlationId, "correlation broken for ${msg.kind}")
            assertEquals("del-1", msg.delegationId)
        }

        // Capability was learned during the handshake.
        assertNotNull(desktop.peerCapability)

        // Audit trail covers both directions (mailbox + session).
        assertTrue(desktop.audit.any { it.event == "SENT" && it.messageId == propose.message.id })
        assertTrue(desktop.audit.count { it.event == "RECEIVED" } >= 3)
        assertTrue(desktop.inbox().audit.size >= 3, "mailbox audited every delivery")
    }

    @Test
    fun `MOCK decline leaves the desktop delegation declined not completed`() {
        val desktop = session()
        val mock = MockPhoneAgent(
            session = CollabSession(myId = "phone", peerId = "desktop", nowMs = { now }),
            autoComplete = false,
            declineNext = true,
        )
        handshake(desktop, mock.session)
        val propose = desktop.sendPropose("del-2", "water plants") as SendResult.Ok
        val replies = mock.react(listOf(propose.raw))
        assertEquals(1, replies.size, "only the decline")
        assertEquals(true, desktop.receive(replies.single()).accepted)
        assertEquals(DelegationState.DECLINED, desktop.ledger().delegation("del-2")!!.state)
        // Terminal: a late complete is refused.
        val late = raw(kind = MessageKind.COMPLETE, delegationId = "del-2", payload = mapOf("outcome" to "x"))
        assertEquals(RejectCode.ILLEGAL_TRANSITION, desktop.receive(late).reject)
    }

    @Test
    fun `session audit records rejects with their codes`() {
        val s = session()
        s.receive("{broken")
        s.receive(raw(from = "stranger"))
        s.receive(raw(id = "ok-1"))
        s.receive(raw(id = "ok-1"))
        val rejected = s.audit.filter { it.event == "REJECTED" }
        assertEquals(3, rejected.size)
        assertEquals(RejectCode.MALFORMED, rejected[0].code)
        assertEquals(RejectCode.SENDER_DENIED, rejected[1].code)
        assertEquals(RejectCode.DUPLICATE, rejected[2].code)
    }
}
