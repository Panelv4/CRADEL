package dev.phoneagent.ui.visual

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.provider.Settings
import android.net.Uri
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.agent.VisualScene
import dev.phoneagent.agent.VisualSceneParser
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.ProviderProtocol
import dev.phoneagent.llm.createBackend
import dev.phoneagent.llm.runRefusal
import dev.phoneagent.ui.theme.PhoneAgentTheme
import dev.phoneagent.ui.voice.rememberVoiceInput
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Foreground-only visual workspace. Camera frames are never saved by this activity. */
class VisualActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initial = intent.getStringExtra(EXTRA_PROMPT).orEmpty().take(2000)
        val camera = intent.getBooleanExtra(EXTRA_CAMERA, false)
        setContent { PhoneAgentTheme { VisualWorkspace(initial, camera, onClose = { finish() }) } }
    }
    companion object {
        const val EXTRA_PROMPT = "prompt"
        const val EXTRA_CAMERA = "camera"
    }
}

private const val VISUAL_PROMPT = """You are CRADEL in a visual workspace. Respond ONLY with a JSON object:
{"message":"short response","shapes":[...]}.
Draw using at most 120 shapes. Coordinates are normalized 0..1 relative to the visible canvas (top left is 0,0). Shapes: {"type":"line","x":0,"y":0,"x2":1,"y2":1,"color":"#FFFFFF","width":0.008}, {"type":"rect","x":0,"y":0,"x2":1,"y2":1,"color":"#FFFFFF"}, {"type":"circle","x":0.5,"y":0.5,"radius":0.1,"color":"#FFFFFF"}, {"type":"text","x":0.2,"y":0.2,"text":"Hello","color":"#FFFFFF"}. Rectangles and circles are outlines. Return the COMPLETE new scene each time. Use previous scene and prior user turns for continuity. A tap reports normalized coordinates. You may use camera images only when supplied; don't claim to see anything otherwise. If unsure, ask. Do not pretend actions happened outside this canvas."""

