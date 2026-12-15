package dev.phoneagent.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxGuideTest {

    @Test
    fun `start command pins host to loopback`() {
        val cmd = TermuxGuide.startCommand(port = 8080, modelFile = "model.gguf")
        assertTrue(cmd.contains("--host 127.0.0.1"))
        assertTrue(cmd.contains("--port 8080"))
        // Never bind 0.0.0.0: that would expose the model to the whole Wi-Fi network.
        assertTrue(!cmd.contains("0.0.0.0"))
    }

    @Test
    fun `context and thread counts are clamped`() {
        val cmd = TermuxGuide.startCommand(8080, "m.gguf", contextSize = 999_999, threads = 99)
        assertTrue(cmd.contains("-c 32768"))
        assertTrue(cmd.contains("-t 16"))
    }

    @Test
    fun `mmproj is appended only when given`() {
        assertTrue(!TermuxGuide.startCommand(8080, "m.gguf").contains("--mmproj"))
        assertTrue(
            TermuxGuide.startCommand(8080, "m.gguf", mmproj = "mm.gguf").contains("--mmproj mm.gguf")
        )
    }

    @Test
    fun `paths with spaces are quoted`() {
        val cmd = TermuxGuide.startCommand(8080, "/sdcard/My Models/qwen 3b.gguf")
        assertTrue(cmd.contains("'/sdcard/My Models/qwen 3b.gguf'"))
    }

    @Test
    fun `single quotes in names are escaped, not broken`() {
        assertEquals("'a'\\''b.gguf'", TermuxGuide.shellQuote("a'b.gguf"))
    }

    @Test
    fun `simple paths are left unquoted`() {
        assertEquals("/sdcard/Download/model.gguf", TermuxGuide.shellQuote("/sdcard/Download/model.gguf"))
    }

    @Test
    fun `empty name becomes a quoted empty string`() {
        assertEquals("''", TermuxGuide.shellQuote(""))
    }

    @Test
    fun `full setup uses the configured port everywhere`() {
        val steps = TermuxGuide.fullSetup(9999, "/m.gguf", 4096, 4)
        assertEquals(4, steps.size)
        assertTrue(steps[2].command.contains("--port 9999"))
        assertTrue(steps[3].command.contains(":9999/v1/models"))
    }

    @Test
    fun `full setup includes the wakelock step`() {
        val steps = TermuxGuide.fullSetup(8080, "/m.gguf", 4096, 4)
        assertTrue(steps.any { it.command.contains("termux-wake-lock") })
    }

    @Test
    fun `port parsing falls back safely`() {
        assertEquals(8080, TermuxGuide.parsePort(""))
        assertEquals(8080, TermuxGuide.parsePort("abc"))
        assertEquals(8080, TermuxGuide.parsePort("70000"))
        assertEquals(8080, TermuxGuide.parsePort("0"))
        assertEquals(1234, TermuxGuide.parsePort("1234"))
    }

    @Test
    fun `grammar mode drops jinja but keeps everything else`() {
        val withJinja = TermuxGuide.startCommand(8080, "model.gguf")
        assertTrue(withJinja.contains("--jinja"))

        val without = TermuxGuide.startCommand(8080, "model.gguf", jinja = false)
        assertFalse(without.contains("--jinja"))
        assertTrue(without.contains("--host 127.0.0.1"))
        // Default context matches AppSettings.DEFAULT_CONTEXT_WINDOW (the pre-flight contract).
        assertTrue(without.contains("-c 8192"))

        val setup = TermuxGuide.fullSetup(8080, "m.gguf", 4096, 4, jinja = false)
        assertTrue(setup.none { it.command.contains("--jinja") })

        val vision = TermuxGuide.startCommand(8080, "m.gguf", mmproj = "mm.gguf", jinja = false)
        assertFalse(vision.contains("--jinja"))
        assertTrue(vision.contains("--mmproj"))
    }

    @Test
    fun `rpc worker binds loopback never all interfaces`() {
        val cmd = TermuxGuide.rpcWorkerCommand(50052)
        assertTrue(cmd.contains("--host 127.0.0.1"))
        assertFalse(cmd.contains("0.0.0.0"))
        assertTrue(cmd.contains("--port 50052"))
    }

    @Test
    fun `rpc coordinator appends scheduler endpoints`() {
        val cmd = TermuxGuide.rpcCoordinatorCommand(
            port = 8080,
            modelFile = "m.gguf",
            contextSize = 4096,
            threads = 4,
            rpcEndpoints = listOf("10.0.0.8:50052", "10.0.0.4:50052"),
        )
        assertTrue(cmd.contains("--rpc 10.0.0.8:50052,10.0.0.4:50052"))
        assertTrue(cmd.contains("--host 127.0.0.1"))
    }
}
