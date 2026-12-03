package dev.phoneagent.agent

/**
 * Detects the failure mode that wastes the most time and tokens with small models:
 * doing the same thing to the same screen forever.
 *
 * Rule: if the same action signature is attempted on the same screen hash
 * [abortThreshold] times, the run is aborted (or the caller asks the model to replan).
 * A screen change resets the counter, because the same tap on a new screen is legitimate.
 *
 * Pure Kotlin, unit tested.
 */
class LoopGuard(private val abortThreshold: Int = 3) {

    private val attempts = HashMap<String, Int>()
    private var lastSignature: String? = null
    private var sameSignatureRepeats = 0

    sealed interface Verdict {
        /** Proceed. [warning] is fed back to the model when present. */
        data class Proceed(val warning: String? = null) : Verdict

        /** Stop the run: the same action on the same screen has been tried too often. */
        data class Abort(val reason: String) : Verdict
    }

    fun record(screenHash: String, signature: String): Verdict {
        val key = "$screenHash|$signature"
        val count = (attempts[key] ?: 0) + 1
        attempts[key] = count

        if (signature == lastSignature) {
            sameSignatureRepeats += 1
        } else {
            lastSignature = signature
            sameSignatureRepeats = 1
        }

        return when {
            count >= abortThreshold -> Verdict.Abort(
                "Loop detected: \"$signature\" tried $count times on the same screen with no " +
                    "progress. Stopping instead of burning more steps."
            )
            count == abortThreshold - 1 -> Verdict.Proceed(
                "You already tried \"$signature\" on this exact screen and it did not change " +
                    "anything. Choose a different action or a different node."
            )
            sameSignatureRepeats >= abortThreshold && abortThreshold <= 2 -> Verdict.Abort(
                "Loop detected: \"$signature\" repeated $sameSignatureRepeats times."
            )
            else -> Verdict.Proceed()
        }
    }

    /** Called when a step verifiably changed the screen; clears the per-screen history. */
    fun onScreenChanged() {
        attempts.clear()
    }

    fun reset() {
        attempts.clear()
        lastSignature = null
        sameSignatureRepeats = 0
    }

    /** Exposed for tests and diagnostics. */
    fun attemptCount(screenHash: String, signature: String): Int =
        attempts["$screenHash|$signature"] ?: 0
}
