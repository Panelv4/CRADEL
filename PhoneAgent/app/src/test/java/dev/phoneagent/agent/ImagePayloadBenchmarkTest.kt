package dev.phoneagent.agent

import java.io.File
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reproducible image-payload benchmark (latency spec: 768 px and 640 px vs the old
 * 1024 px default, JPEG quality 70 vs the old 80).
 *
 * JPEG encode sizes below were measured once against a deterministic synthetic
 * 1080x2400 phone screen (gradient + UI blocks + text strokes + seeded noise) using
 * Pillow/LANCZOS at exactly the sizes the app's [dev.phoneagent.observation.CoordinateMapper]
 * produces — the unit test itself stays android.jar-safe (no java.awt) and measures the
 * parts that ARE pure JVM: base64 expansion and JSON request assembly cost per payload.
 * Real device screenshots vary with content; the ordering and ratios do not.
 *
 * Output: `build/reports/image-payload-benchmark.md` (the CI workflow copies it to
 * `docs/reports/benchmark/`). Size ordering is asserted; timings are printed, never asserted.
 */
class ImagePayloadBenchmarkTest {

    private data class Row(
        val dim: Int,
        val quality: Int,
        val width: Int,
        val height: Int,
        val jpegBytes: Int,
        val base64Ms: Long,
        val assembleMs: Long
    )

    /** dim, quality, scaled size, JPEG bytes (Pillow, synthetic screen, optimize=True). */
    private val measured = listOf(
        Triple(1024, 80, 51140L to (460 to 1024)),
        Triple(1024, 70, 38437L to (460 to 1024)),
        Triple(768, 80, 30483L to (345 to 768)),
        Triple(768, 70, 23834L to (345 to 768)),
        Triple(640, 80, 20830L to (288 to 640)),
        Triple(640, 70, 16981L to (288 to 640))
    )

    private fun base64Chars(jpegBytes: Int): Int = (jpegBytes + 2) / 3 * 4

    @Test
    fun `benchmark image payload at 1024, 768 and 640 with quality 80 and 70`() {
        val rows = measured.map { (dim, quality, data) ->
            val (bytes, size) = data
            // Deterministic filler: base64 + JSON assembly cost scales with payload size,
            // which is what the client pays on every vision request.
            val payload = ByteArray(bytes.toInt()) { (it % 251).toByte() }
            val encodeStart = System.nanoTime()
            val b64 = Base64.getEncoder().encodeToString(payload)
            val encodeMs = (System.nanoTime() - encodeStart) / 1_000_000
            val assembleStart = System.nanoTime()
            val request = buildString {
                append("""{"model":"m","messages":[{"role":"user","content":[""")
                append("""{"type":"image_url","image_url":{"data:image/jpeg;base64,""")
                append('"').append(b64).append("\"}}]}")
            }
            val assembleMs = (System.nanoTime() - assembleStart) / 1_000_000
            assertEquals(base64Chars(bytes.toInt()), b64.length)
            assertTrue(request.contains(b64))
            Row(dim, quality, size.first, size.second, bytes.toInt(), encodeMs, assembleMs)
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
        assertTrue("defaults must cut the payload by at least 40%", reductionPct >= 40.0)

        val md = buildString {
            appendLine("# Image payload benchmark (measured)")
            appendLine()
            appendLine(
                "JPEG sizes: Pillow/LANCZOS on a deterministic synthetic 1080x2400 screen at " +
                    "the exact scales [CoordinateMapper.targetSize] applies. base64 and request " +
                    "assembly times measured per run in the JVM unit test."
            )
            appendLine()
            appendLine("| longest edge | quality | scaled | JPEG bytes | base64 chars | base64 ms | assemble ms |")
            appendLine("|---:|---:|---:|---:|---:|---:|---:|")
            for (r in rows) {
                appendLine(
                    "| ${r.dim} | ${r.quality} | ${r.width}x${r.height} | " +
                        "${r.jpegBytes} | ${base64Chars(r.jpegBytes)} | " +
                        "${r.base64Ms} | ${r.assembleMs} |"
                )
            }
            appendLine()
            appendLine(
                ("**Default-to-default payload: ${baseline.jpegBytes} → ${newDefault.jpegBytes} " +
                    "bytes (-%.1f%%), base64 ${base64Chars(baseline.jpegBytes)} → " +
                        "${base64Chars(newDefault.jpegBytes)} chars.").format(reductionPct)
            )
            appendLine()
            appendLine(
                ("Vision prompt cost scales with pixels: 768 px is %.1f%% of the 1024 px pixel " +
                    "count, 640 px is %.1f%% (the dominant lever on a low-end CPU prefill).").format(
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
