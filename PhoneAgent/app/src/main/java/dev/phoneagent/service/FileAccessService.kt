package dev.phoneagent.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import dev.phoneagent.actions.Action
import dev.phoneagent.policy.FileInspection
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * P4 — the device-side half of read-only file inspection.
 *
 * Access strategy, in order, never guessing:
 *  1. Direct File I/O when the path is already readable (app-specific dirs and any
 *     world-readable file) — no grant needed.
 *  2. A persisted Storage Access Framework tree grant that actually covers the path —
 *     the proper Android mechanism for shared storage (the manifest holds NO storage
 *     permission, by design).
 *  3. If neither holds: ask the user through [FileAccessBroker] (system folder picker),
 *     persist the grant, retry once. Declined/cancelled returns an ACCURATE error —
 *     never a fabricated listing or content.
 *
 * Reads are byte-capped, binary-sniffed, and rendered by [FileInspection]; nothing here
 * ever executes, writes, or deletes. Results are text for the model to analyze — data,
 * not instructions (PromptBuilder states that explicitly).
 */
object FileAccessService {

    suspend fun read(context: Context, action: Action.ReadFile): String =
        withContext(Dispatchers.IO) {
            try {
                readInternal(context.applicationContext, action)
            } catch (e: SecurityException) {
                "FAILED: permission denied for ${action.path}: ${e.message ?: "access refused"}. " +
                    "The file stays untouched — choose Grant access to retry, or inspect " +
                    "something the current grants already cover."
            } catch (e: Exception) {
                "FAILED: could not read ${action.path}: ${e.javaClass.simpleName}: ${e.message}"
            }
        }

    private suspend fun readInternal(context: Context, action: Action.ReadFile): String {
        val plan = FileInspection.plan(action.path, action.query)
        return when (plan) {
            is FileInspection.Plan.Deny -> "FAILED: ${plan.reason}"
            is FileInspection.Plan.Invalid -> "FAILED: ${plan.reason}"
            is FileInspection.Plan.ListDir -> listDirectory(context, plan)
            is FileInspection.Plan.ReadFile -> readFile(context, plan)
        }
    }

    // ------------------------------------------------------------------ directory listing

    private suspend fun listDirectory(
        context: Context,
        plan: FileInspection.Plan.ListDir,
    ): String {
        val dir = File(plan.path)
        if (dir.isDirectory && dir.canRead()) {
            return FileInspection.renderDirectory(plan.path, listLocal(dir), plan.query)
        }
        // Shared storage: SAF, only under a grant that really covers this path.
        val grant = findGrant(context, plan.path)
            ?: return grantRequired(context, plan.path, isDirectory = true, query = plan.query)
        val children = queryChildren(context, grant, plan.path)
            ?: return "FAILED: the granted folder no longer covers ${plan.path}. " +
                "Choose Grant access and re-pick it."
        return FileInspection.renderDirectory(plan.path, children, plan.query)
    }

    // ------------------------------------------------------------------ file content

    private suspend fun readFile(
        context: Context,
        plan: FileInspection.Plan.ReadFile,
    ): String {
        val file = File(plan.path)
        if (file.exists() && file.canRead()) {
            if (file.isDirectory) {
                // No trailing slash but it IS a directory — list it honestly.
                return FileInspection.renderDirectory(plan.path, listLocal(file), plan.query)
            }
            val total = file.length()
            val bytes = file.inputStream().use { readCapped(it, FileInspection.MAX_FILE_BYTES) }
            return renderBytes(plan, bytes, total, partial = total > FileInspection.MAX_FILE_BYTES)
        }
        val grant = findGrant(context, plan.path)
            ?: return grantRequired(context, plan.path, isDirectory = false, query = plan.query)
        val uri = documentUriFor(grant, plan.path)
            ?: return "FAILED: ${plan.path} is outside the granted folder. " +
                "Choose Grant access and pick the folder that contains it."
        val stream = context.contentResolver.openInputStream(uri)
            ?: return "FAILED: could not open ${plan.path} through the granted folder " +
                "(the file may have moved). Re-pick it via Grant access."
        val bytes = stream.use { readCapped(it, FileInspection.MAX_FILE_BYTES) }
        return renderBytes(plan, bytes, bytes.size.toLong(), partial = false)
    }

    private fun listLocal(dir: File): List<FileInspection.DirEntry> =
        dir.listFiles()?.map { child ->
            FileInspection.DirEntry(
                name = child.name + if (child.isDirectory) "/" else "",
                isDirectory = child.isDirectory,
                sizeBytes = if (child.isFile) child.length() else -1,
            )
        } ?: emptyList()

