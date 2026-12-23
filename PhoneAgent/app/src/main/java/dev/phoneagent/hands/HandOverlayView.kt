package dev.phoneagent.hands

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws the two miniature human hands over the ACTUAL controlled screen.
 *
 * This view is the entire visual footprint of the feature: a full-screen, transparent,
 * non-touchable canvas. It renders ONLY from real [HandActionEvent]s — the frame
 * geometry comes from [HandPoseEngine.frameAt], which is JVM-unit-tested to land the
 * pressing fingertip exactly on the real action coordinate.
 *
 * The hands are drawn as small, human hands — palm, four jointed fingers, a thumb,
 * knuckle creases and nails in warm skin tones, ending in a fading wrist cuff so they
 * read as emerging from behind the interface element. No forearms, no cursor, no
 * robotic pointer, nothing oversized (size is clamped in [HandPoseEngine.handSizePx]).
 */
class HandOverlayView(context: Context) : View(context) {

    private var event: HandActionEvent? = null
    private var plan: GesturePlan? = null
    private var startMs: Long = 0L

    private val density = resources.displayMetrics.density

    private val skinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = COLOR_OUTLINE
    }
    private val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = COLOR_CREASE
    }
    private val nailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_NAIL
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_SHADOW
    }
    private val skinFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_SKIN
    }
    private val skinShadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_SKIN_SHADE
    }
    private val fingerPath = Path()
    private val palmRect = RectF()
    private val cuffRect = RectF()

    private var cachedGradientSize = -1f
    private var cachedGradient: LinearGradient? = null

    private val frameTick = object : Runnable {
        override fun run() {
            invalidate()
            if (isGestureActive()) postOnAnimation(this)
        }
    }

    /** Begin animating [performedEvent] (already performed, never in anticipation). */
    fun play(performedEvent: HandActionEvent, gesturePlan: GesturePlan, startUptimeMs: Long) {
        event = performedEvent
        plan = gesturePlan
        startMs = startUptimeMs
        removeCallbacks(frameTick)
        postOnAnimation(frameTick)
    }

    /** Hands hidden: idle between actions, or the overlay is being torn down. */
    fun clearHands() {
        event = null
        plan = null
        removeCallbacks(frameTick)
        invalidate()
    }

    private fun isGestureActive(): Boolean {
        val p = plan ?: return false
        return SystemClock.uptimeMillis() - startMs < p.totalMs + 32
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val ev = event ?: return
        val p = plan ?: return
        val elapsed = SystemClock.uptimeMillis() - startMs
        val frame = HandPoseEngine.frameAt(ev, p, elapsed, width, height, density)
        if (!frame.visible) {
            if (!isGestureActive()) {
                // Gesture finished: hands disappear entirely between actions.
                event = null
                plan = null
            }
            return
        }
        frame.left?.let { drawHand(canvas, it, frame.alpha) }
        frame.right?.let { drawHand(canvas, it, frame.alpha) }
    }

    /**
     * One miniature hand at [pose]. Local space: wrist at (0,0), fingers point up (-y),
     * full extended hand length = 100 units, scaled so 100 units == pose.sizePx.
     */
    private fun drawHand(canvas: Canvas, pose: HandPose, globalAlpha: Float) {
        val scale = pose.sizePx / 100f
        if (scale <= 0f) return
        canvas.save()
        canvas.translate(pose.wristX, pose.wristY)
        canvas.rotate(Math.toDegrees(pose.rotation.toDouble()).toFloat())
        canvas.scale(if (pose.mirrored) -scale else scale, scale)
        val alpha = (255 * pose.alpha * globalAlpha).toInt().coerceIn(0, 255)
        if (alpha <= 0) {
            canvas.restore()
            return
        }

        drawCuffFade(canvas, alpha)
        drawPalm(canvas, pose, alpha)
        drawThumb(canvas, pose, alpha)
        drawFingers(canvas, pose, alpha)

        canvas.restore()
    }

    /** The wrist ends in a soft fade — the hand emerges from behind the element, no arm. */
    private fun drawCuffFade(canvas: Canvas, alpha: Int) {
        cuffRect.set(PALM_LEFT + 4f, -2f, PALM_RIGHT - 4f, 16f)
        skinPaint.shader = LinearGradient(
            0f, 0f, 0f, 16f,
            COLOR_SKIN, Color.argb(0, Color.red(COLOR_SKIN), Color.green(COLOR_SKIN), Color.blue(COLOR_SKIN)),
            Shader.TileMode.CLAMP,
        )
        skinPaint.alpha = alpha
        canvas.drawRoundRect(cuffRect, 10f, 10f, skinPaint)
        skinPaint.shader = null
    }

    /** Palm with a warm gradient and a soft drop shadow for depth over the app beneath. */
    private fun drawPalm(canvas: Canvas, pose: HandPose, alpha: Int) {
        // Shadow under the palm — the hand floats just above the real screen.
        shadowPaint.alpha = (alpha * 0.28f).toInt()
        canvas.drawOval(RectF(PALM_LEFT - 4f, PALM_TOP + 2f, PALM_RIGHT + 4f, 10f), shadowPaint)

        palmRect.set(PALM_LEFT, PALM_TOP, PALM_RIGHT, 2f)
        skinPaint.shader = palmGradient(pose.sizePx)
        skinPaint.alpha = alpha
        canvas.drawRoundRect(palmRect, 20f, 20f, skinPaint)
        skinPaint.shader = null

        outlinePaint.alpha = (alpha * 0.45f).toInt()
        outlinePaint.strokeWidth = 2f
        canvas.drawRoundRect(palmRect, 20f, 20f, outlinePaint)

        // Thenar (thumb muscle) shade — the asymmetry that makes a hand look human.
        skinShadePaint.alpha = (alpha * 0.5f).toInt()
        canvas.drawOval(RectF(PALM_LEFT + 2f, -34f, PALM_LEFT + 24f, -6f), skinShadePaint)
    }

    private fun palmGradient(sizePx: Float): LinearGradient {
        val cached = cachedGradient
        if (cached != null && cachedGradientSize == sizePx) return cached
        val gradient = LinearGradient(
            PALM_LEFT, PALM_TOP, PALM_RIGHT, 0f,
            COLOR_SKIN_LIGHT, COLOR_SKIN_DEEP,
            Shader.TileMode.CLAMP,
        )
        cachedGradient = gradient
        cachedGradientSize = sizePx
        return gradient
    }

    /** Four jointed fingers. [HandPose.curl] bends them, [HandPose.press] extends the index. */
    private fun drawFingers(canvas: Canvas, pose: HandPose, alpha: Int) {
        // x-position, full length, thickness — pinky..index proportions of a real hand.
        val fingers = FINGERS
        for (i in fingers.indices) {
            val spec = fingers[i]
            // The index finger sits next to the thumb (low x side) — real-hand anatomy.
            val isIndex = i == 0
            val curl = pose.curl * spec.curlFactor
            // The pressing finger (index) straightens toward the target it is pressing.
            val effectiveCurl = if (isIndex) curl * (1f - pose.press * 0.85f) else curl
            drawFinger(
                canvas,
                baseX = spec.x,
                baseY = PALM_TOP + 6f,
                length = spec.length,
                thickness = spec.thickness,
                curl = effectiveCurl,
                alpha = alpha,
                drawNail = true,
            )
        }
    }

    /** Two-segment finger with a knuckle crease; curl rotates the segments toward the palm. */
    private fun drawFinger(
        canvas: Canvas,
        baseX: Float,
        baseY: Float,
        length: Float,
        thickness: Float,
        curl: Float,
        alpha: Int,
        drawNail: Boolean,
    ) {
        val proximal = length * 0.55f
        val distal = length * 0.45f
        // Curl angles in radians: bent fingers fold toward the palm (+y side).
        val a1 = curl * 1.15f
        val a2 = a1 + curl * 1.05f

        val midX = baseX + sin(a1) * proximal * 0.35f
        val midY = baseY - cos(a1) * proximal
        val tipX = midX + sin(a2) * distal * 0.35f
        val tipY = midY - cos(a2) * distal

        fingerPath.reset()
        fingerPath.moveTo(baseX, baseY)
        fingerPath.lineTo(midX, midY)
        fingerPath.lineTo(tipX, tipY)

        // Finger body: thick rounded stroke in skin tone, then a slim outline.
        skinFillPaint.color = COLOR_SKIN_LIGHT
        skinFillPaint.alpha = alpha
        skinFillPaint.style = Paint.Style.STROKE
        skinFillPaint.strokeCap = Paint.Cap.ROUND
        skinFillPaint.strokeJoin = Paint.Join.ROUND
        skinFillPaint.strokeWidth = thickness
        canvas.drawPath(fingerPath, skinFillPaint)

        outlinePaint.alpha = (alpha * 0.4f).toInt()
        outlinePaint.strokeWidth = 1.6f
        canvas.drawPath(fingerPath, outlinePaint)

        // Knuckle crease at the mid joint — small human detail, not a robotic joint dot.
        creasePaint.alpha = (alpha * 0.5f).toInt()
        creasePaint.strokeWidth = 1.8f
        canvas.drawLine(midX - thickness * 0.28f, midY, midX + thickness * 0.28f, midY, creasePaint)

        if (drawNail) {
            nailPaint.alpha = (alpha * 0.85f).toInt()
            val nailW = thickness * 0.52f
            val nailH = thickness * 0.66f
            canvas.save()
            canvas.translate(tipX, tipY + nailH * 0.4f)
            canvas.rotate(Math.toDegrees((a2 * 0.5f).toDouble()).toFloat())
            canvas.drawRoundRect(RectF(-nailW / 2f, -nailH / 2f, nailW / 2f, nailH / 2f), nailW / 2f, nailW / 2f, nailPaint)
            canvas.restore()
        }
        skinFillPaint.style = Paint.Style.FILL
    }

    /** The thumb, angled off the palm's side; curls in when gripping. */
    private fun drawThumb(canvas: Canvas, pose: HandPose, alpha: Int) {
        val baseX = PALM_LEFT + 3f
        val baseY = -14f
        val length = 34f
        val curl = pose.curl
        val baseAngle = -0.9f + curl * 0.5f // thumb swings in as the grip closes
        val midX = baseX + sin(baseAngle) * length * 0.55f
        val midY = baseY - cos(baseAngle) * length * 0.55f
        val tipAngle = baseAngle - 0.35f - curl * 0.6f
        val tipX = midX + sin(tipAngle) * length * 0.45f
        val tipY = midY - cos(tipAngle) * length * 0.45f

        fingerPath.reset()
        fingerPath.moveTo(baseX, baseY)
        fingerPath.lineTo(midX, midY)
        fingerPath.lineTo(tipX, tipY)

        skinFillPaint.color = COLOR_SKIN
        skinFillPaint.alpha = alpha
        skinFillPaint.style = Paint.Style.STROKE
        skinFillPaint.strokeCap = Paint.Cap.ROUND
        skinFillPaint.strokeJoin = Paint.Join.ROUND
        skinFillPaint.strokeWidth = 15f
        canvas.drawPath(fingerPath, skinFillPaint)
        outlinePaint.alpha = (alpha * 0.4f).toInt()
        outlinePaint.strokeWidth = 1.6f
        canvas.drawPath(fingerPath, outlinePaint)
        skinFillPaint.style = Paint.Style.FILL
    }

    private data class FingerSpec(val x: Float, val length: Float, val thickness: Float, val curlFactor: Float)

    private companion object {
        // Hand proportions in local units (100 units == full extended hand length).
        const val PALM_LEFT = -26f
        const val PALM_RIGHT = 26f
        const val PALM_TOP = -46f

        // Ordered thumb-side to pinky-side: index, middle, ring, pinky — with real-hand
        // proportions (index near the thumb, middle longest, pinky shortest).
        val FINGERS = listOf(
            FingerSpec(x = -19f, length = 72f, thickness = 14f, curlFactor = 0.95f),   // index
            FingerSpec(x = -6.5f, length = 82f, thickness = 14.5f, curlFactor = 1.0f), // middle
            FingerSpec(x = 6.5f, length = 74f, thickness = 14f, curlFactor = 1.05f),  // ring
            FingerSpec(x = 19f, length = 62f, thickness = 13.5f, curlFactor = 1.15f), // pinky
        )

        // Warm, natural skin palette (works over pitch black and over light apps).
        val COLOR_SKIN_LIGHT = 0xFFF3CDAF.toInt()
        val COLOR_SKIN = 0xFFE6B48F.toInt()
        val COLOR_SKIN_SHADE = 0xFFD9A07C.toInt()
        val COLOR_SKIN_DEEP = 0xFFC98F6B.toInt()
        val COLOR_OUTLINE = 0x99664A32.toInt()
        val COLOR_CREASE = 0x8C9A6A4A.toInt()
        val COLOR_NAIL = 0xFFF9E4D2.toInt()
        val COLOR_SHADOW = 0x55000000
    }
}
