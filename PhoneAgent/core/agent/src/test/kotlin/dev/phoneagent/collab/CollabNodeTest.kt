package dev.phoneagent.collab

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Cross-device collab: two [CollabNode]s (phone + desktop identities) over
 * in-process transport, plus loopback TCP. Not a physical phone+PC pair —
 * those results are documented separately. Executors here are real
 * [LocalTaskExecutor] implementations, not hardcoded collab outcomes.
 */
class CollabNodeTest {

    private fun node(
        name: String,
        executor: LocalTaskExecutor = ScriptedExecutor(),
        stop: () -> Boolean = { false },
    ): CollabNode {
        val dir = Files.createTempDirectory("collab-$name").toFile()
        return CollabNode(
            pairing = PairingStore(dir.resolve("pair.json"), name),
            tasks = TaskStore(dir.resolve("tasks.json")),
            prefs = CollabPrefsStore(dir.resolve("prefs.json")),
            executor = executor,
            stopRequested = stop,
        )
    }

    private fun pair(a: CollabNode, b: CollabNode, pin: String = "123456") = runBlocking {
        val (ta, tb) = InMemoryTransport.connected()
        kotlinx.coroutines.coroutineScope {
            val listen = kotlinx.coroutines.async { a.acceptPairing(ta, pin) }
            val join = kotlinx.coroutines.async { b.initiatePairing(tb, pin) }
            listen.await()
            join.await()
        }
        exchangeUntilIdle(a, b)
        assertNotNull(a.sessionOrNull()?.peerCapability)
        assertNotNull(b.sessionOrNull()?.peerCapability)
    }

    private fun settle(a: CollabNode, b: CollabNode) = runBlocking {
        withTimeout(4_000) {
            repeat(80) {
                exchangeUntilIdle(a, b)
                if (!a.hasInflight() && !b.hasInflight()) {
                    exchangeUntilIdle(a, b)
                    return@withTimeout
                }
                delay(15)
            }
        }
    }

    @Test
    fun `wrong pin does not store a peer`() = runBlocking {
        val phone = node("phone")
        val desktop = node("desktop")
        val (ta, tb) = InMemoryTransport.connected()
        try {
            kotlinx.coroutines.coroutineScope {
                val listen = kotlinx.coroutines.async { phone.acceptPairing(ta, "111111") }
                val join = kotlinx.coroutines.async { desktop.initiatePairing(tb, "000000") }
                join.await()
                listen.await()
            }
            fail("pairing should have thrown")
        } catch (_: Exception) {
            // expected
        }
        assertTrue(phone.pairing.peers().none { it.revokedAtMs == null && it.deviceId == desktop.identity().deviceId } ||
            phone.pairing.peers().isEmpty())
        assertTrue(desktop.pairing.peers().isEmpty() || desktop.pairing.activePeer(phone.identity().deviceId) == null)
    }

    @Test
    fun `pairing stores identities and revoke blocks reconnect`() = runBlocking {
        val phone = node("phone")
        val desktop = node("desktop")
        pair(phone, desktop)
        assertNotNull(phone.pairing.activePeer(desktop.identity().deviceId))
        assertNotNull(desktop.pairing.activePeer(phone.identity().deviceId))
        phone.revokePeer(desktop.identity().deviceId)
        assertNull(phone.pairing.activePeer(desktop.identity().deviceId))
        val (ta, tb) = InMemoryTransport.connected()
        try {
            kotlinx.coroutines.coroutineScope {
                val l = kotlinx.coroutines.async { phone.acceptIncoming(ta, pin = null) }
                val j = kotlinx.coroutines.async { desktop.reconnectAsJoiner(tb) }
                j.await()
                l.await()
            }
            fail("reconnect after revoke must fail")
        } catch (_: Exception) {
            // expected
        }
    }

