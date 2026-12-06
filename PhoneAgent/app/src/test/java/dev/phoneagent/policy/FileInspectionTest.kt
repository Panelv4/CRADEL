package dev.phoneagent.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4 — pure-core tests for read-only file inspection: path vetting, sensitive-path
 * refusal, honest rendering (truncation is always named), and SAF doc-id mapping.
 * Nothing here touches Android; the executor only plumbs these results.
 */
class FileInspectionTest {

    // ------------------------------------------------------------ normalize

    @Test
    fun `normalize keeps clean absolute paths`() {
        assertEquals("/storage/emulated/0/a.py", FileInspection.normalize("/storage/emulated/0/a.py"))
        assertEquals("/a/b", FileInspection.normalize("/a//b/"))
    }

    @Test
    fun `normalize refuses traversal and relative paths`() {
        assertNull(FileInspection.normalize("/a/../etc/passwd"))
        assertNull(FileInspection.normalize("relative/path"))
        assertNull(FileInspection.normalize(""))
        assertNull(FileInspection.normalize("https://evil.example/x"))
        assertNull(FileInspection.normalize("/a/\n/b"))
    }

    // ------------------------------------------------------------ sensitive paths

    @Test
    fun `credential material is refused with a precise reason`() {
        assertNotNull(FileInspection.sensitiveReason("/data/user/0/com.x/files/id_rsa"))
        assertNotNull(FileInspection.sensitiveReason("/sdcard/backup.keystore"))
        assertNotNull(FileInspection.sensitiveReason("/sdcard/.ssh/config"))
        assertNotNull(FileInspection.sensitiveReason("/sdcard/.git-credentials"))
        val reason = FileInspection.sensitiveReason("/sdcard/id_rsa")
        assertTrue(reason!!.contains("read.sensitive-path"))
    }

    @Test
    fun `ordinary source and log files are not sensitive`() {
        assertNull(FileInspection.sensitiveReason("/storage/emulated/0/Documents/main.py"))
        assertNull(FileInspection.sensitiveReason("/storage/emulated/0/Documents/build.json"))
        assertNull(FileInspection.sensitiveReason("/storage/emulated/0/Documents/keynote.md"))
    }

    @Test
    fun `plan classifies directories and files`() {
        val dir = FileInspection.plan("/storage/emulated/0/Documents/project/", null)
        assertTrue(dir is FileInspection.Plan.ListDir)
        val file = FileInspection.plan("/storage/emulated/0/Documents/project/main.py", null)
        assertTrue(file is FileInspection.Plan.ReadFile)
        val bad = FileInspection.plan("../etc", null)
        assertTrue(bad is FileInspection.Plan.Invalid)
        val secret = FileInspection.plan("/sdcard/id_rsa", null)
        assertTrue(secret is FileInspection.Plan.Deny)
    }

    // ------------------------------------------------------------ rendering

    @Test
    fun `directory listing is filtered and capped honestly`() {
        val entries = (1..250).map {
            FileInspection.DirEntry("file$it.txt", isDirectory = false, sizeBytes = 10L)
        } + FileInspection.DirEntry("notes/", isDirectory = true)
        val rendered = FileInspection.renderDirectory("/docs", entries, query = "file")
        assertTrue(rendered.startsWith("DIR /docs"))
        assertTrue(rendered.contains("filter: \"file1\""))
        assertTrue(rendered.contains("[file] file1.txt"))
        // Cap is NAMED, never silent.
        assertTrue(rendered.contains("more not shown"))
        val all = FileInspection.renderDirectory("/docs", entries, null)
        assertTrue(all.contains("251 entries"))
        assertTrue(all.contains("more not shown"))
    }

    @Test
    fun `content rendering truncates and says so`() {
        val content = "line\n".repeat(4000) // 20k chars
        val rendered = FileInspection.renderContent("/a.txt", content, totalBytes = 20000, false, null)
        assertTrue(rendered.startsWith("FILE /a.txt"))
        assertTrue(rendered.contains("truncated"))
        assertTrue(rendered.contains("use query to search the rest"))
        assertTrue(rendered.length < content.length)
    }

    @Test
    fun `query mode greps with line numbers and never invents matches`() {
        val content = buildString {
            append("def add(a, b):\n")
            append("    return a + b\n")
            append("print(add(1, 2))\n")
        }
        val hit = FileInspection.renderContent("/m.py", content, 60, false, "add")
        assertTrue(hit.contains("MATCHES /m.py"))
        assertTrue(hit.contains("2 lines"))
        assertTrue(hit.contains("1: def add(a, b):"))
        val miss = FileInspection.renderContent("/m.py", content, 60, false, "zzz")
        assertTrue(miss.contains("nothing matched"))
    }

    @Test
    fun `text extensions cover source and logs`() {
        assertTrue(FileInspection.isTextExtension("/a/Main.kt"))
        assertTrue(FileInspection.isTextExtension("/a/app.log"))
        assertTrue(FileInspection.isTextExtension("/a/Dockerfile"))
        assertFalse(FileInspection.isTextExtension("/a/photo.jpg"))
    }

    @Test
    fun `binary sniff finds nul bytes`() {
        assertTrue(FileInspection.looksBinary(byteArrayOf(1, 2, 0, 3)))
        assertFalse(FileInspection.looksBinary("hello".toByteArray()))
    }

    // ------------------------------------------------------------ SAF mapping

    @Test
    fun `tree ids map to filesystem bases without guessing`() {
        assertEquals("/storage/emulated/0", FileInspection.baseFsPathForTree("primary:"))
        assertEquals(
            "/storage/emulated/0/Documents",
            FileInspection.baseFsPathForTree("primary:Documents"),
        )
        assertEquals("/storage/ABCD-1234/Backups", FileInspection.baseFsPathForTree("ABCD-1234:Backups"))
        assertNull(FileInspection.baseFsPathForTree("weird:.."))
        assertNull(FileInspection.baseFsPathForTree(":no-volume"))
    }

    @Test
    fun `doc ids only resolve inside the granted tree`() {
        val docId = FileInspection.docIdFor(
            treeDocId = "primary:Documents",
            baseFsPath = "/storage/emulated/0/Documents",
            path = "/storage/emulated/0/Documents/app/main.py",
        )
        assertEquals("primary:Documents/app/main.py", docId)
        // Outside the grant: never mapped (no access assumed).
        assertNull(
            FileInspection.docIdFor(
                "primary:Documents",
                "/storage/emulated/0/Documents",
                "/storage/emulated/0/secret.txt",
            )
        )
        assertNull(
            FileInspection.docIdFor(
                "primary:Documents",
                "/storage/emulated/0/Documents",
                "/storage/emulated/0/Documents/../escape.txt",
            )
        )
    }
}
