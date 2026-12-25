package dev.phoneagent.auth

import java.util.Base64

/**
 * Verifies the OpenID Connect ID token returned at sign-in.
 *
 * Claim checks (issuer, audience, expiry, nonce) are implemented here and tested. Cryptographic
 * signature verification needs the issuer's JWKS and is delegated to [SignatureVerifier]. The
 * default verifier REJECTS every token (fail-closed) until the platform wires a real JWKS check.
 */
fun interface SignatureVerifier {
    /** @return true only if the JWT signature is valid for the issuer's published keys. */
    fun verify(jwt: String): Boolean
}

/** TODO(jwks): replace with a JWKS-backed RS256 verifier (fetch keys from the issuer's jwks_uri). */
object FailClosedSignatureVerifier : SignatureVerifier {
    override fun verify(jwt: String): Boolean = false
}

sealed class IdTokenResult {
    data class Valid(val subject: String, val email: String?) : IdTokenResult()
    data class Invalid(val reason: String) : IdTokenResult()
}

object IdTokenVerifier {
    const val ISSUER = "https://auth.openai.com"
    const val CLOCK_SKEW_MS = 60_000L

    fun verify(
        idToken: String,
        clientId: String,
        expectedNonce: String?,
        nowEpochMs: Long,
        signature: SignatureVerifier,
        issuer: String = ISSUER,
    ): IdTokenResult {
        val parts = idToken.split('.')
        if (parts.size != 3) return IdTokenResult.Invalid("malformed JWT")
        val claims = try {
            val json = String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
            AuthJson.parseToJsonElement(json).let { it as kotlinx.serialization.json.JsonObject }
        } catch (_: Exception) {
            return IdTokenResult.Invalid("unreadable claims")
        }
        fun str(name: String) = (claims[name] as? kotlinx.serialization.json.JsonPrimitive)?.content
        fun audiences(): List<String> = when (val aud = claims["aud"]) {
            is kotlinx.serialization.json.JsonArray -> aud.map { (it as kotlinx.serialization.json.JsonPrimitive).content }
            is kotlinx.serialization.json.JsonPrimitive -> listOf(aud.content)
            else -> emptyList()
        }

        if (str("iss") != issuer) return IdTokenResult.Invalid("wrong issuer")
        if (clientId !in audiences()) return IdTokenResult.Invalid("audience does not include this client")
        val exp = str("exp")?.toLongOrNull() ?: return IdTokenResult.Invalid("missing exp")
        if (nowEpochMs > exp * 1000 + CLOCK_SKEW_MS) return IdTokenResult.Invalid("token expired")
        if (expectedNonce != null && str("nonce") != expectedNonce) return IdTokenResult.Invalid("nonce mismatch")
        val sub = str("sub") ?: return IdTokenResult.Invalid("missing sub")
        if (!signature.verify(idToken)) return IdTokenResult.Invalid("signature not verified")
        return IdTokenResult.Valid(subject = sub, email = str("email"))
    }
}
