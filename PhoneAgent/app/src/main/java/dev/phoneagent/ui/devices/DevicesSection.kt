package dev.phoneagent.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.window.DialogProperties
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.collab.PairingHandshake
import dev.phoneagent.collab.TaskStatus
import kotlinx.coroutines.launch

/** Additive Settings card — pairing, listen, tasks. Not a new bottom tab. */
@Composable
fun DevicesSection() {
    val host = PhoneAgentApp.instance.collab
    val node = host.node
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf(node.displayedPin ?: "—") }
    var hostPort by remember { mutableStateOf(node.prefs.load().lastHost) }
    var joinPin by remember { mutableStateOf("") }
    var taskText by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(node.awareness().let { "id ${it.deviceId}" }) }
    var proactive by remember { mutableStateOf(node.prefs.load().proactive) }
    val peers = node.pairing.peers()
    val tasks = node.tasks.all()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Devices", style = MaterialTheme.typography.titleMedium)
            Text(
                "Pair a Windows CRADEL over host:port (same Wi-Fi not required). " +
                    "API keys never travel in shared tasks.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text("This phone: ${node.identity().deviceId}", style = MaterialTheme.typography.labelLarge)
            Text(status, style = MaterialTheme.typography.bodySmall)
            Text("PIN: $pin", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    val p = PairingHandshake.generatePin()
                    pin = p
                    val port = node.prefs.load().listenPort
                    node.startListening(port, p)
                    node.prefs.save(node.prefs.load().copy(acceptCollaborations = true))
                    status = "listening on $port"
                }) { Text("Listen") }
                OutlinedButton(onClick = {
                    node.stopListening()
                    status = "not listening"
                }) { Text("Stop") }
            }
            OutlinedTextField(
                value = hostPort,
                onValueChange = { hostPort = it },
                label = { Text("Peer host:port") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = joinPin,
                onValueChange = { joinPin = it },
                label = { Text("Peer's PIN") },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = {
                val parts = hostPort.trim().split(":")
                if (parts.size != 2) {
                    status = "need host:port"
                    return@Button
                }
                node.prefs.save(node.prefs.load().copy(lastHost = hostPort.trim()))
                scope.launch {
                    try {
                        node.connect(parts[0], parts[1].toInt(), joinPin.trim())
                        status = "connected"
                    } catch (e: Exception) {
                        status = "join failed: ${e.message}"
                    }
                }
            }) { Text("Join peer") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Suggest work to the peer", modifier = Modifier.weight(1f))
                Switch(checked = proactive, onCheckedChange = {
                    proactive = it
                    node.prefs.save(node.prefs.load().copy(proactive = it))
                })
            }
            OutlinedTextField(
                value = taskText,
                onValueChange = { taskText = it },
                label = { Text("Task for the peer") },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = {
                scope.launch {
                    try {
                        val t = node.propose(taskText)
                        status = "proposed ${t.id}"
                    } catch (e: Exception) {
                        status = "propose failed: ${e.message}"
                    }
                }
            }) { Text("Send to peer") }
            if (peers.isEmpty()) {
                Text("No paired devices.", style = MaterialTheme.typography.bodySmall)
            } else {
                peers.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${p.displayName} ${p.deviceId} ${if (p.revokedAtMs != null) "(revoked)" else ""}")
                        TextButton(onClick = {
                            node.revokePeer(p.deviceId)
                            status = "revoked ${p.deviceId}"
                        }) { Text("Revoke") }
                    }
                }
            }
            tasks.takeLast(8).forEach { t ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${t.status} ${t.title.take(32)}", modifier = Modifier.weight(1f))
                    if (t.status == TaskStatus.PROPOSED && t.assigneeDeviceId == node.identity().deviceId) {
                        TextButton(onClick = { scope.launch { node.accept(t.id) } }) { Text("Accept") }
                        TextButton(onClick = { scope.launch { node.decline(t.id, "declined") } }) { Text("Decline") }
                    }
                    if (t.isOpen()) {
                        TextButton(onClick = { scope.launch { node.cancel(t.id) } }) { Text("Cancel") }
                    }
                }
            }
        }
    }
}

/** Deny-default incoming propose, same overlay rules as local approvals. */
@Composable
fun IncomingCollabHost() {
    val host = PhoneAgentApp.instance.collab
    val incoming by host.incoming.collectAsState()
    val task = incoming ?: return
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = {
            scope.launch { host.node.decline(task.id, "dismissed") }
            host.clearIncoming()
        },
        properties = DialogProperties(dismissOnClickOutside = true),
        title = { Text("Incoming collaboration?") },
        text = {
            Text("From ${task.originDeviceId}: ${task.title}\nDeny is the default if you dismiss.")
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch { host.node.accept(task.id) }
                host.clearIncoming()
            }) { Text("Accept") }
        },
        dismissButton = {
            TextButton(onClick = {
                scope.launch { host.node.decline(task.id, "denied") }
                host.clearIncoming()
            }) { Text("Deny") }
        },
    )
}
