package dev.phoneagent.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.data.AppSettings
import dev.phoneagent.llm.EndpointVerdict
import dev.phoneagent.llm.LocalOnlyPolicy
import dev.phoneagent.llm.ProviderProtocol
import kotlinx.coroutines.launch

/**
 * Shows whether the configured endpoint is usable and lets the user prove it with one
 * round-trip. The test asks for the single word "ok", which costs almost nothing locally
 * and a handful of tokens on a hosted provider.
 */
@Composable
fun ModelEndpointCard() {
    val app = PhoneAgentApp.instance
    val settings by app.settings.settings.collectAsState(initial = AppSettings())
    val profile by app.settings.activeProvider.collectAsState(
        initial = dev.phoneagent.data.ProviderMigration.initialProfile(
            settings.baseUrl, settings.modelName
        )
    )
    val scope = rememberCoroutineScope()

    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var ok by remember { mutableStateOf(false) }

    val verdict = LocalOnlyPolicy.check(profile.baseUrl, settings.localOnly)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Model endpoint", style = MaterialTheme.typography.titleMedium)
            Text(
                profile.baseUrl,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "model: ${profile.modelName} · " +
                    if (settings.localOnly) "local-only ON" else "local-only OFF",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Which wire protocol the base URL selects (OpenAI-compatible vs Gemini
            // native) — provider switching in Settings changes this automatically.
            Text(
                "protocol: ${ProviderProtocol.fromBaseUrl(profile.baseUrl).display}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            when (verdict) {
                is EndpointVerdict.Blocked -> Text(
                    verdict.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                is EndpointVerdict.Allowed -> {
                    val allowed = verdict as EndpointVerdict.Allowed
                    Text(
                        if (allowed.isLocal) {
                            "Local endpoint — nothing leaves your phone."
                        } else {
                            "Remote endpoint — screen content will be sent to ${allowed.info.host}."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (allowed.isLocal) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        }
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    enabled = !testing && verdict is EndpointVerdict.Allowed,
                    onClick = {
                        testing = true
                        result = null
                        scope.launch {
                            // P2-2: the test uses exactly the active profile's values.
                            val key = app.keys.loadApiKey(profile.id)
                            when (
                                val outcome = dev.phoneagent.llm.EndpointTester.test(
                                    baseUrl = profile.baseUrl,
                                    modelName = profile.modelName,
                                    localOnly = settings.localOnly,
                                    apiKey = key,
                                )
                            ) {
                                is dev.phoneagent.llm.EndpointTester.Outcome.Connected -> {
                                    ok = true
                                    result = "Connected. Model replied: ${outcome.reply}"
                                }
                                is dev.phoneagent.llm.EndpointTester.Outcome.Unreachable -> {
                                    ok = false
                                    result = outcome.message
                                }
                            }
                            testing = false
                        }
                    }
                ) { Text("Test connection") }

                if (testing) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(start = 8.dp),
                        strokeWidth = 2.dp
                    )
                }
            }

            result?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ok) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            }
        }
    }
}
