package dev.phoneagent.agent

/** One request at a time; leave at least a short gap after slow responses. */
object LiveFrameCadence {
    fun nextDelayMs(requestMs: Long, targetPeriodMs: Long): Long =
        maxOf(750L, targetPeriodMs.coerceIn(2_000L, 15_000L) - requestMs.coerceAtLeast(0L))
}
