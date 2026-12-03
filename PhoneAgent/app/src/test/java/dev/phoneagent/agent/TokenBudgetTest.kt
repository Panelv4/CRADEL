package dev.phoneagent.agent

import org.junit.Assert.assertEquals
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
}
