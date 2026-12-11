package dev.phoneagent.collab

/**
 * Local task overlay on top of the v1 wire ledger.
 *
 * Wire kinds stay propose/accept/evidence/complete. Richer states
 * (RUNNING, NEEDS_APPROVAL, BLOCKED, FAILED, REVIEW) are local + STATUS
 * payloads, never new envelope kinds.
 */
enum class TaskStatus {
    CREATED,
    PROPOSED,
    ACCEPTED,
    RUNNING,
    REVIEW,
    COMPLETED,
    REJECTED,
    CANCELLED,
    FAILED,
    BLOCKED,
    NEEDS_APPROVAL,
}

data class TaskEvent(
    val atMs: Long,
    val status: TaskStatus,
    val note: String,
)

data class CoordinatedTask(
    val id: String,
    val originDeviceId: String,
    val assigneeDeviceId: String,
    val title: String,
    val status: TaskStatus,
    val history: List<TaskEvent>,
    val evidence: List<String>,
    val verification: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val jointId: String? = null,
    val reviewId: String? = null,
) {
    fun isOpen(): Boolean = status in OPEN

    companion object {
        val OPEN = setOf(
            TaskStatus.CREATED,
            TaskStatus.PROPOSED,
            TaskStatus.ACCEPTED,
            TaskStatus.RUNNING,
            TaskStatus.REVIEW,
            TaskStatus.BLOCKED,
            TaskStatus.NEEDS_APPROVAL,
        )
    }
}

fun TaskStatus.toLedgerState(): DelegationState? = when (this) {
    TaskStatus.CREATED -> null
    TaskStatus.PROPOSED -> DelegationState.PROPOSED
    TaskStatus.ACCEPTED,
    TaskStatus.RUNNING,
    TaskStatus.BLOCKED,
    TaskStatus.NEEDS_APPROVAL,
    -> DelegationState.ACCEPTED
    TaskStatus.REVIEW -> DelegationState.EVIDENCED
    TaskStatus.COMPLETED -> DelegationState.COMPLETED
    TaskStatus.REJECTED -> DelegationState.DECLINED
    TaskStatus.CANCELLED -> DelegationState.CANCELLED
    TaskStatus.FAILED -> DelegationState.ACCEPTED
}

data class ExecutionControl(
    val stopRequested: () -> Boolean,
    val onStatus: (TaskStatus, String) -> Unit = { _, _ -> },
)

data class ExecutionResult(
    val success: Boolean,
    val summary: String,
    val evidence: String,
    val cancelled: Boolean = false,
    val needsReview: Boolean = false,
    val needsApproval: Boolean = false,
)

/**
 * Runs a collab task through the **local** agent (GuardedActionRunner,
 * policy, STOP). Remote messages never call this without an accept.
 */
fun interface LocalTaskExecutor {
    suspend fun execute(task: CoordinatedTask, control: ExecutionControl): ExecutionResult
}

object RefusingExecutor : LocalTaskExecutor {
    override suspend fun execute(task: CoordinatedTask, control: ExecutionControl) =
        ExecutionResult(success = false, summary = "no local executor", evidence = "")
}
