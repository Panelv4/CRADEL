package dev.phoneagent.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.data.AllowListRepository
import dev.phoneagent.data.AppSettings
import dev.phoneagent.policy.AppClassification
import kotlinx.coroutines.launch

/**
 * Allow / deny list editor.
 *
 * Default-deny is explained rather than hidden: the list starts empty, banking and
 * password-manager apps are blocked by category even if the list is empty, and adding an app to
 * the allow list is the only way to override that.
 */
@Composable
fun PolicySettings(settings: AppSettings) {
    val app = PhoneAgentApp.instance
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    fun apply(transform: (AppSettings) -> AppSettings) {
        scope.launch { app.settings.update(transform) }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("App access", style = MaterialTheme.typography.titleMedium)
            Text(
                "Banking, wallet, password-manager and authenticator apps are blocked even when " +
                    "these lists are empty. Blocking wins over allowing.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("package id, e.g. com.example.app") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val normalized = AllowListRepository.normalize(input)
                    if (normalized == null) {
                        message = "That does not look like a package id (expect a dot, no spaces)."
                        return@OutlinedButton
                    }
                    val category = AppClassification.classify(normalized)
                    apply { AllowListRepository.allow(it, normalized) }
                    message = if (category == AppClassification.Category.FINANCIAL_OR_SECRETS) {
                        "Allowed $normalized — note this overrides the default block for " +
                            AppClassification.describe(category) + "."
                    } else {
                        "Allowed $normalized"
                    }
                    input = ""
                }) { Text("Allow") }

                OutlinedButton(onClick = {
                    val normalized = AllowListRepository.normalize(input)
                    if (normalized == null) {
                        message = "That does not look like a package id."
                        return@OutlinedButton
                    }
                    apply { AllowListRepository.deny(it, normalized) }
                    message = "Denied $normalized"
                    input = ""
                }) { Text("Deny") }
            }

            if (settings.allowlist.isNotEmpty()) {
                Text("Allowed", style = MaterialTheme.typography.labelLarge)
                settings.allowlist.sorted().forEach { pkg ->
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(
                            pkg,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = {
                            apply { AllowListRepository.clear(it, pkg) }
                        }) { Text("remove") }
                    }
                }
            }

            if (settings.denylist.isNotEmpty()) {
                Text("Denied", style = MaterialTheme.typography.labelLarge)
                settings.denylist.sorted().forEach { pkg ->
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(
                            pkg,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = {
                            apply { AllowListRepository.clear(it, pkg) }
                        }) { Text("remove") }
                    }
                }
            }

            Text(
                "Always blocked regardless of these lists: password fields, secure screens, " +
                    "and captcha/lock-screen interaction.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/**
 * Read-only summary of what the policy engine will escalate. Keeps the user from having to read
 * source code to know when they will be interrupted.
 */
@Composable
fun RiskSummaryCard() {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("When you will be asked", style = MaterialTheme.typography.titleMedium)
            listOf(
                "Sending: messages, email, posts, calls",
                "Money: payments, orders, transfers",
                "Deleting: delete, erase, reset, uninstall",
                "Installing apps or APKs",
                "Security: permissions, device admin, lock screen",
                "Logins and anything typed into a credential screen"
            ).forEach { line ->
                Row {
                    Text("•  ", style = MaterialTheme.typography.bodySmall)
                    Text(
                        line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                "With confirmations turned off, the unrecoverable ones are refused outright " +
                    "instead of running unattended.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}
