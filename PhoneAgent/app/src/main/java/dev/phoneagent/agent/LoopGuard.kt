package dev.phoneagent.agent

/**
 * Detects the failure mode that wastes the most time and tokens with small models:
 * doing the same thing to the same screen forever.
 *
 * Rule (master prompt §14 recovery ladder): the same action signature on the same screen
 * hash escalates through cheap remedies before the run gives up —
 *  1. shorter prompt (no history, no screenshot) on the next request,
 *  2. re-observe the screen (fresh settle + snapshot) before the next request,
 *  3. stop and ask the human,
 *  4. [abortThreshold] + 3 = hard Abort safety net (the ladder itself ends the run at 3).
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

        /**
         * Recovery-ladder tier the loop must apply before the next repeat:
         *  1 = send the next request with a shorter prompt (no history, no image),
         *  2 = re-observe the screen before the next request,
         *  3 = end the run and ask the human (the ladder is exhausted).
         */
        data class Recover(val tier: Int, val reason: String) : Verdict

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
            // Safety net: the loop answers tier 3 by ending the run, so this is only
            // reachable if a caller ignores Recover — never allow an infinite loop.
            count >= abortThreshold + 3 -> Verdict.Abort(
                "Loop detected: \"$signature\" tried $count times on the same screen even " +
                    "after the recovery ladder. Stopping instead of burning more steps."
            )
            count == abortThreshold + 2 -> Verdict.Recover(
                3,
                "The agent is stuck: \"$signature\" was tried $count times on the same screen " +
                    "and nothing changed — shorter prompt and a fresh re-observation did not " +
                    "help. This task needs your input."
            )
            count == abortThreshold + 1 -> Verdict.Recover(
                2,
                "Still stuck on \"$signature\" ($count tries on the same screen). " +
                    "Re-observing the screen before the next attempt."
            )
            count == abortThreshold -> Verdict.Recover(
                1,
                "Tried \"$signature\" $count times on this screen with no progress. " +
                    "Retrying with a shorter prompt (no history, no screenshot)."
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
