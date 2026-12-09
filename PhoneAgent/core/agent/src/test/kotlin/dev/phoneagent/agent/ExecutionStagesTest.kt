package dev.phoneagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * P6 — the execution-verification stage contract: executed ⊇ settled ⊇ verified.
 * All eight flag combinations are decided here; impossible ones are named by
 * [stageViolation] and pulled back to the truthful lesser stage by
 * [enforceStages] (the audit may never claim more than was proven).
 */
class ExecutionStagesTest {

    private fun step(exec: Boolean, settled: Boolean, verified: Boolean) = StepRecord(
        index = 0,
        atMillis = 0L,
        screenHash = "h",
        packageName = "pkg",
        thought = null,
        actionName = "tap",
        actionDetail = "tap_node n1",
        result = "ok",
        screenChanged = false,
        executionStarted = exec,
        settled = settled,
        verified = verified
    )

    @Test
    fun `the four legal stage combinations pass untouched`() {
        val legal = listOf(
            Triple(false, false, false), // dry-run / never executed
            Triple(true, false, false),  // executed, verification never obtained
            Triple(true, true, false),   // executed + settled, no visible effect
            Triple(true, true, true)     // fully verified
        )
        for ((exec, settled, verified) in legal) {
            val r = step(exec, settled, verified)
            assertNull("($exec,$settled,$verified) must be legal", r.stageViolation())
            assertEquals(r, r.enforceStages())
        }
    }

    @Test
    fun `the four impossible stage combinations are named`() {
        val illegal = listOf(
            Triple(false, false, true), // verified without anything running
            Triple(false, true, false), // settled without execution
            Triple(false, true, true),  // settled+verified without execution
            Triple(true, false, true)   // verified without a post-action observation
        )
        for ((exec, settled, verified) in illegal) {
            val r = step(exec, settled, verified)
            assertNotNull("($exec,$settled,$verified) must violate", r.stageViolation())
        }
    }

    @Test
    fun `enforce pulls flags back to the truthful lesser stage`() {
        assertEquals(step(false, false, false), step(false, true, true).enforceStages())
        assertEquals(step(false, false, false), step(false, true, false).enforceStages())
        assertEquals(step(false, false, false), step(false, false, true).enforceStages())
        assertEquals(step(true, false, false), step(true, false, true).enforceStages())
        // executionStarted itself is never rewritten — only the proof flags are.
        assertEquals(true, step(true, false, true).enforceStages().executionStarted)
    }

    @Test
    fun `enforce is idempotent`() {
        val once = step(false, true, true).enforceStages()
        assertEquals(once, once.enforceStages())
        assertEquals(null, once.stageViolation())
    }
}
