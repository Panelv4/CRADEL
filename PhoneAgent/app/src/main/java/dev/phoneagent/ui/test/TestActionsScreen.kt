package dev.phoneagent.ui.test

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.phoneagent.actions.Action
import dev.phoneagent.actions.ActionExecutor
import dev.phoneagent.service.PhoneAgentAccessibilityService
import dev.phoneagent.ui.setup.PermissionChecks
import kotlinx.coroutines.launch

/**
 * Proves device control with no model involved.
 *
 * This screen is the Phase 2 acceptance test: dump the tree, tap a node by id, swipe, type,
 * press global buttons, launch an app — and see the real result string for each.
 */
@Composable
fun TestActionsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connected by PhoneAgentAccessibilityService.connected.collectAsState()
    val service = PhoneAgentAccessibilityService.instance

    var log by remember { mutableStateOf(listOf<String>()) }
    var treeText by remember { mutableStateOf<String?>(null) }
    var treeHash by remember { mutableStateOf<String?>(null) }
    var nodeIdInput by remember { mutableStateOf("n1") }
    var textInput by remember { mutableStateOf("hello from PhoneAgent") }
    var packageInput by remember { mutableStateOf("com.android.settings") }

    fun append(line: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        log = (log + "[$stamp] $line").takeLast(60)
    }

    fun run(label: String, block: suspend () -> Unit) {
        scope.launch {
            val executor = service?.executor
            if (executor == null) {
                append("$label -> accessibility service not connected")
                return@launch
            }
            try {
                block()
            } catch (e: Exception) {
                append("$label -> threw ${e::class.simpleName}: ${e.message}")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Test actions", style = MaterialTheme.typography.headlineSmall)
        Text(
            if (connected) {
                "Service connected. These buttons perform real actions on your phone."
            } else {
                "Service not connected — enable accessibility on the Setup tab first."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (connected) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.error
        )

        // ---------------------------------------------------------------- observe
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Observe", style = MaterialTheme.typography.titleMedium)
                Button(
                    enabled = connected,
                    onClick = {
                        scope.launch {
                            val builder = service?.treeBuilder
                            if (builder == null) {
                                append("dump -> service not connected")
                                return@launch
                            }
                            repeat(2) { dev.phoneagent.observation.SettleWatcher.awaitSettled() }
                            val snap = builder.snapshot()
                            treeText = snap.flat.text.ifBlank { "(no interesting nodes found)" }
                            treeHash = snap.hash
                            append(
                                "dump -> ${snap.nodeCount} nodes, hash ${snap.hash}, " +
                                    "${snap.packageName ?: "?"}/${snap.activityName ?: "?"}" +
                                    if (snap.passwordFieldsPresent) " [password field present: text redacted]" else ""
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Dump UI tree") }

                treeHash?.let {
                    Text(
                        "hash: $it",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
                treeText?.let { text ->
                    SelectionContainer {
                        Text(
                            text,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        // ---------------------------------------------------------------- act
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Act", style = MaterialTheme.typography.titleMedium)

                OutlinedTextField(
                    value = nodeIdInput,
                    onValueChange = { nodeIdInput = it },
                    label = { Text("node id (from the dump above)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = connected,
                        onClick = {
                            run("tap_node $nodeIdInput") {
                                report(
                                    "tap_node $nodeIdInput",
                                    service!!.executor!!.execute(Action.TapNode(nodeIdInput)),
                                    ::append
                                )
                            }
                        }
                    ) { Text("tap_node") }
                    OutlinedButton(
                        enabled = connected,
                        onClick = {
                            run("press back") {
                                report(
                                    "press back",
                                    service!!.executor!!.execute(Action.Press("back")),
                                    ::append
                                )
                            }
                        }
                    ) { Text("back") }
                    OutlinedButton(
                        enabled = connected,
                        onClick = {
                            run("press home") {
                                report(
                                    "press home",
                                    service!!.executor!!.execute(Action.Press("home")),
                                    ::append
                                )
                            }
                        }
                    ) { Text("home") }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = connected,
                        onClick = {
                            run("scroll down") {
                                report(
                                    "scroll down",
                                    service!!.executor!!.execute(Action.Scroll(null, "down")),
                                    ::append
                                )
                            }
                        }
                    ) { Text("scroll down") }
                    OutlinedButton(
                        enabled = connected,
                        onClick = {
                            run("swipe up") {
                                val w = context.resources.displayMetrics.widthPixels
                                val h = context.resources.displayMetrics.heightPixels
                                report(
                                    "swipe up",
                                    service!!.executor!!.execute(
                                        Action.Swipe(w / 2, (h * 0.7).toInt(), w / 2, (h * 0.3).toInt())
                                    ),
                                    ::append
                                )
                            }
                        }
                    ) { Text("swipe up") }
                }

                HorizontalDivider()

                OutlinedTextField(
                    value = textInput,
                    onValueChange = { textInput = it },
                    label = { Text("text to type into the focused field") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    enabled = connected,
                    onClick = {
                        run("type_text") {
                            report(
                                "type_text",
                                service!!.executor!!.execute(Action.TypeText(textInput)),
                                ::append
                            )
                        }
                    }
                ) { Text("type into focused field") }

                HorizontalDivider()

                OutlinedTextField(
                    value = packageInput,
                    onValueChange = { packageInput = it },
                    label = { Text("app name or package") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = connected,
                        onClick = {
                            run("open_app $packageInput") {
                                report(
                                    "open_app $packageInput",
                                    service!!.executor!!.execute(Action.OpenApp(packageInput)),
                                    ::append
                                )
                            }
                        }
                    ) { Text("open_app") }
                    OutlinedButton(
                        enabled = connected,
                        onClick = {
                            run("open_url") {
                                report(
                                    "open_url",
                                    service!!.executor!!.execute(Action.OpenUrl("https://example.com")),
                                    ::append
                                )
                            }
                        }
                    ) { Text("open_url") }
                }
            }
        }

        // ---------------------------------------------------------------- log
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Result log", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = { log = emptyList() }) { Text("clear") }
                }
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    itemsIndexed(log) { _, line ->
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
                if (log.isEmpty()) {
                    Text(
                        "Nothing yet. Try \"Dump UI tree\" first, then tap_node with one of the ids.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (!connected) {
            OutlinedButton(
                onClick = {
                    runCatching { context.startActivity(PermissionChecks.accessibilitySettingsIntent()) }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Open accessibility settings") }
        }
    }
}

private fun report(
    label: String,
    result: ActionExecutor.Result,
    append: (String) -> Unit
) {
    val text = when (result) {
        is ActionExecutor.Result.Ok -> "OK  ${result.detail}"
        is ActionExecutor.Result.Failed -> "FAIL ${result.reason}"
        ActionExecutor.Result.Cancelled -> "CANCELLED by user"
    }
    append("$label -> $text")
}
