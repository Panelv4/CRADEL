package dev.phoneagent.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.phoneagent.ui.chat.AssistantScreen
import dev.phoneagent.ui.life.LifeScreen
import dev.phoneagent.ui.logs.LogsScreen
import dev.phoneagent.ui.settings.SettingsScreen
import dev.phoneagent.ui.setup.OnboardingScreen
import dev.phoneagent.ui.stop.ApprovalDialogHost
import dev.phoneagent.ui.theme.Cradel

private enum class Tab(val label: String) {
    ASSISTANT("Chat"), LIFE("Life"), SETUP("Setup"), SETTINGS("Settings"), LOGS("Activity")
}

@Composable
fun PhoneAgentRoot(
    voiceRequestVersion: Int = 0,
    onVoiceRequestHandled: () -> Unit = {},
    onRequestNotifications: () -> Unit
) {
    var tab by remember { mutableStateOf(Tab.ASSISTANT) }
    LaunchedEffect(voiceRequestVersion) {
        if (voiceRequestVersion > 0) tab = Tab.ASSISTANT
    }

    Scaffold(
        containerColor = Cradel.Bg,
        bottomBar = {
            NavigationBar(containerColor = Cradel.Surface, tonalElevation = 0.dp) {
                val colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Cradel.Amber,
                    selectedTextColor = Cradel.Amber,
                    unselectedIconColor = Cradel.Muted,
                    unselectedTextColor = Cradel.Muted,
                    indicatorColor = Cradel.Surface2,
                )
                Tab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        colors = colors,
                        icon = {
                            Icon(
                                imageVector = when (entry) {
                                    Tab.ASSISTANT -> Icons.Outlined.ChatBubbleOutline
                                    Tab.LIFE -> Icons.Outlined.FavoriteBorder
                                    Tab.SETUP -> Icons.Outlined.VerifiedUser
                                    Tab.SETTINGS -> Icons.Outlined.Settings
                                    Tab.LOGS -> Icons.Outlined.List
                                },
                                contentDescription = entry.label
                            )
                        },
                        label = { Text(entry.label, fontSize = 11.sp) }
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
            ApprovalDialogHost()
            dev.phoneagent.ui.tools.ToolChooserHost()
            dev.phoneagent.ui.files.FileAccessDialogHost()
            dev.phoneagent.ui.devices.IncomingCollabHost()
        }
    }
}
