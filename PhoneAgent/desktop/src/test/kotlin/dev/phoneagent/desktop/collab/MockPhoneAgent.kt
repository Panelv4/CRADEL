package dev.phoneagent.desktop.collab

/**
 * **MOCK phone agent — test fixture only.** Implements the agent-messaging
 * v1 contract on the "phone" side of an in-process conversation. NO real
 * device, NO transport, NO phone app is involved or claimed (AC12-labeled;
 * the real phone-side implementation is documented remaining work).
 *
 * Behavior: receives raw envelopes through its own [CollabSession], replies
 * per script (hello→hello_ack is automatic in the session; propose→accept,
 * and with [autoComplete] also evidence+complete as if the phone finished
 * the delegated work).
 */
class MockPhoneAgent(
    val session: CollabSession = CollabSession(myId = "phone", peerId = "desktop"),
    private val autoComplete: Boolean = true,
    private val declineNext: Boolean = false,
) {
    /** Consumes inbound raws, returns every raw the mock wants to send. */
    fun react(inbound: List<String>): List<String> {
        val replies = mutableListOf<String>()
        for (raw in inbound) {
            val result = session.receive(raw)
            if (!result.accepted) continue
            val message = result.message ?: continue
            when (message.kind) {
                MessageKind.PROPOSE -> {
                    val delegationId = message.delegationId ?: continue
                    if (declineNext) {
                        // send* results are queued by the session; drained below.
                        session.sendDecline(
                            delegationId = delegationId,
                            correlationId = message.id,
                            reason = "mock policy: declined by script",
                        )
                    } else {
                        session.sendAccept(
                            delegationId = delegationId,
                            correlationId = message.id,
                        )
                        if (autoComplete) {
                            // Simulated phone-side work finishing immediately.
                            session.sendEvidence(
                                delegationId = delegationId,
                                correlationId = message.id,
                                summary = "MOCK evidence: phone checked the item",
                            )
                            session.sendComplete(
                                delegationId = delegationId,
                                correlationId = message.id,
                                outcome = "MOCK complete: done on simulated phone",
                            )
                        }
                    }
                }

                MessageKind.REVIEW_REQUEST -> {
                    session.sendReviewDecision(
                        reviewId = message.payload["reviewId"] ?: "",
                        decision = "approve",
                        correlationId = message.id,
                        note = "MOCK approval",
                    )
                }

                else -> Unit
            }
        }
        replies += session.drainOutbound()
        return replies.filter { it.isNotBlank() }
    }
}
