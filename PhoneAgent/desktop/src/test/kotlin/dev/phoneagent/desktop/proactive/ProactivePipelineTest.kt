package dev.phoneagent.desktop.proactive

import dev.phoneagent.desktop.context.ContextPayload
import dev.phoneagent.desktop.context.ContextPermission
import dev.phoneagent.desktop.context.ContextPermissionRegistry
import dev.phoneagent.desktop.context.ContextRecord
import dev.phoneagent.desktop.context.SharePolicy
import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * CHECKPOINT 3 gate (directive §6/§7): opportunity pipeline stages, reason
 * codes, noise suppression, honest evidence wording, auditability, and the
 * AC6 zero-LLM guarantee — plus the AC12 controlled-scenario suggestion
 * end-to-end into suggestions.jsonl.
 */
class ProactivePipelineTest {

    private val now = 1_700_000_000_000L
    private val registry = ContextPermissionRegistry()

    private fun taskRecord(atMs: Long = now): ContextRecord = ContextRecord(
        providerId = "task_state",
        payload = ContextPayload.TaskState("tap buy", 3, "running", "shop.local"),
        observedAtMs = atMs,
        ttlMs = 10_000,
        sharePolicy = SharePolicy.LOCAL_ONLY,
    )

    private fun browserRecord(atMs: Long = now): ContextRecord = ContextRecord(
        providerId = "browser",
        payload = ContextPayload.BrowserTab(
            url = "http://shop.local/", title = "Shop", excerpt = "n0 Button \"Buy\"",
            nodeCount = 1,
        ),
        observedAtMs = atMs,
        ttlMs = 30_000,
        sharePolicy = SharePolicy.AGENT_VISIBLE,
    )

    private fun candidate(
        id: String = "c1",
        refs: List<EvidenceRef> = listOf(
            EvidenceRef("context-record", "task_state", now, "task running"),
        ),
        reliability: Double = 1.0,
        category: String = "verification",
        fromModel: Boolean = false,
    ) = Candidate(
        id = id, ruleId = "evidence-gap", category = category,
        title = "t", detail = "d", evidenceRefs = refs,
        generatedAtMs = now, reliability = reliability, fromModel = fromModel,
    )

    private fun engine(
        config: EngineConfig = EngineConfig(),
        tracker: OutcomeTracker = OutcomeTracker(),
        hourOf: (Long) -> Int = { 12 },
    ) = DecisionEngine(config, tracker, hourOf)

    // ------------------------------------------------------------ SignalIntake

    @Test
    fun `debounce drops the same signal re-fired inside the window`() {
        val intake = SignalIntake(debounceMs = 1_000)
        val signal = Signal("s1", SignalKind.LOOP_EVENT, "loop", now, "blocked:auth")
        assertNotNull(intake.offer(signal, now))
        assertNull(intake.offer(signal, now + 500), "same id inside window is debounced")
        assertNotNull(intake.offer(signal, now + 1_000), "window elapsed ⇒ accepted")
        // Distinct ids sharing a groupKey are NOT debounced (rules need them).
        val twin = signal.copy(id = "s2")
        assertNotNull(intake.offer(twin, now + 501))
    }

    // --------------------------------------------------------- rule coverage

    @Test
    fun `evidence-gap fires only when no other context record is current`() {
        val generator = CandidateGenerator()
        val withGap = generator.evidenceGap(
            PipelineInput(now, context = listOf(taskRecord())),
        )
        assertEquals(1, withGap.size)
        assertEquals("evidence-gap", withGap[0].ruleId)

        val noGap = generator.evidenceGap(
            PipelineInput(now, context = listOf(taskRecord(), browserRecord())),
        )
        assertTrue(noGap.isEmpty(), "a live browser record closes the gap")
    }

    @Test
    fun `contract-drift lists exactly the missing files`() {
        val generator = CandidateGenerator()
        val drift = generator.contractDrift(
            PipelineInput(
                now,
                contractFilesExpected = setOf("action-schema.json", "audit-schema.json"),
                contractFilesPresent = setOf("action-schema.json"),
            ),
        )
        assertEquals(1, drift.size)
        assertEquals(listOf("audit-schema.json"), drift[0].evidenceRefs.map { it.id })
        assertTrue(
            generator.contractDrift(
                PipelineInput(
                    now,
                    contractFilesExpected = setOf("a.json"),
                    contractFilesPresent = setOf("a.json"),
                ),
            ).isEmpty(),
        )
    }

