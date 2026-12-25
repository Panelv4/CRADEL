package dev.phoneagent.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PkceTest {
    @Test
    fun `S256 challenge matches the RFC 7636 appendix B vector`() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challenge(verifier))
    }

    @Test
    fun `generated verifier is url-safe and long enough`() {
        val v = Pkce.generateVerifier()
        assertTrue(v.length in 43..128)
        assertTrue(v.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    @Test
    fun `each generated request gets a fresh verifier and state`() {
        val a = Pkce.generate()
        val b = Pkce.generate()
        assertNotEquals(a.codeVerifier, b.codeVerifier)
        assertNotEquals(a.state, b.state)
        assertEquals(Pkce.challenge(a.codeVerifier), a.codeChallenge)
        assertEquals("S256", a.method)
    }

    @Test
    fun `state verification rejects missing, empty and mismatched values`() {
        assertTrue(Pkce.verifyState("abc", "abc"))
        assertFalse(Pkce.verifyState("abc", "abd"))
        assertFalse(Pkce.verifyState("abc", null))
        assertFalse(Pkce.verifyState("", ""))
    }

    @Test
    fun `redirect parsing extracts code and state`() {
        val parsed = Pkce.parseRedirect("cradel://auth/callback?code=a%2Fb&state=xyz")
        assertEquals("a/b", parsed["code"])
        assertEquals("xyz", parsed["state"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun `verifier shorter than 16 bytes of entropy is refused`() {
        Pkce.generateVerifier(8)
    }
}
