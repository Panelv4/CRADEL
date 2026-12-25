package dev.phoneagent.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdTokenVerifierTest {
    private val now = 1_800_000_000_000L
    private val okClaims = """{"iss":"https://auth.openai.com","aud":"test-client","exp":${now / 1000 + 600},"sub":"user-1","email":"a@b.c"}"""
    private val allow = SignatureVerifier { true }

    private fun verify(claims: String, sig: SignatureVerifier = allow) =
        IdTokenVerifier.verify(fakeJwt(claims), "test-client", null, now, sig)

    @Test
    fun `valid token with good claims and signature is accepted`() {
        val r = verify(okClaims)
        assertTrue(r is IdTokenResult.Valid)
        assertEquals("user-1", (r as IdTokenResult.Valid).subject)
    }

    @Test
    fun `wrong issuer audience or expiry is rejected`() {
        assertTrue(verify(okClaims.replace("https://auth.openai.com", "https://evil.example")) is IdTokenResult.Invalid)
        assertTrue(verify(okClaims.replace("\"test-client\"", "\"other\"")) is IdTokenResult.Invalid)
        assertTrue(verify(okClaims.replace("${now / 1000 + 600}", "${now / 1000 - 3600}")) is IdTokenResult.Invalid)
    }

    @Test
    fun `unsigned token is rejected by the fail-closed default`() {
        assertTrue(verify(okClaims, FailClosedSignatureVerifier) is IdTokenResult.Invalid)
    }

    @Test
    fun `malformed JWT is rejected`() {
        assertTrue(IdTokenVerifier.verify("not-a-jwt", "test-client", null, now, allow) is IdTokenResult.Invalid)
    }
}
