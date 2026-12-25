package dev.phoneagent.auth

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * App-level owner of the auth graph: config, Keystore token store, controller, guest limiter, and
 * the observable connection state the UI collects.
 *
 * Built lazily from [dev.phoneagent.PhoneAgentApp]. Nothing here is required to use the app:
 * local tools and BYOK work without ever touching this class's network paths.
 *
 * Sign-in: [beginSignIn] starts a loopback listener on 127.0.0.1 and returns the OpenAI authorize
 * URL to open in the browser. When the browser returns to the listener, the callback is handed to
 * the controller, which verifies state and exchanges the code. Nothing else is needed from the UI.
 */
class AuthHub(context: Context) {
    private val appContext = context.applicationContext

    /** Production endpoints from OpenAI's docs; see [AuthConfig] for the TODOs that remain. */
    val config: AuthConfig = AuthConfig.production()

    private val kv = PrefsKVStore(appContext, "phoneagent_auth_state")
    private val _state = MutableStateFlow(ConnectionState.SIGNED_OUT)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopback: LoopbackCallbackServer? = null

    val controller: AuthController = AuthController(
        config = config,
        tokens = KeystoreTokenStore(appContext),
        kv = kv,
        api = OpenAiOAuthClient(config),
        clock = SystemClock,
        signature = JwksSignatureVerifier(OpenAiJwksSource()),
        onStateChanged = { _state.value = it },
    )

    /** Guest daily allowance for cloud/LLM actions. Shares the non-secret KV store. */
    val limiter: GuestLimiter = GuestLimiter(kv, SystemClock)

    init {
        _state.value = controller.state
    }

    private val _sheetOpen = MutableStateFlow(false)

    /** Whether the Log in / Sign up screen is showing. */
    val sheetOpen: StateFlow<Boolean> = _sheetOpen.asStateFlow()

    fun openAuthSheet() {
        _sheetOpen.value = true
    }

    fun closeAuthSheet() {
        _sheetOpen.value = false
    }

    fun isSignedIn(): Boolean = controller.isSignedIn()

    fun setMessage(text: String?) {
        _message.value = text
    }

    /**
     * Starts a sign-in attempt and returns the authorize URL to open in the system browser.
     * [signUp] opens OpenAI's account-creation page. The loopback listener is already accepting
     * connections when this returns, and it finishes the sign-in on its own when the browser
     * comes back.
     */
    fun beginSignIn(signUp: Boolean = false): String {
        loopback?.close()
        val server = LoopbackCallbackServer.open()
        loopback = server
        val url = controller.beginSignIn(
            planUsage = true,
            signUp = signUp,
            redirectUri = server.redirectUri,
        )
        scope.launch { awaitAndFinish(server) }
        return url
    }

    private suspend fun awaitAndFinish(server: LoopbackCallbackServer) {
        val text = try {
            val callback = server.awaitCallback(timeoutMs = SIGN_IN_TIMEOUT_MS)
            controller.completeSignIn(callback)
            "Connected to ChatGPT."
        } catch (e: AuthException) {
            e.message ?: "Sign-in failed. Try again."
        } catch (_: Exception) {
            "Sign-in did not finish. Check your connection and try again."
        } finally {
            server.close()
            if (loopback === server) loopback = null
        }
        _message.value = text
        closeAuthSheet()
    }

    suspend fun signOut(): LogoutResult = controller.logout()

    private companion object {
        /** How long the browser flow may take before the listener gives up. */
        const val SIGN_IN_TIMEOUT_MS = 5 * 60 * 1000
    }
}
