package dev.phoneagent.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.phoneagent.shizuku.ShizukuSupport

/**
 * Optional Shizuku status card.
 *
 * Shizuku is genuinely optional, so this card is honest about that: everything above it works
 * without it, and the card says what Shizuku would add rather than implying the app is broken.
 * Activation is done through Wireless Debugging, which needs no PC on Android 11+.
 */
@Composable
fun ShizukuCard() {
    val context = LocalContext.current
    var state by remember { mutableStateOf(ShizukuSupport.state(context)) }

    val ready = state is ShizukuSupport.State.Ready

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row {
                Text("Shizuku (optional)", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (ready) "  active" else "  not active",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (ready) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            Text(
                when (val s = state) {
                    ShizukuSupport.State.NotInstalled ->
                        "Shizuku is not installed. Everything else in PhoneAgent works without it."
                    ShizukuSupport.State.InstalledNotRunning ->
                        "Installed but not running. Open the Shizuku app and start it via " +
                            "Wireless Debugging (Developer options → Wireless debugging → pair)."
                    ShizukuSupport.State.PermissionRequired ->
                        "Running. Tap below to grant PhoneAgent access."
                    is ShizukuSupport.State.Ready ->
                        "Ready (Shizuku ${s.version}). " +
                            if (ShizukuSupport.shellExecutionAvailable) {
                                "Adds shell-level actions: turning Wi-Fi or mobile data on/off " +
                                    "directly, reading Wi-Fi state, and starting a specific activity."
                            } else {
                                "Permission granted, but this Shizuku version does not expose " +
                                    "shell execution to apps, so no shell command can run. " +
                                    "PhoneAgent keeps using Accessibility, which needs nothing here."
                            }
                    is ShizukuSupport.State.Error -> s.message
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                "Shizuku cannot bypass the safety layer: only a fixed allow-list of commands is " +
                    "permitted, and no screen text or model output is ever passed to a shell.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state) {
                    ShizukuSupport.State.PermissionRequired -> OutlinedButton(
                        onClick = {
                            ShizukuSupport.requestPermission()
                        }
                    ) { Text("Grant access") }

                    ShizukuSupport.State.NotInstalled,
                    ShizukuSupport.State.InstalledNotRunning -> OutlinedButton(
                        onClick = { ShizukuSupport.openShizuku(context) }
                    ) { Text("Open Shizuku") }

                    else -> Unit
                }

                OutlinedButton(onClick = { state = ShizukuSupport.state(context) }) {
                    Text("Re-check")
                }
            }
        }
    }
}
