package dev.phoneagent.agent

/**
 * Pull the `reply` string out of a partial JSON object so the chat UI can
 * render tokens before the envelope is complete. Not a JSON parser.
 */
object JsonReplyStream {
    fun replySoFar(buffer: String): String? {
        val key = "\"reply\""
        val keyAt = buffer.indexOf(key)
        if (keyAt < 0) return null
        val colon = buffer.indexOf(':', keyAt + key.length)
        if (colon < 0) return null
        val q = buffer.indexOf('"', colon + 1)
        if (q < 0) return null
        val out = StringBuilder()
        var i = q + 1
        while (i < buffer.length) {
            val c = buffer[i]
            if (c == '\\' && i + 1 < buffer.length) {
                out.append(unescape(buffer[i + 1]))
                i += 2
                continue
            }
            if (c == '"') return out.toString()
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun unescape(c: Char): Char = when (c) {
        'n' -> '\n'
        't' -> '\t'
        '"' -> '"'
        '\\' -> '\\'
        else -> c
    }
}
