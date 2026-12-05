package dev.phoneagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenBudgetTest {

    @Test
    fun `token estimate is conservative`() {
        // 400 chars -> ~100 tokens
        assertTrue(TokenBudget.estimateTokens("x".repeat(400)) >= 100)
    }

    @Test
    fun `short text is untouched`() {
        assertEquals("abc", TokenBudget.truncateToChars("abc", 100))
    }

    @Test
    fun `truncation cuts at a line boundary and marks itself`() {
        val text = (1..50).joinToString("\n") { "line $it" }
        val out = TokenBudget.truncateToChars(text, 60)
        assertTrue(out.length <= 60)
        assertTrue(out.endsWith("[truncated]"))
        assertTrue(out.lines().last().contains("truncated"))
    }

    @Test
    fun `tree budget always leaves room for a reply`() {
        val budget = TokenBudget.treeBudgetChars(totalPromptChars = 3000, fixedChars = 1500)
        assertTrue(budget > 0)
        assertTrue(budget < 3000 - 1500)
    }

    @Test
    fun `tree budget never goes to zero`() {
        assertTrue(TokenBudget.treeBudgetChars(totalPromptChars = 100, fixedChars = 500) >= 600)
    }

    // ------------------------------------------------------- context contract (P1-2)

    @Test
    fun `under-budget request fits`() {
        val c = TokenBudget.contextContract(
            system = "s".repeat(400), // ~100 tokens
            user = "u".repeat(800),   // ~200 tokens
            imageBytes = 0L,
            maxOutputTokens = 384,
            contextWindow = 8192
        )
        assertTrue(c.fits)
        assertNull(c.refusalOrNull())
    }

    @Test
    fun `over-budget request is refused with INSUFFICIENT_CONTEXT`() {
        val c = TokenBudget.contextContract(
            system = "s".repeat(40_000), // ~10k tokens
            user = "u".repeat(4_000),
            imageBytes = 0L,
            maxOutputTokens = 512,
            contextWindow = 8192
        )
        assertFalse(c.fits)
        val reason = c.refusalOrNull()
        assertNotNull(reason)
        assertTrue(reason!!.contains("INSUFFICIENT_CONTEXT"))
        assertTrue(reason.contains("context window is 8192"))
        // The refusal must state the arithmetic so the user can act on it.
        assertTrue(reason.contains("text ${c.textTokens}"))
    }

    @Test
    fun `attached image bytes count toward the contract`() {
        val textOnly = TokenBudget.contextContract(
            system = "s".repeat(12_000), // ~3k tokens
            user = "u".repeat(8_000),    // ~2k tokens
            imageBytes = 0L,
            maxOutputTokens = 384,
            contextWindow = 8192
        )
        assertTrue(textOnly.fits)

        val withImage = TokenBudget.contextContract(
            system = "s".repeat(12_000),
            user = "u".repeat(8_000),
            imageBytes = 60_000L, // ~3.7k tokens at 16 bytes/token (conservative)
            maxOutputTokens = 384,
            contextWindow = 8192
        )
        assertTrue(withImage.imageTokens > 3_000)
        assertFalse(withImage.fits)
        assertTrue(withImage.refusalOrNull()!!.contains("image ${withImage.imageTokens}"))
    }

    @Test
    fun `reply reserve is always part of the contract`() {
        val noReserve = TokenBudget.contextContract(
            system = "s".repeat(32_000), // ~8k tokens
            user = "",
            imageBytes = 0L,
            maxOutputTokens = 0,
            contextWindow = 8_200
        )
        assertTrue(noReserve.fits)
        val withReserve = noReserve.copy(outputTokens = 512)
        assertFalse(withReserve.fits)
    }
}
