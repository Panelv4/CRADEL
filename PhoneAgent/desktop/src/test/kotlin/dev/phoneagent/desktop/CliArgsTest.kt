package dev.phoneagent.desktop

import dev.phoneagent.llm.ProviderProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CliArgsTest {

    @Test
    fun `parses a full argument line`() {
        val cfg = CliArgs.parse(
            arrayOf(
                "--task", "turn on wifi",
                "--endpoint", "http://localhost:11434/v1",
                "--model", "qwen3",
                "--protocol", "gemini",
                "--api-key", "k",
                "--max-steps", "7",
                "--audit-dir", "/tmp/audit",
                "--dry-run",
                "--approve-all",
            )
        )
        assertEquals("turn on wifi", cfg.task)
        assertEquals("http://localhost:11434/v1", cfg.endpoint)
        assertEquals("qwen3", cfg.model)
        assertEquals(ProviderProtocol.GEMINI, cfg.protocol)
        assertEquals("k", cfg.apiKey)
        assertEquals(7, cfg.maxSteps)
        assertEquals("/tmp/audit", cfg.auditDir)
        assertTrue(cfg.dryRun)
        assertTrue(cfg.approveAll)
        assertFalse(cfg.help)
    }

    @Test
    fun `openai is the default protocol`() {
        val cfg = CliArgs.parse(arrayOf("--task", "t", "--endpoint", "e", "--model", "m"))
        assertEquals(ProviderProtocol.OPENAI_COMPAT, cfg.protocol)
        assertEquals(30, cfg.maxSteps)
        assertEquals("audit", cfg.auditDir)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `missing task is a usage error`() {
        CliArgs.parse(arrayOf("--endpoint", "e", "--model", "m"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `missing endpoint is a usage error`() {
        CliArgs.parse(arrayOf("--task", "t", "--model", "m"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown flag is rejected`() {
        CliArgs.parse(arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--frobnicate"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `non-numeric max-steps is rejected`() {
        CliArgs.parse(arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--max-steps", "many"))
    }

    @Test
    fun `help does not require other flags`() {
        val cfg = CliArgs.parse(arrayOf("--help"))
        assertTrue(cfg.help)
    }
}
