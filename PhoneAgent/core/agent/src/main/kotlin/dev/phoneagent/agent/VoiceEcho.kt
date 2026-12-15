package dev.phoneagent.agent

/**
 * Drop recognizer finals that are the assistant's own TTS (duplex echo).
 */
object VoiceEcho {

    fun isEcho(heard: String, spoken: String): Boolean {
        val h = norm(heard)
        val s = norm(spoken)
        if (h.isEmpty() || s.isEmpty()) return false
        if (h == s) return true
        if (h.length >= 8 && s.contains(h)) return true
        if (s.length >= 8 && h.contains(s)) return true
        return false
    }

    private fun norm(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
}
