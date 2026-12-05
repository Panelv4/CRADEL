package dev.phoneagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P5-1 — D23 (nearest-rank policy), D24 (ETA is a projection with null paths),
 * D25 (samples come only from recorded step data).
 */
class PerfStatsTest {

    // ------------------------------------------------------------------ D23

    @Test
    fun `n=0 is unmeasured — nulls, never zeros posing as values`() {
        val stats = PerfStats.of(emptyList())
        assertEquals(0, stats.n)
        assertNull(stats.p50)
        assertNull(stats.p90)
        assertEquals(PerfStats.Stats.UNMEASURED, stats)
    }

    @Test
    fun `n=1 prints p50 = p90 = the single value`() {
        val stats = PerfStats.of(listOf(420L))
        assertEquals(1, stats.n)
        assertEquals(420L, stats.p50)
        assertEquals(420L, stats.p90)
        assertEquals(420L, stats.avg)
    }

    @Test
    fun `nearest-rank p50 and p90 over a known sample`() {
        // n=10 → p50 = ceil(5.0)=5th smallest, p90 = ceil(9.0)=9th smallest
        val samples = listOf(10L, 20L, 30, 40, 50, 60, 70, 80, 90, 100)
        val stats = PerfStats.of(samples)
        assertEquals(10, stats.n)
        assertEquals(50L, stats.p50)
        assertEquals(90L, stats.p90)
        assertEquals(55L, stats.avg)
    }

    @Test
    fun `unsorted input is ranked, not order-dependent`() {
        val a = PerfStats.of(listOf(100L, 10L, 50L, 30L, 70L))
        val b = PerfStats.of(listOf(10L, 30L, 50L, 70L, 100L))
        assertEquals(a, b)
        // n=5: p50 = 3rd = 50, p90 = ceil(4.5)=5th = 100
        assertEquals(50L, a.p50)
        assertEquals(100L, a.p90)
    }

    @Test
    fun `p50 never exceeds p90 for any sample`() {
        val samples = listOf(5L, 1, 9, 3, 7, 2, 8, 4, 6, 10, 11, 12)
        val stats = PerfStats.of(samples)
        assertTrue(stats.p50!! <= stats.p90!!)
    }

    // ------------------------------------------------------------------ D25

    private fun step(index: Int, at: Long, modelMs: Long? = null) = StepRecord(
        index = index,
        atMillis = at,
        screenHash = "h$index",
        packageName = "pkg",
        thought = null,
        actionName = "wait",
        actionDetail = "",
        result = "ok",
        screenChanged = false,
        latenciesMs = modelMs?.let { mapOf("model" to it) },
    )

    @Test
    fun `step durations are consecutive deltas, negatives dropped`() {
        val steps = listOf(step(1, 1_000), step(2, 1_500), step(3, 2_700))
        assertEquals(listOf(500L, 1_200L), PerfStats.stepDurationsMs(steps))
        // clock skew must not become a "fast" sample
        val skewed = listOf(step(1, 2_000), step(2, 1_000))
        assertTrue(PerfStats.stepDurationsMs(skewed).isEmpty())
    }

    @Test
    fun `a single step has no duration sample yet`() {
        assertEquals(emptyList<Long>(), PerfStats.stepDurationsMs(listOf(step(1, 100))))
    }

    @Test
    fun `model latencies come only from recorded per-step values`() {
        val steps = listOf(
            step(1, 100, modelMs = 900),
            step(2, 200), // no latency recorded → skipped, not zero-filled
            step(3, 300, modelMs = 1_100),
        )
        assertEquals(listOf(900L, 1_100L), PerfStats.modelLatenciesMs(steps))
    }

    // ------------------------------------------------------------------ D24

    @Test
    fun `eta is p50 times remaining steps`() {
        assertEquals(6_000L, PerfStats.etaMs(stepP50 = 2_000L, remainingSteps = 3))
    }

    @Test
    fun `eta is null when unmeasured or nothing remains`() {
        assertNull(PerfStats.etaMs(stepP50 = null, remainingSteps = 3))
        assertNull(PerfStats.etaMs(stepP50 = 2_000L, remainingSteps = 0))
        assertNull(PerfStats.etaMs(stepP50 = 2_000L, remainingSteps = -1))
    }

    @Test
    fun `eta over unmeasured percentiles stays unmeasured end to end`() {
        val stats = PerfStats.of(PerfStats.stepDurationsMs(listOf(step(1, 100))))
        assertNull(PerfStats.etaMs(stats.p50, remainingSteps = 5))
    }
}
