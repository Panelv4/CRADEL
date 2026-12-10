package dev.phoneagent.desktop.intent

import dev.phoneagent.desktop.context.ContextPermissionRegistry
import dev.phoneagent.desktop.proactive.CandidateGenerator
import dev.phoneagent.desktop.proactive.EngineConfig
import dev.phoneagent.desktop.proactive.EvidenceRef
import dev.phoneagent.desktop.proactive.PipelineInput
import dev.phoneagent.desktop.proactive.SuggestionLog
import dev.phoneagent.desktop.proactive.buildPipeline
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * CHECKPOINT 6 gate (directive §10): one registry, provenance honesty
 * (user-confirmed vs inference), the three drift rules with traceable
 * evidence refs, and the bridge that emits drift candidates into the
 * Stage 2 pipeline — the named AC is the traceable drift scenario test.
 */
class IntentGuardianTest {

    private var now = 1_700_000_000_000L
    private var seq = 0

    private fun registry() = IntentRegistry(idGenerator = { "i-${seq++}" })

    private fun ev(id: String, atMs: Long = now): EvidenceRef =
        EvidenceRef("user-confirmation", id, atMs, "user said so")

    private fun str(row: JsonObject, key: String): String =
        row.getValue(key).jsonPrimitive.content

    private fun evidenceIds(row: JsonObject): List<String> =
        row.getValue("evidence").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }

    // ------------------------------------------------------ provenance (§10)

    @Test
    fun `user-confirmed and inferred records are distinguished`() {
        val r = registry()
        val confirmed = r.confirm(IntentKind.CONSTRAINT, "never publish without review", now, listOf(ev("u1")))
        val inferred = r.infer(IntentKind.DECISION, "skip the review step", now + 1)
        assertEquals(Provenance.USER_CONFIRMED, confirmed.provenance)
        assertEquals(Provenance.INFERENCE, inferred.provenance)
        assertTrue(confirmed.label().contains("USER_CONFIRMED"))
        assertTrue(inferred.label().contains("INFERENCE"))
        assertEquals(2, r.all().size)
        assertEquals(listOf(confirmed), r.active(IntentKind.CONSTRAINT))
    }

    @Test
    fun `registry transition guards reject impossible moves`() {
        // Duplicate ids are refused.
        val fixed = IntentRegistry(idGenerator = { "same-id" })
        fixed.confirm(IntentKind.OBJECTIVE, "a", now)
        assertFailsWith<IllegalArgumentException> { fixed.infer(IntentKind.OBJECTIVE, "b", now) }

        val r = registry()
        val record = r.confirm(IntentKind.OBJECTIVE, "ship it", now)
        r.complete(record.id, listOf(ev("done")), now + 1)
        // Completing twice, superseding a completed record, unknown ids: refused.
        assertFailsWith<IllegalArgumentException> { r.complete(record.id, emptyList(), now + 2) }
        assertFailsWith<IllegalArgumentException> {
            r.supersede(
                record.id,
                IntentRecord(
                    id = "fresh", kind = IntentKind.OBJECTIVE, text = "x",
                    provenance = Provenance.INFERENCE, status = IntentStatus.ACTIVE,
                    createdAtMs = now,
                ),
            )
        }
        assertFailsWith<IllegalArgumentException> { r.complete("missing", emptyList(), now) }
    }

    // ------------------------------------------------------- the three rules

    @Test
    fun `completion without evidence is a drift finding`() {
        val withEvidence = registry()
        val good = withEvidence.confirm(IntentKind.OBJECTIVE, "write tests", now)
        withEvidence.complete(good.id, listOf(ev("tests-green")), now + 1)
        assertTrue(
            DriftDetector.scan(withEvidence, nowMs = now + 2).isEmpty(),
            "evidence-backed completion is not drift",
        )

        val bare = registry()
        val claimed = bare.confirm(IntentKind.OBJECTIVE, "fix flake", now)
        bare.complete(claimed.id, emptyList(), now + 1)
        val findings = DriftDetector.scan(bare, nowMs = now + 2)
        assertEquals(1, findings.size)
        val finding = findings[0]
        assertEquals(DriftDetector.RULE_COMPLETION_NO_EVIDENCE, finding.ruleId)
        assertEquals(listOf(claimed.id), finding.involvedIntentIds)
        assertEquals(claimed.id, finding.evidenceRefs.single().id, "traceable to the record")
        assertTrue(finding.summary.contains("without any evidence"))
    }

    @Test
    fun `conflict against an active constraint is traceable drift`() {
        val r = registry()
        val constraint = r.confirm(
            IntentKind.CONSTRAINT, "never delete files without approval", now, listOf(ev("u1")),
        )
        val decision = r.infer(
            IntentKind.DECISION, "auto-clean temp files", now + 1,
            conflictsWith = setOf(constraint.id),
        )
        val findings = DriftDetector.scan(r, nowMs = now + 2)
        assertEquals(1, findings.size)
        val finding = findings[0]
        assertEquals(DriftDetector.RULE_CONSTRAINT_VIOLATION, finding.ruleId)
        assertEquals(setOf(constraint.id, decision.id), finding.involvedIntentIds.toSet())
        assertEquals(2, finding.evidenceRefs.size, "both records cited")
        assertTrue(finding.summary.contains("never delete files without approval"))

        // Constraint withdrawn ⇒ the conflict is no longer drift.
        r.withdraw(constraint.id, now + 3)
        assertTrue(
            DriftDetector.scan(r, nowMs = now + 4).none {
                it.ruleId == DriftDetector.RULE_CONSTRAINT_VIOLATION
            },
            "withdrawn constraint ends the finding",
        )
    }

    @Test
    fun `inference superseding a user constraint is drift but user confirmation is not`() {
        val abusive = registry()
        val constraint = abusive.confirm(IntentKind.CONSTRAINT, "keep audit logs", now, listOf(ev("u1")))
        abusive.supersede(
            constraint.id,
            abusive.infer(IntentKind.CONSTRAINT, "drop audit logs", now + 1),
        )
        val findings = DriftDetector.scan(abusive, nowMs = now + 2)
        assertEquals(1, findings.size)
        assertEquals(DriftDetector.RULE_CONSTRAINT_VIOLATION, findings[0].ruleId)
        assertTrue(findings[0].summary.contains("without confirmation"))
        assertEquals(2, findings[0].evidenceRefs.size)

        val legitimate = registry()
        val old = legitimate.confirm(IntentKind.CONSTRAINT, "old rule", now, listOf(ev("u1")))
        legitimate.supersede(
            old.id,
            legitimate.confirm(IntentKind.CONSTRAINT, "new rule", now + 1, listOf(ev("u2"))),
        )
        assertTrue(
            DriftDetector.scan(legitimate, nowMs = now + 2).isEmpty(),
            "user-confirmed supersede is legitimate, not drift",
        )
    }

    @Test
    fun `new user objective during active work is drift only while work is in progress`() {
        val r = registry()
        val first = r.confirm(IntentKind.OBJECTIVE, "finish phase B", now - 100)
        val second = r.confirm(IntentKind.OBJECTIVE, "also add dark mode", now)

        val whileWorking = DriftDetector.scan(r, inProgress = true, nowMs = now + 1)
        assertEquals(1, whileWorking.size)
        assertEquals(DriftDetector.RULE_NEW_REQUIREMENT, whileWorking[0].ruleId)
        assertEquals(
            setOf(first.id, second.id),
            whileWorking[0].involvedIntentIds.toSet(),
            "both objectives cited — traceable",
        )

        assertTrue(
            DriftDetector.scan(r, inProgress = false, nowMs = now + 1).isEmpty(),
            "no in-progress work ⇒ no new-requirement drift",
        )

        r.complete(first.id, listOf(ev("done")), now + 2)
        assertTrue(
            DriftDetector.scan(r, inProgress = true, nowMs = now + 3).isEmpty(),
            "earlier objective completed ⇒ nothing to collide with",
        )
    }

    // ------------------------------------- pipeline bridge (emit into Stage 2)

    @Test
    fun `intent drift source feeds the candidate generator with evidence refs`() = runBlocking<Unit> {
        val r = registry()
        val constraint = r.confirm(IntentKind.CONSTRAINT, "no silent migrations", now - 100, listOf(ev("u1")))
        r.infer(
            IntentKind.DECISION, "rewrite the local db in place", now - 50,
            conflictsWith = setOf(constraint.id),
        )

        val generator = CandidateGenerator(
            extraSources = listOf(IntentDriftSource(r) { true }),
        )
        val out = generator.generate(PipelineInput(nowMs = now))
        val drift = out.filter { it.ruleId.startsWith("intent-drift:") }
        assertEquals(1, drift.size)
        val candidate = drift[0]
        assertEquals("intent", candidate.category)
        assertFalse(candidate.fromModel)
        assertTrue(candidate.evidenceRefs.any { it.id == constraint.id }, "cites the constraint")
        assertTrue(candidate.evidenceRefs.all { it.kind == "intent-record" })

        // A clean registry produces no drift candidates.
        val clean = CandidateGenerator(extraSources = listOf(IntentDriftSource(registry()) { false }))
        assertTrue(
            clean.generate(PipelineInput(nowMs = now))
                .none { it.ruleId.startsWith("intent-drift:") },
        )
    }

    // ------------------------------------- AC: traceable drift scenario (end to end)

    @Test
    fun `traceable drift scenario runs from registry to suggestions jsonl`() = runBlocking<Unit> {
        // 1. User confirms a constraint (with provenance evidence).
        val r = registry()
        val constraint = r.confirm(
            IntentKind.CONSTRAINT,
            "never delete files without approval",
            now - 100_000,
            listOf(ev("user-utterance-7", now - 100_000)),
        )
        // 2. While work is in progress, an inferred decision conflicts with it.
        val decision = r.infer(
            IntentKind.DECISION,
            "auto-clean the workspace hourly",
            now - 50_000,
            conflictsWith = setOf(constraint.id),
        )
        // 3. Scan is traceable: exact rule, both records, evidence refs.
        val findings = DriftDetector.scan(r, inProgress = true, nowMs = now)
        assertEquals(1, findings.size)
        val finding = findings[0]
        assertEquals(DriftDetector.RULE_CONSTRAINT_VIOLATION, finding.ruleId)
        assertEquals(setOf(constraint.id, decision.id), finding.involvedIntentIds.toSet())

        // 4. The same finding flows through the real Stage 2 pipeline into jsonl.
        val dir = Files.createTempDirectory("intent-drift").toFile()
        try {
            val pipeline = buildPipeline(
                permissions = ContextPermissionRegistry(),
                logDir = dir,
                config = EngineConfig(),
                generator = CandidateGenerator(
                    extraSources = listOf(IntentDriftSource(r) { true }),
                ),
                hourOf = { 12 },
            )
            val decisions = pipeline.step(PipelineInput(nowMs = now))
            assertEquals(1, decisions.size, "exactly the drift candidate")
            val surfaced = decisions[0]
            assertEquals(
                "intent-drift:${DriftDetector.RULE_CONSTRAINT_VIOLATION}",
                surfaced.ruleId,
            )
            assertTrue(surfaced.evidenceRefs.any { it.id == constraint.id })
            assertTrue(surfaced.evidenceRefs.any { it.id == decision.id })

            val rows = SuggestionLog(dir).readAll()
            assertEquals(1, rows.size, "every decision persisted")
            val row = rows[0]
            assertEquals(
                "intent-drift:${DriftDetector.RULE_CONSTRAINT_VIOLATION}",
                str(row, "rule"),
            )
            val ids = evidenceIds(row).toSet()
            assertTrue(constraint.id in ids, "jsonl row cites the constraint")
            assertTrue(decision.id in ids, "jsonl row cites the conflicting decision")
            // Trace complete: finding → candidate → decision → audit row, same ids.
            assertEquals(finding.involvedIntentIds.toSet(), ids)
        } finally {
            dir.deleteRecursively()
        }
    }
}
