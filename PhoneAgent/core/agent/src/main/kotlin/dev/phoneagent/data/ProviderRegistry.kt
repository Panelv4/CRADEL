package dev.phoneagent.data

import dev.phoneagent.llm.EndpointClassifier
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Phase 2 (P2-1): provider profile registry.
 *
 * A profile is one configured endpoint: where requests go, which model name is
 * asked for, and — crucially for D7/R4 — whether screenshots may be sent there.
 *
 * [ProviderProfile.kind] is chosen by the user at creation (D17a); templates
 * preselect it and the URL classifier only warns on mismatch. LOCAL means the
 * request stays on this device (loopback); CLOUD means it can leave the device.
 * `screenshotsConsented` defaults to false and is only meaningful for CLOUD
 * (D18a: per-provider persistent toggle, default off).
 *
 * Persistence is kotlinx.serialization JSON in DataStore (settings repo) — our
 * own data, unlike model output which stays untrusted (R8) and is parsed by the
 * hand-written tolerant parser.
 */
@Serializable
data class ProviderProfile(
    val id: String,
    val label: String,
    val baseUrl: String,
    val modelName: String,
    val kind: Kind,
    val screenshotsConsented: Boolean = false,
) {
    @Serializable
    enum class Kind { LOCAL, CLOUD }

    companion object {
        /** Id given to the profile migrated from the pre-Phase-2 single slot. */
        const val DEFAULT_ID = "default"
    }
}

/** Encode/decode helpers — pure, unit-tested (no Android imports). */
object ProviderCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(profiles: List<ProviderProfile>): String =
        json.encodeToString(serializer = kotlinx.serialization.builtins.ListSerializer(ProviderProfile.serializer()), value = profiles)

    /** Null on malformed input — callers fall back to migration (fail-safe). */
    fun decode(raw: String?): List<ProviderProfile>? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(ProviderProfile.serializer()),
                raw,
            ).map { sanitize(it) }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Label/URL/model id are single-line fields. Records written by older builds (or
     * typed into by an accessibility-driven task) can carry a whole block of pasted
     * text after the first line — which then goes OUT in the model id and comes back
     * echoed inside the provider's own 404 ("The model `…` does not exist"), poisoning
     * both the Settings card and the chat. Keep the first non-blank line: for a model
     * id that is always the id itself (e.g. "openai/gpt-oss-120b" followed by junk).
     */
    fun sanitize(profile: ProviderProfile): ProviderProfile = profile.copy(
        label = firstLine(profile.label) ?: profile.label.trim(),
        baseUrl = firstLine(profile.baseUrl) ?: profile.baseUrl.trim(),
        modelName = firstLine(profile.modelName) ?: profile.modelName.trim(),
    )

    private fun firstLine(raw: String): String? = raw
        .replace("\r", "")
        .lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() }
}

/** Initial registry built from the pre-Phase-2 single endpoint slot. */
object ProviderMigration {
    /**
     * Kind for a URL: loopback => LOCAL (stays on device), anything else —
     * including private LANs and unparseable strings — => CLOUD (conservative:
     * leaving the phone requires consent; LocalOnlyPolicy still applies
     * separately and blocks invalid URLs outright).
     */
    fun kindFor(baseUrl: String): ProviderProfile.Kind {
        val info = EndpointClassifier.classify(baseUrl)
        return if (info != null && info.isLoopback) {
            ProviderProfile.Kind.LOCAL
        } else {
            ProviderProfile.Kind.CLOUD
        }
    }

    fun initialProfile(baseUrl: String, modelName: String): ProviderProfile =
        ProviderCodec.sanitize(
            ProviderProfile(
                id = ProviderProfile.DEFAULT_ID,
                label = "Default endpoint",
                baseUrl = baseUrl.trim().trimEnd('/'),
                modelName = modelName.trim(),
                kind = kindFor(baseUrl),
                screenshotsConsented = false,
            )
        )
}

/** Pure selection logic used by the repository/service (unit-tested). */
object ProviderSelection {
    /**
     * Active profile for a run: the configured id, else the first profile,
     * else a profile derived from the fallback settings — a run never fails
     * because the registry is empty.
     */
    fun activeOrInitial(
        profiles: List<ProviderProfile>,
        activeId: String?,
        fallbackBaseUrl: String,
        fallbackModel: String,
    ): ProviderProfile =
        profiles.firstOrNull { it.id == activeId }
            ?: profiles.firstOrNull()
            ?: ProviderMigration.initialProfile(fallbackBaseUrl, fallbackModel)
}
