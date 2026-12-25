package dev.phoneagent.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class JwksSignatureVerifierTest {
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun jwk(pair: KeyPair, kid: String): String {
        val pub = pair.public as java.security.interfaces.RSAPublicKey
        fun unsigned(v: BigInteger): String {
            val bytes = v.toByteArray()
            val trimmed = if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
            return b64.encodeToString(trimmed)
        }
        return """{"kty":"RSA","use":"sig","kid":"$kid","n":"${unsigned(pub.modulus)}","e":"${unsigned(pub.publicExponent)}"}"""
    }

    private fun jwks(vararg entries: String) = """{"keys":[${entries.joinToString(",")}]}"""

    /** Signs header.payload with RS256 using [pair]. */
    private fun signed(pair: KeyPair, headerJson: String, payloadJson: String): String {
        val h = b64.encodeToString(headerJson.toByteArray())
        val p = b64.encodeToString(payloadJson.toByteArray())
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(pair.private)
            update("$h.$p".toByteArray(Charsets.US_ASCII))
        }.sign()
        return "$h.$p.${b64.encodeToString(sig)}"
    }

    private class CountingSource(var body: () -> String) : JwksSource {
        var fetches = 0
        override fun fetch(): String {
            fetches++
            return body()
        }
    }

    private val payload = """{"iss":"https://auth.openai.com","sub":"u1"}"""
    private val rs256 = """{"alg":"RS256","kid":"k1"}"""

    @Test
    fun `token signed with a published key verifies`() {
        val pair = keyPair()
        val src = CountingSource { jwks(jwk(pair, "k1")) }
        val v = JwksSignatureVerifier(src, FakeClock())
        assertTrue(v.verify(signed(pair, rs256, payload)))
        assertTrue(v.verify(signed(pair, rs256, payload)))
        assertTrue("keys are cached, not refetched per token", src.fetches == 1)
    }

    @Test
    fun `tampered payload fails the signature check`() {
        val pair = keyPair()
        val v = JwksSignatureVerifier(CountingSource { jwks(jwk(pair, "k1")) }, FakeClock())
        val good = signed(pair, rs256, payload)
        val parts = good.split('.')
        val forgedPayload = b64.encodeToString("""{"iss":"https://auth.openai.com","sub":"admin"}""".toByteArray())
        assertFalse(v.verify("${parts[0]}.$forgedPayload.${parts[2]}"))
    }

    @Test
    fun `token signed by a different key fails`() {
        val trusted = keyPair()
        val attacker = keyPair()
        val v = JwksSignatureVerifier(CountingSource { jwks(jwk(trusted, "k1")) }, FakeClock())
        assertFalse(v.verify(signed(attacker, rs256, payload)))
    }

    @Test
    fun `alg none and HS256 are rejected`() {
        val pair = keyPair()
        val v = JwksSignatureVerifier(CountingSource { jwks(jwk(pair, "k1")) }, FakeClock())
        val unsigned = "${b64.encodeToString("""{"alg":"none","kid":"k1"}""".toByteArray())}." +
            "${b64.encodeToString(payload.toByteArray())}."
        assertFalse(v.verify(unsigned))
        assertFalse(v.verify(signed(pair, """{"alg":"HS256","kid":"k1"}""", payload)))
    }

    @Test
    fun `missing kid fails closed`() {
        val pair = keyPair()
        val v = JwksSignatureVerifier(CountingSource { jwks(jwk(pair, "k1")) }, FakeClock())
        assertFalse(v.verify(signed(pair, """{"alg":"RS256"}""", payload)))
    }

    @Test
    fun `unknown kid fails and refetches are throttled`() {
        val pair = keyPair()
        val clock = FakeClock()
        val src = CountingSource { jwks(jwk(pair, "k1")) }
        val v = JwksSignatureVerifier(src, clock, minRefetchIntervalMs = 300_000)
        assertFalse(v.verify(signed(pair, """{"alg":"RS256","kid":"zzz"}""", payload)))
        val afterFirst = src.fetches
        clock.now += 10_000 // well inside the throttle window
        assertFalse(v.verify(signed(pair, """{"alg":"RS256","kid":"zzz"}""", payload)))
        assertTrue("throttled: no second fetch inside the window", src.fetches == afterFirst)
    }

    @Test
    fun `key rotation is picked up after the throttle window`() {
        val old = keyPair()
        val new = keyPair()
        val clock = FakeClock()
        var published = jwks(jwk(old, "k1"))
        val src = CountingSource { published }
        val v = JwksSignatureVerifier(src, clock, minRefetchIntervalMs = 300_000)
        assertTrue(v.verify(signed(old, rs256, payload)))
        published = jwks(jwk(new, "k2"))
        clock.now += 301_000
        assertTrue(v.verify(signed(new, """{"alg":"RS256","kid":"k2"}""", payload)))
    }

    @Test
    fun `network failure fails closed and stale keys are not used after ttl`() {
        val pair = keyPair()
        val clock = FakeClock()
        var online = true
        val src = CountingSource { if (online) jwks(jwk(pair, "k1")) else throw java.io.IOException("offline") }
        val v = JwksSignatureVerifier(src, clock, cacheTtlMs = 60_000, minRefetchIntervalMs = 1_000)
        assertTrue(v.verify(signed(pair, rs256, payload)))

        online = false
        clock.now += 61_000 // cache expired
        assertFalse("no stale-key acceptance when the issuer cannot be reached", v.verify(signed(pair, rs256, payload)))
    }

    @Test
    fun `initial fetch failure fails closed`() {
        val pair = keyPair()
        val v = JwksSignatureVerifier(CountingSource { throw java.io.IOException("dns") }, FakeClock())
        assertFalse(v.verify(signed(pair, rs256, payload)))
    }

    @Test
    fun `non-RSA and non-signing keys are skipped while parsing`() {
        val pair = keyPair()
        val parsed = JwksSignatureVerifier.parseJwks(
            jwks("""{"kty":"EC","kid":"ec1","crv":"P-256"}""", """{"kty":"RSA","use":"enc","kid":"enc1","n":"AQAB","e":"AQAB"}""", jwk(pair, "k1")),
        )
        assertTrue(parsed.keys == setOf("k1"))
    }
}
