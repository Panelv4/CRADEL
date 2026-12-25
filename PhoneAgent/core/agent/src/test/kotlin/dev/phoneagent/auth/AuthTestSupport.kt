package dev.phoneagent.auth

import java.util.Base64

/** Controllable clock for deterministic tests. */
class FakeClock(var now: Long = 1_800_000_000_000L) : Clock {
    override fun nowEpochMs(): Long = now
}

/** Build an unsigned JWT with the given claims JSON (signature checked by a fake verifier). */
fun fakeJwt(claimsJson: String): String {
    val enc = { s: String -> Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray()) }
    return "${enc("""{"alg":"RS256"}""")}.${enc(claimsJson)}.sig"
}

/** Records calls in order so tests can assert sequencing (e.g. revoke before clear). */
class OrderLog {
    val events = mutableListOf<String>()
}

class RecordingTokenStore(private val inner: SecureTokenStore, private val log: OrderLog) : SecureTokenStore {
    override fun load(): TokenSet? = inner.load()
    override fun save(tokens: TokenSet) = inner.save(tokens)
    override fun clear() {
        log.events += "clear"
        inner.clear()
    }
}

class FakeAuthApi(private val log: OrderLog? = null) : AuthApi {
    var revokeResult: () -> Boolean = { true }
    var refreshResult: () -> TokenResponse = { error("no refresh configured") }
    var exchangeResult: TokenResponse? = null
    val revokedTokens = mutableListOf<String>()
    val exchangedClientIds = mutableListOf<String>()
    val revokedClientIds = mutableListOf<String>()

    override suspend fun exchangeCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        clientId: String,
    ): TokenResponse {
        exchangedClientIds += clientId
        return exchangeResult ?: error("no exchange configured")
    }

    override suspend fun refresh(refreshToken: String, clientId: String): TokenResponse = refreshResult()

    override suspend fun revoke(refreshToken: String, clientId: String): Boolean {
        log?.events?.add("revoke")
        revokedClientIds += clientId
        revokedTokens += refreshToken
        return revokeResult()
    }
}

val testConfig = AuthConfig(clientId = "test-client", redirectUri = "cradel://auth/callback")
