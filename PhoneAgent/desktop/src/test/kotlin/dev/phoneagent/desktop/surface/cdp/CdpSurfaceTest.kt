package dev.phoneagent.desktop.surface.cdp

import dev.phoneagent.actions.Action
import dev.phoneagent.desktop.DesktopSurface
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Unit tests for the Phase C CDP surface against [FakeCdpServer]. */
class CdpSurfaceTest {

    private lateinit var server: FakeCdpServer
    private lateinit var surface: CdpSurface

    @BeforeTest
    fun setUp() {
        server = FakeCdpServer()
        surface = CdpSurface(server.baseUrl)
    }

    @AfterTest
    fun tearDown() {
        surface.close()
        server.close()
    }

    // ------------------------------------------------------------- observe()

    @Test
    fun `observe builds an Observation with policy-critical fields`() = runBlocking {
        val obs = surface.observe()
        assertNotNull(obs)
        assertEquals("shop.local", obs.packageName)
        assertEquals("Checkout", obs.activityName)
        assertEquals(4, obs.nodeCount)
        assertTrue(obs.passwordFieldPresent, "password input must be flagged for the policy floor")
        assertEquals("Buy now", obs.nodeLabels["n2"])
        assertEquals("Password", obs.nodeLabels["n1"])
        assertEquals(16, obs.hash.length)
        assertTrue(obs.treeText.contains("n2 button \"Buy now\" [100,240][220,284] tap"))
        assertTrue(obs.treeText.contains("n0 input \"Card number\" [100,100][400,140] edit"))
        assertTrue(obs.treeText.contains("n3 a \"Help\" [10,400][70,420] tap"))
        // the page script really ran over CDP
        assertTrue(server.evaluations.any { it.contains("location.href") })
    }

    @Test
    fun `observe is honest - null on server failure`() = runBlocking {
        server.close()
        val obs = CdpSurface("http://127.0.0.1:1").observe()
        assertNull(obs, "failed observation must be null, never invented state")
    }

    // ------------------------------------------------------------ execute()

    @Test
    fun `tap dispatches mouse press and release at coordinates`() = runBlocking {
        surface.observe()
        val result = surface.execute(Action.Tap(50, 60))
        assertTrue(result.contains("tapped the page"))
        assertEquals(2, server.mouseEvents.size)
        assertEquals("mousePressed", server.mouseEvents[0]["type"])
        assertEquals("mouseReleased", server.mouseEvents[1]["type"])
        assertEquals("50", server.mouseEvents[0]["x"])
        assertEquals("60", server.mouseEvents[0]["y"])
    }

    @Test
    fun `tap_node resolves the node center through the cached tree`() = runBlocking {
        surface.observe()
        surface.execute(Action.TapNode("n2"))
        // n2 = Buy now: [100,240][220,284] → center (160, 262)
        val pressed = server.mouseEvents.first { it["type"] == "mousePressed" }
        assertEquals("160", pressed["x"])
        assertEquals("262", pressed["y"])
    }

    @Test
    fun `tap_node with unknown id returns an honest message`() = runBlocking {
        surface.observe()
        val result = surface.execute(Action.TapNode("n99"))
        assertTrue(result.contains("no node n99"))
        assertTrue(server.mouseEvents.isEmpty())
    }

    @Test
    fun `type_text into a node focuses it then inserts text`() = runBlocking {
        surface.observe()
        val result = surface.execute(Action.TypeText("4111111111111111", "n0"))
        assertTrue(result.contains("typed"))
        assertEquals(listOf("4111111111111111"), server.insertedText.toList())
        // focus click on n0 center (250, 120)
        val pressed = server.mouseEvents.first { it["type"] == "mousePressed" }
        assertEquals("250", pressed["x"])
        assertEquals("120", pressed["y"])
    }

    @Test
    fun `scroll without node uses the viewport and sets wheel deltas`() = runBlocking {
        surface.observe()
        val result = surface.execute(Action.Scroll(null, "down", 2))
        assertTrue(result.contains("scrolled down"))
        val wheel = server.mouseEvents.first { it["type"] == "mouseWheel" }
        assertEquals("240", wheel["deltaY"])
    }

    @Test
    fun `browser-only actions return honest unsupported strings`() = runBlocking {
        surface.observe()
        assertTrue(surface.execute(Action.Swipe(0, 0, 10, 10)).contains("not supported"))
        assertTrue(surface.execute(Action.OpenApp("com.other")).contains("not available"))
        assertTrue(surface.execute(Action.RequestScreenshot).contains("not available"))
        assertTrue(surface.execute(Action.ReadFile("/etc/passwd")).contains("not available"))
        assertTrue(server.mouseEvents.isEmpty(), "unsupported actions must not touch the page")
    }

    @Test
    fun `press back runs history back and open url navigates`() = runBlocking {
        surface.observe()
        assertTrue(surface.execute(Action.Press("back")).contains("navigated back"))
        assertTrue(server.evaluations.any { it.contains("history.back()") })
        surface.execute(Action.OpenUrl("http://shop.local/help"))
        assertEquals(listOf("http://shop.local/help"), server.navigations.toList())
    }

    @Test
    fun `interface contract is satisfied by the cdp surface`() {
        val asInterface: DesktopSurface = surface
        assertEquals(null, asInterface.lastObservation)
    }

    // ------------------------------------------------------- pure functions

    @Test
    fun `parseObserve rejects malformed payloads`() {
        assertNull(CdpSurface.parseObserve("not json"))
        assertNull(CdpSurface.parseObserve("[]"))
        // "{}" IS valid JSON: the parser yields an empty snapshot and the loop
        // reports nodeCount=0 honestly (Observation.isEmpty fast-fail) instead
        // of the parser pretending the payload was unreadable.
        assertEquals(0, CdpSurface.parseObserve("{}")!!.nodes.size)
    }

    @Test
    fun `parseObserve keeps password sensitivity and labels`() {
        val page = CdpSurface.parseObserve(FakeCdpServer.DEFAULT_OBSERVE_JSON)
        assertNotNull(page)
        assertEquals("shop.local", page.host)
        assertTrue(page.nodes[1].sensitive)
        assertFalse(page.nodes[0].sensitive)
        assertEquals("input", page.nodes[0].role)
        assertEquals("n0", page.nodes[0].nodeId)
        assertEquals("n3", page.nodes[3].nodeId)
    }

    @Test
    fun `buildTree renders the shared line grammar`() {
        val page = CdpSurface.parseObserve(FakeCdpServer.DEFAULT_OBSERVE_JSON)!!
        val tree = CdpSurface.buildTree(page.nodes)
        val lines = tree.lines()
        assertEquals(4, lines.size)
        assertEquals("n0 input \"Card number\" [100,100][400,140] edit", lines[0])
        assertEquals("n2 button \"Buy now\" [100,240][220,284] tap", lines[2])
        // no ids outside the n<digits> shape the parser accepts
        assertTrue(lines.all { Regex("^n\\d+ ").containsMatchIn(it) })
    }
}

private fun runBlocking(block: suspend () -> Unit) = kotlinx.coroutines.runBlocking { block() }
