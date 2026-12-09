package dev.phoneagent.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-10 coverage-gate tests: the JaCoCo baseline for ActionParser.kt was 77.8%
 * (threshold 80). These tests target exactly the lines the gate reported as
 * missed (docs/reports/ci/coverage.txt) — every assertion is a real behavior of the parser,
 * never a threshold tweak (R3).
 */
class ActionParserCoverageTest {

    private fun ok(raw: String): ActionParser.Parsed {
        val r = ActionParser.parse(raw)
        assertTrue("expected Ok for $raw, got $r", r is ActionParser.Result.Ok)
        return (r as ActionParser.Result.Ok).value
    }

    private fun errKind(raw: String): ActionParser.ErrorKind {
        val r = ActionParser.parse(raw)
        assertTrue("expected Error for $raw", r is ActionParser.Result.Error)
        return (r as ActionParser.Result.Error).kind
    }

    private fun errMsg(raw: String): String =
        (ActionParser.parse(raw) as ActionParser.Result.Error).message

    // ---------------------------------------------------------------- action branches

    @Test
    fun `swipe reports missing coordinates and honors duration_ms`() {
        assertEquals(
            ActionParser.ErrorKind.MISSING_FIELD,
            errKind("""{"action":"swipe","params":{"x1":1,"y1":2}}""")
        )
        val swipe = ok("""{"action":"swipe","params":{"x1":1,"y1":2,"x2":3,"y2":4,"duration_ms":250}}""")
            .action as Action.Swipe
        assertEquals(250L, swipe.durationMs)
    }

    @Test
    fun `scroll with node id and default amount`() {
        val scroll = ok("""{"action":"scroll","params":{"node_id":"n7"}}""").action as Action.Scroll
        assertEquals("n7", scroll.nodeId)
        assertEquals("down", scroll.direction)
        assertEquals(1, scroll.amount)
        assertEquals(5, ok("""{"action":"scroll","params":{"amount":5,"dir":"up"}}""")
            .action.let { (it as Action.Scroll).amount })
    }

    @Test
    fun `type_text missing text fails and node id attaches`() {
        assertEquals(
            ActionParser.ErrorKind.MISSING_FIELD,
            errKind("""{"action":"type_text","params":{}}""")
        )
        val t = ok("""{"action":"type_text","params":{"text":"hi","node_id":"N3"}}""")
            .action as Action.TypeText
        assertEquals("hi", t.text)
        assertEquals("n3", t.nodeId)
        // blank text is still a value for the "text" key itself
        assertEquals("", ok("""{"action":"type_text","params":{"text":""}}""").action.let {
            (it as Action.TypeText).text
        })
        // a blank button does not satisfy press (no "text" key)
        assertEquals(
            ActionParser.ErrorKind.MISSING_FIELD,
            errKind("""{"action":"press","params":{"button":""}}""")
        )
    }

    @Test
    fun `press missing and unknown buttons fail with kinds`() {
        assertEquals(
            ActionParser.ErrorKind.MISSING_FIELD,
            errKind("""{"action":"press","params":{}}""")
        )
        assertEquals(
            ActionParser.ErrorKind.INVALID_VALUE,
            errKind("""{"action":"press","params":{"button":"volup"}}""")
        )
        // remaining aliases
        assertEquals(Action.Press("home"), ok("""{"action":"press","params":{"button":"go_home"}}""").action)
        assertEquals(Action.Press("recents"), ok("""{"action":"press","params":{"button":"overview"}}""").action)
        assertEquals(Action.Press("notifications"), ok("""{"action":"press","params":{"button":"shade"}}""").action)
        assertEquals(Action.Press("quick_settings"), ok("""{"action":"press","params":{"button":"qs"}}""").action)
        assertEquals(Action.Press("lock"), ok("""{"action":"press","params":{"button":"sleep"}}""").action)
    }

