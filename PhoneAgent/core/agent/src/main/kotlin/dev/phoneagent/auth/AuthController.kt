package dev.phoneagent.auth

import dev.phoneagent.llm.LlmFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** How a request should be routed, decided from connection state only (never from a dev key). */
sealed class ModelRoute {
    /** Responses API with the user's ChatGPT plan token. */
    object ChatGptPlan : ModelRoute()

    /** The user's own API key (BYOK). */
    object Byok : ModelRoute()

    /** Nothing connected and no key: local tools only, or prompt to connect. */
    object NeedsConnection : ModelRoute()
}

/** Outcome of a logout. [revokedAtProvider] is false when the revocation call failed. */
data class LogoutResult(val revokedAtProvider: Boolean)

class AuthException(message: String) : Exception(message)

/**
 * Orchestrates sign-in, token refresh, connection state and logout.
 *
 * Logout ordering (acceptance criterion): revoke the refresh token at OpenAI FIRST, then clear
 * local tokens, then reset UI state. Even when revocation fails we still clear local storage so
 * the device no longer holds credentials; the failure is reported in [LogoutResult].
 */
class AuthController(
    private val config: AuthConfig,
    private val tokens: SecureTokenStore,
    private val kv: KVStore,
    private val api: AuthApi,
    private val clock: Clock = SystemClock,
    private val signature: SignatureVerifier = FailClosedSignatureVerifier,
    private val onStateChanged: (ConnectionState) -> Unit = {},
) {
    private data class PendingSignIn(
        val pkce: PkceChallenge,
        val nonce: String,
        val planUsage: Boolean,
        val redirectUri: String,
        val clientId: String,
    )

    private var pending: PendingSignIn? = null

    var state: ConnectionState = restoreState()
        private set

    /**
     * The OAuth client id for this install: the one OpenAI issued at registration, or the
     * registration entrypoint before that. Not a secret; kept in the non-secret store.
     */
    fun clientId(): String = kv.getString(KEY_CLIENT_ID) ?: config.clientId

    /** True while a token set is stored (any connection state except a clean signed-out). */
    fun isSignedIn(): Boolean = tokens.load() != null

    /** Stable per-install id, `urn:uuid:...`, created once and then kept. */
    fun extAgentHostId(): String {
        kv.getString(KEY_HOST_ID)?.let { return it }
        val id = "urn:uuid:${UUID.randomUUID()}"
        kv.putString(KEY_HOST_ID, id)
        return id
    }

    /**
     * Start an authorization request. Returns the URL to open in the system browser
     * (Custom Tabs on Android, default browser on Windows). Each request gets its own PKCE
     * verifier, CSRF state and OIDC nonce.
     */
    fun beginSignIn(
        planUsage: Boolean,
        signUp: Boolean = false,
        redirectUri: String = config.redirectUri,
    ): String {
        val pkce = Pkce.generate()
        val nonce = Pkce.generateVerifier(16)
        val client = clientId()
        pending = PendingSignIn(pkce, nonce, planUsage, redirectUri, client)
        return config.authorizeUrl(
            state = pkce.state,
            codeChallenge = pkce.codeChallenge,
            planUsage = planUsage,
            nonce = nonce,
            signUp = signUp,
            clientId = client,
            redirectUri = redirectUri,
            extAgentHostId = extAgentHostId(),
        )
    }

    /**
     * Finish sign-in from the redirect callback (the full redirect URI, `…?code=…&state=…`).
     * Verifies state (CSRF), exchanges the code with the PKCE verifier, verifies the ID token
     * (claims, nonce and RS256 signature, off the main thread), and checks the plan-sharing grant
     * before storing anything.
     */
    suspend fun completeSignIn(callbackUri: String): ConnectionState {
        val request = pending ?: throw AuthException("No sign-in in progress.")
        pending = null
        val params = Pkce.parseRedirect(callbackUri)
        params["error"]?.let { throw AuthException("Sign-in was cancelled or refused ($it).") }
        if (!Pkce.verifyState(request.pkce.state, params["state"])) {
            throw AuthException("Sign-in response did not match this request (state check failed).")
        }
        val code = params["code"]?.takeIf { it.isNotEmpty() }
            ?: throw AuthException("Sign-in response had no authorization code.")

        // A new registration's callback carries the issued client id; reuse it for the exchange.
        val client = params["client_id"]?.takeIf { it.isNotEmpty() } ?: request.clientId
        val response = api.exchangeCode(code, request.pkce.codeVerifier, request.redirectUri, client)
        val idToken = response.idToken ?: throw AuthException("Sign-in response had no ID token.")
        val verified = withContext(Dispatchers.IO) {
            IdTokenVerifier.verify(
                idToken = idToken,
                clientId = client,
                expectedNonce = request.nonce,
                nowEpochMs = clock.nowEpochMs(),
                signature = signature,
            )
        }
        if (verified is IdTokenResult.Invalid) throw AuthException("ID token rejected: ${verified.reason}")

        val scope = response.scope.ifEmpty { AuthScopes.scopeString(config.scopesFor(request.planUsage)) }
        val planGranted = AuthScopes.grantsPlanUsage(scope)
        kv.putString(KEY_CLIENT_ID, client)
        tokens.save(
            TokenSet(
                accessToken = response.accessToken,
                refreshToken = response.refreshToken,
                idToken = idToken,
                expiresAtEpochMs = clock.nowEpochMs() + response.expiresInSeconds * 1000,
                scope = scope,
                planUsageGranted = planGranted,
            ),
        )
        val next = ConnectionStateMachine.next(
            state,
            ConnectionEvent.SignedIn(planUsageGranted = planGranted, planUsageRequested = request.planUsage),
        ) ?: state
        return transition(next)
    }

    /** Current access token, refreshing it first when expired. Null when not connected. */
    suspend fun validAccessToken(): String? {
        val current = tokens.load() ?: return null
        if (!current.isExpired(clock.nowEpochMs())) return current.accessToken
        val refresh = current.refreshToken ?: run {
            transition(ConnectionState.REVOKED)
            return null
        }
        return try {
            val fresh = api.refresh(refresh, clientId())
            tokens.save(
                current.copy(
                    accessToken = fresh.accessToken,
                    refreshToken = fresh.refreshToken ?: current.refreshToken,
                    idToken = fresh.idToken ?: current.idToken,
                    expiresAtEpochMs = clock.nowEpochMs() + fresh.expiresInSeconds * 1000,
                ),
            )
            fresh.accessToken
        } catch (_: RefreshRejectedException) {
            // Revoked or expired at OpenAI: keep the state visible, drop the dead credentials.
            tokens.clear()
            transition(ConnectionStateMachine.next(state, ConnectionEvent.RefreshRejected) ?: state)
            null
        }
    }

    /** Route a model call from connection state. Never selects a bundled developer key. */
    fun route(hasByokKey: Boolean): ModelRoute = when {
        tokens.load() != null -> ModelRoute.ChatGptPlan
        hasByokKey -> ModelRoute.Byok
        else -> ModelRoute.NeedsConnection
    }

    /** Apply a failed plan-usage request to the connection state. */
    fun onLlmFailure(failure: LlmFailure): ConnectionState {
        val event = when (failure) {
            is LlmFailure.Http -> ConnectionEvent.HttpError(failure.code, failure.message.orEmpty())
            else -> return state // network/format problems are transient: no state change
        }
        ConnectionStateMachine.next(state, event)?.let { transition(it) }
        return state
    }

    /** A plan-usage request succeeded. */
    fun onRequestSucceeded(): ConnectionState {
        ConnectionStateMachine.next(state, ConnectionEvent.RequestSucceeded)?.let { transition(it) }
        return state
    }

    /**
     * Sign out. ORDER: (1) revoke refresh token at OpenAI, (2) clear local tokens,
     * (3) reset state and notify the UI.
     */
    suspend fun logout(): LogoutResult {
        val refresh = tokens.load()?.refreshToken
        val revoked = if (refresh == null) {
            false
        } else {
            runCatching { api.revoke(refresh, clientId()) }.getOrDefault(false)
        }
        tokens.clear()
        pending = null
        transition(ConnectionStateMachine.next(state, ConnectionEvent.LoggedOut) ?: ConnectionState.SIGNED_OUT)
        return LogoutResult(revokedAtProvider = revoked)
    }

    private fun transition(next: ConnectionState): ConnectionState {
        state = next
        kv.putString(KEY_STATE, next.name)
        onStateChanged(next)
        return next
    }

    private fun restoreState(): ConnectionState {
        if (tokens.load() == null) return ConnectionState.SIGNED_OUT
        return kv.getString(KEY_STATE)
            ?.let { runCatching { ConnectionState.valueOf(it) }.getOrNull() }
            ?.takeIf { it != ConnectionState.SIGNED_OUT }
            ?: ConnectionState.GRANTED
    }

    companion object {
        const val KEY_HOST_ID = "auth.ext_agent_host_id"
        const val KEY_STATE = "auth.connection_state"
        const val KEY_CLIENT_ID = "auth.issued_client_id"
    }
}
