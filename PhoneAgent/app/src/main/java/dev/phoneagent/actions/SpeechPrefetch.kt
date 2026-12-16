package dev.phoneagent.actions

import android.content.Context
import dev.phoneagent.agent.AgentRuntime
import dev.phoneagent.agent.NativeHotPath

/**
 * Mid-utterance app warm-up. Opens WhatsApp/Clock/Calendar while the user is
 * still talking. Never starts AgentRuntime, never sends, never sets an alarm.
 */
object SpeechPrefetch {

    @Volatile
    private var lastApp: String? = null

    @Volatile
    private var lastAtMs: Long = 0L

    const val WINDOW_MS: Long = 8_000

    fun fromPartial(context: Context, partial: String) {
        if (AgentRuntime.isRunning) return
        val action = NativeHotPath.speculate(partial) as? Action.OpenApp ?: return
        val now = System.currentTimeMillis()
        if (action.packageOrName == lastApp && now - lastAtMs < WINDOW_MS) return
        lastApp = action.packageOrName
        lastAtMs = now
        val launcher = AppLauncher(context.applicationContext)
        when (val resolved = launcher.resolve(action.packageOrName)) {
            is AppLauncher.Resolution.Found -> launcher.launch(resolved.packageName)
            else -> Unit
        }
    }

    /** Test hook. */
    fun reset() {
        lastApp = null
        lastAtMs = 0L
    }
}
