package dev.phoneagent.llm

/**
 * Wire protocol a provider's base URL speaks. The agent loop, ActionParser and the
 * approval path are protocol-agnostic ([LlmBackend]); this only selects which request
 * shape the backend builds.
 *
 * Derived from the base URL — the same source of truth ProviderMigration.kindFor and
 * [EndpointClassifier] already use — so a saved profile can never disagree with its
 * protocol and the Settings form needs no extra field. Provider switching in Settings
 * stays "activate another profile": the URL decides which backend runs.
 */
enum class ProviderProtocol(val display: String) {
    /** OpenAI `/chat/completions`: llama.cpp, OpenRouter, Groq, generic compatible servers. */
    OPENAI_COMPAT("OpenAI-compatible"),

    /** Google Gemini native `:generateContent` (systemInstruction / contents / functionDeclarations). */
    GEMINI("Gemini native");

    companion object {
        private const val GEMINI_HOST = "generativelanguage.googleapis.com"

        /**
         * Gemini native iff the host is Google's Generative Language API and the path is
         * not Google's own OpenAI-compat layer (`…/v1beta/openai`), which speaks the
         * OpenAI protocol and must stay on [OPENAI_COMPAT].
         */
        fun fromBaseUrl(baseUrl: String): ProviderProtocol {
            val info = EndpointClassifier.classify(baseUrl) ?: return OPENAI_COMPAT
            if (!info.host.equals(GEMINI_HOST, ignoreCase = true)) return OPENAI_COMPAT
            // Path after the authority — EndpointClassifier parses host/port only.
            val trimmed = baseUrl.trim()
            val schemeEnd = trimmed.indexOf("://")
            val afterScheme = if (schemeEnd > 0) trimmed.substring(schemeEnd + 3) else trimmed
            val path = afterScheme.substringAfter('/', "")
                .substringBefore('?')
                .substringBefore('#')
            return if (path.split('/').any { it.equals("openai", ignoreCase = true) }) {
                OPENAI_COMPAT
            } else {
                GEMINI
            }
        }
    }
}
