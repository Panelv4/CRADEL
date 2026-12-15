package dev.phoneagent.desktop.memory

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TaskLogTest {

    @Test
    fun `append then mark done`() {
        val dir = Files.createTempDirectory("craedel-tasks").toFile()
        TaskLog.appendOpen(dir, "open notepad")
        val open = TaskLog.parse(TaskLog.load(dir))
        assertEquals(1, open.size)
        assertFalse(open[0].done)
        assertEquals("open notepad", open[0].title)
        assertTrue(TaskLog.mark(dir, "open notepad", done = true))
        val done = TaskLog.parse(TaskLog.load(dir))
        assertTrue(done[0].done)
        assertTrue(TaskLog.load(dir).contains("- [x]"), TaskLog.load(dir))
    }
}
