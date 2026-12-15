package dev.phoneagent.ui.setup

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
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
import dev.phoneagent.service.PhoneAgentAccessibilityService
import dev.phoneagent.ui.components.StatusCard

/**
 * The Phase 1 acceptance surface: every gate the agent needs, checked live, with the exact
 * tap that fixes it. Status is recomputed on resume and on a manual refresh, so the user can
 * leave to Settings, come back, and see the change without restarting the app.
 */
@Composable
fun OnboardingScreen(onRequestNotifications: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var state by remember { mutableStateOf(PermissionChecks.readAll(context)) }
    var refreshTick by remember { mutableStateOf(0) }

    val serviceConnected by PhoneAgentAccessibilityService.connected.collectAsState()
    val currentPackage by PhoneAgentAccessibilityService.currentPackage.collectAsState()
    val eventCount by PhoneAgentAccessibilityService.eventCount.collectAsState()

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                state = PermissionChecks.readAll(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Re-read on explicit refresh as well as whenever the accessibility binding flips.
    DisposableEffect(refreshTick, serviceConnected) {
        state = PermissionChecks.readAll(context)
        onDispose { }
    }

    val grantedCount = listOf(
        state.accessibility,
        state.notifications,
        state.overlay,
        state.batteryExempt
    ).count { it }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Setup checklist", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Nothing runs until you start a task yourself. PhoneAgent reads the screen only " +
                "while a task is active and stops immediately when you press STOP.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        LinearProgressIndicator(progress = { grantedCount / 4f }, modifier = Modifier.fillMaxWidth())
        Text("$grantedCount of 4 ready", style = MaterialTheme.typography.labelLarge)

        // --- Accessibility -----------------------------------------------------------------
        StatusCard(
            title = "Accessibility service",
            description = if (state.accessibility && serviceConnected) {
                "Connected. Foreground app: ${currentPackage ?: "—"} · $eventCount events received."
            } else if (state.accessibility) {
                "Enabled in system settings, but not connected yet. Toggle it off and on again if " +
                    "this persists — some realme UI builds drop the binding after a reboot."
            } else {
                "Required. This is how PhoneAgent reads the screen and taps for you."
            },
            ok = state.accessibility && serviceConnected,
            actionLabel = if (state.accessibility) "Open accessibility settings" else "Enable it",
            onAction = { runCatching { context.startActivity(PermissionChecks.accessibilitySettingsIntent()) } }
        )

        // --- Restricted settings (Android 13+) ---------------------------------------------
        if (PermissionChecks.restrictedSettingsMatters) {
            StatusCard(
                title = "Allow restricted settings",
                description = "Android ${Build.VERSION.RELEASE} blocks accessibility for sideloaded apps until you allow it once. " +
                    "Open App info → tap the ⋮ menu (top right) → \"Allow restricted settings\" → confirm. " +
                    "That menu item only appears if the app is installed from outside the Play Store — which it is. " +
                    "Do this before toggling accessibility, otherwise the toggle greyed out or gets switched back off.",
                ok = state.accessibility,
                actionLabel = "Open App info",
                onAction = { runCatching { context.startActivity(PermissionChecks.appDetailsIntent(context)) } }
            )
        }

        // --- Notifications -----------------------------------------------------------------
        StatusCard(
            title = "Notifications",
            // P3: explain why before Android's dialog appears; the app never claims it
            // can grant the permission itself, and never re-asks once granted.
            description = dev.phoneagent.ui.setup.PermissionStatusPolicy.NOTIFICATION_RATIONALE,
            ok = state.notifications,
            actionLabel = if (state.notifications) null else "Allow",
            onAction = if (state.notifications) null else onRequestNotifications
        )

        // --- Overlay -----------------------------------------------------------------------
        StatusCard(
            title = "Display over other apps",
            description = "Allows the task STOP control and the optional floating CRADEL voice orb to appear over other apps.",
            ok = state.overlay,
            actionLabel = "Grant",
            onAction = {
                runCatching { context.startActivity(PermissionChecks.overlaySettingsIntent(context)) }
            }
        )
        FloatingOrbCard()

        // --- Battery -----------------------------------------------------------------------
        StatusCard(
            title = "Battery optimization exemption",
            description = "realme UI freezes background apps aggressively. Without this, the agent " +
                "loop (and Termux running llama.cpp) can be killed mid-task.",
            ok = state.batteryExempt,
            actionLabel = "Request exemption",
            onAction = {
                runCatching { context.startActivity(PermissionChecks.batterySettingsIntent(context)) }
            }
        )

        // --- OEM-specific ------------------------------------------------------------------
        val oem = Oem.detect()
        if (oem != Oem.OTHER) {
            StatusCard(
                title = "Background autostart (${oem.name.lowercase()})",
                description = oemGuidance(oem),
                ok = false,
                optional = true,
                actionLabel = "Try to open the autostart screen",
                onAction = {
                    val intent = PermissionChecks.oemAutostartIntent()
                        ?: PermissionChecks.appDetailsIntent(context)
                    runCatching { context.startActivity(intent) }
                }
            )
        }

        // --- Optional Shizuku --------------------------------------------------------------
        ShizukuCard()

        // --- Model endpoint ----------------------------------------------------------------
        ModelEndpointCard()

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("What PhoneAgent cannot do", style = MaterialTheme.typography.titleSmall)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                BulletList(
                    listOf(
                        "See or tap inside FLAG_SECURE apps (banking, password managers). It hands control back to you.",
                        "Unlock the screen, enter a PIN, or read OTPs.",
                        "Solve captchas or evade anti-bot checks.",
                        "Automate the \"Allow restricted settings\" toggle — Android gives no API for it.",
                        "Survive every OEM background kill reliably; the checklist above is a mitigation."
                    )
                )
            }
        }

        Button(
            onClick = { refreshTick += 1 },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null)
            Text("  Refresh status")
        }
    }
}

@Composable
private fun BulletList(items: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEach { item ->
            Row(verticalAlignment = Alignment.Top) {
                Text("•  ", style = MaterialTheme.typography.bodySmall)
                Text(
                    item,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun oemGuidance(oem: Oem): String = when (oem) {
    Oem.REALME -> "realme UI: Settings → Apps → App management → PhoneAgent → Battery → " +
        "\"No restrictions\" (or \"Allow background activity\"), plus turn on Autostart. " +
        "Then open Recents, pull PhoneAgent's card down and tap the lock icon. Do the same for Termux."

    Oem.XIAOMI -> "MIUI/HyperOS: enable Autostart for PhoneAgent and Termux, set Battery saver to " +
        "\"No restrictions\", and lock both in Recents."

    Oem.SAMSUNG -> "Samsung: Settings → Battery → Background usage limits → remove PhoneAgent from " +
        "\"Deep sleeping apps\"."

    Oem.HUAWEI -> "EMUI: Settings → Battery → App launch → PhoneAgent → Manage manually, enable all " +
        "three toggles."

    Oem.ONEPLUS -> "ColorOS/OxygenOS: set battery usage to \"Allow background activity\" and enable " +
        "Autostart for PhoneAgent and Termux."

    Oem.OTHER -> ""
}
