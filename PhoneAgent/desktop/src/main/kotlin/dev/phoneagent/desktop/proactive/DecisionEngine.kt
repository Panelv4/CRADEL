package dev.phoneagent.desktop.proactive

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * Stage 5 of the pipeline: composite score + suppression/deferral rules with
 * explicit reason codes (directive §7).
 *
 * Score = evidenceQuality × reliability (both 0..1); freshness gates through
 * the dedicated EXPIRED_STALE_CONTEXT code instead of a second multiplier.
 *
 * Evaluation order (documented because order IS the contract):
 *  1. policy block          → SUPPRESSED_POLICY
 *  2. focus mode            → SUPPRESSED_FOCUS_MODE
 *  3. quiet hours           → DEFERRED_QUIET_HOURS
 *  4. category disabled     → SUPPRESSED_CATEGORY_DISABLED
 *  5. dismissal memory      → SUPPRESSED_DISMISSED_BEFORE
 *  6. recent decision       → SUPPRESSED_DUPLICATE
 *  7. all evidence stale    → EXPIRED_STALE_CONTEXT
 *  8. score < threshold     → SUPPRESSED_LOW_SCORE
 *  9. cooldown              → DEFERRED_COOLDOWN
 * 10. otherwise             → SURFACED
 *
 * Not thread-safe by design: one pipeline instance per run (Stage 3 wires
 * it to a single CLI/UI loop).
 */
class DecisionEngine(
    private val config: EngineConfig,
    private val tracker: OutcomeTracker,
    /** Injected so quiet-hours tests never depend on the machine timezone. */
    private val hourOf: (Long) -> Int = { ms ->
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).hour
    },
) {
    /** candidateId → last decided-at, bounded to the dedup window. */
    private val recentDecisions = LinkedHashMap<String, Long>()
    private var lastSurfacedAtMs: Long? = null

    fun decide(
        assessed: AssessedCandidate,
        policyBlock: String?,
        nowMs: Long,
    ): Decision {
        val candidate = assessed.candidate
        val reason: ReasonCode = when {
            policyBlock != null -> ReasonCode.SUPPRESSED_POLICY
            config.focusMode -> ReasonCode.SUPPRESSED_FOCUS_MODE
            hourOf(nowMs) in config.quietHours -> ReasonCode.DEFERRED_QUIET_HOURS
            candidate.category in config.disabledCategories ->
                ReasonCode.SUPPRESSED_CATEGORY_DISABLED
            tracker.wasDismissed(candidate.id) -> ReasonCode.SUPPRESSED_DISMISSED_BEFORE
            isDuplicate(candidate.id, nowMs) -> ReasonCode.SUPPRESSED_DUPLICATE
            candidate.evidenceRefs.isNotEmpty() && assessed.evidenceQuality == 0.0 ->
                ReasonCode.EXPIRED_STALE_CONTEXT
            score(assessed) < config.scoreThreshold -> ReasonCode.SUPPRESSED_LOW_SCORE
            inCooldown(nowMs) -> ReasonCode.DEFERRED_COOLDOWN
            else -> ReasonCode.SURFACED
        }

        remember(candidate.id, nowMs, reason)
        if (reason == ReasonCode.SURFACED) {
            lastSurfacedAtMs = nowMs
        }

        return Decision(
            suggestionId = "sug-$nowMs-${abs(candidate.id.hashCode())}",
            candidateId = candidate.id,
            ruleId = candidate.ruleId,
            category = candidate.category,
            title = candidate.title,
            detail = candidate.detail,
            evidenceRefs = candidate.evidenceRefs,
            evidenceNote = assessed.evidenceNote,
            reasonCode = reason,
            score = score(assessed),
            decidedAtMs = nowMs,
            fromModel = candidate.fromModel,
        )
    }

    fun score(assessed: AssessedCandidate): Double =
        (assessed.evidenceQuality * assessed.candidate.reliability)
            .coerceIn(0.0, 1.0)

    private fun isDuplicate(candidateId: String, nowMs: Long): Boolean {
        prune(nowMs)
        val previous = recentDecisions[candidateId] ?: return false
        return nowMs - previous < config.dedupWindowMs
    }

    private fun inCooldown(nowMs: Long): Boolean {
        val last = lastSurfacedAtMs ?: return false
        return nowMs - last < config.cooldownMs
    }

    private fun remember(candidateId: String, nowMs: Long, reason: ReasonCode) {
        // Suppressed/deferred outcomes still participate in dedup so a storm
        // of identical candidates cannot spam the log either.
        recentDecisions[candidateId] = nowMs
        prune(nowMs)
    }

    private fun prune(nowMs: Long) {
        val cutoff = nowMs - config.dedupWindowMs
        recentDecisions.entries.removeIf { it.value < cutoff }
    }
}
