package dev.phoneagent.desktop.gui

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/**
 * Writes a Windows `.ico` that embeds PNG images (Vista+). No extra
 * dependencies — JDK ImageIO + a little-endian header. Used by [AssetGen]
 * so jpackage can pick up a real app icon.
 */
object IcoWriter {

    fun write(file: File, images: List<BufferedImage>) {
        require(images.isNotEmpty()) { "ICO needs at least one image" }
        val pngs = images.map { img ->
            val baos = ByteArrayOutputStream()
            check(ImageIO.write(img, "png", baos)) { "ImageIO failed to encode PNG" }
            baos.toByteArray()
        }
        val count = images.size
        val headerSize = 6 + 16 * count
        val total = headerSize + pngs.sumOf { it.size }
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0) // reserved
        buf.putShort(1) // type = icon
        buf.putShort(count.toShort())
        var offset = headerSize
        for (i in images.indices) {
            val img = images[i]
            buf.put(dimensionByte(img.width))
            buf.put(dimensionByte(img.height))
            buf.put(0) // color count (true color)
            buf.put(0) // reserved
            buf.putShort(1) // planes
            buf.putShort(32) // bit count
            buf.putInt(pngs[i].size)
            buf.putInt(offset)
            offset += pngs[i].size
        }
        for (png in pngs) buf.put(png)
        file.parentFile?.mkdirs()
        file.writeBytes(buf.array())
    }

    /** ICO directory stores 256 as 0. */
    private fun dimensionByte(px: Int): Byte = if (px >= 256) 0 else px.toByte()
}
