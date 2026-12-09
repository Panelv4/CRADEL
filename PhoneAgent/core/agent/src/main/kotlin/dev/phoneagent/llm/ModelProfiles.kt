package dev.phoneagent.llm

import dev.phoneagent.data.AppSettings

/**
 * Model profiles (spec: model profiles) — preset budgets that control how much prompt
 * the loop builds, how many output tokens one action may use, the request timeout and
 * the sampling temperature.
 *
 * These are PRESETS, not performance claims: they encode "a 0.5B model gets a smaller
 * prompt than a hosted frontier model" so each backend gets a prompt sized for it.
 * Any profile value can be overridden by explicit user settings where one exists
 * (maxSteps, runtime, and the model timeout all live in AppSettings).
 *
 * `auto` picks by endpoint + model name: non-loopback => hosted; loopback with a
 * recognisably tiny model name => small_local; everything else on loopback (the default
 * qwen2.5-3b setup) => medium_local.
 */
data class ModelProfiles(
    val id: String,
    val label: String,
    /** Ceiling for system + user prompt characters fed to TokenBudget.treeBudgetChars. */
    val promptBudgetChars: Int,
    /** Max characters of screen tree text included in the prompt. */
    val treeBudgetChars: Int,
    /** Output token budget for one JSON action. */
    val outputTokenBudget: Int,
    /** Per-request timeout in milliseconds. */
    val timeoutMs: Long,
    val temperature: Double,
    /** How many recent steps are kept verbatim before compaction to a summary. */
    val historyKeepVerbatim: Int
) {
    companion object {
        val SMALL_LOCAL = ModelProfiles(
            id = "small_local",
            label = "Small local (0.5–1.5B)",
            promptBudgetChars = 4_500,
            treeBudgetChars = 1_800,
            outputTokenBudget = 256,
            timeoutMs = 180_000,
            temperature = 0.1,
            historyKeepVerbatim = 2
        )
        val MEDIUM_LOCAL = ModelProfiles(
            id = "medium_local",
            label = "Medium local (2–4B)",
            promptBudgetChars = 7_000,
            treeBudgetChars = 3_500,
            outputTokenBudget = 384,
            timeoutMs = 120_000,
            temperature = 0.2,
            historyKeepVerbatim = 3
        )
        val HOSTED = ModelProfiles(
            id = "hosted",
            label = "Hosted",
            promptBudgetChars = 12_000,
            treeBudgetChars = 6_000,
            outputTokenBudget = 512,
            timeoutMs = 60_000,
            temperature = 0.2,
            historyKeepVerbatim = 5
        )

        val ALL: List<ModelProfiles> = listOf(SMALL_LOCAL, MEDIUM_LOCAL, HOSTED)

        fun byId(id: String): ModelProfiles? = ALL.firstOrNull { it.id == id }

        /** Resolves the effective profile from settings; unknown ids fall back to auto. */
        fun resolve(settings: AppSettings): ModelProfiles =
            resolve(settings.modelProfile, settings.baseUrl, settings.modelName)

        fun resolve(profileId: String, baseUrl: String, modelName: String): ModelProfiles {
            byId(profileId)?.let { return it }
            // auto
            val endpoint = EndpointClassifier.classify(baseUrl)
            if (endpoint != null && !endpoint.isLoopback) return HOSTED
            val name = modelName.lowercase()
            if (TINY_MODEL_MARKERS.any { name.contains(it) }) return SMALL_LOCAL
            return MEDIUM_LOCAL
        }

        private val TINY_MODEL_MARKERS = listOf(
            "smolvlm", "256m", "360m", "500m", "0.5b", "1.5b",
            "qwen2.5-0.5", "qwen2.5-1.5", "qwen3-0.6", "qwen3-1.7",
            "gemma-2-1b", "phi-1", "phi-2"
        )
    }
}
