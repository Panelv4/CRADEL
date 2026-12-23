package dev.phoneagent.desktop.gui

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.desktop.StubSurface
import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.policy.ActionDecision
import dev.phoneagent.policy.PolicyGate
import dev.phoneagent.policy.RiskClass
import dev.phoneagent.policy.ScreenDecision
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Phase 1: the GUI controller talks to the real AgentLoop + GuardedActionRunner
 * chain. Doubles are limited to the LLM backend and the approval presenter —
 * never a second agent implementation, and never a fabricated run.
 */
class AgentRunControllerTest {

    @Test
    fun `blank or whitespace task is refused`() = runBlocking<Unit> {
        val backend = ScriptedBackend(listOf(DONE))
        withController(backend) { controller, _ ->
            assertFalse(controller.start(""))
            assertFalse(controller.start("   "))
            assertTrue(controller.phase.value is GuiPhase.Idle)
        }
    }

    @Test
    fun `settings line never includes the api key`() = runBlocking<Unit> {
        val settings = GuiRunSettings(apiKey = "sk-secret-value", model = "demo-model")
        withController(ScriptedBackend(listOf(DONE)), settings = settings) { controller, _ ->
            val line = controller.settingsLine()
            assertTrue(line.contains("demo-model"), line)
            assertFalse(line.contains("sk-secret-value"), line)
        }
    }

    @Test
    fun `scripted backend finishes successfully`() = runBlocking<Unit> {
        val backend = ScriptedBackend(listOf(TAP, DONE))
        val surface = StubSurface()
        withController(backend, surface = surface) { controller, _ ->
            assertTrue(controller.start("tap the switch"))
            val phase = awaitTerminal(controller)
            assertTrue(phase is GuiPhase.Finished, "phase was $phase")
            val finished = phase as GuiPhase.Finished
            assertTrue(finished.outcome is RunOutcome.Success, "outcome was ${finished.outcome}")
            assertEquals(0, finished.exitCode)
            assertTrue(surface.executed.any { it.contains("tap_node") }, surface.executed.toString())
            assertFalse(controller.isRunning)
            assertTrue(controller.activity.value.any { it.kind == ActivityEvent.Kind.OUTCOME })
            assertTrue(controller.activity.value.any { it.kind == ActivityEvent.Kind.AUDIT })
        }
    }

    @Test
    fun `fake presenter deny blocks the action`() = runBlocking<Unit> {
        val backend = ScriptedBackend(listOf(TAP, DONE))
        val surface = StubSurface()
        val presenter = ScriptedPresenter(answer = false)
        withController(
            backend,
            surface = surface,
            presenter = presenter,
            gate = tapRequiresApproval,
        ) { controller, _ ->
            assertTrue(controller.start("tap the switch"))
            val phase = awaitTerminal(controller)
            assertTrue(phase is GuiPhase.Finished || phase is GuiPhase.Failed, "phase was $phase")
            assertTrue(presenter.calls >= 1, "presenter was never asked")
            assertTrue(
                surface.executed.none { it.contains("tap_node") },
                "denied tap still reached the stub: ${surface.executed}",
            )
            assertTrue(
                controller.activity.value.any {
                    it.kind == ActivityEvent.Kind.APPROVAL && it.text.contains("denied")
                },
                controller.activity.value.toString(),
            )
        }
    }

    @Test
    fun `fake presenter approve lets the action through`() = runBlocking<Unit> {
        val backend = ScriptedBackend(listOf(TAP, DONE))
        val surface = StubSurface()
        val presenter = ScriptedPresenter(answer = true)
        withController(
            backend,
            surface = surface,
            presenter = presenter,
            gate = tapRequiresApproval,
        ) { controller, _ ->
            assertTrue(controller.start("tap the switch"))
            val phase = awaitTerminal(controller)
            assertTrue(phase is GuiPhase.Finished, "phase was $phase")
            assertTrue((phase as GuiPhase.Finished).outcome is RunOutcome.Success, "outcome was ${phase.outcome}")
            assertTrue(presenter.calls >= 1, "presenter was never asked")
            assertTrue(surface.executed.any { it.contains("tap_node") }, surface.executed.toString())
            assertTrue(
                controller.activity.value.any {
                    it.kind == ActivityEvent.Kind.APPROVAL && it.text.contains("granted")
                },
                controller.activity.value.toString(),
            )
        }
    }

    @Test
    fun `stop during a hanging model call yields StoppedByUser`() = runBlocking<Unit> {
        val backend = HangingBackend()
        withController(backend) { controller, _ ->
            assertTrue(controller.start("a long task"))
            assertFalse(controller.start("second"), "a second run must be refused while the first is active")
            withTimeout(10_000) { backend.entered.await() }
            controller.stop()
            val phase = awaitTerminal(controller)
            assertTrue(phase is GuiPhase.Finished, "phase was $phase")
            val finished = phase as GuiPhase.Finished
            assertEquals(RunOutcome.StoppedByUser, finished.outcome)
            assertEquals(130, finished.exitCode)
            assertFalse(controller.isRunning)
        }
    }

    @Test
    fun `backend failure surfaces Failed`() = runBlocking<Unit> {
        val backend = ThrowingBackend()
        withController(backend) { controller, _ ->
            assertTrue(controller.start("anything"))
            val phase = awaitTerminal(controller)
            when (phase) {
                is GuiPhase.Finished -> {
                    assertTrue(
                        phase.outcome is RunOutcome.Failed,
                        "expected Failed outcome, got ${phase.outcome}",
                    )
                    assertEquals(1, phase.exitCode)
                }
                is GuiPhase.Failed -> {
                    assertTrue(phase.message.contains("endpoint down"), phase.message)
                }
                else -> error("expected a failure phase, got $phase")
            }
        }
    }

