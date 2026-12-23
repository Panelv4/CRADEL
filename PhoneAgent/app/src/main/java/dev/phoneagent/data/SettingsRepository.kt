package dev.phoneagent.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.phoneagent.llm.BackendKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "phoneagent_settings")

/**
 * Non-secret settings in DataStore. The API key is stored separately by [KeyStore]
 * (Keystore-wrapped ciphertext) and is never written here.
 */
class SettingsRepository(private val context: Context) {

    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        AppSettings(
            baseUrl = prefs[KEY_BASE_URL] ?: AppSettings.DEFAULT_BASE_URL,
            modelName = prefs[KEY_MODEL] ?: AppSettings.DEFAULT_MODEL,
            localOnly = prefs[KEY_LOCAL_ONLY] ?: true,
            observationMode = prefs[KEY_MODE]
                ?.let { runCatching { ObservationMode.valueOf(it) }.getOrNull() }
                ?: ObservationMode.TEXT_ONLY,
            maxSteps = prefs[KEY_MAX_STEPS] ?: 30,
            maxRuntimeMinutes = prefs[KEY_MAX_RUNTIME] ?: 10,
            confirmRiskyActions = prefs[KEY_CONFIRM] ?: true,
            dryRun = prefs[KEY_DRY_RUN] ?: false,
            stepByStep = prefs[KEY_STEP_BY_STEP] ?: false,
            fastMode = prefs[KEY_FAST_MODE] ?: false,
            remoteWarningAcknowledged = prefs[KEY_REMOTE_ACK] ?: false,
            allowlist = prefs[KEY_ALLOWLIST] ?: emptySet(),
            denylist = prefs[KEY_DENYLIST] ?: emptySet(),
            imageMaxDimension = prefs[KEY_IMAGE_DIM] ?: 768,
            jpegQuality = prefs[KEY_JPEG_QUALITY] ?: 70,
            setOfMarks = prefs[KEY_SET_OF_MARKS] ?: true,
            modelProfile = prefs[KEY_MODEL_PROFILE] ?: "auto",
            modelTimeoutSeconds = prefs[KEY_MODEL_TIMEOUT] ?: 0,
            grammarConstrained = prefs[KEY_GRAMMAR] ?: false,
            schemaConstrained = prefs[KEY_SCHEMA] ?: true,
            contextWindow = prefs[KEY_CONTEXT_WINDOW] ?: AppSettings.DEFAULT_CONTEXT_WINDOW,
            toolCallsExperiment = prefs[KEY_TOOL_CALLS_EXPERIMENT] ?: false,
            reasoningEffort = prefs[KEY_REASONING_EFFORT] ?: "",
            backendKind = prefs[KEY_BACKEND_KIND]
                ?.let { name -> BackendKind.entries.firstOrNull { it.name == name } }
                ?: BackendKind.LLAMA_SERVER,
            autopilot = prefs[KEY_AUTOPILOT] ?: false,
            actionSpeed = dev.phoneagent.agent.ActionSpeed.fromPersisted(prefs[KEY_ACTION_SPEED]),
            experimentalEventPacing = prefs[KEY_EVENT_PACING] ?: false,
            experimentalStaleScreenGuard = prefs[KEY_STALE_SCREEN_GUARD] ?: false,
            wakeWord = prefs[KEY_WAKE_WORD] ?: true,
            speakResults = prefs[KEY_SPEAK_RESULTS] ?: true,
            gmailAddress = prefs[KEY_GMAIL] ?: "",
            canvasUrl = prefs[KEY_CANVAS_URL] ?: "",
            companionPersona = prefs[KEY_COMPANION_PERSONA] ?: "user",
            fallbackProviderId = prefs[KEY_FALLBACK_PROVIDER] ?: "",
        )
    }

    // ------------------------------------------------------------------ Phase 2: providers

    /** Persisted provider profiles; falls back to a profile derived from the legacy slot. */
    val providers: Flow<List<ProviderProfile>> = context.settingsDataStore.data.map { prefs ->
        ProviderCodec.decode(prefs[KEY_PROVIDERS])
            ?: listOf(
                ProviderMigration.initialProfile(
                    baseUrl = prefs[KEY_BASE_URL] ?: AppSettings.DEFAULT_BASE_URL,
                    modelName = prefs[KEY_MODEL] ?: AppSettings.DEFAULT_MODEL,
                )
            )
    }

    val activeProviderId: Flow<String> = context.settingsDataStore.data.map { prefs ->
        prefs[KEY_ACTIVE_PROVIDER] ?: ProviderProfile.DEFAULT_ID
    }

    /** The profile runs execute against (never null — falls back to the legacy slot). */
    val activeProvider: Flow<ProviderProfile> =
        combine(providers, activeProviderId, settings) { list, id, current ->
            ProviderSelection.activeOrInitial(
                profiles = list,
                activeId = id,
                fallbackBaseUrl = current.baseUrl,
                fallbackModel = current.modelName,
            )
        }

    /** Idempotent: writes the initial registry once, from the legacy single slot. */
    suspend fun ensureProviders() {
        context.settingsDataStore.edit { prefs ->
            if (prefs[KEY_PROVIDERS] == null) {
                prefs[KEY_PROVIDERS] = ProviderCodec.encode(
                    listOf(
                        ProviderMigration.initialProfile(
                            baseUrl = prefs[KEY_BASE_URL] ?: AppSettings.DEFAULT_BASE_URL,
                            modelName = prefs[KEY_MODEL] ?: AppSettings.DEFAULT_MODEL,
                        )
                    )
                )
                prefs[KEY_ACTIVE_PROVIDER] = ProviderProfile.DEFAULT_ID
            }
        }
    }

    suspend fun upsertProvider(profile: ProviderProfile) {
        context.settingsDataStore.edit { prefs ->
            val current = ProviderCodec.decode(prefs[KEY_PROVIDERS])
                ?: listOf(
                    ProviderMigration.initialProfile(
                        prefs[KEY_BASE_URL] ?: AppSettings.DEFAULT_BASE_URL,
                        prefs[KEY_MODEL] ?: AppSettings.DEFAULT_MODEL,
                    )
                )
            val next = current.filterNot { it.id == profile.id } + profile
            prefs[KEY_PROVIDERS] = ProviderCodec.encode(next)
            if (prefs[KEY_ACTIVE_PROVIDER] == null) {
                prefs[KEY_ACTIVE_PROVIDER] = profile.id
            }
        }
    }

    /** No-op when it would remove the last profile (a run always has an endpoint). */
    suspend fun removeProvider(id: String) {
        context.settingsDataStore.edit { prefs ->
            val current = ProviderCodec.decode(prefs[KEY_PROVIDERS]) ?: return@edit
            if (current.size <= 1) return@edit
            val next = current.filterNot { it.id == id }
            if (next.size == current.size) return@edit
            prefs[KEY_PROVIDERS] = ProviderCodec.encode(next)
            if (prefs[KEY_ACTIVE_PROVIDER] == id) {
                prefs[KEY_ACTIVE_PROVIDER] = next.first().id
            }
        }
    }

    suspend fun setActiveProvider(id: String) {
        context.settingsDataStore.edit { prefs ->
            val current = ProviderCodec.decode(prefs[KEY_PROVIDERS]) ?: return@edit
            if (current.any { it.id == id }) {
                prefs[KEY_ACTIVE_PROVIDER] = id
            }
        }
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.settingsDataStore.edit { prefs ->
            val current = AppSettings(
                baseUrl = prefs[KEY_BASE_URL] ?: AppSettings.DEFAULT_BASE_URL,
                modelName = prefs[KEY_MODEL] ?: AppSettings.DEFAULT_MODEL,
                localOnly = prefs[KEY_LOCAL_ONLY] ?: true,
                observationMode = prefs[KEY_MODE]
                    ?.let { runCatching { ObservationMode.valueOf(it) }.getOrNull() }
                    ?: ObservationMode.TEXT_ONLY,
                maxSteps = prefs[KEY_MAX_STEPS] ?: 30,
                maxRuntimeMinutes = prefs[KEY_MAX_RUNTIME] ?: 10,
                confirmRiskyActions = prefs[KEY_CONFIRM] ?: true,
                dryRun = prefs[KEY_DRY_RUN] ?: false,
                stepByStep = prefs[KEY_STEP_BY_STEP] ?: false,
                fastMode = prefs[KEY_FAST_MODE] ?: false,
                remoteWarningAcknowledged = prefs[KEY_REMOTE_ACK] ?: false,
                allowlist = prefs[KEY_ALLOWLIST] ?: emptySet(),
                denylist = prefs[KEY_DENYLIST] ?: emptySet(),
                imageMaxDimension = prefs[KEY_IMAGE_DIM] ?: 768,
            jpegQuality = prefs[KEY_JPEG_QUALITY] ?: 70,
                setOfMarks = prefs[KEY_SET_OF_MARKS] ?: true,
                modelProfile = prefs[KEY_MODEL_PROFILE] ?: "auto",
                modelTimeoutSeconds = prefs[KEY_MODEL_TIMEOUT] ?: 0,
                grammarConstrained = prefs[KEY_GRAMMAR] ?: false,
                schemaConstrained = prefs[KEY_SCHEMA] ?: true,
                contextWindow = prefs[KEY_CONTEXT_WINDOW] ?: AppSettings.DEFAULT_CONTEXT_WINDOW,
                toolCallsExperiment = prefs[KEY_TOOL_CALLS_EXPERIMENT] ?: false,
                reasoningEffort = prefs[KEY_REASONING_EFFORT] ?: "",
                backendKind = prefs[KEY_BACKEND_KIND]
                    ?.let { name -> BackendKind.entries.firstOrNull { it.name == name } }
                    ?: BackendKind.LLAMA_SERVER,
                autopilot = prefs[KEY_AUTOPILOT] ?: false,
                actionSpeed = dev.phoneagent.agent.ActionSpeed.fromPersisted(prefs[KEY_ACTION_SPEED]),
                experimentalEventPacing = prefs[KEY_EVENT_PACING] ?: false,
                experimentalStaleScreenGuard = prefs[KEY_STALE_SCREEN_GUARD] ?: false,
                wakeWord = prefs[KEY_WAKE_WORD] ?: true,
                speakResults = prefs[KEY_SPEAK_RESULTS] ?: true,
                gmailAddress = prefs[KEY_GMAIL] ?: "",
                canvasUrl = prefs[KEY_CANVAS_URL] ?: "",
                companionPersona = prefs[KEY_COMPANION_PERSONA] ?: "user",
                fallbackProviderId = prefs[KEY_FALLBACK_PROVIDER] ?: "",
            )
            val next = transform(current).sanitized()
            prefs[KEY_BASE_URL] = next.baseUrl
            prefs[KEY_MODEL] = next.modelName
            prefs[KEY_LOCAL_ONLY] = next.localOnly
            prefs[KEY_MODE] = next.observationMode.name
            prefs[KEY_MAX_STEPS] = next.maxSteps
            prefs[KEY_MAX_RUNTIME] = next.maxRuntimeMinutes
            prefs[KEY_CONFIRM] = next.confirmRiskyActions
            prefs[KEY_DRY_RUN] = next.dryRun
            prefs[KEY_STEP_BY_STEP] = next.stepByStep
            prefs[KEY_FAST_MODE] = next.fastMode
            prefs[KEY_REMOTE_ACK] = next.remoteWarningAcknowledged
            prefs[KEY_ALLOWLIST] = next.allowlist
            prefs[KEY_DENYLIST] = next.denylist
            prefs[KEY_IMAGE_DIM] = next.imageMaxDimension
            prefs[KEY_JPEG_QUALITY] = next.jpegQuality
            prefs[KEY_SET_OF_MARKS] = next.setOfMarks
            prefs[KEY_MODEL_PROFILE] = next.modelProfile
            prefs[KEY_MODEL_TIMEOUT] = next.modelTimeoutSeconds
            prefs[KEY_GRAMMAR] = next.grammarConstrained
            prefs[KEY_SCHEMA] = next.schemaConstrained
            prefs[KEY_CONTEXT_WINDOW] = next.contextWindow
            prefs[KEY_TOOL_CALLS_EXPERIMENT] = next.toolCallsExperiment
            prefs[KEY_REASONING_EFFORT] = next.reasoningEffort
            prefs[KEY_BACKEND_KIND] = next.backendKind.name
            prefs[KEY_AUTOPILOT] = next.autopilot
            prefs[KEY_ACTION_SPEED] = next.actionSpeed.name
            prefs[KEY_EVENT_PACING] = next.experimentalEventPacing
            prefs[KEY_STALE_SCREEN_GUARD] = next.experimentalStaleScreenGuard
            prefs[KEY_WAKE_WORD] = next.wakeWord
            prefs[KEY_SPEAK_RESULTS] = next.speakResults
            prefs[KEY_GMAIL] = next.gmailAddress
            prefs[KEY_CANVAS_URL] = next.canvasUrl
            prefs[KEY_COMPANION_PERSONA] = next.companionPersona
            prefs[KEY_FALLBACK_PROVIDER] = next.fallbackProviderId
        }
    }

    private companion object {
        val KEY_BASE_URL = stringPreferencesKey("base_url")
        val KEY_MODEL = stringPreferencesKey("model_name")
        val KEY_LOCAL_ONLY = booleanPreferencesKey("local_only")
        val KEY_MODE = stringPreferencesKey("observation_mode")
        val KEY_MAX_STEPS = intPreferencesKey("max_steps")
        val KEY_MAX_RUNTIME = intPreferencesKey("max_runtime_minutes")
        val KEY_CONFIRM = booleanPreferencesKey("confirm_risky")
        val KEY_DRY_RUN = booleanPreferencesKey("dry_run")
        // Fresh opt-in key: the legacy "step_by_step" pref was auto-persisted true for
        // anyone who touched settings (it was never wired), so it carried no user intent.
        val KEY_FAST_MODE = booleanPreferencesKey("fast_mode_optin")
        val KEY_STEP_BY_STEP = booleanPreferencesKey("step_by_step_optin")
        val KEY_REMOTE_ACK = booleanPreferencesKey("remote_warning_ack")
        val KEY_ALLOWLIST = stringSetPreferencesKey("allowlist")
        val KEY_DENYLIST = stringSetPreferencesKey("denylist")
        val KEY_IMAGE_DIM = intPreferencesKey("image_max_dimension")
        val KEY_JPEG_QUALITY = intPreferencesKey("jpeg_quality")
        val KEY_SET_OF_MARKS = booleanPreferencesKey("set_of_marks")
        val KEY_MODEL_PROFILE = stringPreferencesKey("model_profile")
        val KEY_MODEL_TIMEOUT = intPreferencesKey("model_timeout_seconds")
        val KEY_GRAMMAR = booleanPreferencesKey("grammar_constrained")
        val KEY_SCHEMA = booleanPreferencesKey("schema_constrained")
        val KEY_CONTEXT_WINDOW = intPreferencesKey("context_window")
        val KEY_TOOL_CALLS_EXPERIMENT = booleanPreferencesKey("tool_calls_experiment")
        val KEY_REASONING_EFFORT = stringPreferencesKey("reasoning_effort")
        val KEY_BACKEND_KIND = stringPreferencesKey("backend_kind")
        val KEY_AUTOPILOT = booleanPreferencesKey("autopilot")
        val KEY_EVENT_PACING = booleanPreferencesKey("experimental_event_pacing")
        val KEY_STALE_SCREEN_GUARD = booleanPreferencesKey("experimental_stale_screen_guard")
        val KEY_ACTION_SPEED = stringPreferencesKey("action_speed")
        val KEY_WAKE_WORD = booleanPreferencesKey("wake_word")
        val KEY_SPEAK_RESULTS = booleanPreferencesKey("speak_results")
        val KEY_GMAIL = stringPreferencesKey("gmail_address")
        val KEY_CANVAS_URL = stringPreferencesKey("canvas_url")
        val KEY_COMPANION_PERSONA = stringPreferencesKey("companion_persona")
        val KEY_PROVIDERS = stringPreferencesKey("providers_json")
        val KEY_FALLBACK_PROVIDER = stringPreferencesKey("fallback_provider_id")
        val KEY_ACTIVE_PROVIDER = stringPreferencesKey("active_provider_id")
    }
}
