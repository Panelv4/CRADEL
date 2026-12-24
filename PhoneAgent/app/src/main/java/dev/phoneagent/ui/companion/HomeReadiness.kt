package dev.phoneagent.ui.companion

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.data.ProviderProfile
import dev.phoneagent.ui.setup.PermissionChecks

/** One thing still missing before tasks can run; [intent] null means "open Settings". */
data class Missing(val name: String, val intent: Intent?)

/** Real permission / API key state, re-read every time the screen resumes. */
@Composable
fun rememberMissing(context: Context, profile: ProviderProfile): List<Missing> {
    var missing by remember { mutableStateOf(emptyList<Missing>()) }
    var resumes by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumes++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(profile, resumes) {
        val noKey = profile.kind == ProviderProfile.Kind.CLOUD &&
            PhoneAgentApp.instance.keys.loadApiKey(profile.id).isNullOrBlank()
        missing = buildList {
            if (!PermissionChecks.accessibilityEnabled(context)) {
                add(Missing("Accessibility", PermissionChecks.accessibilitySettingsIntent()))
            }
            if (!PermissionChecks.contactsGranted(context)) {
                add(Missing("Contacts", PermissionChecks.appDetailsIntent(context)))
            }
            if (!PermissionChecks.overlayGranted(context)) {
                add(Missing("Overlay", PermissionChecks.overlaySettingsIntent(context)))
            }
            if (noKey) add(Missing("API key", null))
        }
    }
    return missing
}
