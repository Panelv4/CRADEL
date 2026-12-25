package dev.phoneagent.auth

import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.LlmFailure

/** Thrown when a guest has used the day's cloud allowance. The message is user-facing. */
class GuestCapException(val used: Int, val limit: Int) : Exception(
    "You've used your $limit free cloud answers for today. Connect with ChatGPT or add your own " +
        "API key to keep going. Local tools still work.",
)

/**
 * Decorator over any [LlmBackend] that runs [gate] before every model call and reports the
 * outcome. Throwing from [gate] refuses the call before the inner backend (and so the network)
 * is touched. [onFailure] / [onSuccess] are used by the ChatGPT route to update connection state;
 * other routes leave them as no-ops so a BYOK failure never changes the ChatGPT connection.
 */
class GatedBackend(
    private val inner: LlmBackend,
    private val gate: suspend () -> Unit,
    private val onFailure: (LlmFailure) -> Unit = {},
    private val onSuccess: () -> Unit = {},
) : LlmBackend {

    private suspend fun <T> guarded(call: suspend () -> T): T {
        gate()
        return try {
            call().also { onSuccess() }
        } catch (failure: LlmFailure) {
            onFailure(failure)
            throw failure
        }
    }

    override suspend fun complete(messages: List<ChatMessage>, temperature: Double, maxTokens: Int): ChatCompletionResponse =
        guarded { inner.complete(messages, temperature, maxTokens) }

    override suspend fun completeStreaming(
        messages: List<ChatMessage>,
        temperature: Double,
        maxTokens: Int,
        onDelta: (String) -> Unit,
    ): ChatCompletionResponse = guarded { inner.completeStreaming(messages, temperature, maxTokens, onDelta) }

    override suspend fun completeVision(
        systemPrompt: String,
        userPrompt: String,
        jpegBase64: String,
        temperature: Double,
        maxTokens: Int,
    ): ChatCompletionResponse = guarded {
        inner.completeVision(systemPrompt, userPrompt, jpegBase64, temperature, maxTokens)
    }

    override val description: String get() = inner.description
    override val lastTtfbMs: Long? get() = inner.lastTtfbMs
    override val lastDurationMs: Long? get() = inner.lastDurationMs
    override val lastFinishReason: String? get() = inner.lastFinishReason
    override val lastConstraintsSent: Boolean get() = inner.lastConstraintsSent
    override val lastRung: String get() = inner.lastRung
    override val lastRequestHash: String? get() = inner.lastRequestHash
    override val lastRequestChars: Int get() = inner.lastRequestChars
    override val lastRequestBodyRedacted: String? get() = inner.lastRequestBodyRedacted
    override val lastSerializeMs: Long? get() = inner.lastSerializeMs
}

/**
 * Guest cap for ONE run (or one chat turn). The first model call of a run spends one unit of the
 * daily allowance; later calls in the same run are free, so a single task is not billed per step.
 * Signed-in users and users with their own key are never counted.
 *
 * Local deterministic tools never call a model, so they never reach this gate.
 */
fun guestCapGate(limiter: GuestLimiter, isSignedIn: Boolean, hasOwnKey: Boolean): suspend () -> Unit {
    var admitted = false
    return {
        if (!admitted) {
            val decision = limiter.authorize(ActionKind.CLOUD_LLM, isSignedIn, hasOwnKey)
            if (decision is GuestDecision.LimitReached) throw GuestCapException(decision.used, decision.limit)
            admitted = true
        }
    }
}
