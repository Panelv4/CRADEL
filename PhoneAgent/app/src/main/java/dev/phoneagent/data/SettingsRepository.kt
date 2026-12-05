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
import kotlinx.coroutines.flow.Flow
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
            stepByStep = prefs[KEY_STEP_BY_STEP] ?: true,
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
            contextWindow = prefs[KEY_CONTEXT_WINDOW] ?: AppSettings.DEFAULT_CONTEXT_WINDOW
        )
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
                stepByStep = prefs[KEY_STEP_BY_STEP] ?: true,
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
                contextWindow = prefs[KEY_CONTEXT_WINDOW] ?: AppSettings.DEFAULT_CONTEXT_WINDOW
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
        val KEY_STEP_BY_STEP = booleanPreferencesKey("step_by_step")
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
    }
}
