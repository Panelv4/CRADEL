package dev.phoneagent.desktop.gui

import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.collab.CoordinatedTask
import dev.phoneagent.collab.ExecutionControl
import dev.phoneagent.collab.ExecutionResult
import dev.phoneagent.collab.LocalTaskExecutor
import kotlinx.coroutines.delay

/**
 * Runs a collab assignment through the existing desktop [AgentRunController]
 * (AgentLoop + GuardedActionRunner + approvals + STOP). Not a second agent.
 */
class DesktopCollabExecutor(
    private val controller: AgentRunController,
) : LocalTaskExecutor {
    override suspend fun execute(task: CoordinatedTask, control: ExecutionControl): ExecutionResult {
        if (controller.isRunning) {
            return ExecutionResult(success = false, summary = "local agent busy", evidence = "")
        }
        val started = controller.start(task.title)
        if (!started) {
            return ExecutionResult(success = false, summary = "could not start local agent", evidence = "")
        }
        while (controller.isRunning) {
            if (control.stopRequested()) controller.stop()
            delay(40)
        }
        return when (val phase = controller.phase.value) {
            is GuiPhase.Finished -> {
                val evidence = "audit=${phase.auditPath ?: "none"} run=${phase.runId}"
                when {
                    phase.outcome is RunOutcome.StoppedByUser || phase.exitCode == 130 ->
                        ExecutionResult(false, "stopped", evidence, cancelled = true)
                    phase.exitCode == 0 ->
                        ExecutionResult(true, phase.outcome.toString(), evidence)
                    else ->
                        ExecutionResult(false, "exit ${phase.exitCode}: ${phase.outcome}", evidence)
                }
            }
            is GuiPhase.Failed -> ExecutionResult(false, phase.message, "")
            else -> ExecutionResult(false, "desktop run ended without a result", "")
        }
    }
}
