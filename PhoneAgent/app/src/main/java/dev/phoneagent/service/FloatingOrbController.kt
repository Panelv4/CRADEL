package dev.phoneagent.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Small, touch-through-outside, draggable CRADEL orb positioned just below the display cutout. */
class FloatingOrbController(
    context: Context,
    private val onTap: () -> Unit
) {
    private val appContext = context.applicationContext
    private var windowManager: WindowManager? = null
    private var orbView: OrbView? = null
    private var params: WindowManager.LayoutParams? = null
    private var startX = 0
    private var startY = 0
    private var touchX = 0f
    private var touchY = 0f
    private var dragged = false

    fun show() {
        if (orbView != null || !Settings.canDrawOverlays(appContext)) return
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm
        val view = OrbView(appContext).apply {
            contentDescription = "CRADEL voice orb. Tap to talk."
            setOnTouchListener { touched, event ->
                val layout = params ?: return@setOnTouchListener false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = layout.x
                        startY = layout.y
                        touchX = event.rawX
                        touchY = event.rawY
                        dragged = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > dp(7) || abs(dy) > dp(7)) dragged = true
                        if (dragged) {
                            layout.x = startX + dx
                            layout.y = (startY + dy).coerceAtLeast(statusInset(wm) + dp(4))
                            runCatching { wm.updateViewLayout(view, layout) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragged) onTap()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> true
                    else -> false
                }
            }
        }
        val lp = WindowManager.LayoutParams(
            dp(62),
            dp(62),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            // Keep it below both the status icons and a camera cutout. On punch-hole screens,
            // the maximum inset places the orb directly underneath the camera zone.
            y = statusInset(wm) + dp(8)
        }
        runCatching {
            wm.addView(view, lp)
            params = lp
            orbView = view
        }
    }

    fun setListening(active: Boolean) {
        orbView?.setListening(active)
    }

    fun hide() {
        val view = orbView ?: return
        runCatching { windowManager?.removeView(view) }
        orbView = null
        params = null
    }

    private fun statusInset(wm: WindowManager): Int = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.windowInsets.getInsets(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
            ).top
        } else 0
    }.getOrDefault(0)

    private fun dp(value: Int): Int =
        (value * appContext.resources.displayMetrics.density).toInt()

    private class OrbView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bounds = RectF()
        private var rotation = 0f
        private var pulse = 0f
        private var listening = false
        private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 10_000L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                rotation = it.animatedValue as Float
                pulse = (sin(Math.toRadians(rotation.toDouble())) * .5 + .5).toFloat()
                invalidate()
            }
        }

        init {
            animator.start()
        }

        fun setListening(active: Boolean) {
            listening = active
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val unit = minOf(width, height).toFloat()
            val r = unit * .29f
            val orange = if (listening) Color.rgb(255, 213, 119) else Color.rgb(255, 157, 54)
            val halo = r * (1.6f + pulse * (if (listening) .28f else .09f))

            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx, cy, halo,
                intArrayOf(Color.argb(if (listening) 112 else 76, 255, 132, 38), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, halo, paint)
            paint.shader = null

            // Multi-plane, continuously rotating orbital cage.
            val orbitR = r * 1.47f
            for (plane in 0..3) {
                val save = canvas.save()
                canvas.rotate(rotation * (if (plane % 2 == 0) 1f else -.68f) + plane * 43f, cx, cy)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = (if (plane == 0) 1.15f else .72f) * density
                paint.color = Color.argb(55 + plane * 13, 255, if (plane % 2 == 0) 173 else 126, 49)
                bounds.set(cx - orbitR, cy - orbitR * (.34f + plane * .12f), cx + orbitR, cy + orbitR * (.34f + plane * .12f))
                canvas.drawOval(bounds, paint)
                paint.style = Paint.Style.FILL
                paint.color = if (plane % 2 == 0) Color.rgb(255, 220, 147) else orange
                canvas.drawCircle(cx + orbitR, cy, (1.2f + plane * .25f) * density, paint)
                canvas.restoreToCount(save)
            }

            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx - r * .22f, cy - r * (.22f + pulse * .09f), r * 1.4f,
                intArrayOf(Color.rgb(255, 241, 183), orange, Color.rgb(107, 39, 9), Color.rgb(14, 9, 5)),
                floatArrayOf(0f, .28f, .67f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f * density
            paint.color = Color.argb(205, 255, 191, 94)
            canvas.drawCircle(cx, cy, r, paint)

            // Fine animated longitude / latitude traces make the tiny globe read as a sphere.
            val meshSave = canvas.save()
            canvas.rotate(rotation * .82f, cx, cy)
            for (line in -2..2) {
                val squeeze = .12f + abs(cos(Math.toRadians(rotation.toDouble()) + line * .55)).toFloat() * .72f
                paint.strokeWidth = .65f * density
                paint.color = Color.argb(66 + line * 13, 255, 193, 93)
                bounds.set(cx - r * squeeze, cy - r * .94f, cx + r * squeeze, cy + r * .94f)
                canvas.drawOval(bounds, paint)
            }
            for (line in -2..2) {
                val y = line * r * .28f
                val widthAt = r * kotlin.math.sqrt((1f - (y / r) * (y / r)).coerceAtLeast(.12f))
                paint.color = Color.argb(if (line == 0) 118 else 62, 255, 208, 132)
                bounds.set(cx - widthAt, cy + y - density, cx + widthAt, cy + y + density)
                canvas.drawOval(bounds, paint)
            }
            canvas.restoreToCount(meshSave)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas.drawCircle(cx - r * .22f, cy - r * .27f, density, paint)
            if (listening) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = density
                paint.color = Color.argb((95 + pulse * 120).toInt().coerceIn(0, 215), 255, 209, 121)
                canvas.drawCircle(cx, cy, r * (1.24f + pulse * .12f), paint)
                paint.style = Paint.Style.FILL
            }
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }
    }

}
