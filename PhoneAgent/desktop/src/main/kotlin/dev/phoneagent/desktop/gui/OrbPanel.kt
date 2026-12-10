package dev.phoneagent.desktop.gui

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import javax.swing.JPanel
import javax.swing.Timer
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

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

    private fun tick() {
        val speed = when (state) {
            OrbState.IDLE -> 0.012
            OrbState.THINKING -> 0.028
            OrbState.WORKING -> 0.055
            OrbState.AWAITING_APPROVAL -> 0.010
            OrbState.COMPLETED -> 0.018
            OrbState.ERROR -> 0.004
            OrbState.PAUSED -> 0.003
        }
        angle += speed
        pulse += when (state) {
            OrbState.THINKING -> 0.07
            OrbState.WORKING -> 0.11
            OrbState.AWAITING_APPROVAL -> 0.045
            OrbState.COMPLETED -> 0.06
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
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        if (w <= 0 || h <= 0) return
        val cx = w / 2.0
        val cy = h / 2.0
        val r = min(w, h) / 2.0 - 3.0
        val accent = accentColor()
        val glow = (0.35 + 0.15 * sin(pulse)).toFloat().coerceIn(0.2f, 0.55f)

        // Soft outer glow (restrained — no strobe).
        g.color = Color(accent.red, accent.green, accent.blue, (glow * 70).toInt())
        g.fill(Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2))

        // Core.
        val coreR = r * 0.42
        g.color = Color(accent.red, accent.green, accent.blue, 210)
        g.fill(Ellipse2D.Double(cx - coreR, cy - coreR, coreR * 2, coreR * 2))
        g.color = Color(12, 16, 24, 220)
        g.fill(Ellipse2D.Double(cx - coreR * 0.72, cy - coreR * 0.72, coreR * 1.44, coreR * 1.44))
        g.color = Color(accent.red, accent.green, accent.blue, 160)
        g.fill(Ellipse2D.Double(cx - coreR * 0.28, cy - coreR * 0.28, coreR * 0.56, coreR * 0.56))

        // Fine neural nodes + connections inside the core.
        val nodes = 6
        val neuralR = coreR * 0.78
        val pts = Array(nodes) { i ->
            val a = angle * 0.35 + i * (Math.PI * 2 / nodes)
            Pair(cx + neuralR * cos(a) * 0.55, cy + neuralR * sin(a) * 0.55)
        }
        val linkAlpha = if (state == OrbState.THINKING || state == OrbState.WORKING) 140 else 70
        g.stroke = BasicStroke(1f)
        g.color = Color(accent.red, accent.green, accent.blue, linkAlpha)
        for (i in pts.indices) {
            val j = (i + 2) % nodes
            g.drawLine(pts[i].first.toInt(), pts[i].second.toInt(), pts[j].first.toInt(), pts[j].second.toInt())
        }
        for (p in pts) {
            g.color = Color(accent.red, accent.green, accent.blue, 200)
            g.fill(Ellipse2D.Double(p.first - 1.6, p.second - 1.6, 3.2, 3.2))
        }

        // Two orbital rings.
        g.stroke = BasicStroke(1.2f)
        drawRing(g, cx, cy, r * 0.78, angle, 0.55, accent, 160)
        drawRing(g, cx, cy, r * 0.92, -angle * 0.7, 0.35, Theme.Violet, 110)

        // Particles on the outer ring.
        val particleCount = if (state == OrbState.WORKING) 8 else 5
        for (i in 0 until particleCount) {
            val a = angle + i * (Math.PI * 2 / particleCount)
            val px = cx + r * 0.92 * cos(a)
            val py = cy + r * 0.92 * sin(a) * 0.35 + r * 0.08 * sin(a + angle)
            g.color = Color(accent.red, accent.green, accent.blue, 200)
            g.fill(Ellipse2D.Double(px - 1.8, py - 1.8, 3.6, 3.6))
        }
    }

    private fun drawRing(
        g: Graphics2D,
        cx: Double,
        cy: Double,
        radius: Double,
        rot: Double,
        tilt: Double,
        color: Color,
        alpha: Int,
    ) {
        g.color = Color(color.red, color.green, color.blue, alpha)
        val steps = 64
        var prevX = 0.0
        var prevY = 0.0
        for (i in 0..steps) {
            val t = i * (Math.PI * 2 / steps) + rot
            val x = cx + radius * cos(t)
            val y = cy + radius * sin(t) * tilt
            if (i > 0) g.drawLine(prevX.toInt(), prevY.toInt(), x.toInt(), y.toInt())
            prevX = x
            prevY = y
        }
    }

    private fun accentColor(): Color = when (state) {
        OrbState.IDLE -> Theme.Cyan
        OrbState.THINKING -> Theme.ElectricBlue
        OrbState.WORKING -> Theme.Cyan
        OrbState.AWAITING_APPROVAL -> Theme.Violet
        OrbState.COMPLETED -> Theme.Success
        OrbState.ERROR -> Theme.Danger
        OrbState.PAUSED -> Theme.TextDim
    }

    companion object {
        const val SIZE = 88
    }
}
