package dev.phoneagent.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Skydive-style writing on top of the screen: live speech and the action
 * currently running. Never focusable, never touchable — taps pass through.
 */
object LiveHud {

    private val main = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var root: LinearLayout? = null
    private var heardView: TextView? = null
    private var actionView: TextView? = null

    fun ensure(context: Context) {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return
        main.post {
            if (root != null) return@post
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            windowManager = wm
            val density = app.resources.displayMetrics.density
            val action = TextView(app).apply {
                setTextColor(Color.parseColor("#E8A04A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                gravity = Gravity.CENTER
                maxLines = 2
            }
            val heard = TextView(app).apply {
                setTextColor(Color.parseColor("#F3F0EA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                gravity = Gravity.CENTER
                maxLines = 4
                setShadowLayer(8f * density, 0f, 2f * density, Color.BLACK)
                setPadding(0, (6 * density).toInt(), 0, 0)
            }
            val box = LinearLayout(app).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(
                    (24 * density).toInt(),
                    (14 * density).toInt(),
                    (24 * density).toInt(),
                    (18 * density).toInt(),
                )
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#CC0B0C0F"))
                    cornerRadius = 22f * density
                }
                addView(action, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ))
                addView(heard, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ))
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                },
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (72 * density).toInt()
            }
            runCatching {
                wm.addView(box, params)
                root = box
                heardView = heard
                actionView = action
            }
        }
    }

    fun setHeard(text: String) {
        main.post { heardView?.text = text }
    }

    fun setAction(text: String) {
        main.post { actionView?.text = text }
    }

    fun hide() {
        main.post {
            val view = root ?: return@post
            runCatching { windowManager?.removeView(view) }
            root = null
            heardView = null
            actionView = null
            windowManager = null
        }
    }
}
