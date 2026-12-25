package dev.phoneagent.auth

/**
 * Platform-independent storage and time abstractions so the auth brain (this package) can be
 * unit-tested on the JVM without Android or Windows APIs.
 *
 * Android/Desktop provide concrete implementations backed by EncryptedSharedPreferences /
 * Android Keystore and a Windows credential store / DPAPI respectively.
 */

/** Injectable clock — lets tests drive "now" deterministically. */
interface Clock {
    fun nowEpochMs(): Long
}

/** Process-wide wall clock. */
object SystemClock : Clock {
    override fun nowEpochMs(): Long = System.currentTimeMillis()
}

/**
 * Minimal string KV store used for non-secret persistence (guest usage counter, the stable
 * `ext_agent_host_id`, etc.). Secret material must go through [SecureTokenStore], never here.
 */
interface KVStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

/** In-memory [KVStore] — the default for unit tests and the headless desktop CLI. */
class MemoryKVStore : KVStore {
    private val map = LinkedHashMap<String, String>()

    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }
}

/**
 * Where OAuth tokens live. Implementations MUST keep the bytes at rest encrypted (Android
 * Keystore / EncryptedSharedPreferences, Windows Credential Manager / DPAPI). The in-memory
 * implementation here is for tests and must never ship as the production store.
 */
interface SecureTokenStore {
    fun load(): TokenSet?
    fun save(tokens: TokenSet)
    fun clear()
}

/**
 * Plaintext in-memory token store — TESTS ONLY. Production uses an encrypted, OS-backed store.
 */
class MemorySecureTokenStore(
    private val kv: KVStore = MemoryKVStore(),
    private val key: String = KEY,
) : SecureTokenStore {
    override fun load(): TokenSet? {
        val raw = kv.getString(key) ?: return null
        return runCatching { AuthJson.decodeFromString(TokenSet.serializer(), raw) }.getOrNull()
    }

    override fun save(tokens: TokenSet) {
        kv.putString(key, AuthJson.encodeToString(TokenSet.serializer(), tokens))
    }

    override fun clear() = kv.remove(key)

    companion object {
        const val KEY: String = "auth.tokens.v1"
    }
}
