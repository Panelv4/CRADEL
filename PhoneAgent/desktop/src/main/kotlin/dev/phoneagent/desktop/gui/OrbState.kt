package dev.phoneagent.desktop.gui

import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.agent.RunSnapshot
import dev.phoneagent.agent.RunStatus

/**
 * Visual states of the CRADEL neural-orbit orb. These are a *view* of real
 * agent state — never a simulated progress channel. The mapper below is
 * pure and unit-tested so the painted state cannot drift from the runtime.
 */
enum class OrbState {
    IDLE,
    THINKING,
    WORKING,
    AWAITING_APPROVAL,
    COMPLETED,
    ERROR,
    PAUSED,
    /** Mic is open — tap-to-talk only. Never a run phase. */
    LISTENING,
}

/**
 * Single source of truth for "what should the orb show right now".
 *
 * Priority: a live approval prompt always wins (the human is being asked);
 * then the GUI phase; then the loop's [RunStatus] while a run is in flight.
 */
fun orbStateOf(
    phase: GuiPhase,
    snapshot: RunSnapshot?,
    approval: ApprovalPrompt?,
): OrbState {
    if (approval != null) return OrbState.AWAITING_APPROVAL
    return when (phase) {
        is GuiPhase.Idle -> OrbState.IDLE
        is GuiPhase.Failed -> OrbState.ERROR
        is GuiPhase.Finished -> when (phase.outcome) {
            is RunOutcome.Success -> OrbState.COMPLETED
            is RunOutcome.Failed, is RunOutcome.Aborted, is RunOutcome.TimedOut -> OrbState.ERROR
            is RunOutcome.NeedsInput, RunOutcome.StoppedByUser -> OrbState.PAUSED
        }
        is GuiPhase.Running -> when (snapshot?.status) {
            RunStatus.AWAITING_MODEL -> OrbState.THINKING
            RunStatus.ACTING, RunStatus.RUNNING, RunStatus.RECOVERING -> OrbState.WORKING
            RunStatus.PAUSED, RunStatus.AWAITING_INPUT,
            RunStatus.STOPPED, RunStatus.INTERRUPTED,
            -> OrbState.PAUSED
            RunStatus.FAILED, RunStatus.TIMED_OUT -> OrbState.ERROR
            RunStatus.DONE, RunStatus.UNVERIFIED -> OrbState.COMPLETED
            RunStatus.IDLE, null -> OrbState.WORKING
        }
    }
}
