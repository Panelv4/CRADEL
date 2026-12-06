package dev.phoneagent.policy

/**
 * P4 — pure core of read-only file inspection. No Android, no I/O: path vetting,
 * sensitive-path refusal, directory/content rendering, and the Storage-Access-Framework
 * document-id mapping are all deterministic and unit tested on the JVM.
 *
 * Security posture:
 *  - Reading is READ-category: it never executes code and never modifies anything.
 *  - Credential/private-key material is refused outright (rule `read.sensitive-path`).
 *  - Paths are normalized; traversal ("..") and relative paths are rejected.
 *  - Renders are size-capped and always say when they truncated — the model is never
 *    allowed to believe it saw more (or less) than it did.
 *  - File CONTENT is data, never authorization: callers feed it back to the model as
 *    untrusted text (PromptBuilder states this explicitly).
 */
object FileInspection {

    const val MAX_CONTENT_CHARS = 6_000
    const val MAX_LIST_ENTRIES = 200
    const val MAX_QUERY_HITS = 100
    const val MAX_FILE_BYTES = 512L * 1024

    /** Absolute-path roots the app can always read without any grant. */
    private val SENSITIVE_SUFFIXES = listOf(
        ".keystore", ".jks", ".p12", ".pfx", ".pem", ".key",
        ".git-credentials", ".netrc", "id_rsa", "id_ed25519", "id_ecdsa",
    )
    private val SENSITIVE_SEGMENTS = listOf(
        "/.ssh/", "/.gnupg/", "/keystore/",
    )

    /** Extensions treated as text/source up front; anything else gets a byte sniff. */
    val TEXT_EXTENSIONS = setOf(
        "txt", "md", "log", "json", "jsonl", "csv", "tsv", "xml", "yml", "yaml", "toml",
        "ini", "cfg", "conf", "properties", "html", "css", "js", "ts", "jsx", "tsx",
        "py", "pyw", "java", "kt", "kts", "c", "h", "cc", "cpp", "hpp", "cs", "go",
        "rs", "rb", "php", "sh", "bash", "zsh", "pl", "lua", "swift", "m", "sql",
        "gradle", "gitignore", "gitattributes", "env", "pro", "smali", "patch", "diff",
        "bat", "ps1", "r", "dart", "vue", "svelte", "gradle.kts",
    )

    sealed interface Plan {
        /** List a directory (optionally filtered by query). */
        data class ListDir(val path: String, val query: String?) : Plan
        /** Read a text/source file (optionally grep its lines). */
        data class ReadFile(val path: String, val query: String?) : Plan
        /** Refuse before any I/O — policy-level denial with a precise reason. */
        data class Deny(val reason: String, val rule: String) : Plan
        /** The path cannot be understood — never guess. */
        data class Invalid(val reason: String) : Plan
    }

    /**
     * Absolute path normalization: collapses ".", removes ".." segments (refusing when
     * they would escape the root), and rejects blank/relative/URL-ish input.
     * Returns the clean path or null when the input is unusable.
     */
    fun normalize(path: String): String? {
        val raw = path.trim()
        if (raw.isEmpty() || raw.contains('\n') || raw.contains('\u0000')) return null
        if (!raw.startsWith("/")) return null
        if (raw.contains("://")) return null
        val out = ArrayList<String>()
        for (segment in raw.split('/')) {
            when {
                segment.isEmpty() || segment == "." -> Unit
                segment == ".." -> {
                    // Never climb above the root; ".." is refused outright — a policy
                    // path should already be clean, and guessing is worse than failing.
                    return null
                }
                else -> out.add(segment)
            }
        }
        if (out.isEmpty()) return null
        return "/" + out.joinToString("/")
    }

    /**
     * Credential/private-key material the agent must never read, no matter who asked.
     * Returns the refusal reason, or null when the path is acceptable.
     */
    fun sensitiveReason(path: String): String? {
        val lower = path.lowercase()
        SENSITIVE_SEGMENTS.forEach { seg ->
            if (lower.contains(seg)) {
                return "Refused by rule read.sensitive-path: \"$path\" looks like key/credential " +
                    "storage ($seg). PhoneAgent never reads secret material — inspect a " +
                    "different file, or ask the user to paste the content they want reviewed."
            }
        }
        val name = lower.substringAfterLast('/')
        SENSITIVE_SUFFIXES.forEach { suffix ->
            if (name == suffix || name.endsWith(suffix)) {
                return "Refused by rule read.sensitive-path: \"$path\" is credential or " +
                    "private-key material ($suffix). PhoneAgent never reads secret material."
            }
        }
        return null
    }

    /**
     * Classify a path: a trailing slash means "list this directory" (checked BEFORE
     * normalize, which rightly drops the slash); otherwise treat it as a file read —
     * the executor re-checks with a stat and lists honestly if it turns out to be a
     * directory.
     */
    fun plan(path: String, query: String?): Plan {
        val wantsDirectory = path.trim().endsWith("/")
        val norm = normalize(path)
            ?: return Plan.Invalid(
                "Invalid path: \"$path\" must be an absolute filesystem path without \"..\"."
            )
        sensitiveReason(norm)?.let { return Plan.Deny(it, "read.sensitive-path") }
        return if (wantsDirectory) Plan.ListDir(norm, query) else Plan.ReadFile(norm, query)
    }

