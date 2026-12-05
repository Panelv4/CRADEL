package dev.phoneagent.data

import dev.phoneagent.agent.RunStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3-1 — the persistence contract (G5/G6/R5): records round-trip, malformed input is
 * fail-safe, and the INTERRUPTED/RESUME transitions are exhaustive over every status.
 */
class RunStateStoreTest {

    private fun run(
        status: RunStatus,
        task: String = "Open Settings",
        resumeCount: Int = 0,
        endedAt: Long? = null,
    ) = PersistedRun(
        taskId = "t1",
        task = task,
        status = status.name,
        startedAtMs = 1_000L,
        updatedAtMs = 2_000L,
        step = 3,
        providerId = "default",
        lastError = null,
        resumeCount = resumeCount,
        endedAtMs = endedAt,
    )

    // ------------------------------------------------------------------ codec

    @Test
    fun `record round-trips through the codec`() {
        val original = run(RunStatus.RUNNING, task = "Send a message", resumeCount = 1)
        val decoded = RunStateCodec.decode(RunStateCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun `malformed and blank input decode to null — never throw`() {
        assertNull(RunStateCodec.decode(null))
        assertNull(RunStateCodec.decode(""))
        assertNull(RunStateCodec.decode("{not json"))
        assertNull(RunStateCodec.decode("[1,2,3]"))
    }

    @Test
    fun `unknown future status name survives decode but parses to null status`() {
        // forward compatibility: a record written by a newer build must not crash ours
        val raw = """{"taskId":"t","task":"x","status":"SOMETHING_NEW","startedAtMs":1,"updatedAtMs":2}"""
        val decoded = RunStateCodec.decode(raw)
        assertNotNull("record itself must decode", decoded)
        assertNull(RunTransitions.statusOf(decoded!!))
        assertFalse("unknown status is not active", RunTransitions.isActive(decoded))
        assertFalse("unknown status cannot resume", RunTransitions.canResume(decoded))
    }

    // ------------------------------------------------- interruptIfActive (D21)

    @Test
    fun `interrupt matrix — exactly the five active statuses flip to INTERRUPTED`() {
        var flipped = 0
        for (status in RunStatus.entries) {
            val result = RunTransitions.interruptIfActive(run(status), nowMs = 9_999L)
            if (status in RunTransitions.ACTIVE_STATUSES) {
                assertEquals(RunStatus.INTERRUPTED.name, result.status)
                assertEquals(9_999L, result.endedAtMs)
                flipped++
            } else {
                assertEquals(
                    "terminal/unknown status must pass through untouched: $status",
                    status.name,
                    result.status,
                )
                assertEquals("endedAt must not be set: $status", run(status).endedAtMs, result.endedAtMs)
            }
        }
        assertEquals("exactly the active set flips", RunTransitions.ACTIVE_STATUSES.size, flipped)
        assertEquals(5, flipped)
    }

    @Test
    fun `active set stays in sync with RunSnapshot isActive`() {
        // Real guard: for EVERY status, RunTransitions must agree with the live snapshot's
        // own isActive — if RunSnapshot gains a live status, stale detection must too.
        for (status in RunStatus.entries) {
            val live = dev.phoneagent.agent.RunSnapshot(status = status).isActive
            assertEquals(
                "ACTIVE_STATUSES disagrees with RunSnapshot.isActive for $status",
                live,
                status in RunTransitions.ACTIVE_STATUSES,
            )
        }
    }

    // ------------------------------------------------------- resume (D20/D22)

    @Test
    fun `only INTERRUPTED records are resumable`() {
        for (status in RunStatus.entries) {
            val expected = status == RunStatus.INTERRUPTED
            assertEquals(
                "canResume($status)",
                expected,
                RunTransitions.canResume(run(status)),
            )
        }
    }

    @Test
    fun `resume re-issues the task from step 0 and counts the attempt`() {
        val interrupted = run(RunStatus.INTERRUPTED, resumeCount = 1, endedAt = 5_000L)
        val resumed = RunTransitions.forResume(interrupted, nowMs = 7_000L)
        assertEquals(RunStatus.RUNNING.name, resumed.status)
        assertEquals(interrupted.task, resumed.task)
        assertEquals(0, resumed.step)
        assertEquals(7_000L, resumed.startedAtMs)
        assertEquals(2, resumed.resumeCount)
        assertNull("active run has no end time", resumed.endedAtMs)
        assertTrue(RunTransitions.isActive(resumed))
        assertFalse("an active run is not immediately re-resumable", RunTransitions.canResume(resumed))
    }

    @Test
    fun `an interrupted record keeps the original task text for resume`() {
        val interrupted = run(RunStatus.INTERRUPTED, task = "Open WiFi settings")
        assertEquals("Open WiFi settings", RunTransitions.forResume(interrupted, 1L).task)
    }

    // ------------------------------------------------- updateFromSnapshot (P3-2)

    @Test
    fun `snapshot with no relevant change returns null — no write per frame`() {
        val base = run(RunStatus.RUNNING)
        assertNull(
            RunTransitions.updateFromSnapshot(
                base, RunStatus.RUNNING, step = 3, lastError = null, nowMs = 4_000L,
            )
        )
    }

    @Test
    fun `step advance is persisted`() {
        val base = run(RunStatus.RUNNING)
        val next = RunTransitions.updateFromSnapshot(
            base, RunStatus.RUNNING, step = 4, lastError = null, nowMs = 4_000L,
        )
        assertNotNull(next)
        assertEquals(4, next!!.step)
        assertEquals(4_000L, next.updatedAtMs)
        assertEquals(RunStatus.RUNNING.name, next.status)
        assertNull(next.endedAtMs)
    }

    @Test
    fun `first terminal transition stamps endedAt`() {
        val base = run(RunStatus.ACTING)
        val next = RunTransitions.updateFromSnapshot(
            base, RunStatus.DONE, step = 5, lastError = null, nowMs = 9_000L,
        )
        assertNotNull(next)
        assertEquals(RunStatus.DONE.name, next!!.status)
        assertEquals(9_000L, next.endedAtMs)
    }

    @Test
    fun `re-delivered terminal snapshot does not rewrite`() {
        val base = run(RunStatus.DONE, endedAt = 9_000L)
        assertNull(
            RunTransitions.updateFromSnapshot(
                base, RunStatus.DONE, step = 3, lastError = null, nowMs = 10_000L,
            )
        )
    }

    @Test
    fun `lastError changes are persisted`() {
        val base = run(RunStatus.RUNNING)
        val next = RunTransitions.updateFromSnapshot(
            base, RunStatus.FAILED, step = 3, lastError = "endpoint died", nowMs = 6_000L,
        )
        assertNotNull(next)
        assertEquals("endpoint died", next!!.lastError)
        assertEquals(RunStatus.FAILED.name, next.status)
        assertEquals(6_000L, next.endedAtMs)
    }

    // ------------------------------------- P3-3: hardened resume + lifecycle chain

    @Test
    fun `forResume is a no-op for every non-INTERRUPTED status`() {
        for (status in RunStatus.entries) {
            if (status == RunStatus.INTERRUPTED) continue
            val original = run(status, resumeCount = 2, endedAt = 1L)
            assertEquals(
                "forResume($status) must not change the record",
                original,
                RunTransitions.forResume(original, nowMs = 99L),
            )
        }
    }

    @Test
    fun `resumeCount survives snapshot updates after a resume`() {
        val resumed = RunTransitions.forResume(run(RunStatus.INTERRUPTED, resumeCount = 1), 5_000L)
        val next = RunTransitions.updateFromSnapshot(
            resumed, RunStatus.RUNNING, step = 1, lastError = null, nowMs = 6_000L,
        )
        assertNotNull(next)
        assertEquals(2, next!!.resumeCount)
        assertEquals(RunStatus.RUNNING.name, next.status)
    }

    @Test
    fun `full lifecycle — live run, process death, resume, terminal, no resurrection`() {
        var record = run(RunStatus.RUNNING)
        // live updates
        record = RunTransitions.updateFromSnapshot(record, RunStatus.AWAITING_MODEL, 1, null, 3_000L)!!
        // process death → sticky restart detection
        record = RunTransitions.interruptIfActive(record, 4_000L)
        assertEquals(RunStatus.INTERRUPTED.name, record.status)
        assertTrue(RunTransitions.canResume(record))
        // user taps Resume
        record = RunTransitions.forResume(record, 5_000L)
        assertEquals(1, record.resumeCount)
        assertEquals(0, record.step)
        assertTrue(RunTransitions.isActive(record))
        // run finishes
        record = RunTransitions.updateFromSnapshot(record, RunStatus.DONE, 7, null, 8_000L)!!
        assertEquals(RunStatus.DONE.name, record.status)
        assertNotNull(record.endedAtMs)
        // a later sticky restart must NOT resurrect or re-offer resume
        assertFalse(RunTransitions.isActive(record))
        assertFalse(RunTransitions.canResume(record))
        assertEquals(record, RunTransitions.interruptIfActive(record, 9_000L))
        assertEquals(record, RunTransitions.forResume(record, 9_000L))
    }
}
