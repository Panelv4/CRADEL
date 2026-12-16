package dev.phoneagent.desktop.gui

import java.awt.Color
import java.awt.Font

/** CRADEL Control Studio: warm ink, luminous amber and clear semantic status. */
object Theme {
    // --- Surfaces (dark premium) ---
    val Background = Color(0x10, 0x0F, 0x0D)
    val Panel = Color(0x19, 0x18, 0x15)
    val PanelRaised = Color(0x22, 0x20, 0x1C)
    val Border = Color(0x3A, 0x36, 0x2F)
    val BorderSoft = Color(0x2D, 0x2A, 0x25)

    // --- Accents ---
    val Cyan = Color(0xFF, 0xB2, 0x5C)
    val ElectricBlue = Color(0xF5, 0x8F, 0x50)
    val Violet = Color(0xDF, 0xB8, 0x73) // restrained — used sparingly

    // --- Text ---
    val Text = Color(0xF4, 0xEF, 0xE7)
    val TextMuted = Color(0xAD, 0xA6, 0x99)
    val TextDim = Color(0x78, 0x73, 0x6B)

    // --- Semantic ---
    val Success = Color(0x4A, 0xD9, 0x91)
    val Warning = Color(0xF2, 0xB4, 0x4E)
    val Danger = Color(0xF2, 0x6D, 0x7A)

    // --- Typography ---
    const val FontFamily = "SansSerif"
    const val MonoFamily = Font.MONOSPACED
    const val TitleSize = 20
    const val HeadingSize = 14
    const val BodySize = 13
    const val SmallSize = 11

    fun titleFont(): Font = Font(FontFamily, Font.BOLD, TitleSize)
    fun headingFont(): Font = Font(FontFamily, Font.BOLD, HeadingSize)
    fun bodyFont(): Font = Font(FontFamily, Font.PLAIN, BodySize)
    fun smallFont(): Font = Font(FontFamily, Font.PLAIN, SmallSize)
    fun monoFont(size: Int = BodySize): Font = Font(MonoFamily, Font.PLAIN, size)

    // --- Spacing (px) ---
    const val SpacingXS = 4
    const val SpacingS = 8
    const val SpacingM = 12
    const val SpacingL = 16
    const val SpacingXL = 24

    // --- Motion (ms) ---
    /** Orb frame interval (~30 fps) — deliberately modest for low overhead. */
    const val OrbFrameMs = 33
    /** Brief completion flourish before the orb settles back. */
    const val CompletedAnimMs = 1600
    const val AttentionPulseMs = 1400

    /** Soft glass fill used sparingly on raised panels. */
    fun glassFill(base: Color, alpha: Int = 200): Color =
        Color(base.red, base.green, base.blue, alpha)
}
