package dev.phoneagent.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThroughputTest {

    private fun sample(tokens: Int, ms: Long) =
        Throughput.Sample("m", promptTokens = 1500, completionTokens = tokens, elapsedMs = ms)

    @Test
    fun `tokens per second is computed from completion tokens`() {
        assertEquals(10.0, sample(100, 10_000).tokensPerSecond, 0.001)
        assertEquals(0.0, sample(100, 0).tokensPerSecond, 0.001)
    }

    @Test
    fun `tracker smooths rather than jumping`() {
        val tracker = Throughput.Tracker(alpha = 0.5)
        tracker.record(sample(100, 10_000)) // 10 tok/s
        assertEquals(10.0, tracker.tokensPerSecond(), 0.001)
        tracker.record(sample(10, 10_000)) // 1 tok/s
        // Halfway between 10 and 1.
        assertEquals(5.5, tracker.tokensPerSecond(), 0.25)
    }

    @Test
    fun `tracker counts samples and keeps the last one`() {
        val tracker = Throughput.Tracker()
        tracker.reset()
        tracker.record(sample(50, 1000))
        tracker.record(sample(60, 1000))
        assertEquals(2, tracker.samples)
        assertEquals(60, tracker.last?.completionTokens)
    }

    @Test
    fun `verdict thresholds are ordered`() {
        assertEquals(Throughput.Verdict.NO_DATA, Throughput.verdict(0.0, 0))
        assertEquals(Throughput.Verdict.FAST, Throughput.verdict(20.0, 3))
        assertEquals(Throughput.Verdict.WORKABLE, Throughput.verdict(8.0, 3))
        assertEquals(Throughput.Verdict.SLOW, Throughput.verdict(4.0, 3))
        assertEquals(Throughput.Verdict.UNUSABLE, Throughput.verdict(1.0, 3))
    }

    @Test
    fun `advice mentions thermal throttling when slow`() {
        val slow = Throughput.advice(2.0, 5)
        assertTrue(slow.contains("throttl", ignoreCase = true))
    }

    @Test
    fun `advice without data does not invent a number`() {
        assertTrue(Throughput.advice(0.0, 0).contains("No measurement yet"))
    }

    @Test
    fun `ram fit check rejects an oversized model`() {
        // 7B at ~0.55 bytes/weight (Q4) is ~4.5 GB with overhead; 3 GB free cannot hold it.
        assertTrue(!Throughput.fitsInRam(7.0, 0.55, availableGb = 3.0))
        assertTrue(Throughput.fitsInRam(3.0, 0.55, availableGb = 3.0))
    }
}
