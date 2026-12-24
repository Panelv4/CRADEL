package dev.phoneagent.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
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
import dev.phoneagent.tts.AndroidTts
import dev.phoneagent.ui.setup.PermissionChecks
import dev.phoneagent.ui.visual.VisualActivity
import dev.phoneagent.ui.voice.VoiceInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Orb tap-to-talk WITHOUT any activity.
 *
 * Pressing the floating orb must never pull the user onto CRADEL's main screen — the
 * app they were in stays exactly where it was and the agent works from there. Some
 * OEM builds fold even a translucent service-launched activity back into the app's
 * existing task (bringing MainActivity to the front), so the reliable way to keep the
 * current app on screen is to launch nothing at all: the recognizer, the consent
 * prompt and the status HUD all run as overlays/service components.
 *
 * The old transparent [dev.phoneagent.ui.voice.OrbVoiceActivity] remains only as a
 * fallback for devices where the in-service recognizer cannot start (no RECORD_AUDIO
 * grant or no recognition service) — it is never the first choice, and MainActivity
 * is never launched from here.
 */
object OrbVoiceEngine {

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var handled = false
    private var lastPartial = ""
    private var idleTimeout: Runnable? = null

    /** Consent for cloud speech recognition, acknowledged once per process. */
    @Volatile
    private var consentAcked = false

    fun talk(context: Context) {
        val app = context.applicationContext
        main.post {
            if (listening) return@post
            val micGranted = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (!micGranted || !SpeechRecognizer.isRecognitionAvailable(app)) {
                // Honest fallback: the old transparent activity (never MainActivity).
                fallbackActivity(app)
                return@post
            }
            scope.launch {
                val settings = PhoneAgentApp.instance.settings.settings.first()
                if (settings.localOnly && !consentAcked) {
                    showConsentOverlay(app)
                } else {
                    startListening(app)
                }
            }
        }
    }

    // ------------------------------------------------------------------ listening

