// Standalone JVM smoke test using the real runner, models, policy and approval ledger.
import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.policy.*
import dev.phoneagent.service.GuardedActionRunner
import kotlinx.coroutines.runBlocking

fun main() = runBlocking {
    val observation = Observation("app", "window", "n1 Button", "hash", 1, false, stateVersion = 4)
    var current = 4L
    var executed = 0
    val gate = object : PolicyGate {
        override fun checkScreen(observation: Observation) = ScreenDecision.Allow
        override fun checkAction(action: Action, observation: Observation) =
            ActionDecision.RequireApproval(RiskClass.SENSITIVE, "send")
    }
    fun runner(approval: ApprovalHandler, active: () -> Boolean = { true }) = GuardedActionRunner(
        gate = gate, approvals = approval,
        execute = { executed++; "executed" }, currentObservation = { observation },
        authorizationActive = active, observationCurrent = { it.stateVersion == current },
    )
    val allowed = runner(ApprovalHandler.AllowAll)
    check(allowed.run(Action.TapNode("n1")) == "executed")
    check(executed == 1)
    current++
    val stale = runner(ApprovalHandler.AllowAll)
    check(stale.run(Action.TapNode("n1")).startsWith("BLOCKED"))
    check(stale.lastPolicyDecision() == "stale-screen" && executed == 1)
    current = 4
    val duringApproval = runner(ApprovalHandler { _, _, _ -> current++; true })
    check(duringApproval.run(Action.TapNode("n1")).startsWith("BLOCKED"))
    check(duringApproval.lastPolicyDecision() == "stale-screen" && executed == 1)
    current = 4
    val denied = runner(ApprovalHandler.DenyAll)
    check(denied.run(Action.TapNode("n1")).startsWith("DENIED") && executed == 1)
    val expired = runner(ApprovalHandler.AllowAll) { false }
    check(expired.run(Action.TapNode("n1")).startsWith("BLOCKED") && executed == 1)
    println("PASS: fresh, stale pre-policy, changed during approval, denied, expired authorization")
}
