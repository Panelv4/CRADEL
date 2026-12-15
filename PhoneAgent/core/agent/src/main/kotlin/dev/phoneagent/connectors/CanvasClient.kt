package dev.phoneagent.connectors

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Canvas LMS REST. Token stays with the caller (in memory / Keystore) —
 * never written to user.md. [selfName] is what Absorb stores.
 */
object CanvasClient {

    data class Self(val name: String, val host: String)

    fun normalizeBase(url: String): String? {
        val t = url.trim().trimEnd('/')
        if (t.isEmpty()) return null
        if (!t.startsWith("http://") && !t.startsWith("https://")) return null
        return t
    }

    fun selfName(json: String): String? {
        val name = stringField(json, "name") ?: stringField(json, "short_name")
        return name?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
    }

    fun fetchSelf(baseUrl: String, token: String): Self? {
        val base = normalizeBase(baseUrl) ?: return null
        val tok = token.trim()
        if (tok.isEmpty()) return null
        return runCatching {
            val conn = (URL("$base/api/v1/users/self").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4_000
                readTimeout = 8_000
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $tok")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val name = selfName(body) ?: return@runCatching null
                val host = URI.create(base).host ?: base
                Self(name = name, host = host)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    internal fun stringField(json: String, key: String): String? {
        val needle = "\"$key\""
        val at = json.indexOf(needle)
        if (at < 0) return null
        val colon = json.indexOf(':', at + needle.length)
        if (colon < 0) return null
        val rest = json.substring(colon + 1).trimStart()
        if (!rest.startsWith('"')) return null
        val sb = StringBuilder()
        var i = 1
        while (i < rest.length) {
            val c = rest[i]
            if (c == '\\' && i + 1 < rest.length) {
                sb.append(rest[i + 1]); i += 2; continue
            }
            if (c == '"') break
            sb.append(c); i++
        }
        return sb.toString()
    }
}
