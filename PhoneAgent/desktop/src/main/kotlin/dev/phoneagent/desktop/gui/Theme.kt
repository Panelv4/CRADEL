package dev.phoneagent.desktop.gui

import java.awt.Color
import java.awt.Font

/**
 * CRADEL desktop design tokens (Phase 3/4 source of truth in code).
 *
 * Visual direction (assignment): deep charcoal/near-black premium surfaces,
 * refined cyan + electric blue + restrained violet accents, fine neural
 * detail, clean typography. These tokens are plain JVM values so tests and
 * the asset generator can read the exact same palette the UI paints.
 *
 * NOTE: Android currently ships an ember palette (ink #080705, amber
 * #FFA13B/#FF9D36, gold #FFD179) with its own launcher mark; mobile is NOT
 * changed by this assignment. The shared design spec (Phase 4) records both
 * so convergence can be approved explicitly later.
 */
object Theme {
    // --- Surfaces (dark premium) ---
    val Background = Color(0x0B, 0x0D, 0x12) // near-black, faint blue cast
    val Panel = Color(0x12, 0x16, 0x1F) // deep charcoal panel
    val PanelRaised = Color(0x18, 0x1E, 0x2A) // raised/glass-ish surface
    val Border = Color(0x24, 0x2C, 0x3D)
    val BorderSoft = Color(0x1B, 0x22, 0x30)

    // --- Accents ---
    val Cyan = Color(0x38, 0xE1, 0xFF)
    val ElectricBlue = Color(0x4C, 0x7D, 0xFF)
    val Violet = Color(0x8B, 0x6C, 0xFF) // restrained — used sparingly

    // --- Text ---
    val Text = Color(0xE6, 0xED, 0xF3)
    val TextMuted = Color(0x8A, 0x94, 0xA6)
    val TextDim = Color(0x5C, 0x66, 0x78)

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
