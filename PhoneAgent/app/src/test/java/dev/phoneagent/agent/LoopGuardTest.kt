package dev.phoneagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopGuardTest {

    @Test
    fun `ladder escalates warn then recover tiers then abort safety net`() {
        val guard = LoopGuard(abortThreshold = 3)
        assertTrue(guard.record("screen1", "tap_node:n4") is LoopGuard.Verdict.Proceed)

        val second = guard.record("screen1", "tap_node:n4")
        assertTrue(second is LoopGuard.Verdict.Proceed)
        assertTrue((second as LoopGuard.Verdict.Proceed).warning != null)

        val third = guard.record("screen1", "tap_node:n4")
        assertTrue("expected Recover, got $third", third is LoopGuard.Verdict.Recover)
        assertEquals(1, (third as LoopGuard.Verdict.Recover).tier)

        val fourth = guard.record("screen1", "tap_node:n4")
        assertTrue(fourth is LoopGuard.Verdict.Recover)
        assertEquals(2, (fourth as LoopGuard.Verdict.Recover).tier)

        val fifth = guard.record("screen1", "tap_node:n4")
        assertTrue(fifth is LoopGuard.Verdict.Recover)
        assertEquals(3, (fifth as LoopGuard.Verdict.Recover).tier)

        // Safety net for callers that ignore Recover: the ladder can never loop forever.
        val sixth = guard.record("screen1", "tap_node:n4")
        assertTrue("expected Abort, got $sixth", sixth is LoopGuard.Verdict.Abort)
    }

    @Test
    fun `same action on a different screen is legitimate`() {
        val guard = LoopGuard(abortThreshold = 3)
        guard.record("screen1", "tap_node:n4")
        guard.record("screen1", "tap_node:n4")
        val verdict = guard.record("screen2", "tap_node:n4")
        assertTrue(verdict is LoopGuard.Verdict.Proceed)
        assertEquals(null, (verdict as LoopGuard.Verdict.Proceed).warning)
    }

    @Test
    fun `different actions on the same screen do not trip the guard`() {
        val guard = LoopGuard(abortThreshold = 3)
        guard.record("s", "tap_node:n1")
        guard.record("s", "scroll:screen:down:1")
        guard.record("s", "press:back")
        assertTrue(guard.record("s", "tap_node:n2") is LoopGuard.Verdict.Proceed)
    }

    @Test
    fun `screen change clears history`() {
        val guard = LoopGuard(abortThreshold = 3)
        guard.record("s", "a")
        guard.record("s", "a")
        guard.onScreenChanged()
        assertEquals(0, guard.attemptCount("s", "a"))
        assertTrue(guard.record("s", "a") is LoopGuard.Verdict.Proceed)
    }

    @Test
    fun `reset forgets everything`() {
        val guard = LoopGuard(abortThreshold = 2)
        guard.record("s", "x")
        guard.reset()
        assertEquals(0, guard.attemptCount("s", "x"))
    }
}
