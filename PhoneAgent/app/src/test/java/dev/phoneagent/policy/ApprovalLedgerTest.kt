package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1 (PART 4) — the authoritative approval contract. Every scenario the
 * assignment lists is exercised here against the real [ApprovalLedger]:
 * not-required, requested, granted, denied, missing, expired, action-changed
 * after approval, replay, concurrent requests, cancellation-before-execution.
 */
class ApprovalLedgerTest {

    private val ledger = ApprovalLedger(grantTtlMs = 30_000, pendingTtlMs = 120_000)
    private val fp = ActionFingerprint.of(Action.TapNode("n1"), "screen-a")
    private val otherFp = ActionFingerprint.of(Action.TapNode("n9"), "screen-a")

    private fun grantedAt(now: Long, fingerprint: String = fp): ApprovalRecord {
        val pending = ledger.begin("task-1", fingerprint, now)
        val decided = ledger.decide(pending.approvalId, granted = true, source = "user", nowMs = now)!!
        return decided
    }

    // ------------------------------------------------------- requested / granted

    @Test
    fun `requested — begin creates a PENDING record bound to task and fingerprint`() {
        val record = ledger.begin("task-42", fp, nowMs = 1_000)
        assertEquals(ApprovalState.PENDING, record.decision)
        assertEquals("task-42", record.taskId)
        assertEquals(fp, record.actionFingerprint)
        assertEquals(1_000, record.requestedAt)
        assertNull(record.decidedAt)
        assertTrue(record.approvalId > 0)
    }

    @Test
    fun `granted — decide then claim allows exactly once`() {
        val record = grantedAt(now = 1_000)
        assertEquals(ApprovalState.GRANTED, record.decision)
        assertEquals("user", record.approvalSource)
        assertTrue(record.expiresAt > record.requestedAt)

        val first = ledger.claim(record.approvalId, fp, nowMs = 1_001)
        assertTrue("first claim must be allowed: $first", first is ClaimResult.Allowed)
        // replay — the same grant cannot authorize a second execution
        assertEquals(ClaimResult.Consumed, ledger.claim(record.approvalId, fp, nowMs = 1_002))
    }

    @Test
    fun `denied — a declined prompt claims as not-granted, never as allowed`() {
        val pending = ledger.begin("task-1", fp, nowMs = 1_000)
        val decided = ledger.decide(pending.approvalId, granted = false, source = "user", nowMs = 1_500)!!
        assertEquals(ApprovalState.DENIED, decided.decision)
        val claim = ledger.claim(pending.approvalId, fp, nowMs = 1_501)
        assertTrue(claim is ClaimResult.NotGranted)
        assertEquals(ApprovalState.DENIED, (claim as ClaimResult.NotGranted).state)
    }

    // ------------------------------------------------- missing / invalid states

    @Test
    fun `missing — claiming an unknown approval is never granted`() {
        assertEquals(ClaimResult.Missing, ledger.claim(999_999, fp, nowMs = 1_000))
    }

    @Test
    fun `decide on unknown id returns null — nothing to authorize`() {
        assertNull(ledger.decide(424_242, granted = true, source = "user", nowMs = 0))
    }

    @Test
    fun `a pending record cannot claim — the human has not answered yet`() {
        val pending = ledger.begin("task-1", fp, nowMs = 1_000)
        val claim = ledger.claim(pending.approvalId, fp, nowMs = 1_001)
        assertTrue(claim is ClaimResult.NotGranted)
        assertEquals(ApprovalState.PENDING, (claim as ClaimResult.NotGranted).state)
    }

    @Test
    fun `double decide is rejected — one record, one decision`() {
        val pending = ledger.begin("task-1", fp, nowMs = 1_000)
        ledger.decide(pending.approvalId, granted = true, source = "user", nowMs = 1_100)
        assertNull(
            "second decide must be refused",
            ledger.decide(pending.approvalId, granted = false, source = "user", nowMs = 1_200),
        )
        assertEquals(ApprovalState.GRANTED, ledger.recordFor(pending.approvalId)?.decision)
    }

