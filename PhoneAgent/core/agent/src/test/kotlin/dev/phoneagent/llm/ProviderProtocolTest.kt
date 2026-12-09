package dev.phoneagent.llm

import dev.phoneagent.data.ProviderTemplates
import org.junit.Assert.assertEquals
import org.junit.Test

/** Protocol selection from the base URL — provider switching's single source of truth. */
class ProviderProtocolTest {

    @Test
    fun `gemini host with the native path selects the Gemini protocol`() {
        assertEquals(
            ProviderProtocol.GEMINI,
            ProviderProtocol.fromBaseUrl("https://generativelanguage.googleapis.com/v1beta"),
        )
        assertEquals(
            ProviderProtocol.GEMINI,
            ProviderProtocol.fromBaseUrl("https://generativelanguage.googleapis.com/v1beta/"),
        )
        assertEquals(
            ProviderProtocol.GEMINI,
            ProviderProtocol.fromBaseUrl("http://GENERATIVELANGUAGE.googleapis.com/v1beta"),
        )
        assertEquals(
            ProviderProtocol.GEMINI,
            ProviderProtocol.fromBaseUrl("https://generativelanguage.googleapis.com"),
        )
    }

    @Test
    fun `google's own openai-compat layer stays on the openai protocol`() {
        assertEquals(
            ProviderProtocol.OPENAI_COMPAT,
            ProviderProtocol.fromBaseUrl("https://generativelanguage.googleapis.com/v1beta/openai"),
        )
        assertEquals(
            ProviderProtocol.OPENAI_COMPAT,
            ProviderProtocol.fromBaseUrl("https://generativelanguage.googleapis.com/v1beta/openai/"),
        )
    }

    @Test
    fun `everything else is openai-compatible`() {
        assertEquals(
            ProviderProtocol.OPENAI_COMPAT,
            ProviderProtocol.fromBaseUrl("https://openrouter.ai/api/v1"),
        )
        assertEquals(
            ProviderProtocol.OPENAI_COMPAT,
            ProviderProtocol.fromBaseUrl("http://127.0.0.1:8080/v1"),
        )
        assertEquals(ProviderProtocol.OPENAI_COMPAT, ProviderProtocol.fromBaseUrl(""))
        assertEquals(ProviderProtocol.OPENAI_COMPAT, ProviderProtocol.fromBaseUrl("not a url at all"))
    }

    @Test
    fun `gemini template maps to the gemini protocol`() {
        val gemini = ProviderTemplates.ALL.first { it.label == "Google Gemini" }
        assertEquals(ProviderProtocol.GEMINI, ProviderProtocol.fromBaseUrl(gemini.baseUrl))
        assertEquals("gemini-3.1-flash-lite", gemini.modelName)
    }
}
