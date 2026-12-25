package dev.phoneagent.auth

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App-level owner of the auth graph: config, Keystore token store, controller, guest limiter, and
 * the observable connection state the Settings screen collects.
 *
 * Built lazily from [dev.phoneagent.PhoneAgentApp]. Nothing here is required to use the app:
 * local tools and BYOK work without ever touching this class's network paths.
 */
class AuthHub(context: Context) {
    private val appContext = context.applicationContext

    /**
     * TODO(client-registration): the client id, redirect URI and endpoint verification live in
     * [AuthConfig]. Fill them in from the OpenAI registration before shipping; until then
     * [AuthConfig.isConfigured] is false and the ChatGPT option stays hidden.
     */
    val config: AuthConfig = AuthConfig()

    private val kv = PrefsKVStore(appContext, "phoneagent_auth_state")
    private val _state = MutableStateFlow(ConnectionState.SIGNED_OUT)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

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

    /** Whether the Log in / Sign up screen is showing. Opened from Settings and the chat prompt. */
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

    /** The authorize URL to open in the browser. [signUp] opens OpenAI's account-creation page. */
    fun beginSignIn(signUp: Boolean = false): String = controller.beginSignIn(planUsage = true, signUp = signUp)

    /**
     * True exactly once per install: the first call returns true and records it, so the Log in /
     * Sign up sheet appears on first launch and never again. Dismissing it keeps local tools usable.
     */
    fun consumeFirstLaunchPrompt(): Boolean {
        if (kv.getString(KEY_FIRST_LAUNCH_SEEN) != null) return false
        kv.putString(KEY_FIRST_LAUNCH_SEEN, "1")
        return true
    }

    /** Completes sign-in from the redirect URI (`cradel://auth/callback?code=…&state=…`). */
    suspend fun finishSignIn(redirectUri: String): ConnectionState = controller.completeSignIn(redirectUri)

    suspend fun signOut(): LogoutResult = controller.logout()

    private companion object {
        const val KEY_FIRST_LAUNCH_SEEN = "auth.first_launch_prompt_seen"
    }
}
