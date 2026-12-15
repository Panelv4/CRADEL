package dev.phoneagent.agent

/**
 * Skydive-class action pacing. Default is [FAST] — waiting between see and
 * click is the old screenshot-loop tax; we do not pay it unless the user
 * asks for Deliberate (watch the cursor) or Balanced.
 *
 * We cannot stream GPT-6 live video. We *can* delete artificial delays,
 * skip the extra settle pass, drop vision payloads on Fastest, and fire a
 * speculative first tap when the tree has a unique labeled target.
 */
enum class ActionSpeed {
    DELIBERATE,
    BALANCED,
    FAST,
    FASTEST,
    ;

    /** Sleep after an action before the verify observe. */
    val delayAfterActionMs: Long
        get() = when (this) {
            DELIBERATE -> 450L
            BALANCED -> 180L
            FAST -> 40L
            FASTEST -> 0L
        }

    /** Extra beat before a second verify observe (text mode, unchanged hash). */
    val extraSettleMs: Long
        get() = when (this) {
            DELIBERATE -> 500L
            BALANCED -> 200L
            FAST -> 0L
            FASTEST -> 0L
        }

    val verifyTimeoutMs: Long
        get() = when (this) {
            DELIBERATE -> 4_000L
            BALANCED -> 2_500L
            FAST -> 700L
            FASTEST -> 220L
        }

    /** Second verify observe when the first hash didn't move. */
    val extraVerifyPass: Boolean
        get() = this == DELIBERATE || this == BALANCED

    /** Fastest never ships a screenshot — tree only. */
    val allowVision: Boolean
        get() = this != FASTEST

    val displayName: String
        get() = when (this) {
            DELIBERATE -> "Deliberate"
            BALANCED -> "Balanced"
            FAST -> "Fast"
            FASTEST -> "Fastest"
        }

    companion object {
        val DEFAULT: ActionSpeed = FAST

        fun fromPersisted(raw: String?): ActionSpeed =
            raw?.let { runCatching { valueOf(it) }.getOrNull() } ?: DEFAULT
    }
}
