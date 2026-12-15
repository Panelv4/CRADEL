package dev.phoneagent.desktop

import dev.phoneagent.llm.ProviderProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class CliArgsTest {
    @Test fun `required flags parse`() {
        val cfg = CliArgs.parse(
            arrayOf("--task", "my task", "--endpoint", "http://x/v1", "--model", "m"),
        )
        assertEquals("my task", cfg.task)
        assertEquals("http://x/v1", cfg.endpoint)
        assertEquals("m", cfg.model)
        assertEquals(ProviderProtocol.OPENAI_COMPAT, cfg.protocol)
        assertEquals("stub", cfg.surface)
        assertEquals("http://localhost:9222", cfg.cdpUrl)
    }

    @Test fun `api key falls back to CRADEL_API_KEY env`() {
        val cfg = CliArgs.parse(arrayOf("--task", "t", "--endpoint", "e", "--model", "m"))
        // parse() reads the env directly when --api-key is absent; the assertion
        // pins the fallback to whatever the environment holds (null-safe).
        assertEquals(System.getenv("CRADEL_API_KEY"), cfg.apiKey)
        val explicit = CliArgs.parse(
            arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--api-key", "sk-x"),
        )
        assertEquals("sk-x", explicit.apiKey)
    }

    @Test fun `missing required flag fails with usage error`() {
        assertFailsWith<IllegalArgumentException> { CliArgs.parse(arrayOf()) }
        assertFailsWith<IllegalArgumentException> { CliArgs.parse(arrayOf("--task", "t")) }
    }

    @Test fun `dry run and approve all and custom audit dir`() {
        val cfg = CliArgs.parse(
            arrayOf(
                "--task", "t", "--endpoint", "e", "--model", "m",
                "--protocol", "gemini", "--max-steps", "5",
                "--dry-run", "--approve-all", "--audit-dir", "/tmp/a",
            ),
        )
        assertTrue(cfg.dryRun)
        assertTrue(cfg.approveAll)
        assertEquals(ProviderProtocol.GEMINI, cfg.protocol)
        assertEquals(5, cfg.maxSteps)
        assertEquals("/tmp/a", cfg.auditDir)
    }

    @Test fun `help flag needs no other arguments`() {
        assertTrue(CliArgs.parse(arrayOf("--help")).help)
        assertTrue(CliArgs.parse(arrayOf("-h")).help)
    }

    @Test fun `unknown flag fails`() {
        assertFailsWith<IllegalArgumentException> {
            CliArgs.parse(
                arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--bogus"),
            )
        }
    }

    @Test fun `surface and cdp url parse and validate`() {
        val cfg = CliArgs.parse(
            arrayOf(
                "--task", "t", "--endpoint", "e", "--model", "m",
                "--surface", "cdp", "--cdp-url", "http://127.0.0.1:9333",
            ),
        )
        assertEquals("cdp", cfg.surface)
        assertEquals("http://127.0.0.1:9333", cfg.cdpUrl)
        val uia = CliArgs.parse(
            arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--surface", "uia"),
        )
        assertEquals("uia", uia.surface)
        val win = CliArgs.parse(
            arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--surface", "windows"),
        )
        assertEquals("uia", win.surface)
        val ax = CliArgs.parse(
            arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--surface", "ax"),
        )
        assertEquals("ax", ax.surface)
        assertFailsWith<IllegalArgumentException> {
            CliArgs.parse(
                arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--surface", "magic"),
            )
        }
    }

    @Test fun `suggest session is opt-in`() {
        val off = CliArgs.parse(arrayOf("--task", "t", "--endpoint", "e", "--model", "m"))
        assertFalse(off.suggest, "suggestion session must default to off")
        val on = CliArgs.parse(
            arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--suggest"),
        )
        assertTrue(on.suggest)
    }
}
