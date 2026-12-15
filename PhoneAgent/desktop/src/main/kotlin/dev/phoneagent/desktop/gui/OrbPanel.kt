package dev.phoneagent.desktop.gui

import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.image.BufferedImage
import javax.swing.JPanel
import javax.swing.Timer

/**
 * Animated CRADEL neural-orbit orb. Java2D custom painting + a modest
 * [Timer] (~30 fps). Animation reflects [OrbState] only — it never invents
 * progress. Reduced-motion stops the timer and paints a static frame.
 *
 * Headless-safe: tests call [renderTo] on a [BufferedImage] and never
 * attach this panel to a [javax.swing.JFrame].
 */
class OrbPanel : JPanel() {

    var state: OrbState = OrbState.IDLE
        set(value) {
            if (field == value) return
            field = value
            syncTimer()
            repaint()
        }

    var reducedMotion: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            syncTimer()
            repaint()
        }

    private var angle = 0.0
    private var pulse = 0.0
    private val timer = Timer(Theme.OrbFrameMs) { tick() }

    init {
        isOpaque = false
        preferredSize = Dimension(SIZE, SIZE)
        minimumSize = Dimension(64, 64)
        timer.isRepeats = true
    }

    override fun addNotify() {
        super.addNotify()
        syncTimer()
    }

    override fun removeNotify() {
        timer.stop()
        super.removeNotify()
    }

    /** Offscreen paint for tests and screenshot export — no display required. */
    fun renderTo(image: BufferedImage) {
        val g = image.createGraphics()
        try {
            paintOrb(g, image.width, image.height)
        } finally {
            g.dispose()
        }
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val g2 = g as Graphics2D
        paintOrb(g2, width, height)
    }

    private fun displayAngle(): Double = if (reducedMotion) LogoRenderer.STATIC_ANGLE else angle

    private fun displayPulse(): Double = if (reducedMotion) LogoRenderer.STATIC_PULSE else pulse

    private fun tick() {
        val speed = when (state) {
            OrbState.IDLE -> 0.012
            OrbState.THINKING -> 0.028
            OrbState.WORKING -> 0.055
            OrbState.AWAITING_APPROVAL -> 0.010
            OrbState.COMPLETED -> 0.018
            OrbState.ERROR -> 0.004
            OrbState.PAUSED -> 0.003
            OrbState.LISTENING -> 0.07
        }
        angle += speed
        pulse += when (state) {
            OrbState.THINKING -> 0.07
            OrbState.WORKING -> 0.11
            OrbState.AWAITING_APPROVAL -> 0.045
            OrbState.COMPLETED -> 0.06
            OrbState.LISTENING -> 0.16
            else -> 0.02
        }
        if (angle > Math.PI * 2) angle -= Math.PI * 2
        if (pulse > Math.PI * 2) pulse -= Math.PI * 2
        repaint()
    }

    private fun syncTimer() {
        val shouldRun = isDisplayable && !reducedMotion && state != OrbState.PAUSED
        if (shouldRun) {
            if (!timer.isRunning) timer.start()
        } else if (timer.isRunning) {
            timer.stop()
        }
    }

    private fun paintOrb(g: Graphics2D, w: Int, h: Int) {
        LogoRenderer.paintOrb(g, w, h, state, displayAngle(), displayPulse())
    }

    companion object {
        const val SIZE = 88
    }
}