@Composable
private fun VisualWorkspace(initial: String, openCamera: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val app = PhoneAgentApp.instance
    var cameraWanted by remember { mutableStateOf(false) }
    var cameraGranted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var draft by remember { mutableStateOf(initial) }
    var scene by remember { mutableStateOf(VisualScene("Ask me to draw, play, or look at something.", emptyList())) }
    var sceneJson by remember { mutableStateOf("{\"message\":\"\",\"shapes\":[]}") }
    var history by remember { mutableStateOf(emptyList<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var streaming by remember { mutableStateOf(false) }
    var cameraSharingAllowed by remember { mutableStateOf(false) }
    var streamingPrompt by remember { mutableStateOf("") }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        if (!granted) {
            cameraWanted = false
            cameraError = "Camera permission denied. You can enable it in Android settings or draw without the camera."
        }
    }
    fun enableCamera() {
        cameraError = null
        cameraWanted = true
        if (!cameraGranted) permission.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) { if (openCamera) enableCamera() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                streaming = false
                cameraSharingAllowed = false
                activeJob?.cancel()
            } else if (event == Lifecycle.Event.ON_START) {
                cameraGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); activeJob?.cancel() }
    }

    fun submit(text: String, withCamera: Boolean) {
        if (busy || text.isBlank()) return
        val frame = if (withCamera) previewView?.bitmap else null
        if (withCamera && frame == null) { error = "Camera is not ready. Wait for the preview and try again."; streaming = false; return }
        busy = true
        error = null
        val oldHistory = history
        val oldScene = sceneJson
        activeJob = scope.launch {
            try {
                val response = withContext(Dispatchers.IO) {
                    val settings = app.settings.settings.first()
                    val provider = app.settings.activeProvider.first()
                    settings.backendKind.runRefusal()?.let { throw IllegalStateException(it) }
                    val backend = createBackend(
                        protocol = ProviderProtocol.fromBaseUrl(provider.baseUrl),
                        baseUrl = provider.baseUrl, apiKey = app.keys.loadApiKey(provider.id),
                        modelName = provider.modelName, localOnly = settings.localOnly,
                        schemaEnabled = false, toolCallsEnabled = false,
                    )
                    val prompt = "Recent turns: ${oldHistory.joinToString(" | ")}\nPrevious scene: $oldScene\nUser request: ${text.take(2000)}"
                    if (frame != null) {
                        val scaled = Bitmap.createScaledBitmap(frame, 768, (768f * frame.height / frame.width).toInt().coerceAtLeast(1), true)
                        val bytes = ByteArrayOutputStream().use { out -> scaled.compress(Bitmap.CompressFormat.JPEG, 70, out); out.toByteArray() }
                        if (scaled !== frame) scaled.recycle()
                        backend.completeVision(VISUAL_PROMPT, prompt, Base64.encodeToString(bytes, Base64.NO_WRAP), maxTokens = 1800)
                    } else {
                        backend.complete(listOf(ChatMessage.system(VISUAL_PROMPT), ChatMessage.user(prompt)), maxTokens = 1800)
                    }
                }
                val raw = response.choices.firstOrNull()?.message?.content.orEmpty()
                val parsed = VisualSceneParser.parse(raw) ?: throw IllegalStateException("The model did not return a valid drawing. Try again or use a model that follows JSON instructions.")
                scene = parsed
                sceneJson = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim().take(20_000)
                history = (oldHistory + "User: ${text.take(500)}; CRADEL: ${parsed.message.take(500)}").takeLast(4)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                streaming = false
                error = e.message?.take(300) ?: "Visual request failed. Check your model and connection."
            } finally {
                frame?.recycle()
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) {
        if (initial.isNotBlank() && !openCamera) {
            draft = ""
            submit(initial, false)
        }
    }
    LaunchedEffect(streaming, streamingPrompt) {
        while (streaming) {
            if (!busy) submit("$streamingPrompt\nObserve the latest frame and update only if useful.", true)
            delay(8_000)
        }
    }
    val voice = rememberVoiceInput(onResult = { draft = it }, onError = { error = it }, prompt = "Describe what you want CRADEL to do")

    Column(Modifier.fillMaxSize().background(Color(0xFF101114)).statusBarsPadding().navigationBarsPadding().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Visual workspace", color = Color.White, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Close") }
        }
        Text("Camera stays on this screen. Frames are sent only when you choose Send with camera or Start live. Your configured provider receives them; a remote provider sends them off-device.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (cameraWanted) { cameraWanted = false; streaming = false; cameraSharingAllowed = false; activeJob?.cancel() } else enableCamera() }) { Text(if (cameraWanted) "Turn camera off" else "Turn camera on") }
            if (cameraError != null) TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }) { Text("Permission settings") }
        }
        cameraError?.let { Text(it, color = Color(0xFFFFB4AB)) }
        Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF22252A))) {
            if (cameraWanted && cameraGranted) {
                CameraPreview(onView = { previewView = it }, onError = { cameraError = it; streaming = false })
            }
            Drawing(scene, Modifier.fillMaxSize().pointerInput(scene, busy, cameraWanted) {
                detectTapGestures { point ->
                    if (!busy) {
                        if (cameraWanted && cameraGranted && !cameraSharingAllowed) {
                            error = "Choose Send with camera or Start live first to allow camera frames for this session."
                        } else {
                            submit("I tapped the canvas at x=${"%.3f".format(java.util.Locale.US, point.x / size.width)} y=${"%.3f".format(java.util.Locale.US, point.y / size.height)}. Continue our activity.", cameraWanted && cameraGranted)
                        }
                    }
                }
            })
        }
        Text(scene.message, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
        error?.let { Text(it, color = Color(0xFFFFB4AB), style = MaterialTheme.typography.bodySmall) }
        OutlinedTextField(value = draft, onValueChange = { draft = it }, label = { Text("Ask or describe an activity") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = voice) { Text("Speak") }
            TextButton(enabled = !busy && draft.isNotBlank(), onClick = { val text = draft; cameraSharingAllowed = cameraWanted && cameraGranted; submit(text, cameraSharingAllowed) }) { Text(if (cameraWanted && cameraGranted) "Send with camera" else "Draw / send") }
            TextButton(enabled = cameraWanted && cameraGranted && (streaming || draft.isNotBlank()), onClick = {
                if (streaming) { streaming = false; cameraSharingAllowed = false; activeJob?.cancel() } else { cameraSharingAllowed = true; streamingPrompt = draft; streaming = true }
            }) { Text(if (streaming) "Stop live" else "Start live") }
        }
        Text(if (busy) "Sending request…" else if (streaming) "Live: a camera frame is sent about every 8 seconds while this screen is open." else "Not live. Tapping the canvas sends a request${if (cameraWanted && cameraGranted) " with a camera frame" else ""}.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CameraPreview(onView: (PreviewView?) -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val view = remember { PreviewView(context) }
    val currentError by rememberUpdatedState(onError)
    DisposableEffect(lifecycle, view) {
        var active = true
        var provider: ProcessCameraProvider? = null
        var preview: Preview? = null
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (active) try {
                val p = future.get()
                provider = p
                val selector = when {
                    p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                    else -> throw IllegalStateException("No camera is available on this device.")
                }
                val useCase = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                p.bindToLifecycle(lifecycle, selector, useCase)
                preview = useCase
                onView(view)
            } catch (e: Exception) { currentError(e.message ?: "Unable to open camera.") }
        }, ContextCompat.getMainExecutor(context))
        onDispose { active = false; preview?.let { provider?.unbind(it) }; onView(null) }
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
}

@Composable
private fun Drawing(scene: VisualScene, modifier: Modifier) {
    Canvas(modifier) {
        scene.shapes.forEach { shape ->
            val color = Color(android.graphics.Color.parseColor(shape.color))
            val a = Offset(shape.x * size.width, shape.y * size.height)
            val b = Offset(shape.x2 * size.width, shape.y2 * size.height)
            val stroke = shape.width * size.minDimension
            when (shape.type) {
                "line" -> drawLine(color, a, b, strokeWidth = stroke)
                "rect" -> drawRect(color, Offset(minOf(a.x, b.x), minOf(a.y, b.y)), Size(kotlin.math.abs(b.x - a.x), kotlin.math.abs(b.y - a.y)), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                "circle" -> drawCircle(color, shape.radius * size.minDimension, a, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                "text" -> drawIntoCanvas { canvas ->
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        this.color = android.graphics.Color.parseColor(shape.color)
                        textSize = (size.minDimension * 0.06f).coerceAtLeast(18f)
                        setShadowLayer(3f, 1f, 1f, android.graphics.Color.BLACK)
                    }
                    canvas.nativeCanvas.drawText(shape.text, a.x, a.y, paint)
                }
            }
        }
    }
}
