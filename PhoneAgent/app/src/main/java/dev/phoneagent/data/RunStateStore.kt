package dev.phoneagent.data

import android.content.Context
import android.content.SharedPreferences
import dev.phoneagent.agent.RunStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * P3-1 — persisted run record (G6 / R5 / D19).
 *
 * One active-run row, JSON in SharedPreferences: enough to survive process death and drive
 * the INTERRUPTED → RESUME transition (G5) without Room's schema surface (D19). Malformed
 * input decodes to null — callers treat that as "no record" (fail-safe, same rule as
 * [ProviderCodec]).
 */
@Serializable
data class PersistedRun(
    val taskId: String,
    val task: String,
    /** [RunStatus] name; parsed leniently so an old record survives enum additions. */
    val status: String,
    val startedAtMs: Long,
    val updatedAtMs: Long,
    val step: Int = 0,
    val providerId: String? = null,
    val lastError: String? = null,
    /** How many times this task has been resumed (D20: resume re-issues the task). */
    val resumeCount: Int = 0,
    /** Set when the run reached a terminal status; null while active. */
    val endedAtMs: Long? = null,
)

object RunStateCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(run: PersistedRun): String = json.encodeToString(PersistedRun.serializer(), run)

    /** Null on malformed/blank input — fail-safe, never throws. */
    fun decode(raw: String?): PersistedRun? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString(PersistedRun.serializer(), raw)
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Pure state-machine rules for persisted runs (G5 / D21 / D22). Kept separate from the
 * Android store so every transition is exhaustively unit-tested on the JVM.
 */
object RunTransitions {
    /**
     * Statuses that mean "a run was live when the process died". Mirrors
     * [dev.phoneagent.agent.RunSnapshot.isActive] — if that set changes, this must too
     * (enforced by [dev.phoneagent.data.RunStateStoreTest.active sets stay in sync]).
     */
    val ACTIVE_STATUSES: Set<RunStatus> = setOf(
        RunStatus.RUNNING,
        RunStatus.AWAITING_MODEL,
        RunStatus.ACTING,
        RunStatus.PAUSED,
        RunStatus.RECOVERING,
    )

    /** Safe parse: unknown names (older/newer records) map to null, never throw. */
    fun statusOf(run: PersistedRun): RunStatus? =
        RunStatus.entries.firstOrNull { it.name == run.status }

    fun isActive(run: PersistedRun): Boolean =
        statusOf(run)?.let { it in ACTIVE_STATUSES } == true

    /**
     * D21: a loaded record that claims to be live but has no live loop becomes
     * INTERRUPTED (the §6 value for "ended without a user STOP"). Terminal records
     * pass through untouched — they are never resurrected.
     */
    fun interruptIfActive(run: PersistedRun, nowMs: Long): PersistedRun =
        if (isActive(run)) {
            run.copy(
                status = RunStatus.INTERRUPTED.name,
                updatedAtMs = nowMs,
                endedAtMs = nowMs,
            )
        } else {
            run
        }

    /**
     * D22: only an INTERRUPTED record may be resumed, and only by an explicit user
     * action (the caller enforces the affordance; this guards the eligibility).
     */
    fun canResume(run: PersistedRun): Boolean =
        statusOf(run) == RunStatus.INTERRUPTED

    /**
     * D20: resume re-issues the same task from step 0 and counts the attempt.
     * Guarded (D22): only an INTERRUPTED record resumes — anything else is a no-op,
     * so a stale RESUME intent can never restart a terminal or live run.
     */
    fun forResume(run: PersistedRun, nowMs: Long): PersistedRun {
        if (!canResume(run)) return run
        return run.copy(
            status = RunStatus.RUNNING.name,
            step = 0,
            startedAtMs = nowMs,
            updatedAtMs = nowMs,
            endedAtMs = null,
            lastError = null,
            resumeCount = run.resumeCount + 1,
        )
    }

    /**
     * Equality-guarded snapshot → record update: returns null when nothing that matters
     * (status / step / lastError / first terminal transition) changed — so the service
     * never writes per recomposition frame, only on real transitions.
     */
    fun updateFromSnapshot(
        base: PersistedRun,
        status: RunStatus,
        step: Int,
        lastError: String?,
        nowMs: Long,
    ): PersistedRun? {
        val statusChanged = base.status != status.name
        val stepChanged = base.step != step
        val errorChanged = base.lastError != lastError
        val firstTerminal = base.endedAtMs == null && status !in ACTIVE_STATUSES
        if (!statusChanged && !stepChanged && !errorChanged && !firstTerminal) return null
        return base.copy(
            status = status.name,
            step = step,
            lastError = lastError,
            updatedAtMs = nowMs,
            endedAtMs = if (firstTerminal) nowMs else base.endedAtMs,
        )
    }
}

/**
 * Thin Android wrapper: load/save/clear the single active-run record. Reads are cheap
 * (one SharedPreferences string); writes happen on status changes only (equality-guarded
 * by the caller — see AgentService.render).
 */
class RunStateStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(run: PersistedRun) {
        prefs.edit().putString(KEY_RUN, RunStateCodec.encode(run)).apply()
    }

    fun load(): PersistedRun? = RunStateCodec.decode(prefs.getString(KEY_RUN, null))

    fun clear() {
        prefs.edit().remove(KEY_RUN).apply()
    }

    companion object {
        const val PREFS_NAME = "run_state"
        const val KEY_RUN = "active_run"
    }
}
