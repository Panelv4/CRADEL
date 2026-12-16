package dev.phoneagent.desktop.surface.uia

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.SpeculativeStart
import dev.phoneagent.desktop.DesktopSurface
import dev.phoneagent.desktop.win.WindowsShell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UiaSurfaceTest {

    @Test
    fun `parseObserve reads nodes and password flag`() {
        val snap = UiaSurface.parseObserve(SAMPLE)!!
        assertEquals("notepad", snap.process)
        assertEquals("Untitled - Notepad", snap.title)
        assertEquals(4, snap.nodes.size)
        assertEquals("n2", snap.nodes[2].id)
        assertEquals("Save", snap.nodes[2].name)
        assertTrue(snap.nodes[3].password)
        assertTrue(snap.nodes[1].edit)
    }

    @Test
    fun `parseObserve is null on junk`() {
        assertNull(UiaSurface.parseObserve("not json"))
        assertNull(UiaSurface.parseObserve("[]"))
        assertNull(UiaSurface.parseObserve("""{"ok":false,"message":"boom"}"""))
    }

    @Test
    fun `tree grammar matches tap_node and speculative start`() {
        val snap = UiaSurface.parseObserve(SAMPLE)!!
        val tree = UiaSurface.buildTree(snap.nodes)
        assertTrue(tree.contains("n2 Button \"Save\""), tree)
        assertTrue(tree.contains(" tap"), tree)
        assertTrue(tree.contains("n1 EditText"), tree)
        assertTrue(tree.contains(" edit"), tree)
        assertTrue(tree.contains("password"), tree)
        assertEquals(Action.TapNode("n2"), SpeculativeStart.propose("click Save", tree))
        assertEquals(Action.OpenApp("notepad"), SpeculativeStart.propose("open notepad", tree))
    }

    @Test
    fun `observe and execute go through the driver`() = runBlocking {
        val driver = FakeUiaDriver()
        val surface: DesktopSurface = UiaSurface(driver)
        val obs = surface.observe()
        assertNotNull(obs)
        assertEquals("notepad", obs.packageName)
        assertEquals("Untitled - Notepad", obs.activityName)
        assertEquals(4, obs.nodeCount)
        assertTrue(obs.passwordFieldPresent)
        assertEquals("Save", obs.nodeLabels["n2"])
        assertTrue("n1" in obs.editableNodes)

        assertTrue(surface.execute(Action.TapNode("n2")).contains("tapped n2"))
        assertEquals(listOf("invoke:n2"), driver.calls)
        assertTrue(surface.execute(Action.TapNode("n99")).contains("no node n99"))
        val typed = surface.execute(Action.TypeText("hello", "n1"))
        assertEquals("typed 5 characters", typed)
        assertFalse(typed.contains("hello"))
        assertTrue(surface.execute(Action.TypeText("secret", "n3")).contains("password"))
        assertTrue(surface.execute(Action.OpenApp("notepad")).contains("requested launch of notepad"))
        assertTrue(surface.execute(Action.OpenApp("foo\\bar")).contains("rejected"))
        assertTrue(surface.execute(Action.RequestScreenshot).contains("tree-first"))
        assertTrue(surface.execute(Action.Swipe(0, 0, 1, 1)).contains("scroll"))
        surface.close()
        assertTrue(driver.closed)
    }

    @Test
    fun `android package name never reaches the windows launcher`() = runBlocking {
        val driver = FakeUiaDriver()
        val surface = UiaSurface(driver)
        val result = surface.execute(Action.OpenApp("com.android.camera"))
        assertTrue(result.startsWith("FAILED:"), result)
        assertTrue(driver.calls.isEmpty())
    }

    @Test
    fun `launcher errors are reported as failure rather than success`() = runBlocking {
        val driver = FakeUiaDriver(openReply = UiaReply(false, "not found"))
        val result = UiaSurface(driver).execute(Action.OpenApp("Example App"))
        assertEquals("FAILED: not found", result)
    }

    @Test
    fun `unavailable driver is honest`() = runBlocking {
        val surface = UiaSurface(FakeUiaDriver(available = false))
        assertNull(surface.observe())
        assertTrue(surface.execute(Action.Tap(1, 2)).contains("not available"))
        surface.close()
    }

    @Test
    fun `public constructor does not spawn a worker off windows`() = runBlocking {
        if (WindowsShell.isWindows()) return@runBlocking
        val surface = UiaSurface()
        try {
            assertNull(surface.observe())
        } finally {
            surface.close()
        }
    }

    @Test
    fun `uia worker script is on the classpath`() {
        val stream = PowershellUiaDriver::class.java.getResourceAsStream("worker.ps1")
        assertNotNull(stream, "worker.ps1 missing from the uia package")
        stream!!.bufferedReader().use { reader ->
            val text = reader.readText()
            assertTrue(text.contains("UIAutomationClient"), text.take(80))
            assertTrue(text.contains("DoObserve"))
            assertTrue(text.contains("InvokePattern"))
            assertTrue(text.contains("Get-StartApps"))
            assertTrue(text.contains("shell:AppsFolder"))
            assertFalse(text.contains("Start-Process ([string]$" + "name)"))
        }
    }

    @Test
    fun `json escape and reply parse`() {
        assertEquals("a\\\\b\\\"c", PowershellUiaDriver.esc("a\\b\"c"))
        val ok = PowershellUiaDriver.parseReply("""{"ok":true,"message":"invoked"}""", "x")
        assertTrue(ok.ok)
        assertEquals("invoked", ok.message)
        val bad = PowershellUiaDriver.parseReply(null, "fallback")
        assertFalse(bad.ok)
        assertEquals("fallback", bad.message)
    }

    @Test
    fun `safe process names reject shells`() {
        assertEquals("notepad", UiaSurface.safeProcessName("notepad"))
        assertNull(UiaSurface.safeProcessName("foo\\bar"))
        assertNull(UiaSurface.safeProcessName("a & calc"))
        assertNull(UiaSurface.safeProcessName("com.android.camera"))
        assertEquals("Windows Camera", UiaSurface.safeProcessName("Windows Camera"))
        assertNull(UiaSurface.safeProcessName(""))
    }

    private class FakeUiaDriver(
        private val available: Boolean = true,
        private val payload: String = SAMPLE,
        private val openReply: UiaReply = UiaReply(true, "opened"),
    ) : UiaDriver {
        val calls = mutableListOf<String>()
        var closed = false
        override fun isAvailable() = available
        override fun snapshot() = payload.takeIf { available }
        override fun invoke(nodeId: String): UiaReply {
            calls += "invoke:$nodeId"
            return UiaReply(true, "invoked")
        }
        override fun click(x: Int, y: Int) = UiaReply(true, "clicked")
        override fun type(nodeId: String?, text: String) = UiaReply(true, "typed")
        override fun scroll(nodeId: String?, direction: String, amount: Int) = UiaReply(true, "scrolled")
        override fun press(key: String) = UiaReply(true, "pressed")
        override fun open(name: String): UiaReply { calls += "open:$name"; return openReply }
        override fun close() { closed = true }
    }

    companion object {
        val SAMPLE = """
            {"ok":true,"process":"notepad","title":"Untitled - Notepad","nodes":[
              {"id":"n0","role":"Window","name":"Untitled - Notepad","autoId":"","x":0,"y":0,"w":800,"h":600,"invoke":false,"edit":false,"scroll":false,"password":false,"enabled":true},
              {"id":"n1","role":"EditText","name":"Text Editor","autoId":"15","x":8,"y":40,"w":784,"h":520,"invoke":false,"edit":true,"scroll":true,"password":false,"enabled":true},
              {"id":"n2","role":"Button","name":"Save","autoId":"1","x":10,"y":10,"w":80,"h":24,"invoke":true,"edit":false,"scroll":false,"password":false,"enabled":true},
              {"id":"n3","role":"EditText","name":"Password","autoId":"pwd","x":10,"y":80,"w":200,"h":24,"invoke":false,"edit":true,"scroll":false,"password":true,"enabled":true}
            ]}
        """.trimIndent()
    }
}

private fun runBlocking(block: suspend () -> Unit) = kotlinx.coroutines.runBlocking { block() }
