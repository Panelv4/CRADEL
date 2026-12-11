package dev.phoneagent.collab

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * First-contact pairing over a raw [CollabTransport].
 *
 * Listener shows a 6-digit PIN (never logged). Joiner supplies that PIN.
 * Both sides ECDH their identity keys, then MAC the PIN. Success stores
 * the peer public key; later connections skip the PIN and pin that key.
 *
 * Wrong PIN / revoked peer / mismatched fingerprint → failure, no store.
 */
object PairingHandshake {
    private val json = Json { ignoreUnknownKeys = true }

    data class Result(
        val peer: PairedPeer,
        val sessionKey: ByteArray,
    )

    fun generatePin(): String {
        val n = CollabCrypto.randomBytes(4).fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
        return "%06d".format(Math.floorMod(n, 1_000_000))
    }

    suspend fun listen(
        transport: CollabTransport,
        store: PairingStore,
        pin: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result {
        val me = store.identity()
        val hello = receiveObj(transport)
        require(hello["t"] == "hello") { "expected hello" }
        val peerId = hello.getValue("deviceId")
        val peerName = hello["name"] ?: "peer"
        val peerPub = b64(hello.getValue("pub"))
        if (CollabCrypto.fingerprint(peerPub) != peerId) error("fingerprint mismatch")
        val existing = store.activePeer(peerId)
        val nonce = CollabCrypto.randomBytes(16)
        sendObj(
            transport,
            mapOf(
                "v" to "1",
                "t" to "hello_ok",
                "deviceId" to me.deviceId,
                "name" to me.displayName,
                "pub" to b64e(me.publicKeyDer),
                "nonce" to b64e(nonce),
            ),
        )
        val auth = receiveObj(transport)
        require(auth["t"] == "auth") { "expected auth" }
        val shared = CollabCrypto.ecdh(me.privateKeyDer, peerPub)
        val expected = CollabCrypto.pairingMac(shared, pin, nonce, me.deviceId, peerId)
        val got = b64(auth.getValue("mac"))
        if (!expected.contentEquals(got)) error("pairing pin mismatch")
        if (existing != null && !existing.publicKeyDer.contentEquals(peerPub)) {
            error("device id reused with a different key")
        }
        sendObj(transport, mapOf("v" to "1", "t" to "auth_ok"))
        val peer = PairedPeer(peerId, peerName, peerPub, nowMs, null)
        store.savePeer(peer)
        val key = CollabCrypto.sessionKey(shared, me.deviceId, peerId)
        return Result(peer, key)
    }

    suspend fun join(
        transport: CollabTransport,
        store: PairingStore,
        pin: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result {
        val me = store.identity()
        sendObj(
            transport,
            mapOf(
                "v" to "1",
                "t" to "hello",
                "deviceId" to me.deviceId,
                "name" to me.displayName,
                "pub" to b64e(me.publicKeyDer),
            ),
        )
        val ok = receiveObj(transport)
        require(ok["t"] == "hello_ok") { "expected hello_ok" }
        val peerId = ok.getValue("deviceId")
        val peerName = ok["name"] ?: "peer"
        val peerPub = b64(ok.getValue("pub"))
        if (CollabCrypto.fingerprint(peerPub) != peerId) error("fingerprint mismatch")
        // PIN join is allowed after revoke (explicit re-pair). Reconnect is not.
        val nonce = b64(ok.getValue("nonce"))
        val shared = CollabCrypto.ecdh(me.privateKeyDer, peerPub)
        val mac = CollabCrypto.pairingMac(shared, pin, nonce, ok.getValue("deviceId"), me.deviceId)
        sendObj(transport, mapOf("v" to "1", "t" to "auth", "mac" to b64e(mac)))
        val done = receiveObj(transport)
        require(done["t"] == "auth_ok") { "expected auth_ok" }
        val peer = PairedPeer(peerId, peerName, peerPub, nowMs, null)
        store.savePeer(peer)
        val key = CollabCrypto.sessionKey(shared, me.deviceId, peerId)
        return Result(peer, key)
    }

    /**
     * Listener side of an accepted TCP socket: first hello decides pair-vs-resume.
     * [pin] is required only for a new pairing.
     */
    suspend fun acceptIncoming(
        transport: CollabTransport,
        store: PairingStore,
        pin: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): Result {
        val me = store.identity()
        val hello = receiveObj(transport)
        require(hello["t"] == "hello") { "expected hello" }
        val peerId = hello.getValue("deviceId")
        val peerName = hello["name"] ?: "peer"
        val peerPub = b64(hello.getValue("pub"))
        if (CollabCrypto.fingerprint(peerPub) != peerId) error("fingerprint mismatch")
        val resume = hello["resume"] == "1"
        val active = store.activePeer(peerId)
        if (active != null) {
            if (!active.publicKeyDer.contentEquals(peerPub)) error("key mismatch")
            sendObj(
                transport,
                mapOf(
                    "v" to "1",
                    "t" to "hello_ok",
                    "deviceId" to me.deviceId,
                    "name" to me.displayName,
                    "pub" to b64e(me.publicKeyDer),
                    "nonce" to b64e(CollabCrypto.randomBytes(8)),
                ),
            )
            val ack = receiveObj(transport)
            require(ack["t"] == "auth_ok") { "expected auth_ok" }
            val shared = CollabCrypto.ecdh(me.privateKeyDer, active.publicKeyDer)
            val key = CollabCrypto.sessionKey(shared, me.deviceId, active.deviceId)
            return Result(active, key)
        }
        if (resume) error("not paired")
        if (pin.isNullOrBlank()) error("pairing required")
        val nonce = CollabCrypto.randomBytes(16)
        sendObj(
            transport,
            mapOf(
                "v" to "1",
                "t" to "hello_ok",
                "deviceId" to me.deviceId,
                "name" to me.displayName,
                "pub" to b64e(me.publicKeyDer),
                "nonce" to b64e(nonce),
            ),
        )
        val auth = receiveObj(transport)
        require(auth["t"] == "auth") { "expected auth" }
        val shared = CollabCrypto.ecdh(me.privateKeyDer, peerPub)
        val expected = CollabCrypto.pairingMac(shared, pin, nonce, me.deviceId, peerId)
        val got = b64(auth.getValue("mac"))
        if (!expected.contentEquals(got)) error("pairing pin mismatch")
        sendObj(transport, mapOf("v" to "1", "t" to "auth_ok"))
        val peer = PairedPeer(peerId, peerName, peerPub, nowMs, null)
        store.savePeer(peer)
        val key = CollabCrypto.sessionKey(shared, me.deviceId, peerId)
        return Result(peer, key)
    }

    /**
     * Reconnect to an already-paired peer: ECDH of static keys, no PIN.
     * The peer must still be active in [store].
     */
    suspend fun reconnect(
        transport: CollabTransport,
        store: PairingStore,
        asJoiner: Boolean,
    ): Result {
        val me = store.identity()
        if (asJoiner) {
            sendObj(
                transport,
                mapOf(
                    "v" to "1",
                    "t" to "hello",
                    "deviceId" to me.deviceId,
                    "name" to me.displayName,
                    "pub" to b64e(me.publicKeyDer),
                    "resume" to "1",
                ),
            )
            val ok = receiveObj(transport)
            require(ok["t"] == "hello_ok") { "expected hello_ok" }
            val peerId = ok.getValue("deviceId")
            val peer = store.activePeer(peerId) ?: error("not paired")
            val peerPub = b64(ok.getValue("pub"))
            if (!peer.publicKeyDer.contentEquals(peerPub)) error("key mismatch")
            val shared = CollabCrypto.ecdh(me.privateKeyDer, peer.publicKeyDer)
            val key = CollabCrypto.sessionKey(shared, me.deviceId, peer.deviceId)
            sendObj(transport, mapOf("v" to "1", "t" to "auth_ok", "resume" to "1"))
            return Result(peer, key)
        } else {
            val hello = receiveObj(transport)
            require(hello["t"] == "hello") { "expected hello" }
            val peerId = hello.getValue("deviceId")
            val peer = store.activePeer(peerId) ?: error("not paired")
            val peerPub = b64(hello.getValue("pub"))
            if (!peer.publicKeyDer.contentEquals(peerPub)) error("key mismatch")
            sendObj(
                transport,
                mapOf(
                    "v" to "1",
                    "t" to "hello_ok",
                    "deviceId" to me.deviceId,
                    "name" to me.displayName,
                    "pub" to b64e(me.publicKeyDer),
                    "nonce" to b64e(CollabCrypto.randomBytes(8)),
                ),
            )
            val ack = receiveObj(transport)
            require(ack["t"] == "auth_ok") { "expected auth_ok" }
            val shared = CollabCrypto.ecdh(me.privateKeyDer, peer.publicKeyDer)
            val key = CollabCrypto.sessionKey(shared, me.deviceId, peer.deviceId)
            return Result(peer, key)
        }
    }

    private suspend fun sendObj(transport: CollabTransport, fields: Map<String, String>) {
        val body = buildJsonObject {
            fields.forEach { (k, v) -> put(k, v) }
        }.toString()
        transport.send(body.toByteArray(Charsets.UTF_8))
    }

    private suspend fun receiveObj(transport: CollabTransport): Map<String, String> {
        val packet = transport.incoming().receive()
        val root = json.parseToJsonElement(String(packet, Charsets.UTF_8)).jsonObject
        return root.mapValues { it.value.jsonPrimitive.content }
    }

    private fun b64(s: String) = Base64.getDecoder().decode(s)
    private fun b64e(b: ByteArray) = Base64.getEncoder().encodeToString(b)
}
