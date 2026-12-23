package dev.phoneagent.hands

import kotlin.math.max
import kotlin.math.min

/**
 * Pure geometry for the miniature hands: given the performed [HandActionEvent], its
 * [GesturePlan] and elapsed time, produce everything the Canvas renderer needs.
 *
 * Everything here is deterministic and Android-free so CI unit tests can prove:
 *  - the pressing fingertip lands exactly on the real target coordinate;
 *  - the swiping finger travels exactly between the real gesture endpoints;
 *  - geometry scales with the real screen size and the real element bounds;
 *  - no event / idle / finished gesture always yields a hidden (alpha 0) frame.
 */

/** One miniature hand's render state, in screen pixels and radians. */
data class HandPose(
    /** Where the wrist/base of the palm sits, in screen pixels. */
    val wristX: Float,
    val wristY: Float,
    /** Direction the fingers point, in radians (0 = up, positive = clockwise). */
    val rotation: Float,
    /** Overall size of the hand in pixels (wrist to fingertip when extended). */
    val sizePx: Float,
    /** 0 = fingers extended, 1 = fully curled/gripping. */
    val curl: Float,
    /** Index finger press amount 0..1 (1 = pressing down on the target). */
    val press: Float,
    /** 0..1 visibility of this hand. */
    val alpha: Float,
    /** True when this hand should render mirrored (left hand). */
    val mirrored: Boolean,
)

/** A complete frame for the overlay: up to two hands plus global visibility. */
data class HandsFrame(
    val left: HandPose?,
    val right: HandPose?,
    /** Overall multiplier applied to both hands (fade in/out, hidden = 0). */
    val alpha: Float,
) {
    val visible: Boolean get() = alpha > 0.01f && (left != null || right != null)

    companion object {
        val HIDDEN = HandsFrame(left = null, right = null, alpha = 0f)
    }
}

object HandPoseEngine {

    /** A miniature hand is ~44dp tall; never oversized, never a cursor-sized dot. */
    const val BASE_HAND_DP = 44f

    /**
     * Hand size for a target: miniature relative to the element it acts on, so hands read
     * as tiny helpers, never oversized props. [density] is displayMetrics.density.
     */
    fun handSizePx(density: Float, bounds: ScreenRect?): Float {
        val base = BASE_HAND_DP * density
        if (bounds == null || bounds.isEmpty) return base
        // Roughly the element's height, clamped to [60%, 130%] of the base size.
        val relative = bounds.height * 0.95f
        return relative.coerceIn(base * 0.6f, base * 1.3f)
    }

