package dev.phoneagent.ui.life

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.connectors.CanvasClient
import dev.phoneagent.data.AppSettings
import dev.phoneagent.memory.DailyApps
import dev.phoneagent.memory.PhoneAbsorb
import dev.phoneagent.memory.PhoneSecrets
import dev.phoneagent.memory.TaskLog
import dev.phoneagent.memory.UserMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Phone Life tab — same Absorb / daily-apps contract as desktop 0.2.0.
 * Canvas token never lands in user.md.
 */
@Composable
fun LifeScreen() {
    val context = LocalContext.current
    val app = PhoneAgentApp.instance
    val settings by app.settings.settings.collectAsState(initial = AppSettings())
    val scope = rememberCoroutineScope()
    var gmail by remember(settings.gmailAddress) { mutableStateOf(settings.gmailAddress) }
    var canvasUrl by remember(settings.canvasUrl) { mutableStateOf(settings.canvasUrl) }
    var canvasToken by remember { mutableStateOf(PhoneSecrets.canvasToken.orEmpty()) }
    var status by remember { mutableStateOf("names only — not the whole phone, not pixels") }
    var preview by remember { mutableStateOf("(no user.md yet — press Absorb)") }
    var tasks by remember { mutableStateOf("(no tasks yet)") }
    var confirm by remember { mutableStateOf(false) }

    fun refresh() {
        val dir = PhoneAbsorb.memoryDir(context)
        preview = UserMemory.load(dir).ifBlank { "(no user.md yet — press Absorb)" }
        tasks = TaskLog.load(dir).ifBlank { "(no tasks yet)" }
    }

    LaunchedEffect(Unit) { refresh() }

    fun doAbsorb() {
        scope.launch {
            withContext(Dispatchers.IO) {
                app.settings.update {
                    it.copy(gmailAddress = gmail.trim(), canvasUrl = canvasUrl.trim())
                }
                PhoneSecrets.canvasToken = canvasToken.trim().ifBlank { PhoneSecrets.canvasToken }
                val canvasHost = CanvasClient.normalizeBase(canvasUrl)?.let { base ->
                    val tok = PhoneSecrets.canvasToken
                    if (tok.isNullOrBlank()) base
                    else CanvasClient.fetchSelf(base, tok)?.let { self -> "${self.name} @ ${self.host}" } ?: base
                }
                PhoneAbsorb.absorb(context, gmail = gmail.trim().ifBlank { null }, canvas = canvasHost)
            }
            refresh()
            status = "wrote ${PhoneAbsorb.memoryDir(context).absolutePath}"
        }
    }

    val storagePermission = if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        status = if (granted) "storage names allowed" else "Absorb will skip unreadable folders"
        doAbsorb()
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("CRADEL Absorb") },
            text = {
                Text(
                    "Absorb looks at Downloads, Documents, and DCIM file names only.\n" +
                        "Not the whole phone. Not photo pixels. Not passwords. Continue?",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    val need = context.checkSelfPermission(storagePermission) != PackageManager.PERMISSION_GRANTED
                    if (need) permLauncher.launch(storagePermission) else doAbsorb()
                }) { Text("Absorb") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Life", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Absorb reads Downloads / Documents / DCIM names only — not the whole phone, not pixels. " +
                "Connect Gmail (identity) and Canvas (API token, in memory). Open daily apps.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Absorb") }
        Text(status, style = MaterialTheme.typography.bodySmall)

        OutlinedTextField(
            value = gmail,
            onValueChange = { gmail = it },
            label = { Text("Gmail address") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        OutlinedTextField(
            value = canvasUrl,
            onValueChange = { canvasUrl = it },
            label = { Text("Canvas URL") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        OutlinedTextField(
            value = canvasToken,
            onValueChange = { canvasToken = it },
            label = { Text("Canvas token (not saved to disk)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
        )

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DailyApps.ALL.forEach { appItem ->
                OutlinedButton(onClick = {
                    val launched = appItem.packageHint?.let { pkg ->
                        context.packageManager.getLaunchIntentForPackage(pkg)?.let { intent ->
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(intent) }.isSuccess
                        }
                    } ?: false
                    if (!launched) {
                        val view = Intent(Intent.ACTION_VIEW, Uri.parse(appItem.url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(view) }
                    }
                }) { Text(appItem.title) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("user.md", style = MaterialTheme.typography.titleSmall)
                Text(preview, style = MaterialTheme.typography.bodySmall, modifier = Modifier.heightIn(max = 180.dp))
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("tasks.md", style = MaterialTheme.typography.titleSmall)
                Text(tasks, style = MaterialTheme.typography.bodySmall, modifier = Modifier.heightIn(max = 180.dp))
            }
        }
    }
}
