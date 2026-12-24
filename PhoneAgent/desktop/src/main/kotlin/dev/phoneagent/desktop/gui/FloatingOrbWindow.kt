package dev.phoneagent.desktop.gui

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.JWindow
import javax.swing.SwingUtilities
import kotlin.math.abs

/**
 * Always-on-top CRADEL orb. Draggable. Left-click does not open the mic —
 * say “CRADEL …” (Hey Google style). Right-click still has Talk as fallback.
 * Headless-safe (no window without a display).
 */
class FloatingOrbWindow(
    private val onTalk: () -> Unit,
    private val onStop: () -> Unit,
    private val onHide: () -> Unit = {},
) {
    internal val orb = OrbPanel().apply {
        preferredSize = Dimension(FLOAT_SIZE, FLOAT_SIZE)
        minimumSize = Dimension(FLOAT_SIZE, FLOAT_SIZE)
        toolTipText = "Say “CRADEL” then your task. Drag to move. Right-click for Talk / STOP."
    }
    private var window: JWindow? = null
    val isShowing: Boolean get() = window?.isVisible == true

    fun showOnDisplay() {
        if (GraphicsEnvironment.isHeadless()) return
        SwingUtilities.invokeLater {
            if (window != null) {
                window?.isVisible = true
                return@invokeLater
            }
            val w = runCatching {
                JWindow().apply {
                    background = Color(0, 0, 0, 0)
                    isAlwaysOnTop = true
                    focusableWindowState = false
                    contentPane.layout = BorderLayout()
                    contentPane.add(orb, BorderLayout.CENTER)
                    contentPane.background = Color(0, 0, 0, 0)
                    installDrag(this)
                    pack()
                    size = Dimension(FLOAT_SIZE, FLOAT_SIZE)
                    val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
                    location = Point(screen.x + (screen.width - FLOAT_SIZE) / 2, screen.y + 12)
                    isVisible = true
                }
            }.getOrNull() ?: return@invokeLater
            window = w
        }
    }

    fun hide() {
        SwingUtilities.invokeLater {
            window?.isVisible = false
            window?.dispose()
            window = null
        }
    }

    fun setOrbState(state: OrbState) {
        SwingUtilities.invokeLater { orb.state = state }
    }

    fun setReducedMotion(reduced: Boolean) {
        orb.reducedMotion = reduced
    }

    private fun installDrag(w: JWindow) {
        var press = Point(0, 0)
        var origin = Point(0, 0)
        var dragged = false
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (SwingUtilities.isRightMouseButton(e)) {
                    popup().show(e.component, e.x, e.y)
                    return
                }
                press = e.locationOnScreen
                origin = w.location
                dragged = false
            }

            override fun mouseDragged(e: MouseEvent) {
                val dx = e.locationOnScreen.x - press.x
                val dy = e.locationOnScreen.y - press.y
                if (abs(dx) > 6 || abs(dy) > 6) dragged = true
                if (dragged) w.setLocation(origin.x + dx, origin.y + dy)
            }


        }
        orb.addMouseListener(mouse)
        orb.addMouseMotionListener(mouse)
    }

    private fun popup(): JPopupMenu {
        val menu = JPopupMenu()
        menu.add(JMenuItem("Talk").apply { addActionListener { onTalk() } })
        menu.add(JMenuItem("STOP").apply { addActionListener { onStop() } })
        menu.add(JMenuItem("Hide status mark").apply { addActionListener { hide(); onHide() } })
        return menu
    }

    companion object {
        const val FLOAT_SIZE = 72
    }
}
