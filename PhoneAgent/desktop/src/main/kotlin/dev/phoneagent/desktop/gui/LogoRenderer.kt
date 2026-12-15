package dev.phoneagent.desktop.gui

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Source of truth for the CRADEL mark: a neural-orbit orb plus an optional
 * wordmark. [OrbPanel] paints the live animation from this geometry;
 * [AssetGen] exports PNG/ICO/SVG from the same functions so the packaged
 * icon cannot drift from the in-app orb.
 *
 * Original mark — not a JARVIS/Marvel/commercial-AI copy. Recognizable at
 * 16 px by collapsing to a core + single ring.
 */
object LogoRenderer {

    const val STATIC_ANGLE = 0.70
    const val STATIC_PULSE = 0.20

    val LightBackground = Color(0xF4, 0xF7, 0xFB)
    val DarkBackground = Theme.Background

    fun accent(state: OrbState): Color = when (state) {
        OrbState.IDLE -> Theme.Cyan
        OrbState.THINKING -> Theme.ElectricBlue
        OrbState.WORKING -> Theme.Cyan
        OrbState.AWAITING_APPROVAL -> Theme.Violet
        OrbState.COMPLETED -> Theme.Success
        OrbState.ERROR -> Theme.Danger
        OrbState.PAUSED -> Theme.TextDim
        OrbState.LISTENING -> Theme.Warning
    }

    fun hex(c: Color): String = "#%02X%02X%02X".format(c.red, c.green, c.blue)