    @Test
    fun `backend factory throw is GuiPhase Failed`() = runBlocking<Unit> {
        val audit = Files.createTempDirectory("craedel-gui-audit").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = AgentRunController(
            presenter = ApprovalPresenter.DenyAll,
            settings = { GuiRunSettings(auditDir = audit.absolutePath, maxSteps = 4) },
            scope = scope,
            backendFactory = { error("cannot construct backend") },
            gate = PolicyGate.Permissive,
        )
        try {
            assertTrue(controller.start("anything"))
            val phase = awaitTerminal(controller)
            assertTrue(phase is GuiPhase.Failed, "phase was $phase")
            assertTrue((phase as GuiPhase.Failed).message.contains("cannot construct backend"), phase.message)
        } finally {
            controller.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `panel constructs without a frame`() {
        val audit = Files.createTempDirectory("craedel-gui-audit").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = AgentRunController(
            presenter = ApprovalPresenter.DenyAll,
            settings = { GuiRunSettings(auditDir = audit.absolutePath) },
            scope = scope,
            backendFactory = { error("no backend") },
            gate = PolicyGate.Permissive,
        )
        val store = GuiSettingsStore(
            GuiRunSettings(
                auditDir = audit.absolutePath,
                wakeWord = false,
                floatingOrb = false,
                speakResults = false,
            ),
        )
        val panel = DesktopGuiPanel(controller, settingsStore = store)
        try {
            assertEquals("idle", panel.statusLabel.text)
            assertTrue(panel.runButton.isEnabled)
            assertFalse(panel.stopButton.isEnabled)
            assertFalse(panel.submitTask(), "empty field must not start a run")
        } finally {
            panel.shutdown()
            controller.shutdown()
            scope.cancel()
        }
    }

    // ------------------------------------------------------------------ helpers

    private class ScriptedBackend(private val replies: List<String>) : LlmBackend {
        var calls = 0
        override suspend fun complete(
            messages: List<ChatMessage>,
            temperature: Double,
            maxTokens: Int,
        ): ChatCompletionResponse {
            val reply = replies.getOrElse(calls) { replies.last() }
            calls += 1
            return ChatCompletionResponse(
                choices = listOf(
                    ChatCompletionResponse.Choice(message = ChatMessage.assistant(reply)),
                ),
            )
        }

        override val description: String = "scripted"
        override val lastFinishReason: String? = "stop"
        override val lastConstraintsSent: Boolean = true
    }

    private class HangingBackend : LlmBackend {
        val entered = CompletableDeferred<Unit>()
        override suspend fun complete(
            messages: List<ChatMessage>,
            temperature: Double,
            maxTokens: Int,
        ): ChatCompletionResponse {
            entered.complete(Unit)
            delay(Long.MAX_VALUE)
            error("hanging backend was not cancelled")
        }

        override val description: String = "hanging"
    }

    private class ThrowingBackend : LlmBackend {
        override suspend fun complete(
            messages: List<ChatMessage>,
            temperature: Double,
            maxTokens: Int,
        ): ChatCompletionResponse = throw RuntimeException("endpoint down")

        override val description: String = "throwing"
    }

    private class ScriptedPresenter(private val answer: Boolean) : ApprovalPresenter {
        var calls = 0
        override suspend fun request(
            risk: RiskClass,
            reason: String,
            detail: String,
        ): Boolean {
            calls += 1
            return answer
        }
    }

    private companion object {
        const val TAP =
            """{"thought":"tap the switch","action":"tap_node","params":{"node_id":"n1"}}"""
        const val DONE =
            """{"action":"done","params":{"summary":"switch tapped"}}"""

        val tapRequiresApproval: PolicyGate = object : PolicyGate {
            override fun checkScreen(observation: Observation) = ScreenDecision.Allow
            override fun checkAction(action: Action, observation: Observation) =
                if (action is Action.TapNode || action is Action.Tap) {
                    ActionDecision.RequireApproval(RiskClass.SENSITIVE, "confirm tap")
                } else {
                    ActionDecision.Allow
                }
        }

        suspend fun withController(
            backend: LlmBackend,
            surface: StubSurface = StubSurface(),
            presenter: ApprovalPresenter = ApprovalPresenter.DenyAll,
            gate: PolicyGate = PolicyGate.Permissive,
            settings: GuiRunSettings? = null,
            block: suspend (AgentRunController, StubSurface) -> Unit,
        ) {
            val audit = Files.createTempDirectory("craedel-gui-audit").toFile()
            val s = (settings ?: GuiRunSettings(maxSteps = 6)).copy(auditDir = audit.absolutePath)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val controller = AgentRunController(
                presenter = presenter,
                settings = { s },
                scope = scope,
                backendFactory = { backend },
                surfaceFactory = { surface },
                gate = gate,
            )
            try {
                block(controller, surface)
            } finally {
                controller.shutdown()
                scope.cancel()
            }
        }

        suspend fun awaitTerminal(controller: AgentRunController): GuiPhase =
            withTimeout(20_000) {
                val phase = controller.phase.first { it is GuiPhase.Finished || it is GuiPhase.Failed }
                // The phase is published from inside the run's coroutine, a moment
                // before that coroutine completes.
                while (controller.isRunning) delay(5)
                phase
            }
    }
}
