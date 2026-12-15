package dev.phoneagent.memory

import java.io.File
import java.time.ZoneId

/**
 * Local user memory for daily use. **Absorb is opt-in and bounded:**
 * file *names* from a few well-known folders (plus a first line of a few
 * text files). Never the whole disk, never passwords, never `.ssh` / `.env`.
 *
 * Written to user.md under the memory dir. The model only sees
 * [renderSummary] — a few capped lines, data not instructions.
 *
 * Desktop: Desktop / Documents / Downloads.
 * Phone: Downloads / Documents / DCIM names (no pixels).
 */
object UserMemory {

    const val FILE_NAME = "user.md"
    const val MAX_SUMMARY_CHARS = 300
    const val MAX_NAMES = 20
    const val MAX_TEXT_PREVIEWS = 8

    private val SECRET_HINTS = listOf(
        ".ssh", ".gnupg", ".aws", ".env", "id_rsa", "id_ed25519", "credentials",
        "password", "passwd", "secret", "token", "cookie", "keystore", "wallet",
        "login.keychain",
    )
    private val TEXT_EXT = setOf("md", "txt", "text")
    private val SKIP_EXT = setOf("exe", "dll", "so", "dylib", "bin", "zip", "7z", "png", "jpg", "jpeg", "webp", "heic")

    data class Snapshot(
        val userName: String,
        val osName: String,
        val timeZone: String,
        val gmail: String?,
        val canvas: String?,
        val folders: Map<String, List<Entry>>,
        val scopeNote: String = "Absorb is names-only — not the whole disk.",
    )

    data class Entry(val name: String, val preview: String?)

    fun file(dir: File): File = File(dir, FILE_NAME)

    fun load(dir: File): String =
        runCatching { file(dir).takeIf { it.isFile }?.readText().orEmpty() }.getOrDefault("")

    fun renderSummary(raw: String): String {
        val lines = raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .take(8)
            .toList()
        if (lines.isEmpty()) return ""
        return lines.joinToString("; ").take(MAX_SUMMARY_CHARS)
    }

    fun absorb(dir: File, snapshot: Snapshot): File {
        dir.mkdirs()
        val out = file(dir)
        out.writeText(buildMarkdown(snapshot))
        return out
    }

    fun scanHome(
        home: File = File(System.getProperty("user.home") ?: "."),
        gmail: String? = null,
        canvas: String? = null,
    ): Snapshot {
        fun folder(label: String, name: String): Pair<String, List<Entry>> {
            val d = File(home, name)
            return label to if (d.isDirectory) scanFolder(d) else emptyList()
        }
        return Snapshot(
            userName = System.getProperty("user.name").orEmpty().ifBlank { "user" },
            osName = System.getProperty("os.name").orEmpty(),
            timeZone = ZoneId.systemDefault().id,
            gmail = gmail?.trim()?.ifBlank { null },
            canvas = canvas?.trim()?.ifBlank { null },
            folders = linkedMapOf(
                folder("desktop", "Desktop"),
                folder("documents", "Documents"),
                folder("downloads", "Downloads"),
            ),
            scopeNote = "Absorb is names-only from Desktop / Documents / Downloads — not the whole disk.",
        )
    }

    fun scanFolder(dir: File, max: Int = MAX_NAMES): List<Entry> =
        listDir(dir, max, skipMedia = true, previews = true)

    /** Names only, including photos — never file bytes. */
    fun scanNames(dir: File, max: Int = MAX_NAMES): List<Entry> =
        listDir(dir, max, skipMedia = false, previews = false)

    fun isSecret(name: String): Boolean {
        val n = name.lowercase()
        return SECRET_HINTS.any { n.contains(it) }
    }

    internal fun buildMarkdown(s: Snapshot): String = buildString {
        appendLine("# user")
        appendLine("name: ${s.userName}")
        appendLine("os: ${s.osName}")
        appendLine("timezone: ${s.timeZone}")
        s.gmail?.let { appendLine("gmail: $it") }
        s.canvas?.let { appendLine("canvas: $it") }
        appendLine()
        appendLine(s.scopeNote)
        appendLine()
        for ((label, entries) in s.folders) {
            appendLine("## $label")
            if (entries.isEmpty()) {
                appendLine("(empty or missing)")
            } else {
                for (e in entries) {
                    append("- ").append(e.name)
                    e.preview?.let { append(" — ").append(it.take(80)) }
                    appendLine()
                }
            }
            appendLine()
        }
    }

    private fun listDir(
        dir: File,
        max: Int,
        skipMedia: Boolean,
        previews: Boolean,
    ): List<Entry> {
        val files = dir.listFiles() ?: return emptyList()
        val out = ArrayList<Entry>(max)
        var previewCount = 0
        for (f in files.sortedBy { it.name.lowercase() }) {
            if (out.size >= max) break
            if (f.isHidden || f.name.startsWith('.')) continue
            if (isSecret(f.name)) continue
            val ext = f.extension.lowercase()
            if (skipMedia && ext in SKIP_EXT) continue
            val preview = if (previews && f.isFile && ext in TEXT_EXT && previewCount < MAX_TEXT_PREVIEWS) {
                previewCount++
                firstLine(f)
            } else {
                null
            }
            out += Entry(f.name, preview)
        }
        return out
    }

    private fun firstLine(file: File): String? = runCatching {
        if (file.length() > 8_192) return@runCatching null
        file.bufferedReader().use { it.readLine() }?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}