    fun paintOrb(
        g: Graphics2D,
        w: Int,
        h: Int,
        state: OrbState = OrbState.IDLE,
        angle: Double = STATIC_ANGLE,
        pulse: Double = STATIC_PULSE,
        monochrome: Boolean = false,
        ink: Color? = null,
    ) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        if (w <= 0 || h <= 0) return
        val cx = w / 2.0
        val cy = h / 2.0
        val r = min(w, h) / 2.0 - 3.0
        val accent = when {
            monochrome -> ink ?: Color.WHITE
            else -> accent(state)
        }
        val ring2 = if (monochrome) accent else Theme.Violet
        val size = min(w, h)
        if (size <= 28) {
            paintSimple(g, cx, cy, r, accent)
            return
        }
        val glow = (0.35 + 0.15 * sin(pulse)).toFloat().coerceIn(0.2f, 0.55f)
        g.color = Color(accent.red, accent.green, accent.blue, (glow * 70).toInt())
        g.fill(Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2))

        val coreR = r * 0.42
        g.color = Color(accent.red, accent.green, accent.blue, 210)
        g.fill(Ellipse2D.Double(cx - coreR, cy - coreR, coreR * 2, coreR * 2))
        g.color = Color(12, 16, 24, 220)
        g.fill(Ellipse2D.Double(cx - coreR * 0.72, cy - coreR * 0.72, coreR * 1.44, coreR * 1.44))
        g.color = Color(accent.red, accent.green, accent.blue, 160)
        g.fill(Ellipse2D.Double(cx - coreR * 0.28, cy - coreR * 0.28, coreR * 0.56, coreR * 0.56))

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

        g.stroke = BasicStroke((1.2 * (size / 88.0)).toFloat().coerceAtLeast(1f))
        drawRing(g, cx, cy, r * 0.78, angle, 0.55, accent, 160)
        drawRing(g, cx, cy, r * 0.92, -angle * 0.7, 0.35, ring2, 110)

        val particleCount = if (state == OrbState.WORKING) 8 else 5
        for (i in 0 until particleCount) {
            val a = angle + i * (Math.PI * 2 / particleCount)
            val px = cx + r * 0.92 * cos(a)
            val py = cy + r * 0.92 * sin(a) * 0.35 + r * 0.08 * sin(a + angle)
            g.color = Color(accent.red, accent.green, accent.blue, 200)
            g.fill(Ellipse2D.Double(px - 1.8, py - 1.8, 3.6, 3.6))
        }
    }

    fun render(
        width: Int,
        height: Int,
        variant: LogoVariant,
        state: OrbState = OrbState.IDLE,
    ): BufferedImage {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val bg = variant.background
            if (bg != null) {
                g.color = bg
                g.fillRect(0, 0, width, height)
            }
            when (variant) {
                LogoVariant.PRIMARY_DARK, LogoVariant.PRIMARY_LIGHT -> {
                    val orbBox = min(height, width / 3)
                    paintOrb(g, orbBox, height, state)
                    val fontSize = (height * 0.42).toInt().coerceAtLeast(12)
                    g.font = Font(Theme.FontFamily, Font.BOLD, fontSize)
                    g.color = variant.ink
                    val metrics = g.fontMetrics
                    val textX = orbBox + (height * 0.12).toInt()
                    val textY = (height + metrics.ascent - metrics.descent) / 2
                    g.drawString("CRADEL", textX, textY)
                }
                LogoVariant.ORB_ONLY_DARK, LogoVariant.ORB_ONLY_LIGHT, LogoVariant.APP_ICON -> {
                    paintOrb(g, width, height, state)
                }
                LogoVariant.MONOCHROME_DARK, LogoVariant.MONOCHROME_LIGHT -> {
                    val orbBox = if (width > height * 1.4) min(height, width / 3) else min(width, height)
                    paintOrb(
                        g, orbBox, height, state,
                        monochrome = true,
                        ink = variant.ink,
                    )
                    if (width > height * 1.4) {
                        val fontSize = (height * 0.42).toInt().coerceAtLeast(12)
                        g.font = Font(Theme.FontFamily, Font.BOLD, fontSize)
                        g.color = variant.ink
                        val metrics = g.fontMetrics
                        val textX = orbBox + (height * 0.12).toInt()
                        val textY = (height + metrics.ascent - metrics.descent) / 2
                        g.drawString("CRADEL", textX, textY)
                    }
                }
            }
        } finally {
            g.dispose()
        }
        return img
    }

    fun renderAppIcon(size: Int, state: OrbState = OrbState.IDLE): BufferedImage =
        render(size, size, LogoVariant.APP_ICON, state)

    fun svgPrimary(): String {
        val bg = hex(DarkBackground)
        val cyan = hex(Theme.Cyan)
        val violet = hex(Theme.Violet)
        val text = hex(Theme.Text)
        return """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 256" role="img" aria-label="CRADEL">
              <title>CRADEL</title>
              <rect width="1024" height="256" fill="$bg"/>
              <g transform="translate(128,128)">
                <circle r="108" fill="$cyan" fill-opacity="0.18"/>
                <circle r="44" fill="$cyan"/>
                <circle r="32" fill="#0C1018"/>
                <circle r="12" fill="$cyan"/>
                <ellipse rx="84" ry="46" fill="none" stroke="$cyan" stroke-width="3"/>
                <ellipse rx="100" ry="34" fill="none" stroke="$violet" stroke-width="2" transform="rotate(-18)"/>
                <g fill="$cyan" stroke="$cyan" stroke-width="1.2">
                  <circle cx="18" cy="-14" r="3"/>
                  <circle cx="-16" cy="12" r="3"/>
                  <circle cx="4" cy="20" r="3"/>
                  <line x1="18" y1="-14" x2="-16" y2="12"/>
                  <line x1="-16" y1="12" x2="4" y2="20"/>
                </g>
              </g>
              <text x="300" y="168" font-family="sans-serif" font-weight="700" font-size="108" fill="$text">CRADEL</text>
            </svg>
        """.trimIndent() + "\n"
    }

    fun svgOrb(): String {
        val cyan = hex(Theme.Cyan)
        val violet = hex(Theme.Violet)
        return """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 256 256" role="img" aria-label="CRADEL orb">
              <title>CRADEL orb</title>
              <rect width="256" height="256" fill="${hex(DarkBackground)}"/>
              <g transform="translate(128,128)">
                <circle r="108" fill="$cyan" fill-opacity="0.18"/>
                <circle r="44" fill="$cyan"/>
                <circle r="32" fill="#0C1018"/>
                <circle r="12" fill="$cyan"/>
                <ellipse rx="84" ry="46" fill="none" stroke="$cyan" stroke-width="3"/>
                <ellipse rx="100" ry="34" fill="none" stroke="$violet" stroke-width="2" transform="rotate(-18)"/>
              </g>
            </svg>
        """.trimIndent() + "\n"
    }

    private fun paintSimple(g: Graphics2D, cx: Double, cy: Double, r: Double, accent: Color) {
        val core = r * 0.55
        g.color = Color(accent.red, accent.green, accent.blue, 230)
        g.fill(Ellipse2D.Double(cx - core, cy - core, core * 2, core * 2))
        g.color = Color(12, 16, 24, 230)
        g.fill(Ellipse2D.Double(cx - core * 0.55, cy - core * 0.55, core * 1.1, core * 1.1))
        g.color = accent
        g.fill(Ellipse2D.Double(cx - core * 0.22, cy - core * 0.22, core * 0.44, core * 0.44))
        g.stroke = BasicStroke(1.5f)
        g.color = Color(accent.red, accent.green, accent.blue, 200)
        g.draw(Ellipse2D.Double(cx - r * 0.82, cy - r * 0.82, r * 1.64, r * 1.64))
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
}

enum class LogoVariant {
    PRIMARY_DARK,
    PRIMARY_LIGHT,
    ORB_ONLY_DARK,
    ORB_ONLY_LIGHT,
    MONOCHROME_DARK,
    MONOCHROME_LIGHT,
    APP_ICON,
    ;

    val background: Color?
        get() = when (this) {
            PRIMARY_DARK, ORB_ONLY_DARK, MONOCHROME_DARK, APP_ICON -> LogoRenderer.DarkBackground
            PRIMARY_LIGHT, ORB_ONLY_LIGHT, MONOCHROME_LIGHT -> LogoRenderer.LightBackground
        }

    val ink: Color
        get() = when (this) {
            PRIMARY_LIGHT, ORB_ONLY_LIGHT -> Color(0x0B, 0x0D, 0x12)
            MONOCHROME_DARK -> Color.WHITE
            MONOCHROME_LIGHT -> Color.BLACK
            else -> Theme.Text
        }

    val fileStem: String
        get() = when (this) {
            PRIMARY_DARK -> "logo-primary-dark"
            PRIMARY_LIGHT -> "logo-primary-light"
            ORB_ONLY_DARK -> "logo-orb-dark"
            ORB_ONLY_LIGHT -> "logo-orb-light"
            MONOCHROME_DARK -> "logo-mono-dark"
            MONOCHROME_LIGHT -> "logo-mono-light"
            APP_ICON -> "icon"
        }
}
