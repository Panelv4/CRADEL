package dev.phoneagent.ui.auth

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dev.phoneagent.MainActivity
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.auth.AuthException
import kotlinx.coroutines.launch

/**
 * PKCE redirect target for "Connect with ChatGPT". The browser returns here through the app-link
 * registered in the manifest; the full redirect URI (with `code` and `state`) is handed to the
 * [dev.phoneagent.auth.AuthController], which verifies state, exchanges the code and stores tokens.
 *
 * Shows no UI: it records the outcome for Settings → Account and returns to the app.
 */
class AuthCallbackActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hub = PhoneAgentApp.instance.auth
        val redirect = intent?.data?.toString()
        lifecycleScope.launch {
            val text = if (redirect == null) {
                "Sign-in did not return a response. Try again."
            } else {
                try {
                    hub.finishSignIn(redirect)
                    "Connected to ChatGPT."
                } catch (e: AuthException) {
                    e.message ?: "Sign-in failed. Try again."
                } catch (_: Exception) {
                    "Sign-in failed. Check your connection and try again."
                }
            }
            hub.setMessage(text)
            hub.closeAuthSheet()
            startActivity(
                Intent(this@AuthCallbackActivity, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
            )
            finish()
        }
    }
}
