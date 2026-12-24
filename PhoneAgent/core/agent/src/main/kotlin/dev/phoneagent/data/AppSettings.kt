package dev.phoneagent.data

import dev.phoneagent.agent.ActionSpeed
import dev.phoneagent.llm.BackendKind

/**
 * How the agent observes the screen. TEXT_ONLY is the default because it works with small
 * local models (Termux llama.cpp) and costs a fraction of the tokens.
 *
 * ADAPTIVE: start from the accessibility tree every step and capture a screenshot only when
 * the tree looks too thin to act on (very few nodes / almost no text). Never on password
 * screens — that gate lives in the observer regardless of mode.
 */
enum class ObservationMode { TEXT_ONLY, VISION, ADAPTIVE }

/**
 * Persisted, non-secret user settings. API keys never live here; see [KeyStore].
 *
 * Defaults are tuned for the intended setup: a llama.cpp server in Termux on loopback.
 */
data class AppSettings(
    val baseUrl: String = DEFAULT_BASE_URL,
    val modelName: String = DEFAULT_MODEL,
    val localOnly: Boolean = true,
    val observationMode: ObservationMode = ObservationMode.TEXT_ONLY,
    val maxSteps: Int = 30,
    val maxRuntimeMinutes: Int = 10,
    val confirmRiskyActions: Boolean = true,
    val dryRun: Boolean = false,
    val stepByStep: Boolean = false,
    val remoteWarningAcknowledged: Boolean = false,
    val allowlist: Set<String> = emptySet(),
    val denylist: Set<String> = emptySet(),
    val imageMaxDimension: Int = 768,
    /** JPEG quality for vision screenshots (30..95). Lower = smaller payload, less detail. */
    val jpegQuality: Int = 70,
    val setOfMarks: Boolean = true,
    /** Model profile id: auto | small_local | medium_local | hosted (see ModelProfiles). */
    val modelProfile: String = "auto",
    /** Seconds allowed per model request; 0 = use the profile's default. */
    val modelTimeoutSeconds: Int = 0,
    /**
     * Opt-in llama.cpp GBNF grammar constraining replies to one action JSON object.
     * Requires the server to run WITHOUT --jinja (llama.cpp ignores `grammar` under --jinja);
     * the Termux start command adapts automatically.
     */
    val grammarConstrained: Boolean = false,
    /**
     * Send `response_format: json_schema` on every request (the F1 fix — default ON).
     * Turning it off is a DIAGNOSTIC switch for the constraint matrix (grammar-only vs
     * schema-only vs both, experiment E2); never ship a default that reintroduces the
     * unconstrained-reply failure mode.
     */
    val schemaConstrained: Boolean = true,
    /**
     * Server context window (llama.cpp `-c`) the loop's pre-flight contract checks against.
     * Default 8192 matches the generated Termux command; if you change it in Termux, change
     * it here too. Requests that would overflow are refused with INSUFFICIENT_CONTEXT.
     */
    val contextWindow: Int = DEFAULT_CONTEXT_WINDOW,
    /**
     * P2-5 experiment (default OFF): attach tools[] to every request so the model can
     * answer via native tool_calls instead of content-JSON. Benchmark-gated — see
     * docs/BENCHMARKS.md before enabling; enablement is a separate decision.
     */
    val toolCallsExperiment: Boolean = false,
    /** "" = auto ("low" for gpt-oss), "off", "low", "medium" or "high". */
    val reasoningEffort: String = "",
    /**
     * P6-1 (G1): which backend family runs inference. Default keeps the Termux
     * sidecar path; ON_DEVICE honestly refuses to start a run (runRefusal()).
     */
    val backendKind: BackendKind = BackendKind.LLAMA_SERVER,
    /**
     * Autopilot (free hand): while ON, an idle survey run keeps the loop alive when no
     * task is running, and policy approvals auto-grant (see PolicyConfig.autopilotTrust).
     * Password fields, FLAG_SECURE, deny-listed money apps, the audit log and STOP are
     * NOT affected — those floors hold regardless.
     */
    val autopilot: Boolean = false,
    /** Auto-approve routine non-banking actions (see PolicyConfig.fastMode). Off by default. */
    val fastMode: Boolean = false,
    /**
     * See/click pacing. Default FAST — Skydive-class: no extra settle, ~40ms
     * post-action wait. FASTEST drops vision payloads entirely.
     */
    val actionSpeed: ActionSpeed = ActionSpeed.DEFAULT,
    /** Optional event hint may shorten the existing pacing wait, not verification. */
    val experimentalEventPacing: Boolean = false,
    /** Conservative invalidation; noisy events can cause blocked actions. */
    val experimentalStaleScreenGuard: Boolean = false,
    /** Hey-Google-style: spoken “CRADEL …” is required to start work from the orb. */
    val wakeWord: Boolean = true,
    /** Speak run / assistant replies through the device TTS engine. */
    val speakResults: Boolean = true,
    /** Gmail identity for Absorb / daily apps. Not a password. */
    val gmailAddress: String = "",
    val canvasUrl: String = "",
    /**
     * Companion persona chosen on the main interface: "user" (standard warm style) or
     * "jent" (the cool companion — playful, upbeat, concise). Steers conversation only;
     * never changes task/safety behaviour.
     */
    val companionPersona: String = "user",
    /** Provider profile used when the active one is rate limited (429). Blank = none. */
    val fallbackProviderId: String = "",
) {
    companion object {
        /**
         * llama.cpp's OpenAI-compatible server defaults to :8080 with the /v1 prefix.
         * Termux and this app share the loopback interface, so no Wi-Fi exposure is needed.
         */
        const val DEFAULT_BASE_URL: String = "http://127.0.0.1:8080/v1"
        const val DEFAULT_MODEL: String = "qwen2.5-3b-instruct"

        /** Values for the max-steps slider/stepper bounds, also used by validation. */
        val MAX_STEPS_RANGE: IntRange = 5..100
        val MAX_RUNTIME_MINUTES_RANGE: IntRange = 1..60
        val IMAGE_DIMENSION_RANGE: IntRange = 512..2048
        val JPEG_QUALITY_RANGE: IntRange = 30..95

        /** 0 = "use the profile default"; anything set is clamped to at least 15 s. */
        val MODEL_TIMEOUT_SECONDS_RANGE: IntRange = 0..900
        const val MIN_MODEL_TIMEOUT_SECONDS: Int = 15

        /** Default context window: matches the generated Termux `-c` and the docs. */
        const val DEFAULT_CONTEXT_WINDOW: Int = 8192
        /** Slider bounds for the context window (llama.cpp accepts 512..32768). */
        val CONTEXT_WINDOW_RANGE: IntRange = 2_048..32_768

        /** Profile ids accepted by [AppSettings.modelProfile]. */
        val MODEL_PROFILE_IDS: Set<String> = setOf("auto", "small_local", "medium_local", "hosted")
    }

    /** Clamps values that come from text input so a typo can never disable the step limit. */
    fun sanitized(): AppSettings = copy(
        baseUrl = baseUrl.trim().trimEnd('/'),
        modelName = modelName.trim(),
        maxSteps = maxSteps.coerceIn(MAX_STEPS_RANGE),
        maxRuntimeMinutes = maxRuntimeMinutes.coerceIn(MAX_RUNTIME_MINUTES_RANGE),
        imageMaxDimension = imageMaxDimension.coerceIn(IMAGE_DIMENSION_RANGE),
        jpegQuality = jpegQuality.coerceIn(JPEG_QUALITY_RANGE),
        modelProfile = if (modelProfile in MODEL_PROFILE_IDS) modelProfile else "auto",
        gmailAddress = gmailAddress.trim(),
        canvasUrl = canvasUrl.trim(),
        modelTimeoutSeconds = modelTimeoutSeconds.coerceIn(MODEL_TIMEOUT_SECONDS_RANGE)
            .let { if (it in 1 until MIN_MODEL_TIMEOUT_SECONDS) MIN_MODEL_TIMEOUT_SECONDS else it },
        contextWindow = contextWindow.coerceIn(CONTEXT_WINDOW_RANGE),
        actionSpeed = actionSpeed,
    )
}
