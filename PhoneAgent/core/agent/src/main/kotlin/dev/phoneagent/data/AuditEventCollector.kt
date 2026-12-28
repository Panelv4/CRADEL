package dev.phoneagent.data

import dev.phoneagent.auth.AuditRedactor
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class AuditSource {
    LOCAL_DETERMINISTIC,
    BYOK_REMOTE,
    USER_VOICE,
    USER_TOUCH,
}

@Serializable
enum class AuditApprovalState {
    AUTO_ALLOWED,
    BLOCKED_POLICY,
    USER_APPROVED,
    USER_DENIED,
}

@Serializable
enum class AuditExecutionStatus {
    SUCCESS,
    FAILED,
    TIMEOUT,
}

/**
 * Immutable, tamper-evident audit event persisted as append-only NDJSON.
 *
 * [sanitizedArgs] is always passed through [AuditRedactor.redact] before serialization
 * and hashing so secrets never reach disk.
 */
@Serializable
data class AuditEvent(
    val eventId: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val elapsedRealtimeNanos: Long = System.nanoTime(),
    val traceId: String,
    val source: AuditSource,
    val actionType: String,
    val sanitizedArgs: String = "{}",
    val approvalState: AuditApprovalState,
    val executionStatus: AuditExecutionStatus,
    val latencyMs: Long = 0L,
    val prevHash: String = AuditHasher.GENESIS_HASH,
    val entryHash: String = "",
)

data class IntegrityReport(
    val valid: Boolean,
    val checkedCount: Int,
    val firstBrokenIndex: Int? = null,
    val firstBrokenEventId: String? = null,
    val reason: String? = null,
)

data class AuditDiagnostics(
    val droppedCount: Long,
    val writeFailureCount: Long,
    val enqueuedCount: Long,
    val writtenCount: Long,
)

@Serializable
data class AuditCheckpoint(
    val checkpointHash: String,
    val prunedCount: Long,
    val updatedAtMs: Long,
)

object AuditHasher {
    const val GENESIS_HASH: String = "0000000000000000000000000000000000000000000000000000000000000000"

    fun canonicalPayload(event: AuditEvent): String = buildString {
        append(event.eventId).append('|')
        append(event.timestampMs).append('|')
        append(event.elapsedRealtimeNanos).append('|')
        append(event.traceId).append('|')
        append(event.source.name).append('|')
        append(event.actionType).append('|')
        append(event.sanitizedArgs).append('|')
        append(event.approvalState.name).append('|')
        append(event.executionStatus.name).append('|')
        append(event.latencyMs)
    }

    fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun computeEntryHash(prevHash: String, event: AuditEvent): String =
        sha256(prevHash + "|" + canonicalPayload(event))
}

/**
 * Local-first, non-blocking audit log collector backed by a bounded [Channel]
 * and append-only NDJSON storage in [auditDir] (e.g. `filesDir/audit/` on Android).
 *
 * Strict local-only guarantee: zero network calls, zero telemetry uploads.
 */
