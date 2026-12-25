package dev.phoneagent

import android.app.Application
import dev.phoneagent.data.KeyStore
import dev.phoneagent.data.SettingsRepository

/**
 * Manual singletons instead of a DI framework: fewer dependencies, faster CI, and the
 * object graph is small enough to read in one screen.
 */
class PhoneAgentApp : Application() {

    val settings: SettingsRepository by lazy { SettingsRepository(this) }
    val keys: KeyStore by lazy { KeyStore(this) }
    val conversation: dev.phoneagent.data.ConversationRepository by lazy {
        dev.phoneagent.data.ConversationRepository(this)
    }
    /** "Connect with ChatGPT": OAuth state, token storage, guest allowance. Optional to use the app. */
    val auth: dev.phoneagent.auth.AuthHub by lazy { dev.phoneagent.auth.AuthHub(this) }
    val collab: dev.phoneagent.collab.AndroidCollabHost by lazy {
        dev.phoneagent.collab.AndroidCollabHost(this)
    }

    companion object {
        lateinit var instance: PhoneAgentApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Lets the approval broker post heads-up notifications without context plumbing.
        dev.phoneagent.ui.stop.AppContextHolder.context = applicationContext
        // Pre-load the app list and contacts so the first native command pays no query.
        dev.phoneagent.tools.NativeLookups.warm(this)
    }
}
