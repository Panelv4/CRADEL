package dev.phoneagent.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.auth.AuthScreenModel
import dev.phoneagent.auth.AuthTab
import dev.phoneagent.auth.PrimaryAction
import dev.phoneagent.ui.theme.Cradel
import kotlinx.coroutines.launch

/**
 * Log in / Sign up. Both tabs use OpenAI's sign-in page (where new accounts are created), then
 * return to the app. Full-screen dialog over the tabs; closing it never signs anyone in or out.
 * Local tools and the rest of the app work without an account.
 */
@Composable
fun AuthScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val hub = PhoneAgentApp.instance.auth
    val state by hub.state.collectAsState()
    val message by hub.message.collectAsState()
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(AuthTab.LOG_IN) }
    val signedIn = hub.isSignedIn()
    val model = AuthScreenModel.build(tab, state, signedIn, hub.config.isConfigured)

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Cradel.PitchBlack)
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("CRADEL", style = MaterialTheme.typography.titleMedium, color = Cradel.PurpleSoft)

            if (!signedIn) {
                TabRow(selectedTabIndex = tab.ordinal, containerColor = Cradel.PitchBlack) {
                    AuthTab.entries.forEach { entry ->
                        Tab(
                            selected = tab == entry,
                            onClick = { tab = entry },
                            text = { Text(if (entry == AuthTab.LOG_IN) "Log in" else "Sign up") },
                        )
                    }
                }
            }

            Text(model.title, style = MaterialTheme.typography.titleLarge, color = Cradel.Text)
            Text(model.note, style = MaterialTheme.typography.bodyMedium, color = Cradel.Muted)

            // UNAVAILABLE shows no button: the note above already says what to do instead.
            if (model.primary == PrimaryAction.CONNECT || model.primary == PrimaryAction.RECONNECT) {
                Button(
                    onClick = { startChatGptSignIn(context, hub, signUp = tab == AuthTab.SIGN_UP) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(model.primaryLabel) }
            }

            if (model.showSignOut) {
                OutlinedButton(
                    onClick = {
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
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Sign out") }
            }

            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Cradel.Text) }

            TextButton(onClick = onClose) {
                Text(if (signedIn) "Close" else "Continue without an account")
            }
        }
    }
}