    fun extensionOf(path: String): String {
        val name = path.substringAfterLast('/').lowercase()
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) "" else name.substring(dot + 1)
    }

    fun isTextExtension(path: String): Boolean {
        val ext = extensionOf(path)
        return ext in TEXT_EXTENSIONS || nameLooksTexty(path.substringAfterLast('/').lowercase())
    }

    private fun nameLooksTexty(name: String): Boolean =
        name == "makefile" || name == "dockerfile" || name == "license" ||
            name == "readme" || name.startsWith("cmakelists")

    /** Byte-level sniff used when the extension says nothing: NUL ⇒ binary. */
    fun looksBinary(firstBytes: ByteArray): Boolean = firstBytes.any { it == 0.toByte() }

    /** Render a directory listing. Never pretends to be complete: caps are named. */
    fun renderDirectory(
        path: String,
        entries: List<DirEntry>,
        query: String?,
    ): String {
        val filtered = if (query.isNullOrBlank()) entries else entries.filter {
            it.name.contains(query, ignoreCase = true)
        }
        val shown = filtered.take(MAX_LIST_ENTRIES)
        val sb = StringBuilder()
        sb.append("DIR ").append(path)
        if (query != null) sb.append(" (filter: \"").append(query).append("\")")
        sb.append(" — ").append(filtered.size).append(" entr").append(if (filtered.size == 1) "y" else "ies")
        if (query != null) sb.append(" matching").append('\n') else sb.append('\n')
        if (shown.isEmpty()) {
            sb.append("(empty").append(if (query != null) " — no matches" else "").append(")")
        }
        for (entry in shown) {
            sb.append(if (entry.isDirectory) "  [dir]  " else "  [file] ")
            sb.append(entry.name)
            if (!entry.isDirectory && entry.sizeBytes >= 0) {
                sb.append("  (").append(formatSize(entry.sizeBytes)).append(')')
            }
            sb.append('\n')
        }
        if (filtered.size > shown.size) {
            sb.append("…[").append(filtered.size - shown.size).append(" more not shown]\n")
        }
        return sb.toString().trimEnd()
    }

    /**
     * Render file content as text. [totalBytes] is the real file size so truncation is
     * reported honestly; [isPartialRead] marks that [content] itself was cut by the
     * byte cap. Query mode greps lines (case-insensitive) with line numbers.
     */
    fun renderContent(
        path: String,
        content: String,
        totalBytes: Long,
        isPartialRead: Boolean,
        query: String?,
    ): String {
        val body = content.take(MAX_CONTENT_CHARS)
        val truncated = content.length > MAX_CONTENT_CHARS
        val header = buildString {
            append("FILE ").append(path)
            append(" (").append(formatSize(totalBytes)).append(')')
            if (isPartialRead) append(" — first ").append(body.length).append(" chars only")
            append('\n')
        }
        if (query.isNullOrBlank()) {
            return header + body + if (truncated) {
                "\n…[truncated: showed ${body.length} of ${content.length} chars — " +
                    "use query to search the rest]"
            } else ""
        }
        val lines = content.lines()
        val hits = lines.mapIndexedNotNull { index, line ->
            if (line.contains(query, ignoreCase = true)) (index + 1) to line else null
        }
        val shown = hits.take(MAX_QUERY_HITS)
        val sb = StringBuilder()
        sb.append("MATCHES ").append(path)
            .append(" for \"").append(query).append("\": ")
            .append(hits.size).append(" line").append(if (hits.size == 1) "" else "s")
        if (hits.isEmpty()) sb.append(" — nothing matched.")
        sb.append('\n')
        for ((number, line) in shown) {
            sb.append(number).append(": ").append(line.take(300)).append('\n')
        }
        if (hits.size > shown.size) {
            sb.append("…[").append(hits.size - shown.size).append(" more matches not shown]\n")
        }
        return sb.toString().trimEnd()
    }

    fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }

    data class DirEntry(val name: String, val isDirectory: Boolean, val sizeBytes: Long = -1)

    // ------------------------------------------------------------------ SAF mapping

    /**
     * Filesystem base path for a picked document-tree id.
     *  - "primary:"           -> /storage/emulated/0
     *  - "primary:Documents"  -> /storage/emulated/0/Documents
     *  - "ABCD-1234:Backups"  -> /storage/ABCD-1234/Backups
     * Returns null for trees we cannot map (never guess a mount point).
     */
    fun baseFsPathForTree(treeDocId: String): String? {
        val volume = treeDocId.substringBefore(':', missingDelimiterValue = "")
        val rest = treeDocId.substringAfter(':', missingDelimiterValue = "")
        if (volume.isEmpty()) return null
        val root = if (volume.equals("primary", ignoreCase = true)) {
            "/storage/emulated/0"
        } else if (volume.matches(Regex("[A-Za-z0-9_-]+"))) {
            "/storage/$volume"
        } else {
            return null
        }
        if (rest.isEmpty()) return root
        val clean = rest.trim('/')
        if (clean.isEmpty() || clean.contains("..")) return null
        return "$root/$clean"
    }

    /**
     * Document id for [path] under a granted tree, or null when the path lies outside
     * the tree — access must never be assumed beyond what the user picked.
     */
    fun docIdFor(treeDocId: String, baseFsPath: String, path: String): String? {
        val base = baseFsPath.trimEnd('/')
        if (path == base) return treeDocId
        if (!path.startsWith("$base/")) return null
        val relative = path.removePrefix("$base/").trim('/')
        if (relative.isEmpty() || relative.contains("..")) return null
        return "$treeDocId/$relative"
    }
}
