package dev.phoneagent.ui.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import dev.phoneagent.PhoneAgentApp
import dev.phoneagent.agent.AgentRuntime
import dev.phoneagent.agent.ChatRoute
import dev.phoneagent.agent.ChatRouter
import dev.phoneagent.agent.ConversationContext
import dev.phoneagent.agent.ConversationIntentParser
import dev.phoneagent.agent.VisualRouting
import dev.phoneagent.agent.WakeArm
import dev.phoneagent.data.AppSettings
import dev.phoneagent.data.ConversationMessage
import dev.phoneagent.data.ConversationRepository
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.EndpointVerdict
import dev.phoneagent.llm.LocalOnlyPolicy
import dev.phoneagent.llm.ProviderProtocol
import dev.phoneagent.llm.createBackend
import dev.phoneagent.llm.resolveReasoningEffort
import dev.phoneagent.llm.runRefusal
import dev.phoneagent.service.AgentService
import dev.phoneagent.service.FloatingOrbService
import dev.phoneagent.service.LiveHud
import dev.phoneagent.tts.AndroidTts
import dev.phoneagent.ui.setup.PermissionChecks
import dev.phoneagent.ui.theme.PhoneAgentTheme
import dev.phoneagent.ui.visual.VisualActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Tap-to-talk from the floating orb. Fully transparent and in its own task, so the
 * app the user was in stays on screen and is back in front as soon as this
 * finishes. Nothing here opens the main CRADEL screen.
 */
class OrbVoiceActivity : ComponentActivity() {

    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FloatingOrbService.markVoiceActive(this, true)
        LiveHud.ensure(this)
        LiveHud.setAction("Listening")
        LiveHud.setHeard("Speak the task")
        WakeArm.arm()

