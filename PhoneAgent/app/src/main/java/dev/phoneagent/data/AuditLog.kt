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
        val constraintsSent: Boolean? = null,
        /** Constraint rung actually sent: prompt_only / json_schema / grammar / grammar+json_schema. */
        val rung: String? = null,
        /** Policy decision label for the executed action (allow/deny/approval:granted/…). */
        val policyDecision: String? = null,
        /** Action-relevance label vs task anchors (on_task/off_task/neutral; null = no signal). */
        val relevance: String? = null,
        /** P6: structured policy explain JSON — action/target/rule/category/decision/reason. */
        val policyExplain: String? = null,
        /** Estimated total request tokens from the context pre-flight (text+image+reply). */
        val contextContractTokens: Int? = null,
        /** True when the step reached execution (false = dry-run or refused pre-flight). */
        val executionStarted: Boolean? = null,
        /** True when a post-action observation was obtained (screen settled enough to read). */
        val settled: Boolean? = null,
        /** True when the observation proved an effect (screen/package changed). */
        val verified: Boolean? = null,
        /** Index of an earlier step that did the same action on the same screen, if any. */
        val retryOf: Int? = null,
        /** Malformed-reply retries this step consumed before a valid action appeared. */
        val attemptRetries: Int? = null,
        /** Model-request wall-clock budget for this step (ms). */
        val budgetMs: Long? = null,
        /** Per-stage latencies for this step's request (ms). */
        val latenciesMs: Map<String, Long>? = null,
        /** sha-256 prefix (16 hex) of the exact request body — never the body itself. */
        val requestHash: String? = null,
        /** Size in characters of the exact request body. */
        val requestChars: Int? = null,
        /** Exact request body, image data-URLs redacted, size-capped, never credentials. */
        val requestBodyRedacted: String? = null,
        /** P2-4: provider profile id the run executed against. */
        val providerId: String? = null,
        /** P2-4: provider kind at run time (LOCAL/CLOUD) — R4 evidence. */
        val providerKind: String? = null,
        /** P2-4: per-provider screenshot consent at run time (D7/R4 evidence). */
        val visionConsent: Boolean? = null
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

    /**
     * P3-4: enforce retention (age window + size cap) over the audit directory.
     * Safe to call on every service start; only classifiable files are ever removed.
     */
    suspend fun pruneRetention(nowMs: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            runCatching { AuditRetention.prune(dir, nowMs) }.getOrDefault(emptyList())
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

    private fun toJson(e: Entry): String = AuditJson.write(e)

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
            constraintsSent = field("schema")?.toBooleanStrictOrNull(),
            rung = field("rung"),
            policyDecision = field("policy"),
            relevance = field("relevance"),
            contextContractTokens = field("ctx_tokens")?.toIntOrNull(),
            executionStarted = field("executed")?.toBooleanStrictOrNull(),
            settled = field("settled")?.toBooleanStrictOrNull(),
            verified = field("verified")?.toBooleanStrictOrNull(),
            retryOf = field("retry_of")?.toIntOrNull(),
            attemptRetries = field("retries")?.toIntOrNull(),
            budgetMs = field("budget_ms")?.toLongOrNull(),
            requestHash = field("req_hash"),
            requestChars = field("req_chars")?.toIntOrNull(),
            requestBodyRedacted = field("request_body"),
            providerId = field("provider"),
            providerKind = field("provider_kind"),
            visionConsent = field("vision_consent")?.toBooleanStrictOrNull()
            // latencies_ms stays raw-only: the export (exportText) keeps every byte, while the
            // in-app viewer reads the scalar fields above.
        )
    }.getOrNull()
}

/**
 * Pure JSONL writer for [AuditLog.Entry] — extracted so the field contract is unit-testable
 * on the JVM without an Android Context (rule R4: every field has a test).
 */
object AuditJson {

    fun write(e: AuditLog.Entry): String = buildString {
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
        append("\"schema\":").append(e.constraintsSent?.toString() ?: "null").append(',')
        append("\"rung\":").append(q(e.rung)).append(',')
        append("\"policy\":").append(q(e.policyDecision)).append(',')
        append("\"relevance\":").append(q(e.relevance)).append(',')
        append("\"policy_explain\":").append(q(e.policyExplain)).append(',')
        append("\"ctx_tokens\":").append(num(e.contextContractTokens)).append(',')
        append("\"executed\":").append(bool(e.executionStarted)).append(',')
        append("\"settled\":").append(bool(e.settled)).append(',')
        append("\"verified\":").append(bool(e.verified)).append(',')
        append("\"retry_of\":").append(num(e.retryOf)).append(',')
        append("\"retries\":").append(num(e.attemptRetries)).append(',')
        append("\"budget_ms\":").append(num(e.budgetMs)).append(',')
        append("\"latencies_ms\":").append(latencies(e.latenciesMs)).append(',')
        append("\"req_hash\":").append(q(e.requestHash)).append(',')
        append("\"req_chars\":").append(num(e.requestChars)).append(',')
        append("\"request_body\":").append(q(e.requestBodyRedacted)).append(',')
        append("\"provider\":").append(q(e.providerId)).append(',')
        append("\"provider_kind\":").append(q(e.providerKind)).append(',')
        append("\"vision_consent\":").append(bool(e.visionConsent))
        append('}')
    }

    fun q(value: String?): String {
        if (value == null) return "null"
        // Redact before escaping: no token, JWT, Authorization header or developer key reaches disk.
        val safe = dev.phoneagent.auth.AuditRedactor.redact(value)
        val sb = StringBuilder("\"")
        for (c in safe) {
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

    private fun num(v: Long?): String = v?.toString() ?: "null"
    private fun num(v: Int?): String = v?.toString() ?: "null"
    private fun bool(v: Boolean?): String = v?.toString() ?: "null"

    private fun latencies(map: Map<String, Long>?): String {
        if (map == null) return "null"
        return map.entries.joinToString(",", "{", "}") { (k, v) -> "${q(k)}:$v" }
    }
}
