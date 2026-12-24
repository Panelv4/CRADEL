package dev.phoneagent.agent

import com.sun.net.httpserver.HttpServer
import dev.phoneagent.actions.Action
import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.LlmFailure
import dev.phoneagent.llm.OpenAiCompatBackend
import dev.phoneagent.policy.ActionDecision
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.PolicyEngine
import dev.phoneagent.policy.PolicyGate
import dev.phoneagent.recovery.ProviderRetryPolicy
import dev.phoneagent.service.GuardedActionRunner
import dev.phoneagent.tools.NativeTool
import dev.phoneagent.tools.ToolRegistry
import dev.phoneagent.tools.ToolResult
import dev.phoneagent.tools.ToolRouter
import dev.phoneagent.tools.ToolSpec
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regressions from the third real-device audit log. */
class DeviceLog3RegressionTest {

    private fun screen(hash: String, pkg: String = "com.example") =
        Observation(pkg, "Main", "n138 Button \"Next\" tap", hash, 1, false)

    private class Scripted(private val reply: String) : LlmBackend {
        var calls = 0
        override val description = "fake"
        override suspend fun complete(
            messages: List<ChatMessage>,
            temperature: Double,
            maxTokens: Int,
        ): ChatCompletionResponse {
            calls++
            return ChatCompletionResponse(
                choices = listOf(ChatCompletionResponse.Choice(message = ChatMessage.assistant(reply))),
            )
        }
    }

    // (a) zero-LLM open

    @Test
    fun `plain open command finishes with no model call`() = runTest {
        val registry = ToolRegistry()
        registry.register(object : NativeTool {
            override val spec = ToolSpec(
                name = "open_app", description = "open", parametersSchema = "{}",
                requiredParams = emptyList(), sideEffect = true,
            )
            override suspend fun invoke(args: Map<String, Any?>): ToolResult = ToolResult.Success(
                data = mapOf("handedOff" to true, "label" to "WhatsApp"),
                summary = "Launched WhatsApp.",
            )
        })
        val backend = Scripted("""{"action":"done","params":{"summary":"x"}}""")
        val runner = GuardedActionRunner(
            PolicyGate.Permissive, ApprovalHandler.DenyAll,
            execute = { "OK" }, currentObservation = { null },
            tools = ToolRouter(registry = registry, choose = { null }, tier3 = { "OK" }),
        )
        val loop = AgentLoop(
            backend, { screen("h") }, runner,
            LoopConfig(task = "open WhatsApp", maxSteps = 5, maxRuntimeMs = 60_000),
            options = AgentLoopOptions(finishSingleNativeCommand = true),
        )
        val outcome = loop.run()

        assertTrue(outcome.toString(), outcome is RunOutcome.Success)
        assertEquals(0, backend.calls)
        assertEquals(1, loop.state.value.steps.size)
    }

    @Test
    fun `only a bare open command qualifies`() {
        assertEquals("WhatsApp", SingleCommand.plainOpenTarget("please open WhatsApp app."))
        assertEquals("camera", SingleCommand.plainOpenTarget("Hey Cradel, open the camera"))
        for (task in listOf(
            "open whatsapp and say hi", "open chrome then search news",
            "open youtube in incognito", "send hi on whatsapp",
        )) assertNull(task, SingleCommand.plainOpenTarget(task))
    }

    // (b) repeated taps

    private suspend fun tapRun(hashes: List<String>): Pair<RunOutcome, Int> {
        var reads = 0
        var executed = 0
        val outcome = AgentLoop(
            Scripted("""{"action":"tap_node","params":{"node_id":"n138"}}"""),
            { screen(hashes[reads++ % hashes.size]) },
            { executed++; "OK" },
            LoopConfig(task = "go", maxSteps = 20, maxRuntimeMs = 60_000),
            options = AgentLoopOptions(delayAfterActionMs = 0),
        ).run()
        return outcome to executed
    }

    @Test
    fun `same tap on a stuck screen runs once and then stops`() = runTest {
        val (outcome, executed) = tapRun(listOf("same"))
        assertTrue(outcome.toString(), "n138 kept being repeated" in outcome.toString())
        assertEquals(1, executed)
    }

