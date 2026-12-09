package dev.phoneagent.agent

/**
 * P5-1 — in-run performance math for the RunScreen (G8).
 *
 * Percentile policy (D23, identical to `scripts/benchmark_report.py` §29):
 * nearest-rank from raw samples only; n = 0 → null (printed as "unmeasured"),
 * n = 1 → p50 = p90 = that value, n ≥ 2 → real percentiles. Nothing is ever
 * interpolated or assumed (R5).
 *
 * ETA (D24) is a projection — step-p50 × remaining steps — and is null whenever
 * either input is unknown. It must never be presented as a measurement.
 */
object PerfStats {

    data class Stats(
        val n: Int,
        val p50: Long?,
        val p90: Long?,
        val avg: Long,
    ) {
        companion object {
            val UNMEASURED = Stats(n = 0, p50 = null, p90 = null, avg = 0)
        }
    }

    /** Nearest-rank percentiles over raw millisecond samples. */
    fun of(samples: Collection<Long>): Stats {
        if (samples.isEmpty()) return Stats.UNMEASURED
        val sorted = samples.sorted()
        val n = sorted.size
        fun rank(p: Double): Long {
            // nearest-rank: index = ceil(p * n), 1-based, clamped into range
            val index = kotlin.math.ceil(p * n).toInt().coerceIn(1, n)
            return sorted[index - 1]
        }
        return Stats(
            n = n,
            p50 = rank(0.50),
            p90 = rank(0.90),
            avg = sorted.sum() / n,
        )
    }

    /**
     * Step durations from consecutive record timestamps (D25): sample i is the time
     * between step i−1 and step i — the data the run already records, nothing new.
     */
    fun stepDurationsMs(steps: List<StepRecord>): List<Long> {
        val ordered = steps.sortedBy { it.index }
        return ordered.zipWithNext { a, b -> b.atMillis - a.atMillis }
            .filter { it >= 0 } // a clock step backwards is dropped, never reported as speed
    }

    /** Per-request model latency samples recorded on each step (D25). */
    fun modelLatenciesMs(steps: List<StepRecord>): List<Long> =
        steps.mapNotNull { it.latenciesMs?.get("model") }.filter { it >= 0 }

    /**
     * D24: projection only — p50 step duration × remaining steps.
     * Null when the p50 is unmeasured or there is nothing left to run.
     */
    fun etaMs(stepP50: Long?, remainingSteps: Int): Long? =
        if (stepP50 == null || remainingSteps <= 0) null else stepP50 * remainingSteps
}
