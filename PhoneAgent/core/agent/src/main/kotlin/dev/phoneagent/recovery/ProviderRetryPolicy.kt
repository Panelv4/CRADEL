package dev.phoneagent.recovery

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.ceil

/** Provider delays are lower bounds. Never truncate a server-supplied cooldown. */
object ProviderRetryPolicy {
    val headerNames = listOf("retry-after", "x-ratelimit-remaining-requests", "x-ratelimit-remaining-tokens", "x-ratelimit-reset-requests", "x-ratelimit-reset-tokens")

    data class Plan(val delayMs: Long, val source: String)

    /** Some providers return permanent account/billing failures as HTTP 429. */
    fun isPermanentQuotaFailure(detail: String): Boolean {
        val text = detail.lowercase()
        return listOf("insufficient_quota", "billing_hard_limit_reached", "account_deactivated", "billing hard limit")
            .any(text::contains)
    }

    /** Longest 429 cooldown worth sleeping through inside the request itself. */
    const val MAX_INLINE_WAIT_MS = 5_000L

    /**
     * Wait before the single in-request retry of a 429, taken from `Retry-After` or else
     * Groq's "try again in 2.5s" hint. Null = no hint, too long, or a permanent quota.
     */
    fun inlineRetryMs(headers: Map<String, String>, message: String, nowMs: Long): Long? {
        if (isPermanentQuotaFailure(message)) return null
        val header = headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value
        val wait = header?.let { retryAfter(it, nowMs) }
            ?: TRY_AGAIN.find(message)?.let { durationMs(it.groupValues[1]) }
        return wait?.takeIf { it <= MAX_INLINE_WAIT_MS }
    }

    private val TRY_AGAIN = Regex("""(?i)try again in ((?:\d+(?:\.\d+)?(?:ms|h|m|s))+)""")

    fun plan(status: Int, headers: Map<String, String>, attempt: Int, nowMs: Long, jitterMs: Long): Plan? {
        if (status !in setOf(429, 502, 503, 504) || attempt !in 1..3) return null
        val h = headers.mapKeys { it.key.lowercase() }
        val retry = h["retry-after"]?.let { retryAfter(it, nowMs) }
        if (retry != null) return Plan(addJitter(retry, jitterMs), "Retry-After")
        val resets = listOf("requests", "tokens").mapNotNull { kind ->
            if (h["x-ratelimit-remaining-$kind"]?.toDoubleOrNull()?.let { it <= 0 } == true)
                h["x-ratelimit-reset-$kind"]?.let(::durationMs) else null
        }
        if (resets.isNotEmpty()) return Plan(addJitter(resets.max(), jitterMs), "rate-limit reset")
        // A token bucket may report a positive balance that is still too small for
        // this request. On 429, honor reset metadata even without a zero balance.
        if (status == 429) {
            val available = listOf("requests", "tokens").mapNotNull { kind ->
                h["x-ratelimit-reset-$kind"]?.let(::durationMs)
            }
            if (available.isNotEmpty()) return Plan(addJitter(available.max(), jitterMs), "rate-limit reset")
        }
        return Plan(addJitter(30_000L shl (attempt - 1), jitterMs), "backoff")
    }

    private fun addJitter(base: Long, jitter: Long): Long {
        val b = base.coerceAtLeast(1_000L)
        return if (b > Long.MAX_VALUE - jitter.coerceIn(0L, 1000L)) Long.MAX_VALUE
        else b + jitter.coerceIn(0L, 1000L)
    }

    private fun retryAfter(value: String, nowMs: Long): Long? {
        val seconds = value.trim().toDoubleOrNull()
        if (seconds != null) return toMs(seconds)
        return runCatching { (ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMs).coerceAtLeast(0) }.getOrNull()
    }

    /** Groq-style duration strings such as 2m59.5s, 1h or 3d. */
    private fun durationMs(value: String): Long? {
        val raw = value.trim().lowercase()
        val regex = Regex("(\\d+(?:\\.\\d+)?)(ms|d|h|m|s)")
        val parts = regex.findAll(raw).toList()
        if (parts.isEmpty() || parts.joinToString("") { it.value } != raw) return null
        var sum = 0.0
        for (part in parts) {
            val unit = when (part.groupValues[2]) { "ms" -> 1.0; "s" -> 1000.0; "m" -> 60_000.0; "h" -> 3_600_000.0; else -> 86_400_000.0 }
            sum += (part.groupValues[1].toDoubleOrNull() ?: return null) * unit
        }
        return finiteMs(sum)
    }
    private fun toMs(seconds: Double): Long? = finiteMs(seconds * 1000.0)
    private fun finiteMs(ms: Double): Long? = if (ms.isFinite() && ms >= 0 && ms < Long.MAX_VALUE.toDouble()) ceil(ms).toLong() else null
}
