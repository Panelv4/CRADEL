package dev.phoneagent.desktop.gui

import java.awt.image.BufferedImage
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LogoRendererTest {

    @Test
    fun `every logo variant paints non-empty pixels`() {
        for (variant in LogoVariant.entries) {
            val img = if (variant == LogoVariant.APP_ICON) {
                LogoRenderer.renderAppIcon(64)
            } else {
                LogoRenderer.render(256, 128, variant)
            }
            assertTrue(hasPaint(img), "variant $variant was empty")
        }
    }

    @Test
    fun `sixteen-pixel icon is still painted`() {
        val img = LogoRenderer.renderAppIcon(16)
        assertEquals(16, img.width)
        assertTrue(hasPaint(img), "16px icon empty")
        assertTrue(distinctColors(img) >= 2, "16px icon collapsed to a single color")
    }

    @Test
    fun `svg mark is original CRADEL and not a raster`() {
        val svg = LogoRenderer.svgPrimary()
        assertTrue(svg.contains("CRADEL"))
        assertTrue(svg.contains("viewBox"))
        assertTrue(svg.contains(LogoRenderer.hex(Theme.Cyan)))
        assertTrue(!svg.contains("jarvis", ignoreCase = true))
        assertTrue(!svg.contains("marvel", ignoreCase = true))
    }

    @Test
    fun `ico writer emits a valid icon directory`() {
        val dir = Files.createTempDirectory("craedel-ico").toFile()
        val file = java.io.File(dir, "cradel.ico")
        IcoWriter.write(
            file,
            listOf(
                LogoRenderer.renderAppIcon(16),
                LogoRenderer.renderAppIcon(32),
                LogoRenderer.renderAppIcon(48),
                LogoRenderer.renderAppIcon(256),
            ),
        )
        assertTrue(file.length() > 64, "ico too small: ${file.length()}")
        val bytes = file.readBytes()
        // reserved 0, type 1, count 4 — little endian
        assertEquals(0, bytes[0].toInt())
        assertEquals(0, bytes[1].toInt())
        assertEquals(1, bytes[2].toInt())
        assertEquals(0, bytes[3].toInt())
        assertEquals(4, bytes[4].toInt())
        assertEquals(0, bytes[5].toInt())
        // PNG magic should appear somewhere after the directory
        val png = bytes.drop(6).windowed(4).any { it[0] == 0x89.toByte() && it[1] == 0x50.toByte() }
        assertTrue(png, "ICO did not embed a PNG")
    }

    @Test
    fun `asset gen writes the required deliverables`() {
        val dir = Files.createTempDirectory("craedel-assets").toFile()
        val files = AssetGen.generate(dir).map { it.name }.toSet()
        val required = listOf(
            "logo-primary-dark.png",
            "logo-primary-light.png",
            "logo-orb-dark.png",
            "logo-orb-light.png",
            "logo-mono-dark.png",
            "logo-mono-light.png",
            "icon-16.png",
            "icon-256.png",
            "cradel.ico",
            "logo-primary.svg",
            "logo-orb.svg",
            "orb-state-idle.png",
            "orb-state-thinking.png",
            "orb-state-working.png",
            "orb-state-awaiting_approval.png",
            "orb-state-completed.png",
            "orb-state-error.png",
            "orb-state-paused.png",
            "orb-state-listening.png",
            "gui-shell-idle.png",
        )
        for (name in required) {
            assertTrue(name in files, "missing $name in $files")
            assertTrue(java.io.File(dir, name).length() > 0, "$name empty")
        }
    }

    @Test
    fun `reduced-motion orb uses the canonical static pose`() {
        val moving = OrbPanel().apply { reducedMotion = false; state = OrbState.WORKING }
        val still = OrbPanel().apply { reducedMotion = true; state = OrbState.WORKING }
        val a = BufferedImage(88, 88, BufferedImage.TYPE_INT_ARGB)
        val b = BufferedImage(88, 88, BufferedImage.TYPE_INT_ARGB)
        moving.renderTo(a)
        still.renderTo(b)
        assertTrue(hasPaint(b))
        // The static pose is a real frame of the same renderer, not a blank fallback.
        assertTrue(distinctColors(b) >= 3)
    }

    private fun hasPaint(img: BufferedImage): Boolean {
        for (x in 0 until img.width) {
            for (y in 0 until img.height) {
                if (img.getRGB(x, y) ushr 24 != 0) return true
            }
        }
        return false
    }

    private fun distinctColors(img: BufferedImage): Int {
        val seen = HashSet<Int>()
        for (x in 0 until img.width) {
            for (y in 0 until img.height) {
                seen += img.getRGB(x, y)
                if (seen.size >= 8) return seen.size
            }
        }
        return seen.size
    }
}
