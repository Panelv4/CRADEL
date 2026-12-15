package dev.phoneagent.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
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
        val view = OrbView(appContext)
        view.contentDescription = "CRADEL voice orb. Tap to talk."
        view.setOnTouchListener { _, event ->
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
        val lp = WindowManager.LayoutParams(
            dp(112),
            dp(112),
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
        private var rotation = 0f
        private var listening = false
        private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 10_000L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                rotation = it.animatedValue as Float
                invalidate()
            }
        }

        init {
            animator.start()
        }

        fun setListening(active: Boolean) {
            listening = active
            animator.duration = if (active) 1100L else 12_000L
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val unit = minOf(width, height).toFloat()
            val r = unit * 0.16f
            val orange = if (listening) Color.rgb(255, 213, 119) else Color.rgb(232, 160, 74)
            val rms = FloatingOrbService.voiceRms
            val amp = ((rms / 10f).coerceIn(0f, 1f) * 0.5f) + if (listening) 0.35f else 0.08f
            val waveT = (rotation / 360f)

            paint.style = Paint.Style.STROKE
            for (i in 0..2) {
                val t = (waveT + i * 0.28f) % 1f
                val rr = r * (1.35f + t * (1.15f + amp))
                val a = ((1f - t) * (if (listening) 130 else 28) * (0.55f + amp)).toInt().coerceIn(0, 180)
                paint.strokeWidth = (1.5f + (1f - t) * 1.8f) * density
                paint.color = Color.argb(a, 255, 209, 121)
                canvas.drawCircle(cx, cy, rr, paint)
            }

            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx - r * 0.22f, cy - r * 0.28f, r * 1.35f,
                intArrayOf(Color.rgb(255, 243, 214), orange, Color.rgb(184, 117, 40), Color.rgb(26, 18, 8)),
                floatArrayOf(0f, 0.35f, 0.72f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.2f * density
            paint.color = Color.argb(180, 255, 217, 160)
            canvas.drawCircle(cx, cy, r, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(90, 255, 217, 160)
            val tick = Math.toRadians(rotation.toDouble())
            canvas.drawCircle(
                cx + cos(tick).toFloat() * r * 1.28f,
                cy + sin(tick).toFloat() * r * 1.28f,
                2.2f * density,
                paint,
            )
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }
    }

}
