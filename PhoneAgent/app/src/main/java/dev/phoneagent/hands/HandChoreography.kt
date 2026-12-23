package dev.phoneagent.hands

import kotlin.math.ceil

/**
 * Deterministic choreography: every kind of performed action maps to its own miniature-hand
 * animation timeline. Pure Kotlin, no Android — the timelines are JVM-unit-tested in CI.
 *
 * Design rules that are enforced here and covered by tests:
 *  - An animation plan exists only FOR an event; no event -> no plan -> no visible hands.
 *    The hands can never depict an action the agent did not perform.
 *  - Plans describe motion only. Nothing in the execution path ever awaits a plan, so
 *    decorative animation can never delay a real action.
 */

/** One named segment of a gesture, with its duration in milliseconds. */
data class GesturePhase(val name: String, val durationMs: Long)

/** The full timeline for one performed action. [handCount] is 1 or 2 miniature hands. */
data class GesturePlan(
    val kind: HandActionKind,
    val phases: List<GesturePhase>,
    val handCount: Int,
) {
    val totalMs: Long get() = phases.sumOf { it.durationMs }

    /** Start time (offset from gesture start) of the phase named [name], or null. */
    fun phaseStartMs(name: String): Long? {
        var at = 0L
        for (p in phases) {
            if (p.name == name) return at
            at += p.durationMs
        }
        return null
    }

    fun phaseDurationMs(name: String): Long = phases.firstOrNull { it.name == name }?.durationMs ?: 0L
}

object HandChoreography {

    const val EMERGE = "emerge"
    const val GRIP = "grip"
    const val PRESS = "press"
    const val RELEASE = "release"
    const val APPROACH = "approach"
    const val GLIDE = "glide"
    const val LIFT = "lift"
    const val TYPE_RUN = "type-run"
    const val SELECT_TRACE = "select-trace"
    const val TRANSFER_OUT = "transfer-out"
    const val TRANSFER_BACK = "transfer-back"
    const val RETRACT = "retract"
    const val SETTLE = "settle"

    /** One finger tap per typed character, at a natural (fast but visible) tempo. */
    const val KEYSTROKE_MS = 70L

    /** Keep the typing burst bounded so a 400-char paste does not animate for half a minute. */
    const val MAX_TYPE_MS = 2_400L

    fun planFor(event: HandActionEvent): GesturePlan = when (event.kind) {
        // Opening apps: fingers emerge from behind the icon, grip its top, pressing motion.
        HandActionKind.APP_OPEN -> GesturePlan(
            kind = event.kind,
            handCount = 2,
            phases = listOf(
                GesturePhase(EMERGE, 170),
                GesturePhase(GRIP, 150),
                GesturePhase(PRESS, 120),
                GesturePhase(RELEASE, 160),
            ),
        )

        // Tapping: a fingertip gently presses the target element.
        HandActionKind.TAP -> GesturePlan(
            kind = event.kind,
            handCount = 1,
            phases = listOf(
                GesturePhase(APPROACH, 110),
                GesturePhase(PRESS, 110),
                GesturePhase(LIFT, 130),
            ),
        )

        // Typing: tiny fingers move alternately, one movement per character actually typed.
        HandActionKind.TYPE -> GesturePlan(
            kind = event.kind,
            handCount = 2,
            phases = listOf(
                GesturePhase(APPROACH, 120),
                GesturePhase(TYPE_RUN, typingDurationMs(event.charCount)),
                GesturePhase(LIFT, 140),
            ),
        )

        // Scrolling: natural swipes, one glide per real scroll repeat.
        HandActionKind.SCROLL -> GesturePlan(
            kind = event.kind,
            handCount = 1,
            phases = listOf(
                GesturePhase(APPROACH, 100),
                GesturePhase(GLIDE, SCROLL_GLIDE_MS * event.amount.coerceAtLeast(1)),
                GesturePhase(LIFT, 120),
            ),
        )

        // Raw swipe: the finger traces the exact real gesture vector over its real duration.
        HandActionKind.SWIPE -> GesturePlan(
            kind = event.kind,
            handCount = 1,
            phases = listOf(
                GesturePhase(APPROACH, 90),
                GesturePhase(GLIDE, swipeDurationMs(event)),
                GesturePhase(LIFT, 110),
            ),
        )

        // Navigation: an appropriate edge swipe, matching the real global action.
        HandActionKind.NAVIGATE -> GesturePlan(
            kind = event.kind,
            handCount = 1,
            phases = listOf(
                GesturePhase(APPROACH, 100),
                GesturePhase(GLIDE, 240),
                GesturePhase(LIFT, 120),
            ),
        )

        // Selecting: a subtle gesture tracing the real field's lower edge.
        HandActionKind.SELECT -> GesturePlan(
            kind = event.kind,
            handCount = 1,
            phases = listOf(
                GesturePhase(APPROACH, 100),
                GesturePhase(SELECT_TRACE, 260),
                GesturePhase(LIFT, 130),
            ),
        )

        // Copying: hands move naturally between source and destination.
        HandActionKind.COPY_TRANSFER -> GesturePlan(
            kind = event.kind,
            handCount = 2,
            phases = listOf(
                GesturePhase(APPROACH, 110),
                GesturePhase(TRANSFER_OUT, 240),
                GesturePhase(TRANSFER_BACK, 220),
                GesturePhase(RELEASE, 140),
            ),
        )

        // Idle: hands disappear / remain hidden. Zero-length plan => fully transparent.
        HandActionKind.IDLE -> GesturePlan(
            kind = event.kind,
            handCount = 0,
            phases = listOf(GesturePhase(SETTLE, 1)),
        )

        // Completion: hands retract naturally once the real run has finished.
        HandActionKind.COMPLETE -> GesturePlan(
            kind = event.kind,
            handCount = 2,
            phases = listOf(GesturePhase(RETRACT, 300)),
        )
    }

    /** Typing is synchronized with the actual characters typed: one tap per character. */
    fun typingDurationMs(charCount: Int): Long {
        val taps = charCount.coerceAtLeast(1)
        return (taps * KEYSTROKE_MS).coerceAtMost(MAX_TYPE_MS)
    }

    /** How many finger taps the typing animation performs — exactly the characters typed. */
    fun keystrokeCount(event: HandActionEvent): Int = event.charCount.coerceAtLeast(0)

    /** Index of the finger tap that should be pressing at [elapsedInTypeRunMs], or -1. */
    fun keystrokeIndexAt(event: HandActionEvent, elapsedInTypeRunMs: Long): Int {
        val count = keystrokeCount(event)
        if (count <= 0 || elapsedInTypeRunMs < 0) return -1
        val perTap = if (count * KEYSTROKE_MS <= MAX_TYPE_MS) KEYSTROKE_MS else MAX_TYPE_MS / count
        val idx = (elapsedInTypeRunMs / perTap.coerceAtLeast(1)).toInt()
        return if (idx in 0 until count) idx else -1
    }

    /** Scroll glide per repeat — matches the real 260 ms drag the executor dispatches. */
    const val SCROLL_GLIDE_MS = 260L

    /** A raw swipe animates for the real gesture duration (bounded for very long drags). */
    fun swipeDurationMs(event: HandActionEvent): Long {
        val dx = (event.endX - event.x).toDouble()
        val dy = (event.endY - event.y).toDouble()
        val distance = kotlin.math.sqrt(dx * dx + dy * dy)
        // ~1 px/ms of finger travel reads as natural; bounded both ways.
        return ceil(distance).toLong().coerceIn(120L, 900L)
    }
}
