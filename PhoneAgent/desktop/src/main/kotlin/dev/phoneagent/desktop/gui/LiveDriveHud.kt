package dev.phoneagent.desktop.gui

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GraphicsEnvironment
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JWindow
import javax.swing.SwingUtilities
import javax.swing.border.EmptyBorder

/**
 * Always-on-top live session strip: status, highlight, STOP.
 * Headless-safe — constructs a panel only; the window is skipped without a display.
 *
 * Skydive analogue: overlay text + stop. We do not draw on other apps' pixels
 * (Windows has no cheap equivalent of macOS overlay windows without JNI).
 */
class LiveDriveHud(
    private val onStop: () -> Unit,
) {
    internal val status = JLabel("CRADEL Live")
    internal val highlight = JLabel(" ")
    internal val stop = JButton("STOP")
    internal val panel: JPanel = JPanel(BorderLayout(8, 0))
    private var window: JWindow? = null

    init {
        status.foreground = Theme.Cyan
        status.font = Theme.headingFont()
        highlight.foreground = Theme.TextMuted
        highlight.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        stop.foreground = Color.WHITE
        stop.background = Theme.Danger
        stop.isFocusPainted = false
        stop.addActionListener { onStop() }
        panel.background = Theme.Panel
        panel.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.Cyan, 2),
            EmptyBorder(8, 12, 8, 12),
        )
        panel.add(status, BorderLayout.WEST)
        panel.add(highlight, BorderLayout.CENTER)
        val east = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply {
            background = Theme.Panel
            add(stop)
        }
        panel.add(east, BorderLayout.EAST)
        panel.preferredSize = Dimension(640, 48)
    }

    fun showOnDisplay() {
        if (GraphicsEnvironment.isHeadless()) return
        SwingUtilities.invokeLater {
            if (window != null) return@invokeLater
            val w = JWindow()
            w.contentPane = panel
            w.isAlwaysOnTop = true
            w.pack()
            val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
            w.setLocation(screen.x + (screen.width - w.width) / 2, screen.y + 16)
            w.isVisible = true
            window = w
        }
    }

    fun setStatus(text: String) {
        SwingUtilities.invokeLater { status.text = text }
    }

    fun setHighlight(text: String) {
        SwingUtilities.invokeLater { highlight.text = text }
    }

    fun hide() {
        SwingUtilities.invokeLater {
            window?.isVisible = false
            window?.dispose()
            window = null
        }
    }
}
