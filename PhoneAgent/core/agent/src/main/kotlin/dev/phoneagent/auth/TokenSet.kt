package dev.phoneagent.auth

import kotlinx.serialization.Serializable

/**
 * The OAuth2 / OpenID tokens returned by OpenAI's "Sign in with ChatGPT" token endpoint.
 *
 * These are secrets. They are stored only through a [SecureTokenStore] (Android Keystore /
 * EncryptedSharedPreferences, Windows Credential Manager / DPAPI) and are NEVER written to
 * the JSONL audit log — the app audit writer redacts every field via [AuditRedactor].
 */
@Serializable
data class TokenSet(
    /** Bearer token sent to OpenAI's APIs (Responses API, plan-usage inference). */
    val accessToken: String,
    /** Used to refresh [accessToken]; sent to the revocation endpoint on logout. Null if the
     *  server omitted it (e.g. some confidential clients). */
    val refreshToken: String? = null,
    /** OpenID Connect ID token (JWT). Verified, never sent to the API. */
    val idToken: String? = null,
    /** Absolute expiry of [accessToken], epoch milliseconds. */
    val expiresAtEpochMs: Long = 0,
    /** Space-separated granted scopes, as returned by the token endpoint. */
    val scope: String = "",
    /** True when the user granted plan-usage sharing (scope `chatgpt.tokens.use.direct`). */
    val planUsageGranted: Boolean = false,
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtEpochMs

    /** A copy with the secret material removed — safe for logging / UI display. */
    fun redacted(): TokenSet = copy(
        accessToken = REDACTED,
        refreshToken = null,
        idToken = null,
    )

    companion object {
        const val REDACTED: String = "[redacted]"
    }
}
