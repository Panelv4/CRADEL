package dev.phoneagent.agent

/**
 * Rough token accounting. A real tokenizer is a 10 MB dependency we don't need: for budgeting
 * a UI tree, chars/4 is close enough for English, and small local models have small contexts,
 * so we budget conservatively.
 */
object TokenBudget {

    const val CHARS_PER_TOKEN = 4

    fun estimateTokens(text: String): Int = (text.length / CHARS_PER_TOKEN) + 1

    /** Trims [text] to at most [maxChars], cutting at a line boundary and saying so. */
    fun truncateToChars(text: String, maxChars: Int, marker: String = "\n... [truncated]"): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        val cut = text.take(maxChars - marker.length - 1)
        val lastNewline = cut.lastIndexOf('\n')
        val body = if (lastNewline > maxChars / 2) cut.substring(0, lastNewline) else cut
        return body + marker
    }

    /**
     * Budget for the screen tree: whatever is left of the prompt budget after the fixed parts.
     * Always leaves room for the reply (the model has to emit a JSON object).
     */
    fun treeBudgetChars(totalPromptChars: Int, fixedChars: Int, reserveForReplyChars: Int = 400): Int =
        (totalPromptChars - fixedChars - reserveForReplyChars).coerceAtLeast(600)
}
