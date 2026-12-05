package dev.phoneagent.service

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.ActionRunner
import dev.phoneagent.agent.Observation
import dev.phoneagent.policy.ActionDecision
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.PolicyGate
import dev.phoneagent.policy.RiskClass
import dev.phoneagent.ui.stop.StopStore

/**
 * The single choke point between the agent loop and the device.
 *
 * Order per action: policy -> (approval if required) -> STOP check -> execute -> STOP check.
 * Nothing reaches the executor without passing through here, which is why the loop itself
 * carries no safety logic and can be unit tested without Android.
 *
 * A denied action does not throw: it returns a FAILED result line so the model sees exactly why
 * it was refused and can choose a different action. Only the run-level gate stops the run.
 */
class GuardedActionRunner(
    private val gate: PolicyGate,
    private val approvals: ApprovalHandler,
    private val execute: suspend (Action) -> String,
    private val currentObservation: () -> Observation?,
    private val onDecision: (Action, ActionDecision) -> Unit = { _, _ -> }
) : ActionRunner {

    @Volatile
    private var decisionLabel: String? = null

    override fun lastPolicyDecision(): String? = decisionLabel

    override suspend fun run(action: Action): String {
        val observation = currentObservation()
            ?: run {
                decisionLabel = "no-screen"
                return "FAILED: no current screen snapshot; refusing to act blind."
            }

        val decision = gate.checkAction(action, observation)
        onDecision(action, decision)
        decisionLabel = when (decision) {
            is ActionDecision.Deny -> "deny"
            is ActionDecision.RequireApproval -> "approval:pending"
            ActionDecision.Allow -> "allow"
        }

        when (decision) {
            is ActionDecision.Deny -> {
                return "BLOCKED by policy: ${decision.reason}. " +
                    "Do not retry this action; choose something else or finish with fail."
            }
            is ActionDecision.RequireApproval -> {
                if (StopStore.isStopRequested()) {
                    decisionLabel = "cancelled"
                    return "CANCELLED by user"
                }
                val approved = approvals.request(
                    decision.risk,
                    decision.reason,
                    describe(action)
                )
                if (!approved) {
                    decisionLabel = "approval:denied"
                    return "DENIED by user: ${decision.reason}. " +
                        "Do not retry this action; ask_user or finish with fail."
                }
                decisionLabel = "approval:granted"
            }
            ActionDecision.Allow -> Unit
        }

        if (StopStore.isStopRequested()) {
            decisionLabel = "cancelled"
            return "CANCELLED by user"
        }

        val result = execute(action)

        if (StopStore.isStopRequested()) {
            decisionLabel = "cancelled"
            return "$result (then STOP requested)"
        }
        return result
    }

    private fun describe(action: Action): String = when (action) {
        is Action.TypeText -> "type \"${action.text.take(60)}\""
        is Action.Tap -> "tap (${action.x}, ${action.y})"
        is Action.TapNode -> "tap node ${action.nodeId}"
        is Action.OpenUrl -> "open ${action.url}"
        is Action.OpenApp -> "open ${action.packageOrName}"
        is Action.Press -> "press ${action.button}"
        is Action.Swipe -> "swipe"
        is Action.Scroll -> "scroll ${action.direction}"
        is Action.Wait -> "wait"
        is Action.AskUser -> "ask you a question"
        is Action.Done -> "finish"
        is Action.Fail -> "give up"
        is Action.RequestScreenshot -> "request a screenshot"
    }

    /** Risk shown to the user when the dialog opens; used for the heads-up notification text. */
    fun riskOf(risk: RiskClass): String = risk.label
}
