package dev.phoneagent.agent

import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.data.AppSettings
import dev.phoneagent.data.ProviderProfile
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.ProviderProtocol
import dev.phoneagent.llm.RateLimitFallbackBackend
import dev.phoneagent.llm.createBackend
import kotlinx.coroutines.flow.first

/** Wraps [primary] with the user's optional fallback provider (Settings → Providers). */
fun withRateLimitFallback(
    primary: LlmBackend,
    settings: AppSettings,
    readTimeoutMs: Long = 180_000,
    schema: Boolean = settings.schemaConstrained,
): LlmBackend = RateLimitFallbackBackend(primary) {
    val app = PhoneAgentApp.instance
    val profile = app.settings.providers.first()
        .firstOrNull { it.id == settings.fallbackProviderId }
        ?.takeIf { it.baseUrl != settings.baseUrl || it.modelName != settings.modelName }
        ?: return@RateLimitFallbackBackend null
    val apiKey = app.keys.loadApiKey(profile.id)
    val effort = dev.phoneagent.llm.resolveReasoningEffort(settings.reasoningEffort, profile.modelName)
    val backend = createBackend(
        protocol = ProviderProtocol.fromBaseUrl(profile.baseUrl),
        baseUrl = profile.baseUrl,
        apiKey = apiKey,
        modelName = profile.modelName,
        localOnly = settings.localOnly,
        schemaEnabled = schema,
        reasoningEffort = effort,
        readTimeoutMs = readTimeoutMs,
    )
    RateLimitFallbackBackend.Fallback(
        backend,
        allowsImages = profile.kind == ProviderProfile.Kind.LOCAL || profile.screenshotsConsented,
    )
}
