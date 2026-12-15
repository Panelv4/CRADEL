package dev.phoneagent.agent

/**
 * Drop duplicate speech-recognizer finals. Android can deliver the same
 * transcript twice when the overlay closes; submitting twice starts two tasks.
 */
object VoiceDedup {
    @Volatile
    private var lastText: String = ""

    @Volatile
    private var lastAtMs: Long = 0L

    const val WINDOW_MS: Long = 1_500

    fun accept(text: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (t.equals(lastText, ignoreCase = true) && nowMs - lastAtMs < WINDOW_MS) {
            return false
        }
        lastText = t
        lastAtMs = nowMs
        return true
    }

    /** Test hook. */
    fun reset() {
        lastText = ""
        lastAtMs = 0L
    }
}
