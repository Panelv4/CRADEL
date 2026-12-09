package dev.phoneagent.llm

/**
 * Single switch point from [ProviderProtocol] to a concrete [LlmBackend], so the agent
 * runtime, the settings Test button and the chat screen cannot disagree about which
 * wire protocol a profile speaks. Provider switching in Settings = activate another
 * profile; its base URL picks the backend here.
 */
fun createBackend(
    protocol: ProviderProtocol,
    baseUrl: String,
    apiKey: String?,
    modelName: String,
    localOnly: Boolean,
    /** Optional GBNF grammar (llama.cpp only) — dropped for protocols without it. */
    grammar: String? = null,
    schemaEnabled: Boolean = true,
    toolCallsEnabled: Boolean = false,
    readTimeoutMs: Long = 180_000,
): LlmBackend = when (protocol) {
    ProviderProtocol.OPENAI_COMPAT -> OpenAiCompatBackend(
        baseUrl = baseUrl,
        apiKey = apiKey,
        modelName = modelName,
        localOnly = localOnly,
        grammar = grammar,
        schemaEnabled = schemaEnabled,
        toolCallsEnabled = toolCallsEnabled,
        readTimeoutMs = readTimeoutMs,
    )

    // GBNF is llama.cpp-specific with no Gemini equivalent — dropped here rather than
    // silently ignored downstream. Everything else maps 1:1.
    ProviderProtocol.GEMINI -> GeminiBackend(
        baseUrl = baseUrl,
        apiKey = apiKey,
        modelName = modelName,
        localOnly = localOnly,
        schemaEnabled = schemaEnabled,
        toolCallsEnabled = toolCallsEnabled,
        readTimeoutMs = readTimeoutMs,
    )
}
