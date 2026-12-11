package dev.phoneagent.collab

import java.util.Base64
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Length-agnostic sealed JSON frames over a [CollabTransport].
 * After pairing, every collab envelope is AES-GCM sealed with the session key.
 */
class EncryptedLink(
    private val transport: CollabTransport,
    private val sessionKey: ByteArray,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val inbound = Channel<String>(Channel.UNLIMITED)

    suspend fun sendPlain(jsonUtf8: String) {
        val sealed = CollabCrypto.seal(sessionKey, jsonUtf8.toByteArray(Charsets.UTF_8))
        val wire = buildJsonObject {
            put("v", 1)
            put("t", "frame")
            put("body", Base64.getEncoder().encodeToString(sealed))
        }.toString()
        transport.send(wire.toByteArray(Charsets.UTF_8))
    }

    fun decode(packet: ByteArray): String {
        val root = json.parseToJsonElement(String(packet, Charsets.UTF_8)).jsonObject
        require(root["t"]?.jsonPrimitive?.content == "frame") { "not a collab frame" }
        val body = root["body"]?.jsonPrimitive?.content ?: error("missing body")
        val plain = CollabCrypto.open(sessionKey, Base64.getDecoder().decode(body))
        return String(plain, Charsets.UTF_8)
    }

    suspend fun pumpOnce(): String? {
        val packet = transport.incoming().receiveCatching().getOrNull() ?: return null
        val text = decode(packet)
        inbound.send(text)
        return text
    }

    fun incomingPlain(): ReceiveChannel<String> = inbound

    fun close() {
        transport.close()
        inbound.close()
    }
}
