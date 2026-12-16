package dev.phoneagent.agent

/**
 * Many Android recognizers keep the mic open and never deliver [onResults].
 * Commit a transcript when partials go quiet, speech ends, or the engine
 * reports no-match but we already have words.
 */
class SpeechEndpointer(
    private val stableMs: Long = 900,
    private val afterEndMs: Long = 450,
    private val minChars: Int = 2,
) {
    var partial: String = ""
        private set

    private var lastChangeAt: Long = -1L
    private var endedAt: Long = -1L
    private var delivered: String = ""

    fun onPartial(text: String, nowMs: Long): Long? {
        val t = text.trim()
        if (t.length < minChars) return null
        if (t != partial) {
            partial = t
            lastChangeAt = nowMs
            endedAt = -1L
        }
        return lastChangeAt + stableMs
    }

    fun onEndOfSpeech(nowMs: Long): Long? {
        if (partial.length < minChars) return null
        endedAt = nowMs
        return nowMs + afterEndMs
    }

    fun onResults(text: String): String? = take(text)

    fun onNoMatch(): String? = take(partial)

    fun due(nowMs: Long): String? {
        if (partial.length < minChars) return null
        if (endedAt >= 0L && nowMs >= endedAt + afterEndMs) return take(partial)
        if (lastChangeAt >= 0L && nowMs >= lastChangeAt + stableMs) return take(partial)
        return null
    }

    fun resetUtterance() {
        partial = ""
        lastChangeAt = -1L
        endedAt = -1L
        delivered = ""
    }

    private fun take(text: String): String? {
        val t = text.trim()
        if (t.length < minChars) return null
        if (t.equals(delivered, ignoreCase = true)) return null
        delivered = t
        partial = ""
        lastChangeAt = -1L
        endedAt = -1L
        return t
    }
}
