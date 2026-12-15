package dev.phoneagent.ui.voice

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Voice task entry using the system recognizer.
 *
 * Deliberately the *system* recognizer via `ACTION_RECOGNIZE_SPEECH` instead of bundling a speech
 * library:
 *  - no 50 MB dependency, no model download in CI,
 *  - it works with whatever the phone already has (Google, Samsung, realme's own),
 *  - the user's existing voice privacy settings apply.
 *
 * The catch, stated plainly in the UI: most system recognizers send audio to a cloud service.
 * With "local-only models" on, that is a contradiction the user should know about, so the caller
 * shows a warning rather than ignoring it.
 */
object VoiceInput {

    const val REQUEST_CODE = 9182

    /** Builds the intent, or null when no recognizer is installed. */
    fun intent(prompt: String = "Describe the task"): Intent? {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 400)
        }
        return intent
    }

    /** Picks the best transcript from a recognizer result, or null. */
    fun extract(intent: Intent?): String? {
        val results = intent?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        return results?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * Composable helper: remembers a launcher and reports the transcript through [onResult].
 * Returns a lambda to start listening.
 */
@Composable
fun rememberVoiceInput(
    onResult: (String) -> Unit,
    onError: (String) -> Unit,
    prompt: String = "Describe the task",
): () -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        pending = false
        if (result.resultCode == Activity.RESULT_OK) {
            val text = VoiceInput.extract(result.data)
            if (text != null) onResult(text) else onError("No speech was recognised.")
        } else {
            onError("Voice input cancelled.")
        }
    }

    return {
        if (!pending) {
            val intent = VoiceInput.intent(prompt)
            if (intent == null) {
                onError("No speech recogniser is installed on this phone.")
            } else {
                pending = true
                try {
                    launcher.launch(intent)
                } catch (e: ActivityNotFoundException) {
                    pending = false
                    onError("No speech recogniser is installed on this phone.")
                }
            }
        }
    }
}

private fun hasRecordAudio(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

/**
 * In-app SpeechRecognizer (no system popup) when RECORD_AUDIO is granted.
 * Otherwise falls back to [rememberVoiceInput].
 */
@Composable
fun rememberConversationVoice(
    onResult: (String) -> Unit,
    onError: (String) -> Unit,
    onPartial: (String) -> Unit = {},
    onBeginningOfSpeech: () -> Unit = {},
    onRms: (Float) -> Unit = {},
    prompt: String = "Describe the task",
    duplex: Boolean = true,
): () -> Unit {
    val context = LocalContext.current
    val popup = rememberVoiceInput(onResult, onError, prompt)
    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        } else {
            null
        }
    }
    var sessionActive by remember { mutableStateOf(false) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(recognizer) {
        onDispose {
            sessionActive = false
            mainHandler.removeCallbacksAndMessages(null)
            recognizer?.cancel()
            recognizer?.destroy()
        }
    }

    fun listenAgain(engine: SpeechRecognizer, intent: Intent) {
        if (!sessionActive || !duplex) return
        mainHandler.postDelayed({
            if (!sessionActive) return@postDelayed
            runCatching { engine.startListening(intent) }
        }, 280)
    }

    fun startInApp() {
        val engine = recognizer
        if (engine == null) {
            popup()
            return
        }
        val intent = VoiceInput.intent(prompt) ?: run {
            onError("No speech recogniser is installed on this phone.")
            return
        }
        sessionActive = true
        engine.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = onBeginningOfSpeech()
            override fun onRmsChanged(rmsdB: Float) = onRms(rmsdB)
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onError(error: Int) {
                when (error) {
                    SpeechRecognizer.ERROR_CLIENT,
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                        if (sessionActive && duplex) listenAgain(engine, intent)
                        else onError("Voice input cancelled.")
                    }
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        listenAgain(engine, intent)
                    }
                    else -> {
                        onError("Speech recogniser error $error")
                        listenAgain(engine, intent)
                    }
                }
            }
            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                if (text != null) onResult(text) else onError("No speech was recognised.")
                listenAgain(engine, intent)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                if (text != null) onPartial(text)
            }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        engine.startListening(intent)
    }

    val perm = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startInApp() else popup()
    }

    return {
        when {
            hasRecordAudio(context) && recognizer != null -> startInApp()
            recognizer != null -> perm.launch(Manifest.permission.RECORD_AUDIO)
            else -> popup()
        }
    }
}
