package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.LlmFailure
import dev.phoneagent.observation.UiEventOwnership
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.PolicyGate
import dev.phoneagent.service.GuardedActionRunner
import dev.phoneagent.tools.CONTACTS_PERMISSION_MESSAGE
import dev.phoneagent.tools.NativeTool
import dev.phoneagent.tools.ToolRegistry
import dev.phoneagent.tools.ToolResult
import dev.phoneagent.tools.ToolRouter
import dev.phoneagent.tools.ToolSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regressions for the four failures seen in real-device audit logs. */
class DeviceLogRegressionTest {

    private val screen = Observation("com.example", "Main", "n1 Button \"Go\" tap", "h1", 1, false)

    private fun tool(name: String) = object : NativeTool {
        override val spec = ToolSpec(
            name = name, description = name, parametersSchema = "{}",
            requiredParams = emptyList(), sideEffect = true,
        )
        override suspend fun invoke(args: Map<String, Any?>): ToolResult =
            ToolResult.Success(summary = "ran $name")
    }

    // 1. stale-screen

    @Test
    fun `native tools run even when the screen is stale`() = runTest {
        val registry = ToolRegistry()
        listOf("send_whatsapp", "send_sms", "search_contacts", "open_app", "set_alarm")
            .forEach { registry.register(tool(it)) }
        val router = ToolRouter(registry = registry, choose = { null }, tier3 = { "tier3" })
        val runner = GuardedActionRunner(
            PolicyGate.Permissive, ApprovalHandler.AllowAll,
            execute = { "tier3" },
            currentObservation = { screen },
            observationCurrent = { false },
            tools = router,
        )
        val actions = listOf(
            Action.SendWhatsApp("+919999911111", "hi"),
            Action.SendSms("+919999911111", "hi"),
            Action.SearchContacts("Mom"),
            Action.OpenApp("ChatGPT"),
            Action.SetAlarm(7, 0, null),
        )
        for (action in actions) {
            val result = runner.run(action)
            assertFalse("${action.name}: $result", result.contains("screen changed"))
        }
        // Coordinate/node actions keep the guard.
        assertTrue(runner.run(Action.TapNode("n1")).startsWith("BLOCKED: screen changed"))
    }

    @Test
    fun `own HUD redraws do not make the target stale but own activities do`() {
        val own = "dev.phoneagent"
        assertFalse(UiEventOwnership.staleForTarget(own, own, false, "android.widget.TextView"))
        assertFalse(UiEventOwnership.staleForTarget(own, own, true, "android.widget.LinearLayout"))
        assertTrue(UiEventOwnership.staleForTarget(own, own, true, "dev.phoneagent.MainActivity"))
        assertTrue(UiEventOwnership.staleForTarget("com.whatsapp", own, false, null))
        assertTrue(UiEventOwnership.staleForTarget(null, own, false, null))
    }

    // 2. speculative open_app

    @Test
    fun `speculative open only matches a plain app name`() {
        val tree = "n0 Button \"Say hello\" [0,0][10,10] tap"
        for (compound in listOf(
            "open chatgpt and say hello",
            "open chatgpt then type hi",
            "open maps, find cafes",
            "open youtube play despacito",
            "launch chrome to search news",
        )) {
            assertNull(compound, SpeculativeStart.propose(compound, tree))
        }
        for (app in listOf("ChatGPT", "Google Play Store", "Play Music", "Messages", "Phone")) {
            assertEquals(Action.OpenApp(app), SpeculativeStart.propose("open $app", tree))
        }
    }

    // 3. provider error after an action

    @Test
    fun `provider failure after an action reports the real cause`() = runTest {
        var calls = 0
        val backend = object : LlmBackend {
            override val description = "fake"
            override suspend fun complete(
                messages: List<ChatMessage>,
                temperature: Double,
                maxTokens: Int,
            ): ChatCompletionResponse {
                if (calls++ > 0) throw LlmFailure.Http(429, "Rate limit reached for model")
                val reply = """{"action":"tap_node","params":{"node_id":"n1"}}"""
                return ChatCompletionResponse(
                    choices = listOf(
                        ChatCompletionResponse.Choice(message = ChatMessage.assistant(reply)),
                    ),
                )
            }
        }
        val outcome = AgentLoop(
            backend, { screen }, { "OK" },
            LoopConfig(task = "tap go", maxSteps = 4, maxRuntimeMs = 60_000),
        ).run()

        val reason = (outcome as RunOutcome.Failed).reason
        assertTrue(reason, reason.startsWith("Provider unavailable after an action"))
        assertTrue(reason, "HTTP 429: Rate limit reached" in reason)
        // The audit's "(run finished)" line is built from the outcome's string form.
        assertTrue("HTTP 429" in outcome.toString())
    }

    // 4. contacts permission wording

    @Test
    fun `contacts permission message names CRADEL`() {
        assertEquals(
            "Grant Contacts permission to CRADEL (not WhatsApp/other apps) to resolve names.",
            CONTACTS_PERMISSION_MESSAGE,
        )
    }
}
