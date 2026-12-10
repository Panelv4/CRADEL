package dev.phoneagent.desktop.collab

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Strict encode/decode for the v1 envelope. Parsing NEVER throws: bad input
 * becomes [RejectCode.MALFORMED]/[RejectCode.UNKNOWN_KIND] so untrusted
 * messages cannot crash a session (AC9).
 */
object MessageCodec {
    private val json = Json { ignoreUnknownKeys = true }

    /** Rough wire-size cap enforced by the validator (payload + envelope). */
    const val MAX_RAW_BYTES: Int = 64 * 1024

    fun toJson(message: AgentMessage): String = buildJsonObject {
        put("v", message.v)
        put("id", message.id)
        put("kind", message.kind.wire)
        message.correlationId?.let { put("correlationId", it) }
        message.delegationId?.let { put("delegationId", it) }
        put("from", message.from)
        put("to", message.to)
        put("sentAt", message.sentAt)
        put("expiresAt", message.expiresAt)
        message.capability?.let { cap ->
            put(
                "capability",
                buildJsonObject {
                    put("agentId", cap.agentId)
                    put("versions", cap.versions.joinToString(","))
                    put("features", cap.features.sorted().joinToString(","))
                },
            )
        }
        put(
            "payload",
            buildJsonObject {
                message.payload.forEach { (k, v) -> put(k, v) }
            },
        )
    }.toString()

    /** Returns the decoded message, or the code explaining why it is bad. */
    fun fromJson(raw: String): Pair<AgentMessage?, RejectCode?> {
        if (raw.isBlank() || raw.length > MAX_RAW_BYTES * 4) {
            return null to RejectCode.MALFORMED
        }
        val root = try {
            json.parseToJsonElement(raw).jsonObject
        } catch (e: Exception) {
            return null to RejectCode.MALFORMED
        }
        fun str(key: String): String? =
            runCatching { root[key]?.jsonPrimitive?.content }.getOrNull()

        val v = str("v")?.toIntOrNull() ?: return null to RejectCode.MALFORMED
        if (v != 1) return null to RejectCode.UNSUPPORTED_VERSION
        val kindWire = str("kind") ?: return null to RejectCode.MALFORMED
        val kind = MessageKind.fromWire(kindWire)
            ?: return null to RejectCode.UNKNOWN_KIND
        val id = str("id")?.takeIf { it.isNotBlank() }
            ?: return null to RejectCode.MALFORMED
        val from = str("from")?.takeIf { it.isNotBlank() }
            ?: return null to RejectCode.MALFORMED
        val to = str("to")?.takeIf { it.isNotBlank() }
            ?: return null to RejectCode.MALFORMED
        val sentAt = str("sentAt")?.toLongOrNull() ?: return null to RejectCode.MALFORMED
        val expiresAt = str("expiresAt")?.toLongOrNull()
            ?: return null to RejectCode.MALFORMED

        val capability = root["capability"]?.let { capEl ->
            val cap = capEl.jsonObject
            CapabilityDescriptor(
                agentId = cap["agentId"]?.jsonPrimitive?.content ?: "",
                versions = cap["versions"]?.jsonPrimitive?.content
                    ?.split(",")?.mapNotNull { it.trim().toIntOrNull() } ?: listOf(1),
                features = cap["features"]?.jsonPrimitive?.content
                    ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                    ?.toSet() ?: emptySet(),
            )
        }

        val payload = try {
            root["payload"]?.jsonObject
                ?.mapValues { it.value.jsonPrimitive.content }
                ?: emptyMap()
        } catch (e: Exception) {
            // Non-string payload values are a contract violation in v1.
            return null to RejectCode.MALFORMED
        }

        return AgentMessage(
            v = v,
            id = id,
            kind = kind,
            correlationId = str("correlationId"),
            delegationId = str("delegationId"),
            from = from,
            to = to,
            sentAt = sentAt,
            expiresAt = expiresAt,
            capability = capability,
            payload = payload,
        ) to null
    }

    /** Payload helper: raw byte size estimate for the size cap. */
    fun approxSize(raw: String): Int = raw.toByteArray(Charsets.UTF_8).size
}
