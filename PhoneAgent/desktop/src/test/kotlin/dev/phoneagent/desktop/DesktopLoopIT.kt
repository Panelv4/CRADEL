package dev.phoneagent.desktop

import dev.phoneagent.agent.AgentLoop
import dev.phoneagent.agent.LoopConfig
import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.actions.Action
import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.PolicyGate
import dev.phoneagent.service.GuardedActionRunner
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase B gate: the extracted brain boots end-to-end on a plain JVM inside the
 * desktop shell — loop, policy choke point, approvals, and contract-shaped
 * audit JSONL — with zero Android classes on the classpath.
 */
class DesktopLoopIT {

    /** Same scripted-reply recipe as AgentLoopTest (proven grammar). */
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

    @Test
    fun `scripted loop completes and writes contract-shaped audit jsonl`() = runTest {
        val backend = ScriptedBackend(
            listOf(
                """{"thought":"tap the switch","action":"tap_node","params":{"node_id":"n1"}}""",
                """{"action":"done","params":{"summary":"switch tapped"}}""",
            ),
        )
        val surface = StubSurface()
        val runner = GuardedActionRunner(
            gate = PolicyGate.Permissive,
            approvals = ApprovalHandler.AllowAll,
            execute = { action -> surface.execute(action) },
            currentObservation = { surface.lastObservation },
            taskId = { "it-task" },
        )
        val loop = AgentLoop(
            backend = backend,
            observer = surface,
            runner = runner,
            config = LoopConfig(task = "tap the switch", maxSteps = 6, maxRuntimeMs = 60_000),
        )

        val outcome = loop.run()
        assertTrue("outcome was $outcome", outcome is RunOutcome.Success)
        assertEquals("switch tapped", (outcome as RunOutcome.Success).summary)
        assertTrue("stub must have executed the tap", surface.executed.isNotEmpty())

        // Audit: one row per step + the terminal row, every key pinned to the contract.
        val snapshot = loop.state.value
        val runId = "it-run"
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
            result = "$outcome | ${snapshot.metrics.summary()}",
            providerId = "scripted",
            providerKind = "OPENAI_COMPAT",
        )
        val dir = Files.createTempDirectory("craedel-audit").toFile()
        val file = DesktopAudit.write(dir, runId, lines)

        val fileLines = file.readLines()
        assertEquals("step rows + end row", snapshot.steps.size + 1, fileLines.size)

        val first = Json.parseToJsonElement(fileLines.first()).jsonObject
        for (key in DesktopAudit.REQUIRED_KEYS) {
            assertTrue("step row missing contract key '$key'", first.containsKey(key))
        }
        assertEquals(runId, first.getValue("run").jsonPrimitive.content)
        assertEquals(snapshot.steps.first().index, first.getValue("step").jsonPrimitive.content.toInt())

        val last = Json.parseToJsonElement(fileLines.last()).jsonObject
        for (key in DesktopAudit.REQUIRED_KEYS) {
            assertTrue("end row missing contract key '$key'", last.containsKey(key))
        }
        assertEquals("end", last.getValue("decision").jsonPrimitive.content)
        assertTrue(last.getValue("action").jsonPrimitive.content.contains("run finished"))
    }

    @Test
    fun `denied policy never reaches the stub executor`() = runTest {
        val denyEverything = object : PolicyGate {
            override fun checkScreen(observation: dev.phoneagent.agent.Observation) =
                dev.phoneagent.policy.ScreenDecision.Allow
            override fun checkAction(action: Action, observation: dev.phoneagent.agent.Observation) =
                dev.phoneagent.policy.ActionDecision.Deny(
                    dev.phoneagent.policy.RiskClass.AUTH,
                    "no passwords on desktop",
                )
        }
        val surface = StubSurface()
        val executed = mutableListOf<Action>()
        val runner = GuardedActionRunner(
            gate = denyEverything,
            approvals = ApprovalHandler.AllowAll,
            execute = { action -> executed.add(action); "executed" },
            currentObservation = { surface.lastObservation },
        )
        // Seed a screen first: the choke point refuses to act blind, and that
        // refusal would mask the policy-deny assertion below.
        surface.observe()
        val result = runner.run(Action.TypeText("hunter2"))
        assertTrue(executed.isEmpty())
        assertTrue(result.startsWith("BLOCKED by policy"))
    }
}
