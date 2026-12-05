package dev.phoneagent.llm

/**
 * P2-2: one round-trip against an endpoint, using EXACTLY the values of the
 * profile under test (URL, model, key). Extracted from the settings card so
 * the behavior is unit-testable against a local fake server and so every
 * profile's Test button can share it (P2-3).
 *
 * Failure messages never include the API key (R10).
 */
object EndpointTester {

    sealed interface Outcome {
        data class Connected(val reply: String) : Outcome
        data class Unreachable(val message: String) : Outcome
    }

    suspend fun test(
        baseUrl: String,
        modelName: String,
        localOnly: Boolean,
        apiKey: String?,
    ): Outcome {
        val verdict = LocalOnlyPolicy.check(baseUrl, localOnly)
        if (verdict is EndpointVerdict.Blocked) {
            return Outcome.Unreachable(verdict.reason)
        }
        return try {
            val backend = OpenAiCompatBackend(
                baseUrl = baseUrl,
                apiKey = apiKey,
                modelName = modelName,
                localOnly = localOnly,
            )
            val response = backend.complete(
                messages = listOf(ChatMessage.user("Reply with the single word: ok")),
                temperature = 0.0,
                maxTokens = 8,
            )
            val text = response.choices.firstOrNull()?.message?.content
            if (text != null) {
                Outcome.Connected(text.trim().take(60))
            } else {
                Outcome.Unreachable("Reached the server, but it returned no choices.")
            }
        } catch (e: LlmFailure) {
            Outcome.Unreachable(e.message ?: "The endpoint rejected the request.")
        } catch (e: Exception) {
            Outcome.Unreachable("Unexpected error: ${e.message}")
        }
    }
}
