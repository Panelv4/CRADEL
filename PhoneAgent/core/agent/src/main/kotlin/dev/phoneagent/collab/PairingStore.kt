package dev.phoneagent.collab

import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * File-backed identity + paired-peer store. The private key never leaves
 * this file (app-owned directory). Missing file → a new identity is created.
 */
class PairingStore(
    private val file: File,
    private val displayName: String,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    fun identity(): DeviceIdentity = synchronized(lock) {
        val snap = load()
        snap.identity
    }

    fun peers(): List<PairedPeer> = synchronized(lock) { load().peers.toList() }

    fun activePeer(deviceId: String): PairedPeer? = synchronized(lock) {
        val now = nowMs()
        load().peers.firstOrNull { it.deviceId == deviceId && it.isActive(now) }
    }

    fun savePeer(peer: PairedPeer) = synchronized(lock) {
        val snap = load()
        val next = snap.peers.filterNot { it.deviceId == peer.deviceId } + peer
        persist(snap.copy(peers = next))
    }

    fun revoke(deviceId: String) = synchronized(lock) {
        val snap = load()
        val now = nowMs()
        persist(
            snap.copy(
                peers = snap.peers.map {
                    if (it.deviceId == deviceId) it.copy(revokedAtMs = now) else it
                },
            ),
        )
    }

    private data class Snapshot(val identity: DeviceIdentity, val peers: List<PairedPeer>)

    private fun load(): Snapshot {
        if (!file.exists()) {
            val id = CollabCrypto.generateIdentity(displayName)
            val snap = Snapshot(id, emptyList())
            persist(snap)
            return snap
        }
        val root = json.parseToJsonElement(file.readText()).jsonObject
        val idObj = root.getValue("identity").jsonObject
        val identity = DeviceIdentity(
            deviceId = idObj.getValue("deviceId").jsonPrimitive.content,
            displayName = idObj["displayName"]?.jsonPrimitive?.contentOrNull ?: displayName,
            publicKeyDer = b64(idObj.getValue("publicKey").jsonPrimitive.content),
            privateKeyDer = b64(idObj.getValue("privateKey").jsonPrimitive.content),
        )
        val peers = root["peers"]?.jsonArray?.map { el ->
            val o = el.jsonObject
            PairedPeer(
                deviceId = o.getValue("deviceId").jsonPrimitive.content,
                displayName = o["displayName"]?.jsonPrimitive?.contentOrNull ?: "peer",
                publicKeyDer = b64(o.getValue("publicKey").jsonPrimitive.content),
                pairedAtMs = o["pairedAtMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                revokedAtMs = o["revokedAtMs"]?.jsonPrimitive?.longOrNull,
            )
        } ?: emptyList()
        return Snapshot(identity, peers)
    }

    private fun persist(snap: Snapshot) {
        file.parentFile?.mkdirs()
        val body = buildJsonObject {
            put(
                "identity",
                buildJsonObject {
                    put("deviceId", snap.identity.deviceId)
                    put("displayName", snap.identity.displayName)
                    put("publicKey", b64e(snap.identity.publicKeyDer))
                    put("privateKey", b64e(snap.identity.privateKeyDer))
                },
            )
            put(
                "peers",
                buildJsonArray {
                    snap.peers.forEach { p ->
                        add(
                            buildJsonObject {
                                put("deviceId", p.deviceId)
                                put("displayName", p.displayName)
                                put("publicKey", b64e(p.publicKeyDer))
                                put("pairedAtMs", p.pairedAtMs)
                                p.revokedAtMs?.let { put("revokedAtMs", it) }
                            },
                        )
                    }
                },
            )
        }.toString()
        file.writeText(body)
        try {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        } catch (_: Exception) {
            // Best-effort POSIX bits; Android umask still keeps this app-private.
        }
    }

    private fun b64(s: String): ByteArray = Base64.getDecoder().decode(s)
    private fun b64e(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
}
