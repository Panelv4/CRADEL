package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.service.GuardedActionRunner
import dev.phoneagent.ui.stop.StopStore
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardedActionRunnerTest {

    private fun obs(tree: String = "n1 Button \"Send\" tap") = Observation(
        packageName = "com.whatsapp",
        activityName = null,
        treeText = tree,
        hash = "h",
        nodeCount = 2,
        truncated = false
    )

    private fun runner(
        gate: PolicyGate,
        approvals: ApprovalHandler,
        executed: MutableList<Action> = mutableListOf(),
        observation: Observation? = obs()
    ) = GuardedActionRunner(
        gate = gate,
        approvals = approvals,
        execute = { action ->
            executed.add(action)
            "executed ${action.name}"
        },
        currentObservation = { observation }
    )

    @After
    fun cleanup() = StopStore.reset()

    @Test
    fun `allowed action is executed`() = runTest {
        val executed = mutableListOf<Action>()
        val result = runner(PolicyGate.Permissive, ApprovalHandler.AllowAll, executed)
            .run(Action.Press("back"))
        assertEquals("executed press", result)
        assertEquals(1, executed.size)
    }

    @Test
    fun `denied action is never executed`() = runTest {
        val executed = mutableListOf<Action>()
        val denyEverything = object : PolicyGate {
            override fun checkScreen(observation: Observation) = ScreenDecision.Allow
            override fun checkAction(action: Action, observation: Observation) =
                ActionDecision.Deny(RiskClass.AUTH, "no passwords")
        }
        val result = runner(denyEverything, ApprovalHandler.AllowAll, executed)
            .run(Action.TypeText("secret"))
        assertTrue(executed.isEmpty())
        assertTrue(result.startsWith("BLOCKED by policy"))
        assertTrue(result.contains("no passwords"))
    }

    @Test
    fun `approval declined means no execution`() = runTest {
        val executed = mutableListOf<Action>()
        val needsApproval = object : PolicyGate {
            override fun checkScreen(observation: Observation) = ScreenDecision.Allow
            override fun checkAction(action: Action, observation: Observation) =
                ActionDecision.RequireApproval(RiskClass.FINANCIAL, "payment")
        }
        val result = runner(needsApproval, ApprovalHandler.DenyAll, executed)
            .run(Action.TapNode("n1"))
        assertTrue(executed.isEmpty())
        assertTrue(result.startsWith("DENIED by user"))
    }

    @Test
    fun `approval granted means execution happens`() = runTest {
        val executed = mutableListOf<Action>()
        val needsApproval = object : PolicyGate {
            override fun checkScreen(observation: Observation) = ScreenDecision.Allow
            override fun checkAction(action: Action, observation: Observation) =
                ActionDecision.RequireApproval(RiskClass.FINANCIAL, "payment")
        }
        val result = runner(needsApproval, ApprovalHandler.AllowAll, executed)
            .run(Action.TapNode("n1"))
        assertEquals("executed tap_node", result)
        assertEquals(1, executed.size)
    }

    @Test
    fun `stop requested before the action prevents execution`() = runTest {
        val executed = mutableListOf<Action>()
        StopStore.requestStop()
        val result = runner(PolicyGate.Permissive, ApprovalHandler.AllowAll, executed)
            .run(Action.Press("home"))
        assertTrue(executed.isEmpty())
        assertEquals("CANCELLED by user", result)
    }

    @Test
    fun `missing observation refuses to act blind`() = runTest {
        val executed = mutableListOf<Action>()
        val result = runner(PolicyGate.Permissive, ApprovalHandler.AllowAll, executed, observation = null)
            .run(Action.Press("home"))
        assertTrue(executed.isEmpty())
        assertTrue(result.startsWith("FAILED"))
        assertTrue(result.contains("blind"))
    }

    @Test
    fun `policy decision labels are exposed for the audit`() = runTest {
        val executed = mutableListOf<Action>()

        // allow path
        val allowed = runner(PolicyGate.Permissive, ApprovalHandler.AllowAll, executed)
        assertEquals(null, allowed.lastPolicyDecision())
        allowed.run(Action.Press("back"))
        assertEquals("allow", allowed.lastPolicyDecision())

        // deny path
        val denyEverything = object : PolicyGate {
            override fun checkScreen(observation: Observation) = ScreenDecision.Allow
            override fun checkAction(action: Action, observation: Observation) =
                ActionDecision.Deny(RiskClass.AUTH, "no passwords")
        }
        val denied = runner(denyEverything, ApprovalHandler.AllowAll, executed)
        denied.run(Action.TypeText("secret"))
        assertEquals("deny", denied.lastPolicyDecision())

        // approval declined
        val needsApproval = object : PolicyGate {
            override fun checkScreen(observation: Observation) = ScreenDecision.Allow
            override fun checkAction(action: Action, observation: Observation) =
                ActionDecision.RequireApproval(RiskClass.FINANCIAL, "payment")
        }
        val declined = runner(needsApproval, ApprovalHandler.DenyAll, executed)
        declined.run(Action.TapNode("n1"))
        assertEquals("approval:denied", declined.lastPolicyDecision())

        // approval granted
        val granted = runner(needsApproval, ApprovalHandler.AllowAll, executed)
        granted.run(Action.TapNode("n1"))
        assertEquals("approval:granted", granted.lastPolicyDecision())
    }

    @Test
    fun `stop during approval prevents execution`() = runTest {
        val executed = mutableListOf<Action>()
        val needsApproval = object : PolicyGate {
            override fun checkScreen(observation: Observation) = ScreenDecision.Allow
            override fun checkAction(action: Action, observation: Observation) =
                ActionDecision.RequireApproval(RiskClass.SENSITIVE, "send")
        }
        val approvingThenStop = ApprovalHandler { _, _, _ ->
            StopStore.requestStop()
            true
        }
        val result = runner(needsApproval, approvingThenStop, executed)
            .run(Action.TapNode("n1"))
        assertTrue(executed.isEmpty())
        assertEquals("CANCELLED by user", result)
    }
}
