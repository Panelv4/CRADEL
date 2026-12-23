package dev.phoneagent.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
        assertEquals(Action.Press("enter"), ok("""{"action":"press","params":{"button":"Enter"}}""").action)
        assertEquals(Action.Press("enter"), ok("""{"action":"press","params":{"button":"return"}}""").action)
        assertEquals(null, ActionParser.normalizeButton("banana"))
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
    fun `request_screenshot parses with empty params (D16)`() {
        assertEquals(
            Action.RequestScreenshot,
            ok("""{"action":"request_screenshot","params":{}}""").action,
        )
        assertTrue(ActionParser.ACTION_NAMES.contains("request_screenshot"))
    }

    @Test
    fun `read_file parses path and optional query`() {
        assertEquals(
            Action.ReadFile("/storage/emulated/0/Documents/main.py"),
            ok("""{"action":"read_file","params":{"path":"/storage/emulated/0/Documents/main.py"}}""").action,
        )
        assertEquals(
            Action.ReadFile("/storage/emulated/0/Documents/project/", query = "calculate"),
            ok(
                """{"action":"read_file","params":{"path":"/storage/emulated/0/Documents/project/","query":"calculate"}}"""
            ).action,
        )
        assertTrue(ActionParser.ACTION_NAMES.contains("read_file"))
    }

    @Test
    fun `read_file requires a path`() {
        assertTrue(err("""{"action":"read_file","params":{}}""").contains("path"))
    }

    @Test
    fun `set_alarm parses 24h hour`() {
        val a = ok("""{"action":"set_alarm","params":{"hour":16,"minute":0}}""").action as Action.SetAlarm
        assertEquals(16, a.hour24)
        assertEquals(0, a.minute)
        assertTrue(ActionParser.ACTION_NAMES.contains("set_alarm"))
        assertTrue(err("""{"action":"set_alarm","params":{"hour":24,"minute":0}}""").contains("0-23"))
    }

    @Test
    fun `create_event needs title and hour`() {
        val a = ok(
            """{"action":"create_event","params":{"title":"hi","hour":19,"minute":0}}""",
        ).action as Action.CreateEvent
        assertEquals("hi", a.title)
        assertEquals(19, a.hour24)
        assertTrue(ActionParser.ACTION_NAMES.contains("create_event"))
        assertTrue(err("""{"action":"create_event","params":{"hour":19}}""").contains("title"))
    }

    @Test
    fun `search_contacts parses query with aliases`() {
        assertEquals(
            Action.SearchContacts("Mom"),
            ok("""{"action":"search_contacts","params":{"query":"Mom"}}""").action,
        )
        assertEquals(
            Action.SearchContacts("Dad"),
            ok("""{"action":"search_contacts","params":{"name":"Dad"}}""").action,
        )
        assertTrue(ActionParser.ACTION_NAMES.contains("search_contacts"))
        assertTrue(err("""{"action":"search_contacts","params":{}}""").contains("query"))
    }

    @Test
    fun `send_sms parses recipient and message`() {
        val a = ok(
            """{"action":"send_sms","params":{"recipient":"Mom","message":"on my way"}}""",
        ).action as Action.SendSms
        assertEquals("Mom", a.recipient)
        assertEquals("on my way", a.message)
        assertTrue(ActionParser.ACTION_NAMES.contains("send_sms"))
        assertTrue(err("""{"action":"send_sms","params":{"recipient":"Mom"}}""").contains("message"))
        assertTrue(err("""{"action":"send_sms","params":{"message":"hi"}}""").contains("recipient"))
        // blank strings are treated as absent by the shared str() helper, so a
        // blank message surfaces as the missing-"message" error, not INVALID_VALUE
        assertTrue(
            err("""{"action":"send_sms","params":{"recipient":"Mom","message":"   "}}""")
                .contains("message"),
        )
    }

    @Test
    fun `send_whatsapp parses recipient and message`() {
        val a = ok(
            """{"action":"send_whatsapp","params":{"recipient":"+911234567890","message":"hi"}}""",
        ).action as Action.SendWhatsApp
        assertEquals("+911234567890", a.recipient)
        assertEquals("hi", a.message)
        assertTrue(ActionParser.ACTION_NAMES.contains("send_whatsapp"))
        assertTrue(err("""{"action":"send_whatsapp","params":{"recipient":"x"}}""").contains("message"))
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


    // ---- LFM-family format drift: the model sometimes returns well-known
    // ---- OpenAI/llama tool-call shapes instead of {"action": ...}. These must
    // ---- resolve to the SAME action, not be reported as missing.

    @Test
    fun `openai tool-call drift shape resolves the action and arguments`() {
        val p = ok("""{"name":"open_app","arguments":{"app":"Settings"}}""")
        assertEquals(Action.OpenApp("Settings"), p.action)
    }

    @Test
    fun `llama tool-call drift shape resolves the action and arguments`() {
        val p = ok("""{"tool":"open_app","args":{"app":"com.android.settings"}}""")
        assertEquals(Action.OpenApp("com.android.settings"), p.action)
    }

    @Test
    fun `action-as-key drift shape resolves the action`() {
        val p = ok("""{"tap":{"x":100,"y":200}}""")
        assertEquals(Action.Tap(100, 200), p.action)
    }

    @Test
    fun `single-element wrapper object resolves the nested action`() {
        val p = ok("""{"response":{"action":"wait","params":{"ms":500}}}""")
        assertEquals(Action.Wait(500), p.action)
    }

    @Test
    fun `pythonic kwargs call parses without guessing`() {
        val p = ok("""tap(x=100, y=200)""")
        assertEquals(Action.Tap(100, 200), p.action)
    }

    @Test
    fun `pythonic open_app call with positional arg parses`() {
        val p = ok("""open_app('Settings')""")
        assertEquals(Action.OpenApp("Settings"), p.action)
    }

    @Test
    fun `pythonic open_app call with package kwarg parses`() {
        val p = ok("""open_app(package='com.android.settings')""")
        assertEquals(Action.OpenApp("com.android.settings"), p.action)
    }

    @Test
    fun `pythonic call wrapped in tool-call tags parses end to end`() {
        val p = ok("""<|tool_call_start|>[tap(x=100, y=200)]<|tool_call_end|>""")
        assertEquals(Action.Tap(100, 200), p.action)
    }

    @Test
    fun `pythonic call with unreadable arguments is rejected not guessed`() {
        val r = ActionParser.parse("""tap(x=definitely_not_a_number, y=2)""")
        assertTrue("expected Error but was $r", r is ActionParser.Result.Error)
        assertTrue((r as ActionParser.Result.Error).message.contains("Python-style"))
    }

    @Test
    fun `prose before a json object still resolves the action`() {
        val p = ok(
            """I should open the Settings app now. {"action":"open_app","params":{"app":"Settings"}}"""
        )
        assertEquals(Action.OpenApp("Settings"), p.action)
    }

    @Test
    fun `multi-action array wrapper is rejected as malformed not guessed`() {
        val r = ActionParser.parse(
            """{"actions":[{"action":"tap","params":{}},{"action":"wait","params":{}}]}"""
        )
        assertTrue("expected Error but was $r", r is ActionParser.Result.Error)
        r as ActionParser.Result.Error
        assertEquals(ActionParser.ErrorKind.MALFORMED, r.kind)
        assertTrue(r.message.contains("exactly ONE"))
    }

    @Test
    fun `missing action reports received keys with missing-action kind`() {
        val r = ActionParser.parse("""{"thought":"open settings","confidence":0.9}""")
        assertTrue("expected Error but was $r", r is ActionParser.Result.Error)
        r as ActionParser.Result.Error
        assertEquals(ActionParser.ErrorKind.MISSING_ACTION, r.kind)
        assertTrue(r.message.contains("confidence"))
        assertTrue(r.message.contains("Missing"))
    }

    @Test
    fun `unexpected action name keeps unsupported-action kind`() {
        val r = ActionParser.parse("""{"action":"teleport","params":{}}""")
        assertTrue("expected Error but was $r", r is ActionParser.Result.Error)
        assertEquals(
            ActionParser.ErrorKind.UNSUPPORTED_ACTION,
            (r as ActionParser.Result.Error).kind
        )
    }

    // ---- Round-2 device incident (LFM2.5-VL, Settings task): all three attempts came
    // ---- back as a COMPLETE JSON object containing only "thought" (keys received:
    // ---- [thought], 22 completion tokens/request). The parser must reject these as
    // ---- MISSING_ACTION — never invent an action, never execute anything.

    @Test
    fun `device raw thought-only object is missing action and never invented`() {
        val deviceRaw = """{"thought":"I should open the Settings app."}"""
        val r = ActionParser.parse(deviceRaw)
        assertTrue("expected Error but was $r", r is ActionParser.Result.Error)
        r as ActionParser.Result.Error
        assertEquals(ActionParser.ErrorKind.MISSING_ACTION, r.kind)
        assertTrue(r.message.contains("Missing \"action\""))
        assertTrue("keys from the device reply must be reported", r.message.contains("[thought]"))
        assertTrue(r.message.contains("Use one of"))
    }

    @Test
    fun `device raw with reasoning prose before the json is still missing action`() {
        // LFM2.5 is a reasoning model — thinking text may precede the object. The
        // extracted object is still thought-only, so the same rejection applies.
        val deviceRaw =
            "Let me look at the screen first. {\"thought\":\"I should open the Settings app.\"}"
        val r = ActionParser.parse(deviceRaw)
        assertTrue("expected Error but was $r", r is ActionParser.Result.Error)
        r as ActionParser.Result.Error
        assertEquals(ActionParser.ErrorKind.MISSING_ACTION, r.kind)
        assertTrue(r.message.contains("[thought]"))
    }
}
