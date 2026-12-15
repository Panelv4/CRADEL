package dev.phoneagent.collab

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CollabCryptoTest {

    @Test
    fun `seal open round trip`() {
        val key = CollabCrypto.randomBytes(32)
        val plain = "hello collab".toByteArray()
        val sealed = CollabCrypto.seal(key, plain)
        assertContentEquals(plain, CollabCrypto.open(key, sealed))
        assertFails { CollabCrypto.open(CollabCrypto.randomBytes(32), sealed) }
    }

    @Test
    fun `session keys match regardless of id order`() {
        val a = CollabCrypto.generateIdentity("a")
        val b = CollabCrypto.generateIdentity("b")
        val sharedA = CollabCrypto.ecdh(a.privateKeyDer, b.publicKeyDer)
        val sharedB = CollabCrypto.ecdh(b.privateKeyDer, a.publicKeyDer)
        assertContentEquals(sharedA, sharedB)
        val ka = CollabCrypto.sessionKey(sharedA, a.deviceId, b.deviceId)
        val kb = CollabCrypto.sessionKey(sharedB, b.deviceId, a.deviceId)
        assertContentEquals(ka, kb)
        assertEquals(32, ka.size)
    }

    @Test
    fun `fingerprint is stable and identity toString hides material`() {
        val id = CollabCrypto.generateIdentity("phone")
        assertEquals(id.deviceId, CollabCrypto.fingerprint(id.publicKeyDer))
        assertEquals(16, id.deviceId.length)
        assertFalse(id.toString().contains("private", ignoreCase = true))
        val other = CollabCrypto.generateIdentity("phone")
        assertNotEquals(id.deviceId, other.deviceId)
    }

    @Test
    fun `pairing store round trip and revoke`() {
        val file = Files.createTempDirectory("pair").toFile().resolve("p.json")
        val store = PairingStore(file, "desktop")
        val id = store.identity()
        val again = PairingStore(file, "desktop").identity()
        assertEquals(id.deviceId, again.deviceId)
        val peer = PairedPeer("abcd", "phone", id.publicKeyDer, 1L, null)
        store.savePeer(peer)
        assertNotEquals(null, store.activePeer("abcd"))
        store.revoke("abcd")
        assertNull(store.activePeer("abcd"))
        assertTrue(PairingStore(file, "desktop").peers().single().revokedAtMs != null)
    }

    @Test
    fun `sanitizer strips keys and tokens`() {
        val raw = "call with api_key=sk-live-abcdefgh token=xyz Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.aaa.bbb"
        val out = SharedContextSanitizer.sanitize(raw)
        assertFalse(out.contains("sk-live-abcdefgh"))
        assertFalse(out.contains("Bearer eyJ"))
        assertTrue(out.contains("***"))
        assertFalse(SharedContextSanitizer.containsSecret(out))
    }

    @Test
    fun `authorization bearer token is fully consumed`() {
        val raw = "use api_key=sk-live-supersecret and Authorization: Bearer abcdefghijklmnop"
        val out = SharedContextSanitizer.sanitize(raw)
        assertFalse(out.contains("sk-live-supersecret"), out)
        assertFalse(out.contains("abcdefghijklmnop"), out)
        assertTrue(out.contains("***"), out)
        assertFalse(SharedContextSanitizer.containsSecret(out))
        assertTrue(SharedContextSanitizer.containsSecret(raw))
    }
}
