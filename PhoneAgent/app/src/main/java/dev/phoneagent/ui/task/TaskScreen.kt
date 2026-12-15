package dev.phoneagent.ui.task

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.OutlinedButton
import dev.phoneagent.ui.test.TestActionsScreen
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.data.AppSettings
import dev.phoneagent.ui.setup.PermissionChecks
import dev.phoneagent.ui.setup.PermissionChecks as Permissions
import dev.phoneagent.agent.AgentRuntime
import dev.phoneagent.ui.run.RunScreen
import dev.phoneagent.ui.voice.rememberVoiceInput
import androidx.compose.foundation.layout.Row
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext

/**
 * Task entry.
 *
 * Phase 3: Start actually launches the agent loop (through [AgentRuntime]) and switches to the
 * live run view. Prerequisites are checked before starting rather than failing mid-run.
 */
@Composable
fun TaskScreen() {
    val context = LocalContext.current
    val app = PhoneAgentApp.instance
    val settings by app.settings.settings.collectAsState(initial = AppSettings())
    var task by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var showTests by remember { mutableStateOf(false) }
    var showRun by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    if (showRun) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
            RunScreen(onBack = { showRun = false })
        }
        return
    }

    if (showTests) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.TextButton(onClick = { showTests = false }) {
                    Text("< Back")
                }
                TestActionsScreen()
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("New task", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Describe the goal in plain language. PhoneAgent plans it step by step and asks " +
                "before anything sensitive.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Templates first: a concrete goal is what small local models actually need.
        if (task.isBlank()) {
            Text("Try one of these", style = MaterialTheme.typography.labelLarge)
            dev.phoneagent.data.TaskTemplates.all().take(6).forEach { template ->
                OutlinedButton(
                    onClick = { task = template.task },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(template.title) }
            }
        }

        val voiceWarning = settings.localOnly
        val startVoice = rememberVoiceInput(
            onResult = { spoken ->
                task = spoken
                message = if (voiceWarning) {
                    "Heads-up: your phone's speech recogniser usually sends audio to a cloud " +
                        "service, even though the model endpoint is local."
                } else {
                    null
                }
            },
            onError = { err -> message = err }
        )

        OutlinedTextField(
            value = task,
            onValueChange = { task = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("What should PhoneAgent do?") },
            placeholder = { Text("e.g. Open Settings and turn on Wi-Fi") },
            minLines = 3
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { startVoice() }) { Text("Speak task") }
            OutlinedButton(onClick = { task = "" }) { Text("Clear") }
        }

        Button(
            onClick = {
                val state = PermissionChecks.readAll(context)
                if (task.isBlank()) {
                    message = "Type a task first."
                    return@Button
                }
                if (!state.accessibility) {
                    message = "Accessibility is not enabled yet — fix it on the Setup tab."
                    return@Button
                }
                if (AgentRuntime.isRunning && !AgentRuntime.isIdleRun) {
                    message = "A run is already active. Stop it first."
                    return@Button
                }
                if (!Permissions.overlayGranted(context)) {
                    message = "Grant \"Display over other apps\" first so the STOP button can " +
                        "appear. Fix it on the Setup tab."
                    return@Button
                }
                // The service owns the wake lock, notification and floating STOP.
                dev.phoneagent.service.AgentService.start(context, task.trim())
                showRun = true
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (settings.dryRun) "Start task (dry run)" else "Start task") }

        message?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }

        OutlinedButton(
            onClick = { showTests = true },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Open test actions (Phase 2)") }

        settings.let { s ->
            Text(
                "Endpoint: ${s.baseUrl} · model ${s.modelName} · " +
                    if (s.localOnly) "local-only" else "remote",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Limits: ${s.maxSteps} steps, ${s.maxRuntimeMinutes} min. " +
                    "Phase 4 adds approvals and the floating STOP; for now the run view's STOP " +
                    "button is the kill switch.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