class AuditLogger(
    private val auditDir: File,
    capacity: Int = DEFAULT_CAPACITY,
    private val maxAgeDays: Int = DEFAULT_MAX_AGE_DAYS,
    private val maxEvents: Int = DEFAULT_MAX_EVENTS,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private sealed interface Message {
        data class Record(val event: AuditEvent) : Message
        data class Flush(val ack: CompletableDeferred<Unit>) : Message
    }

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val eventsFile = File(auditDir, EVENTS_FILE_NAME)
    private val checkpointFile = File(auditDir, CHECKPOINT_FILE_NAME)
    private val fileLock = Any()

    private val channel: Channel<Message> = Channel(
        capacity = capacity.coerceAtLeast(1),
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { msg ->
            if (msg is Message.Record) droppedCount.incrementAndGet()
        },
    )

    private val droppedCount = AtomicLong(0)
    private val writeFailureCount = AtomicLong(0)
    private val enqueuedCount = AtomicLong(0)
    private val writtenCount = AtomicLong(0)
    private val closed = AtomicBoolean(false)

    private var lastHash: String = AuditHasher.GENESIS_HASH
    private val consumerJob: Job

    init {
        if (!auditDir.exists()) auditDir.mkdirs()
        lastHash = loadLastHashLocked()
        consumerJob = scope.launch(Dispatchers.IO) { runConsumer() }
    }

    /**
     * Thread-safe, non-blocking enqueue. Never blocks the caller or Accessibility loop.
     * Returns true if accepted into the bounded channel, false if closed or rejected.
     */
    fun record(event: AuditEvent): Boolean {
        if (closed.get()) {
            droppedCount.incrementAndGet()
            return false
        }
        val result = channel.trySend(Message.Record(event))
        if (result.isSuccess) {
            enqueuedCount.incrementAndGet()
            return true
        }
        droppedCount.incrementAndGet()
        return false
    }

    fun diagnostics(): AuditDiagnostics = AuditDiagnostics(
        droppedCount = droppedCount.get(),
        writeFailureCount = writeFailureCount.get(),
        enqueuedCount = enqueuedCount.get(),
        writtenCount = writtenCount.get(),
    )

    suspend fun flush() {
        if (closed.get()) return
        val ack = CompletableDeferred<Unit>()
        channel.send(Message.Flush(ack))
        ack.await()
    }

    suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        channel.close()
        consumerJob.join()
    }

    fun queryByTraceId(traceId: String): List<AuditEvent> =
        readAllEvents().filter { it.traceId == traceId }

    fun queryRecent(limit: Int): List<AuditEvent> {
        if (limit <= 0) return emptyList()
        return readAllEvents().takeLast(limit)
    }

    fun exportJsonLines(): String = synchronized(fileLock) {
        if (!eventsFile.exists()) "" else runCatching { eventsFile.readText() }.getOrDefault("")
    }

    fun readCheckpoint(): AuditCheckpoint? = synchronized(fileLock) {
        if (!checkpointFile.exists()) return null
        runCatching { json.decodeFromString<AuditCheckpoint>(checkpointFile.readText()) }.getOrNull()
    }

    fun verifyIntegrity(): IntegrityReport = synchronized(fileLock) {
        val lines = if (eventsFile.exists()) {
            runCatching { eventsFile.readLines().filter { it.isNotBlank() } }.getOrElse {
                return IntegrityReport(
                    valid = false,
                    checkedCount = 0,
                    firstBrokenIndex = 0,
                    reason = "Failed to read audit file: ${it.message}",
                )
            }
        } else {
            emptyList()
        }

        var expectedPrevHash = readCheckpoint()?.checkpointHash ?: AuditHasher.GENESIS_HASH
        lines.forEachIndexed { index, line ->
            val event = runCatching { json.decodeFromString<AuditEvent>(line) }.getOrElse {
                return IntegrityReport(
                    valid = false,
                    checkedCount = index,
                    firstBrokenIndex = index,
                    reason = "Corrupt JSON at line $index",
                )
            }
            if (event.prevHash != expectedPrevHash) {
                return IntegrityReport(
                    valid = false,
                    checkedCount = index,
                    firstBrokenIndex = index,
                    firstBrokenEventId = event.eventId,
                    reason = "prevHash mismatch at index $index",
                )
            }
            val recomputed = AuditHasher.computeEntryHash(event.prevHash, event)
            if (event.entryHash != recomputed) {
                return IntegrityReport(
                    valid = false,
                    checkedCount = index,
                    firstBrokenIndex = index,
                    firstBrokenEventId = event.eventId,
                    reason = "entryHash mismatch at index $index",
                )
            }
            expectedPrevHash = event.entryHash
        }
        IntegrityReport(valid = true, checkedCount = lines.size)
    }

    /**
     * Prunes entries older than [maxAgeDays] or exceeding [maxEvents] while storing
     * the last pruned entry's hash in [checkpointFile] so integrity verification
     * continues smoothly across the surviving suffix.
     */
    fun pruneRetention(nowMs: Long = System.currentTimeMillis()): Int = synchronized(fileLock) {
        val all = readAllEventsLocked()
        if (all.isEmpty()) return 0

        val cutoffMs = nowMs - maxAgeDays.toLong() * MS_PER_DAY
        val keptByAge = all.filter { it.timestampMs >= cutoffMs }
        val kept = if (keptByAge.size > maxEvents) {
            keptByAge.takeLast(maxEvents)
        } else {
            keptByAge
        }
        val prunedCount = all.size - kept.size
        if (prunedCount <= 0) return 0

        val lastPrunedHash = all[prunedCount - 1].entryHash
        val existingCheckpoint = readCheckpointLocked()
        val updatedCheckpoint = AuditCheckpoint(
            checkpointHash = lastPrunedHash,
            prunedCount = (existingCheckpoint?.prunedCount ?: 0L) + prunedCount,
            updatedAtMs = nowMs,
        )
        checkpointFile.writeText(json.encodeToString(updatedCheckpoint))

        val payload = kept.joinToString("\n") { json.encodeToString(it) }
        eventsFile.writeText(if (payload.isEmpty()) "" else payload + "\n")
        lastHash = kept.lastOrNull()?.entryHash ?: lastPrunedHash
        prunedCount
    }

    private suspend fun runConsumer() {
        val batch = ArrayList<AuditEvent>(batchSize)
        for (msg in channel) {
            when (msg) {
                is Message.Record -> {
                    batch.add(msg.event)
                    if (batch.size >= batchSize) {
                        writeBatch(batch)
                        batch.clear()
                    }
                }
                is Message.Flush -> {
                    if (batch.isNotEmpty()) {
                        writeBatch(batch)
                        batch.clear()
                    }
                    msg.ack.complete(Unit)
                }
            }
        }
        if (batch.isNotEmpty()) {
            writeBatch(batch)
            batch.clear()
        }
    }

    private fun writeBatch(batch: List<AuditEvent>) {
        if (batch.isEmpty()) return
        runCatching {
            synchronized(fileLock) {
                if (!auditDir.exists()) auditDir.mkdirs()
                val sb = StringBuilder()
                for (raw in batch) {
                    val sanitized = raw.copy(
                        sanitizedArgs = AuditRedactor.redact(raw.sanitizedArgs),
                        prevHash = lastHash,
                    )
                    val hashed = sanitized.copy(
                        entryHash = AuditHasher.computeEntryHash(lastHash, sanitized),
                    )
                    lastHash = hashed.entryHash
                    sb.append(json.encodeToString(hashed)).append('\n')
                }
                eventsFile.appendText(sb.toString())
                writtenCount.addAndGet(batch.size.toLong())
            }
        }.onFailure {
            writeFailureCount.incrementAndGet()
        }
    }

    private fun readAllEvents(): List<AuditEvent> = synchronized(fileLock) {
        readAllEventsLocked()
    }

    private fun readAllEventsLocked(): List<AuditEvent> {
        if (!eventsFile.exists()) return emptyList()
        return runCatching {
            eventsFile.readLines()
                .filter { it.isNotBlank() }
                .mapNotNull { line -> runCatching { json.decodeFromString<AuditEvent>(line) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    private fun readCheckpointLocked(): AuditCheckpoint? {
        if (!checkpointFile.exists()) return null
        return runCatching { json.decodeFromString<AuditCheckpoint>(checkpointFile.readText()) }.getOrNull()
    }

    private fun loadLastHashLocked(): String {
        val last = readAllEventsLocked().lastOrNull()
        if (last != null && last.entryHash.isNotBlank()) return last.entryHash
        return readCheckpointLocked()?.checkpointHash ?: AuditHasher.GENESIS_HASH
    }

    companion object {
        const val EVENTS_FILE_NAME = "audit-events.ndjson"
        const val CHECKPOINT_FILE_NAME = "audit-checkpoint.json"
        const val DEFAULT_CAPACITY = 1024
        const val DEFAULT_MAX_AGE_DAYS = 7
        const val DEFAULT_MAX_EVENTS = 10_000
        const val DEFAULT_BATCH_SIZE = 32
        private const val MS_PER_DAY = 24L * 60L * 60L * 1000L
    }
}
