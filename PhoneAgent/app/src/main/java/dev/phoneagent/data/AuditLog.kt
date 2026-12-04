package dev.phoneagent.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Append-only JSONL audit log. One file per day, in app-private storage.
 *
 * Why JSONL and not a database: the log is written once per step and read only by the in-app
 * viewer/export. Line-delimited JSON is append-only (crash-safe up to the last line), needs no
 * schema or migration, and can be zipped and handed to the user unchanged.
 *
 * Nothing is ever logged to logcat: results may contain screen text.
 */
class AuditLog(private val context: Context) {

    data class Entry(
        val timestamp: Long,
        val runId: String,
        val step: Int,
        val packageName: String?,
        val thought: String?,
        val action: String,
        val result: String,
        val screenChanged: Boolean,
        val decision: String,
        val risk: String?,
        val approval: String?,
        /** Exact model reply for this step before parsing (null for non-model entries). */
        val rawModelOutput: String? = null,
        /** JSON object extracted from [rawModelOutput], when one existed. */
        val parsedJson: String? = null,
        /** finish_reason of the model reply for this step (null on non-model entries). */
        val finishReason: String? = null,
        /** Whether grammar/response_format constraints were attached to the request. */
        val constraintsSent: Boolean? = null
    )

    private val dir: File
        get() = File(context.filesDir, "audit").apply { if (!exists()) mkdirs() }

    fun currentFile(now: Long = System.currentTimeMillis()): File {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))
        return File(dir, "audit-$day.jsonl")
    }

    suspend fun append(entry: Entry) = withContext(Dispatchers.IO) {
        runCatching {
            currentFile(entry.timestamp).appendText(toJson(entry) + "\n")
        }
    }

    suspend fun readAll(limitLines: Int = 500): List<Entry> = withContext(Dispatchers.IO) {
        val files = dir.listFiles { f -> f.name.endsWith(".jsonl") }?.sortedBy { it.name }
            ?: return@withContext emptyList()
        val out = ArrayList<Entry>()
        for (file in files) {
            runCatching {
                file.forEachLine { line ->
                    if (line.isNotBlank()) parse(line)?.let { out.add(it) }
                }
            }
        }
        out.takeLast(limitLines)
    }

    /** Everything, for export. Call from a background dispatcher. */
    fun exportText(): String {
        val sb = StringBuilder()
        dir.listFiles { f -> f.name.endsWith(".jsonl") }?.sortedBy { it.name }?.forEach { file ->
            runCatching { sb.append(file.readText()) }
        }
        return sb.toString()
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        dir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    fun totalBytes(): Long =
        dir.listFiles()?.sumOf { it.length() } ?: 0L

    // ---------------------------------------------------------------- tiny JSON writer/reader

    private fun toJson(e: Entry): String = buildString {
        append('{')
        append("\"ts\":").append(e.timestamp).append(',')
        append("\"run\":").append(q(e.runId)).append(',')
        append("\"step\":").append(e.step).append(',')
        append("\"pkg\":").append(q(e.packageName)).append(',')
        append("\"thought\":").append(q(e.thought)).append(',')
        append("\"action\":").append(q(e.action)).append(',')
        append("\"result\":").append(q(e.result)).append(',')
        append("\"changed\":").append(e.screenChanged).append(',')
        append("\"decision\":").append(q(e.decision)).append(',')
        append("\"risk\":").append(q(e.risk)).append(',')
        append("\"approval\":").append(q(e.approval)).append(',')
        append("\"raw\":").append(q(e.rawModelOutput)).append(',')
        append("\"parsed\":").append(q(e.parsedJson)).append(',')
        append("\"finish\":").append(q(e.finishReason)).append(',')
        append("\"schema\":").append(e.constraintsSent?.toString() ?: "null")
        append('}')
    }

    private fun q(value: String?): String {
        if (value == null) return "null"
        val sb = StringBuilder("\"")
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private fun parse(line: String): Entry? = runCatching<Entry?> {
        fun field(name: String): String? {
            val key = "\"$name\":"
            val start = line.indexOf(key)
            if (start < 0) return null
            var i = start + key.length
            while (i < line.length && line[i] == ' ') i++
            if (i < line.length && line[i] == 'n') return null // null literal
            if (i >= line.length || line[i] != '"') {
                // number or boolean literal
                var end = i
                while (end < line.length && line[end] != ',' && line[end] != '}') end++
                return line.substring(i, end).trim()
            }
            i++
            val sb = StringBuilder()
            var escaped = false
            while (i < line.length) {
                val c = line[i]
                if (escaped) {
                    when (c) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        else -> sb.append(c)
                    }
                    escaped = false
                } else when (c) {
                    '\\' -> escaped = true
                    '"' -> return sb.toString()
                    else -> sb.append(c)
                }
                i++
            }
            return sb.toString()
        }

        Entry(
            timestamp = field("ts")?.toLongOrNull() ?: 0L,
            runId = field("run") ?: "",
            step = field("step")?.toIntOrNull() ?: 0,
            packageName = field("pkg"),
            thought = field("thought"),
            action = field("action") ?: "",
            result = field("result") ?: "",
            screenChanged = field("changed") == "true",
            decision = field("decision") ?: "",
            risk = field("risk"),
            approval = field("approval"),
            rawModelOutput = field("raw"),
            parsedJson = field("parsed"),
            finishReason = field("finish"),
            constraintsSent = field("schema")?.toBooleanStrictOrNull()
        )
    }.getOrNull()
}
