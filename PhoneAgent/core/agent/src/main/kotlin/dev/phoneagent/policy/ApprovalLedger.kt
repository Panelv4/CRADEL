package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.signature
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * P1 remediation — the single authoritative approval layer (assignment PART 4).
 *
 * Why this exists: the previous pipeline answered only "did a human tap Approve?"
 * as a bare Boolean, with no record of WHICH action was approved. The audit then
 * showed `policy=approval:granted, approval=null` (granted never logged) and the
 * broker completed whichever request happened to be current when a response
 * arrived (cross-request hazard). This ledger fixes both:
 *
 *  - every request becomes an [ApprovalRecord] bound to an [ActionFingerprint]
 *    (action signature + screen hash) — an approval for one action can never
 *    authorize a different one;
 *  - grants are single-use ([ClaimResult.Consumed] on replay) and time-boxed
 *    ([ApprovalRecord.expiresAt]);
 *  - a missing / pending / denied / expired / mismatched approval is NEVER
 *    interpreted as granted — claim() says exactly why not.
 *
 * Risk classification stays with [PolicyEngine] (deterministic + observation
 * context); nothing in this file lets an LLM label influence authorization (R9).
 */
enum class ApprovalState {
    /** No approval needed — the policy decision was Allow. */
    NOT_REQUIRED,
    /** Policy demands a human decision; no record exists yet. */
    REQUIRED,
    /** A request is open, waiting for the human. */
    PENDING,
    /** The human approved THIS fingerprint; usable exactly once until [ApprovalRecord.expiresAt]. */
    GRANTED,
    /** The human said no (or the prompt timed out — default deny). */
    DENIED,
    /** A grant existed but its validity window passed. */
    EXPIRED,
    /** The record is unusable (unknown id, wrong fingerprint, already consumed, bad transition). */
    INVALID,
}

/**
 * Immutable evidence of one approval decision. Persistable as-is: the fingerprint
 * is a hash — no action text (e.g. typed content) is stored (R10).
 */
data class ApprovalRecord(
    val approvalId: Long,
    val taskId: String,
    val actionFingerprint: String,
    val requestedAt: Long,
    val decidedAt: Long?,
    val decision: ApprovalState,
    val approvalSource: String,
    val expiresAt: Long,
)

/**
 * Deterministic binding between an approval and the exact action+screen it covers.
 * Built from [dev.phoneagent.agent.Action.signature] (normalized parameters) plus
 * the observation hash, so the same tap on a DIFFERENT screen is a different claim.
 */
object ActionFingerprint {
    fun of(action: Action, screenHash: String): String {
        val canonical = action.signature() + " " + screenHash
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }
}

sealed interface ClaimResult {
    data class Allowed(val record: ApprovalRecord) : ClaimResult
    data object Missing : ClaimResult
    data object Mismatched : ClaimResult
    data object Expired : ClaimResult
    data object Consumed : ClaimResult
    data class NotGranted(val state: ApprovalState) : ClaimResult

    val label: String
        get() = when (this) {
            is Allowed -> "allowed"
            Missing -> "missing"
            Mismatched -> "mismatched"
            Expired -> "expired"
            Consumed -> "already-consumed"
            is NotGranted -> "not-granted:${state.name.lowercase()}"
        }
}

/**
 * The enforcement seam: begin → decide → claim, in that order, around the human
 * prompt. [dev.phoneagent.service.GuardedActionRunner] calls these; tests inject
 * fakes to prove each rejection path blocks execution.
 */
interface ApprovalAuthority {
    fun begin(taskId: String, fingerprint: String, nowMs: Long): ApprovalRecord
    fun decide(approvalId: Long, granted: Boolean, source: String, nowMs: Long): ApprovalRecord?
    fun claim(approvalId: Long, fingerprint: String, nowMs: Long): ClaimResult
}

/**
 * In-memory authoritative store. Single process = the app process; nothing here
 * is persisted (an approval dies with the process — default-deny by construction).
 * Bounded: terminal records beyond [maxRetained] are pruned oldest-first so a
 * long session cannot grow without limit.
 */
