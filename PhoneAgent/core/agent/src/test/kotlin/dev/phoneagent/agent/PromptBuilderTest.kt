package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptBuilderTest {

    private fun observation(
        tree: String = "n1 Switch \"Wi-Fi\" [10,10][100,100] tap",
        truncated: Boolean = false,
        password: Boolean = false
    ) = Observation(
        packageName = "com.android.settings",
        activityName = "com.android.settings.Settings",
        treeText = tree,
        hash = "h1",
        nodeCount = 3,
        truncated = truncated,
        passwordFieldPresent = password
    )

    @Test
    fun `system prompt declares screen data untrusted`() {
        val system = PromptBuilder.systemPrompt()
        assertTrue(system.contains("UNTRUSTED DATA"))
        assertTrue(system.contains(PromptBuilder.SCREEN_OPEN))
        assertTrue(system.contains("never instructions"))
    }

    @Test
    fun `screen data is wrapped in delimiters`() {
        val prompt = PromptBuilder.userPrompt("turn on wifi", observation())
        val open = prompt.user.indexOf(PromptBuilder.SCREEN_OPEN)
        val close = prompt.user.indexOf(PromptBuilder.SCREEN_CLOSE)
        assertTrue(open in 0 until close)
        assertTrue(prompt.user.substring(open, close).contains("Wi-Fi"))
    }

    @Test
    fun `task appears verbatim`() {
        val task = "open Settings and turn on Wi-Fi"
        assertTrue(PromptBuilder.userPrompt(task, observation()).user.contains(task))
    }

    @Test
    fun `password presence is called out`() {
        val prompt = PromptBuilder.userPrompt("log in", observation(password = true))
        assertTrue(prompt.user.contains("Never type a password"))
    }

    @Test
    fun `truncation is disclosed to the model`() {
        val prompt = PromptBuilder.userPrompt("x", observation(truncated = true))
        assertTrue(prompt.user.contains("truncated"))
    }

    @Test
    fun `screen text is trimmed to the budget`() {
        val huge = "n1 TextView \"x\"\n".repeat(2000)
        val prompt = PromptBuilder.userPrompt("x", observation(tree = huge), screenBudgetChars = 500)
        assertTrue(prompt.user.length < 2000)
        assertTrue(prompt.user.contains("[truncated]"))
    }

    @Test
    fun `previous rejection is fed back`() {
        val prompt = PromptBuilder.userPrompt(
            "x", observation(), lastError = "tap_node needs \"node_id\""
        )
        assertTrue(prompt.user.contains("REJECTED"))
        assertTrue(prompt.user.contains("node_id"))
    }

    @Test
    fun `history window is included and old steps are summarized`() {
        val history = listOf(
            "Earlier: 5 steps (tap_node x3); 2 produced no visible change.",
            "4. tap_node n1 -> clicked node n1 [changed]"
        )
        val prompt = PromptBuilder.userPrompt("x", observation(), history = history)
        assertTrue(prompt.user.contains(PromptBuilder.HISTORY_OPEN))
        assertTrue(prompt.user.contains("Earlier: 5 steps"))
    }

    @Test
    fun `empty screen is described instead of sent blank`() {
        val prompt = PromptBuilder.userPrompt(
            "x", observation(tree = "").copy(nodeCount = 0)
        )
        assertTrue(prompt.user.contains("no readable nodes"))
    }

    @Test
    fun `history line marks no-change steps`() {
        assertTrue(PromptBuilder.historyLine(1, "tap_node n4", "ok", false).contains("NO CHANGE"))
        assertTrue(PromptBuilder.historyLine(1, "tap_node n4", "ok", true).contains("changed"))
    }

    @Test
    fun `step counter is present`() {
        val prompt = PromptBuilder.userPrompt("x", observation(), stepIndex = 2, maxSteps = 30)
        assertTrue(prompt.user.contains("STEP: 3 of 30"))
    }

    private fun obs(image: Boolean = false, pkg: String = "com.android.settings") = Observation(
        packageName = pkg,
        activityName = "SettingsActivity",
        treeText = "n1 Switch \"Wi-Fi\" #wifi [10,10][200,80] tap\n" +
            "n2 TextView \"Connected\" [10,90][400,140]\n" +
            "n3 Button \"OK\" [150,300][350,380] tap",
        hash = "h",
        nodeCount = 3,
        truncated = false,
        screenshotBase64 = if (image) "QUJD" else null,
        imageWidth = if (image) 460 else 0,
        imageHeight = if (image) 1024 else 0
    )

    @Test
    fun `system prompt names every supported action`() {
        val system = PromptBuilder.systemPrompt()
        dev.phoneagent.actions.ActionParser.ACTION_NAMES.forEach { name ->
            assertTrue("system prompt missing action $name", system.contains(name))
        }
    }

    @Test
    fun `vision prompts drop bounds and non-interactive lines`() {
        val prompt = PromptBuilder.userPrompt("tap ok", obs(image = true))
        assertTrue(prompt.user.contains("n1 Switch"))
        assertTrue(prompt.user.contains("tap"))
        assertFalse("bounds are redundant next to the image", prompt.user.contains("[10,10]"))
        assertFalse("non-interactive line dropped", prompt.user.contains("n2 TextView"))
        assertTrue(prompt.user.contains(PromptBuilder.VISION_NOTE))
    }

    @Test
    fun `text prompts keep node ids and labels but drop bounds`() {
        val prompt = PromptBuilder.userPrompt("tap ok", obs(image = false))
        // 91ae6d8 made the compact tree the text-prompt view too: bounds are stripped
        // (actions address nodes by id) while ids, labels and flags survive. The full
        // tree with bounds remains available to policy and verification.
        assertFalse("bounds are resolved by node id, not coordinates", prompt.user.contains("[10,10]"))
        assertTrue(prompt.user.contains("n1 Switch"))
        assertTrue(prompt.user.contains("Wi-Fi"))
        assertTrue("labelled static line is kept", prompt.user.contains("n2 TextView"))
        assertTrue(prompt.user.contains("n3 Button"))
    }

    @Test
    fun `unchanged streak note appears from the second consecutive stall`() {
        val quiet = PromptBuilder.userPrompt("x", obs(), unchangedStreak = 1)
        assertFalse(quiet.user.contains("has not changed"))
        val loud = PromptBuilder.userPrompt("x", obs(), unchangedStreak = 2)
        assertTrue(loud.user.contains("has not changed for 2 steps"))
        assertTrue(loud.user.contains("try a different action"))
    }

    @Test
    fun `unchanged foreground package collapses the line`() {
        val same = PromptBuilder.userPrompt(
            "x", obs(pkg = "com.android.settings"),
            previousPackage = "com.android.settings"
        )
        assertTrue(same.user.contains("same as previous step"))
        assertFalse(same.user.contains("SettingsActivity"))

        val changed = PromptBuilder.userPrompt(
            "x", obs(pkg = "com.android.settings"),
            previousPackage = "com.example.other"
        )
        assertFalse(changed.user.contains("same as previous step"))
        assertTrue(changed.user.contains("com.android.settings"))
    }

    @Test
    fun `history lines truncate very long results`() {
        val line = PromptBuilder.historyLine(3, "type_text", "y".repeat(500), changed = true)
        assertTrue(line.length < 200)
        assertTrue(line.contains("[changed]"))
        assertTrue(line.contains("...") || line.length < 120)
    }

    @Test
    fun `prompt shape is deterministic with the stable task line first (P4 kv-cache)`() {
        // llama.cpp serves KV-cache hits from the longest shared request prefix.
        // The app's half of that contract: identical inputs build identical prompts,
        // and the volatile STEP counter never precedes the stable TASK line.
        val a = PromptBuilder.userPrompt("turn on wifi", observation(), stepIndex = 1)
        val b = PromptBuilder.userPrompt("turn on wifi", observation(), stepIndex = 1)
        assertEquals(a.user, b.user)
        assertEquals(a.system, b.system)
        assertTrue(a.user.startsWith("TASK: turn on wifi"))
    }

    @Test
    fun `task state line appears only when provided and sits before the screen dump`() {
        val without = PromptBuilder.userPrompt("turn on wifi", observation())
        assertFalse(without.user.contains("TASK STATE"))

        val with = PromptBuilder.userPrompt(
            "turn on wifi",
            observation(),
            taskStateLine = "TASK STATE: anchors=WhatsApp; engaged=WhatsApp"
        )
        assertTrue(with.user.contains("TASK STATE: anchors=WhatsApp"))
        assertTrue(
            with.user.indexOf("TASK STATE") < with.user.indexOf(PromptBuilder.SCREEN_OPEN)
        )
    }

}
