package dev.phoneagent.ui.tools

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
import dev.phoneagent.tools.ToolCandidate
import dev.phoneagent.tools.ToolResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Carries an Ambiguous native-tool result from the agent loop (background) to the
 * human (foreground dialog). Mirrors [dev.phoneagent.ui.stop.ApprovalBroker] minus
 * the heads-up notification: the dialog is visible only while PhoneAgent is open,
 * and an unanswered choice (120 s timeout, dismiss, STOP) resolves to null — the
 * Ambiguous result then propagates and the run pauses as NeedsInput with the
 * numbered candidates in chat. Nothing here ever guesses a candidate.
 */
object ToolChooser {

    data class Pending(
        val id: Long,
        val prompt: String,
        val candidates: List<ToolCandidate>,
    )

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    private var current: CompletableDeferred<ToolCandidate?>? = null
    private var nextId = 1L

    /** Suspends until the human picks a candidate; null = timeout/dismiss/stop. */
    suspend fun choose(ambiguous: ToolResult.Ambiguous): ToolCandidate? {
        if (ambiguous.candidates.isEmpty()) return null
        val request = Pending(nextId++, ambiguous.prompt, ambiguous.candidates)
        val deferred = CompletableDeferred<ToolCandidate?>()
        current = deferred
        _pending.value = request

        val picked = withTimeoutOrNull(CHOOSER_TIMEOUT_MS) { deferred.await() }

        if (_pending.value?.id == request.id) _pending.value = null
        current = null
        return picked
    }

    /** Id-bound: a stale tap can only answer ITS request — never a newer one. */
    fun respond(id: Long, candidateIndex: Int) {
        val pendingNow = _pending.value ?: return
        if (pendingNow.id != id) return
        val candidate = pendingNow.candidates.getOrNull(candidateIndex) ?: return
        current?.complete(candidate)
        _pending.value = null
        current = null
    }

    fun dismiss(id: Long) {
        val pendingNow = _pending.value ?: return
        if (pendingNow.id != id) return
        current?.complete(null)
        _pending.value = null
        current = null
    }

    /** STOP or run teardown: no live request may keep waiting. */
    fun cancelAll() {
        current?.complete(null)
        current = null
        _pending.value = null
    }

    const val CHOOSER_TIMEOUT_MS = 120_000L
}

/**
 * In-app chooser dialog for [ToolChooser.Ambiguous] — the primary selection path
 * (the numbered chat line is the display-only fallback). Mounted beside the
 * approval dialog in PhoneAgentRoot.
 */
@Composable
fun ToolChooserHost() {
    val pending by ToolChooser.pending.collectAsState()
    val request = pending ?: return

    AlertDialog(
        onDismissRequest = { ToolChooser.dismiss(request.id) },
        properties = DialogProperties(dismissOnClickOutside = true),
        title = { Text(request.prompt) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                request.candidates.forEachIndexed { index, candidate ->
                    TextButton(
                        onClick = { ToolChooser.respond(request.id, index) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "${index + 1}. ${candidate.displayLabel}" +
                                (candidate.secondaryDetail?.let { " — $it" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Text(
                    "Not here? Dismiss to answer in chat instead.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { ToolChooser.dismiss(request.id) }) { Text("Ask in chat") }
        },
        modifier = Modifier.fillMaxWidth().padding(8.dp),
    )
}
