package dev.phoneagent.data

/**
 * How the agent observes the screen. TEXT_ONLY is the default because it works with small
 * local models (Termux llama.cpp) and costs a fraction of the tokens.
 */
enum class ObservationMode { TEXT_ONLY, VISION }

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
    val stepByStep: Boolean = true,
    val remoteWarningAcknowledged: Boolean = false,
    val allowlist: Set<String> = emptySet(),
    val denylist: Set<String> = emptySet(),
    val imageMaxDimension: Int = 1024,
    val setOfMarks: Boolean = true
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
    }

    /** Clamps values that come from text input so a typo can never disable the step limit. */
    fun sanitized(): AppSettings = copy(
        baseUrl = baseUrl.trim().trimEnd('/'),
        modelName = modelName.trim(),
        maxSteps = maxSteps.coerceIn(MAX_STEPS_RANGE),
        maxRuntimeMinutes = maxRuntimeMinutes.coerceIn(MAX_RUNTIME_MINUTES_RANGE),
        imageMaxDimension = imageMaxDimension.coerceIn(IMAGE_DIMENSION_RANGE)
    )
}
