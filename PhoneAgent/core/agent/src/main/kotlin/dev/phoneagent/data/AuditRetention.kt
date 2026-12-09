package dev.phoneagent.data

import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * P3-4 — audit JSONL retention (Phase-0 open item; storage/privacy hygiene).
 *
 * Pure file-dir logic so it is unit-tested on the JVM against a temp directory.
 * Rules, in order:
 *  1. Files whose name parses as `audit-<yyyy-MM-dd>.jsonl` and are OLDER than
 *     [maxAgeDays] (relative to today, UTC) are deleted — "older than", so the
 *     window keeps today plus the last N days.
 *  2. If the total still exceeds [maxTotalBytes], the OLDEST recognizable files
 *     are deleted first until under the cap — but today's file is never deleted,
 *     and unrecognizable names are never deleted (we only prune what we can
 *     classify — R3 conservatism).
 * Returns the deleted file names (callers may log them; nothing else).
 */
object AuditRetention {
    const val MAX_AGE_DAYS: Int = 14
    const val MAX_TOTAL_BYTES: Long = 50L * 1024 * 1024

    fun prune(
        dir: File,
        nowMs: Long,
        maxAgeDays: Int = MAX_AGE_DAYS,
        maxTotalBytes: Long = MAX_TOTAL_BYTES,
    ): List<String> {
        if (!dir.isDirectory) return emptyList()
        val files = dir.listFiles { f -> f.name.endsWith(".jsonl") }
            ?.sortedBy { it.name }
            ?: return emptyList()
        val today = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
        val cutoff = today.minusDays(maxAgeDays.toLong())
        val deleted = ArrayList<String>()
        val survivors = ArrayList<File>()

        for (file in files) {
            val day = parseDay(file.name)
            if (day != null && day.isBefore(cutoff)) {
                if (file.delete()) deleted += file.name else survivors += file
            } else {
                survivors += file
            }
        }

        var total = survivors.sumOf { it.length() }
        for (file in survivors) {
            if (total <= maxTotalBytes) break
            val day = parseDay(file.name) ?: continue
            if (day == today) continue
            val length = file.length()
            if (file.delete()) {
                deleted += file.name
                total -= length
            }
        }
        return deleted
    }

    /** `audit-2026-12-03.jsonl` → 2026-12-03; anything else → null (never pruned). */
    fun parseDay(fileName: String): LocalDate? {
        if (!fileName.startsWith("audit-") || !fileName.endsWith(".jsonl")) return null
        return try {
            LocalDate.parse(fileName.removePrefix("audit-").removeSuffix(".jsonl"))
        } catch (e: Exception) {
            null
        }
    }
}
