package dev.phoneagent.desktop.suggest

import dev.phoneagent.desktop.context.ContextPermission
import dev.phoneagent.desktop.context.ContextPermissionRegistry
import dev.phoneagent.desktop.context.ContextRecord
import dev.phoneagent.desktop.context.ContextPayload
import dev.phoneagent.desktop.context.SharePolicy
import dev.phoneagent.desktop.proactive.EngineConfig
import dev.phoneagent.desktop.proactive.OutcomeKind
import dev.phoneagent.desktop.proactive.PipelineInput
import dev.phoneagent.desktop.proactive.ReasonCode
import dev.phoneagent.desktop.proactive.buildPipeline
import java.io.BufferedReader
import java.io.StringReader
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * CHECKPOINT 4 gate (directive §8): text-first surface with enforced wording
 * (specific / evidence-based / asks before acting), the full command set,
 * pause+mute+quiet-hours+frequency controls, and — above all — AC5: accept
 * prepares a proposal that ALWAYS requires approval and can never execute.
 */
class SuggestionSurfaceTest {

    private var now = 1_700_000_000_000L
    private val registry = ContextPermissionRegistry()

    private fun taskRecord(): ContextRecord = ContextRecord(
        providerId = "task_state",
        payload = ContextPayload.TaskState("tap buy", 3, "running", "shop.local"),
        observedAtMs = now,
        ttlMs = 60_000,
        sharePolicy = SharePolicy.LOCAL_ONLY,
    )

    private fun pipeline(
        config: EngineConfig = EngineConfig(),
        hour: Int = 12,
    ): OpportunityPipelineHolder {
        registry.set(ContextPermission("task_state", observe = true))
        val dir = Files.createTempDirectory("sug-surface").toFile()
        val pipeline = buildPipeline(
            permissions = registry,
            logDir = dir,
            config = config,
            hourOf = { hour },
        )
        return OpportunityPipelineHolder(pipeline, dir)
    }

    private class OpportunityPipelineHolder(
        val pipeline: dev.phoneagent.desktop.proactive.OpportunityPipeline,
        val dir: java.io.File,
    )

    private fun controller(
        config: SurfaceConfig = SurfaceConfig(),
        hour: Int = 12,
        holder: OpportunityPipelineHolder = pipeline(),
    ): SuggestionSurfaceController = SuggestionSurfaceController(
        pipeline = holder.pipeline,
        config = config,
        hourOf = { hour },
        nowMs = { now },
    )

    private fun input(): PipelineInput =
        PipelineInput(nowMs = now, context = listOf(taskRecord()))

    // ---------------------------------------------------------------- parsing

    @Test
    fun `command parser covers the full §8 verb set`() {
        assertEquals(SuggestionCommand.Accept("s1"), SuggestionCommands.parse("accept s1"))
        assertEquals(SuggestionCommand.Accept(null), SuggestionCommands.parse("a"))
        assertEquals(SuggestionCommand.Dismiss(null), SuggestionCommands.parse("dismiss"))
        assertEquals(SuggestionCommand.Defer(null), SuggestionCommands.parse("defer"))
        assertEquals(SuggestionCommand.Evidence(null), SuggestionCommands.parse("evidence"))
        assertEquals(SuggestionCommand.Why(null), SuggestionCommands.parse("why"))
        assertEquals(SuggestionCommand.FollowUp(null), SuggestionCommands.parse("follow-up"))
        assertEquals(SuggestionCommand.Pause, SuggestionCommands.parse("pause"))
        assertEquals(SuggestionCommand.Resume, SuggestionCommands.parse("resume"))
        assertEquals(SuggestionCommand.Mute(15), SuggestionCommands.parse("mute 15"))
        assertEquals(SuggestionCommand.Mute(null), SuggestionCommands.parse("mute"))
        assertEquals(SuggestionCommand.Unmute, SuggestionCommands.parse("unmute"))
        assertEquals(SuggestionCommand.ListSuggestions, SuggestionCommands.parse("list"))
        assertEquals(SuggestionCommand.Help, SuggestionCommands.parse("help"))
        assertEquals(SuggestionCommand.Quit, SuggestionCommands.parse("quit"))
        assertEquals(SuggestionCommand.Unknown("frobnicate"), SuggestionCommands.parse("frobnicate"))
        assertEquals(SuggestionCommand.Unknown(""), SuggestionCommands.parse("   "))
    }

