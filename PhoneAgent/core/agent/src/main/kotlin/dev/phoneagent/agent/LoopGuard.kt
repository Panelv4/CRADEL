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

    /**
     * P3: recent screen hashes in step order. Deliberately NOT cleared by
     * [onScreenChanged] — an A→B→A→B oscillation changes the screen every step
     * (which resets the per-screen ladder) and would otherwise be invisible.
     */
    private val recentScreens = ArrayDeque<String>()

    /** Consecutive oscillation detections; one clean step ends the episode. */
    private var oscillationDetections = 0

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

    enum class TapVerdict { ALLOW, REPLAN, STOP }

    private val tapCounts = HashMap<String, Int>()
    private var lastTap: Pair<String, String>? = null
    private var tapStreak = 0

    /**
     * Repeated-tap check, on top of the screen ladder: [onScreenChanged] never clears it,
     * so a target tapped across flipping screens is still counted.
     *  - same target, same screen, back to back: 2nd is refused, 3rd stops the run;
     *  - same target back to back on changing screens ("Next"): 4th refused, 5th stops;
     *  - same target on the same screen at any distance (A↔B): 3rd refused, 4th stops.
     */
    fun recordTap(screenHash: String, target: String): TapVerdict {
        val sameScreenAgain = lastTap == screenHash to target
        tapStreak = if (lastTap?.second == target) tapStreak + 1 else 1
        lastTap = screenHash to target
        val key = "$screenHash|$target"
        val seen = (tapCounts[key] ?: 0) + 1
        tapCounts[key] = seen
        return when {
            tapStreak >= 5 || seen >= 4 || (sameScreenAgain && seen >= 3) -> TapVerdict.STOP
            sameScreenAgain || tapStreak >= 4 || seen >= 3 -> TapVerdict.REPLAN
            else -> TapVerdict.ALLOW
        }
    }

    /** Any other action breaks the back-to-back streak. */
    fun recordNonTap() {
        lastTap = null
        tapStreak = 0
    }

    fun record(screenHash: String, signature: String): Verdict {
        // P3 oscillation check runs FIRST: the per-screen ladder below cannot see
        // cross-screen cycles because onScreenChanged() clears it every step.
        recentScreens.addLast(screenHash)
        while (recentScreens.size > OSCILLATION_WINDOW) recentScreens.removeFirst()
        if (detectOscillation()) {
            oscillationDetections += 1
            return when (oscillationDetections) {
                1 -> Verdict.Recover(
                    2,
                    "The screen keeps flipping between the same states. Stop repeating " +
                        "this back-and-forth — take a different path or ask the user."
                )
                2 -> Verdict.Recover(
                    3,
                    "The oscillation persisted after re-observation. This task needs your input."
                )
                else -> Verdict.Abort(
                    "Loop detected: screen oscillation persisted past the recovery ladder."
                )
            }
        } else {
            // A non-oscillating step ends the episode — stale window history must
            // never count as consecutive evidence.
            oscillationDetections = 0
        }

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
        recentScreens.clear()
        oscillationDetections = 0
        tapCounts.clear()
        recordNonTap()
    }

    /** Exposed for tests and diagnostics. */
    fun attemptCount(screenHash: String, signature: String): Int =
        attempts["$screenHash|$signature"] ?: 0

    /**
     * True when the tail of [recentScreens] repeats a period-2 or period-3
     * pattern three full times (ABABAB… / ABCABCABC…). The period must contain
     * all-distinct states so a single screen repeating forever is NOT flagged
     * here (that shape belongs to the per-screen ladder / unchanged-streak
     * ceiling). Periods ≥4 are out of scope by design — flagged honestly in
     * the P3 report.
     */
    private fun detectOscillation(): Boolean {
        val w = recentScreens
        if (w.size < 6) return false
        for (p in 2..3) {
            if (w.size < 3 * p) continue
            val tail = w.toList().takeLast(3 * p)
            val period = tail.subList(0, p)
            if (period.toSet().size != p) continue // degenerate (e.g. all-same)
            val repeated = (1 until 3).all { r ->
                (0 until p).all { i -> tail[r * p + i] == period[i] }
            }
            if (repeated) return true
        }
        return false
    }

    private companion object {
        /** 3 periods × max period 3. */
        const val OSCILLATION_WINDOW = 9
    }
}
