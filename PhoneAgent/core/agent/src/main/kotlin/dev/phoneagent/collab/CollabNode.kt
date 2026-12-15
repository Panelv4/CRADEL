package dev.phoneagent.collab

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One device's collaboration agent: pairing, encrypted v1 messaging,
 * persistent tasks, and local execution through [LocalTaskExecutor].
 *
 * Neither side is subordinate. Accepting a propose starts work on **this**
 * device via the local executor (policy / STOP / approvals still apply).
 */
class CollabNode(
    val pairing: PairingStore,
    val tasks: TaskStore,
    val prefs: CollabPrefsStore,
    val executor: LocalTaskExecutor,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val stopRequested: () -> Boolean = { false },
    private val idGenerator: () -> String = { "task-" + UUID.randomUUID().toString().take(12) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val mutex = Mutex()
    private var transport: CollabTransport? = null
    private var link: EncryptedLink? = null
    private var session: CollabSession? = null
    var peer: PairedPeer? = null
        private set
    private val cancelled = mutableSetOf<String>()
    private val runningJobs = mutableMapOf<String, Job>()
    private var server: CollabServerSocket? = null
    private var listenThread: Thread? = null
    private val listening = AtomicBoolean(false)
    @Volatile var lastError: String? = null
        private set
    @Volatile var displayedPin: String? = null
        private set
    private val listeners = mutableListOf<(CollabEvent) -> Unit>()

    fun identity(): DeviceIdentity = pairing.identity()

    fun isConnected(): Boolean = session != null && (transport?.isOpen == true)

    fun sessionOrNull(): CollabSession? = session

    fun onEvent(listener: (CollabEvent) -> Unit) {
        listeners += listener
    }

    fun awareness(): AwarenessSnapshot {
        val running = tasks.all().firstOrNull { it.status == TaskStatus.RUNNING }
        return AwarenessSnapshot(
            deviceId = identity().deviceId,
            displayName = identity().displayName,
            connectedPeerId = peer?.deviceId,
            busy = running != null,
            runningTaskId = running?.id,
            proactive = prefs.load().proactive,
        )
    }

    suspend fun acceptPairing(transport: CollabTransport, pin: String) {
        val result = PairingHandshake.listen(transport, pairing, pin, nowMs())
        attach(transport, result)
    }

    suspend fun initiatePairing(transport: CollabTransport, pin: String) {
        val result = PairingHandshake.join(transport, pairing, pin, nowMs())
        attach(transport, result)
    }

    suspend fun acceptIncoming(transport: CollabTransport, pin: String?) {
        val result = PairingHandshake.acceptIncoming(transport, pairing, pin, nowMs())
        attach(transport, result)
    }

    suspend fun reconnectAsJoiner(transport: CollabTransport) {
        val result = PairingHandshake.reconnect(transport, pairing, asJoiner = true)
        attach(transport, result)
        replayOutbox()
    }

    private suspend fun attach(transport: CollabTransport, result: PairingHandshake.Result) {
        mutex.withLock {
            closeLinkLocked()
            this.transport = transport
            this.link = EncryptedLink(transport, result.sessionKey)
            this.peer = result.peer
            val me = pairing.identity()
            val s = CollabSession(
                myId = me.deviceId,
                peerId = result.peer.deviceId,
                nowMs = nowMs,
            )
            tasks.seenIds().forEach { s.rememberId(it) }
            for (task in tasks.all()) {
                val state = task.status.toLedgerState() ?: continue
                s.ledger().seedDelegation(
                    DelegationLedger.Delegation(
                        id = task.id,
                        task = task.title,
                        state = state,
                        updatedAtMs = task.updatedAtMs,
                        history = task.history.map { it.status.name },
                    ),
                )
            }
            tasks.seedReviews().forEach { s.ledger().seedReview(it) }
            this.session = s
            s.sendHello()
        }
        flush()
        emit(CollabEvent.Connected(result.peer))
    }

    suspend fun propose(taskText: String, jointId: String? = null): CoordinatedTask {
        val s = session ?: error("not connected")
        val text = SharedContextSanitizer.sanitize(taskText)
        val me = identity().deviceId
        val peerId = s.peerId
        val id = idGenerator()
        val now = nowMs()
        val task = CoordinatedTask(
            id = id,
            originDeviceId = me,
            assigneeDeviceId = peerId,
            title = text,
            status = TaskStatus.CREATED,
            history = listOf(TaskEvent(now, TaskStatus.CREATED, "created")),
            evidence = emptyList(),
            verification = null,
            createdAtMs = now,
            updatedAtMs = now,
            jointId = jointId,
        )
        tasks.upsert(task)
        val sent = s.sendPropose(id, text)
        if (sent is SendResult.Denied) error("propose denied: ${sent.code}")
        val proposed = task.advance(TaskStatus.PROPOSED, "proposed to $peerId")
        tasks.upsert(proposed)
        flush()
        emit(CollabEvent.TaskChanged(proposed))
        return proposed
    }

    /**
     * Origin runs [localTask] here and asks the peer to run [remoteTask].
     * Completion of both is required before the joint unit is verified.
     */
    suspend fun proposeJoint(remoteTask: String, localTask: String): Pair<CoordinatedTask, CoordinatedTask> {
        val jointId = "joint-" + UUID.randomUUID().toString().take(8)
        val remote = propose(remoteTask, jointId)
        val now = nowMs()
        val local = CoordinatedTask(
            id = idGenerator(),
            originDeviceId = identity().deviceId,
            assigneeDeviceId = identity().deviceId,
            title = SharedContextSanitizer.sanitize(localTask),
            status = TaskStatus.ACCEPTED,
            history = listOf(TaskEvent(now, TaskStatus.ACCEPTED, "local leg of $jointId")),
            evidence = emptyList(),
            verification = null,
            createdAtMs = now,
            updatedAtMs = now,
            jointId = jointId,
        )
        tasks.upsert(local)
        startLocal(local.id)
        return remote to local
    }

    suspend fun accept(taskId: String) {
        val s = session ?: error("not connected")
        val task = tasks.get(taskId) ?: error("unknown task")
        if (task.assigneeDeviceId != identity().deviceId) error("not the assignee")
        val sent = s.sendAccept(taskId, null)
        if (sent is SendResult.Denied) error("accept denied: ${sent.code}")
        val next = task.advance(TaskStatus.ACCEPTED, "accepted")
        tasks.upsert(next)
        flush()
        emit(CollabEvent.TaskChanged(next))
        startLocal(taskId)
    }

    suspend fun decline(taskId: String, reason: String) {
        val s = session ?: error("not connected")
        val task = tasks.get(taskId) ?: return
        s.sendDecline(taskId, null, SharedContextSanitizer.sanitize(reason))
        val next = task.advance(TaskStatus.REJECTED, reason)
        tasks.upsert(next)
        flush()
        emit(CollabEvent.TaskChanged(next))
    }

    suspend fun cancel(taskId: String, reason: String = "cancelled") {
        cancelled.add(taskId)
        runningJobs[taskId]?.cancel()
        val task = tasks.get(taskId) ?: return
        session?.let {
            if (task.status in setOf(TaskStatus.PROPOSED, TaskStatus.ACCEPTED, TaskStatus.RUNNING, TaskStatus.BLOCKED, TaskStatus.NEEDS_APPROVAL)) {
                val sent = it.sendCancel(taskId, null, SharedContextSanitizer.sanitize(reason))
                if (sent is SendResult.Denied) {
                    // Already terminal on the ledger — still mark local.
                }
            }
        }
        val next = task.advance(TaskStatus.CANCELLED, reason)
        tasks.upsert(next)
        flush()
        emit(CollabEvent.TaskChanged(next))
    }

    suspend fun decideReview(reviewId: String, approve: Boolean, note: String = "") {
        val s = session ?: error("not connected")
        val decision = if (approve) "approve" else "reject"
        s.sendReviewDecision(reviewId, decision, null, SharedContextSanitizer.sanitize(note))
        val review = DelegationLedger.Review(
            id = reviewId,
            subject = note,
            state = if (approve) ReviewState.APPROVED else ReviewState.REJECTED,
            updatedAtMs = nowMs(),
        )
        tasks.putReview(review)
        val related = tasks.all().firstOrNull { it.reviewId == reviewId }
        if (related != null && approve && related.status == TaskStatus.REVIEW) {
            val completed = related.copy(
                status = TaskStatus.COMPLETED,
                verification = "review approved",
                updatedAtMs = nowMs(),
                history = related.history + TaskEvent(nowMs(), TaskStatus.COMPLETED, "review approved"),
            )
            tasks.upsert(completed)
            emit(CollabEvent.TaskChanged(completed))
        }
        flush()
    }

    fun revokePeer(deviceId: String) {
        pairing.revoke(deviceId)
        val open = tasks.open().filter {
            it.originDeviceId == deviceId || it.assigneeDeviceId == deviceId
        }
        for (t in open) {
            cancelled.add(t.id)
            runningJobs[t.id]?.cancel()
            tasks.upsert(t.advance(TaskStatus.CANCELLED, "peer revoked"))
        }
        if (peer?.deviceId == deviceId) {
            closeLinkLockedUnsafe()
        }
        emit(CollabEvent.Unpaired(deviceId))
    }

    /**
     * Non-blocking pump. Returns true if one inbound frame was handled.
     * Tests call this in a loop; production runs [startPump].
     */
    suspend fun tryPump(): Boolean = mutex.withLock {
        val t = transport ?: return@withLock false
        val packet = t.incoming().tryReceive().getOrNull() ?: return@withLock false
        val l = link ?: return@withLock false
        val plain = try {
            l.decode(packet)
        } catch (e: Exception) {
            lastError = e.message
            return@withLock true
        }
        handlePlain(plain)
        flushLocked()
        true
    }

    suspend fun pumpUntilIdle(max: Int = 32) {
        repeat(max) { if (!tryPump()) return }
    }

    fun startPump() {
        scope.launch {
            while (isConnected()) {
                try {
                    val l = link ?: break
                    val plain = l.pumpOnce() ?: break
                    mutex.withLock {
                        handlePlain(plain)
                        flushLocked()
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    fun listeningPort(): Int? = server?.localPort

    fun startListening(port: Int, pin: String) {
        stopListening()
        displayedPin = pin
        val ss = CollabServerSocket(port)
        server = ss
        listening.set(true)
        listenThread = Thread(
            {
                try {
                    while (listening.get() && !ss.isClosed()) {
                        val incoming = try {
                            ss.accept()
                        } catch (_: Exception) {
                            break
                        }
                        scope.launch {
                            try {
                                acceptIncoming(incoming, displayedPin)
                                startPump()
                            } catch (e: Exception) {
                                lastError = e.message
                                incoming.close()
                            }
                        }
                    }
                } catch (e: Exception) {
                    lastError = e.message
                }
            },
            "collab-listen",
        ).apply {
            isDaemon = true
            start()
        }
    }

    fun stopListening() {
        listening.set(false)
        displayedPin = null
        server?.close()
        server = null
        listenThread = null
    }

    suspend fun connect(host: String, port: Int, pin: String) {
        val t = TcpCollabTransport.connect(host, port)
        try {
            initiatePairing(t, pin)
            startPump()
        } catch (e: Exception) {
            t.close()
            throw e
        }
    }

    suspend fun reconnect(host: String, port: Int) {
        val t = TcpCollabTransport.connect(host, port)
        try {
            reconnectAsJoiner(t)
            startPump()
        } catch (e: Exception) {
            t.close()
            throw e
        }
    }

    fun disconnect() {
        closeLinkLockedUnsafe()
        emit(CollabEvent.Disconnected)
    }

    suspend fun flush() = mutex.withLock { flushLocked() }

    private suspend fun flushLocked() {
        val s = session ?: return
        val l = link ?: return
        val pending = s.drainOutbound()
        for (raw in pending) {
            tasks.enqueueOutbox(raw)
        }
        val queued = tasks.drainOutbox()
        val failed = mutableListOf<String>()
        for (raw in queued) {
            try {
                l.sendPlain(raw)
            } catch (_: Exception) {
                failed += raw
            }
        }
        for (raw in failed) tasks.enqueueOutbox(raw)
        if (failed.isNotEmpty()) {
            lastError = "flush failed; ${failed.size} held in outbox"
        }
    }

    private suspend fun replayOutbox() {
        flush()
    }

    private suspend fun wire(block: (CollabSession) -> Unit) {
        mutex.withLock {
            session?.let(block)
            flushLocked()
        }
    }

    private suspend fun handlePlain(plain: String) {
        val s = session ?: return
        val result = s.receive(plain)
        if (!result.accepted) {
            result.message?.id?.let { tasks.markSeen(it) }
            return
        }
        val msg = result.message ?: return
        tasks.markSeen(msg.id)
        when (msg.kind) {
            MessageKind.PROPOSE -> onPropose(msg)
            MessageKind.ACCEPT -> onPeerAccept(msg)
            MessageKind.DECLINE -> onPeerDecline(msg)
            MessageKind.EVIDENCE -> onEvidence(msg)
            MessageKind.COMPLETE -> onComplete(msg)
            MessageKind.CANCEL -> onCancel(msg)
            MessageKind.REVIEW_REQUEST -> onReviewRequest(msg)
            MessageKind.REVIEW_DECISION -> onReviewDecision(msg)
            MessageKind.ERROR -> onError(msg)
            MessageKind.STATUS,
            MessageKind.HELLO,
            MessageKind.HELLO_ACK,
            -> Unit
        }
    }

    private fun onPropose(msg: AgentMessage) {
        val id = msg.delegationId ?: return
        val now = nowMs()
        val task = CoordinatedTask(
            id = id,
            originDeviceId = msg.from,
            assigneeDeviceId = identity().deviceId,
            title = SharedContextSanitizer.sanitize(msg.payload["task"] ?: ""),
            status = TaskStatus.PROPOSED,
            history = listOf(TaskEvent(now, TaskStatus.PROPOSED, "received")),
            evidence = emptyList(),
            verification = null,
            createdAtMs = now,
            updatedAtMs = now,
        )
        tasks.upsert(task)
        emit(CollabEvent.IncomingPropose(task))
        if (prefs.load().autoAccept) {
            scope.launch {
                try {
                    accept(id)
                } catch (e: Exception) {
                    lastError = e.message
                }
            }
        }
    }

    private fun onPeerAccept(msg: AgentMessage) {
        val id = msg.delegationId ?: return
        val task = tasks.get(id) ?: return
        val next = task.advance(TaskStatus.ACCEPTED, "peer accepted")
        tasks.upsert(next)
        emit(CollabEvent.TaskChanged(next))
    }

    private fun onPeerDecline(msg: AgentMessage) {
        val id = msg.delegationId ?: return
        val task = tasks.get(id) ?: return
        val next = task.advance(TaskStatus.REJECTED, msg.payload["reason"] ?: "declined")
        tasks.upsert(next)
        emit(CollabEvent.TaskChanged(next))
    }

    private fun onEvidence(msg: AgentMessage) {
        val id = msg.delegationId ?: return
        val task = tasks.get(id) ?: return
        val summary = SharedContextSanitizer.sanitize(msg.payload["summary"] ?: "")
        val next = task.copy(
            evidence = task.evidence + summary,
            updatedAtMs = nowMs(),
            history = task.history + TaskEvent(nowMs(), task.status, "evidence"),
        )
        tasks.upsert(next)
        emit(CollabEvent.TaskChanged(next))
    }

    private fun onComplete(msg: AgentMessage) {
        val id = msg.delegationId ?: return
        val task = tasks.get(id) ?: return
        val outcome = SharedContextSanitizer.sanitize(msg.payload["outcome"] ?: "")
        val next = task.copy(
            status = TaskStatus.COMPLETED,
            verification = outcome,
            updatedAtMs = nowMs(),
            history = task.history + TaskEvent(nowMs(), TaskStatus.COMPLETED, "completed"),
        )
        tasks.upsert(next)
        emit(CollabEvent.TaskChanged(next))
        maybeCompleteJoint(next)
    }

    private fun onCancel(msg: AgentMessage) {
        val id = msg.delegationId ?: return
        cancelled.add(id)
        runningJobs[id]?.cancel()
        val task = tasks.get(id) ?: return
        val next = task.advance(TaskStatus.CANCELLED, msg.payload["reason"] ?: "peer cancel")
        tasks.upsert(next)
        emit(CollabEvent.TaskChanged(next))
    }

    private fun onReviewRequest(msg: AgentMessage) {
        val reviewId = msg.payload["reviewId"] ?: return
        tasks.putReview(
            DelegationLedger.Review(
                id = reviewId,
                subject = msg.payload["subject"] ?: "",
                state = ReviewState.REQUESTED,
                updatedAtMs = nowMs(),
            ),
        )
        emit(CollabEvent.ReviewRequested(reviewId, msg.payload["subject"] ?: ""))
    }

    private fun onReviewDecision(msg: AgentMessage) {
        val reviewId = msg.payload["reviewId"] ?: return
        val approve = msg.payload["decision"] == "approve"
        tasks.putReview(
            DelegationLedger.Review(
                id = reviewId,
                subject = msg.payload["note"] ?: "",
                state = if (approve) ReviewState.APPROVED else ReviewState.REJECTED,
                updatedAtMs = nowMs(),
            ),
        )
    }

    private fun onError(msg: AgentMessage) {
        lastError = msg.payload["message"]
        val id = msg.payload["delegationId"] ?: return
        val task = tasks.get(id) ?: return
        tasks.upsert(task.advance(TaskStatus.FAILED, msg.payload["message"] ?: "error"))
    }

    private fun startLocal(taskId: String) {
        runningJobs[taskId]?.cancel()
        runningJobs[taskId] = scope.launch {
            runLocal(taskId)
        }
    }

    private suspend fun runLocal(taskId: String) {
        val task0 = tasks.get(taskId) ?: return
        val localOnly = task0.originDeviceId == task0.assigneeDeviceId
        var current = task0.advance(TaskStatus.RUNNING, "local executor")
        tasks.upsert(current)
        emit(CollabEvent.TaskChanged(current))
        if (!localOnly) {
            wire { it.sendStatus(null, mapOf("delegationId" to taskId, "status" to "RUNNING")) }
        }
        val result = try {
            executor.execute(
                current,
                ExecutionControl(
                    stopRequested = {
                        stopRequested() || taskId in cancelled
                    },
                    onStatus = { st, note ->
                        val t = tasks.get(taskId) ?: return@ExecutionControl
                        val n = t.advance(st, note)
                        tasks.upsert(n)
                        emit(CollabEvent.TaskChanged(n))
                    },
                ),
            )
        } catch (e: Exception) {
            ExecutionResult(success = false, summary = e.message ?: "executor crashed", evidence = "")
        }
        current = tasks.get(taskId) ?: current
        if (current.status == TaskStatus.CANCELLED || taskId in cancelled) {
            if (current.status != TaskStatus.CANCELLED) {
                val next = current.advance(TaskStatus.CANCELLED, "stop")
                tasks.upsert(next)
                emit(CollabEvent.TaskChanged(next))
            }
            return
        }
        val connected = session != null && transport?.isOpen == true
        when {
            result.cancelled || taskId in cancelled || stopRequested() -> {
                if (!localOnly && connected) wire { it.sendCancel(taskId, null, "stop") }
                val next = current.advance(TaskStatus.CANCELLED, "stop")
                tasks.upsert(next)
                emit(CollabEvent.TaskChanged(next))
            }
            result.needsApproval -> {
                val next = current.advance(TaskStatus.NEEDS_APPROVAL, result.summary)
                tasks.upsert(next)
                emit(CollabEvent.TaskChanged(next))
            }
            result.success -> {
                val evidence = SharedContextSanitizer.sanitize(result.evidence.ifBlank { result.summary })
                if (!localOnly && connected) wire { it.sendEvidence(taskId, null, evidence) }
                val withEv = current.copy(
                    evidence = current.evidence + evidence,
                    updatedAtMs = nowMs(),
                )
                if (result.needsReview) {
                    val reviewId = "rev-$taskId"
                    if (!localOnly && connected) {
                        wire { it.sendReviewRequest(reviewId, SharedContextSanitizer.sanitize(result.summary)) }
                    }
                    val next = withEv.copy(
                        status = TaskStatus.REVIEW,
                        reviewId = reviewId,
                        history = withEv.history + TaskEvent(nowMs(), TaskStatus.REVIEW, "review requested"),
                    )
                    tasks.upsert(next)
                    emit(CollabEvent.TaskChanged(next))
                } else {
                    if (!localOnly && connected) {
                        wire { it.sendComplete(taskId, null, SharedContextSanitizer.sanitize(result.summary)) }
                    }
                    val next = withEv.copy(
                        status = TaskStatus.COMPLETED,
                        verification = SharedContextSanitizer.sanitize(result.summary),
                        history = withEv.history + TaskEvent(nowMs(), TaskStatus.COMPLETED, "verified"),
                        updatedAtMs = nowMs(),
                    )
                    tasks.upsert(next)
                    emit(CollabEvent.TaskChanged(next))
                    maybeCompleteJoint(next)
                }
            }
            else -> {
                if (!localOnly && connected) {
                    wire { it.sendError(null, "FAILED", SharedContextSanitizer.sanitize(result.summary), taskId) }
                }
                val next = current.advance(TaskStatus.FAILED, result.summary)
                tasks.upsert(next)
                emit(CollabEvent.TaskChanged(next))
            }
        }
        val latest = tasks.get(taskId)
        if (!connected && !localOnly && latest != null && latest.isOpen()) {
            val blocked = latest.advance(TaskStatus.BLOCKED, "offline")
            tasks.upsert(blocked)
            emit(CollabEvent.TaskChanged(blocked))
        }
        flush()
    }

    fun hasInflight(): Boolean = runningJobs.values.any { it.isActive }

    private fun maybeCompleteJoint(finished: CoordinatedTask) {
        val joint = finished.jointId ?: return
        val legs = tasks.all().filter { it.jointId == joint }
        if (legs.isNotEmpty() && legs.all { it.status == TaskStatus.COMPLETED }) {
            emit(CollabEvent.JointComplete(joint, legs))
        }
    }

    private fun closeLinkLocked() {
        link?.close()
        transport?.close()
        link = null
        transport = null
        session = null
        peer = null
    }

    private fun closeLinkLockedUnsafe() {
        try {
            link?.close()
        } catch (_: Exception) {
        }
        try {
            transport?.close()
        } catch (_: Exception) {
        }
        link = null
        transport = null
        session = null
        peer = null
    }

    fun shutdown() {
        stopListening()
        closeLinkLockedUnsafe()
        runningJobs.values.forEach { it.cancel() }
        runningJobs.clear()
    }

    private fun emit(event: CollabEvent) {
        listeners.forEach { it(event) }
    }

    private fun CoordinatedTask.advance(status: TaskStatus, note: String): CoordinatedTask {
        val t = nowMs()
        return copy(
            status = status,
            updatedAtMs = t,
            history = history + TaskEvent(t, status, SharedContextSanitizer.sanitize(note)),
        )
    }
}

data class AwarenessSnapshot(
    val deviceId: String,
    val displayName: String,
    val connectedPeerId: String?,
    val busy: Boolean,
    val runningTaskId: String?,
    val proactive: Boolean,
)

sealed interface CollabEvent {
    data class Connected(val peer: PairedPeer) : CollabEvent
    data object Disconnected : CollabEvent
    data class Unpaired(val deviceId: String) : CollabEvent
    data class IncomingPropose(val task: CoordinatedTask) : CollabEvent
    data class TaskChanged(val task: CoordinatedTask) : CollabEvent
    data class ReviewRequested(val reviewId: String, val subject: String) : CollabEvent
    data class JointComplete(val jointId: String, val legs: List<CoordinatedTask>) : CollabEvent
}

suspend fun exchangeUntilIdle(a: CollabNode, b: CollabNode, rounds: Int = 64) {
    repeat(rounds) {
        val progressed = a.tryPump() || b.tryPump()
        if (!progressed) return
    }
}
