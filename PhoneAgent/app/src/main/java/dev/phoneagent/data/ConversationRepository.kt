package dev.phoneagent.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.conversationDataStore by preferencesDataStore(name = "phoneagent_conversation")

/** A small, local-only transcript. It contains chat text, never API keys or screen content. */
@Serializable
data class ConversationMessage(
    val id: Long,
    val role: String,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    val kind: String = "chat"
)

class ConversationRepository(context: Context) {
    private val store = context.applicationContext.conversationDataStore
    private val transcriptKey = stringPreferencesKey("transcript_v1")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val messages: Flow<List<ConversationMessage>> = store.data.map { prefs ->
        runCatching {
            json.decodeFromString(ListSerializer(ConversationMessage.serializer()), prefs[transcriptKey].orEmpty())
        }.getOrDefault(emptyList())
    }

    suspend fun append(message: ConversationMessage) {
        store.edit { prefs ->
            val previous = runCatching {
                json.decodeFromString(ListSerializer(ConversationMessage.serializer()), prefs[transcriptKey].orEmpty())
            }.getOrDefault(emptyList())
            prefs[transcriptKey] = json.encodeToString(
                ListSerializer(ConversationMessage.serializer()),
                (previous + message).takeLast(MAX_MESSAGES)
            )
        }
    }

    suspend fun clear() {
        store.edit { it.remove(transcriptKey) }
    }

    companion object {
        private const val MAX_MESSAGES = 80
    }
}
