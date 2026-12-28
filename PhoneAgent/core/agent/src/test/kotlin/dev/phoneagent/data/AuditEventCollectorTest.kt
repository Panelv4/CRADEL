package dev.phoneagent.data

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AuditEventCollectorTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("cradel-audit-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun sampleEvent(
        traceId: String = "trace-1",
        actionType: String = "OPEN_APP",
        sanitizedArgs: String = """{"pkg":"com.example"}""",
        approvalState: AuditApprovalState = AuditApprovalState.AUTO_ALLOWED,
        executionStatus: AuditExecutionStatus = AuditExecutionStatus.SUCCESS,
        timestampMs: Long = System.currentTimeMillis(),
    ) = AuditEvent(
        traceId = traceId,
        source = AuditSource.LOCAL_DETERMINISTIC,
        actionType = actionType,
        sanitizedArgs = sanitizedArgs,
        approvalState = approvalState,
        executionStatus = executionStatus,
        latencyMs = 12L,
        timestampMs = timestampMs,
    )

    @Test
    fun `hash chain links events and detects tampering`() = runBlocking {
        val logger = AuditLogger(auditDir = tempDir, batchSize = 2)
        repeat(4) { i ->
            assertTrue(logger.record(sampleEvent(traceId = "t-$i", actionType = "ACTION_$i")))
        }
        logger.flush()

        val events = logger.queryRecent(10)
        assertEquals(4, events.size)
        assertEquals(AuditHasher.GENESIS_HASH, events[0].prevHash)
        for (i in 1 until events.size) {
            assertEquals(events[i - 1].entryHash, events[i].prevHash)
            assertNotEquals("", events[i].entryHash)
        }

        val okReport = logger.verifyIntegrity()
        assertTrue(okReport.valid)
        assertEquals(4, okReport.checkedCount)
        assertNull(okReport.firstBrokenIndex)

        // Tamper with the second line on disk
        val eventsFile = File(tempDir, AuditLogger.EVENTS_FILE_NAME)
        val lines = eventsFile.readLines().toMutableList()
        lines[1] = lines[1].replace("ACTION_1", "ACTION_TAMPERED")
        eventsFile.writeText(lines.joinToString("\n") + "\n")

        val brokenReport = logger.verifyIntegrity()
        assertFalse(brokenReport.valid)
        assertEquals(1, brokenReport.firstBrokenIndex)
        assertEquals(events[1].eventId, brokenReport.firstBrokenEventId)

        logger.close()
    }

    @Test
    fun `redacts apiKey token password and authorization before writing`() = runBlocking {
        val logger = AuditLogger(auditDir = tempDir)
        val rawArgs = """{"apiKey":"sk-1234567890abcdef","token":"tok_secret","password":"pw!","authorization":"Bearer abc.def.ghi","ok":"yes"}"""
        logger.record(sampleEvent(sanitizedArgs = rawArgs))
        logger.flush()

        val exported = logger.exportJsonLines()
        assertFalse(exported.contains("sk-1234567890abcdef"))
        assertFalse(exported.contains("tok_secret"))
        assertFalse(exported.contains("pw!"))
        assertFalse(exported.contains("abc.def.ghi"))
        assertTrue(exported.contains("[redacted]"))
        assertTrue(exported.contains("yes"))

        logger.close()
    }

    @Test
    fun `non-blocking concurrent writes preserve integrity and diagnostics`() = runBlocking {
        val logger = AuditLogger(auditDir = tempDir, capacity = 512, batchSize = 16)
        val threads = 8
        val perThread = 50
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)

        repeat(threads) { t ->
            pool.submit {
                try {
                    repeat(perThread) { i ->
                        logger.record(sampleEvent(traceId = "t-$t", actionType = "OP_$i"))
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await()
        pool.shutdown()
        logger.flush()

        val diag = logger.diagnostics()
        assertEquals(threads * perThread.toLong(), diag.enqueuedCount)
        assertEquals(0L, diag.writeFailureCount)
        assertEquals(diag.writtenCount, logger.queryRecent(1000).size.toLong())
        assertTrue(logger.verifyIntegrity().valid)

        logger.close()
    }

    @Test
    fun `retention pruning removes old events and keeps checkpoint hash valid`() = runBlocking {
        val now = 1_700_000_000_000L
        val tenDaysAgo = now - 10L * 24L * 60L * 60L * 1000L
        val logger = AuditLogger(auditDir = tempDir, maxAgeDays = 7, maxEvents = 100)

        logger.record(sampleEvent(traceId = "old-1", timestampMs = tenDaysAgo))
        logger.record(sampleEvent(traceId = "old-2", timestampMs = tenDaysAgo + 1000))
        logger.record(sampleEvent(traceId = "new-1", timestampMs = now - 1000))
        logger.record(sampleEvent(traceId = "new-2", timestampMs = now))
        logger.flush()

        val pruned = logger.pruneRetention(nowMs = now)
        assertEquals(2, pruned)

        val checkpoint = logger.readCheckpoint()
        assertNotNull(checkpoint)
        assertEquals(2L, checkpoint!!.prunedCount)

        val remaining = logger.queryRecent(10)
        assertEquals(listOf("new-1", "new-2"), remaining.map { it.traceId })
        assertTrue(logger.verifyIntegrity().valid)

        logger.close()
    }

    @Test
    fun `queryByTraceId and queryRecent return matching slices`() = runBlocking {
        val logger = AuditLogger(auditDir = tempDir)
        logger.record(sampleEvent(traceId = "alpha", actionType = "A1"))
        logger.record(sampleEvent(traceId = "beta", actionType = "B1"))
        logger.record(sampleEvent(traceId = "alpha", actionType = "A2"))
        logger.flush()

        val alpha = logger.queryByTraceId("alpha")
        assertEquals(listOf("A1", "A2"), alpha.map { it.actionType })

        val recent = logger.queryRecent(2)
        assertEquals(listOf("B1", "A2"), recent.map { it.actionType })

        logger.close()
    }
}
