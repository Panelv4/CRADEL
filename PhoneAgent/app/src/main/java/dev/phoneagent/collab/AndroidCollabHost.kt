package dev.phoneagent.collab

import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.agent.AgentRuntime
import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.service.AgentService
import dev.phoneagent.ui.stop.StopStore
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phone-side collab host. Pairing files live in app-private storage.
 * Execution goes through [AgentService] so policy, STOP, and approvals
 * are the same path as a locally typed task.
 */
class AndroidCollabHost(private val app: PhoneAgentApp) {
    val node: CollabNode
    private val _incoming = MutableStateFlow<CoordinatedTask?>(null)
    val incoming: StateFlow<CoordinatedTask?> = _incoming.asStateFlow()
    private val _review = MutableStateFlow<CollabEvent.ReviewRequested?>(null)
    val review: StateFlow<CollabEvent.ReviewRequested?> = _review.asStateFlow()

    init {
        val dir = File(app.filesDir, "collab")
        node = CollabNode(
            pairing = PairingStore(File(dir, "pair.json"), android.os.Build.MODEL ?: "phone"),
            tasks = TaskStore(File(dir, "tasks.json")),
            prefs = CollabPrefsStore(File(dir, "prefs.json")),
            executor = AndroidCollabExecutor(app),
            stopRequested = { StopStore.isStopRequested() },
        )
        node.onEvent { event ->
            when (event) {
                is CollabEvent.IncomingPropose -> _incoming.value = event.task
                is CollabEvent.TaskChanged -> {
                    if (_incoming.value?.id == event.task.id && !event.task.isOpen()) {
                        _incoming.value = null
                    }
                }
                is CollabEvent.ReviewRequested -> _review.value = event
                else -> Unit
            }
        }
    }

    fun clearIncoming() {
        _incoming.value = null
    }

    fun clearReview() {
        _review.value = null
    }
}

class AndroidCollabExecutor(
    private val app: PhoneAgentApp,
) : LocalTaskExecutor {
    override suspend fun execute(task: CoordinatedTask, control: ExecutionControl): ExecutionResult {
        if (AgentRuntime.isRunning) {
            return ExecutionResult(false, "local agent busy", "")
        }
        AgentService.start(app, task.title)
        var waits = 0
        while (!AgentRuntime.isRunning && waits < 25) {
            if (control.stopRequested()) return ExecutionResult(false, "stopped", "", cancelled = true)
            delay(40)
            waits++
        }
        if (!AgentRuntime.isRunning) {
            val outcome = AgentRuntime.state.value.outcome
            if (outcome == null) {
                return ExecutionResult(
                    false,
                    "local agent did not start — enable Accessibility in Setup",
                    "",
                )
            }
        }
        while (AgentRuntime.isRunning) {
            if (control.stopRequested() || StopStore.isStopRequested()) {
                AgentService.stop(app)
            }
            delay(40)
        }
        return when (val outcome = AgentRuntime.state.value.outcome) {
            is RunOutcome.Success ->
                ExecutionResult(true, outcome.summary, "android status=${AgentRuntime.state.value.status}")
            is RunOutcome.StoppedByUser, null -> {
                if (StopStore.isStopRequested() || control.stopRequested()) {
                    ExecutionResult(false, "stopped", "", cancelled = true)
                } else {
                    ExecutionResult(false, "ended without outcome", "")
                }
            }
            is RunOutcome.Failed -> ExecutionResult(false, outcome.reason, "")
            is RunOutcome.Aborted -> ExecutionResult(false, outcome.reason, "")
            is RunOutcome.TimedOut -> ExecutionResult(false, outcome.reason, "")
            is RunOutcome.NeedsInput ->
                ExecutionResult(false, outcome.question, "", needsApproval = true)
        }
    }
}
