package dev.phoneagent.agent

/**
 * Autopilot — the free-hand mode you asked for: when no task is running, the agent
 * surveys the device on its own and keeps running until you STOP it; when you give a
 * task, the task takes over and the survey resumes afterwards.
 *
 * Three pieces, deliberately small:
 *  - [IDLE_TASK] — the standing survey brief (apps, file tree, settings, read-only);
 *    it is an ordinary task string, so the existing loop, policy and audit apply
 *    unchanged. Grounding still fail-closes sends/deletes the brief never names.
 *  - [suspended] — STOP (or an abort needing attention) pauses autopilot until you
 *    re-engage: a new task or toggling the setting clears it. In-memory on purpose:
 *    a STOP intent lives with the process, and a fresh process simply resumes.
 *  - [shouldRelaunch] / [relaunchDelayMs] — pure scheduling rules, unit tested:
 *    Success/Failed/TimedOut relaunch (always-running), NeedsInput waits for a human,
 *    StoppedByUser/Aborted never relaunch, and a run that died in under 20 s backs
 *    off 30 s so a broken endpoint cannot spin the battery away.
 *
 * Trust mode (auto-approval of sensitive actions while autopilot is on) lives in the
 * policy layer — see PolicyConfig.autopilotTrust and GuardedActionRunner.
 */
object Autopilot {

    /**
     * The standing survey. Read-only by instruction AND by grounding: the brief names
     * no recipients or targets, so ungrounded destructive actions still fail closed
     * even though trust mode would otherwise auto-approve them.
     */
    const val IDLE_TASK =
        "Survey the device on your own: inventory the installed apps, browse the file " +
            "tree (folder and file names; open text files only), and check settings, " +
            "battery and network state. Work through several steps, then finish with a " +
            "one-line summary of anything notable. Never open messages, photos, or " +
            "password fields; never send, delete, install, or change settings. Read, " +
            "look, and report only."

    /** STOP pauses autopilot until the user re-engages (new task or setting toggle). */
    @Volatile
    var suspended: Boolean = false

    /** Pure: which run outcomes may be followed by another idle survey. */
    fun shouldRelaunch(outcome: RunOutcome?): Boolean = when (outcome) {
        is RunOutcome.Success,
        is RunOutcome.Failed,
        is RunOutcome.TimedOut -> true
        // NeedsInput waits for a human; Aborted/StoppedByUser are the user saying no.
        else -> false
    }

    /**
     * Pure: delay before the next survey. A run that FAILED in under 20 s backs off
     * 30 s so a dead model endpoint retries calmly instead of spinning; every other
     * relaunchable outcome resumes after 3 s (always-running, not work/rest).
     */
    fun relaunchDelayMs(outcome: RunOutcome?, runDurationMs: Long): Long = when {
        !shouldRelaunch(outcome) -> 0L
        outcome is RunOutcome.Failed && runDurationMs < 20_000L -> 30_000L
        else -> 3_000L
    }

    /** Chat notice after an idle survey run — one line, no screen content. */
    fun notice(outcome: RunOutcome?, steps: Int): String {
        val verdict = when (outcome) {
            is RunOutcome.Success -> "finished"
            is RunOutcome.Failed -> "stopped: ${(outcome as RunOutcome.Failed).reason.take(120)}"
            is RunOutcome.TimedOut -> "hit its time limit"
            is RunOutcome.StoppedByUser -> "paused"
            is RunOutcome.Aborted -> "paused for your attention"
            is RunOutcome.NeedsInput -> "is waiting for you"
            else -> "ended"
        }
        return "Autopilot survey $verdict ($steps steps)."
    }
}
