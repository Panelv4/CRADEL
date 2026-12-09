package dev.phoneagent.desktop

import dev.phoneagent.llm.ProviderProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class CliArgsTest {
    @Test fun `required flags parse`() {
        val cfg = CliArgs.parse(
            arrayOf("--task", "my task", "--endpoint", "http://x/v1", "--model", "m"),
            env = { null },
        )
        assertEquals("my task", cfg.task)
        assertEquals("http://x/v1", cfg.endpoint)
        assertEquals("m", cfg.model)
        assertEquals(ProviderProtocol.OpenAI, cfg.protocol)
        assertEquals("stub", cfg.surface)
        assertEquals("http://localhost:9222", cfg.cdpUrl)
    }

    @Test fun `api key falls back to CRADEL_API_KEY env`() {
        val cfg = CliArgs.parse(
            arrayOf("--task", "t", "--endpoint", "e", "--model", "m"),
            env = { name -> if (name == "CRADEL_API_KEY") "sk-env" else null },
        )
        assertEquals("sk-env", cfg.apiKey)
    }

    @Test fun `missing required flag fails with usage error`() {
        assertFailsWith<IllegalArgumentException> { CliArgs.parse(arrayOf(), env = { null }) }
        assertFailsWith<IllegalArgumentException> {
            CliArgs.parse(arrayOf("--task", "t"), env = { null })
        }
    }

    @Test fun `dry run and approve all and custom audit dir`() {
        val cfg = CliArgs.parse(
            arrayOf(
                "--task", "t", "--endpoint", "e", "--model", "m",
                "--protocol", "gemini", "--max-steps", "5",
                "--dry-run", "--approve-all", "--audit-dir", "/tmp/a",
            ),
            env = { null },
        )
        assertTrue(cfg.dryRun)
        assertTrue(cfg.approveAll)
        assertEquals(ProviderProtocol.Gemini, cfg.protocol)
        assertEquals(5, cfg.maxSteps)
        assertEquals("/tmp/a", cfg.auditDir)
    }

    @Test fun `help flag needs no other arguments`() {
        assertTrue(CliArgs.parse(arrayOf("--help"), env = { null }).help)
        assertTrue(CliArgs.parse(arrayOf("-h"), env = { null }).help)
    }

    @Test fun `unknown flag fails`() {
        assertFailsWith<IllegalArgumentException> {
            CliArgs.parse(
                arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--bogus"),
                env = { null },
            )
        }
    }

    @Test fun `surface and cdp url parse and validate`() {
        val cfg = CliArgs.parse(
            arrayOf(
                "--task", "t", "--endpoint", "e", "--model", "m",
                "--surface", "cdp", "--cdp-url", "http://127.0.0.1:9333",
            ),
            env = { null },
        )
        assertEquals("cdp", cfg.surface)
        assertEquals("http://127.0.0.1:9333", cfg.cdpUrl)
        assertFailsWith<IllegalArgumentException> {
            CliArgs.parse(
                arrayOf("--task", "t", "--endpoint", "e", "--model", "m", "--surface", "magic"),
                env = { null },
            )
        }
    }
}
