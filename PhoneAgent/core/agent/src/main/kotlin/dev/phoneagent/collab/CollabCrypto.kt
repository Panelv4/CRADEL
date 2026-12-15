package dev.phoneagent.collab

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * JDK-only crypto for device identity and the collab link.
 * Private keys never appear in [toString], logs, or shared task context.
 */
object CollabCrypto {
    private val random = SecureRandom()

    fun generateIdentity(displayName: String): DeviceIdentity {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), random)
        val pair = kpg.generateKeyPair()
        val pub = pair.public.encoded
        val priv = pair.private.encoded
        return DeviceIdentity(
            deviceId = fingerprint(pub),
            displayName = displayName,
            publicKeyDer = pub,
            privateKeyDer = priv,
        )
    }

    /** 16-hex-char id from SHA-256 of the X.509 public key. */
    fun fingerprint(publicKeyDer: ByteArray): String {
        val sha = MessageDigest.getInstance("SHA-256").digest(publicKeyDer)
        return sha.take(8).joinToString("") { "%02x".format(it) }
    }

    fun ecdh(privateKeyDer: ByteArray, peerPublicDer: ByteArray): ByteArray {
        val kf = KeyFactory.getInstance("EC")
        val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privateKeyDer))
        val pub = kf.generatePublic(X509EncodedKeySpec(peerPublicDer))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv)
        ka.doPhase(pub, true)
        return ka.generateSecret()
    }

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(actualSalt, ikm)
        val result = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var block = 1
        while (offset < length) {
            previous = hmacSha256(prk, concat(previous, info, byteArrayOf(block.toByte())))
            val n = minOf(previous.size, length - offset)
            previous.copyInto(result, destinationOffset = offset, startIndex = 0, endIndex = n)
            offset += n
            block++
        }
        return result
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val n = parts.sumOf { it.size }
        val out = ByteArray(n)
        var i = 0
        for (p in parts) {
            p.copyInto(out, i)
            i += p.size
        }
        return out
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    /** AES-256-GCM: 12-byte IV || ciphertext+tag. */
    fun seal(key: ByteArray, plaintext: ByteArray): ByteArray {
        val iv = randomBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return concat(iv, cipher.doFinal(plaintext))
    }

    fun open(key: ByteArray, sealed: ByteArray): ByteArray {
        require(sealed.size > 12) { "sealed blob too short" }
        val iv = sealed.copyOfRange(0, 12)
        val body = sealed.copyOfRange(12, sealed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return cipher.doFinal(body)
    }

    fun sessionKey(sharedSecret: ByteArray, idA: String, idB: String): ByteArray {
        val salt = (listOf(idA, idB).sorted().joinToString("|")).toByteArray(Charsets.UTF_8)
        return hkdf(sharedSecret, salt, "craedel-link-v1".toByteArray(), 32)
    }

    fun pairingMac(sharedSecret: ByteArray, pin: String, nonce: ByteArray, idA: String, idB: String): ByteArray {
        val key = hkdf(sharedSecret, pin.toByteArray(Charsets.UTF_8), "craedel-pair-v1".toByteArray(), 32)
        val data = concat(nonce, (listOf(idA, idB).sorted().joinToString("|")).toByteArray())
        return hmacSha256(key, data)
    }
}

data class DeviceIdentity(
    val deviceId: String,
    val displayName: String,
    val publicKeyDer: ByteArray,
    val privateKeyDer: ByteArray,
) {
    override fun toString(): String = "DeviceIdentity($deviceId, $displayName)"
    override fun equals(other: Any?): Boolean =
        other is DeviceIdentity && other.deviceId == deviceId
    override fun hashCode(): Int = deviceId.hashCode()
}

data class PairedPeer(
    val deviceId: String,
    val displayName: String,
    val publicKeyDer: ByteArray,
    val pairedAtMs: Long,
    val revokedAtMs: Long? = null,
) {
    fun isActive(nowMs: Long): Boolean = revokedAtMs == null || nowMs < revokedAtMs
    override fun toString(): String = "PairedPeer($deviceId, $displayName, revoked=${revokedAtMs != null})"
}
