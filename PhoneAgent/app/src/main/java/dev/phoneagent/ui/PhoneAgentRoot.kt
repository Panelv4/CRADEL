package dev.phoneagent.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.phoneagent.data.AppSettings
import dev.phoneagent.ui.settings.SettingsScreen
import dev.phoneagent.ui.logs.LogsScreen
import dev.phoneagent.ui.stop.ApprovalDialogHost
import dev.phoneagent.ui.setup.OnboardingScreen
import dev.phoneagent.ui.task.TaskScreen

private enum class Tab(val label: String) {
    SETUP("Setup"), TASK("Task"), SETTINGS("Settings"), LOGS("Logs")
}

@Composable
fun PhoneAgentRoot(onRequestNotifications: () -> Unit) {
    var tab by remember { mutableStateOf(Tab.SETUP) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = {
                            Icon(
                                imageVector = when (entry) {
                                    Tab.SETUP -> Icons.Filled.CheckCircle
                                    Tab.TASK -> Icons.Filled.PlayArrow
                                    Tab.SETTINGS -> Icons.Filled.Settings
                                    Tab.LOGS -> Icons.Filled.List
                                },
                                contentDescription = entry.label
                            )
                        },
                        label = { Text(entry.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(Modifier.padding(innerPadding)) {
            when (tab) {
                Tab.SETUP -> OnboardingScreen(onRequestNotifications = onRequestNotifications)
                Tab.TASK -> TaskScreen()
                Tab.SETTINGS -> SettingsScreen()
                Tab.LOGS -> LogsScreen()
            }
            // Rendered above every tab so an approval prompt cannot be missed.
            ApprovalDialogHost()
        }
    }
}
