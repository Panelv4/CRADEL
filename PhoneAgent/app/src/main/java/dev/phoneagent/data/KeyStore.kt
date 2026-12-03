package dev.phoneagent.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * API key storage backed by the Android Keystore.
 *
 * A non-exportable AES-256-GCM key is generated in the Keystore; the API key is stored as
 * `base64(iv) + ":" + base64(ciphertext)` inside app-private SharedPreferences. The key
 * material never leaves secure hardware, and [toString] of this class never includes it.
 *
 * Deliberately not using androidx.security:security-crypto: it is alpha and unmaintained.
 */
class KeyStore(private val context: Context) {

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    suspend fun saveApiKey(key: String) = withContext(Dispatchers.IO) {
        if (key.isBlank()) {
            clear()
            return@withContext
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ciphertext = cipher.doFinal(key.toByteArray(Charsets.UTF_8))
        val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        prefs.edit().putString(PREF_KEY, blob).apply()
    }

    suspend fun loadApiKey(): String? = withContext(Dispatchers.IO) {
        val blob = prefs.getString(PREF_KEY, null) ?: return@withContext null
        val parts = blob.split(":")
        if (parts.size != 2) return@withContext null
        try {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: Exception) {
            // Key was invalidated (e.g. lock screen reset). Drop the unusable blob.
            prefs.edit().remove(PREF_KEY).apply()
            null
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        prefs.edit().remove(PREF_KEY).apply()
    }

    suspend fun hasApiKey(): Boolean = withContext(Dispatchers.IO) {
        !prefs.getString(PREF_KEY, null).isNullOrBlank()
    }

    /** Masked form for the UI: never shows more than the last 4 characters. */
    suspend fun maskedApiKey(): String? = loadApiKey()?.let { key ->
        if (key.length <= 4) "••••" else "••••••••" + key.takeLast(4)
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    override fun toString(): String = "KeyStore(apiKey=<redacted>)"

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "phoneagent_api_key_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val PREFS_NAME = "phoneagent_secrets"
        const val PREF_KEY = "api_key_blob"
    }
}
