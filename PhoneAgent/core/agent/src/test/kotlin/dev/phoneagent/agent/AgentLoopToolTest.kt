package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.tools.ToolCandidate
import dev.phoneagent.tools.ToolResult
import dev.phoneagent.tools.asToolCall
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tier-1 tool layer ↔ loop contract:
 *  - a fully-handled tool step skips UI tree/screenshot observation (token/latency save),
 *  - Ambiguous pauses the run with numbered candidates instead of the model guessing,
 *  - tool-only mode runs without an Accessibility screen, but a screen REFUSAL still fails,
 *  - a blocked UI action on a synthetic screen forces a fresh observation next step.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopToolTest {

    private class ScriptedBackend(private val replies: List<String>) : LlmBackend {
        var calls = 0
        val prompts = mutableListOf<String>()
        override suspend fun complete(
            messages: List<ChatMessage>,
            temperature: Double,
            maxTokens: Int,
        ): ChatCompletionResponse {
            prompts.add(messages.joinToString("\n---\n") { it.content ?: "" })
            val reply = replies.getOrElse(calls) { replies.last() }
            calls += 1
            return ChatCompletionResponse(
                choices = listOf(ChatCompletionResponse.Choice(message = ChatMessage.assistant(reply))),
            )
        }

        override val description: String = "scripted"
        override val lastFinishReason: String? = "stop"
        override val lastConstraintsSent: Boolean = true
    }

    /** Counts every observer call; returns null (no screen) when [screenAvailable] is false. */
    private class CountingScreen(
        private val screenAvailable: Boolean = true,
        private val hashes: List<String> = listOf("h1", "h2", "h3"),
    ) : ScreenObserver {
        var reads = 0
        override suspend fun observe(): Observation? {
            reads += 1
            if (!screenAvailable) return null
            val hash = hashes.getOrElse(reads - 1) { hashes.last() }
            return Observation(
                packageName = "com.android.contacts",
                activityName = "PeopleActivity",
                treeText = "n1 Button \"Search\" tap",
                hash = hash,
                nodeCount = 2,
                truncated = false,
            )
        }
    }

    /**
     * Runner whose tool dispatches return typed [ToolResult]s; non-tool actions are
     * recorded as executed. `handlesNative` mirrors GuardedActionRunner(…, tools).
     */
    private class ToolRunner(
        private val toolOutcome: ToolResult,
        private val resultLine: String,
        val handles: Boolean = true,
    ) : ActionRunner {
        val actions = mutableListOf<Action>()
        override suspend fun run(action: Action): String {
            actions.add(action)
            return resultLine
        }

        override fun lastToolResult(): ToolResult? =
            if (actions.lastOrNull()?.asToolCall() != null) toolOutcome else null

        override fun handlesNative(): Boolean = handles
    }

    private fun config(task: String = "look up Mom's number", steps: Int = 6) = LoopConfig(
        task = task,
        maxSteps = steps,
        maxRuntimeMs = 60_000,
        historyKeepVerbatim = 2,
        loopAbortThreshold = 3,
    )

    private val searchReply =
        """{"thought":"native lookup","action":"search_contacts","params":{"query":"Mom"}}"""

    // ------------------------------------------------------------------ skip observation

    @Test
    fun `tier 1 success skips the next observation (no UI tree, no screenshot)`() = runTest {
        val backend = ScriptedBackend(
            listOf(
                searchReply,
                """{"thought":"found it","action":"done","params":{"summary":"Mom: +91 99999 11111"}}""",
            )
        )
        val screen = CountingScreen()
        val runner = ToolRunner(
            toolOutcome = ToolResult.Success(summary = "1 match: Mom +91 99999 11111"),
            resultLine = "OK: 1 match: Mom +91 99999 11111",
        )
        val outcome = AgentLoop(backend, screen, runner, config()).run()

        assertTrue("outcome was $outcome", outcome is RunOutcome.Success)
        assertEquals("backend calls", 2, backend.calls)
        // Step 1 observed once; step 2 ran on the synthetic tool context — zero reads.
        assertEquals("observer reads", 1, screen.reads)
        // The screen-less step's prompt must say so instead of showing a fake tree.
        assertTrue(backend.prompts.last().contains("native tool context"))
        assertFalse(backend.prompts.last().contains("n1 Button"))
    }

    @Test
    fun `UI action on a synthetic screen is blocked and forces re-observation`() = runTest {
        val backend = ScriptedBackend(
            listOf(
                searchReply,
                // Model tries to tap after the tool step — must be blocked, not executed.
                """{"thought":"tap","action":"tap_node","params":{"node_id":"n1"}}""",
                """{"thought":"give up","action":"done","params":{"summary":"could not continue"}}""",
            )
        )
        val screen = CountingScreen()
        val runner = ToolRunner(
            toolOutcome = ToolResult.Success(summary = "1 match"),
            resultLine = "OK: 1 match",
        )
        val outcome = AgentLoop(backend, screen, runner, config()).run()

        assertTrue("outcome was $outcome", outcome is RunOutcome.Success)
        assertEquals("backend calls", 3, backend.calls)
        // Step 1: read #1. Step 2: synthetic (blocked tap, no read). Step 3: re-observed → read #2.
        assertEquals("observer reads", 2, screen.reads)
        assertTrue(backend.prompts[2].contains("BLOCKED"))
        assertTrue(backend.prompts[2].contains("native tool context"))
        // The tap itself never reached the runner.
        assertEquals(1, runner.actions.size)
        assertTrue(runner.actions[0] is Action.SearchContacts)
    }

    // ------------------------------------------------------------------ Ambiguous

    @Test
    fun `ambiguous result pauses with numbered candidates and no second model call`() = runTest {
        val backend = ScriptedBackend(listOf(searchReply))
        val screen = CountingScreen()
        val runner = ToolRunner(
            toolOutcome = ToolResult.Ambiguous(
                prompt = "Mom has several numbers — which one?",
                candidates = listOf(
                    ToolCandidate("c1", "Mom", "+91 99999 11111"),
                    ToolCandidate("c2", "Mom", "+91 88888 22222"),
                ),
            ),
            resultLine = "AMBIGUOUS: Mom has several numbers — which one?",
        )
        val outcome = AgentLoop(backend, screen, runner, config()).run()

        assertTrue("outcome was $outcome", outcome is RunOutcome.NeedsInput)
        val question = (outcome as RunOutcome.NeedsInput).question
        assertTrue(question.contains("Mom has several numbers"))
        assertTrue(question.contains("1) Mom — +91 99999 11111"))
        assertTrue(question.contains("2) Mom — +91 88888 22222"))
        assertTrue(question.contains("Reply with the number of your choice."))
        // No second model call — the run waits for the human, it does not guess.
        assertEquals("backend calls", 1, backend.calls)
    }

    // ------------------------------------------------------------------ tool-only mode

    @Test
    fun `tool-only run succeeds without an accessibility screen`() = runTest {
        val backend = ScriptedBackend(
            listOf(
                searchReply,
                """{"thought":"done","action":"done","params":{"summary":"Mom: +91 99999 11111"}}""",
            )
        )
        val screen = CountingScreen(screenAvailable = false)
        val runner = ToolRunner(
            toolOutcome = ToolResult.Success(summary = "1 match: Mom +91 99999 11111"),
            resultLine = "OK: 1 match: Mom +91 99999 11111",
            handles = true,
        )
        val outcome = AgentLoop(backend, screen, runner, config()).run()

        assertTrue("outcome was $outcome", outcome is RunOutcome.Success)
        assertEquals(2, backend.calls)
        // Step 1 probed the screen once (null → tool context); step 2 ran on the
        // synthetic context without probing. No screen was ever collected.
        assertEquals(1, screen.reads)
    }

    @Test
    fun `screen refusal still fails the run even when tools are registered`() = runTest {
        val backend = ScriptedBackend(listOf(searchReply))
        val screen = CountingScreen(screenAvailable = false)
        val runner = ToolRunner(
            toolOutcome = ToolResult.Success(summary = "match"),
            resultLine = "OK: match",
            handles = true,
        )
        val outcome = AgentLoop(
            backend, screen, runner, config(),
            options = AgentLoopOptions(screenRefusal = { true }),
        ).run()

        assertTrue("outcome was $outcome", outcome is RunOutcome.Failed)
        assertTrue((outcome as RunOutcome.Failed).reason.contains("accessibility"))
        // The denylist/guard path never proceeds to the model.
        assertEquals(0, backend.calls)
    }

    // ------------------------------------------------------------------ typed failures

    @Test
    fun `precondition failure surfaces the exact reason and does not loop in tier 3`() = runTest {
        val backend = ScriptedBackend(
            listOf(
                """{"thought":"send","action":"send_sms","params":{"recipient":"Mom","message":"hi"}}""",
                """{"thought":"cannot","action":"fail","params":{"reason":"SMS permission missing"}}""",
            )
        )
        val screen = CountingScreen()
        val runner = ToolRunner(
            toolOutcome = ToolResult.PreconditionFailed(
                code = "PERMISSION_DENIED",
                message = "SEND_SMS permission is not granted.",
                recoverable = true,
            ),
            resultLine = "FAILED [PERMISSION_DENIED]: SEND_SMS permission is not granted. " +
                "(fix the condition, then retry)",
        )
        // Task text must not parse as MESSAGE/ALARM — otherwise NativeHotPath commits
        // an OpenApp before the model's first reply and the script never runs.
        val outcome = AgentLoop(backend, screen, runner, config(task = "say hi to Mom")).run()

        assertTrue("outcome was $outcome", outcome is RunOutcome.Failed)
        // The exact typed reason reached the model's history — not a generic tap failure.
        assertTrue(backend.prompts[1].contains("FAILED [PERMISSION_DENIED]"))
        assertTrue(backend.prompts[1].contains("SEND_SMS permission is not granted."))
        // Exactly one dispatch of the tool — never silently retried through the executor.
        assertEquals(1, runner.actions.size)
        assertTrue(runner.actions[0] is Action.SendSms)
    }

    @Test
    fun `handoff success still verifies because another app opened`() = runTest {
        val backend = ScriptedBackend(
            listOf(
                """{"thought":"open","action":"open_app","params":{"package":"com.whatsapp"}}""",
                """{"thought":"done","action":"done","params":{"summary":"WhatsApp opened"}}""",
            )
        )
        val screen = CountingScreen()
        val runner = ToolRunner(
            toolOutcome = ToolResult.Success(
                summary = "handed off to WhatsApp",
                data = mapOf("handedOff" to true),
            ),
            resultLine = "OK: handed off to WhatsApp",
        )
        val outcome = AgentLoop(backend, screen, runner, config(task = "open WhatsApp")).run()

        assertTrue("outcome was $outcome", outcome is RunOutcome.Success)
        // Step 1 verified (read #1 before + read #2 after); step 2 observed again → read #3.
        assertEquals("observer reads", 3, screen.reads)
    }
}
