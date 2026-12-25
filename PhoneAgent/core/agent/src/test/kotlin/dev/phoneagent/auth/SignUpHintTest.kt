package dev.phoneagent.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignUpHintTest {
    private val config = AuthConfig(clientId = "test-client", endpointsVerified = true)

    @Test
    fun `sign up adds screen_hint signup`() {
        val url = config.authorizeUrl(state = "s", codeChallenge = "c", planUsage = true, signUp = true)
        assertTrue(url.contains("screen_hint=signup"))
    }

    @Test
    fun `log in does not add screen_hint`() {
        val url = config.authorizeUrl(state = "s", codeChallenge = "c", planUsage = true)
        assertFalse(url.contains("screen_hint"))
    }

    @Test
    fun `routine sign-in never requests forced reconsent`() {
        val url = config.authorizeUrl(state = "s", codeChallenge = "c", planUsage = true, signUp = true)
        assertFalse(url.contains("force_reconsent"))
    }
}
