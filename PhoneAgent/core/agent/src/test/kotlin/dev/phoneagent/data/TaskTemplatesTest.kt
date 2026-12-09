package dev.phoneagent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskTemplatesTest {

    @Test
    fun `template ids are unique`() {
        val ids = TaskTemplates.all().map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `every template has a title and a task`() {
        TaskTemplates.all().forEach {
            assertTrue(it.id, it.title.isNotBlank())
            assertTrue(it.id, it.task.isNotBlank())
        }
    }

    @Test
    fun `no default template asks for money or credentials`() {
        val forbidden = listOf("password", "pin", "pay", "transfer", "delete", "uninstall")
        TaskTemplates.all().forEach { template ->
            val text = template.task.lowercase()
            forbidden.forEach { word ->
                assertFalse(
                    "${template.id} mentions $word",
                    text.contains(word)
                )
            }
        }
    }

    @Test
    fun `templates are grouped by category`() {
        val grouped = TaskTemplates.byCategory()
        assertTrue(grouped.containsKey(TaskTemplates.Category.SETTINGS))
        assertTrue(grouped.containsKey(TaskTemplates.Category.APPS))
        assertEquals(
            TaskTemplates.all().size,
            grouped.values.sumOf { it.size }
        )
    }

    @Test
    fun `lookup by id works`() {
        assertEquals("Turn on Wi-Fi", TaskTemplates.byId("wifi_on")?.title)
        assertNull(TaskTemplates.byId("nope"))
    }

    @Test
    fun `fill substitutes known placeholders`() {
        val template = TaskTemplates.byId("open_app")!!
        assertEquals("Open Chrome.", TaskTemplates.fill(template, mapOf("app" to "Chrome")))
    }

    @Test
    fun `fill leaves unknown placeholders visible`() {
        val template = TaskTemplates.byId("open_app")!!
        val rendered = TaskTemplates.fill(template, emptyMap())
        assertTrue(rendered.contains("{app}"))
        assertFalse(TaskTemplates.isRunnable(rendered))
        assertEquals(listOf("app"), TaskTemplates.missingPlaceholders(rendered))
    }

    @Test
    fun `blank values do not clear a placeholder`() {
        val template = TaskTemplates.byId("open_app")!!
        val rendered = TaskTemplates.fill(template, mapOf("app" to "   "))
        assertTrue(rendered.contains("{app}"))
    }

    @Test
    fun `messaging template needs all three arguments`() {
        val template = TaskTemplates.byId("send_message")!!
        val partial = TaskTemplates.fill(template, mapOf("app" to "WhatsApp"))
        assertTrue(TaskTemplates.missingPlaceholders(partial).contains("message"))
        assertTrue(TaskTemplates.missingPlaceholders(partial).contains("contact"))

        val full = TaskTemplates.fill(
            template,
            mapOf("app" to "WhatsApp", "message" to "running late", "contact" to "Alex")
        )
        assertTrue(TaskTemplates.isRunnable(full))
        assertTrue(full.contains("running late"))
    }

    @Test
    fun `templates without placeholders are runnable as-is`() {
        TaskTemplates.all()
            .filter { it.needsArgHint == null }
            .forEach { assertTrue(it.id, TaskTemplates.isRunnable(it.task)) }
    }
}
