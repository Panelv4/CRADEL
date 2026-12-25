package dev.phoneagent.auth

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dynamic registration: first sign-in, the issued client id, loopback redirect, revocation. */
class AuthRegistrationTest {
    private val clock = FakeClock()
    private val prod = AuthConfig.production()
    private val hostId = "urn:uuid:11111111-2222-3333-4444-555555555555"

    private fun controller(api: FakeAuthApi, kv: KVStore = MemoryKVStore()) = AuthController(
        config = prod,
        tokens = MemorySecureTokenStore(),
        kv = kv,
        api = api,
        clock = clock,
        signature = SignatureVerifier { true },
    )

    private fun claims(aud: String, nonce: String) =
        """{"iss":"https://auth.openai.com","aud":"$aud","exp":${clock.now / 1000 + 600},"sub":"u1","nonce":"$nonce"}"""

    private fun response(aud: String, nonce: String) = TokenResponse(
        accessToken = "access-1",
        refreshToken = "refresh-1",
        idToken = fakeJwt(claims(aud, nonce)),
        expiresInSeconds = 3600,
        scope = AuthScopes.scopeString(AuthScopes.IDENTITY_AND_PLAN),
    )

    @Test
    fun `first sign-in registers with the dynamic client, host id, resource and loopback redirect`() {
        val url = prod.authorizeUrl(
            state = "s",
            codeChallenge = "c",
            planUsage = true,
            nonce = "n",
            clientId = AuthConfig.REGISTRATION_CLIENT_ID,
            redirectUri = "http://127.0.0.1:4321/auth/callback",
            extAgentHostId = hostId,
        )
        assertTrue(url.startsWith("https://auth.openai.com/api/accounts/authorize?"))
        assertTrue(url.contains("client_id=dynamic_agent_client"))
        assertTrue(url.contains("agent_name_hint=CRADEL"))
        assertTrue(url.contains("ext_agent_host_id=urn%3Auuid%3A"))
        assertTrue(url.contains("resource=https%3A%2F%2Fapi.openai.com%2Fv1"))
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A4321%2Fauth%2Fcallback"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertFalse(url.contains("force_reconsent"))
    }

    @Test
    fun `reauthorization with an issued client id omits the name hint`() {
        val url = prod.authorizeUrl(
            state = "s",
            codeChallenge = "c",
            planUsage = true,
            clientId = "oaiapp_issued",
            redirectUri = "http://127.0.0.1:4321/auth/callback",
            extAgentHostId = hostId,
        )
        assertTrue(url.contains("client_id=oaiapp_issued"))
        assertFalse(url.contains("agent_name_hint"))
    }

    @Test
    fun `identity-only sign-in does not request the resource`() {
        val url = prod.authorizeUrl(state = "s", codeChallenge = "c", planUsage = false)
        assertFalse(url.contains("resource="))
        assertFalse(url.contains("chatgpt.tokens.use.direct"))
    }

    @Test
    fun `the issued client id from the callback is used for the exchange and saved`() = runTest {
        val api = FakeAuthApi()
        val kv = MemoryKVStore()
        val c = controller(api, kv)
        assertNull(kv.getString(AuthController.KEY_CLIENT_ID))
        val url = c.beginSignIn(planUsage = true, redirectUri = "http://127.0.0.1:4321/auth/callback")
        val state = Pkce.parseRedirect(url)["state"]!!
        val nonce = Pkce.parseRedirect(url)["nonce"]!!
        api.exchangeResult = response(aud = "oaiapp_issued", nonce = nonce)

        val result = c.completeSignIn(
            "http://127.0.0.1:4321/auth/callback?code=abc&state=$state&client_id=oaiapp_issued",
        )

        assertEquals(ConnectionState.GRANTED, result)
        assertEquals(listOf("oaiapp_issued"), api.exchangedClientIds)
        assertEquals("oaiapp_issued", kv.getString(AuthController.KEY_CLIENT_ID))
        assertEquals("oaiapp_issued", c.clientId())
    }

    @Test
    fun `logout revokes with the issued client id`() = runTest {
        val api = FakeAuthApi()
        val kv = MemoryKVStore()
        val c = controller(api, kv)
        val url = c.beginSignIn(planUsage = true, redirectUri = "http://127.0.0.1:4321/auth/callback")
        val state = Pkce.parseRedirect(url)["state"]!!
        val nonce = Pkce.parseRedirect(url)["nonce"]!!
        api.exchangeResult = response(aud = "oaiapp_issued", nonce = nonce)
        c.completeSignIn("http://127.0.0.1:4321/auth/callback?code=abc&state=$state&client_id=oaiapp_issued")

        val result = c.logout()

        assertTrue(result.revokedAtProvider)
        assertEquals(listOf("oaiapp_issued"), api.revokedClientIds)
        assertEquals(listOf("refresh-1"), api.revokedTokens)
    }
}