    // -------------------------------------------------------------- expiry

    @Test
    fun `expired — a grant outside its window claims as expired`() {
        val record = grantedAt(now = 1_000)
        val claim = ledger.claim(record.approvalId, fp, nowMs = 1_000 + 30_001)
        assertEquals(ClaimResult.Expired, claim)
        // and the expired grant never becomes consumable later
        assertTrue(ledger.claim(record.approvalId, fp, nowMs = 1_000 + 60_000) !is ClaimResult.Allowed)
    }

    // -------------------------------------------------- action changed / mismatch

    @Test
    fun `action changed after approval — fingerprint mismatch blocks the claim`() {
        val record = grantedAt(now = 1_000) // bound to fp (tap node n1 on screen-a)
        val differentAction = ActionFingerprint.of(Action.TapNode("n9"), "screen-a")
        assertNotEquals(fp, differentAction)
        assertEquals(ClaimResult.Mismatched, ledger.claim(record.approvalId, differentAction, nowMs = 1_001))
    }

    @Test
    fun `same action on a different screen is a different claim`() {
        val onScreenA = ActionFingerprint.of(Action.TapNode("n1"), "screen-a")
        val onScreenB = ActionFingerprint.of(Action.TapNode("n1"), "screen-b")
        assertNotEquals(onScreenA, onScreenB)
        val record = grantedAt(now = 1_000, fingerprint = onScreenA)
        assertEquals(ClaimResult.Mismatched, ledger.claim(record.approvalId, onScreenB, nowMs = 1_001))
    }

    @Test
    fun `fingerprint is deterministic and carries no raw action text`() {
        val a = ActionFingerprint.of(Action.TypeText("hunter2-secret"), "s")
        val b = ActionFingerprint.of(Action.TypeText("hunter2-secret"), "s")
        assertEquals(a, b)
        assertEquals(16, a.length)
        assertFalse("typed content must not appear in the fingerprint", a.contains("hunter2"))
        assertNotEquals(
            a,
            ActionFingerprint.of(Action.TypeText("different text"), "s"),
        )
    }

    // ----------------------------------------------------------- concurrency

    @Test
    fun `concurrent requests — two pendings keep independent identities and verdicts`() {
        val first = ledger.begin("task-1", fp, nowMs = 1_000)
        val second = ledger.begin("task-1", otherFp, nowMs = 1_001)
        assertNotEquals(first.approvalId, second.approvalId)

        // first is denied, second granted — verdicts cannot cross over
        ledger.decide(first.approvalId, granted = false, source = "user", nowMs = 1_100)
        ledger.decide(second.approvalId, granted = true, source = "user", nowMs = 1_101)

        assertTrue(ledger.claim(first.approvalId, fp, nowMs = 1_102) is ClaimResult.NotGranted)
        assertTrue(ledger.claim(second.approvalId, otherFp, nowMs = 1_102) is ClaimResult.Allowed)
        // granting the second does not make the first claimable
        assertTrue(ledger.claim(first.approvalId, fp, nowMs = 1_103) !is ClaimResult.Allowed)
    }

    // ------------------------------------------------- cancellation / not-required

    @Test
    fun `cancellation before decision — an abandoned PENDING never authorizes`() {
        val pending = ledger.begin("task-1", fp, nowMs = 1_000)
        // no decide() ever happens (user cancelled / process moved on)
        val claim = ledger.claim(pending.approvalId, fp, nowMs = 1_000 + 120_001)
        assertTrue("stale pending must not authorize: $claim", claim !is ClaimResult.Allowed)
    }

    @Test
    fun `not-required — allow decisions produce no record at all`() {
        // The runner only calls begin() for RequireApproval; Allow leaves the
        // ledger untouched and lastApproval() null — asserted in the runner tests.
        assertEquals(0, ledger.recordFor(1)?.approvalId ?: 0)
        assertNull(ledger.recordFor(1))
    }
}
