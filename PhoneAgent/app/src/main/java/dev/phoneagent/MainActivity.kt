package dev.phoneagent

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.phoneagent.ui.PhoneAgentRoot
import dev.phoneagent.ui.theme.PhoneAgentTheme

class MainActivity : ComponentActivity() {

    private var notificationsGranted by mutableStateOf(false)
    private var voiceRequestVersion by mutableIntStateOf(0)

    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationsGranted = granted
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == dev.phoneagent.service.FloatingOrbService.ACTION_TALK) {
            voiceRequestVersion += 1
        }
        enableEdgeToEdge()
        notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        setContent {
            PhoneAgentTheme {
                PhoneAgentRoot(
                    voiceRequestVersion = voiceRequestVersion,
                    onVoiceRequestHandled = { consumeVoiceRequest() },
                    onRequestNotifications = {
                        // P3: never re-request an already-granted permission; record the
                        // ask so DENIED vs NOT_REQUESTED stays distinguishable. Android
                        // owns the decision — this only opens its dialog when needed.
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            dev.phoneagent.ui.setup.PermissionStatusPolicy
                                .shouldRequestRuntime(notificationsGranted)
                        ) {
                            dev.phoneagent.ui.setup.PermissionChecks
                                .markNotificationsRequested(this)
                            requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                )
            }
        }
    }

    private fun consumeVoiceRequest() {
        voiceRequestVersion = 0
        intent?.action = null
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == dev.phoneagent.service.FloatingOrbService.ACTION_TALK) {
            voiceRequestVersion += 1
        }
    }
}
