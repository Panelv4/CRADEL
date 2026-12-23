package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.observation.UiNode
import dev.phoneagent.observation.UiNoiseFilter
import dev.phoneagent.policy.ActionDecision
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.PolicyEngine
import dev.phoneagent.policy.PolicyGate
import dev.phoneagent.service.GuardedActionRunner
import dev.phoneagent.tools.NativeTool
import dev.phoneagent.tools.ToolRegistry
import dev.phoneagent.tools.ToolResult
import dev.phoneagent.tools.ToolRouter
import dev.phoneagent.tools.ToolSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regressions from the second real-device audit log. */
class DeviceLog2RegressionTest {

    private fun screen(pkg: String, tree: String, password: Boolean = false) =
        Observation(pkg, "Main", tree, "h", 3, false, passwordFieldPresent = password)

    private fun decide(action: Action, observation: Observation, fast: Boolean = false) =
        PolicyEngine(PolicyEngine.PolicyConfig(fastMode = fast)).checkAction(action, observation)

    private fun rule(d: ActionDecision) = (d as? ActionDecision.RequireApproval)?.rule

    private val loginText = "n1 TextView \"Enter password to log in\""

    @Test
    fun `system chrome and own UI password words raise no auth approval`() {
        for (pkg in listOf("com.android.systemui", "dev.phoneagent")) {
            assertEquals(ActionDecision.Allow, decide(Action.Tap(5, 5), screen(pkg, loginText)))
            assertEquals(ActionDecision.Allow, decide(Action.TypeText("hello"), screen(pkg, loginText)))
        }
        // A real app's login screen still asks, and password fields are still denied.
        assertEquals("screen.auth-typing", rule(decide(Action.TypeText("x"), screen("com.example", loginText))))
        assertTrue(
            decide(Action.TypeText("x"), screen("com.example", loginText, password = true), fast = true)
                is ActionDecision.Deny,
        )
    }

    @Test
    fun `native tools are not gated on password words`() {
        val o = screen("com.example", loginText)
        assertEquals(ActionDecision.Allow, decide(Action.OpenApp("Chrome"), o))
        assertEquals(ActionDecision.Allow, decide(Action.SetAlarm(7, 0, null), o))
        assertEquals("send.tool", rule(decide(Action.SendWhatsApp("+918198896930", "hi"), o)))
        assertEquals("send.tool", rule(decide(Action.SendSms("+918198896930", "hi"), o)))
    }

    @Test
    fun `fast mode approves routine sends but not money or links`() {
        val send = Action.SendWhatsApp("+918198896930", "hi")
        val chat = screen("com.whatsapp", "n1 TextView \"Chats\"")
        assertEquals(ActionDecision.Allow, decide(send, chat, fast = true))
        assertTrue(decide(send, chat) is ActionDecision.RequireApproval)
        assertTrue(decide(send, screen("com.phonepe.app", "n1 TextView \"Home\""), fast = true)
            is ActionDecision.RequireApproval)
        assertTrue(decide(Action.OpenUrl("https://example.com"), chat, fast = true)
            is ActionDecision.RequireApproval)
    }

    @Test
    fun `whatsapp handoff ends the run after one tool-only model call`() = runTest {
        var calls = 0
        var observed = 0
        var sentTree = ""
        val backend = object : LlmBackend {
            override val description = "fake"
            override suspend fun complete(
                messages: List<ChatMessage>,
                temperature: Double,
                maxTokens: Int,
            ): ChatCompletionResponse {
                calls++
                sentTree = messages.toString()
                val reply = """{"action":"send_whatsapp","params":{"recipient":"+918198896930","message":"hi"}}"""
                return ChatCompletionResponse(
                    choices = listOf(ChatCompletionResponse.Choice(message = ChatMessage.assistant(reply))),
                )
            }
        }
        val registry = ToolRegistry()
        registry.register(object : NativeTool {
            override val spec = ToolSpec(
                name = "send_whatsapp", description = "send", parametersSchema = "{}",
                requiredParams = emptyList(), sideEffect = true,
            )
            override suspend fun invoke(args: Map<String, Any?>): ToolResult = ToolResult.Success(
                data = mapOf("handedOff" to true),
                summary = "WhatsApp opened a chat — message prefilled; the user must tap send.",
            )
        })
        val observation = screen("com.whatsapp", "n1 ImageButton \"Send\" tap")
        val runner = GuardedActionRunner(
            PolicyGate.Permissive, ApprovalHandler.AllowAll,
            execute = { "OK" }, currentObservation = { observation },
            tools = ToolRouter(registry = registry, choose = { null }, tier3 = { "OK" }),
        )
        val outcome = AgentLoop(
            backend, { observed++; observation }, runner,
            LoopConfig(task = "send a whatsapp to +918198896930 saying hi", maxSteps = 6, maxRuntimeMs = 60_000),
        ).run()

        assertTrue(outcome.toString(), outcome is RunOutcome.Success)
        assertEquals(1, calls)
        assertEquals(0, observed)
        assertTrue("ImageButton" !in sentTree)
    }

    @Test
    fun `prefilled message does not ask to type the body again`() {
        val order = ActionOrder(TaskSlots.parse("r", "send a whatsapp to Ritu saying hi"))
        val tree = "n1 ImageButton \"Send\" tap"
        assertTrue(order.block(Action.TapNode("n1"), tree) != null)
        order.markPrefilled()
        assertNull(order.block(Action.TapNode("n1"), tree))
    }

    @Test
    fun `message body drops the app suffix and honorifics`() {
        fun body(task: String) = TaskSlots.parse("r", task).body
        assertEquals("hi", body("send a message to Ritu didi hi on WhatsApp"))
        assertEquals("hi", body("message Ravi ji hi on whatsapp."))
        assertEquals("hi", body("send a message to my didi saying hi on WhatsApp"))
        assertNull(body("send a message to didi on WhatsApp"))
    }

    @Test
    fun `prompt tree drops noise and stays capped`() {
        val tree = buildString {
            appendLine("""n0 TextView "12:45" [0,0][9,9]""")
            appendLine("""n1 ImageView [0,0][9,9]""")
            appendLine("""  n2 Button "Send" #send_btn [0,0][9,9] tap""")
            repeat(200) { appendLine("""n${it + 3} TextView "old message number $it" [0,0][9,9]""") }
        }
        val compact = PromptBuilder.compactTree(tree)
        assertTrue(compact.length <= PromptBuilder.MAX_SCREEN_CHARS)
        assertTrue(compact.startsWith("""n2 Button "Send" tap"""))
        assertTrue("12:45" !in compact && "n1 ImageView" !in compact)
        assertTrue("number 199" in compact)
    }

    @Test
    fun `unfocused system and own windows are dropped`() {
        fun root(pkg: String) = UiNode(nodeId = pkg, className = "View", packageName = pkg)
        val roots = listOf(root("com.android.systemui"), root("com.whatsapp"), root("dev.phoneagent"))
        fun kept(focused: String?) =
            UiNoiseFilter.filterRoots(roots, "dev.phoneagent", focused).map { it.packageName }
        assertEquals(listOf("com.whatsapp"), kept("com.whatsapp"))
        assertEquals(listOf("com.android.systemui", "com.whatsapp"), kept("com.android.systemui"))
    }
}
