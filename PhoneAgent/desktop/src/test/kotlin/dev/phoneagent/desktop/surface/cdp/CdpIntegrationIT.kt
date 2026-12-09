package dev.phoneagent.desktop.surface.cdp

import dev.phoneagent.agent.AgentLoop
import dev.phoneagent.agent.LoopConfig
import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.desktop.DesktopAudit
import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.PolicyGate
import dev.phoneagent.service.GuardedActionRunner
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase C end-to-end: the REAL loop + the REAL CDP surface against an
 * in-process DevTools endpoint. The model is scripted (tap_node → done), the
 * policy is the production gate, and success is a recorded mouse click at the
 * button's center — not a mock assertion. runBlocking (not runTest): the
 * surface performs real socket I/O whose timeouts must run in real time.
 */
class CdpIntegrationIT {

    /** Same scripted-reply recipe as DesktopLoopIT (proven grammar). */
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

    private lateinit var server: FakeCdpServer
    private lateinit var surface: CdpSurface

    @BeforeTest
    fun setUp() {
        server = FakeCdpServer()
        surface = CdpSurface(server.baseUrl)
    }

    @AfterTest
    fun tearDown() {
        surface.close()
        server.close()
    }

    @Test
    fun `loop taps the checkout button through the browser`() {
        val backend = ScriptedBackend(
            listOf(
                """{"thought":"tap the buy button","action":"tap_node","params":{"node_id":"n2"}}""",
                """{"action":"done","params":{"summary":"clicked buy"}}""",
            ),
        )
        val runner = GuardedActionRunner(
            gate = PolicyGate.Permissive,
            approvals = ApprovalHandler.AllowAll,
            execute = { action -> surface.execute(action) },
            currentObservation = { surface.lastObservation },
            taskId = { "cdp-it" },
        )
        val loop = AgentLoop(
            backend = backend,
            observer = surface,
            runner = runner,
            config = LoopConfig(task = "tap the buy button", maxSteps = 6, maxRuntimeMs = 60_000),
        )

        val outcome = runBlocking { loop.run() }
        assertTrue("outcome was $outcome", outcome is RunOutcome.Success)
        assertEquals("clicked buy", (outcome as RunOutcome.Success).summary)

        // The page actually received a click at the Buy-now center (160, 262).
        val pressed = server.mouseEvents.firstOrNull { it["type"] == "mousePressed" }
        assertTrue(pressed != null, "no mouse press reached the page")
        assertEquals("160", pressed!!["x"])
        assertEquals("262", pressed["y"])

        // The observation really came from the page script over CDP.
        assertTrue(server.evaluations.any { it.contains("location.href") })

        // Contract-shaped audit assembled post-run, exactly like DesktopLoopIT.
        val snapshot = loop.state.value
        val runId = "cdp-it-run"
        val lines = snapshot.steps.map { step ->
            DesktopAudit.stepLine(
                runId = runId,
                step = step,
                decision = "allow",
                risk = null,
                approval = null,
                policyExplain = null,
                providerId = "scripted",
                providerKind = "OPENAI_COMPAT",
            )
        } + DesktopAudit.endLine(
            runId = runId,
            stepCount = snapshot.stepCount,
            currentPackage = snapshot.currentPackage,
            result = "$outcome",
            providerId = "scripted",
            providerKind = "OPENAI_COMPAT",
        )
        val dir = Files.createTempDirectory("cdp-audit").toFile()
        val file = DesktopAudit.write(dir, runId, lines)
        val fileLines = file.readLines()
        assertEquals(snapshot.steps.size + 1, fileLines.size)
        val first = Json.parseToJsonElement(fileLines.first()).jsonObject
        for (key in DesktopAudit.REQUIRED_KEYS) {
            assertTrue("step row missing contract key '$key'", first.containsKey(key))
        }
        assertEquals(runId, first.getValue("run").jsonPrimitive.content)
    }
}
