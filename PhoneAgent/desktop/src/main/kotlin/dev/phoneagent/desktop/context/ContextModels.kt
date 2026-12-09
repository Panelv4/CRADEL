package dev.phoneagent.desktop.context

/**
 * Directive §4/§5 (CHECKPOINT 2): permission-aware, freshness-bound context.
 *
 * Design rules baked in here:
 *  - **deny by default** — a provider with no registered [ContextPermission]
 *    returns an EMPTY record, never data (AC1);
 *  - **typed payloads** — [ContextPayload] is sealed so consumers switch on a
 *    closed set instead of scraping maps;
 *  - **freshness is explicit** — every record carries `observedAtMs`/`ttlMs`
 *    and only [ContextRecord.isCurrent] may answer "is this live?"; a stale
 *    record is never current (§5);
 *  - **share policy travels with the data** — [SharePolicy.LOCAL_ONLY] records
 *    must never cross into model/prompt surfaces until a later stage flips
 *    them explicitly;
 *  - **revocation is time-stamped** — permissions revoked mid-run stop
 *    serving data from `revokedAtMs` onward.
 *
 * Pure JVM: no `android.*` imports anywhere in this package (desktop gate).
 */
enum class SharePolicy {
    /** Stays inside this process; must not be sent to a model or other agent. */
    LOCAL_ONLY,

    /** May be included in model context / shared with approved peers. */
    AGENT_VISIBLE,
}

/** Closed set of context payload shapes. `None` = no data (denied/absent). */
sealed interface ContextPayload {
    data object None : ContextPayload

    /** Core loop state — zero new permissions: it is the task's own state. */
    data class TaskState(
        val task: String?,
        val stepCount: Int,
        val status: String,
        val currentPackage: String?,
    ) : ContextPayload

    /** Active browser tab as seen by the Stage 0 CDP substrate. */
    data class BrowserTab(
        val url: String,
        val title: String,
        /** Structural DOM excerpt (the observed tree), capped by the provider. */
        val excerpt: String,
        val nodeCount: Int,
    ) : ContextPayload

    /** Explicit workspace root + git metadata only — never an FS index. */
    data class Workspace(
        val rootPath: String,
        val gitBranch: String?,
        /** null when unknown (not a repo / git unavailable). */
        val gitDirty: Boolean?,
    ) : ContextPayload
}

/** One provider's view of the world at [observedAtMs], valid for [ttlMs]. */
data class ContextRecord(
    val providerId: String,
    val payload: ContextPayload,
    val observedAtMs: Long,
    val ttlMs: Long,
    val sharePolicy: SharePolicy,
) {
    val isEmpty: Boolean get() = payload is ContextPayload.None

    /**
     * The ONLY sanctioned "is this live?" check: non-empty, not expired, and
     * not from the future (clock skew is treated as not current, §5).
     */
    fun isCurrent(nowMs: Long): Boolean =
        !isEmpty && (nowMs - observedAtMs) in 0..ttlMs

    companion object {
        fun empty(
            providerId: String,
            sharePolicy: SharePolicy,
            nowMs: Long,
            ttlMs: Long,
        ): ContextRecord = ContextRecord(
            providerId = providerId,
            payload = ContextPayload.None,
            observedAtMs = nowMs,
            ttlMs = ttlMs,
            sharePolicy = sharePolicy,
        )
    }
}

/**
 * Per-provider permission (directive §4): master observe switch, a scope
 * allowlist (provider-interpreted), explicit exclusions that always win, a
 * share policy, and an optional revocation timestamp.
 */
data class ContextPermission(
    val providerId: String,
    val observe: Boolean,
    /** Empty = the provider's whole domain; otherwise provider-interpreted
     *  (browser: hosts; workspace: path prefixes). */
    val scope: Set<String> = emptySet(),
    /** Always denied, even inside scope. */
    val exclusions: Set<String> = emptySet(),
    val sharePolicy: SharePolicy = SharePolicy.LOCAL_ONLY,
    val revokedAtMs: Long? = null,
) {
    /** Active means: opted in and not yet revoked at [nowMs]. */
    fun permits(nowMs: Long): Boolean =
        observe && (revokedAtMs == null || nowMs < revokedAtMs)
}

/**
 * Deny-by-default permission store. Missing entry ⇒ not permitted; revocation
 * is recorded as a timestamp so mid-run teardown is testable and auditable.
 */
class ContextPermissionRegistry {
    private val permissions =
        java.util.concurrent.ConcurrentHashMap<String, ContextPermission>()

    fun set(permission: ContextPermission) {
        permissions[permission.providerId] = permission
    }

    /** Revokes from [atMs] onward; keeps the entry so the state is visible. */
    fun revoke(providerId: String, atMs: Long) {
        permissions.compute(providerId) { _, existing ->
            (existing ?: ContextPermission(providerId = providerId, observe = false))
                .copy(revokedAtMs = atMs)
        }
    }

    fun get(providerId: String): ContextPermission? = permissions[providerId]

    fun isPermitted(providerId: String, nowMs: Long): Boolean =
        permissions[providerId]?.permits(nowMs) == true
}
