package dev.phoneagent.auth

import dev.phoneagent.llm.LlmFailure
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AuthControllerTest {
    private val clock = FakeClock()
    private fun claimsWith(nonce: String?) =
        """{"iss":"https://auth.openai.com","aud":"test-client","exp":${clock.now / 1000 + 600},"sub":"u1"""" +
            (nonce?.let { ""","nonce":"$it"""" } ?: "") + "}"

    private fun controller(
        api: FakeAuthApi,
        store: SecureTokenStore = MemorySecureTokenStore(),
        kv: KVStore = MemoryKVStore(),
    ) = AuthController(
        config = testConfig,
        tokens = store,
        kv = kv,
        api = api,
        clock = clock,
        signature = SignatureVerifier { true },
    )

    private fun stateFrom(url: String): String = Pkce.parseRedirect(url)["state"]!!
    private fun nonceOf(url: String): String = Pkce.parseRedirect(url)["nonce"]!!

    private fun grantResponse(scope: String, nonce: String?) = TokenResponse(
        accessToken = "access-1",
        refreshToken = "refresh-1",
        idToken = fakeJwt(claimsWith(nonce)),
        expiresInSeconds = 3600,
        scope = scope,
    )

    @Test
    fun `sign-in stores tokens and marks granted when plan usage is granted`() = runTest {
        val api = FakeAuthApi()
        val store = MemorySecureTokenStore()
        val c = controller(api, store)
        val url = c.beginSignIn(planUsage = true)
        api.exchangeResult = grantResponse(AuthScopes.scopeString(AuthScopes.IDENTITY_AND_PLAN), nonceOf(url))
        assertFalse("routine sign-in must not force reconsent", url.contains("force_reconsent"))
        val state = c.completeSignIn("cradel://auth/callback?code=abc&state=${stateFrom(url)}")
        assertEquals(ConnectionState.GRANTED, state)
        assertEquals("access-1", store.load()!!.accessToken)
        assertEquals(ModelRoute.ChatGptPlan, c.route(hasByokKey = false))
    }

    @Test
    fun `plan usage requested but not granted becomes not eligible`() = runTest {
        val api = FakeAuthApi()
        val c = controller(api)
        val url = c.beginSignIn(planUsage = true)
        api.exchangeResult = grantResponse(AuthScopes.scopeString(AuthScopes.IDENTITY), nonceOf(url))
        assertEquals(
            ConnectionState.NOT_ELIGIBLE,
            c.completeSignIn("cradel://x?code=abc&state=${stateFrom(url)}"),
        )
    }

    @Test
    fun `state mismatch is rejected and nothing is stored`() = runTest {
        val store = MemorySecureTokenStore()
        val api = FakeAuthApi().apply { exchangeResult = grantResponse("", nonce = null) }
        val c = controller(api, store)
        c.beginSignIn(planUsage = false)
        try {
            c.completeSignIn("cradel://x?code=abc&state=forged")
            fail("expected CSRF rejection")
        } catch (e: AuthException) {
            assertTrue(e.message!!.contains("state"))
        }
        assertNull(store.load())
    }

    @Test
    fun `callback without a sign-in in progress is rejected`() = runTest {
        val c = controller(FakeAuthApi())
        try {
            c.completeSignIn("cradel://x?code=abc&state=s")
            fail("expected rejection")
        } catch (_: AuthException) {
        }
    }

    @Test
    fun `ID token without the request nonce is rejected`() = runTest {
        val api = FakeAuthApi()
        val store = MemorySecureTokenStore()
        val c = controller(api, store)
        val url = c.beginSignIn(planUsage = false)
        api.exchangeResult = grantResponse(AuthScopes.scopeString(AuthScopes.IDENTITY), nonce = "someone-else")
        try {
            c.completeSignIn("cradel://x?code=abc&state=${stateFrom(url)}")
            fail("expected nonce rejection")
        } catch (e: AuthException) {
            assertTrue(e.message!!.contains("nonce"))
        }
        assertNull(store.load())
    }

    @Test
    fun `host id is generated once and reused`() {
        val kv = MemoryKVStore()
        val id = controller(FakeAuthApi(), kv = kv).extAgentHostId()
        assertTrue(id.startsWith("urn:uuid:"))
        assertEquals(id, controller(FakeAuthApi(), kv = kv).extAgentHostId())
    }

    @Test
    fun `route never selects a developer key and prefers the connected plan`() {
        val c = controller(FakeAuthApi())
        assertEquals(ModelRoute.NeedsConnection, c.route(hasByokKey = false))
        assertEquals(ModelRoute.Byok, c.route(hasByokKey = true))
    }

    @Test
    fun `plan limit is recorded as capped and does not fall back to any other route`() {
        val store = MemorySecureTokenStore()
        store.save(TokenSet(accessToken = "a", refreshToken = "r", expiresAtEpochMs = clock.now + 1000, planUsageGranted = true))
        val c = controller(FakeAuthApi(), store)
        assertEquals(ConnectionState.CAPPED_OR_EXHAUSTED, c.onLlmFailure(LlmFailure.Http(429, "limit")))
        assertEquals(ModelRoute.ChatGptPlan, c.route(hasByokKey = false))
    }

    @Test
    fun `transient network failure leaves the state unchanged`() {
        val store = MemorySecureTokenStore()
        store.save(TokenSet(accessToken = "a", expiresAtEpochMs = clock.now + 1000, planUsageGranted = true))
        val c = controller(FakeAuthApi(), store)
        assertEquals(ConnectionState.GRANTED, c.onLlmFailure(LlmFailure.Unreachable("timeout")))
    }

    @Test
    fun `rejected refresh moves to revoked and drops dead credentials`() = runTest {
        val store = MemorySecureTokenStore()
        store.save(TokenSet(accessToken = "old", refreshToken = "r", expiresAtEpochMs = clock.now - 1, planUsageGranted = true))
        val api = FakeAuthApi().apply { refreshResult = { throw RefreshRejectedException("invalid_grant") } }
        val c = controller(api, store)
        assertNull(c.validAccessToken())
        assertEquals(ConnectionState.REVOKED, c.state)
        assertNull(store.load())
    }

    @Test
    fun `logout revokes at OpenAI before clearing local storage`() = runTest {
        val log = OrderLog()
        val store = RecordingTokenStore(MemorySecureTokenStore(), log)
        store.save(TokenSet(accessToken = "a", refreshToken = "refresh-9", expiresAtEpochMs = clock.now + 1000))
        val api = FakeAuthApi(log)
        val c = controller(api, store)
        val result = c.logout()
        assertEquals(listOf("revoke", "clear"), log.events)
        assertEquals(listOf("refresh-9"), api.revokedTokens)
        assertTrue(result.revokedAtProvider)
        assertEquals(ConnectionState.SIGNED_OUT, c.state)
    }

    @Test
    fun `logout still clears local tokens when revocation fails`() = runTest {
        val log = OrderLog()
        val inner = MemorySecureTokenStore()
        val store = RecordingTokenStore(inner, log)
        store.save(TokenSet(accessToken = "a", refreshToken = "r", expiresAtEpochMs = clock.now + 1000))
        val api = FakeAuthApi(log).apply { revokeResult = { throw java.io.IOException("offline") } }
        val result = controller(api, store).logout()
        assertFalse(result.revokedAtProvider)
        assertEquals(listOf("revoke", "clear"), log.events)
        assertNull(inner.load())
    }
}
