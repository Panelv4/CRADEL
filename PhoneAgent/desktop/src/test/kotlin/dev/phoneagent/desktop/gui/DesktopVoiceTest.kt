package dev.phoneagent.desktop.gui

import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopVoiceTest {

    @Test
    fun `talk is a no-op when speech is unavailable`() {
        val controller = AgentRunController(
            presenter = ApprovalPresenter.DenyAll,
            settings = { GuiRunSettings() },
            backendFactory = { error("no backend") },
        )
        val speech = ScriptedSpeech(available = false)
        val store = GuiSettingsStore(GuiRunSettings(wakeWord = false, floatingOrb = false))
        val panel = DesktopGuiPanel(controller, settingsStore = store, speech = speech)
        try {
            panel.startVoice()
            assertEquals(0, speech.listenCalls)
            assertTrue(panel.statusLabel.text.contains("Windows Speech"), panel.statusLabel.text)
            assertEquals(OrbState.IDLE, panel.orb.state)
        } finally {
            panel.shutdown()
            controller.shutdown()
        }
    }

    @Test
    fun `recognised speech fills the task field and submits`() {
        val controller = AgentRunController(
            presenter = ApprovalPresenter.DenyAll,
            settings = { GuiRunSettings() },
            backendFactory = { error("no backend") },
        )
        val speech = ScriptedSpeech(available = true, result = ListenResult("open calendar", null))
        val store = GuiSettingsStore(GuiRunSettings(wakeWord = false, floatingOrb = false))
        val panel = DesktopGuiPanel(controller, settingsStore = store, speech = speech)
        try {
            panel.startVoice()
            val deadline = System.currentTimeMillis() + 3_000
            while (panel.taskField.text.isEmpty() && System.currentTimeMillis() < deadline) {
                runCatching { SwingUtilities.invokeAndWait {} }
                Thread.sleep(20)
            }
            assertEquals(1, speech.listenCalls)
            assertEquals("open calendar", panel.taskField.text)
        } finally {
            panel.shutdown()
            controller.shutdown()
        }
    }

    @Test
    fun `wake command fills the task field without tapping`() {
        val controller = AgentRunController(
            presenter = ApprovalPresenter.DenyAll,
            settings = { GuiRunSettings() },
            backendFactory = { error("no backend") },
        )
        val speech = ScriptedSpeech(available = true)
        val store = GuiSettingsStore(GuiRunSettings(wakeWord = false, floatingOrb = false))
        val panel = DesktopGuiPanel(controller, settingsStore = store, speech = speech)
        try {
            panel.onWakeCommand("open calendar")
            assertEquals("open calendar", panel.taskField.text)
            assertEquals(0, speech.listenCalls)
        } finally {
            panel.shutdown()
            controller.shutdown()
        }
    }

    @Test
    fun `settings apply stores floating orb and speak flags`() {
        val store = GuiSettingsStore(GuiRunSettings(floatingOrb = true, speakResults = true, wakeWord = true))
        val panel = SettingsPanel(store) {}
        assertTrue(panel.floatingOrb.isSelected)
        assertTrue(panel.speakResults.isSelected)
        assertTrue(panel.wakeWord.isSelected)
        panel.floatingOrb.isSelected = false
        panel.speakResults.isSelected = false
        panel.wakeWord.isSelected = false
        panel.apply()
        assertFalse(store.value.floatingOrb)
        assertFalse(store.value.speakResults)
        assertFalse(store.value.wakeWord)
    }

    @Test
    fun `floating orb hide is headless safe`() {
        val win = FloatingOrbWindow(onTalk = {}, onStop = {})
        win.setOrbState(OrbState.LISTENING)
        win.hide()
        assertFalse(win.isShowing)
    }

    private class ScriptedSpeech(
        private val available: Boolean,
        private val result: ListenResult = ListenResult(null, "none"),
    ) : DesktopSpeechClient {
        var listenCalls = 0
        override fun isAvailable(): Boolean = available
        override fun listen(timeoutSec: Int): ListenResult {
            listenCalls++
            return result
        }
        override fun speak(text: String) = Unit
    }
}
