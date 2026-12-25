package dev.phoneagent.auth

/** Default daily cap on cloud/LLM actions for guests. Configurable via [GuestPolicy]. */
const val DEFAULT_GUEST_DAILY_CLOUD_LIMIT: Int = 5

/** What a user action costs. Local deterministic tools are never limited. */
enum class ActionKind { LOCAL_TOOL, CLOUD_LLM }

data class GuestPolicy(val dailyCloudLimit: Int = DEFAULT_GUEST_DAILY_CLOUD_LIMIT) {
    init {
        require(dailyCloudLimit >= 0) { "dailyCloudLimit must be >= 0" }
    }
}

sealed class GuestDecision {
    object Allowed : GuestDecision()
    data class LimitReached(val used: Int, val limit: Int) : GuestDecision()
}

/**
 * Enforces the guest daily cap on cloud/LLM actions.
 *
 * - [ActionKind.LOCAL_TOOL] (open_app, set_alarm, …) is ALWAYS allowed, signed in or not.
 * - [ActionKind.CLOUD_LLM] is allowed for signed-in users and for anyone with their own key;
 *   for guests it is counted per UTC day and blocked once the limit is reached.
 *
 * Counts persist in a [KVStore] (non-secret) so a restart does not reset the cap.
 */
class GuestLimiter(
    private val store: KVStore,
    private val clock: Clock,
    private val policy: GuestPolicy = GuestPolicy(),
) {
    private fun today(): Long = clock.nowEpochMs() / MS_PER_DAY

    private fun usedToday(): Int {
        val day = store.getString(KEY_DAY)?.toLongOrNull()
        return if (day == today()) store.getString(KEY_COUNT)?.toIntOrNull() ?: 0 else 0
    }

    fun used(): Int = usedToday()

    fun remaining(): Int = (policy.dailyCloudLimit - usedToday()).coerceAtLeast(0)

    /**
     * Decide whether [kind] may run. Only guests are counted; a `CLOUD_LLM` call that is
     * allowed for a guest is recorded at once, so the decision and the count stay consistent.
     */
    fun authorize(kind: ActionKind, isSignedIn: Boolean, hasOwnKey: Boolean): GuestDecision {
        if (kind == ActionKind.LOCAL_TOOL || isSignedIn || hasOwnKey) return GuestDecision.Allowed
        val used = usedToday()
        if (used >= policy.dailyCloudLimit) return GuestDecision.LimitReached(used, policy.dailyCloudLimit)
        store.putString(KEY_DAY, today().toString())
        store.putString(KEY_COUNT, (used + 1).toString())
        return GuestDecision.Allowed
    }

    companion object {
        const val MS_PER_DAY: Long = 86_400_000L
        const val KEY_DAY = "guest.cloud.day"
        const val KEY_COUNT = "guest.cloud.count"
    }
}
