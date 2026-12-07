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

/**
 * Autopilot trust mode: while ON, approvals auto-grant (source="autopilot" in the
 * ledger) and the confirm-off refusal for unrecoverable classes is lifted — but the
 * hard floors hold no matter what: deny-listed money apps, password fields, and the
 * ungrounded destructive guard are never overridden.
 */
class AutopilotTrustTest {

    private fun obs(
        pkg: String? = "com.android.settings",
        tree: String = "n1 Switch \"Wi-Fi\" [10,10][100,100] tap",
        password: Boolean = false,
    ) = Observation(
        packageName = pkg,
        activityName = "com.android.settings.Settings",
        treeText = tree,
        hash = "h",
        nodeCount = 3,
        truncated = false,
        passwordFieldPresent = password,
        secureCaptureFailed = false,
        nodeLabels = emptyMap(),
        nodeResources = emptyMap(),
        editableNodes = emptySet(),
    )

    private fun engine(
        confirm: Boolean = true,
        trust: Boolean = false,
        deny: Set<String> = emptySet(),
        task: String = "",
    ) = PolicyEngine(
        PolicyEngine.PolicyConfig(
            denylist = deny,
            confirmRiskyActions = confirm,
            taskText = task,
            autopilotTrust = trust,
        )
    )

    // ------------------------------------------------------------ confirm-off lift

    @Test
    fun `confirmations off refuses an unrecoverable action without trust`() {
        // "DELETE" as typed text is the type-to-confirm pattern → DESTRUCTIVE, and
        // with confirmations off the engine refuses it outright (fail closed).
        val decision = engine(confirm = false).checkAction(Action.TypeText("DELETE"), obs())
        assertTrue(decision is ActionDecision.Deny)
        assertEquals(RiskClass.DESTRUCTIVE, (decision as ActionDecision.Deny).risk)
    }

    @Test
    fun `trust mode lifts the confirm-off refusal - the user chose free hand`() {
        val decision = engine(confirm = false, trust = true)
            .checkAction(Action.TypeText("DELETE"), obs())
        assertEquals(ActionDecision.Allow, decision)
    }

    // ---------------------------------------------------------------- hard floors

    @Test
    fun `trust mode never overrides the deny-list - money apps stay blocked`() {
        val decision = engine(confirm = false, trust = true, deny = setOf("com.example.bank"))
            .checkAction(Action.TapNode("n1"), obs(pkg = "com.example.bank"))
        assertTrue(decision is ActionDecision.Deny)
    }

    @Test
    fun `trust mode never overrides the password rule`() {
        val decision = engine(confirm = false, trust = true)
            .checkAction(Action.TypeText("hunter2"), obs(password = true))
        assertTrue(decision is ActionDecision.Deny)
    }

    @Test
    fun `trust mode never overrides the ungrounded destructive guard`() {
        // Aimed at a Delete control with no task authorization: still fail closed —
        // this is what keeps the idle survey (no task scope) from deleting anything.
        val decision = engine(confirm = true, trust = true)
            .checkAction(
                Action.TapNode("n4"),
                obs(pkg = "com.example.notes", tree = "n4 Button \"Delete\" tap"),
            )
        assertTrue(decision is ActionDecision.Deny)
        assertEquals(RiskClass.DESTRUCTIVE, (decision as ActionDecision.Deny).risk)
    }

    // ---------------------------------------------------------------- runner layer

    private fun obsRunner() = Observation(
        packageName = "com.whatsapp",
        activityName = null,
        treeText = "n1 Button \"Send\" tap",
        hash = "h",
        nodeCount = 2,
        truncated = false,
    )

    private fun runner(
        trust: Boolean,
        asks: MutableList<Boolean> = mutableListOf(),
        executed: MutableList<Action> = mutableListOf(),
    ) = GuardedActionRunner(
        gate = object : PolicyGate {
            override fun checkScreen(observation: Observation) = ScreenDecision.Allow
            override fun checkAction(action: Action, observation: Observation) =
                ActionDecision.RequireApproval(RiskClass.SENSITIVE, "sends something")
            override fun autopilotTrust() = trust
        },
        approvals = ApprovalHandler { _, _, _ ->
            asks.add(true)
            true
        },
        execute = { action ->
            executed.add(action)
            "executed ${action.name}"
        },
        currentObservation = { obsRunner() },
        authority = ApprovalLedger(),
        taskId = { "autopilot-test" },
    )

    @Test
    fun `trust mode auto-grants without asking and stamps source autopilot`() = runTest {
        val asks = mutableListOf<Boolean>()
        val executed = mutableListOf<Action>()
        val r = runner(trust = true, asks = asks, executed = executed)
        val result = r.run(Action.Press("back"))

        assertTrue("trust mode must never show the approval dialog", asks.isEmpty())
        assertEquals(1, executed.size)
        assertEquals("executed press", result)
        val approval = r.lastApproval()
        assertTrue(approval != null && approval.contains("src=autopilot"))
    }

    @Test
    fun `without trust the runner still asks a human and records source user`() = runTest {
        val asks = mutableListOf<Boolean>()
        val executed = mutableListOf<Action>()
        val r = runner(trust = false, asks = asks, executed = executed)
        val result = r.run(Action.Press("back"))

        assertEquals("no trust → the human answers", 1, asks.size)
        assertEquals(1, executed.size)
        assertEquals("executed press", result)
        val approval = r.lastApproval()
        assertTrue(approval != null && approval.contains("src=user"))
    }

    @After
    fun cleanup() = StopStore.reset()
}
