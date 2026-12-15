package dev.phoneagent.desktop.gui

import dev.phoneagent.desktop.memory.UserMemory
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue

class LifePanelTest {

    @Test
    fun `absorb writes user md headless without a dialog`() {
        val dir = Files.createTempDirectory("craedel-life").toFile()
        java.io.File(dir, "Desktop").mkdirs()
        java.io.File(dir, "Desktop/note.md").writeText("hello")
        val store = GuiSettingsStore(
            GuiRunSettings(
                auditDir = dir.absolutePath,
                memoryDir = dir.absolutePath,
                gmailAddress = "a@b.com",
            ),
        )
        val panel = LifePanel(store, { dir }, home = dir)
        val file = panel.absorb(interactive = false)
        assertTrue(file != null && file.isFile)
        val text = UserMemory.load(dir)
        assertTrue(text.contains("gmail: a@b.com"), text)
        assertTrue(text.contains("note.md"), text)
    }
}