    @Test
    fun `repeated-blocker needs two hits of the same group`() {
        val generator = CandidateGenerator()
        val s1 = Signal("b1", SignalKind.LOOP_EVENT, "loop", now, "blocked:auth", "auth")
        val s2 = Signal("b2", SignalKind.LOOP_EVENT, "loop", now + 10, "blocked:auth", "auth")
        val once = generator.repeatedBlocker(PipelineInput(now, signals = listOf(s1)))
        assertTrue(once.isEmpty())
        val twice = generator.repeatedBlocker(PipelineInput(now, signals = listOf(s1, s2)))
        assertEquals(1, twice.size)
        assertEquals(2, twice[0].evidenceRefs.size)
    }

    @Test
    fun `overlooked-check fires for pending checks with no done event`() {
        val generator = CandidateGenerator()
        val pending = Signal(
            "p1", SignalKind.LOOP_EVENT, "loop", now, "check-pending:policy-floor",
        )
        val open = generator.overlookedCheck(PipelineInput(now, signals = listOf(pending)))
        assertEquals(1, open.size)
        val done = Signal("d1", SignalKind.LOOP_EVENT, "loop", now + 5, "check-done:policy-floor")
        assertTrue(
            generator.overlookedCheck(PipelineInput(now, signals = listOf(pending, done)))
                .isEmpty(),
            "a matching done event closes the check",
        )
    }

    // ------------------------------------------------------------- assessor

    @Test
    fun `assessor applies the pinned can't-find-evidence wording`() {
        val assessor = EvidenceAssessor(freshMs = 300_000)
        val empty = assessor.assess(candidate(refs = emptyList()), now)
        assertEquals(0.0, empty.evidenceQuality)
        assertFalse(empty.evidenceFresh)
        assertEquals(EvidenceAssessor.NO_EVIDENCE_NOTE, empty.evidenceNote)
        assertTrue(empty.evidenceNote.contains("can't find evidence"))

        val staleRef = EvidenceRef("signal", "s", now - 300_001, "old")
        val stale = assessor.assess(candidate(refs = listOf(staleRef)), now)
        assertEquals(0.0, stale.evidenceQuality)
        assertEquals(EvidenceAssessor.STALE_EVIDENCE_NOTE, stale.evidenceNote)

        val fresh = assessor.assess(candidate(), now)
        assertEquals(1.0, fresh.evidenceQuality)
        assertTrue(fresh.evidenceFresh)
    }

    // ---------------------------------------------------------------- policy

    @Test
    fun `policy blocks candidates whose evidence provider is not permitted`() {
        val policy = PolicyCheck(registry)
        val c = candidate()
        assertNotNull(policy.check(c, now), "no permission entry ⇒ blocked")

        registry.set(ContextPermission("task_state", observe = true))
        assertNull(policy.check(c, now), "granted ⇒ allowed")

        registry.revoke("task_state", atMs = now)
        assertNotNull(policy.check(c, now), "revoked ⇒ blocked again")
        registry.set(ContextPermission("task_state", observe = true))
    }

    // -------------------------------------------------------- decision codes

    @Test
    fun `engine emits every reason code on its documented trigger`() {
        val assessed = EvidenceAssessor(300_000).assess(candidate(), now)

        assertEquals(
            ReasonCode.SUPPRESSED_FOCUS_MODE,
            engine(EngineConfig(focusMode = true)).decide(assessed, null, now).reasonCode,
        )
        assertEquals(
            ReasonCode.DEFERRED_QUIET_HOURS,
            engine(EngineConfig(quietHours = setOf(23)), hourOf = { 23 })
                .decide(assessed, null, now).reasonCode,
        )
        assertEquals(
            ReasonCode.SUPPRESSED_CATEGORY_DISABLED,
            engine(EngineConfig(disabledCategories = setOf("verification")))
                .decide(assessed, null, now).reasonCode,
        )
        assertEquals(
            ReasonCode.SUPPRESSED_POLICY,
            engine().decide(assessed, "provider not permitted", now).reasonCode,
        )

        val dismissedTracker = OutcomeTracker()
        dismissedTracker.record(
            OutcomeRecord("sug-x", "c1", "verification", OutcomeKind.DISMISSED, now - 10),
        )
        assertEquals(
            ReasonCode.SUPPRESSED_DISMISSED_BEFORE,
            engine(tracker = dismissedTracker).decide(assessed, null, now).reasonCode,
        )

        val staleAssessed = EvidenceAssessor(300_000).assess(
            candidate(refs = listOf(EvidenceRef("signal", "s", now - 400_000, "old"))),
            now,
        )
        assertEquals(
            ReasonCode.EXPIRED_STALE_CONTEXT,
            engine().decide(staleAssessed, null, now).reasonCode,
        )

        val noEvidence = EvidenceAssessor(300_000).assess(
            candidate(refs = emptyList(), reliability = 0.5, fromModel = true),
            now,
        )
        assertEquals(
            ReasonCode.SUPPRESSED_LOW_SCORE,
            engine().decide(noEvidence, null, now).reasonCode,
        )
    }

