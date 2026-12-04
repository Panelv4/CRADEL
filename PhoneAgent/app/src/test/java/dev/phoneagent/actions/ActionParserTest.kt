package dev.phoneagent.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionParserTest {

    private fun ok(raw: String): ActionParser.Parsed {
        val r = ActionParser.parse(raw)
        assertTrue("expected Ok but was $r", r is ActionParser.Result.Ok)
        return (r as ActionParser.Result.Ok).value
    }

    private fun err(raw: String): String {
        val r = ActionParser.parse(raw)
        assertTrue("expected Error but was $r", r is ActionParser.Result.Error)
        return (r as ActionParser.Result.Error).message
    }

    @Test
    fun `parses the canonical tap_node action`() {
        val p = ok("""{"thought":"tap wifi","action":"tap_node","params":{"node_id":"n3"}}""")
        assertEquals("tap wifi", p.thought)
        assertEquals(Action.TapNode("n3"), p.action)
    }

    @Test
    fun `strips markdown fences and leading prose`() {
        val raw = """
            Sure, here is the next step:
            ```json
            {"thought":"ok","action":"tap","params":{"x":100,"y":200}}
            ```
        """.trimIndent()
        assertEquals(Action.Tap(100, 200), ok(raw).action)
    }

    @Test
    fun `accepts numeric strings and alternate key names`() {
        val p = ok("""{"action":"tap","params":{"x":"540","y":"860"}}""")
        assertEquals(Action.Tap(540, 860), p.action)
    }

    @Test
    fun `normalizes node id spellings`() {
        assertEquals(Action.TapNode("n7"), ok("""{"action":"tap_node","params":{"node":"#n7"}}""").action)
        assertEquals(Action.TapNode("n7"), ok("""{"action":"tap_node","params":{"element":"N7"}}""").action)
        assertEquals(Action.TapNode("n7"), ok("""{"action":"tap_node","params":{"id":"7"}}""").action)
    }

    @Test
    fun `accepts params flattened at the top level`() {
        val p = ok("""{"action":"swipe","x1":10,"y1":900,"x2":10,"y2":200}""")
        assertEquals(Action.Swipe(10, 900, 10, 200, 300), p.action)
    }

    @Test
    fun `type_text keeps text verbatim including newlines and quotes`() {
        val p = ok("""{"action":"type_text","params":{"text":"line1\nline2 \"quoted\""}}""")
        assertEquals(Action.TypeText("line1\nline2 \"quoted\"", null), p.action)
    }

    @Test
    fun `press normalizes button aliases`() {
        assertEquals(Action.Press("back"), ok("""{"action":"press","params":{"button":"Go Back"}}""").action)
        assertEquals(Action.Press("recents"), ok("""{"action":"press","params":{"key":"overview"}}""").action)
    }

    @Test
    fun `scroll defaults direction and clamps amount`() {
        val p = ok("""{"action":"scroll","params":{"amount":99}}""")
        val scroll = p.action as Action.Scroll
        assertEquals("down", scroll.direction)
        assertEquals(10, scroll.amount)
    }

    @Test
    fun `wait is clamped to a sane window`() {
        assertEquals(Action.Wait(100), ok("""{"action":"wait","params":{"ms":1}}""").action)
        assertEquals(Action.Wait(10_000), ok("""{"action":"wait","params":{"ms":999999}}""").action)
    }

    @Test
    fun `done and fail carry their message`() {
        assertEquals(Action.Done("all good"), ok("""{"action":"done","params":{"summary":"all good"}}""").action)
        assertEquals(Action.Fail("no wifi"), ok("""{"action":"fail","params":{"reason":"no wifi"}}""").action)
    }

    @Test
    fun `open_url rejects non-http schemes`() {
        assertTrue(err("""{"action":"open_url","params":{"url":"file:///etc/passwd"}}""")
            .contains("http(s)"))
    }

    @Test
    fun `unknown action lists the valid vocabulary`() {
        val message = err("""{"action":"tap_twice","params":{}}""")
        assertTrue(message.contains("tap_node"))
        assertTrue(message.contains("not a valid action"))
    }

    @Test
    fun `missing action is reported clearly`() {
        assertTrue(err("""{"thought":"hmm"}""").contains("Missing"))
    }

    @Test
    fun `missing required params name the action`() {
        assertTrue(err("""{"action":"tap","params":{"x":1}}""").contains("x"))
        assertTrue(err("""{"action":"tap_node","params":{}}""").contains("node_id"))
    }

    @Test
    fun `empty and prose-only responses are rejected`() {
        assertTrue(err("").contains("Empty"))
        assertTrue(err("I will now tap the button.").contains("No JSON"))
    }

    @Test
    fun `braces inside strings do not break extraction`() {
        val p = ok("""{"thought":"the label says {weird}","action":"done","params":{"summary":"ok"}}""")
        assertEquals(Action.Done("ok"), p.action)
    }

    @Test
    fun `truncated json is reported as cut off, not as missing`() {
        val message = err("""{"action":"tap","params":{"x":1,"y":2}""")
        assertTrue(message.contains("Invalid JSON"))
        assertTrue(message.contains("cut off"))
    }

    @Test
    fun `normalizeNodeId is idempotent`() {
        listOf("n3", "N3", "#n3", "[n3]", "3", "node 3").forEach {
            assertEquals("n3", ActionParser.normalizeNodeId(it))
        }
    }

    private fun kind(raw: String): ActionParser.ErrorKind =
        (ActionParser.parse(raw) as ActionParser.Result.Error).kind

    @Test
    fun `error kinds classify failures for targeted retry hints`() {
        assertEquals(ActionParser.ErrorKind.EMPTY, kind(""))
        assertEquals(ActionParser.ErrorKind.TRUNCATED, kind("""{"action":"tap","""))
        assertEquals(ActionParser.ErrorKind.MALFORMED, kind("no json at all"))
        assertEquals(ActionParser.ErrorKind.MISSING_ACTION, kind("{}"))
        assertEquals(
            ActionParser.ErrorKind.MISSING_FIELD,
            kind("""{"action":"tap","params":{}}""")
        )
        assertEquals(
            ActionParser.ErrorKind.MISSING_FIELD,
            kind("""{"action":"tap_node","params":{}}""")
        )
        assertEquals(ActionParser.ErrorKind.UNSUPPORTED_ACTION, kind("""{"action":"fly"}"""))
        assertEquals(
            ActionParser.ErrorKind.INVALID_VALUE,
            kind("""{"action":"scroll","params":{"direction":"sideways"}}""")
        )
        assertEquals(
            ActionParser.ErrorKind.INVALID_VALUE,
            kind("""{"action":"open_url","params":{"url":"ftp://x"}}""")
        )
    }

    @Test
    fun `valid replies keep the exact action the parser builds`() {
        val ok = ActionParser.parse("""{"action":"wait","params":{"ms":500}}""")
        assertTrue(ok is ActionParser.Result.Ok)
        val action = (ok as ActionParser.Result.Ok).value.action
        assertTrue(action is dev.phoneagent.actions.Action.Wait)
        assertEquals(500L, (action as dev.phoneagent.actions.Action.Wait).ms)
    }

}
