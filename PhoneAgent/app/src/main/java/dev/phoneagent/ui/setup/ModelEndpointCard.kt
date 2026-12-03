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
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.EndpointVerdict
import dev.phoneagent.llm.LlmFailure
import dev.phoneagent.llm.LocalOnlyPolicy
import dev.phoneagent.llm.OpenAiCompatBackend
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
    val scope = rememberCoroutineScope()

    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var ok by remember { mutableStateOf(false) }

    val verdict = LocalOnlyPolicy.check(settings.baseUrl, settings.localOnly)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Model endpoint", style = MaterialTheme.typography.titleMedium)
            Text(
                settings.baseUrl,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "model: ${settings.modelName} · " +
                    if (settings.localOnly) "local-only ON" else "local-only OFF",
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
                            try {
                                val key = app.keys.loadApiKey()
                                val backend = OpenAiCompatBackend(
                                    baseUrl = settings.baseUrl,
                                    apiKey = key,
                                    modelName = settings.modelName,
                                    localOnly = settings.localOnly
                                )
                                val response = backend.complete(
                                    messages = listOf(
                                        ChatMessage.user("Reply with the single word: ok")
                                    ),
                                    temperature = 0.0,
                                    maxTokens = 8
                                )
                                val text = response.choices.firstOrNull()?.message?.content
                                ok = text != null
                                result = if (text != null) {
                                    "Connected. Model replied: ${text.trim().take(60)}"
                                } else {
                                    "Reached the server, but it returned no choices."
                                }
                            } catch (e: LlmFailure) {
                                ok = false
                                result = e.message
                            } catch (e: Exception) {
                                ok = false
                                result = "Unexpected error: ${e.message}"
                            } finally {
                                testing = false
                            }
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
