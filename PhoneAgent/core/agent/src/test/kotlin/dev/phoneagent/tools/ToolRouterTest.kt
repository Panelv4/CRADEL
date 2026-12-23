package dev.phoneagent.tools

import dev.phoneagent.actions.Action
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tier routing contract: Tier 1 (registered native tools) wins over Tier 3
 * (the Accessibility executor), Tier 2 is a pass-through stub until connectors
 * exist, and typed outcomes reach the caller untouched.
 */
class ToolRouterTest {

    /** Minimal tool: preflight can be forced to fail, invoke returns a fixed result. */
    private class FakeTool(
        override val spec: ToolSpec,
        private val preflightResult: ToolResult? = null,
        private val invokeResult: ToolResult =
            ToolResult.Success(summary = "done", data = mapOf("k" to "v")),
    ) : NativeTool {
        val invoked = mutableListOf<Map<String, Any?>>()
        override suspend fun preflight(args: Map<String, Any?>): ToolResult? = preflightResult
        override suspend fun invoke(args: Map<String, Any?>): ToolResult {
            invoked.add(args)
            return invokeResult
        }
    }

    private fun spec(name: String, enabled: Boolean = true) = ToolSpec(
        name = name,
        description = "$name tool",
        parametersSchema = """{"type":"object"}""",
        enabled = enabled,
    )

    private fun registry(vararg tools: NativeTool): ToolRegistry {
        val r = ToolRegistry()
        tools.forEach { r.register(it) }
        return r
    }

    // ------------------------------------------------------------------ Tier 1 vs Tier 3

    @Test
    fun `registered tool action is dispatched by Tier 1, never Tier 3`() = runTest {
        val tool = FakeTool(spec("search_contacts"))
        var tier3Calls = 0
        val router = ToolRouter(registry(tool), tier3 = { tier3Calls++; "tier3 ran" })

        val line = router.dispatch(Action.SearchContacts("Mom"))

        assertEquals("OK: done", line)
        assertEquals("tier3 must not run", 0, tier3Calls)
        assertEquals(1, tool.invoked.size)
        assertEquals("Mom", tool.invoked[0]["query"])
        assertTrue(router.handles(Action.SearchContacts("Mom")))
        assertTrue(router.lastResult is ToolResult.Success)
    }

    @Test
    fun `non-tool action falls through Tier 2 stub to Tier 3`() = runTest {
        val tool = FakeTool(spec("search_contacts"))
        var tier3Calls = 0
        val router = ToolRouter(registry(tool), tier3 = { tier3Calls++; "tier3 ran" })

        val line = router.dispatch(Action.Tap(10, 20))

        assertEquals("tier3 ran", line)
        assertEquals(1, tier3Calls)
        assertFalse(router.handles(Action.Tap(10, 20)))
        // lastResult stays null for non-tool dispatches (no typed Tier-1 outcome).
        assertNull(router.lastResult)
    }

    @Test
    fun `Tier 2 connector handles before Tier 3 when wired`() = runTest {
        var tier3Calls = 0
        val router = ToolRouter(
            registry(FakeTool(spec("search_contacts"))),
            tier2 = Tier2Connector { action -> if (action is Action.Tap) "tier2 ran" else null },
            tier3 = { tier3Calls++; "tier3 ran" },
        )

        assertEquals("tier2 ran", router.dispatch(Action.Tap(1, 2)))
        assertEquals(0, tier3Calls)
    }

    @Test
    fun `FallbackRequired delegates cleanly to Tier 3`() = runTest {
        val tool = FakeTool(
            spec("set_alarm"),
            invokeResult = ToolResult.FallbackRequired("no alarm handler"),
        )
        var tier3Calls = 0
        val router = ToolRouter(registry(tool), tier3 = { tier3Calls++; "tier3 executed" })

        val line = router.dispatch(Action.SetAlarm(hour24 = 7, minute = 30))

        assertEquals("tier3 executed", line)
        assertEquals(1, tier3Calls)
        assertEquals(1, tool.invoked.size)
        // Typed outcome preserved for the loop (verify still runs for this step).
        assertTrue(router.lastResult is ToolResult.FallbackRequired)
    }

    @Test
    fun `PreconditionFailed surfaces the exact code and never reaches Tier 3`() = runTest {
        val tool = FakeTool(
            spec("send_whatsapp"),
            invokeResult = ToolResult.PreconditionFailed(
                ToolCodes.APP_NOT_INSTALLED, "WhatsApp is not installed.", recoverable = false,
            ),
        )
        var tier3Calls = 0
        val router = ToolRouter(registry(tool), tier3 = { tier3Calls++; "tier3 ran" })

        val line = router.dispatch(Action.SendWhatsApp("+911234567890", "hi"))

        assertTrue(line.contains("FAILED [APP_NOT_INSTALLED]"))
        assertTrue(line.contains("WhatsApp is not installed."))
        assertEquals(0, tier3Calls)
        assertTrue(router.lastResult is ToolResult.PreconditionFailed)
    }

    // ------------------------------------------------------------------ Ambiguous

    @Test
    fun `Ambiguous propagates untouched when no chooser is wired`() = runTest {
        val candidates = listOf(
            ToolCandidate("c1", "Mom", "+91 99999 11111"),
            ToolCandidate("c2", "Mom", "+91 88888 22222"),
        )
        val tool = FakeTool(
            spec("search_contacts"),
            invokeResult = ToolResult.Ambiguous("Which Mom?", candidates),
        )
        val router = ToolRouter(registry(tool), tier3 = { "tier3 ran" })

        val line = router.dispatch(Action.SearchContacts("Mom"))

        assertTrue(line.startsWith("AMBIGUOUS:"))
        assertTrue(line.contains("1) Mom — +91 99999 11111"))
        assertTrue(line.contains("2) Mom — +91 88888 22222"))
        val result = router.lastResult
        assertTrue(result is ToolResult.Ambiguous)
        assertEquals(2, (result as ToolResult.Ambiguous).candidates.size)
        assertEquals(1, tool.invoked.size)
    }

