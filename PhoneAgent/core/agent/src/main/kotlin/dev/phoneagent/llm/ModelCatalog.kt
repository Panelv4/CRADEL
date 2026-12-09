package dev.phoneagent.llm

/**
 * Parses a `/v1/models` response so Settings can offer the model names the server actually
 * reports instead of making the user guess (llama.cpp reports the loaded file name, which is
 * easy to mistype).
 *
 * Pure Kotlin: the JSON here is a tiny, fixed shape, so a hand parse keeps it testable and
 * dependency-free even if the server sends extra fields or a single-object response.
 */
object ModelCatalog {

    data class Model(val id: String, val ownedBy: String? = null)

    /** Extracts model ids from `{"data":[{"id":"..."},...]}` or a bare array. */
    fun parseModels(json: String?): List<Model> {
        if (json.isNullOrBlank()) return emptyList()
        val ids = ArrayList<Model>()
        var index = 0
        while (true) {
            val idKey = json.indexOf("\"id\"", index)
            if (idKey < 0) break
            val colon = json.indexOf(':', idKey)
            if (colon < 0) break
            val quoteStart = json.indexOf('"', colon + 1)
            if (quoteStart < 0) break
            val (value, next) = readString(json, quoteStart)
            if (value.isNullOrBlank()) {
                index = quoteStart + 1
                continue
            }

            // owned_by is optional and may appear before or after id; look nearby only.
            val window = json.substring(colon, minOf(json.length, colon + 240))
            val ownedBy = Regex("\"owned_by\"\\s*:\\s*\"([^\"]+)\"")
                .find(window)?.groupValues?.getOrNull(1)

            ids.add(Model(value, ownedBy))
            index = next
        }
        return ids.distinctBy { it.id }
    }

    /**
     * Picks the model to use: an exact match wins, then a case-insensitive match, then the first
     * one. Returns null when the server reports nothing usable, so the caller can keep whatever
     * the user typed rather than silently blanking it.
     */
    fun choose(models: List<Model>, current: String): String? {
        if (models.isEmpty()) return null
        val wanted = current.trim()
        models.firstOrNull { it.id == wanted }?.let { return it.id }
        models.firstOrNull { it.id.equals(wanted, ignoreCase = true) }?.let { return it.id }
        models.firstOrNull { it.id.contains(wanted, ignoreCase = true) && wanted.isNotEmpty() }
            ?.let { return it.id }
        return models.first().id
    }

    private fun readString(text: String, quoteAt: Int): Pair<String?, Int> {
        val sb = StringBuilder()
        var i = quoteAt + 1
        var escaped = false
        while (i < text.length) {
            val c = text[i]
            if (escaped) {
                when (c) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    else -> sb.append(c)
                }
                escaped = false
            } else when (c) {
                '\\' -> escaped = true
                '"' -> return sb.toString() to (i + 1)
                else -> sb.append(c)
            }
            i++
        }
        return null to text.length
    }
}
