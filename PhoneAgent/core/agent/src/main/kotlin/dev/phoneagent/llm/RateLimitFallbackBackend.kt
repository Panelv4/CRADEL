package dev.phoneagent.llm

/**
 * Optional 429 fallback: [primary] answers everything; only when it is still rate
 * limited after its own bounded retry is the same request sent to the fallback.
 * [fallback] is resolved lazily (null = none configured). Screenshots go to the
 * fallback only when [fallbackAllowsImages] (its own consent, never the primary's).
 */
class RateLimitFallbackBackend(
    private val primary: LlmBackend,
    private val fallback: suspend () -> Fallback?,
) : LlmBackend {
    class Fallback(val backend: LlmBackend, val allowsImages: Boolean)

    @Volatile
    private var last: LlmBackend = primary

    private suspend fun <T> withFallback(image: Boolean, send: suspend (LlmBackend) -> T): T {
        last = primary
        return try {
            send(primary)
        } catch (limited: LlmFailure.Http) {
            if (limited.code != 429) throw limited
            val next = fallback()?.takeIf { !image || it.allowsImages } ?: throw limited
            last = next.backend
            try {
                send(next.backend)
            } catch (c: kotlin.coroutines.cancellation.CancellationException) {
                throw c
            } catch (e: Exception) {
                limited.addSuppressed(e)
                throw limited
            }
        }
    }

    override suspend fun complete(messages: List<ChatMessage>, temperature: Double, maxTokens: Int) =
        withFallback(false) { it.complete(messages, temperature, maxTokens) }

    override suspend fun completeStreaming(
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int,
        onDelta: (String) -> Unit,
    ) = withFallback(false) { it.completeStreaming(messages, temperature, maxTokens, onDelta) }

    override suspend fun completeVision(
        systemPrompt: String,
        userPrompt: String,
        jpegBase64: String,
        temperature: Double,
        maxTokens: Int,
    ) = withFallback(true) { it.completeVision(systemPrompt, userPrompt, jpegBase64, temperature, maxTokens) }

    override val description: String get() = last.description
    override val lastTtfbMs: Long? get() = last.lastTtfbMs
    override val lastDurationMs: Long? get() = last.lastDurationMs
    override val lastFinishReason: String? get() = last.lastFinishReason
    override val lastConstraintsSent: Boolean get() = last.lastConstraintsSent
    override val lastRung: String get() = last.lastRung
    override val lastRequestHash: String? get() = last.lastRequestHash
    override val lastRequestChars: Int get() = last.lastRequestChars
    override val lastRequestBodyRedacted: String? get() = last.lastRequestBodyRedacted
    override val lastSerializeMs: Long? get() = last.lastSerializeMs
}
