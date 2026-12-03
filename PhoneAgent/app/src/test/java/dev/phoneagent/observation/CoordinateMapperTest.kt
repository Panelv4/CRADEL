package dev.phoneagent.observation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinateMapperTest {

    @Test
    fun `1080p screen scaled to 1024 wide maps proportionally`() {
        // Realme-class device: 1080x2400 screen, image downscaled to 460x1024 (long edge 1024).
        val (w, h) = CoordinateMapper.targetSize(1080, 2400, 1024)
        assertEquals(460, w)
        assertEquals(1024, h)

        val mapper = CoordinateMapper(w, h, 1080, 2400)
        assertTrue(mapper.isUniform)
        // Centre of the image maps to the centre of the screen.
        assertEquals(540 to 1200, mapper.toScreen(230, 512))
        // Top-left corner.
        assertEquals(0 to 0, mapper.toScreen(0, 0))
        // Bottom-right corner stays inside the screen.
        val (x, y) = mapper.toScreen(460, 1024)
        assertTrue(x <= 1079)
        assertTrue(y <= 2399)
    }

    @Test
    fun `identity mapping when the image is already screen sized`() {
        val mapper = CoordinateMapper(1080, 2400, 1080, 2400)
        assertEquals(540 to 1200, mapper.toScreen(540, 1200))
        assertEquals(1f, mapper.scaleX, 0.0001f)
    }

    @Test
    fun `coordinates are clamped into the screen`() {
        val mapper = CoordinateMapper(500, 1000, 1000, 2000)
        assertEquals(0 to 0, mapper.toScreen(-50, -80))
        val (x, y) = mapper.toScreen(9999, 9999)
        assertEquals(999, x)
        assertEquals(1999, y)
    }

    @Test
    fun `screen rect converts back to image space`() {
        val mapper = CoordinateMapper(540, 1200, 1080, 2400)
        val image = mapper.toImage(Rect2(100, 200, 500, 800))
        assertEquals(Rect2(50, 100, 250, 400), image)
    }

    @Test
    fun `non uniform aspect ratios are detected`() {
        val mapper = CoordinateMapper(1000, 1000, 1080, 2400)
        assertTrue(!mapper.isUniform)
    }

    @Test
    fun `target size never upscales`() {
        assertEquals(400 to 800, CoordinateMapper.targetSize(400, 800, 1024))
    }

    @Test
    fun `target size never returns zero`() {
        val (w, h) = CoordinateMapper.targetSize(10000, 3, 8)
        assertTrue(w >= 1)
        assertTrue(h >= 1)
    }

    @Test
    fun `degenerate sizes are rejected loudly`() {
        var threw = false
        try {
            CoordinateMapper(0, 100, 100, 100)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `tablet-ish aspect ratio maps correctly`() {
        val (w, h) = CoordinateMapper.targetSize(1600, 2560, 1024)
        val mapper = CoordinateMapper(w, h, 1600, 2560)
        val (x, y) = mapper.toScreen(w / 2, h / 2)
        assertEquals(800, x)
        assertEquals(1280, y)
    }
}
