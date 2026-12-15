package dev.phoneagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2 (task-state + action relevance) — every extraction rule and every
 * relevance transition is asserted here; nothing about relevance is
 * allowed to change without a test deciding so.
 */
class TaskStateTest {

    // ---------------------------------------------------------- extraction

    @Test
    fun `extracts url package quoted phrase and app name`() {
        val a = TaskAnchors.extract(
            "Open https://example.com then send \"hello world\" to com.whatsapp " +
                "from the WhatsApp app"
        )
        assertEquals(listOf("https://example.com"), a.urls)
        assertEquals(listOf("com.whatsapp"), a.packages)
        assertEquals(listOf("hello world"), a.phrases)
        assertTrue("expected WhatsApp in ${a.apps}", a.apps.contains("WhatsApp"))
    }

    @Test
    fun `sentence-initial verbs are never anchors`() {
        val a = TaskAnchors.extract("Open the notification shade")
        assertTrue("stoplisted first word leaked: ${a.apps}", a.apps.isEmpty())
    }

    @Test
    fun `first word is skipped even when not a stopword`() {
        // Conservative: a task that STARTS with the app name yields no standalone
        // anchor from that position (the "X app" pattern still catches "X app").
        val a = TaskAnchors.extract("Visit https://example.com now")
        assertTrue(a.urls.contains("https://example.com"))
        assertFalse(a.apps.contains("Visit"))
    }

    @Test
    fun `app-before pattern wins regardless of position`() {
        val a = TaskAnchors.extract("Open the Settings app")
        assertTrue("expected Settings in ${a.apps}", a.apps.contains("Settings"))
    }

    @Test
    fun `url interior words are not app anchors`() {
        val a = TaskAnchors.extract("Visit https://Example.com today")
        assertTrue(a.apps.isEmpty())
    }

    @Test
    fun `blank task has no anchors`() {
        assertTrue(TaskAnchors.extract("  ").isEmpty)
        assertTrue(TaskAnchors.extract("").isEmpty)
    }

    @Test
    fun `anchor lists are capped`() {
        val task = (1..8).joinToString(" ") { "app$it the Thing$it app" }
        val a = TaskAnchors.extract(task)
        assertTrue(a.apps.size <= 4)
    }

    // ---------------------------------------------------------- tracker

    @Test
    fun `no anchors means no signal — never fabricated`() {
        val t = TaskStateTracker("do something vague")
        assertTrue(t.anchors.isEmpty)
        assertEquals(Relevance.NO_SIGNAL, t.recordStep("tap_node n1", "com.anything"))
        assertEquals(null, t.lastRelevance.label())
        assertNull(t.promptLine())
    }

    @Test
    fun `prompt line stays null until a step is recorded`() {
        val t = TaskStateTracker("Open the Settings app")
        assertFalse(t.anchors.isEmpty)
        assertNull(t.promptLine())
        t.recordStep("open_app Settings", "com.android.settings")
        val line = t.promptLine()
        assertNotNull(line)
        assertTrue(line!!.contains("TASK STATE:"))
        assertTrue(line.contains("engaged=Settings"))
    }

    @Test
    fun `opening the anchored app is on-task and engages the anchor`() {
        val t = TaskStateTracker("Open the WhatsApp app and send a hi")
        val r = t.recordStep("open_app WhatsApp", "com.whatsapp")
        assertEquals(Relevance.ON_TASK, r)
        assertEquals("on_task", r.label())
        assertEquals("WhatsApp", t.engagedAnchor)
        assertNull(t.activeWarning)
    }

    @Test
    fun `leaving the anchored app is off-task with a deterministic warning`() {
        val t = TaskStateTracker("Open the WhatsApp app and send a hi")
        t.recordStep("open_app WhatsApp", "com.whatsapp")
        val r = t.recordStep("tap_node n4", "com.android.settings")
        assertEquals(Relevance.OFF_TASK, r)
        assertEquals("off_task", r.label())
        val w = t.activeWarning
        assertNotNull(w)
        assertTrue(w!!.contains("OFF TASK"))
        assertTrue(w.contains("WhatsApp"))
        assertTrue(w.contains("com.android.settings"))
        // The warning must also reach the next prompt.
        assertTrue(t.promptLine()!!.contains("OFF TASK"))
    }

    @Test
    fun `returning to the anchored app clears the warning`() {
        val t = TaskStateTracker("Open the WhatsApp app and send a hi")
        t.recordStep("open_app WhatsApp", "com.whatsapp")
        t.recordStep("tap_node n4", "com.android.settings")
        assertNotNull(t.activeWarning)
        val r = t.recordStep("open_app WhatsApp", "com.whatsapp")
        assertEquals(Relevance.ON_TASK, r)
        assertNull(t.activeWarning)
        assertFalse(t.promptLine()!!.contains("OFF TASK"))
    }

    @Test
    fun `exploration before any anchor is neutral, not off-task`() {
        val t = TaskStateTracker("Open the WhatsApp app")
        val r = t.recordStep("press home", "com.android.launcher")
        assertEquals(Relevance.NEUTRAL, r)
        assertEquals("neutral", r.label())
        assertNull(t.activeWarning)
    }

    @Test
    fun `package matching is case-insensitive and suffix-aware`() {
        val a = TaskAnchors.extract("Open com.whatsapp please")
        assertEquals("com.whatsapp", a.matchPackage("com.whatsapp"))
        assertEquals("com.whatsapp", a.matchPackage("com.whatsapp.web"))
        assertNull(a.matchPackage("com.android.settings"))
    }

    @Test
    fun `unknown resulting package while engaged is neutral not off-task`() {
        val t = TaskStateTracker("Open the WhatsApp app")
        t.recordStep("open_app WhatsApp", "com.whatsapp")
        // Verify could not obtain a post-action observation (null package).
        val r = t.recordStep("tap_node n1", null)
        assertEquals(Relevance.NEUTRAL, r)
        assertNull(t.activeWarning)
    }

    @Test
    fun `audit label is null only for no-signal`() {
        assertEquals(null, Relevance.NO_SIGNAL.label())
        assertEquals("neutral", Relevance.NEUTRAL.label())
        assertEquals("on_task", Relevance.ON_TASK.label())
        assertEquals("off_task", Relevance.OFF_TASK.label())
    }
}
