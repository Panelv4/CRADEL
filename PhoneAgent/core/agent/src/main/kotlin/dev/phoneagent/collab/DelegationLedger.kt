package dev.phoneagent.collab

/**
 * The delegation + review state machines (§9): propose → accept/decline →
 * evidence → complete, plus cancel and the review pair. Illegal transitions
 * are REJECTED without mutating state — that is the AC10 conflict story.
 *
 * Not thread-safe: one ledger per session.
 */
class DelegationLedger {

    data class Delegation(
        val id: String,
        val task: String,
        val state: DelegationState,
        val updatedAtMs: Long,
        val history: List<String>,
    )

    data class Review(
        val id: String,
        val subject: String,
        val state: ReviewState,
        val updatedAtMs: Long,
    )

    private val delegations = LinkedHashMap<String, Delegation>()
    private val reviews = LinkedHashMap<String, Review>()

    fun delegation(id: String): Delegation? = delegations[id]

    fun review(id: String): Review? = reviews[id]

    fun delegationStates(): Map<String, DelegationState> =
        delegations.mapValues { it.value.state }

    /** Rehydrate after a crash so reconnect replay cannot reopen a finished task. */
    fun seedDelegation(delegation: Delegation) {
        delegations[delegation.id] = delegation
    }

    fun seedReview(review: Review) {
        reviews[review.id] = review
    }

    /**
     * Applies [message] to the machines. Returns the transition note on
     * success, or the reject code with state untouched.
     */
    fun apply(message: AgentMessage, nowMs: Long): Pair<String?, RejectCode?> {
        val delegationId = message.delegationId
        return when (message.kind) {
            MessageKind.PROPOSE -> {
                if (delegationId.isNullOrBlank()) {
                    null to RejectCode.MALFORMED
                } else if (delegations.containsKey(delegationId)) {
                    null to RejectCode.DELEGATION_CONFLICT
                } else {
                    val task = message.payload["task"] ?: ""
                    delegations[delegationId] = Delegation(
                        id = delegationId,
                        task = task,
                        state = DelegationState.PROPOSED,
                        updatedAtMs = nowMs,
                        history = listOf("PROPOSED"),
                    )
                    "$delegationId: <new> -> PROPOSED" to null
                }
            }

            MessageKind.ACCEPT -> transition(delegationId, nowMs, setOf(DelegationState.PROPOSED), DelegationState.ACCEPTED)
            MessageKind.DECLINE -> transition(delegationId, nowMs, setOf(DelegationState.PROPOSED), DelegationState.DECLINED)
            MessageKind.EVIDENCE -> transition(delegationId, nowMs, setOf(DelegationState.ACCEPTED), DelegationState.EVIDENCED)
            // Evidence-first: complete is legal ONLY from EVIDENCED.
            MessageKind.COMPLETE -> transition(delegationId, nowMs, setOf(DelegationState.EVIDENCED), DelegationState.COMPLETED)
            MessageKind.CANCEL -> transition(
                delegationId, nowMs,
                setOf(DelegationState.PROPOSED, DelegationState.ACCEPTED),
                DelegationState.CANCELLED,
            )

            MessageKind.REVIEW_REQUEST -> {
                val reviewId = message.payload["reviewId"]
                if (reviewId.isNullOrBlank()) {
                    null to RejectCode.MALFORMED
                } else if (reviews.containsKey(reviewId)) {
                    null to RejectCode.REVIEW_CONFLICT
                } else {
                    reviews[reviewId] = Review(
                        id = reviewId,
                        subject = message.payload["subject"] ?: "",
                        state = ReviewState.REQUESTED,
                        updatedAtMs = nowMs,
                    )
                    "review $reviewId: <new> -> REQUESTED" to null
                }
            }

            MessageKind.REVIEW_DECISION -> {
                val reviewId = message.payload["reviewId"]
                val review = reviewId?.let { reviews[it] }
                when {
                    reviewId.isNullOrBlank() -> null to RejectCode.MALFORMED
                    review == null -> null to RejectCode.REVIEW_CONFLICT
                    review.state != ReviewState.REQUESTED ->
                        null to RejectCode.REVIEW_CONFLICT
                    else -> {
                        val target = when (message.payload["decision"]) {
                            "approve" -> ReviewState.APPROVED
                            "reject" -> ReviewState.REJECTED
                            else -> return null to RejectCode.MALFORMED
                        }
                        reviews[reviewId] = review.copy(state = target, updatedAtMs = nowMs)
                        "review $reviewId: REQUESTED -> ${target.name}" to null
                    }
                }
            }

            // Handshake/status/error never mutate the machines.
            MessageKind.HELLO, MessageKind.HELLO_ACK, MessageKind.STATUS,
            MessageKind.ERROR,
            -> "no state change" to null
        }
    }

    private fun transition(
        delegationId: String?,
        nowMs: Long,
        from: Set<DelegationState>,
        to: DelegationState,
    ): Pair<String?, RejectCode?> {
        if (delegationId.isNullOrBlank()) return null to RejectCode.MALFORMED
        val current = delegations[delegationId] ?: return null to RejectCode.DELEGATION_CONFLICT
        if (current.state !in from) return null to RejectCode.ILLEGAL_TRANSITION
        delegations[delegationId] = current.copy(
            state = to,
            updatedAtMs = nowMs,
            history = current.history + to.name,
        )
        return "$delegationId: ${current.state.name} -> ${to.name}" to null
    }
}
