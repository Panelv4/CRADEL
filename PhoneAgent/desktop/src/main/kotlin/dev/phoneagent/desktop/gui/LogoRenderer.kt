package dev.phoneagent.desktop.gui

import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import kotlin.math.min

/**
 * Source of truth for the CRADEL gateway mark and optional wordmark.
 * [OrbPanel] paints the live status mark from this geometry;
 * [AssetGen] exports PNG/ICO/SVG from the same functions so the packaged
 * icon cannot drift from the in-app status mark.
 *
 * The angular silhouette remains recognizable at small icon sizes.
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
        if (w <= 0 || h <= 0) return
        val mark = g.create() as Graphics2D
        try {
            mark.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val size = min(w, h).toDouble() * 0.86
            mark.translate((w - size) / 2.0, (h - size) / 2.0)
            mark.scale(size / 100.0, size / 100.0)
            val color = if (monochrome) ink ?: Color.WHITE else accent(state)
            // An original cut-corner gateway: a solid, readable silhouette at 16px.
            mark.color = color
            val frame = Path2D.Double().apply {
                moveTo(0.0, 18.0); lineTo(18.0, 0.0); lineTo(100.0, 0.0)
                lineTo(100.0, 82.0); lineTo(82.0, 100.0); lineTo(0.0, 100.0); closePath()
            }
            mark.fill(frame)
            mark.color = if (monochrome && ink == Color.BLACK) Color.WHITE else DarkBackground
            val cut = Path2D.Double().apply {
                moveTo(25.0, 26.0); lineTo(70.0, 26.0); lineTo(70.0, 38.0)
                lineTo(43.0, 38.0); lineTo(43.0, 62.0); lineTo(70.0, 62.0)
                lineTo(70.0, 74.0); lineTo(25.0, 74.0); closePath()
            }
            mark.fill(cut)
            mark.fillRect(62, 44, 20, 12)
        } finally {
            mark.dispose()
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

    /** SVG uses exactly the same gateway geometry as the Java2D mark. */
    fun svgPrimary(): String = """
        <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 256" role="img" aria-label="CRADEL">
          <title>CRADEL</title><rect width="1024" height="256" fill="${hex(DarkBackground)}"/>
          <g transform="translate(24 24) scale(2.08)">${svgMark()}</g>
          <text x="285" y="165" font-family="sans-serif" font-weight="700" font-size="108" fill="${hex(Theme.Text)}">CRADEL</text>
        </svg>
    """.trimIndent() + "\n"

    fun svgOrb(): String = """
        <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100" role="img" aria-label="CRADEL gateway mark">
          <title>CRADEL gateway mark</title>${svgMark()}
        </svg>
    """.trimIndent() + "\n"

    private fun svgMark(): String = """
        <path fill="${hex(Theme.Cyan)}" d="M0 18L18 0H100V82L82 100H0Z"/>
        <path fill="${hex(DarkBackground)}" d="M25 26H70V38H43V62H70V74H25Z M62 44H82V56H62Z"/>
    """.trimIndent()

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
