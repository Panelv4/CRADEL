package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Autopilot scheduling rules — the pure core of the free-hand idle loop. */
class AutopilotTest {

    @Test
    fun `healthy and failed runs relaunch - always running means always coming back`() {
        assertTrue(Autopilot.shouldRelaunch(RunOutcome.Success("surveyed")))
        assertTrue(Autopilot.shouldRelaunch(RunOutcome.Failed("model unreachable")))
        assertTrue(Autopilot.shouldRelaunch(RunOutcome.TimedOut("10 minutes")))
    }

    @Test
    fun `stopped, aborted and needs-input runs never relaunch`() {
        // The user said no (STOP) or the run needs a human — never start another.
        assertFalse(Autopilot.shouldRelaunch(RunOutcome.StoppedByUser))
        assertFalse(Autopilot.shouldRelaunch(RunOutcome.Aborted("loop guard")))
        assertFalse(Autopilot.shouldRelaunch(RunOutcome.NeedsInput("which network?")))
        assertFalse(Autopilot.shouldRelaunch(null))
    }

    @Test
    fun `quick deaths back off so a dead endpoint cannot spin`() {
        // 8 s run that failed: wait 30 s before trying again…
        assertEquals(
            30_000L,
            Autopilot.relaunchDelayMs(RunOutcome.Failed("connection refused"), 8_000L),
        )
        // …while a healthy long run resumes almost immediately.
        assertEquals(
            3_000L,
            Autopilot.relaunchDelayMs(RunOutcome.Success("done"), 240_000L),
        )
        // A quick SUCCESS is not a failure — no backoff penalty for finishing fast.
        assertEquals(
            3_000L,
            Autopilot.relaunchDelayMs(RunOutcome.Success("done"), 8_000L),
        )
    }

    @Test
    fun `non-relaunchable outcomes report zero delay`() {
        assertEquals(0L, Autopilot.relaunchDelayMs(RunOutcome.StoppedByUser, 60_000L))
        assertEquals(0L, Autopilot.relaunchDelayMs(null, 0L))
    }

    @Test
    fun `notice is one plain line naming the autopilot and the verdict`() {
        val line = Autopilot.notice(RunOutcome.Success("x"), 12)
        assertTrue(line.startsWith("Autopilot survey"))
        assertTrue(line.contains("finished"))
        assertTrue(line.contains("12 steps"))

        val stopped = Autopilot.notice(RunOutcome.StoppedByUser, 3)
        assertTrue(stopped.contains("paused"))

        val failed = Autopilot.notice(RunOutcome.Failed("endpoint down"), 2)
        assertTrue(failed.contains("endpoint down"))
        // Never leaks more than a slice of the error into chat.
        assertTrue(failed.length < 220)
    }
}
