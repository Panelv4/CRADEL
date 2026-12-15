package dev.phoneagent.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.phoneagent.ui.chat.AssistantScreen
import dev.phoneagent.ui.life.LifeScreen
import dev.phoneagent.ui.logs.LogsScreen
import dev.phoneagent.ui.settings.SettingsScreen
import dev.phoneagent.ui.setup.OnboardingScreen
import dev.phoneagent.ui.stop.ApprovalDialogHost

private enum class Tab(val label: String) {
    ASSISTANT("Assistant"), LIFE("Life"), SETUP("Setup"), SETTINGS("Settings"), LOGS("Activity")
}

@Composable
fun PhoneAgentRoot(
    voiceRequestVersion: Int = 0,
    onVoiceRequestHandled: () -> Unit = {},
    onRequestNotifications: () -> Unit
) {
    var tab by remember { mutableStateOf(Tab.ASSISTANT) }
    androidx.compose.runtime.LaunchedEffect(voiceRequestVersion) {
        if (voiceRequestVersion > 0) tab = Tab.ASSISTANT
    }

    Scaffold(
        containerColor = Color(0xFF080705),
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF120D08)) {
                Tab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = {
                            Icon(
                                imageVector = when (entry) {
                                    Tab.ASSISTANT -> Icons.Filled.Face
                                    Tab.LIFE -> Icons.Filled.Favorite
                                    Tab.SETUP -> Icons.Filled.CheckCircle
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
                Tab.ASSISTANT -> AssistantScreen(voiceRequestVersion, onVoiceRequestHandled)
                Tab.LIFE -> LifeScreen()
                Tab.SETUP -> OnboardingScreen(onRequestNotifications = onRequestNotifications)
                Tab.SETTINGS -> SettingsScreen()
                Tab.LOGS -> LogsScreen()
            }
            // Rendered above every tab so an approval prompt cannot be missed.
            ApprovalDialogHost()
            // P4: SAF folder-grant prompt for read_file, same hosting rules.
            dev.phoneagent.ui.files.FileAccessDialogHost()
            dev.phoneagent.ui.devices.IncomingCollabHost()
        }
    }
}
