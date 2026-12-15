package dev.phoneagent.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.phoneagent.ui.stop.StopStore

/**
 * The floating status + STOP window.
 *
 * Design constraints that matter:
 *  - STATUS ONLY, non-focusable, NOT_TOUCH_MODAL: the app underneath keeps receiving touches.
 *    Without these flags the overlay would swallow the very taps the agent is trying to make.
 *  - Draggable, so it never covers the control the agent needs.
 *  - Also detects "the user touched the screen mid-run" and requests a pause: a human grabbing
 *    the phone is a strong signal that the agent should stop.
 *  - STOP requests cancellation through StopStore; the run cancels the HTTP call and any
 *    in-flight gesture in the same frame.
 */
class OverlayController(private val context: Context) {

    private var windowManager: WindowManager? = null
    private var root: View? = null
    private var statusText: TextView? = null

    var onStop: (() -> Unit)? = null
    var onUserTouch: (() -> Unit)? = null

    val isShowing: Boolean get() = root != null

    fun canDraw(): Boolean = Settings.canDrawOverlays(context)

    fun show(initialStatus: String = "PhoneAgent running") {
        if (root != null) return
        if (!canDraw()) return

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val stopButton = Button(context).apply {
            text = "STOP"
            setTextColor(Color.WHITE)
            textSize = 13f
            isAllCaps = false
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#DC2626"))
                cornerRadius = 999f
            }
            setPadding(36, 14, 36, 14)
            setOnClickListener {
                StopStore.requestStop()
                onStop?.invoke()
            }
        }

        statusText = TextView(context).apply {
            text = initialStatus
            setTextColor(Color.WHITE)
            textSize = 11f
            maxLines = 2
            setPadding(24, 0, 16, 0)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 8, 12, 8)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6111827"))
                cornerRadius = 48f
                setStroke(2, Color.parseColor("#33FFFFFF"))
            }
            addView(statusText)
            addView(stopButton)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 200
        }

        // Drag to move; a plain tap on the pill asks the run to pause.
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var dragged = false

        row.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    dragged = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 12 || kotlin.math.abs(dy) > 12) dragged = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    runCatching { wm.updateViewLayout(row, params) }
                    dragged
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) onUserTouch?.invoke()
                    dragged
                }
                else -> false
            }
        }

        runCatching {
            wm.addView(row, params)
            root = row
        }.onFailure {
            // Some OEMs refuse the add; the notification Stop still works.
            root = null
        }
    }

    fun setStatus(text: String) {
        statusText?.post { statusText?.text = text }
    }

    fun hide() {
        val view = root ?: return
        runCatching { windowManager?.removeView(view) }
        root = null
        statusText = null
    }
}
