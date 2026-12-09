package dev.phoneagent.llm

import kotlin.math.roundToInt

/**
 * Measures how fast the model actually replies on *this* phone, and turns that into advice.
 *
 * Why bother: the README can say "3B models run at 8–20 tok/s", but the only number that matters
 * is the one on the user's device. Sustained inference throttles, and a model that felt fine for
 * two minutes can be unusable at step 20. The loop already tolerates slow replies (long read
 * timeout); this makes the slowdown visible instead of mysterious.
 */
object Throughput {

    data class Sample(
        val modelLabel: String,
        val promptTokens: Int,
        val completionTokens: Int,
        val elapsedMs: Long
    ) {
        val tokensPerSecond: Double
            get() = if (elapsedMs <= 0) 0.0 else completionTokens * 1000.0 / elapsedMs

        val promptTokensPerSecond: Double
            get() = if (elapsedMs <= 0) 0.0 else promptTokens * 1000.0 / elapsedMs
    }

    /** EMA over recent samples: one slow step should not flip advice, a trend should. */
    class Tracker(private val alpha: Double = 0.3) {
        private var ema: Double? = null
        var samples: Int = 0
            private set
        var last: Sample? = null
            private set

        fun record(sample: Sample) {
            last = sample
            samples += 1
            val value = sample.tokensPerSecond
            val current = ema
            ema = if (current == null) value else current + alpha * (value - current)
        }

        fun tokensPerSecond(): Double = ema ?: 0.0

        fun reset() {
            ema = null
            samples = 0
            last = null
        }
    }

    enum class Verdict { NO_DATA, FAST, WORKABLE, SLOW, UNUSABLE }

    /**
     * Thresholds come from what a step actually costs: the loop sends roughly 1–2k prompt tokens
     * and expects ~120 completion tokens. Below ~3 tok/s a single step takes over half a minute.
     */
    fun verdict(tokensPerSecond: Double, samples: Int): Verdict {
        if (samples == 0 || tokensPerSecond <= 0.0) return Verdict.NO_DATA
        return when {
            tokensPerSecond >= 12 -> Verdict.FAST
            tokensPerSecond >= 6 -> Verdict.WORKABLE
            tokensPerSecond >= 3 -> Verdict.SLOW
            else -> Verdict.UNUSABLE
        }
    }

    fun advice(tokensPerSecond: Double, samples: Int): String {
        val rate = if (samples == 0) "n/a" else "${tokensPerSecond.roundToInt()} tok/s"
        return when (verdict(tokensPerSecond, samples)) {
            Verdict.NO_DATA ->
                "No measurement yet. Run a task, then come back — the number is specific to your phone."
            Verdict.FAST ->
                "$rate. Comfortable for multi-step tasks."
            Verdict.WORKABLE ->
                "$rate. Usable; expect 5–15 s per step."
            Verdict.SLOW ->
                "$rate. Each step will take 30 s or more. A smaller quantisation (Q4_K_M instead " +
                    "of Q5/Q6) or a smaller model will help more than anything else."
            Verdict.UNUSABLE ->
                "$rate. Too slow to drive a task. Drop to a 1.5–3B Q4_K_M model, lower -c to 4096, " +
                    "and close other apps. Also check the phone is not throttling: sustained " +
                    "inference heats the SoC and the governor cuts clock speed within minutes."
        }
    }

    /** Rough expectation for a GGUF given free RAM, used to warn before a failed load. */
    fun fitsInRam(modelBillions: Double, bytesPerWeight: Double, availableGb: Double): Boolean {
        // weights + ~30% for context/KV cache and framework overhead
        val needed = modelBillions * bytesPerWeight * 1.3
        return needed < availableGb
    }
}
