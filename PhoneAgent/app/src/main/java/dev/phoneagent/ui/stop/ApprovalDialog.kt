package dev.phoneagent.ui.stop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * In-app approval prompt. Shown over whatever tab is open when a sensitive action is pending.
 * Deny is the dismiss action and the only one reachable by tapping outside.
 */
@Composable
fun ApprovalDialogHost() {
    val pending by ApprovalBroker.pending.collectAsState()
    val request = pending ?: return

    AlertDialog(
        onDismissRequest = { ApprovalBroker.respond(request.id, false) },
        properties = DialogProperties(dismissOnClickOutside = true),
        title = { Text("Approve ${request.risk.label}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(request.reason, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Action: ${request.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "If you do nothing, this is denied and the agent is told to stop.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { ApprovalBroker.respond(request.id, true) }) { Text("Approve") }
        },
        dismissButton = {
            TextButton(onClick = { ApprovalBroker.respond(request.id, false) }) { Text("Deny") }
        },
        modifier = Modifier.fillMaxWidth().padding(8.dp)
    )
}
