package dev.phoneagent.desktop.gui

import dev.phoneagent.desktop.context.ContextPermission
import dev.phoneagent.desktop.context.ContextPermissionRegistry
import dev.phoneagent.desktop.context.SharePolicy
import dev.phoneagent.desktop.context.TaskStateProvider
import dev.phoneagent.desktop.proactive.buildPipeline
import dev.phoneagent.desktop.suggest.PreparedProposal
import dev.phoneagent.desktop.suggest.SuggestionSurfaceController
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Phase2PanelsTest {

    @Test
    fun `permissions grant and revoke are real registry operations`() {
        val registry = ContextPermissionRegistry()
        val panel = PermissionsPanel(registry)
        val now = System.currentTimeMillis()
        assertFalse(registry.isPermitted(TaskStateProvider.ID, now))
        assertTrue(panel.taskStatus.text.contains("denied"))

        registry.set(
            ContextPermission(
                providerId = TaskStateProvider.ID,
                observe = true,
                sharePolicy = SharePolicy.LOCAL_ONLY,
            ),
        )
        panel.refresh()
        assertTrue(registry.isPermitted(TaskStateProvider.ID, System.currentTimeMillis()))
        assertTrue(panel.taskStatus.text.contains("granted"), panel.taskStatus.text)

        registry.revoke(TaskStateProvider.ID, System.currentTimeMillis())
        panel.refresh()
        assertFalse(registry.isPermitted(TaskStateProvider.ID, System.currentTimeMillis()))
        assertTrue(panel.taskStatus.text.contains("revoked"), panel.taskStatus.text)
        assertTrue(panel.deviceStatus.text.contains("not available on desktop"))
    }

    @Test
    fun `accept prepares a proposal and does not execute`() {
        val dir = Files.createTempDirectory("craedel-suggest").toFile()
        val registry = ContextPermissionRegistry()
        val surface = SuggestionSurfaceController(buildPipeline(registry, dir))
        var executed: PreparedProposal? = null
        val panel = SuggestionsPanel(surface) { executed = it }

        val response = panel.command("accept")
        // With no shown suggestion, accept is a no-op text response — never an execution.
        assertNull(executed)
        assertTrue(response != null)
        assertNull(response!!.proposal)
        assertFalse(panel.executeButton.isEnabled)

        panel.shutdown()
    }

    @Test
    fun `settings apply never puts the api key on the model line`() {
        val store = GuiSettingsStore()
        val panel = SettingsPanel(store) {}
        panel.endpoint.text = "http://localhost:11434/v1"
        panel.model.text = "demo"
        panel.apiKey.text = "sk-should-never-appear"
        panel.apply()
        val line = store.value.modelLine()
        assertTrue(line.contains("demo"), line)
        assertFalse(line.contains("sk-should-never-appear"), line)
        assertEquals("sk-should-never-appear", store.value.apiKey)
    }

    @Test
    fun `composed panel still constructs headless`() {
        val controller = AgentRunController(
            presenter = ApprovalPresenter.DenyAll,
            settings = { GuiRunSettings() },
            backendFactory = { error("no backend") },
        )
        val store = GuiSettingsStore(
            GuiRunSettings(wakeWord = false, floatingOrb = false, speakResults = false),
        )
        val panel = DesktopGuiPanel(controller, settingsStore = store)
        try {
            assertEquals("idle", panel.statusLabel.text)
            assertEquals(OrbState.IDLE, panel.orb.state)
            assertEquals("Talk", panel.talkButton.text)
            assertFalse(panel.submitTask())
        } finally {
            panel.shutdown()
            controller.shutdown()
        }
    }
}
