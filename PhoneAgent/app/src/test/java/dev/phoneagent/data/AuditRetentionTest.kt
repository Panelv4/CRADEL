package dev.phoneagent.data

import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3-4 — audit retention: age window, size cap, and the conservative "only prune
 * what we can classify; never today" rules, against real temp directories.
 */
class AuditRetentionTest {

    /** Fixed clock: 2026-12-03T12:00Z (matches the session date). */
    private val nowMs = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()

    private fun tempDir(): File = Files.createTempDirectory("audit-retention").toFile()

    private fun day(offsetDays: Int): String =
        LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), ZoneOffset.UTC)
            .minusDays(offsetDays.toLong()).toString()

    private fun file(dir: File, name: String, bytes: Int = 10): File =
        File(dir, name).apply { writeBytes(ByteArray(bytes)) { 1 } }

    @Test
    fun `files older than the age window are deleted, recent ones kept`() {
        val dir = tempDir()
        file(dir, "audit-${day(20)}.jsonl") // 20 days old → prune
        file(dir, "audit-${day(15)}.jsonl") // 15 days old → prune
        file(dir, "audit-${day(3)}.jsonl")  // recent → keep
        file(dir, "audit-${day(0)}.jsonl")  // today → keep

        val deleted = AuditRetention.prune(dir, nowMs)

        assertEquals(
            setOf("audit-${day(20)}.jsonl", "audit-${day(15)}.jsonl"),
            deleted.toSet(),
        )
        val remaining = dir.listFiles()!!.map { it.name }.toSet()
        assertEquals(setOf("audit-${day(3)}.jsonl", "audit-${day(0)}.jsonl"), remaining)
    }

    @Test
    fun `age boundary is exclusive — exactly maxAgeDays old is kept`() {
        val dir = tempDir()
        file(dir, "audit-${day(14)}.jsonl") // boundary of the 14-day window
        val deleted = AuditRetention.prune(dir, nowMs)
        assertTrue("boundary file must be kept, deleted=$deleted", deleted.isEmpty())
    }

    @Test
    fun `size cap deletes oldest first and never today's file`() {
        val dir = tempDir()
        // today(10B) + three older files of 40B each = 130B total; cap 60B
        file(dir, "audit-${day(0)}.jsonl", bytes = 10)
        file(dir, "audit-${day(1)}.jsonl", bytes = 40)
        file(dir, "audit-${day(2)}.jsonl", bytes = 40)
        file(dir, "audit-${day(3)}.jsonl", bytes = 40)

        val deleted = AuditRetention.prune(dir, nowMs, maxAgeDays = 365, maxTotalBytes = 60)

        // oldest (day 3, 40B) goes first → 90B still over → day 2 → 50B ≤ 60 → stop
        assertEquals(
            listOf("audit-${day(3)}.jsonl", "audit-${day(2)}.jsonl"),
            deleted,
        )
        val remaining = dir.listFiles()!!.map { it.name }.toSet()
        assertEquals(setOf("audit-${day(0)}.jsonl", "audit-${day(1)}.jsonl"), remaining)
        assertTrue("today's file survives", File(dir, "audit-${day(0)}.jsonl").exists())
    }

    @Test
    fun `unrecognizable file names are never pruned`() {
        val dir = tempDir()
        file(dir, "not-an-audit-file.jsonl", bytes = 100)
        file(dir, "audit-notadate.jsonl", bytes = 100)
        file(dir, "notes.txt", bytes = 100)

        val deleted = AuditRetention.prune(dir, nowMs, maxAgeDays = 0, maxTotalBytes = 1)

        assertTrue("nothing classifiable → nothing deleted: $deleted", deleted.isEmpty())
        assertEquals(3, dir.listFiles()!!.size)
    }

    @Test
    fun `missing directory prunes nothing`() {
        val missing = File(tempDir(), "nope")
        assertTrue(AuditRetention.prune(missing, nowMs).isEmpty())
    }

    @Test
    fun `parseDay accepts only audit-yyyy-MM-dd jsonl names`() {
        assertEquals(LocalDate.of(2026, 12, 3), AuditRetention.parseDay("audit-2026-12-03.jsonl"))
        assertEquals(null, AuditRetention.parseDay("audit-2026-99-99.jsonl"))
        assertEquals(null, AuditRetention.parseDay("2026-12-03.jsonl"))
        assertEquals(null, AuditRetention.parseDay("audit-2026-12-03.txt"))
        assertEquals(null, AuditRetention.parseDay("random.jsonl"))
    }
}
