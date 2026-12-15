package dev.phoneagent.memory

import java.io.File
import java.time.Instant

/**
 * Running log of what CRADEL was asked to do. Markdown checkboxes:
 * `- [x] 2026-12-03T12:00:00Z | open notepad`
 *
 * Shared by the Android app and the desktop shell.
 */
object TaskLog {

    const val FILE_NAME = "tasks.md"

    data class Item(
        val at: String,
        val title: String,
        val done: Boolean,
    )

    fun file(dir: File): File = File(dir, FILE_NAME)

    fun load(dir: File): String =
        runCatching { file(dir).takeIf { it.isFile }?.readText().orEmpty() }.getOrDefault("")

    fun parse(raw: String): List<Item> =
        raw.lineSequence().mapNotNull { line ->
            val m = LINE.matchEntire(line.trim()) ?: return@mapNotNull null
            Item(
                at = m.groupValues[2],
                title = m.groupValues[3].trim(),
                done = m.groupValues[1] == "x" || m.groupValues[1] == "X",
            )
        }.toList()

    fun appendOpen(dir: File, title: String, at: Instant = Instant.now()): Item {
        dir.mkdirs()
        val item = Item(at.toString(), title.trim().replace('\n', ' ').take(160), done = false)
        val existing = load(dir)
        val body = buildString {
            if (existing.isBlank()) appendLine("# tasks").appendLine()
            else append(existing.trimEnd()).appendLine()
            append(render(item)).appendLine()
        }
        file(dir).writeText(body)
        return item
    }

    fun mark(dir: File, title: String, done: Boolean): Boolean {
        val raw = load(dir)
        if (raw.isBlank()) return false
        val want = title.trim().replace('\n', ' ').take(160)
        var changed = false
        val updated = raw.lineSequence().joinToString("\n") { line ->
            val m = LINE.matchEntire(line.trim())
            if (!changed && m != null && m.groupValues[3].trim() == want) {
                changed = true
                render(Item(m.groupValues[2], want, done))
            } else {
                line
            }
        }
        if (changed) file(dir).writeText(if (updated.endsWith('\n')) updated else updated + '\n')
        return changed
    }

    fun render(item: Item): String {
        val box = if (item.done) "x" else " "
        return "- [$box] ${item.at} | ${item.title}"
    }

    private val LINE = Regex("""^- \[([ xX])] (\S+) \| (.+)$""")
}