    private fun startListening(app: Context) {
        if (listening) return
        val intent = VoiceInput.intent("Say what to do") ?: run {
            toast(app, "No speech recogniser is installed on this phone.")
            return
        }
        val engine = runCatching {
            SpeechRecognizer.createSpeechRecognizer(app)
        }.getOrNull() ?: run {
            fallbackActivity(app)
            return
        }
        recognizer = engine
        listening = true
        handled = false
        lastPartial = ""
        FloatingOrbService.markVoiceActive(app, true)
        LiveHud.ensure(app)
        LiveHud.setAction("Listening")
        LiveHud.setHeard("Speak the task")
        WakeArm.arm()
        engine.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onRmsChanged(rmsdB: Float) = FloatingOrbService.setVoiceRms(rmsdB)
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    lastPartial = text
                    LiveHud.setHeard(text)
                }
            }

            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                val finalText = text.ifEmpty { lastPartial }
                if (finalText.isEmpty()) {
                    finishVoice(app)
                } else {
                    onSpeech(app, finalText)
                }
            }

            override fun onError(error: Int) {
                // The user may have finished speaking but the recognizer reported
                // NO_MATCH — the last partial is still real speech, so use it.
                if (lastPartial.isNotEmpty() &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                ) {
                    onSpeech(app, lastPartial)
                    return
                }
                if (error != SpeechRecognizer.ERROR_CLIENT &&
                    error != SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                ) {
                    toast(app, "Didn't catch that.")
                }
                finishVoice(app)
            }
        })
        runCatching { engine.startListening(intent) }.onFailure {
            finishVoice(app)
            fallbackActivity(app)
            return
        }
        // The recognizer can end silently; never leave the listening state up.
        val timeout = Runnable { if (!handled) finishVoice(app) }
        idleTimeout = timeout
        main.postDelayed(timeout, IDLE_TIMEOUT_MS)
    }

    private fun finishVoice(app: Context) {
        idleTimeout?.let { main.removeCallbacks(it) }
        idleTimeout = null
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        listening = false
        LiveHud.hide()
        FloatingOrbService.setVoiceRms(0f)
        FloatingOrbService.markVoiceActive(app, false)
    }

    // ------------------------------------------------------------------ routing

    /** Same routing the orb voice always had — but the current app never loses focus. */
    private fun onSpeech(app: Context, raw: String) {
        if (handled) return
        handled = true
        idleTimeout?.let { main.removeCallbacks(it) }
        LiveHud.setHeard(raw)
        finishVoice(app)
        val visual = VisualRouting.match(raw)
        if (visual != null && visual != VisualRouting.Mode.AMBIGUOUS) {
            // The user explicitly asked for the camera workspace — that screen change
            // is the request itself.
            WakeArm.disarm()
            app.startActivity(
                Intent(app, VisualActivity::class.java)
                    .putExtra(VisualActivity.EXTRA_PROMPT, raw)
                    .putExtra(VisualActivity.EXTRA_CAMERA, visual == VisualRouting.Mode.CAMERA)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        when (val decision = WakeArm.decide(raw)) {
            is WakeArm.Decision.StartTask -> startTask(app, raw, decision.task)
            WakeArm.Decision.Listening -> toast(app, "Tap the orb again and say the task.")
            WakeArm.Decision.Pass -> scope.launch { chat(app, raw) }
        }
    }

    private fun startTask(app: Context, spoken: String, task: String) {
        scope.launch {
            val phoneApp = PhoneAgentApp.instance
            phoneApp.conversation.append(ConversationMessage(System.currentTimeMillis(), "user", spoken))
            val refusal = when {
                AgentRuntime.isRunning && !AgentRuntime.isIdleRun ->
                    "Your current task is still running. I won't replace or interrupt it."
                !PermissionChecks.overlayGranted(app) ->
                    "The floating STOP control needs overlay permission."
                else -> null
            }
            val reply = refusal ?: "On it."
            phoneApp.conversation.append(
                ConversationMessage(
                    System.currentTimeMillis(), "assistant", reply,
                    kind = ConversationRepository.KIND_TASK,
                ),
            )
            if (refusal != null) {
                toast(app, refusal)
                LiveHud.hide()
                return@launch
            }
            LiveHud.ensure(app)
            LiveHud.setAction(reply)
            LiveHud.setHeard(task)
            // No activity was open, so nothing needs to regain focus: start now.
            AgentService.start(app, task)
        }
    }

    /** Speech that is not a device command: answer by voice, without opening the app. */
    private suspend fun chat(app: Context, text: String) {
        val phoneApp = PhoneAgentApp.instance
        try {
            LiveHud.ensure(app)
            LiveHud.setAction("Thinking")
            val transcript = phoneApp.conversation.messages.first()
            val packed = ConversationContext.compact(
                ConversationRepository.conversationOnly(transcript).map {
                    ConversationContext.Turn(role = it.role, text = it.text, kind = it.kind)
                },
            )
            phoneApp.conversation.append(ConversationMessage(System.currentTimeMillis(), "user", text))
            phoneApp.settings.ensureProviders()
            val current = phoneApp.settings.settings.first()
            val provider = phoneApp.settings.activeProvider.first()
            val settings: AppSettings =
                current.copy(baseUrl = provider.baseUrl, modelName = provider.modelName)
            settings.backendKind.runRefusal()?.let { error(it) }
            if (LocalOnlyPolicy.check(settings.baseUrl, settings.localOnly) is EndpointVerdict.Blocked) {
                error("This endpoint is blocked by your local-only setting.")
            }
            val backend = createBackend(
                protocol = ProviderProtocol.fromBaseUrl(settings.baseUrl),
                baseUrl = settings.baseUrl,
                apiKey = phoneApp.keys.loadApiKey(provider.id),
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
                startTask(app, text, route.task.ifBlank { text })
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
            phoneApp.conversation.append(
                ConversationMessage(System.currentTimeMillis(), "assistant", reply, kind = kind),
            )
            toast(app, reply)
            if (settings.speakResults) speak(app, reply, settings.localOnly)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            toast(app, e.message ?: "Couldn't reach the assistant.")
        }
        LiveHud.hide()
    }

    // ------------------------------------------------------------------ consent

    /**
     * The voice-privacy question as a small OVERLAY dialog — asked in place, so the
     * current app never loses the screen (same semantics as the old activity dialog).
     */
    private fun showConsentOverlay(app: Context) {
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val pad = (16 * app.resources.displayMetrics.density).toInt()
        val column = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad * 2, pad * 2, pad * 2, pad)
            setBackgroundColor(Color.parseColor("#F2111827"))
        }
        column.addView(TextView(app).apply {
            text = "Use voice input?"
            setTextColor(Color.WHITE)
            textSize = 16f
        })
        column.addView(TextView(app).apply {
            text = "Your phone's speech recognizer may send audio to its cloud service. " +
                "This is separate from your local-only model setting. Continue?"
            setTextColor(Color.parseColor("#FFCBD5E1"))
            textSize = 13f
            setPadding(0, pad / 2, 0, pad)
        })
        val row = LinearLayout(app).apply { orientation = LinearLayout.HORIZONTAL }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }
        var attached = false
        fun close() {
            if (attached) runCatching { wm.removeView(column) }
            attached = false
        }
        row.addView(Button(app).apply {
            text = "Continue"
            setOnClickListener {
                consentAcked = true
                close()
                startListening(app)
            }
        })
        row.addView(Button(app).apply {
            text = "Cancel"
            setOnClickListener { close() }
        })
        column.addView(row)
        runCatching {
            wm.addView(column, params)
            attached = true
        }.onFailure { fallbackActivity(app) }
    }

    // ------------------------------------------------------------------ helpers

    /** The old transparent activity — only when the in-service recognizer cannot run. */
    private fun fallbackActivity(app: Context) {
        runCatching {
            app.startActivity(
                Intent(app, dev.phoneagent.ui.voice.OrbVoiceActivity::class.java)
                    .setAction(FloatingOrbService.ACTION_TALK)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
                    ),
            )
        }
    }

    private fun speak(context: Context, text: String, localOnly: Boolean) {
        var engine: android.speech.tts.TextToSpeech? = null
        engine = android.speech.tts.TextToSpeech(context) { status ->
            val tts = engine ?: return@TextToSpeech
            if (status != android.speech.tts.TextToSpeech.SUCCESS) {
                tts.shutdown()
                return@TextToSpeech
            }
            AndroidTts.applyNaturalVoice(tts, localOnly = localOnly)
            tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = tts.shutdown()

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = tts.shutdown()
            })
            tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "cradel-orb-reply")
        }
    }

    private fun toast(context: Context, message: String) =
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    private const val IDLE_TIMEOUT_MS = 30_000L
    private const val CHAT_PROMPT =
        "You are CRADEL, a concise, warm voice assistant. Reply with ONLY one JSON object: " +
            "{\"intent\":\"conversation|device_task|clarification\",\"reply\":\"...\",\"task\":\"\"}. " +
            "Use device_task only when the user clearly asks you to operate the phone, and put the " +
            "action in task. If a request is vague or would explore personal information without a " +
            "specific goal, use clarification. Never claim a task is done before it has run. " +
            "Do not pretend to see the screen."
}
