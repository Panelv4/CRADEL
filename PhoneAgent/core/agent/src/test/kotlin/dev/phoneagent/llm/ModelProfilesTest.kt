package dev.phoneagent.llm

import dev.phoneagent.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelProfilesTest {

    @Test
    fun `explicit profile ids resolve to themselves`() {
        for (profile in ModelProfiles.ALL) {
            assertEquals(profile, ModelProfiles.resolve(profile.id, "http://127.0.0.1:8080/v1", "x"))
        }
    }

    @Test
    fun `auto picks hosted for remote endpoints`() {
        val resolved = ModelProfiles.resolve(
            "auto", "https://api.openai.com/v1", "gpt-4o-mini"
        )
        assertEquals(ModelProfiles.HOSTED, resolved)
    }

    @Test
    fun `auto picks the small profile for tiny local model names`() {
        assertEquals(
            ModelProfiles.SMALL_LOCAL,
            ModelProfiles.resolve("auto", "http://127.0.0.1:8080/v1", "SmolVLM-500M-Instruct-GGUF")
        )
        assertEquals(
            ModelProfiles.SMALL_LOCAL,
            ModelProfiles.resolve("auto", "http://127.0.0.1:8080/v1", "qwen2.5-1.5b-instruct")
        )
    }

    @Test
    fun `auto picks the medium profile for the default local model`() {
        assertEquals(
            ModelProfiles.MEDIUM_LOCAL,
            ModelProfiles.resolve("auto", AppSettings.DEFAULT_BASE_URL, AppSettings.DEFAULT_MODEL)
        )
    }

    @Test
    fun `unknown ids fall back to auto`() {
        assertEquals(
            ModelProfiles.MEDIUM_LOCAL,
            ModelProfiles.resolve("bogus", AppSettings.DEFAULT_BASE_URL, AppSettings.DEFAULT_MODEL)
        )
    }

    @Test
    fun `budgets scale with model class and stay sane`() {
        val small = ModelProfiles.SMALL_LOCAL
        val medium = ModelProfiles.MEDIUM_LOCAL
        val hosted = ModelProfiles.HOSTED

        assertTrue(small.treeBudgetChars < medium.treeBudgetChars)
        assertTrue(medium.treeBudgetChars < hosted.treeBudgetChars)
        assertTrue(small.outputTokenBudget <= medium.outputTokenBudget)
        assertTrue(medium.outputTokenBudget <= hosted.outputTokenBudget)
        assertTrue(small.timeoutMs >= medium.timeoutMs) // small models get more patience
        assertTrue(hosted.timeoutMs in 10_000..120_000)
        assertTrue(small.temperature <= medium.temperature)
        assertTrue(small.historyKeepVerbatim <= medium.historyKeepVerbatim)

        // Every profile keeps a usable minimum screen budget (TokenBudget floor is 600).
        for (p in ModelProfiles.ALL) {
            assertTrue("${p.id} tree budget too small", p.treeBudgetChars >= 600)
            assertTrue("${p.id} prompt budget must exceed its tree budget",
                p.promptBudgetChars > p.treeBudgetChars)
            assertTrue("${p.id} output budget below practical minimum",
                p.outputTokenBudget >= 128)
        }
    }

    @Test
    fun `resolve from settings honours an explicit profile`() {
        val settings = AppSettings(modelProfile = "hosted")
        assertEquals(ModelProfiles.HOSTED, ModelProfiles.resolve(settings))
    }
}