    @Test
    fun `open_app and open_url missing params fail and https passes`() {
        assertEquals(
            ActionParser.ErrorKind.MISSING_FIELD,
            errKind("""{"action":"open_app","params":{}}""")
        )
        assertEquals(
            ActionParser.ErrorKind.MISSING_FIELD,
            errKind("""{"action":"open_url","params":{}}""")
        )
        assertEquals(
            Action.OpenUrl("https://example.com"),
            ok("""{"action":"open_url","params":{"url":"https://example.com"}}""").action
        )
        // number/boolean coercion through str() — MiniJson renders JSON numbers as
        // Double, so a numeric package arrives as "123.0" (the real behavior)
        assertEquals(Action.OpenApp("123.0"), ok("""{"action":"open_app","params":{"package":123}}""").action)
        assertEquals(Action.OpenApp("true"), ok("""{"action":"open_app","params":{"app":true}}""").action)
    }

    @Test
    fun `wait ask_user done fail use their documented defaults`() {
        assertEquals(Action.Wait(800), ok("""{"action":"wait","params":{}}""").action)
        assertEquals(
            Action.AskUser("The agent needs your input to continue."),
            ok("""{"action":"ask_user","params":{}}""").action
        )
        assertEquals(Action.Done("Task complete."), ok("""{"action":"done","params":{}}""").action)
        assertEquals(Action.Fail("The agent reported failure."), ok("""{"action":"fail","params":{}}""").action)
        // long() falls back through string->double for exponent forms
        assertEquals(Action.Wait(2700), ok("""{"action":"wait","params":{"ms":"2.7e3"}}""").action)
        assertEquals(Action.Wait(100), ok("""{"action":"wait","params":{"ms":-5}}""").action)
        assertEquals(Action.Wait(1500), ok("""{"action":"wait","params":{"ms":1.5e3}}""").action)
    }

    // ------------------------------------------------------- resolution / drift shapes

    @Test
    fun `multiple action-like keys are rejected`() {
        assertEquals(
            ActionParser.ErrorKind.MALFORMED,
            errKind("""{"tap":{"x":1,"y":2},"scroll":{"direction":"up"}}""")
        )
        assertTrue(errMsg("""{"tap":{"x":1},"scroll":{"direction":"up"}}""").contains("exactly"))
    }

    @Test
    fun `single action-like key with bare values resolves or rejects precisely`() {
        // primary string param maps through
        assertEquals(Action.TypeText("hello"), ok("""{"type_text":"hello"}""").action)
        // bare non-primary string is rejected, never guessed
        assertEquals(
            ActionParser.ErrorKind.INVALID_VALUE,
            errKind("""{"tap":"10,20"}""")
        )
        // bare number: wait accepts it as ms, others reject
        assertEquals(Action.Wait(500), ok("""{"wait":500}""").action)
        assertEquals(
            ActionParser.ErrorKind.INVALID_VALUE,
            errKind("""{"tap":123}""")
        )
        // boolean / other types reject
        assertEquals(
            ActionParser.ErrorKind.INVALID_VALUE,
            errKind("""{"done":true}""")
        )
        assertEquals(
            ActionParser.ErrorKind.INVALID_VALUE,
            errKind("""{"done":[1]}""")
        )
    }

    @Test
    fun `empty action name falls through to missing action`() {
        assertEquals(
            ActionParser.ErrorKind.MISSING_ACTION,
            errKind("""{"action":"   ","params":{}}""")
        )
        // non-string action value is never treated as a name
        assertEquals(
            ActionParser.ErrorKind.MISSING_ACTION,
            errKind("""{"action":123}""")
        )
    }

    @Test
    fun `params must be a json object with typed diagnostics`() {
        assertEquals(
            ActionParser.ErrorKind.INVALID_VALUE,
            errKind("""{"action":"tap","params":"nope"}""")
        )
        assertTrue(errMsg("""{"action":"tap","params":"nope"}""").contains("string"))
        assertTrue(errMsg("""{"action":"tap","params":[1,2]}""").contains("array"))
        assertTrue(errMsg("""{"action":"tap","params":true}""").contains("boolean"))
        assertTrue(errMsg("""{"action":"tap","params":5}""").contains("number"))
        // empty array params also route through the typed error
        assertEquals(
            ActionParser.ErrorKind.INVALID_VALUE,
            errKind("""{"action":"tap","params":[]}""")
        )
    }

