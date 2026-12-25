package dev.phoneagent.auth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * PKCE (RFC 7636) + CSRF state helpers for the "Sign in with ChatGPT" OAuth flow.
 *
 * - The **code verifier** is a high-entropy random string generated per authorization request.
 * - The **code challenge** is `base64url(SHA-256(verifier))` (method `S256`).
 * - The **state** is an opaque, unpredictable value bound to one request and verified against
 *   the redirect callback to prevent CSRF / authorization-code injection.
 *
 * Pure JVM: `SecureRandom` + `MessageDigest` are part of the JDK, so this is fully unit-tested
 * without a device.
 */
data class PkceChallenge(
    val state: String,
    val codeVerifier: String,
    val codeChallenge: String,
    val method: String = "S256",
)

object Pkce {
    private val random = SecureRandom()

    /** 32 random bytes → 43-char base64url verifier (RFC 7636 §A). */
    fun generateVerifier(byteLength: Int = 32): String {
        require(byteLength >= 16) { "PKCE verifier must be at least 16 bytes of entropy" }
        val bytes = ByteArray(byteLength)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** S256 challenge: `base64url( SHA-256( verifier ) )`. */
    fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /** Fresh, cryptographically-random challenge + verifier + state. */
    fun generate(): PkceChallenge {
        val verifier = generateVerifier()
        val state = generateVerifier(16)
        return PkceChallenge(
            state = state,
            codeVerifier = verifier,
            codeChallenge = challenge(verifier),
        )
    }

    /**
     * CSRF guard: the state returned by the redirect must equal the one we sent. Guards against
     * a null/empty value and any mismatch.
     */
    fun verifyState(expected: String, actual: String?): Boolean = expected.isNotEmpty() && expected == actual

    /** Extract the `code` and `state` query parameters from a redirect URI (or its query string). */
    fun parseRedirect(uriOrQuery: String): Map<String, String> {
        val query = uriOrQuery.substringAfter('?', "")
        return query.split('&')
            .mapNotNull { pair ->
                if (pair.isEmpty()) return@mapNotNull null
                val (rawKey, rawValue) = pair.split('=', limit = 2) + listOf("", "")
                val key = decode(rawKey)
                val value = decode(rawValue)
                key to value
            }
            .toMap()
    }

    private fun decode(s: String): String = try {
        java.net.URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) {
        s
    }
}
