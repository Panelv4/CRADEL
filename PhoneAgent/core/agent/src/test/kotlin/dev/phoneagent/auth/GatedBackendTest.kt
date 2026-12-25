package dev.phoneagent.auth

import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.LlmFailure
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GatedBackendTest {
    private class FakeBackend(var failWith: LlmFailure? = null) : LlmBackend {
        var calls = 0
        override suspend fun complete(messages: List<ChatMessage>, temperature: Double, maxTokens: Int): ChatCompletionResponse {
            calls++
            failWith?.let { throw it }
            return ChatCompletionResponse()
        }
        override val description: String = "fake"
        override val lastConstraintsSent: Boolean = false
        override val lastRung: String = "prompt_only"
        override val lastRequestHash: String? = null
        override val lastRequestChars: Int = 0
        override val lastRequestBodyRedacted: String? = null
        override val lastSerializeMs: Long? = null
    }

    private val msgs = listOf(ChatMessage.user("hi"))
    private fun limiter(clock: Clock = FakeClock()) = GuestLimiter(MemoryKVStore(), clock)

    @Test
    fun `guest cloud calls stop at the daily cap and the blocked call never reaches the backend`() = runTest {
        val l = limiter()
        val inner = FakeBackend()
        repeat(5) {
            // one run = one fresh gate
            GatedBackend(inner, guestCapGate(l, isSignedIn = false, hasOwnKey = false)).complete(msgs)
        }
        assertEquals(5, inner.calls)
        try {
            GatedBackend(inner, guestCapGate(l, isSignedIn = false, hasOwnKey = false)).complete(msgs)
            fail("6th guest cloud run must be refused")
        } catch (e: GuestCapException) {
            assertEquals(5, e.limit)
            assertTrue(e.message!!.contains("Connect with ChatGPT"))
        }
        assertEquals("blocked call must not hit the network", 5, inner.calls)
    }

    @Test
    fun `a capped guest keeps local deterministic tools allowed`() = runTest {
        val l = limiter()
        repeat(5) { GatedBackend(FakeBackend(), guestCapGate(l, false, false)).complete(msgs) }
        assertEquals(GuestDecision.Allowed, l.authorize(ActionKind.LOCAL_TOOL, isSignedIn = false, hasOwnKey = false))
        assertTrue(l.authorize(ActionKind.CLOUD_LLM, isSignedIn = false, hasOwnKey = false) is GuestDecision.LimitReached)
    }

    @Test
    fun `many model calls inside one run spend only one unit`() = runTest {
        val l = limiter()
        val inner = FakeBackend()
        val gated = GatedBackend(inner, guestCapGate(l, isSignedIn = false, hasOwnKey = false))
        repeat(10) { gated.complete(msgs) }
        assertEquals(10, inner.calls)
        assertEquals(1, l.used())
    }

    @Test
    fun `signed-in and BYOK users are never counted`() = runTest {
        val l = limiter()
        val signedIn = GatedBackend(FakeBackend(), guestCapGate(l, isSignedIn = true, hasOwnKey = false))
        val byok = GatedBackend(FakeBackend(), guestCapGate(l, isSignedIn = false, hasOwnKey = true))
        repeat(20) {
            signedIn.complete(msgs)
            byok.complete(msgs)
        }
        assertEquals(0, l.used())
    }

    @Test
    fun `failures reach onFailure but a gate refusal does not`() = runTest {
        val l = limiter()
        var failures = 0
        val rate = LlmFailure.Http(429, "limit")
        val backend = GatedBackend(
            FakeBackend(failWith = rate),
            guestCapGate(l, isSignedIn = true, hasOwnKey = false),
            onFailure = { failures++ },
        )
        try { backend.complete(msgs) } catch (_: LlmFailure) {}
        assertEquals(1, failures)

        repeat(5) { GatedBackend(FakeBackend(), guestCapGate(l, false, false), onFailure = { failures++ }).complete(msgs) }
        try {
            GatedBackend(FakeBackend(), guestCapGate(l, false, false), onFailure = { failures++ }).complete(msgs)
        } catch (_: GuestCapException) {}
        assertEquals("gate refusal must not change connection state", 1, failures)
    }

    @Test
    fun `success callback fires only for completed calls`() = runTest {
        var ok = 0
        val backend = GatedBackend(FakeBackend(), guestCapGate(limiter(), true, false), onSuccess = { ok++ })
        backend.complete(msgs)
        assertEquals(1, ok)
        assertFalse(ok == 0)
    }
}