    @Test
    fun `dedup and cooldown suppress repeat work`() {
        val tracker = OutcomeTracker()
        val e = engine(EngineConfig(cooldownMs = 300_000, dedupWindowMs = 600_000), tracker)
        val a = EvidenceAssessor(300_000).assess(candidate(id = "a"), now)
        val b = EvidenceAssessor(300_000).assess(candidate(id = "b"), now)

        assertEquals(ReasonCode.SURFACED, e.decide(a, null, now).reasonCode)
        // Same candidate inside the dedup window ⇒ duplicate (before cooldown).
        assertEquals(
            ReasonCode.SUPPRESSED_DUPLICATE,
            e.decide(a, null, now + 1_000).reasonCode,
        )
        // Different candidate inside the cooldown ⇒ deferred.
        assertEquals(
            ReasonCode.DEFERRED_COOLDOWN,
            e.decide(b, null, now + 1_000).reasonCode,
        )
        // Cooldown elapsed and never decided before ⇒ surfaced.
        val c = EvidenceAssessor(300_000).assess(candidate(id = "c"), now)
        assertEquals(
            ReasonCode.SURFACED,
            e.decide(c, null, now + 300_001).reasonCode,
        )
    }

    @Test
    fun `surfaced decision carries score evidence and honest note`() {
        val decision = engine().decide(
            EvidenceAssessor(300_000).assess(candidate(), now),
            null,
            now,
        )
        assertEquals(ReasonCode.SURFACED, decision.reasonCode)
        assertEquals(1.0, decision.score)
        assertEquals(1, decision.evidenceRefs.size)
        assertFalse(decision.fromModel)
        assertTrue(decision.evidenceNote.contains("fresh"))
    }

    // -------------------------------------------------------- outcome tracker

    @Test
    fun `silence is not consent and ignored is not accepted`() {
        val tracker = OutcomeTracker()
        tracker.record(OutcomeRecord("s1", "c1", "verification", OutcomeKind.DISMISSED, now))
        tracker.record(OutcomeRecord("s2", "c1", "verification", OutcomeKind.IGNORED, now + 1))

        assertFalse(tracker.isAccepted("s2"), "IGNORED must never count as accepted")
        assertFalse(tracker.isAccepted("s-never-recorded"), "silence must never count as accepted")
        assertFalse(tracker.isAccepted("s1"))
        assertTrue(tracker.wasDismissed("c1"))

        tracker.record(OutcomeRecord("s3", "c2", "checks", OutcomeKind.ACCEPTED, now + 2))
        assertTrue(tracker.isAccepted("s3"), "only an explicit ACCEPTED record accepts")
        assertEquals(3, tracker.snapshot().size)
    }

    // ----------------------------------------------------------- AC6: zero LLM

    @Test
    fun `rules produce candidates with zero model calls`() = runBlocking {
        val counting = CountingBackend()
        val generator = CandidateGenerator() // no reasoner wired at all
        val out = generator.generate(
            PipelineInput(now, context = listOf(taskRecord())),
        )
        assertTrue(out.any { it.ruleId == "evidence-gap" })
        assertEquals(0, counting.calls, "rule path must not touch a backend")
        assertTrue(out.none { it.fromModel })
    }

    @Test
    fun `model reasoner failure never corrupts rule output`() = runBlocking {
        val failing = FailingBackend()
        val generator = CandidateGenerator(ModelReasoner(failing))
        val out = generator.generate(
            PipelineInput(now, context = listOf(taskRecord())),
        )
        assertTrue(out.any { it.ruleId == "evidence-gap" }, "rules survive provider failure")
        assertEquals(1, failing.calls)
        assertTrue(out.none { it.fromModel }, "failed model adds nothing")
    }

    @Test
    fun `model candidates are labeled and carry no fabricated evidence`() = runBlocking {
        val answering = AnsweringBackend(
            """[{"ruleId":"model-reasoning","title":"Check the retry log","detail":"A retry pattern appeared."}]""",
        )
        val reasoner = ModelReasoner(answering) { now }
        val candidates = reasoner.reason(PipelineInput(now))
        assertEquals(1, candidates.size)
        assertTrue(candidates[0].fromModel)
        assertEquals(0.5, candidates[0].reliability)
        assertTrue(candidates[0].evidenceRefs.isEmpty(), "no evidence invented")
    }

    // ------------------------------------------------- AC8: suggestions.jsonl

