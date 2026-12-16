package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.service.GuardedActionRunner
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardedActionRunnerTest {

    /** Injected STOP source: the runner is pure JVM now, so tests flip this flag. */
    private var stopFlag = false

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
        observation: Observation? = obs(),
        authority: ApprovalAuthority = ApprovalLedger(),
    ) = GuardedActionRunner(
        gate = gate,
        approvals = approvals,
        execute = { action ->
            executed.add(action)
            "executed ${action.name}"
        },
        currentObservation = { observation },
        authority = authority,
        taskId = { "test-task" },
        stopRequested = { stopFlag },
    )

    private fun requireApprovalGate() = object : PolicyGate {
        override fun checkScreen(observation: Observation) = ScreenDecision.Allow
        override fun checkAction(action: Action, observation: Observation) =
            ActionDecision.RequireApproval(RiskClass.SENSITIVE, "sends something")
    }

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
        stopFlag = true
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
            stopFlag = true
            true
        }
        val result = runner(needsApproval, approvingThenStop, executed)
            .run(Action.TapNode("n1"))
        assertTrue(executed.isEmpty())
        assertEquals("CANCELLED by user", result)
    }

    // ---------------------------------------------------- P1 (PART 4) additions

    @Test
    fun `granted approval records audit evidence with id and fingerprint`() = runTest {
        val executed = mutableListOf<Action>()
        val r = runner(requireApprovalGate(), ApprovalHandler.AllowAll, executed)
        r.run(Action.TapNode("n1"))
        assertEquals(1, executed.size)
        val label = r.lastApproval()
        assertTrue("expected granted evidence, got $label", label != null && label.startsWith("granted:id="))
        assertTrue(label!!.contains("fp="))
        assertTrue(label.contains("src=user"))
        assertEquals("approval:granted", r.lastPolicyDecision())
    }

    @Test
    fun `denied approval records audit evidence and never executes`() = runTest {
        val executed = mutableListOf<Action>()
        val r = runner(requireApprovalGate(), ApprovalHandler.DenyAll, executed)
        r.run(Action.TapNode("n1"))
        assertTrue(executed.isEmpty())
        val label = r.lastApproval()
        assertTrue("expected denied evidence, got $label", label != null && label.startsWith("denied:id="))
    }

    @Test
    fun `allow steps carry no approval evidence — and reset any previous label`() = runTest {
        val executed = mutableListOf<Action>()
        val r = runner(requireApprovalGate(), ApprovalHandler.AllowAll, executed)
        r.run(Action.TapNode("n1")) // approval step → label set
        assertTrue(r.lastApproval() != null)
        // next action needs no approval → the stale label must not leak into its audit row
        val permissive = runner(PolicyGate.Permissive, ApprovalHandler.AllowAll, executed)
        permissive.run(Action.Press("back"))
        assertEquals(null, permissive.lastApproval())
        assertEquals("allow", permissive.lastPolicyDecision())
    }

    @Test
    fun `claim mismatch blocks execution even when the human approved`() = runTest {
        val executed = mutableListOf<Action>()
        // A hostile/buggy authority says the grant does not match this action:
        // execution must not happen despite a positive human response.
        val shared = ApprovalLedger()
        val mismatching = object : ApprovalAuthority {
            override fun begin(taskId: String, fingerprint: String, nowMs: Long) =
                shared.begin(taskId, fingerprint, nowMs)
            override fun decide(approvalId: Long, granted: Boolean, source: String, nowMs: Long) =
                shared.decide(approvalId, granted, source, nowMs)
            override fun claim(approvalId: Long, fingerprint: String, nowMs: Long): ClaimResult =
                ClaimResult.Mismatched
        }
        val r = runner(requireApprovalGate(), ApprovalHandler.AllowAll, executed, authority = mismatching)
        val result = r.run(Action.TapNode("n1"))
        assertTrue("must not execute: $result", executed.isEmpty())
        assertTrue(result.startsWith("BLOCKED: approval could not be verified"))
        assertEquals("approval:invalid", r.lastPolicyDecision())
        assertTrue(r.lastApproval()!!.startsWith("invalid:id="))
    }

    @Test
    fun `null decision from the authority is treated as denied, never as granted`() = runTest {
        val executed = mutableListOf<Action>()
        val shared = ApprovalLedger()
        val broken = object : ApprovalAuthority {
            override fun begin(taskId: String, fingerprint: String, nowMs: Long) =
                shared.begin(taskId, fingerprint, nowMs)
            override fun decide(approvalId: Long, granted: Boolean, source: String, nowMs: Long) = null
            override fun claim(approvalId: Long, fingerprint: String, nowMs: Long): ClaimResult =
                ClaimResult.Missing
        }
        val r = runner(requireApprovalGate(), ApprovalHandler.AllowAll, executed, authority = broken)
        val result = r.run(Action.TapNode("n1"))
        assertTrue(executed.isEmpty())
        assertTrue(result.startsWith("DENIED by user"))
        assertTrue(r.lastApproval()!!.startsWith("denied:id="))
    }

    @Test
    fun `cancellation stops subsequent actions safely`() = runTest {
        // P6.12: once the user stops the task, no further action may reach execution.
        val executed = mutableListOf<Action>()
        val r = runner(PolicyGate.Permissive, ApprovalHandler.AllowAll, executed)
        assertEquals("executed press", r.run(Action.Press("home")))
        stopFlag = true
        val second = r.run(Action.Press("back"))
        assertEquals("CANCELLED by user", second)
        assertEquals("no action may execute after cancellation", 1, executed.size)
    }
    @Test
    fun `user taking control during approval blocks execution`() = runTest {
        var revision = 0L
        val executed = mutableListOf<Action>()
        val runner = GuardedActionRunner(
            gate = requireApprovalGate(),
            approvals = ApprovalHandler { _, _, _ -> revision++; true },
            execute = { action -> executed.add(action); "executed" },
            currentObservation = { obs() },
            userControlRevision = { revision },
        )
        val result = runner.run(Action.TapNode("n1"))
        assertTrue(result.startsWith("BLOCKED"))
        assertTrue(executed.isEmpty())
    }

    @Test
    fun `stale observation is blocked before policy and execution`() = runTest {
        var checked = false
        var executed = false
        val gate = object : PolicyGate {
            override fun checkScreen(observation: Observation) = ScreenDecision.Allow
            override fun checkAction(action: Action, observation: Observation): ActionDecision {
                checked = true
                return ActionDecision.Allow
            }
        }
        val runner = GuardedActionRunner(gate, ApprovalHandler.AllowAll,
            execute = { executed = true; "done" },
            currentObservation = { obs().copy(stateVersion = 1) },
            observationCurrent = { it.stateVersion == 2L })
        assertTrue(runner.run(Action.TapNode("n1")).startsWith("BLOCKED"))
        assertTrue(!checked && !executed)
        assertEquals("stale-screen", runner.lastPolicyDecision())
    }

    @Test
    fun `event during approval invalidates observation before execution`() = runTest {
        var version = 1L
        var executed = false
        val runner = GuardedActionRunner(requireApprovalGate(),
            ApprovalHandler { _, _, _ -> version++; true },
            execute = { executed = true; "done" },
            currentObservation = { obs().copy(stateVersion = 1) },
            observationCurrent = { it.stateVersion == version })
        assertTrue(runner.run(Action.TapNode("n1")).startsWith("BLOCKED"))
        assertTrue(!executed)
        assertEquals("stale-screen", runner.lastPolicyDecision())
    }

}
