package dev.phoneagent.memory

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.phoneagent.data.ProfileStore
import java.io.File
import java.time.ZoneId

/**
 * Phone Absorb: Downloads / Documents / DCIM **names** only.
 * Never the whole storage volume, never photo bytes, never tokens.
 */
object PhoneAbsorb {

    fun memoryDir(context: Context): File = File(context.applicationContext.filesDir, "memory")

    /** Capped lines for the model — Absorb first, then profile facts. */
    fun promptSummary(context: Context): String {
        val absorb = UserMemory.renderSummary(UserMemory.load(memoryDir(context)))
        val profile = ProfileStore.summary(context)
        return listOf(absorb, profile).filter { it.isNotBlank() }.joinToString("; ")
            .take(UserMemory.MAX_SUMMARY_CHARS)
    }

    fun scan(
        context: Context,
        gmail: String? = null,
        canvas: String? = null,
    ): UserMemory.Snapshot {
        val downloads = (publicDir(Environment.DIRECTORY_DOWNLOADS)?.let { UserMemory.scanFolder(it) } ?: emptyList())
            .ifEmpty { mediaNames(context, MediaStore.Downloads.EXTERNAL_CONTENT_URI) }
        val documents = publicDir(Environment.DIRECTORY_DOCUMENTS)?.let { UserMemory.scanFolder(it) } ?: emptyList()
        val pictures = (publicDir(Environment.DIRECTORY_DCIM)?.let { UserMemory.scanNames(it) } ?: emptyList())
            .ifEmpty { mediaNames(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI) }
        return UserMemory.Snapshot(
            userName = Build.MODEL.ifBlank { "user" },
            osName = "Android ${Build.VERSION.RELEASE}",
            timeZone = ZoneId.systemDefault().id,
            gmail = gmail?.trim()?.ifBlank { null },
            canvas = canvas?.trim()?.ifBlank { null },
            folders = linkedMapOf(
                "downloads" to downloads,
                "documents" to documents,
                "pictures" to pictures,
            ),
            scopeNote = "Absorb is names-only from Downloads / Documents / DCIM — not the whole phone, not pixels.",
        )
    }

    fun absorb(
        context: Context,
        gmail: String? = null,
        canvas: String? = null,
    ): File = UserMemory.absorb(memoryDir(context), scan(context, gmail, canvas))

    private fun publicDir(type: String): File? {
        val dir = runCatching { Environment.getExternalStoragePublicDirectory(type) }.getOrNull()
        return dir?.takeIf { it.isDirectory }
    }

    /** DISPLAY_NAME only — never DATA / bytes. */
    private fun mediaNames(
        context: Context,
        uri: android.net.Uri,
        max: Int = UserMemory.MAX_NAMES,
    ): List<UserMemory.Entry> {
        val out = ArrayList<UserMemory.Entry>(max)
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC",
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                if (idx < 0) return@use
                while (cursor.moveToNext() && out.size < max) {
                    val name = cursor.getString(idx)?.trim().orEmpty()
                    if (name.isEmpty() || UserMemory.isSecret(name)) continue
                    out += UserMemory.Entry(name, preview = null)
                }
            }
        }
        return out
    }
}

/** Canvas token never hits disk. */
object PhoneSecrets {
    @Volatile
    var canvasToken: String? = null
}

object DailyApps {
    data class App(val id: String, val title: String, val url: String, val packageHint: String? = null)

    val ALL = listOf(
        App("gmail", "Gmail", "https://mail.google.com/", "com.google.android.gm"),
        App("calendar", "Calendar", "https://calendar.google.com/", "com.google.android.calendar"),
        App("drive", "Drive", "https://drive.google.com/", "com.google.android.apps.docs"),
        App("canvas", "Canvas", "https://canvas.instructure.com/", "com.instructure.candroid"),
        App("whatsapp", "WhatsApp", "https://web.whatsapp.com/", "com.whatsapp"),
        App("notion", "Notion", "https://www.notion.so/", "notion.id"),
    )
}