    @Test
    fun `phone to desktop task runs the desktop executor with evidence`() {
        val phoneExec = ScriptedExecutor(ExecutionResult(true, "phone-side unused", "no"))
        val deskExec = ScriptedExecutor(ExecutionResult(true, "opened calendar", "calendar: Mon 9am"))
        val phone = node("phone", phoneExec)
        val desktop = node("desktop", deskExec)
        pair(phone, desktop)

        val task = runBlocking { phone.propose("open the desktop calendar") }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        val incoming = desktop.tasks.all().single { it.id == task.id }
        assertEquals(TaskStatus.PROPOSED, incoming.status)
        runBlocking { desktop.accept(task.id) }
        settle(phone, desktop)

        assertEquals(listOf("open the desktop calendar"), deskExec.log)
        assertTrue(phoneExec.log.isEmpty(), "origin must not run the assignee's work")
        assertEquals(TaskStatus.COMPLETED, phone.tasks.get(task.id)?.status)
        assertEquals(TaskStatus.COMPLETED, desktop.tasks.get(task.id)?.status)
        assertNotNull(phone.tasks.get(task.id)?.verification)
        assertTrue(phone.tasks.get(task.id)!!.evidence.any { it.contains("calendar") })
    }

    @Test
    fun `desktop to phone task runs the phone executor`() {
        val phoneExec = ScriptedExecutor(ExecutionResult(true, "tapped wifi", "wifi=on"))
        val deskExec = ScriptedExecutor()
        val phone = node("phone", phoneExec)
        val desktop = node("desktop", deskExec)
        pair(phone, desktop)

        val task = runBlocking { desktop.propose("turn on wifi") }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        runBlocking { phone.accept(task.id) }
        settle(phone, desktop)

        assertEquals(listOf("turn on wifi"), phoneExec.log)
        assertTrue(deskExec.log.isEmpty())
        assertEquals(TaskStatus.COMPLETED, desktop.tasks.get(task.id)?.status)
        assertEquals("tapped wifi", desktop.tasks.get(task.id)?.verification)
    }

    @Test
    fun `joint execution requires both legs and evidence`() {
        val phoneExec = ScriptedExecutor(ExecutionResult(true, "photo taken", "img=porch.jpg"))
        val deskExec = ScriptedExecutor(ExecutionResult(true, "filed note", "note=filed"))
        val phone = node("phone", phoneExec)
        val desktop = node("desktop", deskExec)
        pair(phone, desktop)

        val (remote, local) = runBlocking {
            desktop.proposeJoint(remoteTask = "photograph the porch", localTask = "file the note")
        }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        runBlocking { phone.accept(remote.id) }
        settle(phone, desktop)

        assertEquals(1, phoneExec.log.size)
        assertEquals(1, deskExec.log.size)
        assertEquals(TaskStatus.COMPLETED, phone.tasks.get(remote.id)?.status)
        assertEquals(TaskStatus.COMPLETED, desktop.tasks.get(local.id)?.status)
        assertEquals(remote.jointId, local.jointId)
        assertTrue(desktop.tasks.get(local.id)!!.evidence.isNotEmpty())
        assertTrue(phone.tasks.get(remote.id)!!.evidence.isNotEmpty())
    }

    @Test
    fun `review path waits for decision before complete on origin overlay`() {
        val phoneExec = ScriptedExecutor(
            ExecutionResult(true, "draft reply", "draft.txt", needsReview = true),
        )
        val phone = node("phone", phoneExec)
        val desktop = node("desktop")
        pair(phone, desktop)
        val task = runBlocking { desktop.propose("draft a reply") }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        runBlocking { phone.accept(task.id) }
        settle(phone, desktop)
        assertEquals(TaskStatus.REVIEW, phone.tasks.get(task.id)?.status)
        val reviewId = phone.tasks.get(task.id)!!.reviewId
        assertNotNull(reviewId)
        runBlocking { desktop.decideReview(reviewId!!, approve = true, note = "looks good") }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        assertEquals(ReviewState.APPROVED, desktop.sessionOrNull()!!.ledger().review(reviewId)?.state)
    }