    @Test
    fun `suggestion log rows carry the pinned keys and vocabulary`() {
        val dir = Files.createTempDirectory("sug-log").toFile()
        try {
            val log = SuggestionLog(dir)
            val decision = engine().decide(
                EvidenceAssessor(300_000).assess(candidate(), now),
                null,
                now,
            )
            log.append(decision)
            val rows = log.readAll()
            assertEquals(1, rows.size)
            val row = rows[0]
            for (key in SuggestionLog.REQUIRED_KEYS) {
                assertTrue(row.containsKey(key), "row missing pinned key '$key'")
            }
            val reason = row.getValue("reason").jsonPrimitive.content
            val decisionBucket = row.getValue("decision").jsonPrimitive.content
            assertTrue(
                ReasonCode.values().map { it.name.lowercase() }.contains(reason),
                "reason '$reason' outside directive vocabulary",
            )
            assertTrue(decisionBucket in SuggestionLog.DECISION_VOCABULARY)
            assertEquals(decision.reasonCode.decision, decisionBucket)
            val evidence = row.getValue("evidence").jsonArray
            assertEquals(1, evidence.size)
            val ref = evidence[0].jsonObject
            for (key in listOf("kind", "id", "observedAt", "summary")) {
                assertTrue(ref.containsKey(key), "evidence ref missing '$key'")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // ------------------------------------- AC12: controlled-scenario suggestion

    @Test
    fun `controlled scenario surfaces exactly one evidence-backed suggestion`() = runBlocking {
        val dir = Files.createTempDirectory("sug-it").toFile()
        try {
            registry.set(ContextPermission("task_state", observe = true))
            val pipeline = buildPipeline(
                permissions = registry,
                logDir = dir,
                generator = CandidateGenerator(), // zero LLM by construction
                hourOf = { 12 },
            )
            val decisions = pipeline.step(
                PipelineInput(now, context = listOf(taskRecord())),
            )
            assertEquals(1, decisions.size, "exactly one candidate in this scenario")
            val decision = decisions[0]
            assertEquals(ReasonCode.SURFACED, decision.reasonCode, "must surface")
            assertEquals("evidence-gap", decision.ruleId)
            assertEquals(1, decision.evidenceRefs.size)
            assertFalse(decision.fromModel)

            val rows = SuggestionLog(dir).readAll()
            assertEquals(1, rows.size, "every decision is persisted (AC8)")
            val row = rows[0]
            assertEquals("surfaced", row.getValue("decision").jsonPrimitive.content)
            assertEquals("surfaced", row.getValue("reason").jsonPrimitive.content)
            assertTrue(
                row.getValue("evidence").jsonArray.isNotEmpty(),
                "surfaced row must cite its evidence",
            )

            // Outcome flows back into the tracker for Stage 3 wiring.
            pipeline.recordOutcome(
                OutcomeRecord(
                    suggestionId = decision.suggestionId,
                    candidateId = decision.candidateId,
                    category = decision.category,
                    kind = OutcomeKind.ACCEPTED,
                    atMs = now + 50,
                ),
            )
            assertTrue(pipeline.tracker.isAccepted(decision.suggestionId))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ------------------------------------------------------------- fakes

    private class CountingBackend : LlmBackend {
        var calls = 0
        override suspend fun complete(
            messages: List<ChatMessage>,
            temperature: Double,
            maxTokens: Int,
        ): ChatCompletionResponse {
            calls += 1
            return ChatCompletionResponse(
                choices = listOf(
                    ChatCompletionResponse.Choice(message = ChatMessage.assistant("[]")),
                ),
            )
        }

        override val description: String = "counting"
        override val lastFinishReason: String? = "stop"
        override val lastConstraintsSent: Boolean = true
    }

    private class FailingBackend : LlmBackend {
        var calls = 0
        override suspend fun complete(
            messages: List<ChatMessage>,
            temperature: Double,
            maxTokens: Int,
        ): ChatCompletionResponse {
            calls += 1
            throw RuntimeException("provider down")
        }

        override val description: String = "failing"
        override val lastFinishReason: String? = null
        override val lastConstraintsSent: Boolean = false
    }

    private class AnsweringBackend(private val reply: String) : LlmBackend {
        override suspend fun complete(
            messages: List<ChatMessage>,
            temperature: Double,
            maxTokens: Int,
        ): ChatCompletionResponse = ChatCompletionResponse(
            choices = listOf(
                ChatCompletionResponse.Choice(message = ChatMessage.assistant(reply)),
            ),
        )

        override val description: String = "answering"
        override val lastFinishReason: String? = "stop"
        override val lastConstraintsSent: Boolean = true
    }
}
