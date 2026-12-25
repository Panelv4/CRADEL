package dev.phoneagent.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestLimiterTest {
    private fun limiter(clock: Clock, kv: KVStore = MemoryKVStore()) =
        GuestLimiter(kv, clock, GuestPolicy(dailyCloudLimit = DEFAULT_GUEST_DAILY_CLOUD_LIMIT))

    @Test
    fun `default daily cap is five`() {
        assertEquals(5, DEFAULT_GUEST_DAILY_CLOUD_LIMIT)
        assertEquals(5, GuestPolicy().dailyCloudLimit)
    }

    @Test
    fun `guest cloud calls are blocked after the cap while local tools stay allowed`() {
        val l = limiter(FakeClock())
        repeat(5) {
            assertEquals(GuestDecision.Allowed, l.authorize(ActionKind.CLOUD_LLM, isSignedIn = false, hasOwnKey = false))
        }
        val blocked = l.authorize(ActionKind.CLOUD_LLM, isSignedIn = false, hasOwnKey = false)
        assertEquals(GuestDecision.LimitReached(used = 5, limit = 5), blocked)
        // Local deterministic tools are never limited.
        repeat(20) {
            assertEquals(GuestDecision.Allowed, l.authorize(ActionKind.LOCAL_TOOL, isSignedIn = false, hasOwnKey = false))
        }
    }

    @Test
    fun `signed-in users and BYOK users are not capped`() {
        val l = limiter(FakeClock())
        repeat(10) {
            assertEquals(GuestDecision.Allowed, l.authorize(ActionKind.CLOUD_LLM, isSignedIn = true, hasOwnKey = false))
            assertEquals(GuestDecision.Allowed, l.authorize(ActionKind.CLOUD_LLM, isSignedIn = false, hasOwnKey = true))
        }
        assertEquals(0, l.used())
    }

    @Test
    fun `counter resets on the next UTC day`() {
        val clock = FakeClock(now = 10 * GuestLimiter.MS_PER_DAY + 1_000)
        val l = limiter(clock)
        repeat(5) { l.authorize(ActionKind.CLOUD_LLM, false, false) }
        assertTrue(l.authorize(ActionKind.CLOUD_LLM, false, false) is GuestDecision.LimitReached)
        clock.now = 11 * GuestLimiter.MS_PER_DAY + 1_000
        assertEquals(GuestDecision.Allowed, l.authorize(ActionKind.CLOUD_LLM, false, false))
        assertEquals(1, l.used())
    }

    @Test
    fun `count survives a restart because it is persisted`() {
        val kv = MemoryKVStore()
        val clock = FakeClock()
        repeat(5) { limiter(clock, kv).authorize(ActionKind.CLOUD_LLM, false, false) }
        assertTrue(limiter(clock, kv).authorize(ActionKind.CLOUD_LLM, false, false) is GuestDecision.LimitReached)
    }
}