    @Test
    fun `api keys in task text never travel on the wire`() {
        val deskExec = ScriptedExecutor(ExecutionResult(true, "done", "ok"))
        val phone = node("phone")
        val desktop = node("desktop", deskExec)
        pair(phone, desktop)
        val task = runBlocking {
            phone.propose("use api_key=sk-live-supersecret and Authorization: Bearer abcdefghijklmnop")
        }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        val incoming = desktop.tasks.get(task.id)!!
        assertFalse(incoming.title.contains("sk-live-supersecret"))
        assertFalse(incoming.title.contains("abcdefghijklmnop"))
        assertTrue(incoming.title.contains("***"))
        assertFalse(SharedContextSanitizer.containsSecret(incoming.title))
        runBlocking { desktop.accept(task.id) }
        settle(phone, desktop)
        assertFalse(deskExec.log.any { it.contains("sk-live-supersecret") })
    }

    @Test
    fun `identity toString never includes the private key`() {
        val n = node("phone")
        val id = n.identity()
        assertFalse(id.toString().contains(id.privateKeyDer.decodeToString().take(8).filter { it.isLetterOrDigit() }))
        assertTrue(id.toString().contains(id.deviceId))
        assertFalse(id.toString().contains("private", ignoreCase = true))
    }

    @Test
    fun `STOP cancels in-flight remote work and does not complete`() {
        var stop = false
        val blocking = LocalTaskExecutor { _, control ->
            while (!control.stopRequested()) {
                // spin briefly
            }
            ExecutionResult(success = false, summary = "stopped", evidence = "", cancelled = true)
        }
        val phone = node("phone", blocking, stop = { stop })
        val desktop = node("desktop")
        pair(phone, desktop)
        val task = runBlocking { desktop.propose("long job") }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        runBlocking { phone.accept(task.id) }
        stop = true
        runBlocking { phone.cancel(task.id, "STOP") }
        settle(phone, desktop)
        assertEquals(TaskStatus.CANCELLED, phone.tasks.get(task.id)?.status)
        assertEquals(TaskStatus.CANCELLED, desktop.tasks.get(task.id)?.status)
        assertNull(phone.tasks.get(task.id)?.verification)
    }

    @Test
    fun `duplicate propose after persist is a conflict not a second task`() {
        val phone = node("phone")
        val desktop = node("desktop", ScriptedExecutor())
        pair(phone, desktop)
        val task = runBlocking { phone.propose("once") }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        val raw = phone.sessionOrNull()!!.let {
            // Re-injecting the same propose id is a session-level duplicate.
            val proposeAudit = it.audit.last { e -> e.event == "SENT" }
            proposeAudit.messageId
        }
        assertNotNull(raw)
        // Second propose with same delegation id from a fresh envelope uses ledger conflict.
        val dup = MessageCodec.toJson(
            AgentMessage(
                v = 1,
                id = "fresh-id-not-seen",
                kind = MessageKind.PROPOSE,
                correlationId = null,
                delegationId = task.id,
                from = phone.identity().deviceId,
                to = desktop.identity().deviceId,
                sentAt = System.currentTimeMillis(),
                expiresAt = System.currentTimeMillis() + 60_000,
                payload = mapOf("task" to "once"),
            ),
        )
        val result = desktop.sessionOrNull()!!.receive(dup)
        assertEquals(RejectCode.DELEGATION_CONFLICT, result.reject)
        assertEquals(1, desktop.tasks.all().count { it.id == task.id })
    }

    @Test
    fun `crash restore keeps completed task completed`() {
        val dir = Files.createTempDirectory("collab-crash").toFile()
        val store = TaskStore(dir.resolve("tasks.json"))
        val now = System.currentTimeMillis()
        store.upsert(
            CoordinatedTask(
                id = "t1",
                originDeviceId = "a",
                assigneeDeviceId = "b",
                title = "x",
                status = TaskStatus.COMPLETED,
                history = listOf(TaskEvent(now, TaskStatus.COMPLETED, "done")),
                evidence = listOf("ev"),
                verification = "ok",
                createdAtMs = now,
                updatedAtMs = now,
            ),
        )
        val reloaded = TaskStore(dir.resolve("tasks.json"))
        assertEquals(TaskStatus.COMPLETED, reloaded.get("t1")?.status)
        assertEquals("ok", reloaded.get("t1")?.verification)
        assertEquals(listOf("ev"), reloaded.get("t1")?.evidence)
    }

