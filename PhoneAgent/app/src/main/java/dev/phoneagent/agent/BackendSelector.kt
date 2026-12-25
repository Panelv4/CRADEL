package dev.phoneagent.agent

import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.auth.GatedBackend
import dev.phoneagent.auth.PlanRouting
import dev.phoneagent.auth.guestCapGate
import dev.phoneagent.data.AppSettings
import dev.phoneagent.llm.BackendKind
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.ProviderProtocol
import dev.phoneagent.llm.createBackend
import dev.phoneagent.llm.createChatGptPlanBackendFor
import dev.phoneagent.llm.resolveReasoningEffort
import dev.phoneagent.llm.runRefusal

/**
 * The one place that turns settings into an [LlmBackend] for a run, a chat turn, or a voice/visual
 * request. Every call site goes through here so the rules cannot drift between them:
 *
 *  - [BackendKind.CHATGPT_PLAN] uses the ChatGPT plan route ONLY when the connection is `granted`
 *    ([refusal] says why otherwise). It never falls back to BYOK, a rate-limit fallback provider,
 *    or any bundled developer key.
 *  - Local backends are never capped.
 *  - Cloud/BYOK backends are capped for guests (no sign-in and no own key) by the daily guest
 *    allowance. Each call to [create] is one action; the first model call spends the unit.
 */
object BackendSelector {

    /** User-facing reason to refuse a run/turn before any model call, or null when it may proceed. */
    fun refusal(settings: AppSettings): String? =
        settings.backendKind.runRefusal()
            ?: PlanRouting.refusal(settings.backendKind, PhoneAgentApp.instance.auth.controller.state)

    /**
     * Build the backend for [settings] (which must already carry the active provider's baseUrl and
     * modelName). [withFallback] adds the user's optional 429 fallback provider; it is never added
     * to the ChatGPT plan route.
     */
    fun create(
        settings: AppSettings,
        apiKey: String?,
        grammar: String? = null,
        schemaEnabled: Boolean = settings.schemaConstrained,
        toolCallsEnabled: Boolean = false,
        readTimeoutMs: Long = 180_000,
        withFallback: Boolean = false,
    ): LlmBackend {
        val auth = PhoneAgentApp.instance.auth
        if (settings.backendKind == BackendKind.CHATGPT_PLAN) {
            return GatedBackend(
                inner = createChatGptPlanBackendFor(auth.config) { auth.controller.validAccessToken() },
                gate = {},
                onFailure = { auth.controller.onLlmFailure(it) },
                onSuccess = { auth.controller.onRequestSucceeded() },
            )
        }
        val base = createBackend(
            protocol = ProviderProtocol.fromBaseUrl(settings.baseUrl),
            baseUrl = settings.baseUrl,
            apiKey = apiKey,
            modelName = settings.modelName,
            localOnly = settings.localOnly,
            grammar = grammar,
            schemaEnabled = schemaEnabled,
            toolCallsEnabled = toolCallsEnabled,
            readTimeoutMs = readTimeoutMs,
            reasoningEffort = resolveReasoningEffort(settings.reasoningEffort, settings.modelName),
        )
        val chain = if (withFallback) withRateLimitFallback(base, settings, readTimeoutMs, schemaEnabled) else base
        if (settings.backendKind.isLocal) return chain
        return GatedBackend(
            inner = chain,
            gate = guestCapGate(
                limiter = auth.limiter,
                isSignedIn = auth.isSignedIn(),
                hasOwnKey = !apiKey.isNullOrBlank(),
            ),
        )
    }
}
