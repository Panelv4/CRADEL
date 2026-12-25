package dev.phoneagent.auth

import kotlinx.serialization.Serializable

/**
 * Registration values for the OpenAI OAuth client.
 *
 * The client id and redirect URI are issued by OpenAI when the app is registered; they are NOT
 * secrets but MUST be filled in per build before the flow can run.
 *
 * TODO(client-registration): plug in the OpenAI-issued CLIENT_ID and REDIRECT_URI for this app.
 *   - Android redirect URI: a registered deep link, e.g. `cradel://auth/callback`.
 *   - Windows redirect URI: a loopback URL handled by a local HTTP server, e.g.
 *     `http://127.0.0.1:8765/callback` (the port is chosen at runtime; register the whole
 *     `http://127.0.0.1/callback` loopback family).
 *   Self-serve plan-usage access is for open-source / local projects; closed-source commercial
 *   builds require OpenAI approval via their interest form.
 */
@Serializable
data class AuthConfig(
    /** OpenAI OAuth client id. TODO: replace with the registered value. */
    val clientId: String = "__TODO_OPENAI_CLIENT_ID__",
    /** Registered redirect URI. Overridden per-platform at runtime. */
    val redirectUri: String = "cradel://auth/callback",
    /** OpenID authorize endpoint. */
    val authorizeEndpoint: String = "https://auth.openai.com/authorize",
    /** OAuth2 token endpoint. TODO: confirm the exact production path with OpenAI docs. */
    val tokenEndpoint: String = "https://auth.openai.com/oauth/token",
    /** OAuth2 revocation endpoint. TODO: confirm the exact production path. */
    val revokeEndpoint: String = "https://auth.openai.com/oauth/revoke",
    /** OpenAI Responses API base used for plan-usage inference. */
    val responsesEndpoint: String = "https://api.openai.com/v1/responses",
    /** Model used for plan-usage Responses API calls. TODO: pick the right ChatGPT-plan model. */
    val planUsageModel: String = "gpt-5",
    /** Stable per-install host id (`urn:uuid:...`). Populated at first launch. */
    val extAgentHostId: String = "",
    /**
     * TODO(client-registration): flip to true only after the authorize/token/revoke endpoints
     * above are confirmed against OpenAI's documentation AND the client id is registered.
     */
    val endpointsVerified: Boolean = false,
) {
    /**
     * True only when sign-in can actually work in this build. Until then the "Connect with
     * ChatGPT" option stays hidden from the UI rather than shown as a dead button.
     */
    val isConfigured: Boolean
        get() = endpointsVerified && clientId.isNotBlank() && !clientId.startsWith("__TODO")

    /** Scopes to request for a given plan-usage intent. */
    fun scopesFor(planUsage: Boolean): List<String> =
        if (planUsage) AuthScopes.IDENTITY_AND_PLAN else AuthScopes.IDENTITY

    /**
     * Build the OAuth2 authorize URL.
     *
     * Note: `force_reconsent=true` is deliberately NOT set — routine sign-ins stay seamless.
     * `prompt=consent` should only be requested when the user explicitly re-authorizes plan
     * usage after having toggled it off.
     */
    fun authorizeUrl(
        state: String,
        codeChallenge: String,
        planUsage: Boolean,
        nonce: String? = null,
        signUp: Boolean = false,
    ): String {
        val params = linkedMapOf(
            "response_type" to "code",
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "scope" to AuthScopes.scopeString(scopesFor(planUsage)),
            "state" to state,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
        )
        nonce?.let { params["nonce"] = it }
        // TODO(client-registration): confirm OpenAI's accepted hint for the account-creation page.
        if (signUp) params["screen_hint"] = "signup"
        val query = params.entries.joinToString("&") { (k, v) ->
            "${encode(k)}=${encode(v)}"
        }
        return "$authorizeEndpoint?$query"
    }

    companion object {
        fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
    }
}
