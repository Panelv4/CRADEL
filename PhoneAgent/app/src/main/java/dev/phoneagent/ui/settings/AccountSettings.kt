package dev.phoneagent.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.auth.ConnectionState
import dev.phoneagent.ui.auth.startChatGptSignIn
import kotlinx.coroutines.launch

/**
 * Settings → Account: connection state, its recovery message, Connect / Reconnect, and Sign out.
 * The Connect button is hidden until sign-in is configured in this build (see AuthConfig).
 */
@Composable
fun AccountSettings() {
    val context = LocalContext.current
    val hub = PhoneAgentApp.instance.auth
    val state by hub.state.collectAsState()
    val message by hub.message.collectAsState()
    val scope = rememberCoroutineScope()
    val configured = hub.config.isConfigured
    val signedIn = hub.isSignedIn()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Account", style = MaterialTheme.typography.titleMedium)
            Text(
                "${state.label()}  (${state.name.lowercase()})",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                state.recovery,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!configured) {
                Text(
                    "ChatGPT sign-in is not set up in this build yet. Local tools work without it; " +
                        "use your own API key under Providers for cloud answers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (state != ConnectionState.GRANTED) {
                Button(onClick = { startChatGptSignIn(context, hub) }) {
                    Text(if (signedIn) "Reconnect with ChatGPT" else "Connect with ChatGPT")
                }
            }
            if (signedIn) {
                OutlinedButton(onClick = {
                    scope.launch {
                        val result = hub.signOut()
                        hub.setMessage(
                            if (result.revokedAtProvider) {
                                "Signed out. The ChatGPT connection was revoked."
                            } else {
                                "Signed out on this device. We couldn't reach OpenAI to revoke the " +
                                    "connection; you can revoke it in your ChatGPT settings."
                            },
                        )
                    }
                }) { Text("Sign out") }
            }
            message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun ConnectionState.label(): String = when (this) {
    ConnectionState.SIGNED_OUT -> "Not connected"
    ConnectionState.GRANTED -> "Connected to ChatGPT"
    ConnectionState.CAPPED_OR_EXHAUSTED -> "ChatGPT plan limit reached"
    ConnectionState.NOT_ELIGIBLE -> "Plan usage not available for this account"
    ConnectionState.REVOKED -> "Connection expired or revoked"
}
