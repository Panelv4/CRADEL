package dev.phoneagent.desktop.context

import java.io.File

/**
 * Context view over an EXPLICIT workspace root: the root path plus git
 * metadata only (branch + dirty flag). Deliberately no file listing, no
 * indexing, no reading of file contents (directive §4: narrow scope).
 *
 * Scope entries are path prefixes; exclusions always win. Git metadata is
 * read lazily per call so revocation immediately stops the subprocess.
 */
class WorkspaceProvider(
    private val permissions: ContextPermissionRegistry,
    private val root: File,
    override val id: String = ID,
    private val ttlMs: Long = 60_000,
    private val gitMetadata: (File) -> GitMetadata = ::readGitMetadata,
) : ContextProvider {

    override fun get(nowMs: Long): ContextRecord =
        permissions.recordFor(id, nowMs, ttlMs) { permission ->
            val rootPath = root.canonicalPath
            if (!inScope(rootPath, permission)) return@recordFor null
            val git = gitMetadata(root)
            ContextPayload.Workspace(
                rootPath = rootPath,
                gitBranch = git.branch,
                gitDirty = git.dirty,
            )
        }

    companion object {
        const val ID = "workspace"
    }
}

data class GitMetadata(val branch: String?, val dirty: Boolean?)

/**
 * Pure readers: branch from `.git/HEAD` (no subprocess), dirty via one
 * bounded `git status` (null when git is unavailable or this is not a repo).
 */
internal fun readGitMetadata(root: File): GitMetadata {
    val head = File(File(root, ".git"), "HEAD")
    val branch = if (head.isFile) {
        val text = runCatching { head.readText().trim() }.getOrNull()
        when {
            text == null -> null
            text.startsWith("ref: refs/heads/") -> text.removePrefix("ref: refs/heads/")
            text.isNotEmpty() -> text.take(12) // detached HEAD = short sha
            else -> null
        }
    } else {
        null
    }
    val dirty = if (branch == null) {
        null
    } else {
        runCatching {
            val proc = ProcessBuilder(
                "git", "-C", root.absolutePath,
                "status", "--porcelain", "--untracked-files=no",
            ).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            // Bounded wait: metadata is best-effort context, never a blocker.
            if (!proc.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                null
            } else {
                proc.exitValue() == 0 && out.isNotBlank()
            }
        }.getOrNull()
    }
    return GitMetadata(branch = branch, dirty = dirty)
}
