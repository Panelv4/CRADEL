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

    /**
     * Conservative JPEG-bytes → tokens conversion for the context contract. Measured on the
     * device: a 768/q70 screenshot (~23.8 KB) landed in a vision prompt of ~1.4k image tokens
     * on top of ~2.7k text tokens ≈ 17 bytes/token; we round down to 16 so the estimate errs
     * on the side of "does not fit".
     */
    const val IMAGE_BYTES_PER_TOKEN = 16

    /**
     * Pre-flight check before every model request (master prompt §13): text + attached image
     * + reply reserve must fit the server's context window. Refusing here is cheap compared to
     * a truncated system prompt (the F1/H6 failure mode) or a server-side "prompt too long".
     */
    data class ContextContract(
        val textTokens: Int,
        val imageTokens: Int,
        val outputTokens: Int,
        val contextWindow: Int
    ) {
        val totalTokens: Int get() = textTokens + imageTokens + outputTokens
        val fits: Boolean get() = totalTokens <= contextWindow

        /** The INSUFFICIENT_CONTEXT reason, or null when the request fits. */
        fun refusalOrNull(): String? = if (fits) {
            null
        } else {
            "INSUFFICIENT_CONTEXT: this request needs about $totalTokens tokens " +
                "(text $textTokens + image $imageTokens + reply reserve $outputTokens) " +
                "but the context window is $contextWindow. Raise the context size " +
                "(Termux -c and the app's context setting must match) or shorten the prompt."
        }

        /** Only call when [fits] is false (the loop checks first). */
        fun refusal(): String = refusalOrNull()
            ?: error("request fits the context window; there is nothing to refuse")
    }

    fun contextContract(
        system: String,
        user: String,
        imageBytes: Long,
        maxOutputTokens: Int,
        contextWindow: Int
    ): ContextContract {
        val textTokens = estimateTokens(system) + estimateTokens(user)
        val imageTokens = if (imageBytes <= 0L) {
            0
        } else {
            (imageBytes / IMAGE_BYTES_PER_TOKEN).toInt() + 1
        }
        return ContextContract(
            textTokens = textTokens,
            imageTokens = imageTokens,
            outputTokens = maxOutputTokens.coerceAtLeast(0),
            contextWindow = contextWindow
        )
    }
}
