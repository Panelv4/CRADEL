package dev.phoneagent.ui.logs

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.data.AuditLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Audit log viewer + export.
 *
 * Export writes a plain .jsonl file and hands it to the system share sheet, so the data leaves
 * the device only when the user explicitly sends it somewhere.
 */
@Composable
fun LogsScreen() {
    val context = LocalContext.current
    val app = PhoneAgentApp.instance
    val scope = rememberCoroutineScope()
    val audit = remember { AuditLog(context) }

    var entries by remember { mutableStateOf<List<AuditLog.Entry>>(emptyList()) }
    var sizeText by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        entries = audit.readAll(limitLines = 300).reversed()
        sizeText = "${audit.totalBytes() / 1024} KB on disk"
    }

    // The screen is ONE lazy list (header + entries). A nested LazyColumn inside a
    // verticalScroll Column gets infinite height constraints and crashes at measure time.
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Audit log", style = MaterialTheme.typography.headlineSmall)
        }
        item {
            Text(
                "Every step: what the model proposed, what was decided, what happened. Stored only " +
                    "on this phone. $sizeText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { reload += 1 }) { Text("Refresh") }

                Button(onClick = {
                    scope.launch {
                        val text = withContext(Dispatchers.IO) { audit.exportText() }
                        if (text.isBlank()) {
                            status = "Nothing to export yet."
                            return@launch
                        }
                        val file = java.io.File(context.cacheDir, "phoneagent-audit.jsonl")
                        withContext(Dispatchers.IO) { file.writeText(text) }
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.files",
                            file
                        )
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(
                            Intent.createChooser(share, "Export audit log")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                        status = "Export prepared (${text.lineSequence().count()} lines)."
                    }
                }) { Text("Export .jsonl") }

                OutlinedButton(onClick = {
                    scope.launch {
                        audit.clear()
                        reload += 1
                        status = "Audit log cleared."
                    }
                }) { Text("Clear") }
            }
        }

        status?.let { s ->
            item { Text(s, style = MaterialTheme.typography.bodySmall) }
        }

        if (entries.isEmpty()) {
            item {
                Text(
                    "No entries yet. Run a task and come back.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        items(entries) { entry -> EntryCard(entry) }
    }
}

@Composable
private fun EntryCard(entry: AuditLog.Entry) {
    val time = SimpleDateFormat("MMM d, HH:mm:ss", Locale.US).format(Date(entry.timestamp))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row {
                Text(time, style = MaterialTheme.typography.labelMedium)
                Text(
                    "  step ${entry.step + 1}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                entry.risk?.let {
                    Text(
                        "  $it",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
            Text(entry.action, style = MaterialTheme.typography.bodyMedium)
            entry.thought?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            SelectionContainer {
                Text(
                    entry.result,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
            }
            entry.rawModelOutput?.let { raw ->
                Text(
                    "raw: $raw",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 8,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            Text(
                buildString {
                    append("decision: ").append(entry.decision.ifBlank { "allow" })
                    entry.approval?.let { append(" · approval: ").append(it) }
                    append(if (entry.screenChanged) " · screen changed" else " · no visible change")
                    entry.packageName?.let { append(" · ").append(it) }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