    @Test
    fun `object-valued action resolves nested names`() {
        val a = ok("""{"action":{"name":"open_app","params":{"app":"Clock"}}}""").action
        assertEquals(Action.OpenApp("Clock"), a)
        val b = ok("""{"action":{"type":"wait","ms":1000}}""").action
        assertEquals(Action.Wait(1000), b)
        // nested map without a usable name falls through — never invented
        assertEquals(
            ActionParser.ErrorKind.MISSING_ACTION,
            errKind("""{"action":{"foo":1}}""")
        )
    }

    // ------------------------------------------------------------ pythonic call paths

    @Test
    fun `pythonic kwargs literals and bracketed arguments`() {
        // true/false/null literals + multi-kwarg split at top-level commas
        val a = ok("""open_app(name='Clock', flag=true)""").action
        assertEquals(Action.OpenApp("Clock"), a)
        // null literal leaves the primary param unset -> documented default path
        assertEquals(
            Action.AskUser("The agent needs your input to continue."),
            ok("""ask_user(question=null)""").action
        )
        // long and double literals
        assertEquals(Action.Wait(1500), ok("""wait(duration=1500)""").action)
        assertEquals(Action.Wait(2500), ok("""wait(duration=2.5e3)""").action)
        assertEquals(Action.Wait(800), ok("""wait(duration=false)""").action)
        // escaped quote inside a single-quoted string (scan must not split there)
        val t = ok("""type_text(text='it\'s ok')""").action as Action.TypeText
        assertTrue(t.text.contains("it"))
        // brackets/parens inside values bump scan depth without breaking the split
        assertEquals(
            ActionParser.ErrorKind.MALFORMED,
            errKind("""open_app(name='x', other=f(1,2))""")
        )
    }

    @Test
    fun `pythonic invalid shapes are rejected not guessed`() {
        // empty argument list
        assertEquals(ActionParser.ErrorKind.MISSING_FIELD, errKind("""open_app()"""))
        // positional multi-argument
        assertEquals(ActionParser.ErrorKind.MALFORMED, errKind("""open_app('A','B')"""))
        // invalid kwarg identifier
        assertEquals(ActionParser.ErrorKind.MALFORMED, errKind("""open_app(1='x')"""))
        // unreadable bare literal
        assertEquals(ActionParser.ErrorKind.MALFORMED, errKind("""open_app(name=foo_bar)"""))
        // unreadable positional literal
        assertEquals(ActionParser.ErrorKind.MALFORMED, errKind("""open_app(123abc)"""))
        // trailing text without tool-call tags is refused
        assertEquals(ActionParser.ErrorKind.MALFORMED, errKind("""open_app('Settings') and more"""))
        // tool-call tags with no JSON object inside
        assertEquals(
            ActionParser.ErrorKind.MALFORMED,
            errKind("<|tool_call_start|>nothing useful<|tool_call_end|>")
        )
    }

    // --------------------------------------------------------------- public helpers

    @Test
    fun `normalizeNodeId covers digit-only and plain spellings`() {
        assertEquals("n42", ActionParser.normalizeNodeId("42"))
        assertEquals("home", ActionParser.normalizeNodeId("HOME"))
        assertEquals("n3", ActionParser.normalizeNodeId("[n3]"))
    }

    @Test
    fun `normalizeButton covers the remaining aliases`() {
        assertEquals("home", ActionParser.normalizeButton("go_home"))
        assertEquals("recents", ActionParser.normalizeButton("app_switch"))
        assertEquals("notifications", ActionParser.normalizeButton("notification_shade"))
        assertEquals("quick_settings", ActionParser.normalizeButton("quicksettings"))
        assertEquals("lock", ActionParser.normalizeButton("lock_screen"))
        assertEquals(null, ActionParser.normalizeButton("vol_up"))
    }