    private fun renderBytes(
        plan: FileInspection.Plan.ReadFile,
        bytes: ByteArray,
        totalBytes: Long,
        partial: Boolean,
    ): String {
        if (FileInspection.looksBinary(bytes)) {
            return "FAILED: ${plan.path} is a binary file — PhoneAgent inspects text and " +
                "source files only, and never executes what it opens."
        }
        val text = String(bytes, Charsets.UTF_8)
        return FileInspection.renderContent(
            path = plan.path,
            content = text,
            totalBytes = totalBytes,
            isPartialRead = partial,
            query = plan.query,
        )
    }

    private fun readCapped(input: InputStream, cap: Long): ByteArray {
        val out = ByteArrayOutputStream(minOf(cap, 64L * 1024).toInt())
        val tmp = ByteArray(8192)
        var total = 0L
        while (total < cap) {
            val read = input.read(tmp, 0, minOf(tmp.size.toLong(), cap - total).toInt())
            if (read <= 0) break
            out.write(tmp, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ SAF plumbing

    private data class Grant(val treeUri: Uri, val treeDocId: String, val baseFsPath: String)

    /** Longest persisted tree whose filesystem base actually covers [path]. */
    private fun findGrant(context: Context, path: String): Grant? =
        context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .mapNotNull { permission ->
                val treeDocId = runCatching {
                    DocumentsContract.getTreeDocumentId(permission.uri)
                }.getOrNull() ?: return@mapNotNull null
                val base = FileInspection.baseFsPathForTree(treeDocId) ?: return@mapNotNull null
                Grant(permission.uri, treeDocId, base)
            }
            .filter { path == it.baseFsPath || path.startsWith(it.baseFsPath + "/") }
            .maxByOrNull { it.baseFsPath.length }

    private fun documentUriFor(grant: Grant, path: String): Uri? {
        val docId = FileInspection.docIdFor(grant.treeDocId, grant.baseFsPath, path) ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(grant.treeUri, docId)
    }

    private fun queryChildren(
        context: Context,
        grant: Grant,
        path: String,
    ): List<FileInspection.DirEntry>? {
        val dirDocId = FileInspection.docIdFor(grant.treeDocId, grant.baseFsPath, path)
            ?: return null
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(grant.treeUri, dirDocId)
        val out = ArrayList<FileInspection.DirEntry>()
        val cursor = context.contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            ),
            null, null, null,
        ) ?: return null
        cursor.use {
            val nameIdx = it.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = it.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = it.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            while (it.moveToNext()) {
                val name = it.getString(nameIdx)
                if (name != null) {
                    val mime = it.getString(mimeIdx)
                    val size = if (sizeIdx >= 0 && !it.isNull(sizeIdx)) it.getLong(sizeIdx) else -1L
                    out.add(
                        FileInspection.DirEntry(
                            name = name,
                            isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                            sizeBytes = size,
                        )
                    )
                }
            }
        }
        return out
    }

    /**
     * No grant covers the path: ask the user through the system folder picker (SAF),
     * persist the read grant, and let the caller retry once. A declined/cancelled pick
     * returns an accurate refusal — contents are never invented.
     */
    private suspend fun grantRequired(
        context: Context,
        path: String,
        isDirectory: Boolean,
        query: String?,
    ): String {
        val treeUri = dev.phoneagent.ui.files.FileAccessBroker.requestTreeAccess(path)
            ?: return "FAILED: access to $path was not granted. PhoneAgent never invents " +
                "file contents — ask the user to approve the folder, then retry."
        val take = Intent.FLAG_GRANT_READ_URI_PERMISSION
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, take)
        }.getOrNull() ?: return "FAILED: the chosen folder could not be persisted for $path."
        val treeDocId = runCatching {
            DocumentsContract.getTreeDocumentId(treeUri)
        }.getOrNull() ?: return "FAILED: invalid folder grant for $path."
        val base = FileInspection.baseFsPathForTree(treeDocId)
            ?: return "FAILED: PhoneAgent cannot map the chosen folder for $path."
        val grant = Grant(treeUri, treeDocId, base)
        // Retry exactly once with the fresh grant.
        return if (isDirectory) {
            val children = queryChildren(context, grant, path)
                ?: return "FAILED: the granted folder does not cover $path."
            FileInspection.renderDirectory(path, children, query)
        } else {
            val uri = documentUriFor(grant, path)
                ?: return "FAILED: $path is outside the folder the user granted."
            val stream = context.contentResolver.openInputStream(uri)
                ?: return "FAILED: could not open $path through the granted folder."
            val bytes = stream.use { readCapped(it, FileInspection.MAX_FILE_BYTES) }
            renderBytes(FileInspection.Plan.ReadFile(path, query), bytes, bytes.size.toLong(), false)
        }
    }
}
