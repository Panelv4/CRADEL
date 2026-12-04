package dev.phoneagent.agent

import dev.phoneagent.observation.CoordinateMapper
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reproducible image-payload benchmark (latency spec: 768 px and 640 px vs the old
 * 1024 px default, JPEG quality 70 vs the old 80).
 *
 * Renders one deterministic 1080x2400 synthetic phone screen, downscales it with the
 * app's own [CoordinateMapper.targetSize] math, encodes JPEG at each setting with the
 * same quality values the app sends, and records bytes + base64 size + encode time.
 *
 * Output: `build/reports/image-payload-benchmark.md` (the CI workflow copies it to
 * `benchmark/`). Size ordering is asserted; timings are printed, never asserted.
 */
class ImagePayloadBenchmarkTest {

    private data class Row(
        val dim: Int,
        val quality: Int,
        val width: Int,
        val height: Int,
        val jpegBytes: Int,
        val base64Chars: Int,
        val encodeMs: Long
    )

    private fun syntheticScreen(): BufferedImage {
        val img = BufferedImage(1080, 2400, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        try {
            // Deterministic gradient + blocks: compresses like a real UI screenshot
            // (large flat regions), unlike random noise.
            for (y in 0 until 2400) {
                val shade = 30 + (y * 80 / 2400)
                g.color = java.awt.Color(shade, shade + 10, shade + 25)
                g.drawLine(0, y, 1080, y)
            }
            g.color = java.awt.Color(250, 250, 250)
            g.fillRect(40, 80, 1000, 120)
            g.color = java.awt.Color(220, 40, 40)
            g.fillOval(120, 600, 160, 160)
            g.color = java.awt.Color(40, 120, 220)
            g.fillRect(40, 800, 1000, 180)
            g.fillRect(40, 1040, 1000, 180)
            g.color = java.awt.Color(20, 20, 20)
            g.fillRect(0, 2200, 1080, 200)
        } finally {
            g.dispose()
        }
        return img
    }

    private fun scale(source: BufferedImage, w: Int, h: Int): BufferedImage {
        if (source.width == w && source.height == h) return source
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            g.drawImage(source, 0, 0, w, h, null)
        } finally {
            g.dispose()
        }
        return out
    }

    private fun jpegBytes(image: BufferedImage, quality: Int): Pair<ByteArray, Long> {
        val startedAt = System.nanoTime()
        val baos = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        try {
            val params: ImageWriteParam = writer.defaultWriteParam
            params.compressionMode = ImageWriteParam.MODE_EXPLICIT
            params.compressionQuality = quality / 100f
            writer.output = ImageIO.createImageOutputStream(baos)
            writer.write(null, IIOImage(image, null, null), params)
        } finally {
            writer.dispose()
        }
        return baos.toByteArray() to (System.nanoTime() - startedAt) / 1_000_000
    }

    @Test
    fun `benchmark jpeg payload at 1024, 768 and 640 with quality 80 and 70`() {
        val source = syntheticScreen()
        val rows = ArrayList<Row>()
        for (dim in intArrayOf(1024, 768, 640)) {
            val (w, h) = CoordinateMapper.targetSize(source.width, source.height, dim)
            val scaled = scale(source, w, h)
            for (quality in intArrayOf(80, 70)) {
                val (bytes, ms) = jpegBytes(scaled, quality)
                rows += Row(
                    dim = dim,
                    quality = quality,
                    width = w,
                    height = h,
                    jpegBytes = bytes.size,
                    base64Chars = Base64.getEncoder().encodeToString(bytes).length,
                    encodeMs = ms
                )
            }
        }

        fun at(dim: Int, q: Int) = rows.first { it.dim == dim && it.quality == q }

        // The latency fix must actually shrink the payload the server has to prefill.
        assertTrue(
            "768 px must be smaller than the old 1024 px default",
            at(768, 80).jpegBytes < at(1024, 80).jpegBytes
        )
        assertTrue(
            "640 px must be smaller than 768 px",
            at(640, 80).jpegBytes < at(768, 80).jpegBytes
        )
        assertTrue(
            "quality 70 must be smaller than 80 at every size",
            rows.all { at(it.dim, 70).jpegBytes < at(it.dim, 80).jpegBytes }
        )

        val baseline = at(1024, 80)
        val newDefault = at(768, 70)
        val reductionPct =
            100.0 * (baseline.jpegBytes - newDefault.jpegBytes) / baseline.jpegBytes

        val md = buildString {
            appendLine("# Image payload benchmark (measured in unit tests)")
            appendLine()
            appendLine("Synthetic 1080x2400 screen, app resize math, JPEG encode via ImageIO.")
            appendLine("Baseline = old defaults (1024 px, quality 80); new defaults = 768 px, quality 70.")
            appendLine()
            appendLine("| longest edge | quality | scaled | JPEG bytes | base64 chars | encode ms |")
            appendLine("|---:|---:|---:|---:|---:|---:|")
            for (r in rows) {
                appendLine(
                    "| ${r.dim} | ${r.quality} | ${r.width}x${r.height} | " +
                        "${r.jpegBytes} | ${r.base64Chars} | ${r.encodeMs} |"
                )
            }
            appendLine()
            appendLine(
                "**Default-to-default payload: ${baseline.jpegBytes} → ${newDefault.jpegBytes} bytes " +
                    "(-%.1f%%), base64 ${baseline.base64Chars} → ${newDefault.base64Chars} chars.".format(
                        reductionPct
                    )
            )
            appendLine()
            appendLine(
                "Vision prompt token cost scales with pixels: 768 px is %.1f%% of the 1024 px " +
                    "pixel count, 640 px is %.1f%%.".format(
                        100.0 * (768.0 * 768.0) / (1024.0 * 1024.0),
                        100.0 * (640.0 * 640.0) / (1024.0 * 1024.0)
                    )
            )
        }
        println(md)

        val out = File(
            System.getProperty("imagebenchmark.out") ?: "build/reports/image-payload-benchmark.md"
        )
        out.parentFile?.mkdirs()
        out.writeText(md)
    }
}
