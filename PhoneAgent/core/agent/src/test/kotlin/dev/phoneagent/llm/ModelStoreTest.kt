package dev.phoneagent.llm

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P6-2 — the trust contract for model artifacts: names never escape the directory,
 * missing/corrupt/ok are distinguished honestly, and hashes are checked against
 * published SHA-256 vectors (no self-referential "verification").
 */
class ModelStoreTest {

    private fun tempDir(): File = Files.createTempDirectory("model-store").toFile()

    // ------------------------------------------------------------ sanitization

    @Test
    fun `path traversal never escapes the models directory`() {
        val dir = tempDir()
        for (evil in listOf("../../etc/passwd", "..\\..\\windows", "/etc/shadow", "a/b/c.gguf")) {
            val file = ModelStore.fileFor(dir, evil)
            assertEquals(
                "must be a direct child: $evil -> ${file.path}",
                dir.canonicalFile,
                file.parentFile.canonicalFile,
            )
            assertFalse("name must not contain separators: ${file.name}", file.name.contains('/'))
        }
    }

    @Test
    fun `normal model ids keep their readable name`() {
        val dir = tempDir()
        assertEquals(
            "LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
            ModelStore.fileFor(dir, "LFM2.5-1.2B-Instruct-Q4_K_M.gguf").name,
        )
    }

    @Test
    fun `ids that sanitize to nothing get a deterministic fallback`() {
        assertEquals("model", ModelStore.sanitizeFileName(""))
        assertEquals("model", ModelStore.sanitizeFileName("///"))
        assertEquals("model", ModelStore.sanitizeFileName("..."))
        // ordinary words survive; spaces become underscores
        assertEquals("my_model", ModelStore.sanitizeFileName("my model"))
    }

    // ----------------------------------------------------------------- verify

    @Test
    fun `missing file is MISSING`() {
        val report = ModelStore.verify(File(tempDir(), "nope.gguf"), expectedSha256 = "abc")
        assertEquals(ModelStore.State.MISSING, report.state)
        assertFalse(report.isUsable)
    }

    @Test
    fun `sha256 matches the published vector for empty input`() {
        // sha256("") = e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855
        val empty = File(tempDir(), "empty.bin").apply { writeBytes(ByteArray(0)) }
        val report = ModelStore.verify(
            empty,
            expectedSha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        )
        // an empty file is corrupt for a model regardless of the vector — size gate first
        assertEquals(ModelStore.State.CORRUPT, report.state)
        assertTrue(report.detail.contains("empty"))
    }

    @Test
    fun `known vector abc verifies and a wrong hash corrupts`() {
        val file = File(tempDir(), "abc.bin").apply { writeBytes("abc".toByteArray()) }
        val good = ModelStore.verify(
            file,
            expectedSha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        )
        assertEquals(ModelStore.State.OK, good.state)
        assertTrue(good.isUsable)
        assertTrue(good.detail.contains("verified"))

        val bad = ModelStore.verify(file, expectedSha256 = "0".repeat(64))
        assertEquals(ModelStore.State.CORRUPT, bad.state)
        assertFalse(bad.isUsable)
        assertTrue("names both hashes", bad.detail.contains("expected=") && bad.detail.contains("actual="))
    }

    @Test
    fun `hash comparison is case-insensitive hex`() {
        val file = File(tempDir(), "abc.bin").apply { writeBytes("abc".toByteArray()) }
        val report = ModelStore.verify(
            file,
            expectedSha256 = "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD",
        )
        assertEquals(ModelStore.State.OK, report.state)
    }

    @Test
    fun `no expected hash is honest — OK only when non-empty, labeled unverified`() {
        val file = File(tempDir(), "m.gguf").apply { writeBytes(ByteArray(10) { 1 }) }
        val report = ModelStore.verify(file, expectedSha256 = null)
        assertEquals(ModelStore.State.OK, report.state)
        assertTrue("must say unverified", report.detail.contains("unverified"))
    }

    @Test
    fun `empty file without a hash is still corrupt`() {
        val file = File(tempDir(), "m.gguf").apply { writeBytes(ByteArray(0)) }
        assertEquals(ModelStore.State.CORRUPT, ModelStore.verify(file).state)
    }

    @Test
    fun `sha256 streams the real content`() {
        val file = File(tempDir(), "x.bin").apply { writeBytes(ByteArray(200_000) { (it % 251).toByte() }) }
        val a = ModelStore.sha256Of(file)
        val b = ModelStore.sha256Of(file)
        assertEquals(a, b)
        assertEquals(64, a.length)
        assertTrue(a.all { it in "0123456789abcdef" })
    }
}
