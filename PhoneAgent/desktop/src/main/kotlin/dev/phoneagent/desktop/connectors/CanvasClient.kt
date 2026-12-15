package dev.phoneagent.desktop.connectors

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Canvas LMS REST, token in memory only. We never write the token to user.md.
 * [selfName] is what Absorb stores: a display name, not a secret.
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

    fun fetchSelf(
        baseUrl: String,
        token: String,
        client: HttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .build(),
    ): Self? {
        val base = normalizeBase(baseUrl) ?: return null
        val tok = token.trim()
        if (tok.isEmpty()) return null
        val req = HttpRequest.newBuilder(URI.create("$base/api/v1/users/self"))
            .timeout(Duration.ofSeconds(8))
            .header("Authorization", "Bearer $tok")
            .GET()
            .build()
        val res = client.send(req, HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() !in 200..299) return null
        val name = selfName(res.body()) ?: return null
        val host = URI.create(base).host ?: base
        return Self(name = name, host = host)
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

/** Daily web apps CRADEL can open in the browser (UIA/CDP/os). Tokens stay out of this list. */
object DailyApps {
    data class App(val id: String, val title: String, val url: String)

    val ALL = listOf(
        App("gmail", "Gmail", "https://mail.google.com/"),
        App("calendar", "Google Calendar", "https://calendar.google.com/"),
        App("drive", "Google Drive", "https://drive.google.com/"),
        App("canvas", "Canvas", "https://canvas.instructure.com/"),
        App("whatsapp", "WhatsApp Web", "https://web.whatsapp.com/"),
        App("notion", "Notion", "https://www.notion.so/"),
    )
}