    @Test
    fun `extractJsonObject tolerates escaped quotes and returns null without braces`() {
        val json = ActionParser.extractJsonObject("""say {"a":"he said \"hi\""} ok""")
        assertNotNull(json)
        assertEquals(null, ActionParser.extractJsonObject("no braces at all"))
    }

    @Test
    fun `error default kind is UNKNOWN when omitted`() {
        val e = ActionParser.Result.Error("manual")
        assertEquals(ActionParser.ErrorKind.UNKNOWN, e.kind)
    }

    // ------------------------------------------------------------------ MiniJson

    @Test
    fun `minijson top-level and structural errors are typed`() {
        // non-object top level
        try {
            MiniJson.parseObject("[1,2]")
            throw AssertionError("expected throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("object"))
        }
        // empty input
        try {
            MiniJson.parseObject("")
            throw AssertionError("expected throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("end of input"))
        }
        // unexpected character at value position
        try {
            MiniJson.parseObject("""{"a":@}""")
            throw AssertionError("expected throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("unexpected character"))
        }
        // missing colon
        try {
            MiniJson.parseObject("""{"a" 1}""")
            throw AssertionError("expected throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("':'"))
        }
        // missing comma between members
        try {
            MiniJson.parseObject("""{"a":1 "b":2}""")
            throw AssertionError("expected throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("','"))
        }
        // bad number
        try {
            MiniJson.parseObject("""{"a":-}""")
            throw AssertionError("expected throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("bad number"))
        }
        // literal prefix mismatch
        try {
            MiniJson.parseObject("""{"a":tru}""")
            throw AssertionError("expected throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("expected 'true'"))
        }
        // unterminated string (direct parse, bypassing extractJsonObject)
        try {
            MiniJson.parseObject(""""abc""")
            throw AssertionError("expected throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("unterminated"))
        }
        // peek at EOF after a trailing value (balanced-brace extract never gets here,
        // but the reader must still behave)
        try {
            MiniJson.parseObject("""{"a":1 """)
            throw AssertionError("expected throw")
        } catch (_: IllegalArgumentException) {
            // expected: comma-or-brace check at EOF
        }
    }

    @Test
    fun `minijson accepts empty containers trailing commas and escapes`() {
        assertEquals(emptyMap<String, Any?>(), MiniJson.parseObject("{}"))
        // empty array only exists nested — top-level [] is not an object and throws
        // (covered in the structural-errors test)
        assertEquals(emptyList<Any?>(), MiniJson.parseObject("""{"a":[]}""")["a"])
        // trailing comma in object
        val o = MiniJson.parseObject("""{"a":1,}""")
        assertEquals(1.0, o["a"])
        // array with elements, commas, and a missing-comma error path
        val arr = MiniJson.parseObject("""{"a":[1,2.5,-3,1e2]}""")
        @Suppress("UNCHECKED_CAST")
        val list = arr["a"] as List<Any?>
        assertEquals(4, list.size)
        try {
            MiniJson.parseObject("""{"a":[1 2]}""")
            throw AssertionError("expected throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("','"))
        }
        // every string escape form, incl. unknown-escape passthrough and unicode
        val s = MiniJson.parseObject(
            """{"a":"q\"w\\e\/r\bf\ng\rh\tiA\u0042z"}"""
        )
        val a = s["a"] as String
        assertTrue(a.contains("q\"w\\e"))
        assertTrue(a.contains("/r"))
        assertTrue(a.contains("A"))
        assertTrue(a.contains("B"))
        // whitespace everywhere
        val spaced = MiniJson.parseObject("""  {  "a"  :  true ,  "b"  :  false ,  "c"  :  null  }  """)
        assertEquals(true, spaced["a"])
        assertEquals(false, spaced["b"])
        assertEquals(null, spaced["c"])
    }
}
