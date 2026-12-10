package dev.phoneagent.desktop.collab

/**
 * Bounded, idempotent inbox with an audit trail.
 *
 *  - capacity-bounded: an enqueue beyond capacity is REJECTED and audited —
 *    no silent loss (AC10 "unavailable" is visible, not hidden);
 *  - idempotent: a message id already accepted is rejected as DUPLICATE and
 *    never delivered twice;
 *  - expired messages are purged/audited, never delivered.
 */
class Mailbox(
    private val capacity: Int = 100,
) {
    private val items = ArrayDeque<AgentMessage>()

    /** Every enqueue attempt, accepted or not. */
    val audit = mutableListOf<MailboxAuditEntry>()

    fun size(): Int = items.size

    fun isEmpty(): Boolean = items.isEmpty()

    /** True when this id was already ACCEPTED (delivered or sent). */
    fun wasAccepted(id: String): Boolean = acceptedIds.contains(id)

    private val acceptedIds = LinkedHashSet<String>()

    fun enqueue(message: AgentMessage, nowMs: Long): RejectCode? {
        if (message.id in acceptedIds) {
            audit += MailboxAuditEntry(nowMs, message.id, RejectCode.DUPLICATE)
            return RejectCode.DUPLICATE
        }
        if (nowMs >= message.expiresAt) {
            audit += MailboxAuditEntry(nowMs, message.id, RejectCode.EXPIRED)
            return RejectCode.EXPIRED
        }
        if (items.size >= capacity) {
            audit += MailboxAuditEntry(nowMs, message.id, RejectCode.QUEUE_FULL)
            return RejectCode.QUEUE_FULL
        }
        items.addLast(message)
        acceptedIds.add(message.id)
        // Keep the dedup set bounded alongside the queue.
        while (acceptedIds.size > capacity * 4) {
            acceptedIds.remove(acceptedIds.first())
        }
        audit += MailboxAuditEntry(nowMs, message.id, null)
        return null
    }

    /** Removes and returns everything currently queued. */
    fun drain(): List<AgentMessage> {
        val all = items.toList()
        items.clear()
        return all
    }

    fun peek(): List<AgentMessage> = items.toList()
}

data class MailboxAuditEntry(
    val atMs: Long,
    val messageId: String,
    /** null = accepted; otherwise the reject code. */
    val code: RejectCode?,
)