    // -------------------------------------------------------- wording (AC2/3)

    @Test
    fun `rendered suggestion is specific evidence-based and asks before acting`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(holder = holder)
        val turn = c.step(input())
        assertEquals(1, turn.rendered.size, "controlled scenario surfaces one")
        val text = turn.rendered[0]
        assertTrue(text.contains("tap buy") || text.contains("No live evidence"), "specific title")
        assertTrue(text.contains("Evidence"), "evidence section present")
        assertTrue(text.contains("task_state"), "evidence ref cited")
        assertTrue(
            text.contains("nothing runs until you approve"),
            "must ask before acting (§8)",
        )
        assertFalse(text.contains("executed"), "no executed-language")
        holder.dir.deleteRecursively()
    }

    @Test
    fun `model candidate without evidence renders the pinned can't-find wording`() {
        val decision = dev.phoneagent.desktop.proactive.Decision(
            suggestionId = "sug-1", candidateId = "model:0", ruleId = "model-reasoning",
            category = "model", title = "Check retries", detail = "A retry pattern.",
            evidenceRefs = emptyList(),
            evidenceNote = dev.phoneagent.desktop.proactive.EvidenceAssessor.NO_EVIDENCE_NOTE,
            reasonCode = ReasonCode.SURFACED, score = 0.0, decidedAtMs = now, fromModel = true,
        )
        val text = SuggestionView.render(decision)
        assertTrue(text.contains("can't find evidence for this suggestion"))
        assertTrue(text.contains("nothing runs until you approve"))
    }

    // -------------------------------------------------- AC5: prepare-only

    @Test
    fun `accept prepares a proposal that always requires approval`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(holder = holder)
        val turn = c.step(input())
        assertEquals(1, turn.rendered.size)

        val response = c.handle("accept")
        val proposal = response.proposal
        assertNotNull(proposal, "accept must produce a proposal")
        assertTrue(proposal!!.requiresApproval, "AC5: approval is unconditional")
        assertTrue(response.text.contains("awaiting approval"), "says it plainly")
        assertTrue(response.text.contains("no action taken"), "says nothing ran")
        assertTrue(
            proposal.plan.any { it.contains("approval flow") },
            "plan routes through the existing approval flow",
        )
        assertNotNull(response.outcome)
        assertEquals(OutcomeKind.ACCEPTED, response.outcome!!.kind)
        assertTrue(holder.pipeline.tracker.isAccepted(proposal.suggestionId))
        // Structural AC5: this package imports no runner/surface/backend —
        // asserted at the source level in the gate check, behaviorally here:
        assertFalse(response.text.contains("done for you"), "no done-language")
        holder.dir.deleteRecursively()
    }

    @Test
    fun `dismiss feeds dismissal memory into the next pipeline pass`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(holder = holder)
        c.step(input())
        val response = c.handle("dismiss")
        assertEquals(OutcomeKind.DISMISSED, response.outcome!!.kind)

        val second = c.step(input())
        val duplicate = second.decisions.first { it.candidateId == "evidence-gap:task" }
        assertEquals(
            ReasonCode.SUPPRESSED_DISMISSED_BEFORE,
            duplicate.reasonCode,
            "dismissed candidate must be suppressed next pass",
        )
        holder.dir.deleteRecursively()
    }

    @Test
    fun `defer records DEFERRED without accepting`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(holder = holder)
        c.step(input())
        val response = c.handle("defer")
        assertEquals(OutcomeKind.DEFERRED, response.outcome!!.kind)
        assertFalse(holder.pipeline.tracker.isAccepted(response.outcome!!.suggestionId))
        holder.dir.deleteRecursively()
    }

    // ------------------------------------------------------- §8 controls

    @Test
    fun `pause and resume gate what is shown`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(holder = holder)
        c.handle("pause")
        assertTrue(c.isPaused())
        val held = c.step(input())
        assertTrue(held.rendered.isEmpty(), "paused ⇒ nothing shown")
        assertEquals(1, held.heldCount)
        c.handle("resume")
        val shown = c.step(input())
        // second pass: the same candidate is deduped by the engine…
        assertEquals(0, shown.rendered.size)
        assertEquals(0, shown.heldCount)
        holder.dir.deleteRecursively()
    }

    @Test
    fun `mute expires at the injected clock`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(holder = holder)
        c.handle("mute 5")
        assertNotNull(c.mutedUntil())
        assertEquals("muted", c.holdReason(now + 1_000))
        now += 6 * 60_000 // 6 minutes later
        assertNull(c.holdReason(now), "mute expired")
        c.handle("unmute")
        assertNull(c.mutedUntil())
        holder.dir.deleteRecursively()
    }

    @Test
    fun `quiet hours hold suggestions at the surface even when the engine surfaced them`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(config = SurfaceConfig(quietHours = setOf(23)), hour = 23, holder = holder)
        val turn = c.step(input())
        assertTrue(turn.rendered.isEmpty(), "quiet hours ⇒ held")
        assertEquals(1, turn.heldCount)
        assertEquals("quiet-hours", c.holdReason(now))
        holder.dir.deleteRecursively()
    }

    @Test
    fun `frequency control holds suggestions beyond the window maximum`() = kotlinx.coroutines.runBlocking<Unit> {
        // cooldown off so the engine does not mask the surface-level gate;
        // second pass adds a contract-drift candidate (new id) to be surfaced.
        val holder = pipeline(config = EngineConfig(cooldownMs = 0))
        val c = controller(config = SurfaceConfig(maxPerWindow = 1), holder = holder)
        val first = c.step(input())
        assertEquals(1, first.rendered.size, "first suggestion shows")

        val second = c.step(
            PipelineInput(
                nowMs = now,
                context = listOf(taskRecord()),
                contractFilesExpected = setOf("action-schema.json"),
                contractFilesPresent = emptySet(),
            ),
        )
        val surfaced = second.decisions.filter { it.reasonCode == ReasonCode.SURFACED }
        assertTrue(surfaced.isNotEmpty(), "engine surfaced the new candidate")
        assertTrue(second.rendered.isEmpty(), "surface held it at maxPerWindow=1")
        assertEquals(1, second.heldCount)
        assertEquals("frequency", c.holdReason(now))
        holder.dir.deleteRecursively()
    }

    // --------------------------------------------------- why / evidence / follow-up

    @Test
    fun `why and evidence answer from the decision record`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(holder = holder)
        c.step(input())
        val why = c.handle("why")
        assertTrue(why.text.contains("reason=surfaced"), why.text)
        assertTrue(why.text.contains("rule=evidence-gap"))
        val evidence = c.handle("evidence")
        assertTrue(evidence.text.contains("task_state"))
        assertTrue(evidence.text.contains("fresh"))
        holder.dir.deleteRecursively()
    }

    @Test
    fun `follow-up queues a signal merged into the next pass`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(holder = holder)
        c.step(input())
        val response = c.handle("follow-up")
        assertNotNull(response.followUpSignal)
        assertEquals(1, c.pendingFollowUps().size)
        val second = c.step(input())
        assertTrue(c.pendingFollowUps().isEmpty(), "queue drained into the pass")
        assertEquals(1, second.decisions.size, "pipeline consumed the merged input")
        holder.dir.deleteRecursively()
    }

    // ------------------------------------------------------------------- REPL

    @Test
    fun `repl drives why accept quit against a scripted stdin`() = kotlinx.coroutines.runBlocking<Unit> {
        val holder = pipeline()
        val c = controller(holder = holder)
        val turn = c.step(input())
        val out = StringBuilder()
        val repl = SuggestionRepl(
            controller = c,
            input = BufferedReader(StringReader("why\naccept\nquit\n")),
            output = out,
        )
        val code = repl.run(turn)
        assertEquals(0, code)
        val text = out.toString()
        assertTrue(text.contains("Suggestion sug-"), "rendered the suggestion")
        assertTrue(text.contains("reason=surfaced"), "why answer printed")
        assertTrue(text.contains("awaiting approval"), "accept printed the proposal")
        assertTrue(text.contains("bye"), "quit acknowledged")
        holder.dir.deleteRecursively()
    }

    @Test
    fun `unknown commands get a helpful reply not a crash`() {
        val c = controller()
        val response = c.handle("frobnicate")
        assertTrue(response.text.contains("unknown command"))
        assertFalse(response.quit)
        assertTrue(c.handle("help").text.contains("accept"))
        assertTrue(c.handle("quit").quit)
    }
}
