package dev.phoneagent.ui.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.auth.AuthHub

/**
 * Opens the OpenAI sign-in page in the system browser. Returns false when no browser can open it,
 * so the caller can say so instead of failing silently.
 */
fun startChatGptSignIn(context: Context, hub: AuthHub): Boolean = runCatching {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(hub.beginSignIn())))
    true
}.getOrElse {
    hub.setMessage("No browser is available to sign in. Install a browser and try again.")
    false
}

/**
 * Lightweight inline prompt shown when a guest has used the daily cloud allowance. Local tools are
 * unaffected. Only offers "Connect with ChatGPT" when sign-in is actually configured in this build.
 */
@Composable
fun GuestCapPrompt(onUseApiKey: () -> Unit) {
    val context = LocalContext.current
    val hub = PhoneAgentApp.instance.auth
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Today's free cloud answers are used up", style = MaterialTheme.typography.titleSmall)
            Text(
                "Local tools still work. Connect with ChatGPT or add your own API key to keep going.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hub.config.isConfigured) {
                    Button(onClick = { startChatGptSignIn(context, hub) }) { Text("Connect with ChatGPT") }
                }
                OutlinedButton(onClick = onUseApiKey) { Text("Use API Key") }
            }
        }
    }
}
