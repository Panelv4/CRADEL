package dev.phoneagent.desktop.context

/**
 * One permission-aware context source. `get` is total: it ALWAYS returns a
 * [ContextRecord] — with a real payload only when the registry permits the
 * provider at [nowMs] and the source has data — so callers never branch on
 * null and never see denied data.
 */
interface ContextProvider {
    val id: String

    fun get(nowMs: Long): ContextRecord
}

/** Shared deny-by-default/empty-record helpers for the concrete providers. */
internal fun ContextPermissionRegistry.recordFor(
    providerId: String,
    nowMs: Long,
    ttlMs: Long,
    payload: (ContextPermission) -> ContextPayload?,
): ContextRecord {
    val permission = get(providerId)
    if (permission == null || !permission.permits(nowMs)) {
        return ContextRecord.empty(
            providerId = providerId,
            sharePolicy = permission?.sharePolicy ?: SharePolicy.LOCAL_ONLY,
            nowMs = nowMs,
            ttlMs = ttlMs,
        )
    }
    val data = payload(permission) ?: return ContextRecord.empty(
        providerId = providerId,
        sharePolicy = permission.sharePolicy,
        nowMs = nowMs,
        ttlMs = ttlMs,
    )
    return ContextRecord(
        providerId = providerId,
        payload = data,
        observedAtMs = nowMs,
        ttlMs = ttlMs,
        sharePolicy = permission.sharePolicy,
    )
}

/** Provider-interpreted scope check: empty scope = whole domain allowed. */
internal fun inScope(item: String, permission: ContextPermission): Boolean {
    if (item in permission.exclusions) return false
    if (permission.scope.isEmpty()) return true
    return permission.scope.any { entry ->
        item == entry ||
            item.endsWith(".$entry") || // browser host under a parent domain
            item.startsWith("$entry/") || // workspace path under a root
            item.startsWith("$entry\\")
    }
}
