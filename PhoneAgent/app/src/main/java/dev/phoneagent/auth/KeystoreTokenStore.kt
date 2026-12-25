package dev.phoneagent.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json

/**
 * OAuth token storage for "Connect with ChatGPT".
 *
 * The whole [TokenSet] is serialized, encrypted with a non-exportable AES-256-GCM key held in the
 * Android Keystore, and only the ciphertext is written to app-private preferences. Plain
 * SharedPreferences never sees a token. Same primitive as [dev.phoneagent.data.KeyStore]; kept as
 * a separate Keystore alias so auth tokens can be revoked independently of BYOK API keys.
 *
 * `allowBackup=false` in the manifest keeps the ciphertext out of cloud backups as well.
 */
class KeystoreTokenStore(context: Context) : SecureTokenStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): TokenSet? {
        val blob = prefs.getString(BLOB_KEY, null) ?: return null
        val plain = decrypt(blob)
        if (plain == null) {
            // Keystore key lost (e.g. secure reset): the tokens are unrecoverable. Drop them.
            clear()
            return null
        }
        return runCatching { json.decodeFromString(TokenSet.serializer(), plain) }.getOrNull()
    }

    override fun save(tokens: TokenSet) {
        val plain = json.encodeToString(TokenSet.serializer(), tokens)
        prefs.edit().putString(BLOB_KEY, encrypt(plain)).apply()
    }

    override fun clear() {
        prefs.edit().remove(BLOB_KEY).apply()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
    }

    private fun decrypt(blob: String): String? {
        val parts = blob.split(":")
        if (parts.size != 2) return null
        return try {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun toString(): String = "KeystoreTokenStore(tokens=<redacted>)"

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "phoneagent_auth_tokens_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val PREFS_NAME = "phoneagent_auth_secrets"
        const val BLOB_KEY = "token_blob_v1"
    }
}