    @Test
    fun `decline does not run the executor and marks rejected`() {
        val deskExec = ScriptedExecutor()
        val phone = node("phone")
        val desktop = node("desktop", deskExec)
        pair(phone, desktop)
        val task = runBlocking { phone.propose("never do this") }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        runBlocking { desktop.decline(task.id, "busy") }
        settle(phone, desktop)
        assertTrue(deskExec.log.isEmpty())
        assertEquals(TaskStatus.REJECTED, phone.tasks.get(task.id)?.status)
        assertEquals(TaskStatus.REJECTED, desktop.tasks.get(task.id)?.status)
        assertNull(phone.tasks.get(task.id)?.verification)
    }

    @Test
    fun `unpair mid-task cancels open work`() {
        val blocking = LocalTaskExecutor { _, control ->
            while (!control.stopRequested()) {
                kotlinx.coroutines.delay(10)
            }
            ExecutionResult(false, "stopped", "", cancelled = true)
        }
        val phone = node("phone", blocking)
        val desktop = node("desktop")
        pair(phone, desktop)
        val task = runBlocking { desktop.propose("long") }
        runBlocking { exchangeUntilIdle(phone, desktop) }
        runBlocking { phone.accept(task.id) }
        phone.revokePeer(desktop.identity().deviceId)
        settle(phone, desktop)
        assertEquals(TaskStatus.CANCELLED, phone.tasks.get(task.id)?.status)
        assertNull(phone.pairing.activePeer(desktop.identity().deviceId))
    }

    @Test
    fun `proactivity is off by default and does not auto propose`() {
        val phone = node("phone")
        assertFalse(phone.prefs.load().proactive)
        assertFalse(phone.prefs.load().autoAccept)
        assertFalse(phone.awareness().proactive)
    }

    @Test
    fun `loopback TCP pairing and one task`() = runBlocking {
        val deskExec = ScriptedExecutor(ExecutionResult(true, "desktop did it", "ev=1"))
        val phone = node("phone")
        val desktop = node("desktop", deskExec)
        val pin = "654321"
        desktop.startListening(0, pin)
        val port = withTimeout(2_000) {
            while (desktop.listeningPort() == null) delay(10)
            desktop.listeningPort()!!
        }
        try {
            phone.connect("127.0.0.1", port, pin)
            withTimeout(4_000) {
                while (phone.sessionOrNull()?.peerCapability == null ||
                    desktop.sessionOrNull()?.peerCapability == null
                ) {
                    delay(20)
                }
            }
            val task = phone.propose("do the thing")
            withTimeout(4_000) {
                while (desktop.tasks.get(task.id) == null) delay(20)
            }
            desktop.accept(task.id)
            withTimeout(4_000) {
                while (phone.tasks.get(task.id)?.status != TaskStatus.COMPLETED) delay(20)
            }
            assertEquals(TaskStatus.COMPLETED, desktop.tasks.get(task.id)?.status)
            assertEquals(listOf("do the thing"), deskExec.log)
        } finally {
            phone.shutdown()
            desktop.shutdown()
        }
    }
}

class ScriptedExecutor(
    private val result: ExecutionResult = ExecutionResult(true, "ok", "evidence"),
    val log: MutableList<String> = mutableListOf(),
) : LocalTaskExecutor {
    override suspend fun execute(task: CoordinatedTask, control: ExecutionControl): ExecutionResult {
        log += task.title
        if (control.stopRequested()) {
            return result.copy(success = false, cancelled = true, summary = "stopped")
        }
        return result
    }
}
