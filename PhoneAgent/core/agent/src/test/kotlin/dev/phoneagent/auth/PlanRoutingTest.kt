package dev.phoneagent.auth

import dev.phoneagent.data.AppSettings
import dev.phoneagent.llm.BackendKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlanRoutingTest {
    @Test
    fun `plan route runs only when granted`() {
        assertNull(PlanRouting.refusal(BackendKind.CHATGPT_PLAN, ConnectionState.GRANTED))
    }

    @Test
    fun `every other state refuses with its own recovery message and no fallback`() {
        for (state in listOf(
            ConnectionState.SIGNED_OUT,
            ConnectionState.CAPPED_OR_EXHAUSTED,
            ConnectionState.NOT_ELIGIBLE,
            ConnectionState.REVOKED,
        )) {
            assertEquals(state.recovery, PlanRouting.refusal(BackendKind.CHATGPT_PLAN, state))
        }
    }

    @Test
    fun `other backends are never refused by the plan rule`() {
        for (kind in BackendKind.entries.filter { it != BackendKind.CHATGPT_PLAN }) {
            for (state in ConnectionState.entries) {
                assertNull(PlanRouting.refusal(kind, state))
            }
        }
    }

    @Test
    fun `the default backend is not the ChatGPT plan`() {
        assertEquals(BackendKind.LLAMA_SERVER, AppSettings().backendKind)
    }

    @Test
    fun `ChatGPT plan is configured only once endpoints and client id are real`() {
        assertEquals(false, AuthConfig().isConfigured)
        assertEquals(false, AuthConfig(clientId = "real-id").isConfigured)
        assertEquals(true, AuthConfig(clientId = "real-id", endpointsVerified = true).isConfigured)
    }
}