class ApprovalLedger(
    private val grantTtlMs: Long = GRANT_TTL_MS,
    private val pendingTtlMs: Long = PENDING_TTL_MS,
    private val maxRetained: Int = 64,
) : ApprovalAuthority {

    private val nextId = AtomicLong(1)
    private val records = ConcurrentHashMap<Long, ApprovalRecord>()
    private val consumed = ConcurrentHashMap.newKeySet<Long>()

    override fun begin(taskId: String, fingerprint: String, nowMs: Long): ApprovalRecord {
        pruneIfNeeded(nowMs)
        val record = ApprovalRecord(
            approvalId = nextId.getAndIncrement(),
            taskId = taskId,
            actionFingerprint = fingerprint,
            requestedAt = nowMs,
            decidedAt = null,
            decision = ApprovalState.PENDING,
            approvalSource = "",
            expiresAt = nowMs + pendingTtlMs,
        )
        records[record.approvalId] = record
        return record
    }

    override fun decide(approvalId: Long, granted: Boolean, source: String, nowMs: Long): ApprovalRecord? {
        val current = records[approvalId] ?: return null
        // Only a PENDING record may be decided — no re-deciding, no deciding a grant.
        if (current.decision != ApprovalState.PENDING) return null
        val decided = if (granted) {
            current.copy(
                decidedAt = nowMs,
                decision = ApprovalState.GRANTED,
                approvalSource = source,
                expiresAt = nowMs + grantTtlMs,
            )
        } else {
            current.copy(
                decidedAt = nowMs,
                decision = ApprovalState.DENIED,
                approvalSource = source,
                expiresAt = nowMs,
            )
        }
        records[approvalId] = decided
        return decided
    }

    override fun claim(approvalId: Long, fingerprint: String, nowMs: Long): ClaimResult {
        val record = records[approvalId] ?: return ClaimResult.Missing
        if (consumed.contains(approvalId)) return ClaimResult.Consumed
        return when (record.decision) {
            ApprovalState.PENDING -> ClaimResult.NotGranted(ApprovalState.PENDING)
            ApprovalState.DENIED -> ClaimResult.NotGranted(ApprovalState.DENIED)
            ApprovalState.EXPIRED -> ClaimResult.NotGranted(ApprovalState.EXPIRED)
            ApprovalState.INVALID -> ClaimResult.NotGranted(ApprovalState.INVALID)
            ApprovalState.NOT_REQUIRED, ApprovalState.REQUIRED ->
                ClaimResult.NotGranted(ApprovalState.INVALID)
            ApprovalState.GRANTED -> {
                if (record.actionFingerprint != fingerprint) return ClaimResult.Mismatched
                if (nowMs > record.expiresAt) return ClaimResult.Expired
                consumed.add(approvalId)
                ClaimResult.Allowed(record)
            }
        }
    }

    /** Test/introspection hook — the record exactly as stored. */
    fun recordFor(approvalId: Long): ApprovalRecord? = records[approvalId]

    private fun pruneIfNeeded(nowMs: Long) {
        // Drop terminal records past their retention horizon first.
        records.entries.removeAll { (id, rec) ->
            rec.decision != ApprovalState.PENDING &&
                rec.decidedAt != null &&
                nowMs - rec.decidedAt!! > TERMINAL_RETENTION_MS &&
                records.remove(id, rec)
        }
        // Still over budget: evict oldest terminal records (pending always survives).
        if (records.size >= maxRetained) {
            val overflow = records.size - maxRetained + 1
            records.entries
                .filter { it.value.decision != ApprovalState.PENDING }
                .sortedBy { it.value.requestedAt }
                .take(overflow)
                .forEach { records.remove(it.key, it.value) }
        }
    }

    companion object {
        /** A grant is claimed immediately in the current pipeline; TTL guards replays. */
        const val GRANT_TTL_MS: Long = 30_000
        /** Mirrors ApprovalBroker's 120 s prompt timeout (default deny after). */
        const val PENDING_TTL_MS: Long = 120_000
        const val TERMINAL_RETENTION_MS: Long = 10 * 60_000
    }
}
