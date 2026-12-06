package dev.phoneagent.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.phoneagent.service.FloatingOrbService

/** Explicit opt-in for the persistent overlay; no passive/background microphone mode. */
@Composable
fun FloatingOrbCard() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var enabled by remember { mutableStateOf(FloatingOrbService.isEnabled(context)) }
    var waitingForOverlayPermission by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enabled = FloatingOrbService.isEnabled(context)
                if (waitingForOverlayPermission) {
                    waitingForOverlayPermission = false
                    if (PermissionChecks.overlayGranted(context)) {
                        enabled = FloatingOrbService.enable(context)
                        message = if (enabled) "Orb is floating. Tap it to start voice input; it does not listen until tapped." else "Couldn't start the floating orb. Check your notification and battery settings."
                    } else {
                        message = "Overlay permission is still off. Turn on Display over other apps, then enable the orb."
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Floating CRADEL orb", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Keep the ember orb below the camera while PhoneAgent is in the background. Tap it to open voice input. The microphone stays off until you tap; an ongoing notification lets you turn it off.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { turnOn ->
                        if (turnOn) {
                            if (!PermissionChecks.overlayGranted(context)) {
                                waitingForOverlayPermission = true
                                message = "Allow PhoneAgent to display over other apps, then return here."
                                runCatching { context.startActivity(PermissionChecks.overlaySettingsIntent(context)) }
                            } else {
                                enabled = FloatingOrbService.enable(context)
                                message = if (enabled) "Orb is floating. Tap it to start voice input; it does not listen until tapped." else "Couldn't start the orb. Please try again."
                            }
                        } else {
                            waitingForOverlayPermission = false
                            FloatingOrbService.disable(context)
                            enabled = false
                            message = "Floating orb turned off."
                        }
                    }
                )
            }
            message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
        }
    }
}
