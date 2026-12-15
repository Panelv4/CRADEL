package dev.phoneagent.collab

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class CollabPrefs(
    val acceptCollaborations: Boolean = false,
    val autoAccept: Boolean = false,
    /** Off by default: never auto-propose work to a peer. */
    val proactive: Boolean = false,
    val listenPort: Int = DEFAULT_PORT,
    val lastHost: String = "",
) {
    companion object {
        const val DEFAULT_PORT = 47821
    }
}

class CollabPrefsStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    fun load(): CollabPrefs = synchronized(lock) {
        if (!file.exists()) return CollabPrefs()
        val o = json.parseToJsonElement(file.readText()).jsonObject
        CollabPrefs(
            acceptCollaborations = o["acceptCollaborations"]?.jsonPrimitive?.booleanOrNull ?: false,
            autoAccept = o["autoAccept"]?.jsonPrimitive?.booleanOrNull ?: false,
            proactive = o["proactive"]?.jsonPrimitive?.booleanOrNull ?: false,
            listenPort = o["listenPort"]?.jsonPrimitive?.intOrNull ?: CollabPrefs.DEFAULT_PORT,
            lastHost = o["lastHost"]?.jsonPrimitive?.contentOrNull ?: "",
        )
    }

    fun save(prefs: CollabPrefs) = synchronized(lock) {
        file.parentFile?.mkdirs()
        file.writeText(
            buildJsonObject {
                put("acceptCollaborations", prefs.acceptCollaborations)
                put("autoAccept", prefs.autoAccept)
                put("proactive", prefs.proactive)
                put("listenPort", prefs.listenPort)
                put("lastHost", prefs.lastHost)
            }.toString(),
        )
    }
}
