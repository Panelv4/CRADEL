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

    // ------------------------------------------------------------ P3 additions

    @Test
    fun `oscillation across two screens escalates recover then abort (P3)`() {
        val guard = LoopGuard(abortThreshold = 3)
        val screens = listOf("a", "b", "a", "b", "a", "b", "a", "b")
        val verdicts = screens.mapIndexed { i, s ->
            // AgentLoop clears the per-screen ladder after every changed screen;
            // oscillation history must survive that to be useful.
            if (i > 0) guard.onScreenChanged()
            guard.record(s, "press:back")
        }
        for (v in verdicts.subList(0, 5)) {
            assertTrue("expected Proceed, got $v", v is LoopGuard.Verdict.Proceed)
        }
        val sixth = verdicts[5]
        assertTrue("expected Recover, got $sixth", sixth is LoopGuard.Verdict.Recover)
        assertEquals(2, (sixth as LoopGuard.Verdict.Recover).tier)
        val seventh = verdicts[6]
        assertTrue("expected Recover, got $seventh", seventh is LoopGuard.Verdict.Recover)
        assertEquals(3, (seventh as LoopGuard.Verdict.Recover).tier)
        val eighth = verdicts[7]
        assertTrue("expected Abort, got $eighth", eighth is LoopGuard.Verdict.Abort)
    }

    @Test
    fun `three-cycle screens are detected (P3)`() {
        val guard = LoopGuard(abortThreshold = 3)
        val seq = listOf("x", "y", "z", "x", "y", "z", "x", "y", "z")
        var last: LoopGuard.Verdict = LoopGuard.Verdict.Proceed()
        seq.forEachIndexed { i, s ->
            if (i > 0) guard.onScreenChanged()
            last = guard.record(s, "swipe:screen:up:1")
        }
        assertTrue("expected Recover, got $last", last is LoopGuard.Verdict.Recover)
        assertEquals(2, (last as LoopGuard.Verdict.Recover).tier)
    }

    @Test
    fun `distinct screens never count as oscillation (P3)`() {
        val guard = LoopGuard(abortThreshold = 3)
        var last: LoopGuard.Verdict = LoopGuard.Verdict.Proceed()
        (1..12).forEach { i ->
            if (i > 1) guard.onScreenChanged()
            last = guard.record("screen$i", "tap_node:n$i")
        }
        assertTrue("expected Proceed, got $last", last is LoopGuard.Verdict.Proceed)
    }

    @Test
    fun `one screen repeating forever is not misread as oscillation (P3)`() {
        // Degenerate periods (all-same) belong to the per-screen ladder, not the
        // cross-screen detector — different actions keep that ladder quiet here.
        val guard = LoopGuard(abortThreshold = 3)
        (1..9).forEach { i ->
            guard.record("s1", "tap_node:n$i")
            assertTrue(guard.record("s1", "scroll:screen:down:$i") is LoopGuard.Verdict.Proceed)
        }
    }

    @Test
    fun `reset forgets oscillation history (P3)`() {
        val guard = LoopGuard(abortThreshold = 3)
        listOf("a", "b", "a", "b", "a", "b").forEachIndexed { i, s ->
            if (i > 0) guard.onScreenChanged()
            guard.record(s, "press:back")
        } // first detection happened here (Recover tier 2)
        guard.reset()
        // A fresh episode must climb from the start: six alternating screens give
        // exactly the FIRST detection again — not tier 3 or Abort.
        var last: LoopGuard.Verdict = LoopGuard.Verdict.Proceed()
        listOf("a", "b", "a", "b", "a", "b").forEachIndexed { i, s ->
            if (i > 0) guard.onScreenChanged()
            last = guard.record(s, "press:back")
        }
        assertTrue("expected Recover, got $last", last is LoopGuard.Verdict.Recover)
        assertEquals(2, (last as LoopGuard.Verdict.Recover).tier)
    }
}
