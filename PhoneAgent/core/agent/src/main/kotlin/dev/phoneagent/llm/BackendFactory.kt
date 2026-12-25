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
    /** OpenAI-compatible only; see [resolveReasoningEffort]. */
    reasoningEffort: String? = null,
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
        reasoningEffort = reasoningEffort,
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

/**
 * The optional provider flag: "low" / "medium" / "high" are sent as-is, "off" sends
 * nothing, and blank (default) sends "low" only to gpt-oss reasoning models.
 */
fun resolveReasoningEffort(setting: String, modelName: String): String? =
    when (val value = setting.trim().lowercase()) {
        "low", "medium", "high" -> value
        "" -> "low".takeIf { "gpt-oss" in modelName.lowercase() }
        else -> null
    }

/**
 * "Connect with ChatGPT" backend ([BackendKind.CHATGPT_PLAN]): Responses API with the signed-in
 * user's token. Callers must check [dev.phoneagent.auth.PlanRouting.refusal] first; this factory
 * does not itself check connection state.
 */
fun createChatGptPlanBackendFor(
    config: dev.phoneagent.auth.AuthConfig,
    tokenProvider: suspend () -> String?,
): LlmBackend = ChatGptResponsesBackend(config = config, tokenProvider = tokenProvider)
