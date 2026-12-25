package dev.phoneagent.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionStateTest {
    private fun next(s: ConnectionState, e: ConnectionEvent) = ConnectionStateMachine.next(s, e)

    @Test
    fun `401 moves a connection to revoked`() {
        assertEquals(ConnectionState.REVOKED, next(ConnectionState.GRANTED, ConnectionEvent.HttpError(401)))
    }

    @Test
    fun `429 and 402 move to capped or exhausted`() {
        assertEquals(ConnectionState.CAPPED_OR_EXHAUSTED, next(ConnectionState.GRANTED, ConnectionEvent.HttpError(429)))
        assertEquals(ConnectionState.CAPPED_OR_EXHAUSTED, next(ConnectionState.GRANTED, ConnectionEvent.HttpError(402)))
    }

    @Test
    fun `403 with an eligibility message moves to not eligible`() {
        val body = """{"error":{"code":"not_eligible","message":"plan not eligible"}}"""
        assertEquals(ConnectionState.NOT_ELIGIBLE, next(ConnectionState.GRANTED, ConnectionEvent.HttpError(403, body)))
    }

    @Test
    fun `403 without eligibility wording is treated as revoked`() {
        assertEquals(ConnectionState.REVOKED, next(ConnectionState.GRANTED, ConnectionEvent.HttpError(403, "forbidden")))
    }

    @Test
    fun `transient errors never change the state`() {
        assertNull(next(ConnectionState.GRANTED, ConnectionEvent.HttpError(500)))
        assertNull(next(ConnectionState.GRANTED, ConnectionEvent.HttpError(503)))
    }

    @Test
    fun `rejected refresh moves to revoked`() {
        assertEquals(ConnectionState.REVOKED, next(ConnectionState.GRANTED, ConnectionEvent.RefreshRejected))
    }

    @Test
    fun `sign-in without the plan grant when requested is not eligible`() {
        assertEquals(
            ConnectionState.NOT_ELIGIBLE,
            next(ConnectionState.SIGNED_OUT, ConnectionEvent.SignedIn(planUsageGranted = false, planUsageRequested = true)),
        )
    }

    @Test
    fun `identity-only sign-in is granted`() {
        assertEquals(
            ConnectionState.GRANTED,
            next(ConnectionState.SIGNED_OUT, ConnectionEvent.SignedIn(planUsageGranted = false, planUsageRequested = false)),
        )
    }

    @Test
    fun `a successful request restores granted but never from signed out`() {
        assertEquals(ConnectionState.GRANTED, next(ConnectionState.CAPPED_OR_EXHAUSTED, ConnectionEvent.RequestSucceeded))
        assertNull(next(ConnectionState.SIGNED_OUT, ConnectionEvent.RequestSucceeded))
    }

    @Test
    fun `logout always returns to signed out`() {
        for (s in ConnectionState.entries) {
            assertEquals(ConnectionState.SIGNED_OUT, next(s, ConnectionEvent.LoggedOut))
        }
    }

    @Test
    fun `every state has a recovery message`() {
        for (s in ConnectionState.entries) assertTrue(s.recovery.isNotBlank())
    }
}
