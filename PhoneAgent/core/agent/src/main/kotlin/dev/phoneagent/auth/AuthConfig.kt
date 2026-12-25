package dev.phoneagent.auth

import kotlinx.serialization.Serializable

/**
 * OpenAI "Sign in with ChatGPT" configuration for the open-source (dynamic registration) flow.
 *
 * Endpoints are from OpenAI's developer docs (developers.openai.com/siwc). First sign-in uses
 * [REGISTRATION_CLIENT_ID]; OpenAI returns the client id to save for this install, and later
 * sign-ins reuse it. The redirect is an HTTP loopback URL on 127.0.0.1 whose port is chosen per
 * attempt (see the app's LoopbackCallbackServer).
 *
 * TODO(client-registration): self-serve registration is for open-source / local projects. A
 *   closed-source commercial build needs OpenAI approval through their interest form first.
 * TODO(openai-docs): the docs show the callback path as both `/callback` and `/auth/callback`;
 *   this build uses [LOOPBACK_PATH] = `/auth/callback`. Confirm against a live registration.
 * TODO(openai-docs): `screen_hint=signup` for the account-creation page is not in the docs we
 *   verified against. Confirm it is accepted, or remove it.
 */
@Serializable
data class AuthConfig(
    /** Client id used for the first registration; a saved issued id replaces it afterwards. */
    val clientId: String = REGISTRATION_CLIENT_ID,
    /** Loopback redirect for this attempt. The app sets it to the real port at runtime. */
    val redirectUri: String = "http://127.0.0.1$LOOPBACK_PATH",
    /** Authorization endpoint (OpenAI docs). */
    val authorizeEndpoint: String = "https://auth.openai.com/api/accounts/authorize",
    /** Token endpoint (OpenAI docs). */
    val tokenEndpoint: String = "https://auth.openai.com/api/accounts/oauth/token",
    /** Revocation endpoint (OpenAI docs). */
    val revokeEndpoint: String = "https://auth.openai.com/api/accounts/oauth/revoke",
    /** Resource indicator sent with authorize, token and refresh requests (RFC 8707). */
    val resource: String = RESOURCE,
    /** OpenAI Responses API base used for plan-usage inference. */
    val responsesEndpoint: String = "https://api.openai.com/v1/responses",
    /** Model used for plan-usage Responses API calls. TODO: pick the right ChatGPT-plan model. */
    val planUsageModel: String = "gpt-5",
    /** Stable per-install host id (`urn:uuid:...`). Populated at first launch. */
    val extAgentHostId: String = "",
    /**
     * True once the endpoints above were checked against OpenAI's docs. The app production config
     * ([production]) sets this. Tests and defaults keep it false so nothing claims to be live.
     */
    val endpointsVerified: Boolean = false,
) {
    /** True only when sign-in can actually work in this build. */
    val isConfigured: Boolean
        get() = endpointsVerified && clientId.isNotBlank()

    /** Scopes to request for a given plan-usage intent. */
    fun scopesFor(planUsage: Boolean): List<String> =
        if (planUsage) AuthScopes.IDENTITY_AND_PLAN else AuthScopes.IDENTITY

    /**
     * Build the OAuth2 authorize URL.
     *
     * `force_reconsent=true` is deliberately NOT set: routine sign-ins stay seamless. The
     * `agent_name_hint` is sent only on the first (dynamic-registration) request, and
     * `resource` only when plan usage is requested.
     */
    fun authorizeUrl(
        state: String,
        codeChallenge: String,
        planUsage: Boolean,
        nonce: String? = null,
        signUp: Boolean = false,
        clientId: String = this.clientId,
        redirectUri: String = this.redirectUri,
        extAgentHostId: String? = null,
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
        if (planUsage) params["resource"] = resource
        nonce?.let { params["nonce"] = it }
        extAgentHostId?.takeIf { it.isNotBlank() }?.let { params["ext_agent_host_id"] = it }
        if (clientId == REGISTRATION_CLIENT_ID) params["agent_name_hint"] = AGENT_NAME
        if (signUp) params["screen_hint"] = "signup"
        val query = params.entries.joinToString("&") { (k, v) ->
            "${encode(k)}=${encode(v)}"
        }
        return "$authorizeEndpoint?$query"
    }

    companion object {
        /** Sent as client_id for a first-time registration. Not a credential; never saved. */
        const val REGISTRATION_CLIENT_ID = "dynamic_agent_client"

        /** Name shown to the user on OpenAI's approval page. */
        const val AGENT_NAME = "CRADEL"

        /** Path the loopback listener accepts the redirect on. */
        const val LOOPBACK_PATH = "/auth/callback"

        const val RESOURCE = "https://api.openai.com/v1"

        /** The configuration this app ships with. */
        fun production(): AuthConfig = AuthConfig(endpointsVerified = true)

        fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
    }
}
