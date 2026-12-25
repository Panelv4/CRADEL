package dev.phoneagent.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthScreenModelTest {
    @Test
    fun `signed out and configured offers connect on both tabs`() {
        val login = AuthScreenModel.build(AuthTab.LOG_IN, ConnectionState.SIGNED_OUT, signedIn = false, configured = true)
        val signup = AuthScreenModel.build(AuthTab.SIGN_UP, ConnectionState.SIGNED_OUT, signedIn = false, configured = true)
        assertEquals(PrimaryAction.CONNECT, login.primary)
        assertEquals(PrimaryAction.CONNECT, signup.primary)
        assertEquals("Log in with ChatGPT", login.primaryLabel)
        assertEquals("Create account with ChatGPT", signup.primaryLabel)
        assertFalse(login.showSignOut)
    }

    @Test
    fun `signed out and not configured is unavailable, never a dead connect button`() {
        for (tab in AuthTab.entries) {
            val m = AuthScreenModel.build(tab, ConnectionState.SIGNED_OUT, signedIn = false, configured = false)
            assertEquals(PrimaryAction.UNAVAILABLE, m.primary)
            assertTrue(m.note.contains("API key"))
        }
    }

    @Test
    fun `granted connection shows no primary action but allows sign out`() {
        val m = AuthScreenModel.build(AuthTab.LOG_IN, ConnectionState.GRANTED, signedIn = true, configured = true)
        assertEquals(PrimaryAction.NONE, m.primary)
        assertTrue(m.showSignOut)
    }

    @Test
    fun `revoked or expired connection offers reconnect when configured`() {
        val m = AuthScreenModel.build(AuthTab.LOG_IN, ConnectionState.REVOKED, signedIn = true, configured = true)
        assertEquals(PrimaryAction.RECONNECT, m.primary)
        assertEquals("Reconnect with ChatGPT", m.primaryLabel)
        assertTrue(m.showSignOut)
    }

    @Test
    fun `revoked connection without configuration is unavailable`() {
        val m = AuthScreenModel.build(AuthTab.LOG_IN, ConnectionState.REVOKED, signedIn = true, configured = false)
        assertEquals(PrimaryAction.UNAVAILABLE, m.primary)
    }

    @Test
    fun `plan limit and not eligible show their recovery note`() {
        for (state in listOf(ConnectionState.CAPPED_OR_EXHAUSTED, ConnectionState.NOT_ELIGIBLE)) {
            val m = AuthScreenModel.build(AuthTab.LOG_IN, state, signedIn = true, configured = true)
            assertEquals(state.recovery, m.note)
        }
    }
}
