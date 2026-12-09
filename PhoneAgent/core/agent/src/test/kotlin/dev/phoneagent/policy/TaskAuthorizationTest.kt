package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.service.GuardedActionRunner
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4: task-scoped authorization — granted with the user's explicit task, expires on
 * finish/cancel, and an expired authorization executes nothing (P6.9 / P6.10).
 */
class TaskAuthorizationTest {

    private fun obs() = Observation(
        packageName = "com.android.settings",
        activityName = null,
        treeText = "n1 Button \"Ok\" tap",
        hash = "h",
        nodeCount = 2,
        truncated = false,
    )

    @After
    fun cleanup() {
        TaskAuthorizationTracker.revoke()
        TaskAuthorizationTracker.grant("reset", "")
        TaskAuthorizationTracker.revoke()
    }

    @Test
    fun `grant carries the verbatim task scope and starts active`() {
        val auth = TaskAuthorizationTracker.grant("run1", "Open Bluetooth settings", nowMs = 1000L)
        assertTrue(TaskAuthorizationTracker.isActive())
        assertEquals("Open Bluetooth settings", TaskAuthorizationTracker.scopeText())
        assertEquals("run1", auth.taskId)
        assertEquals(1000L, auth.grantedAtMs)
    }

    @Test
    fun `revoke expires the authorization and keeps the scope for audit`() {
        TaskAuthorizationTracker.grant("run1", "Turn on dark mode", nowMs = 1L)
        TaskAuthorizationTracker.revoke()
        assertFalse(TaskAuthorizationTracker.isActive())
        assertEquals("Turn on dark mode", TaskAuthorizationTracker.scopeText())
        // Idempotent.
        TaskAuthorizationTracker.revoke()
        assertFalse(TaskAuthorizationTracker.isActive())
    }

    @Test
    fun `expired authorization blocks every action before it reaches the executor`() = runTest {
        TaskAuthorizationTracker.grant("run1", "task", nowMs = 1L)
        TaskAuthorizationTracker.revoke()
        val executed = mutableListOf<Action>()
        val runner = GuardedActionRunner(
            gate = PolicyGate.Permissive,
            approvals = ApprovalHandler.AllowAll,
            execute = { action -> executed.add(action); "executed" },
            currentObservation = { obs() },
            taskId = { "run1" },
            authorizationActive = { TaskAuthorizationTracker.isActive() },
        )
        val result = runner.run(Action.Press("home"))
        assertTrue("nothing may execute after expiry: $result", executed.isEmpty())
        assertTrue(result.contains("authorization has expired"))
        assertEquals("auth-expired", runner.lastPolicyDecision())
    }

    @Test
    fun `active authorization allows the normal policy-approved path`() = runTest {
        TaskAuthorizationTracker.grant("run1", "Open Settings", nowMs = 1L)
        val executed = mutableListOf<Action>()
        val runner = GuardedActionRunner(
            gate = PolicyGate.Permissive,
            approvals = ApprovalHandler.AllowAll,
            execute = { action -> executed.add(action); "executed" },
            currentObservation = { obs() },
            taskId = { "run1" },
            authorizationActive = { TaskAuthorizationTracker.isActive() },
        )
        val result = runner.run(Action.Press("home"))
        assertEquals(1, executed.size)
        assertEquals("executed", result)
    }

    @Test
    fun `a fresh grant replaces a previous expired scope`() {
        TaskAuthorizationTracker.grant("run1", "first task", nowMs = 1L)
        TaskAuthorizationTracker.revoke()
        TaskAuthorizationTracker.grant("run2", "second task", nowMs = 2L)
        assertTrue(TaskAuthorizationTracker.isActive())
        assertEquals("second task", TaskAuthorizationTracker.scopeText())
        assertEquals("run2", TaskAuthorizationTracker.current()?.taskId)
    }
}
