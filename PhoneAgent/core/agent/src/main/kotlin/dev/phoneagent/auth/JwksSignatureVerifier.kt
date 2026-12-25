package dev.phoneagent.auth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/**
 * TODO(openai-jwks): confirm the production JWKS URL from OpenAI's OpenID discovery document
 * (`.well-known/openid-configuration` → `jwks_uri`) before shipping. Until then sign-in fails
 * closed because no key can be fetched.
 */
const val OPENAI_JWKS_URL: String = "https://auth.openai.com/.well-known/jwks.json"

/** Fetches the issuer's JWKS document as text. Must throw on any network or HTTP failure. */
fun interface JwksSource {
    fun fetch(): String
}

/** Production source. Blocking: call from an IO dispatcher. */
class OpenAiJwksSource(
    private val url: String = OPENAI_JWKS_URL,
    private val http: OkHttpClient = OkHttpClient(),
) : JwksSource {
    override fun fetch(): String {
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("JWKS HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("empty JWKS body")
        }
    }
}

/**
 * RS256 ID-token signature verifier backed by the issuer's JWKS.
 *
 * Fail-closed by construction — every path that cannot prove the signature returns false:
 *  - any `alg` other than `RS256` (rejects `none` and HS256 key-confusion attacks),
 *  - a missing `kid`, or a `kid` absent from the published key set,
 *  - a JWKS fetch failure or an unparseable key set (stale keys are NOT used once the TTL lapses),
 *  - any malformed JWT part or signature mismatch.
 *
 * Caching: keys live for [cacheTtlMs]. An unknown `kid` triggers a refetch so key rotation works,
 * but refetches are throttled to one per [minRefetchIntervalMs] so a forged token cannot make the
 * app hammer the issuer.
 */
class JwksSignatureVerifier(
    private val source: JwksSource,
    private val clock: Clock = SystemClock,
    private val cacheTtlMs: Long = 60 * 60 * 1000L,
    private val minRefetchIntervalMs: Long = 5 * 60 * 1000L,
) : SignatureVerifier {
    private var keys: Map<String, PublicKey> = emptyMap()
    private var fetchedAtMs: Long = NEVER
    private var lastAttemptMs: Long = NEVER

    @Synchronized
    override fun verify(jwt: String): Boolean {
        val parts = jwt.split('.')
        if (parts.size != 3) return false
        return try {
            val header = parseObject(parts[0]) ?: return false
            if (header.str("alg") != "RS256") return false
            val kid = header.str("kid")?.takeIf { it.isNotEmpty() } ?: return false
            val key = keyFor(kid) ?: return false
            val signature = Signature.getInstance("SHA256withRSA")
            signature.initVerify(key)
            signature.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            signature.verify(b64url(parts[2]))
        } catch (_: Exception) {
            false
        }
    }

    private fun keyFor(kid: String): PublicKey? {
        val now = clock.nowEpochMs()
        val fresh = fetchedAtMs != NEVER && now - fetchedAtMs < cacheTtlMs
        if (fresh) keys[kid]?.let { return it }

        // Stale cache or unknown kid: refetch, but never more often than the throttle allows.
        if (lastAttemptMs != NEVER && now - lastAttemptMs < minRefetchIntervalMs) return null
        lastAttemptMs = now
        val loaded = try {
            parseJwks(source.fetch())
        } catch (_: Exception) {
            return null // network / parse failure: fail closed, keep no stale keys
        }
        if (loaded.isEmpty()) return null
        keys = loaded
        fetchedAtMs = now
        return keys[kid]
    }

    companion object {
        private const val NEVER = Long.MIN_VALUE

        /** Parse a JWKS document into kid → RSA public key. Unusable entries are skipped. */
        internal fun parseJwks(text: String): Map<String, PublicKey> {
            val root = Json.parseToJsonElement(text).jsonObject
            val entries = (root["keys"] as? JsonArray) ?: return emptyMap()
            val out = HashMap<String, PublicKey>()
            for (element in entries) {
                runCatching {
                    val k = element.jsonObject
                    if (k.str("kty") != "RSA") return@runCatching
                    val use = k.str("use")
                    if (use != null && use != "sig") return@runCatching
                    val kid = k.str("kid") ?: return@runCatching
                    val n = BigInteger(1, b64url(k.str("n") ?: return@runCatching))
                    val e = BigInteger(1, b64url(k.str("e") ?: return@runCatching))
                    out[kid] = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e))
                }
            }
            return out
        }

        private fun parseObject(part: String): JsonObject? =
            runCatching { Json.parseToJsonElement(String(b64url(part), Charsets.UTF_8)).jsonObject }.getOrNull()

        private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

        private fun b64url(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
    }
}
