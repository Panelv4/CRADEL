package dev.phoneagent.policy

/**
 * P4 — task-scoped authorization.
 *
 * When the user explicitly requests a device task, the run that executes it carries an
 * authorization record defining the permitted scope (the user's task text). Routine
 * (LOW-risk) actions execute inside that scope without repeated prompts; MEDIUM/HIGH
 * actions keep their own confirmation rules; and the authorization EXPIRES the moment
 * the task finishes or is cancelled — after which no further action may execute, no
 * matter what a stale loop iteration still holds.
 *
 * Pure data + a process-wide tracker: no Android, no I/O. "explore my device" is never
 * expanded into a broader scope here — scope is always the verbatim user task text,
 * and ambiguous requests are clarified before a task ever starts (ConversationIntent).
 */
data class TaskAuthorization(
    /** Run id this authorization belongs to (audit correlation). */
    val taskId: String,
    /** The user's verbatim task text — the entire permitted scope. */
    val scopeText: String,
    val grantedAtMs: Long,
    /** False once the task finished, failed, or was cancelled. */
    val active: Boolean,
)

/**
 * Process-wide authorization state for the CURRENT task. Granted at run start,
 * revoked at every run exit (success, failure, stop, crash-in-finally). The single
 * enforcement point is [dev.phoneagent.service.GuardedActionRunner], which refuses
 * every action while authorization is not active.
 */
object TaskAuthorizationTracker {

    @Volatile
    private var current: TaskAuthorization? = null

    fun grant(
        taskId: String,
        scopeText: String,
        nowMs: Long = System.currentTimeMillis(),
    ): TaskAuthorization {
        val authorization = TaskAuthorization(
            taskId = taskId,
            scopeText = scopeText,
            grantedAtMs = nowMs,
            active = true,
        )
        current = authorization
        return authorization
    }

    /** Expires the current authorization (idempotent). */
    fun revoke() {
        val existing = current ?: return
        current = existing.copy(active = false)
    }

    fun current(): TaskAuthorization? = current

    fun isActive(): Boolean = current?.active == true

    /** Scope shown in approval reasons; empty when nothing is authorized. */
    fun scopeText(): String = current?.scopeText.orEmpty()
}
