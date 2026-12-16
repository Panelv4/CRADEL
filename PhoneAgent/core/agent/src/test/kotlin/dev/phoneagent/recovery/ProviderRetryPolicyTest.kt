package dev.phoneagent.recovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderRetryPolicyTest {
    @Test fun retryAfterIsPreferredAndNeverShortened() {
        val plan = ProviderRetryPolicy.plan(429, mapOf("Retry-After" to "120", "x-ratelimit-remaining-requests" to "0", "x-ratelimit-reset-requests" to "2s"), 1, 0, 10)
        assertEquals(120_010L, plan?.delayMs)
        assertEquals("Retry-After", plan?.source)
    }

    @Test fun dateAndCompositeResetAreUnderstood() {
        assertEquals(120_000L, ProviderRetryPolicy.plan(429, mapOf("retry-after" to "Thu, 01 Jan 1970 00:02:00 GMT"), 1, 0, 0)?.delayMs)
        assertEquals(179_500L, ProviderRetryPolicy.plan(429, mapOf("x-ratelimit-remaining-tokens" to "0", "x-ratelimit-reset-tokens" to "2m59.5s"), 1, 0, 0)?.delayMs)
        assertEquals(86_400_000L, ProviderRetryPolicy.plan(429, mapOf("x-ratelimit-remaining-requests" to "0", "x-ratelimit-reset-requests" to "1d"), 1, 0, 0)?.delayMs)
    }

    @Test fun positiveTokenBalanceCanStillBeInsufficient() {
        val plan = ProviderRetryPolicy.plan(429, mapOf("x-ratelimit-remaining-tokens" to "5", "x-ratelimit-reset-tokens" to "45s"), 1, 0, 0)
        assertEquals(45_000L, plan?.delayMs)
    }

    @Test fun permanentFailuresAndExhaustionAreNotRetried() {
        org.junit.Assert.assertTrue(ProviderRetryPolicy.isPermanentQuotaFailure("insufficient_quota"))
        org.junit.Assert.assertFalse(ProviderRetryPolicy.isPermanentQuotaFailure("too many requests"))
        assertNull(ProviderRetryPolicy.plan(401, emptyMap(), 1, 0, 0))
        assertNull(ProviderRetryPolicy.plan(400, emptyMap(), 1, 0, 0))
        assertNull(ProviderRetryPolicy.plan(429, emptyMap(), 4, 0, 0))
        assertEquals(60_000L, ProviderRetryPolicy.plan(503, emptyMap(), 2, 0, 0)?.delayMs)
    }

    @Test fun malformedResetFallsBackAndJitterIsBounded() {
        assertEquals(31_000L, ProviderRetryPolicy.plan(429, mapOf("x-ratelimit-remaining-requests" to "0", "x-ratelimit-reset-requests" to "garbage"), 1, 0, 5000)?.delayMs)
        assertEquals(30_000L, ProviderRetryPolicy.plan(429, mapOf("retry-after" to "NaN"), 1, 0, -1)?.delayMs)
    }
}
