package dev.phoneagent.ui.visual

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import dev.phoneagent.agent.VisualScene
import kotlin.math.abs
import kotlin.math.min

/** Explicitly enabled drawing-only overlay. A separate small control always removes it. */
object VisualOverlay {
    private var manager: WindowManager? = null
    private var drawing: SceneView? = null
    private var close: TextView? = null

    fun show(context: Context, scene: VisualScene): Boolean {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return false
        if (drawing != null) { update(scene); return true }
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val canvas = SceneView(app).apply { this.scene = scene }
        val control = TextView(app).apply {
            text = "✕ Hide drawing"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(24, 16, 24, 16)
            background = GradientDrawable().apply { setColor(0xEE282828.toInt()); cornerRadius = 24f }
            setOnClickListener { hide() }
        }
        val canvasParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; alpha = 0.55f }
        val controlParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.END; y = (64 * app.resources.displayMetrics.density).toInt() }
        return try {
            wm.addView(canvas, canvasParams)
            try { wm.addView(control, controlParams) } catch (e: Exception) { wm.removeView(canvas); throw e }
            manager = wm; drawing = canvas; close = control
            true
        } catch (_: Exception) { false }
    }

    fun update(scene: VisualScene) { drawing?.let { it.scene = scene; it.invalidate() } }
    fun hide() {
        drawing?.let { runCatching { manager?.removeView(it) } }
        close?.let { runCatching { manager?.removeView(it) } }
        drawing = null; close = null; manager = null
    }

    private class SceneView(context: Context) : View(context) {
        var scene = VisualScene("", emptyList())
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat(); val h = height.toFloat(); val unit = min(w, h)
            scene.shapes.forEach { s ->
                paint.color = Color.parseColor(s.color)
                paint.strokeWidth = s.width * unit
                paint.style = if (s.fill && (s.type == "circle" || s.type == "rect")) Paint.Style.FILL else Paint.Style.STROKE
                val x = s.x * w; val y = s.y * h; val x2 = s.x2 * w; val y2 = s.y2 * h
                when (s.type) {
                    "line" -> canvas.drawLine(x, y, x2, y2, paint)
                    "curve" -> canvas.drawPath(Path().apply { moveTo(x, y); quadTo(s.cx * w, s.cy * h, x2, y2) }, paint)
                    "rect" -> canvas.drawRect(min(x, x2), min(y, y2), min(x, x2) + abs(x2 - x), min(y, y2) + abs(y2 - y), paint)
                    "circle" -> canvas.drawCircle(x, y, s.radius * unit, paint)
                    "text" -> { paint.style = Paint.Style.FILL; paint.textSize = (unit * 0.06f).coerceAtLeast(18f); canvas.drawText(s.text, x, y, paint) }
                }
            }
        }
    }
}
