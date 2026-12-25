package dev.phoneagent.auth

import android.content.Context

/**
 * Non-secret key/value persistence for the auth package: the install's `ext_agent_host_id`, the
 * last connection state, and the guest daily counter. NEVER used for tokens (see
 * [KeystoreTokenStore]).
 */
class PrefsKVStore(context: Context, name: String) : KVStore {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}
