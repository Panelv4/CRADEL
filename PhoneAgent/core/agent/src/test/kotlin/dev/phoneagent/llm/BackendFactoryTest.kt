package dev.phoneagent.llm

import org.junit.Assert.assertTrue
import org.junit.Test

/** Provider switching's single switch point: protocol → concrete backend. */
class BackendFactoryTest {

    @Test
    fun `gemini protocol constructs the Gemini backend`() {
        val backend = createBackend(
            protocol = ProviderProtocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "k",
            modelName = "gemini-3.1-flash-lite",
            localOnly = false,
        )
        assertTrue(
            "expected GeminiBackend but was ${backend::class.simpleName}",
            backend is GeminiBackend,
        )
        assertTrue(backend.description.contains("gemini-3.1-flash-lite"))
    }

    @Test
    fun `openai-compatible protocol constructs the OpenAI backend with all flags`() {
        val backend = createBackend(
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "http://127.0.0.1:8080/v1",
            apiKey = null,
            modelName = "m",
            localOnly = true,
            grammar = "root ::= \"x\"",
            schemaEnabled = false,
            toolCallsEnabled = true,
            readTimeoutMs = 5_000,
        )
        assertTrue(
            "expected OpenAiCompatBackend but was ${backend::class.simpleName}",
            backend is OpenAiCompatBackend,
        )
    }

    @Test
    fun `gemini protocol drops the llama-only grammar instead of failing`() {
        // A GBNF grammar configured alongside a Gemini profile must not break the run:
        // the factory drops it (no GBNF equivalent on the Gemini wire format).
        val backend = createBackend(
            protocol = ProviderProtocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "k",
            modelName = "gemini-3.1-flash-lite",
            localOnly = false,
            grammar = "root ::= \"x\"",
        )
        assertTrue(backend is GeminiBackend)
    }
}
