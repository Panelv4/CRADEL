package dev.phoneagent.desktop.context

/**
 * Context view over the task's own loop state — the one provider that needs
 * **no new permission surface** (it is the task's own data): it still runs
 * through the registry so deny-by-default stays uniform, and callers supply
 * the snapshot so this package never imports loop internals it doesn't own.
 */
class TaskStateProvider(
    private val permissions: ContextPermissionRegistry,
    override val id: String = ID,
    private val ttlMs: Long = 10_000,
    // Last parameter on purpose: trailing-lambda call sites.
    private val state: () -> TaskStateView?,
) : ContextProvider {

    override fun get(nowMs: Long): ContextRecord =
        permissions.recordFor(id, nowMs, ttlMs) {
            state()?.let { view ->
                ContextPayload.TaskState(
                    task = view.task,
                    stepCount = view.stepCount,
                    status = view.status,
                    currentPackage = view.currentPackage,
                )
            }
        }

    companion object {
        const val ID = "task_state"
    }
}

/** Minimal projection of loop state the desktop shell already has. */
data class TaskStateView(
    val task: String?,
    val stepCount: Int,
    val status: String,
    val currentPackage: String?,
)