    @Test
    fun `tap oscillating between two screens is stopped`() = runTest {
        // Each step reads before and after: A,B / B,A gives A↔B on consecutive steps.
        val (outcome, executed) = tapRun(listOf("A", "B", "B", "A"))
        assertTrue(outcome.toString(), "n138 kept being repeated" in outcome.toString())
        assertTrue("executed=$executed", executed <= 3)
    }

    // (c) HTTP 429

    @Test
    fun `inline retry only for short waits`() {
        fun wait(header: String?, body: String) = ProviderRetryPolicy.inlineRetryMs(
            header?.let { mapOf("retry-after" to it) }.orEmpty(), body, 0L,
        )
        assertEquals(2_000L, wait("2", ""))
        assertEquals(2_500L, wait(null, "Rate limit reached. Please try again in 2.5s."))
        assertNull(wait("30", "try again in 1s"))
        assertNull(wait(null, "try again in 1m2s"))
        assertNull(wait(null, "rate limited"))
        assertNull(wait("1", "insufficient_quota"))
    }

    private fun serve(failures: Int, retryAfter: String, block: suspend (OpenAiCompatBackend) -> Unit): Int {
        var hits = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val limited = ++hits <= failures
            val body = if (limited) {
                """{"error":{"message":"Rate limit reached"}}"""
            } else {
                """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
            }.toByteArray()
            if (limited) exchange.responseHeaders.add("Retry-After", retryAfter)
            exchange.sendResponseHeaders(if (limited) 429 else 200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/v1"
            runBlocking { block(OpenAiCompatBackend(url, null, "m", localOnly = true)) }
        } finally {
            server.stop(0)
        }
        return hits
    }

    private suspend fun status(backend: OpenAiCompatBackend): Int = try {
        backend.complete(listOf(ChatMessage.user("hi")), 0.0, 8)
        200
    } catch (h: LlmFailure.Http) {
        h.code
    }

    @Test
    fun `a short 429 is retried exactly once`() {
        assertEquals(2, serve(failures = 1, retryAfter = "1") { assertEquals(200, status(it)) })
        assertEquals(2, serve(failures = 9, retryAfter = "1") { assertEquals(429, status(it)) })
        assertEquals(1, serve(failures = 9, retryAfter = "60") { assertEquals(429, status(it)) })
    }

    // (d) approvals

    private fun decide(action: Action, o: Observation, fast: Boolean = false, task: String = "") =
        PolicyEngine(PolicyEngine.PolicyConfig(fastMode = fast, taskText = task)).checkAction(action, o)

    @Test
    fun `open alarm and whatsapp prefill never prompt by default`() {
        for (pkg in listOf("com.whatsapp", "com.android.settings", "com.phonepe.app")) {
            for (action in listOf(
                Action.OpenApp("WhatsApp"),
                Action.SetAlarm(7, 0, null),
                Action.SendWhatsApp("+918198896930", "hi"),
            )) {
                assertEquals("$pkg ${action.name}", ActionDecision.Allow, decide(action, screen("h", pkg)))
            }
        }
    }

    @Test
    fun `auto-approve skips requested prompts but not money`() {
        val o = screen("h")
        val sms = Action.SendSms("+918198896930", "hi")
        assertTrue(decide(sms, o) is ActionDecision.RequireApproval)
        assertEquals(ActionDecision.Allow, decide(sms, o, fast = true))
        val link = Action.OpenUrl("https://example.com")
        assertEquals(ActionDecision.Allow, decide(link, o, fast = true, task = "open https://example.com"))
        assertTrue(decide(link, o, fast = true) is ActionDecision.RequireApproval)
        assertTrue(decide(sms, screen("h", "com.phonepe.app"), fast = true) is ActionDecision.RequireApproval)
        val pay = screen("h").copy(treeText = "n1 Button \"Pay now\" tap")
        assertTrue(decide(Action.TapNode("n1"), pay, fast = true) !is ActionDecision.Allow)
    }
}
