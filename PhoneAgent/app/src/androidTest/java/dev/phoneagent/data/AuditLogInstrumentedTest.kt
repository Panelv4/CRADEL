package dev.phoneagent.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P9-1 / R9 — audit JSONL on a REAL filesystem (append → read → export → retention).
 * The JVM suite covers the JSON codec; this proves the Android file plumbing that
 * the codec alone cannot.
 */
@RunWith(AndroidJUnit4::class)
class AuditLogInstrumentedTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun entry(runId: String, step: Int = 1, timestampMs: Long = 1_700_000_000_000 + step) =
        AuditLog.Entry(
        timestamp = timestampMs,
        runId = runId,
        step = step,
        packageName = "com.android.settings",
        thought = "open wifi",
        action = "tap_node",
        result = "clicked",
        screenChanged = true,
        decision = "allow",
        risk = null,
        approval = null,
    )

    // JUnit requires @Before/@After methods to be void. The expression-body form
    // (`= runBlocking { ... }`) leaks clear()'s non-Unit return type into the method
    // signature, which invalidated the whole class ("Method wipe() should be void")
    // the first time this suite ever actually ran on the emulator.
    @Before
    fun wipe() {
        runBlocking { AuditLog(context).clear() }
    }

    @After
    fun cleanup() {
        runBlocking { AuditLog(context).clear() }
    }

    @Test
    fun appendThenReadBackTheExactEntry() = runBlocking {
        val log = AuditLog(context)
        log.append(entry("it-run-1", step = 1))

        val all = log.readAll()
        assertEquals(1, all.size)
        val read = all.first()
        assertEquals("it-run-1", read.runId)
        assertEquals("tap_node", read.action)
        assertEquals("allow", read.decision)
        assertTrue("bytes landed on disk", log.totalBytes() > 0)
    }

    @Test
    fun exportTextCarriesEveryLineAndIsPlainText() = runBlocking {
        val log = AuditLog(context)
        log.append(entry("it-run-a", step = 1))
        log.append(entry("it-run-b", step = 2))

        val exported = log.exportText()
        assertTrue(exported.contains("it-run-a"))
        assertTrue(exported.contains("it-run-b"))
        // JSONL, not a binary blob: one JSON object per line
        val lines = exported.trim().lines().filter { it.isNotBlank() }
        assertEquals(2, lines.size)
        assertTrue(lines.all { it.startsWith("{") && it.endsWith("}") })
    }

    @Test
    fun retentionPruneKeepsTodaysFile() = runBlocking {
        val log = AuditLog(context)
        // The "keep" entry must really be from TODAY: audit files are named from the
        // entry's own timestamp, and retention correctly deletes files whose entries
        // are years old (the previous fixed 2023 timestamp was legitimately pruned —
        // the app was right, the test premise was wrong).
        log.append(entry("it-run-keep", step = 1, timestampMs = System.currentTimeMillis()))

        val deleted = log.pruneRetention(nowMs = System.currentTimeMillis())
        assertTrue("today's file is never age-pruned: $deleted", deleted.isEmpty())
        assertEquals(1, log.readAll().size)
    }
}
