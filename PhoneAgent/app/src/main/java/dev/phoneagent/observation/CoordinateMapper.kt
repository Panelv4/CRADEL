package dev.phoneagent.observation

/**
 * Maps coordinates in the downscaled screenshot back to real screen pixels.
 *
 * Why this exists as its own pure class: a vision model returns `tap` coordinates in the image
 * space it was shown. Getting the scale wrong taps the wrong thing on the user's phone, which is
 * the single most damaging bug this app could have. So the arithmetic is isolated and tested
 * against the real aspect ratios we see on phones.
 */
data class CoordinateMapper(
    val imageWidth: Int,
    val imageHeight: Int,
    val screenWidth: Int,
    val screenHeight: Int
) {
    init {
        require(imageWidth > 0 && imageHeight > 0) { "image size must be positive" }
        require(screenWidth > 0 && screenHeight > 0) { "screen size must be positive" }
    }

    val scaleX: Float get() = screenWidth.toFloat() / imageWidth
    val scaleY: Float get() = screenHeight.toFloat() / imageHeight

    /** True when the screenshot preserves the screen aspect ratio (the expected case). */
    val isUniform: Boolean
        get() = kotlin.math.abs(scaleX - scaleY) < 0.01f

    /** Image point -> screen point, clamped into the screen. */
    fun toScreen(x: Int, y: Int): Pair<Int, Int> {
        val sx = (x * scaleX).toInt().coerceIn(0, screenWidth - 1)
        val sy = (y * scaleY).toInt().coerceIn(0, screenHeight - 1)
        return sx to sy
    }

    /** Screen rect -> image rect, used to place set-of-marks labels. */
    fun toImage(rect: Rect2): Rect2 = Rect2(
        left = (rect.left / scaleX).toInt(),
        top = (rect.top / scaleY).toInt(),
        right = (rect.right / scaleX).toInt(),
        bottom = (rect.bottom / scaleY).toInt()
    )

    fun describe(): String =
        "image ${imageWidth}x$imageHeight -> screen ${screenWidth}x$screenHeight " +
            "(x${"%.2f".format(scaleX)}, x${"%.2f".format(scaleY)})"

    companion object {
        /**
         * Computes the size a screenshot should be scaled to so its longest edge is [maxDimension],
         * never upscaling and never returning a zero dimension.
         */
        fun targetSize(width: Int, height: Int, maxDimension: Int): Pair<Int, Int> {
            if (width <= 0 || height <= 0) return 1 to 1
            val longest = maxOf(width, height)
            if (longest <= maxDimension) return width to height
            val ratio = maxDimension.toFloat() / longest
            val w = (width * ratio).toInt().coerceAtLeast(1)
            val h = (height * ratio).toInt().coerceAtLeast(1)
            return w to h
        }
    }
}