    @Test
    fun `chooser resolves Ambiguous with one bounded re-invoke`() = runTest {
        val candidates = listOf(
            ToolCandidate("c1", "Mom", "+91 99999 11111"),
            ToolCandidate("c2", "Mom", "+91 88888 22222"),
        )
        val tool = FakeTool(spec("search_contacts"))
        var invokeCount = 0
        val resolvingTool = object : NativeTool {
            override val spec = tool.spec
            override suspend fun invoke(args: Map<String, Any?>): ToolResult {
                invokeCount++
                return if (args["selected_candidate_id"] == null) {
                    ToolResult.Ambiguous("Which Mom?", candidates)
                } else {
                    ToolResult.Success(
                        summary = "using Mom at +91 88888 22222",
                        data = mapOf("number" to "+91 88888 22222"),
                    )
                }
            }
        }
        val router = ToolRouter(
            registry(resolvingTool),
            choose = { amb -> amb.candidates.first { it.id == "c2" } },
            tier3 = { "tier3 ran" },
        )

        val line = router.dispatch(Action.SearchContacts("Mom"))

        assertEquals("OK: using Mom at +91 88888 22222", line)
        // Exactly two invokes: original + one re-invoke with the chosen id — never a guess loop.
        assertEquals(2, invokeCount)
        assertTrue(router.lastResult is ToolResult.Success)
    }

    @Test
    fun `chooser returning null propagates Ambiguous`() = runTest {
        val tool = FakeTool(
            spec("search_contacts"),
            invokeResult = ToolResult.Ambiguous(
                "Which Mom?", listOf(ToolCandidate("c1", "Mom", null)),
            ),
        )
        val router = ToolRouter(
            registry(tool),
            choose = { null },
            tier3 = { "tier3 ran" },
        )

        val line = router.dispatch(Action.SearchContacts("Mom"))

        assertTrue(line.startsWith("AMBIGUOUS:"))
        assertTrue(router.lastResult is ToolResult.Ambiguous)
    }

    // ------------------------------------------------------------------ registry

    @Test
    fun `disabled tools are neither exposed nor dispatched`() = runTest {
        val disabled = FakeTool(spec("send_sms", enabled = false))
        val enabled = FakeTool(spec("search_contacts"))
        val reg = registry(disabled, enabled)

        assertEquals(listOf("search_contacts"), reg.enabledSchemas().map { it.name })
        assertFalse(reg.isEmpty())
        val result = reg.dispatch("send_sms", mapOf("recipient" to "x", "message" to "y"))
        assertTrue(result is ToolResult.PreconditionFailed)
        assertEquals(
            ToolCodes.UNSUPPORTED_ACTION,
            (result as ToolResult.PreconditionFailed).code,
        )
        assertEquals(0, disabled.invoked.size)
    }

    @Test
    fun `missing required params fail before invoke with INVALID_ARGUMENTS`() = runTest {
        val tool = FakeTool(
            ToolSpec(
                name = "send_sms",
                description = "sends",
                parametersSchema = """{"type":"object"}""",
                requiredParams = listOf("recipient", "message"),
            ),
        )
        val reg = registry(tool)

        val result = reg.dispatch("send_sms", mapOf("recipient" to "Mom"))

        assertTrue(result is ToolResult.PreconditionFailed)
        val failed = result as ToolResult.PreconditionFailed
        assertEquals(ToolCodes.INVALID_ARGUMENTS, failed.code)
        assertTrue(failed.message.contains("message"))
        assertEquals(0, tool.invoked.size)
    }

    @Test
    fun `enabledSchemas exposes the contract fields the prompt needs`() {
        val reg = registry(
            FakeTool(
                ToolSpec(
                    name = "send_sms",
                    description = "Send an SMS via SmsManager",
                    parametersSchema = """{"type":"object","properties":{}}""",
                    requiredParams = listOf("recipient", "message"),
                    requiredPermissions = listOf("SEND_SMS"),
                    sideEffect = true,
                ),
            ),
        )

        val s = reg.enabledSchemas().single()
        assertEquals("send_sms", s.name)
        assertEquals(listOf("recipient", "message"), s.requiredParams)
        assertEquals(listOf("SEND_SMS"), s.requiredPermissions)
        assertTrue(s.sideEffect)
        assertNotNull(s.parametersSchema)
    }

    @Test
    fun `preflight failure is returned before invoke runs`() = runTest {
        val tool = FakeTool(
            spec("search_contacts"),
            preflightResult = ToolResult.PreconditionFailed(
                ToolCodes.PERMISSION_DENIED, "READ_CONTACTS not granted.", recoverable = true,
            ),
        )
        val router = ToolRouter(registry(tool), tier3 = { "tier3 ran" })

        val pre = router.preflight(Action.SearchContacts("Mom"))

        assertTrue(pre is ToolResult.PreconditionFailed)
        assertEquals(ToolCodes.PERMISSION_DENIED, (pre as ToolResult.PreconditionFailed).code)
        assertNull(router.preflight(Action.Tap(1, 2)))
        assertEquals(0, tool.invoked.size)
    }
}