    /** Smooth 0..1 easing used for every phase transition (no robotic linear pops). */
    fun ease(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    /**
     * The fingertip position of a hand pose — the point that must coincide with the real
     * target coordinate during a press. Fingers point along [HandPose.rotation]; the
     * fingertip sits [sizePx] away from the wrist along that direction (0 rad = up).
     */
    fun fingertipX(pose: HandPose): Float = pose.wristX + pose.sizePx * kotlin.math.sin(pose.rotation)

    fun fingertipY(pose: HandPose): Float = pose.wristY - pose.sizePx * kotlin.math.cos(pose.rotation)

    /** Wrist position that places the fingertip exactly on (targetX, targetY). */
    fun wristForFingertip(targetX: Float, targetY: Float, rotation: Float, sizePx: Float): Pair<Float, Float> =
        Pair(targetX - sizePx * kotlin.math.sin(rotation), targetY + sizePx * kotlin.math.cos(rotation))

    /**
     * The frame to render at [elapsedMs] after the event arrived.
     *
     * [screenW]/[screenH] are the real overlay dimensions in pixels; [density] is the
     * display density. Returns [HandsFrame.HIDDEN] whenever nothing should be visible:
     * idle events, finished gestures, or zero-size screens.
     */
    fun frameAt(
        event: HandActionEvent?,
        plan: GesturePlan?,
        elapsedMs: Long,
        screenW: Int,
        screenH: Int,
        density: Float,
    ): HandsFrame {
        if (event == null || plan == null) return HandsFrame.HIDDEN
        if (event.kind == HandActionKind.IDLE) return HandsFrame.HIDDEN
        if (screenW <= 0 || screenH <= 0 || plan.totalMs <= 0) return HandsFrame.HIDDEN
        if (elapsedMs < 0 || elapsedMs >= plan.totalMs) return HandsFrame.HIDDEN

        val size = handSizePx(density, event.bounds)
        val fadeIn = ease(elapsedMs / 90f)
        val fadeOut = ease((plan.totalMs - elapsedMs) / 120f)
        val alpha = min(fadeIn, fadeOut)
        if (alpha <= 0.01f) return HandsFrame.HIDDEN

        return when (event.kind) {
            HandActionKind.APP_OPEN -> appOpenFrame(event, plan, elapsedMs, screenW, screenH, size, alpha)
            HandActionKind.TAP -> tapFrame(event, plan, elapsedMs, size, alpha)
            HandActionKind.TYPE -> typeFrame(event, plan, elapsedMs, screenW, screenH, size, alpha)
            HandActionKind.SCROLL -> glideFrame(event, plan, elapsedMs, size, alpha, isScroll = true)
            HandActionKind.SWIPE -> glideFrame(event, plan, elapsedMs, size, alpha, isScroll = false)
            HandActionKind.NAVIGATE -> navigateFrame(event, plan, elapsedMs, screenW, screenH, size, alpha)
            HandActionKind.SELECT -> selectFrame(event, plan, elapsedMs, screenW, screenH, size, alpha)
            HandActionKind.COPY_TRANSFER -> copyFrame(event, plan, elapsedMs, screenW, screenH, size, alpha)
            HandActionKind.IDLE -> HandsFrame.HIDDEN
            HandActionKind.COMPLETE -> completeFrame(plan, elapsedMs, screenW, screenH, size, alpha)
        }
    }

    /**
     * Where an action happened when the real element bounds are unknown: the event's own
     * real coordinates when present, otherwise a neutral point near the bottom centre of
     * the real screen. Hands must never render at a meaningless (0,0).
     */
    fun anchorFor(event: HandActionEvent, screenW: Int, screenH: Int): Pair<Float, Float> {
        if (event.x != 0 || event.y != 0) return event.x.toFloat() to event.y.toFloat()
        return screenW / 2f to screenH * 0.78f
    }

    // ------------------------------------------------------------------ app open

    /**
     * Fingers emerge from behind the icon's upper edge, grip its top, press, release.
     * When the real icon bounds are known the hands grip the REAL icon's top edge;
     * without bounds they perform the same motion near the bottom of the screen.
     */
    private fun appOpenFrame(
        event: HandActionEvent,
        plan: GesturePlan,
        elapsedMs: Long,
        screenW: Int,
        screenH: Int,
        size: Float,
        alpha: Float,
    ): HandsFrame {
        val bounds = event.bounds
        val (anchorX, anchorY) = anchorFor(event, screenW, screenH)
        val centerX = bounds?.centerX?.toFloat() ?: anchorX
        val topY = bounds?.top?.toFloat() ?: anchorY
        val halfSpan = max((bounds?.width ?: 0) / 2f, size * 0.55f)

        val emergeAt = plan.phaseStartMs(HandChoreography.EMERGE) ?: 0L
        val gripAt = plan.phaseStartMs(HandChoreography.GRIP) ?: 0L
        val pressAt = plan.phaseStartMs(HandChoreography.PRESS) ?: 0L
        val releaseAt = plan.phaseStartMs(HandChoreography.RELEASE) ?: 0L

        // Rise from below the icon's top edge to it (emerging from behind the element).
        val emergeT = ease((elapsedMs - emergeAt) / 170f)
        val wristY = lerp(topY + size * 0.9f, topY + size * 0.35f, emergeT)

        // Grip: fingers curl over the top edge.
        val gripT = ease((elapsedMs - gripAt) / 150f)
        val curl = lerp(0.15f, 0.55f, gripT)

        // Press: both hands dip a few pixels onto the icon.
        val pressT = ease((elapsedMs - pressAt) / 120f)
        val dip = if (elapsedMs in pressAt until releaseAt) pressT * size * 0.14f else 0f

        // Release: uncurl and settle.
        val releaseT = ease((elapsedMs - releaseAt) / 160f)
        val finalCurl = lerp(curl, 0.1f, releaseT)
        val settle = releaseT * size * 0.2f

        val left = HandPose(
            wristX = centerX - halfSpan,
            wristY = wristY + dip + settle,
            rotation = 0.16f,
            sizePx = size,
            curl = finalCurl,
            press = pressT * (1f - releaseT),
            alpha = 1f,
            mirrored = true,
        )
        val right = left.copy(wristX = centerX + halfSpan, rotation = -0.16f, mirrored = false)
        return HandsFrame(left = left, right = right, alpha = alpha)
    }

    // ------------------------------------------------------------------ tap

    /** A fingertip gently presses the real target coordinate and lifts. */
    private fun tapFrame(
        event: HandActionEvent,
        plan: GesturePlan,
        elapsedMs: Long,
        size: Float,
        alpha: Float,
    ): HandsFrame {
        val rotation = 0.22f // fingers point up, slightly tilted — a natural approach angle.
        val approachAt = plan.phaseStartMs(HandChoreography.APPROACH) ?: 0L
        val pressAt = plan.phaseStartMs(HandChoreography.PRESS) ?: 0L
        val liftAt = plan.phaseStartMs(HandChoreography.LIFT) ?: 0L

        val (targetX, targetY) = event.x.toFloat() to event.y.toFloat()
        val (wx, wy) = wristForFingertip(targetX, targetY, rotation, size)

        // Approach: fingertip descends from just above the target onto it.
        val approachT = ease((elapsedMs - approachAt) / 110f)
        val liftT = ease((elapsedMs - liftAt) / 130f)
        val hover = size * 0.35f
        val offsetY = lerp(-hover, 0f, approachT) - liftT * hover

        val pressing = elapsedMs in pressAt until liftAt
        val pose = HandPose(
            wristX = wx,
            wristY = wy + offsetY,
            rotation = rotation,
            sizePx = size,
            curl = 0.18f,
            press = if (pressing) 1f else 0f,
            alpha = 1f,
            mirrored = false,
        )
        return HandsFrame(left = null, right = pose, alpha = alpha)
    }

    // ------------------------------------------------------------------ typing

    /**
     * Tiny fingers alternate over the real field, one press per character actually typed.
     * Left and right hands take turns; the pressing fingertip dips toward the field.
     */
    private fun typeFrame(
        event: HandActionEvent,
        plan: GesturePlan,
        elapsedMs: Long,
        screenW: Int,
        screenH: Int,
        size: Float,
        alpha: Float,
    ): HandsFrame {
        val bounds = event.bounds
        val (anchorX, anchorY) = anchorFor(event, screenW, screenH)
        val fieldCenterX = bounds?.centerX?.toFloat() ?: anchorX
        val fieldBottom = bounds?.bottom?.toFloat() ?: anchorY
        val typeAt = plan.phaseStartMs(HandChoreography.TYPE_RUN) ?: 0L
        val liftAt = plan.phaseStartMs(HandChoreography.LIFT) ?: 0L
        val approachAt = plan.phaseStartMs(HandChoreography.APPROACH) ?: 0L

        val approachT = ease((elapsedMs - approachAt) / 120f)
        val liftT = ease((elapsedMs - liftAt) / 140f)
        // Hands sit just below the field's lower edge, fingertips reaching up onto it.
        val baseY = lerp(fieldBottom + size * 1.4f, fieldBottom + size * 0.55f, approachT) + liftT * size
        val span = max((bounds?.width ?: 0) / 3f, size * 0.5f)

        val inType = elapsedMs in typeAt until liftAt
        val keyIndex = if (inType) HandChoreography.keystrokeIndexAt(event, elapsedMs - typeAt) else -1
        // Alternate hands per keystroke; deterministic, no randomness.
        val leftActive = keyIndex >= 0 && keyIndex % 2 == 0
        val rightActive = keyIndex >= 0 && keyIndex % 2 == 1
        // Each keystroke dips the active fingertip; phase within the tap makes it a motion.
        val perTap = HandChoreography.KEYSTROKE_MS
        val withinTap = if (keyIndex >= 0) ((elapsedMs - typeAt) % perTap).toFloat() / perTap else 0f
        val dip = kotlin.math.sin(withinTap * Math.PI.toFloat()) * size * 0.12f

        val left = HandPose(
            wristX = fieldCenterX - span,
            wristY = baseY - if (leftActive) dip else 0f,
            rotation = 0.1f,
            sizePx = size * 0.92f,
            curl = 0.32f,
            press = if (leftActive) 1f else 0f,
            alpha = 1f,
            mirrored = true,
        )
        val right = left.copy(
            wristX = fieldCenterX + span,
            wristY = baseY - if (rightActive) dip else 0f,
            rotation = -0.1f,
            press = if (rightActive) 1f else 0f,
            mirrored = false,
        )
        return HandsFrame(left = left, right = right, alpha = alpha)
    }

    // ------------------------------------------------------------------ scroll / swipe

    /**
     * The extended fingertip travels exactly between the real gesture endpoints while
     * the real screen scrolls / the real swipe runs. Scrolls repeat once per real repeat.
     */
    private fun glideFrame(
        event: HandActionEvent,
        plan: GesturePlan,
        elapsedMs: Long,
        size: Float,
        alpha: Float,
        isScroll: Boolean,
    ): HandsFrame {
        val rotation = 0.18f
        val glideAt = plan.phaseStartMs(HandChoreography.GLIDE) ?: 0L
        val glideTotal = plan.phaseDurationMs(HandChoreography.GLIDE).coerceAtLeast(1L)

        val startX = event.x.toFloat()
        val startY = event.y.toFloat()
        val endX = if (isScroll && event.endX == 0 && event.endY == 0) startX else event.endX.toFloat()
        val endY = if (isScroll && event.endX == 0 && event.endY == 0) startY - size * 2f else event.endY.toFloat()

        val repeats = if (isScroll) event.amount.coerceAtLeast(1) else 1
        val perGlide = (glideTotal / repeats).coerceAtLeast(1L)
        val inGlide = (elapsedMs - glideAt).coerceIn(0L, glideTotal)
        val glideIndex = min((inGlide / perGlide).toInt(), repeats - 1)
        val t = ((inGlide - glideIndex * perGlide).toFloat() / perGlide).coerceIn(0f, 1f)
        // Within one repeat the finger travels start->end; between repeats it resets.
        val glideT = if (glideIndex % 2 == 0) ease(t) else 1f - ease(t)

        val fingerX = lerp(startX, endX, glideT)
        val fingerY = lerp(startY, endY, glideT)
        val (wx, wy) = wristForFingertip(fingerX, fingerY, rotation, size)

        val pose = HandPose(
            wristX = wx,
            wristY = wy,
            rotation = rotation,
            sizePx = size,
            curl = 0.12f, // extended index finger for a swipe
            press = 1f,
            alpha = 1f,
            mirrored = false,
        )
        return HandsFrame(left = null, right = pose, alpha = alpha)
    }

    // ------------------------------------------------------------------ navigation

    /**
     * An edge swipe appropriate to the real navigation performed. Back swipes in from the
     * right edge, home/recents swipe up from the bottom edge, the rest swipe down from
     * the top — matching how the same action is performed by hand on the real screen.
     */
    private fun navigateFrame(
        event: HandActionEvent,
        plan: GesturePlan,
        elapsedMs: Long,
        screenW: Int,
        screenH: Int,
        size: Float,
        alpha: Float,
    ): HandsFrame {
        val rotation = 0.18f
        val glideAt = plan.phaseStartMs(HandChoreography.GLIDE) ?: 0L
        val glideT = ease((elapsedMs - glideAt) / 240f)

        // The event carries the real edge coordinates chosen for the actual global action.
        val startX = if (event.x != 0 || event.y != 0) event.x.toFloat() else screenW - size * 0.4f
        val startY = if (event.x != 0 || event.y != 0) event.y.toFloat() else screenH / 2f
        val endX = if (event.endX != 0 || event.endY != 0) event.endX.toFloat() else startX - screenW * 0.25f
        val endY = if (event.endX != 0 || event.endY != 0) event.endY.toFloat() else startY

        val fingerX = lerp(startX, endX, glideT)
        val fingerY = lerp(startY, endY, glideT)
        val (wx, wy) = wristForFingertip(fingerX, fingerY, rotation, size)

        val pose = HandPose(
            wristX = wx,
            wristY = wy,
            rotation = rotation,
            sizePx = size,
            curl = 0.14f,
            press = 1f,
            alpha = 1f,
            mirrored = false,
        )
        return HandsFrame(left = null, right = pose, alpha = alpha)
    }

    // ------------------------------------------------------------------ select

    /** A subtle selection gesture tracing the real field's lower edge. */
    private fun selectFrame(
        event: HandActionEvent,
        plan: GesturePlan,
        elapsedMs: Long,
        screenW: Int,
        screenH: Int,
        size: Float,
        alpha: Float,
    ): HandsFrame {
        val rotation = 0.2f
        val traceAt = plan.phaseStartMs(HandChoreography.SELECT_TRACE) ?: 0L
        val traceT = ease((elapsedMs - traceAt) / 260f)

        val bounds = event.bounds
        val (anchorX, anchorY) = anchorFor(event, screenW, screenH)
        val y = bounds?.bottom?.toFloat() ?: anchorY
        val left = bounds?.left?.toFloat() ?: (anchorX - size)
        val right = bounds?.right?.toFloat() ?: (anchorX + size)

        val fingerX = lerp(left + size * 0.4f, right - size * 0.4f, traceT)
        val (wx, wy) = wristForFingertip(fingerX, y, rotation, size)
        val pose = HandPose(
            wristX = wx,
            wristY = wy + size * 0.15f,
            rotation = rotation,
            sizePx = size,
            curl = 0.22f,
            press = 0.6f,
            alpha = 1f,
            mirrored = false,
        )
        return HandsFrame(left = null, right = pose, alpha = alpha)
    }

    // ------------------------------------------------------------------ copy / paste

    /**
     * Hands move naturally between source and destination: out from the real source
     * point to the destination, then back — the transfer the real clipboard performed.
     */
    private fun copyFrame(
        event: HandActionEvent,
        plan: GesturePlan,
        elapsedMs: Long,
        screenW: Int,
        screenH: Int,
        size: Float,
        alpha: Float,
    ): HandsFrame {
        val transferOutAt = plan.phaseStartMs(HandChoreography.TRANSFER_OUT) ?: 0L
        val transferBackAt = plan.phaseStartMs(HandChoreography.TRANSFER_BACK) ?: 0L

        val bounds = event.bounds
        val (anchorX, anchorY) = anchorFor(event, screenW, screenH)
        val srcX = (bounds?.left?.toFloat() ?: anchorX) + size * 0.5f
        val srcY = bounds?.centerY?.toFloat() ?: anchorY
        val dstX = (bounds?.right?.toFloat() ?: anchorX) - size * 0.5f
        val dstY = srcY

        val outT = ease((elapsedMs - transferOutAt) / 240f)
        val backT = ease((elapsedMs - transferBackAt) / 220f)
        val t = when {
            elapsedMs < transferBackAt -> outT
            else -> 1f - backT
        }

        val x = lerp(srcX, dstX, t)
        val lift = kotlin.math.sin(t * Math.PI.toFloat()) * size * 0.5f
        val left = HandPose(
            wristX = x - size * 0.45f,
            wristY = srcY + size * 0.6f - lift,
            rotation = 0.12f,
            sizePx = size,
            curl = 0.45f, // gently holding the copied content
            press = 0f,
            alpha = 1f,
            mirrored = true,
        )
        val right = left.copy(wristX = x + size * 0.45f, rotation = -0.12f, mirrored = false)
        return HandsFrame(left = left, right = right, alpha = alpha)
    }

    // ------------------------------------------------------------------ completion

    /** Hands retract naturally downward once the real run has finished. */
    private fun completeFrame(
        plan: GesturePlan,
        elapsedMs: Long,
        screenW: Int,
        screenH: Int,
        size: Float,
        alpha: Float,
    ): HandsFrame {
        val retractT = ease(elapsedMs / 300f)
        val centerX = screenW / 2f
        val y = lerp(screenH * 0.72f, screenH * 0.72f + size * 2.2f, retractT)
        val left = HandPose(
            wristX = centerX - size * 0.8f,
            wristY = y,
            rotation = 0.1f,
            sizePx = size,
            curl = lerp(0.2f, 0.5f, retractT),
            press = 0f,
            alpha = 1f - retractT * 0.6f,
            mirrored = true,
        )
        val right = left.copy(wristX = centerX + size * 0.8f, rotation = -0.1f, mirrored = false)
        return HandsFrame(left = left, right = right, alpha = alpha)
    }
}
