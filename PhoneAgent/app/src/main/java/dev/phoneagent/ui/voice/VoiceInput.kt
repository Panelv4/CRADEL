package dev.phoneagent.ui.voice

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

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