        setContent {
            PhoneAgentTheme {
                var askPrivacy by remember { mutableStateOf(false) }
                var activity by remember { mutableIntStateOf(0) }
                val listen = rememberConversationVoice(
                    onResult = { onSpeech(it) },
                    onError = { error ->
                        if (!error.contains("cancelled", ignoreCase = true)) toast(error)
                        close()
                    },
                    onPartial = {
                        activity++
                        LiveHud.setHeard(it)
                    },
                    onRms = { FloatingOrbService.setVoiceRms(it) },
                    prompt = "Say what to do",
                    duplex = false,
                )
                LaunchedEffect(Unit) {
                    val settings = PhoneAgentApp.instance.settings.settings.first()
                    if (settings.localOnly) askPrivacy = true else listen()
                }
                // The recognizer can end silently; never leave an invisible screen up.
                LaunchedEffect(activity) {
                    delay(IDLE_TIMEOUT_MS)
                    if (!handled) close()
                }
                if (askPrivacy) {
                    AlertDialog(
                        onDismissRequest = { close() },
                        title = { Text("Use voice input?") },
                        text = {
                            Text(
                                "Your phone's speech recognizer may send audio to its cloud service. " +
                                    "This is separate from your local-only model setting. Continue?",
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                askPrivacy = false
                                activity++
                                listen()
                            }) { Text("Continue") }
                        },
                        dismissButton = { TextButton(onClick = { close() }) { Text("Cancel") } },
                    )
                }
            }
        }
    }

    private fun onSpeech(raw: String) {
        if (handled) return
        handled = true
        LiveHud.setHeard(raw)
        val visual = VisualRouting.match(raw)
        if (visual != null && visual != VisualRouting.Mode.AMBIGUOUS) {
            // The user explicitly asked for the camera workspace.
            WakeArm.disarm()
            LiveHud.hide()
            startActivity(
                Intent(this, VisualActivity::class.java)
                    .putExtra(VisualActivity.EXTRA_PROMPT, raw)
                    .putExtra(VisualActivity.EXTRA_CAMERA, visual == VisualRouting.Mode.CAMERA),
            )
            close()
            return
        }
        when (val decision = WakeArm.decide(raw)) {
            is WakeArm.Decision.StartTask -> lifecycleScope.launch { startTask(raw, decision.task) }
            WakeArm.Decision.Listening -> {
                toast("Tap the orb again and say the task.")
                close()
            }
            WakeArm.Decision.Pass -> lifecycleScope.launch { chat(raw) }
        }
    }

    private suspend fun startTask(spoken: String, task: String) {
        val app = PhoneAgentApp.instance
        app.conversation.append(ConversationMessage(System.currentTimeMillis(), "user", spoken))
        val refusal = when {
            AgentRuntime.isRunning && !AgentRuntime.isIdleRun ->
                "Your current task is still running. I won't replace or interrupt it."
            !PermissionChecks.overlayGranted(this) ->
                "The floating STOP control needs overlay permission."
            else -> null
        }
        val reply = refusal ?: "On it."
        app.conversation.append(
            ConversationMessage(
                System.currentTimeMillis(), "assistant", reply, kind = ConversationRepository.KIND_TASK,
            ),
        )
        if (refusal != null) {
            toast(refusal)
            close()
            return
        }
        LiveHud.setAction(reply)
        LiveHud.setHeard(task)
        val appContext = applicationContext
        close()
        // Let the previous app regain focus before the agent looks at the screen.
        Handler(Looper.getMainLooper()).postDelayed(
            { runCatching { AgentService.start(appContext, task) } },
            FOCUS_RETURN_MS,
        )
    }

    /** Speech that is not a device command: answer by voice, without opening the app. */
    private suspend fun chat(text: String) {
        val app = PhoneAgentApp.instance
        try {
            LiveHud.setAction("Thinking")
            val transcript = app.conversation.messages.first()
            val packed = ConversationContext.compact(
                ConversationRepository.conversationOnly(transcript).map {
                    ConversationContext.Turn(role = it.role, text = it.text, kind = it.kind)
                },
            )
            app.conversation.append(ConversationMessage(System.currentTimeMillis(), "user", text))
            app.settings.ensureProviders()
            val current = app.settings.settings.first()
            val provider = app.settings.activeProvider.first()
            val settings: AppSettings =
                current.copy(baseUrl = provider.baseUrl, modelName = provider.modelName)
            settings.backendKind.runRefusal()?.let { error(it) }
            if (LocalOnlyPolicy.check(settings.baseUrl, settings.localOnly) is EndpointVerdict.Blocked) {
                error("This endpoint is blocked by your local-only setting.")
            }
            val backend = createBackend(
                protocol = ProviderProtocol.fromBaseUrl(settings.baseUrl),
                baseUrl = settings.baseUrl,
                apiKey = app.keys.loadApiKey(provider.id),
                modelName = settings.modelName,
                localOnly = settings.localOnly,
                schemaEnabled = false,
                reasoningEffort = resolveReasoningEffort(settings.reasoningEffort, settings.modelName),
            )
            val history = packed.recent.mapNotNull {
                when (it.role) {
                    "user" -> ChatMessage.user(it.text)
                    "assistant" -> ChatMessage.assistant(it.text)
                    else -> null
                }
            }
            val raw = backend.complete(
                messages = listOf(ChatMessage.system(CHAT_PROMPT)) + history + ChatMessage.user(text),
                temperature = 0.65,
                maxTokens = 360,
            ).choices.firstOrNull()?.message?.content?.trim().orEmpty()
            if (raw.isBlank()) error("The assistant returned an empty reply.")
            val route = ChatRouter.route(
                ConversationIntentParser.parse(
                    raw, text, pendingClarification = packed.pendingClarification,
                ),
            )
            if (route is ChatRoute.StartTask) {
                startTask(text, route.task.ifBlank { text })
                return
            }
            val reply = when (route) {
                is ChatRoute.Reply -> route.text
                is ChatRoute.AskClarification -> route.question
                is ChatRoute.ProfileSetup -> route.message
                is ChatRoute.StartTask -> return
            }
            val kind = if (route is ChatRoute.Reply) {
                ConversationRepository.KIND_CHAT
            } else {
                ConversationRepository.KIND_CLARIFICATION
            }
            app.conversation.append(
                ConversationMessage(System.currentTimeMillis(), "assistant", reply, kind = kind),
            )
            toast(reply)
            if (settings.speakResults) speak(applicationContext, reply, settings.localOnly)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            toast(e.message ?: "Couldn't reach the assistant.")
        }
        close()
    }

    private fun toast(message: String) =
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()

    private fun close() {
        handled = true
        LiveHud.hide()
        finish()
    }

    override fun onDestroy() {
        FloatingOrbService.setVoiceRms(0f)
        FloatingOrbService.markVoiceActive(this, false)
        super.onDestroy()
    }

    private fun speak(context: Context, text: String, localOnly: Boolean) {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { status ->
            val tts = engine ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) {
                tts.shutdown()
                return@TextToSpeech
            }
            AndroidTts.applyNaturalVoice(tts, localOnly = localOnly)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = tts.shutdown()

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = tts.shutdown()
            })
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cradel-orb-reply")
        }
    }

    private companion object {
        const val IDLE_TIMEOUT_MS = 30_000L
        const val FOCUS_RETURN_MS = 300L
        const val CHAT_PROMPT =
            "You are CRADEL, a concise, warm voice assistant. Reply with ONLY one JSON object: " +
                "{\"intent\":\"conversation|device_task|clarification\",\"reply\":\"...\",\"task\":\"\"}. " +
                "Use device_task only when the user clearly asks you to operate the phone, and put the " +
                "action in task. If a request is vague or would explore personal information without a " +
                "specific goal, use clarification. Never claim a task is done before it has run. " +
                "Do not pretend to see the screen."
    }
}
