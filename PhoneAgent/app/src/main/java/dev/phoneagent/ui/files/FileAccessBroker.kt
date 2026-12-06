package dev.phoneagent.ui.files

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.phoneagent.ui.stop.ApprovalBroker
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * P4 — broker between the file-inspection executor and the user, mirroring
 * [ApprovalBroker]: one pending request, id-bound response, bounded wait, default DENY.
 * The executor suspends here while the system folder picker is open; the dialog hosts
 * the SAF launcher (OpenDocumentTree) and persists read grants on pick.
 */
object FileAccessBroker {

    data class Pending(val id: Long, val path: String)

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    private val seq = AtomicLong(0)
    private var current: CompletableDeferred<Uri?>? = null

    /** Called from the executor (IO dispatcher). Null = denied/cancelled/timed out. */
    suspend fun requestTreeAccess(path: String): Uri? {
        // Supersede any stale request rather than leaving it dangling (ApprovalBroker
        // cancelAll does the same for approvals).
        current?.complete(null)
        val deferred = CompletableDeferred<Uri?>()
        current = deferred
        _pending.value = Pending(seq.incrementAndGet(), path)
        return try {
            withTimeoutOrNull(120_000) { deferred.await() }
        } finally {
            _pending.value = null
            if (current === deferred) current = null
        }
    }

    /** UI callback: a tree was picked (or the dialog denied/cancelled — uri null). */
    fun onTreePicked(uri: Uri?) {
        _pending.value = null
        current?.complete(uri)
        current = null
    }
}

/**
 * Grant prompt shown over whatever tab is open, exactly like [ApprovalDialogHost].
 * Deny (and dismissing) resolves null — the executor then returns an accurate
 * permission-denied result instead of pretending to read.
 */
@Composable
fun FileAccessDialogHost() {
    val pending by FileAccessBroker.pending.collectAsState()
    val request = pending ?: return
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> FileAccessBroker.onTreePicked(uri) }

    AlertDialog(
        onDismissRequest = { FileAccessBroker.onTreePicked(null) },
        properties = DialogProperties(dismissOnClickOutside = true),
        title = { Text("Grant read access?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "PhoneAgent wants to inspect a file for your task. " +
                        "Reading only — nothing is changed, nothing is executed.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    request.path,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Pick the folder that contains it (the grant is read-only and you can " +
                        "revoke it in Android Settings → Apps → PhoneAgent → Permissions).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "If you do nothing, the read is refused and the agent is told the " +
                        "access was not granted.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { launcher.launch(null) }) { Text("Choose folder") }
        },
        dismissButton = {
            TextButton(onClick = { FileAccessBroker.onTreePicked(null) }) { Text("Deny") }
        },
        modifier = Modifier.fillMaxWidth().padding(8.dp)
    )
}
