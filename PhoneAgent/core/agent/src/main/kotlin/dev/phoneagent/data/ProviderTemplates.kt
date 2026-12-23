package dev.phoneagent.data

import dev.phoneagent.llm.EndpointClassifier

/**
 * P2-3: D3 shortlist templates and pure form logic for the provider UI —
 * unit-tested without Compose.
 *
 * D17a: templates PRESELECT a kind; the user confirms it at creation and the
 * URL classifier only warns on mismatch ([ProviderForm.kindWarning]).
 */
object ProviderTemplates {

    data class Template(
        val label: String,
        val baseUrl: String,
        val modelName: String,
        val kind: ProviderProfile.Kind,
        val hint: String,
    )

    /**
     * D3 shortlist: Termux llama.cpp (default local), OpenRouter, generic
     * OpenAI-compatible, Google Gemini (native GenerateContent — the base URL selects
     * the Gemini wire protocol, see ProviderProtocol).
     */
    val ALL: List<Template> = listOf(
        Template(
            label = "Termux llama.cpp",
            baseUrl = "http://127.0.0.1:8080/v1",
            modelName = "LFM2.5-VL",
            kind = ProviderProfile.Kind.LOCAL,
            hint = "Runs on this phone; nothing leaves the device.",
        ),
        Template(
            label = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            modelName = "",
            kind = ProviderProfile.Kind.CLOUD,
            hint = "Hosted; image screenshots need per-provider consent.",
        ),
        Template(
            label = "OpenAI-compatible",
            baseUrl = "",
            modelName = "",
            kind = ProviderProfile.Kind.CLOUD,
            hint = "Any OpenAI-compatible HTTPS server.",
        ),
        Template(
            label = "Google Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            modelName = "gemini-3.1-flash-lite",
            kind = ProviderProfile.Kind.CLOUD,
            hint = "Gemini 3.1 Flash-Lite via Google's native API; set the key after adding.",
        ),
        Template(
            label = "CRADEL (self-hosted)",
            baseUrl = "http://127.0.0.1:8090/v1",
            modelName = "CRADEL-INTELLIGENCE",
            kind = ProviderProfile.Kind.LOCAL,
            hint = "Experimental: needs the model/factory server and your own trained weights.",
        ),
    )
}

object ProviderForm {

    /** First validation problem, or null when the form is acceptable. */
    fun validate(label: String, baseUrl: String, modelName: String): String? {
        // Trimmed values mirror what the save path stores; only INTERIOR whitespace is
        // a problem — outer padding is fine (the form trims it away).
        val name = label.trim()
        if (name.isEmpty()) return "Label is required."
        if (name.contains('\n') || name.contains('\r')) {
            return "Label must be a single line."
        }
        val url = baseUrl.trim()
        if (url.isEmpty()) return "Base URL is required."
        if (url.contains('\n') || url.contains('\r')) {
            return "Base URL must be a single line."
        }
        if (EndpointClassifier.classify(url) == null) {
            return "Base URL must be a valid http(s) URL, e.g. http://127.0.0.1:8080/v1"
        }
        val model = modelName.trim()
        if (model.isEmpty()) return "Model name is required."
        // A model id is ONE token (e.g. openai/gpt-oss-120b). Interior whitespace or
        // line breaks once shipped a pasted paragraph to the API, which echoed it back
        // inside a 404 — reject it at the door instead.
        if (model.any { it.isWhitespace() }) {
            return "Model name must be a single word with no spaces or line breaks " +
                "(the exact model id, e.g. openai/gpt-oss-120b)."
        }
        return null
    }

    /** Fresh, collision-free id: p1, p2, … */
    fun newId(existing: List<ProviderProfile>): String {
        val used = existing.mapTo(HashSet()) { it.id }
        var n = 1
        while ("p$n" in used) n++
        return "p$n"
    }

    /** D17a cross-check warning; null when the kind matches the URL. */
    fun kindWarning(kind: ProviderProfile.Kind, baseUrl: String): String? {
        val info = EndpointClassifier.classify(baseUrl.trim()) ?: return null
        return when {
            kind == ProviderProfile.Kind.LOCAL && !info.isLoopback ->
                "Marked LOCAL but ${info.host} is not this device — requests and screenshots would leave the phone. Consider CLOUD."
            kind == ProviderProfile.Kind.CLOUD && info.isLoopback ->
                "Marked CLOUD but ${info.host} is this device — LOCAL would skip the consent step."
            else -> null
        }
    }

    /** Null when the profile may be activated; otherwise the reason to show. */
    fun canActivate(profile: ProviderProfile, localOnly: Boolean): String? {
        if (profile.kind == ProviderProfile.Kind.CLOUD && localOnly) {
            return "Local-only models is ON — turn it off first to activate a cloud provider."
        }
        return null
    }

    /**
     * Consent survives an edit only when the destination kind is unchanged;
     * changing kind is a different destination, so consent restarts off (D7).
     */
    fun consentAfterEdit(previous: ProviderProfile?, newKind: ProviderProfile.Kind): Boolean =
        previous != null && previous.kind == newKind && previous.screenshotsConsented
}
