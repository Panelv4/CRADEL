package dev.phoneagent.memory

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserMemoryTest {

    @Test
    fun `secret names are rejected`() {
        assertTrue(UserMemory.isSecret("id_rsa"))
        assertTrue(UserMemory.isSecret(".env.local"))
        assertTrue(UserMemory.isSecret("credentials.json"))
        assertFalse(UserMemory.isSecret("notes.md"))
        assertFalse(UserMemory.isSecret("syllabus.pdf"))
    }

    @Test
    fun `absorb writes names not whole-disk dump`() {
        val root = Files.createTempDirectory("craedel-abs").toFile()
        val desk = java.io.File(root, "Desktop").apply { mkdirs() }
        java.io.File(desk, "todo.md").writeText("buy milk\nmore")
        java.io.File(desk, ".env").writeText("SECRET=1")
        java.io.File(desk, "id_rsa").writeText("nope")
        val docs = java.io.File(root, "Documents").apply { mkdirs() }
        java.io.File(docs, "essay.txt").writeText("hello class")
        val snap = UserMemory.scanHome(
            home = root,
            gmail = "me@gmail.com",
            canvas = "Ada @ school.instructure.com",
        )
        val out = UserMemory.absorb(root, snap)
        val text = out.readText()
        assertTrue(text.contains("gmail: me@gmail.com"), text)
        assertTrue(text.contains("todo.md"), text)
        assertTrue(text.contains("buy milk"), text)
        assertFalse(text.contains("SECRET=1"), text)
        assertFalse(text.contains("id_rsa"), text)
        val summary = UserMemory.renderSummary(text)
        assertTrue(summary.contains("gmail"), summary)
        assertTrue(summary.length <= UserMemory.MAX_SUMMARY_CHARS)
    }

    @Test
    fun `scanNames keeps photo file names without reading bytes`() {
        val dir = Files.createTempDirectory("craedel-pics").toFile()
        java.io.File(dir, "IMG_001.jpg").writeText("not a real jpeg")
        java.io.File(dir, "notes.md").writeText("hello")
        val names = UserMemory.scanNames(dir)
        assertTrue(names.any { it.name == "IMG_001.jpg" })
        assertTrue(names.all { it.preview == null })
        val skipped = UserMemory.scanFolder(dir)
        assertFalse(skipped.any { it.name.endsWith(".jpg") })
    }
}
