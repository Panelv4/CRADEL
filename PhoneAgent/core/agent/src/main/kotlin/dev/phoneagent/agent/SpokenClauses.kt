package dev.phoneagent.agent

/**
 * Split streaming assistant text into speakable clauses so TTS can start
 * before the JSON envelope (or the full reply) is finished.
 */
object SpokenClauses {

    private val SENTENCE = Regex("""^(.+?[.!?])(?:\s+|$)""")

    /**
     * Next clause after [already] characters of [full] have been spoken.
     * Null until a sentence boundary exists (do not guess mid-word).
     */
    fun next(already: Int, full: String): Pair<Int, String>? {
        if (already < 0 || already >= full.length) return null
        val rest = full.substring(already)
        val m = SENTENCE.find(rest) ?: return null
        val piece = m.groupValues[1].trim()
        if (piece.length < 2) return null
        return (already + m.value.length) to piece
    }
}
