package dev.phoneagent.auth

/**
 * OAuth2 / OpenID Connect scopes requested from OpenAI's "Sign in with ChatGPT" endpoint.
 *
 * The flow is intentionally split so a user can sign in for identity only (no cloud inference)
 * and later toggle plan-usage sharing on, without forcing `force_reconsent` on routine
 * sign-ins.
 */
object AuthScopes {
    const val OPENID = "openid"
    const val PROFILE = "profile"
    const val EMAIL = "email"
    const val OFFLINE_ACCESS = "offline_access"

    /**
     * Allows the app to call OpenAI APIs on the user's behalf (the "resource" grant used by
     * ChatGPT plan-usage routing).
     */
    const val RESOURCE_INVOKE = "resource.invoke"

    /** Grants access to the user's ChatGPT plan tokens for inference (plan-usage sharing). */
    const val CHATGPT_TOKENS_USE_DIRECT = "chatgpt.tokens.use.direct"

    /** Identity-only sign-in: who you are, plus a refresh token for silent re-auth. */
    val IDENTITY: List<String> = listOf(OPENID, PROFILE, EMAIL, OFFLINE_ACCESS)

    /** Identity + plan-usage inference. */
    val IDENTITY_AND_PLAN: List<String> = IDENTITY + listOf(RESOURCE_INVOKE, CHATGPT_TOKENS_USE_DIRECT)

    fun scopeString(scopes: List<String>): String = scopes.joinToString(" ")

    /** Whether a granted scope string includes plan-usage sharing. */
    fun grantsPlanUsage(scope: String): Boolean =
        scope.split(" ").contains(CHATGPT_TOKENS_USE_DIRECT)
}
