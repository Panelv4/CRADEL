package dev.phoneagent.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.data.AppSettings
import dev.phoneagent.llm.BackendKind
import dev.phoneagent.llm.EndpointClassifier
import dev.phoneagent.llm.ModelCatalog
import dev.phoneagent.llm.TermuxGuide
import dev.phoneagent.llm.Throughput
import dev.phoneagent.llm.explain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Backend picker + Termux setup guide + model discovery + measured throughput.
 *
 * The guide is generated from the current settings so the commands always match the configured
 * port, and every command is copy-to-clipboard because typing `--mmproj` on a phone keyboard is
 * miserable.
 */
@Composable
fun LocalModelSettings(settings: AppSettings) {
    val app = PhoneAgentApp.instance
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    var models by remember { mutableStateOf<List<ModelCatalog.Model>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val port = runCatching { java.net.URI(settings.baseUrl).port }.getOrNull()
        ?.takeIf { it > 0 } ?: 8080

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Backend", style = MaterialTheme.typography.titleMedium)

            // P6-1: selectable backends; ON_DEVICE is selectable on purpose — it
            // refuses to run with an honest message instead of pretending (runRefusal).
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // ChatGPT plan is offered only once sign-in is configured (no dead options).
                BackendKind.entries.filter { it != BackendKind.CHATGPT_PLAN || dev.phoneagent.auth.AuthConfig.production().isConfigured }.forEach { kind ->
                    FilterChip(
                        selected = settings.backendKind == kind,
                        onClick = {
                            scope.launch {
                                app.settings.update { it.copy(backendKind = kind) }
                            }
                        },
                        label = { Text(kind.label, maxLines = 1) }
                    )
                }
            }
            Text(
                settings.backendKind.explain(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                settings.baseUrl,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace
            )
            Text(
                EndpointClassifier.classify(settings.baseUrl)?.let {
                    if (it.isLoopback) "loopback — this phone only" else "remote: ${it.host}"
                } ?: "unparseable URL",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    status = null
                    scope.launch {
                        val result = fetchModels(settings)
                        models = result.first
                        status = result.second
                        busy = false
                    }
                }
            ) { Text(if (busy) "Asking the server…" else "Fetch model list from /v1/models") }

            models.forEach { model ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(
                        model.id,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = {
                        scope.launch { app.settings.update { it.copy(modelName = model.id) } }
                        status = "Model set to ${model.id}"
                    }) { Text("use") }
                }
            }

            status?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    // ------------------------------------------------------------------ Termux guide
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("llama.cpp in Termux", style = MaterialTheme.typography.titleMedium)
            Text(
                "Generated for port $port. Paste these in Termux, in order.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val steps = TermuxGuide.fullSetup(
                port = port,
                modelFile = "/sdcard/Download/model.gguf",
                contextSize = settings.contextWindow,
                threads = 4,
                jinja = !settings.grammarConstrained
            )
            steps.forEach { step ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(step.title, style = MaterialTheme.typography.labelLarge)
                    SelectionContainer {
                        Text(
                            step.command,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString(step.command))
                            status = "Copied: ${step.title}"
                        }) { Text("copy") }
                    }
                    Text(
                        step.note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text("Vision (needs a projector file)", style = MaterialTheme.typography.labelLarge)
            SelectionContainer {
                Text(
                    TermuxGuide.startCommand(
                        port = port,
                        modelFile = "/sdcard/Download/model.gguf",
                        contextSize = settings.contextWindow,
                        threads = 4,
                        mmproj = "/sdcard/Download/mmproj.gguf",
                        jinja = !settings.grammarConstrained
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }

    // ------------------------------------------------------------------ model sizing
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Which model for 8 GB", style = MaterialTheme.typography.titleMedium)
            ModelRow("Qwen2.5-3B-Instruct Q4_K_M", "~2.0 GB", "best balance for this loop")
            ModelRow("Llama-3.2-3B-Instruct Q4_K_M", "~2.0 GB", "good alternative")
            ModelRow("Qwen2.5-1.5B-Instruct Q4_K_M", "~1.0 GB", "fast, loses multi-step plans")
            ModelRow("Qwen2.5-7B-Instruct Q4_K_M", "~4.5 GB", "most accurate, usually too slow")
            Text(
                "Rule of thumb: weights + ~30% for context and overhead must fit in free RAM. " +
                    "On 8 GB with Android using ~3 GB, stay at or below 4 GB of weights.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // ------------------------------------------------------------------ throughput
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Measured speed on this phone", style = MaterialTheme.typography.titleMedium)
            val tracker = ThroughputTrackerHolder.tracker
            Text(
                Throughput.advice(tracker.tokensPerSecond(), tracker.samples),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (tracker.samples > 0) {
                Text(
                    "samples: ${tracker.samples} · last model: ${tracker.last?.modelLabel ?: "?"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                "Sustained inference heats the SoC; the governor throttles within minutes. If " +
                    "steps get slower over a long task, that is thermal throttling, not a bug.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Singleton holder so the loop and the settings screen share one measurement. */
object ThroughputTrackerHolder {
    val tracker = Throughput.Tracker()
}

@Composable
private fun ModelRow(name: String, size: String, note: String) {
    Column {
        Text(name, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        Text(
            "$size · $note",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** GET /v1/models. Returns the parsed list and a human status line. */
private suspend fun fetchModels(settings: AppSettings): Pair<List<ModelCatalog.Model>, String> {
    val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    val url = "${settings.baseUrl.trimEnd('/')}/models"
    return withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext emptyList<ModelCatalog.Model>() to
                        "HTTP ${response.code} from $url"
                }
                val body = response.body?.string()
                val parsed = ModelCatalog.parseModels(body)
                if (parsed.isEmpty()) {
                    return@withContext emptyList<ModelCatalog.Model>() to
                        "Reached the server but found no model ids in the response."
                }
                parsed to "Found ${parsed.size} model(s). Tap \"use\" to select one."
            }
        } catch (e: Exception) {
            emptyList<ModelCatalog.Model>() to
                "Could not reach $url — is llama-server still running in Termux?"
        }
    }
}
