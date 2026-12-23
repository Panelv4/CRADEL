package dev.phoneagent.hands

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import dev.phoneagent.service.PhoneAgentAccessibilityService

/**
 * The transparent window that carries the miniature hands over the ACTUAL screen being
 * controlled. There is no device-preview panel and no simulated screen — this window is
 * placed directly on top of whatever app the agent is operating.
 *
 * Window choice, per platform rules:
 *  1. TYPE_ACCESSIBILITY_OVERLAY when the PhoneAgent accessibility service is connected:
 *     the strongest position — it draws over every app window without any extra grant.
 *  2. TYPE_APPLICATION_OVERLAY when the "display over other apps" permission exists
 *     (already required for the STOP control, so every agent run has it).
 *
 * Flags are NOT_FOCUSABLE | NOT_TOUCHABLE | LAYOUT_IN_SCREEN — the hands are pure
 * drawing; every touch keeps flowing to the controlled app underneath. The window
 * covers the full screen at the display's real pixel size, which puts node bounds and
 * gesture coordinates (both screen pixels) into direct 1:1 correspondence with canvas
 * coordinates — including after rotation and on any display density.
 */
class HandsOverlayController(context: Context) {

    private val appContext = context.applicationContext
    private var windowManager: WindowManager? = null
    private var view: HandOverlayView? = null

    val isShowing: Boolean get() = view != null

    /** Attach the (initially empty and invisible) hands window. True on success. */
    fun attach(): Boolean {
        if (view != null) return true
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val overlay = HandOverlayView(appContext)
        val params = layoutParams() ?: return false
        return try {
            wm.addView(overlay, params)
            windowManager = wm
            view = overlay
            true
        } catch (_: Exception) {
            // The OS refused the overlay window. The hands feature is decoration over
            // real actions — the actions themselves proceed completely unaffected.
            false
        }
    }

    fun detach() {
        val v = view ?: return
        view = null
        runCatching { windowManager?.removeView(v) }
        windowManager = null
    }

    /** Real performed action arrived: play its own animation, over its real coordinates. */
    fun onHandsEvent(event: HandActionEvent, nowUptimeMs: Long = 0L) {
        val v = view ?: return
        if (event.kind == HandActionKind.IDLE) {
            v.clearHands()
            return
        }
        val plan = HandChoreography.planFor(event)
        val start = if (nowUptimeMs > 0L) nowUptimeMs else android.os.SystemClock.uptimeMillis()
        v.play(event, plan, start)
    }

    private fun layoutParams(): WindowManager.LayoutParams? {
        val type = resolveWindowType() ?: return null
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "CRADEL hands"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun resolveWindowType(): Int? {
        // Preferred: accessibility overlay — draws directly over the controlled screen.
        if (PhoneAgentAccessibilityService.instance != null) {
            return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        // Fallback: application overlay — same permission the STOP control already uses.
        return if (Settings.canDrawOverlays(appContext)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            null
        }
    }
}
