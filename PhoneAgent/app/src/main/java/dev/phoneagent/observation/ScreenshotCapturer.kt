package dev.phoneagent.observation

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.util.Base64
import android.view.Display
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Captures a screenshot through the accessibility service (API 30+), downscales it, optionally
 * draws set-of-marks numbers, and encodes JPEG for a vision model.
 *
 * Honest limits, surfaced as typed failures rather than blank images:
 *  - FLAG_SECURE windows: `takeScreenshot` fails with ERROR_TAKE_SCREENSHOT_SECURE_WINDOW, or
 *    returns an all-black bitmap on some OEMs. Both are detected and reported.
 *  - Some realme/ColorOS builds rate-limit screenshots; the failure is reported, not retried in
 *    a tight loop.
 */
class ScreenshotCapturer(private val service: AccessibilityService) {

    data class Shot(
        val jpegBytes: ByteArray,
        val imageWidth: Int,
        val imageHeight: Int,
        val screenWidth: Int,
        val screenHeight: Int,
        val marks: List<SetOfMarks.Mark>,
        val base64: String,
        /** Wall time of the system screenshot grab (ms). */
        val grabMs: Long = 0,
        /** Wall time of scale + marks + JPEG + base64 (ms). */
        val encodeMs: Long = 0
    ) {
        val mapper: CoordinateMapper
            get() = CoordinateMapper(imageWidth, imageHeight, screenWidth, screenHeight)
    }

    sealed interface Result {
        data class Ok(val shot: Shot) : Result
        data class Failed(val reason: String, val secure: Boolean = false) : Result
    }

    suspend fun capture(
        maxDimension: Int = 768,
        marks: List<UiTreeFormatter.FlatNode> = emptyList(),
        drawMarks: Boolean = true,
        jpegQuality: Int = 70
    ): Result {
        val grabStartedAt = System.nanoTime()
        val bitmap = grab() ?: return Result.Failed(
            "Screenshot failed: the system refused the request. This happens on secure " +
                "(FLAG_SECURE) screens, the lock screen, or when another app is capturing.",
            secure = true
        )

        val grabMs = (System.nanoTime() - grabStartedAt) / 1_000_000
        val screenWidth = bitmap.width
        val screenHeight = bitmap.height

        // An all-black frame is how several OEMs report a secure window rather than an error.
        if (isBlank(bitmap)) {
            bitmap.recycle()
            return Result.Failed(
                "Screenshot came back black, which means the window is protected " +
                    "(FLAG_SECURE) or the screen is off. Handing control back to you.",
                secure = true
            )
        }

        return withContext(Dispatchers.Default) {
            val encodeStartedAt = System.nanoTime()
            try {
                val (targetW, targetH) = CoordinateMapper.targetSize(
                    screenWidth, screenHeight, maxDimension
                )
                val scaled = if (targetW == screenWidth && targetH == screenHeight) {
                    bitmap
                } else {
                    Bitmap.createScaledBitmap(bitmap, targetW, targetH, true).also {
                        if (it !== bitmap) bitmap.recycle()
                    }
                }

                val mapper = CoordinateMapper(targetW, targetH, screenWidth, screenHeight)
                val builtMarks = if (drawMarks && marks.isNotEmpty()) {
                    SetOfMarks.build(marks, mapper)
                } else {
                    emptyList()
                }

                val output = if (builtMarks.isEmpty()) {
                    scaled
                } else {
                    drawMarksOn(scaled, builtMarks).also { if (it !== scaled) scaled.recycle() }
                }

                val bytes = ByteArrayOutputStream().use { stream ->
                    output.compress(Bitmap.CompressFormat.JPEG, jpegQuality, stream)
                    stream.toByteArray()
                }
                val width = output.width
                val height = output.height
                output.recycle()

                Result.Ok(
                    Shot(
                        jpegBytes = bytes,
                        imageWidth = width,
                        imageHeight = height,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight,
                        marks = builtMarks,
                        base64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
                        grabMs = grabMs,
                        encodeMs = (System.nanoTime() - encodeStartedAt) / 1_000_000
                    )
                )
            } catch (e: Exception) {
                Result.Failed("Screenshot processing failed: ${e.message}")
            } catch (oom: OutOfMemoryError) {
                // A full-resolution screenshot is ~25 MB decoded; downscaling early matters.
                Result.Failed("Not enough memory to process the screenshot; reduce image quality.")
            }
        }
    }

    private suspend fun grab(): Bitmap? = suspendCancellableCoroutine { cont ->
        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                val bitmap = runCatching {
                    Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, null)?.copy(
                        Bitmap.Config.ARGB_8888, false
                    )
                }.getOrNull()
                runCatching { screenshot.hardwareBuffer.close() }
                if (cont.isActive) cont.resume(bitmap)
            }

            override fun onFailure(errorCode: Int) {
                if (cont.isActive) cont.resume(null)
            }
        }

        val accepted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback)
                true
            } else {
                false
            }
        }.getOrDefault(false)

        if (!accepted && cont.isActive) cont.resume(null)
        cont.invokeOnCancellation { }
    }

    /** True when the frame is effectively a single colour (secure windows look like this). */
    private fun isBlank(bitmap: Bitmap): Boolean {
        val step = maxOf(1, bitmap.width / 24)
        var dark = 0
        var samples = 0
        for (y in 0 until bitmap.height step maxOf(1, bitmap.height / 24)) {
            for (x in 0 until bitmap.width step step) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.red(pixel) < 12 && Color.green(pixel) < 12 && Color.blue(pixel) < 12) {
                    dark += 1
                }
                samples += 1
            }
        }
        return samples > 0 && dark.toFloat() / samples > 0.995f
    }

    private fun drawMarksOn(bitmap: Bitmap, marks: List<SetOfMarks.Mark>): Bitmap {
        val mutable = if (bitmap.isMutable) bitmap else {
            bitmap.copy(Bitmap.Config.ARGB_8888, true).also { bitmap.recycle() }
        }
        val canvas = Canvas(mutable)
        val fill = Paint().apply {
            color = Color.parseColor("#E6DC2626")
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        val stroke = Paint().apply {
            color = Color.parseColor("#B3FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 2f
            isAntiAlias = true
        }
        val text = Paint().apply {
            color = Color.WHITE
            textSize = maxOf(14f, mutable.width / 60f)
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        for (mark in marks) {
            val r = Rect(
                mark.bounds.left.coerceIn(0, mutable.width - 1),
                mark.bounds.top.coerceIn(0, mutable.height - 1),
                mark.bounds.right.coerceIn(0, mutable.width - 1),
                mark.bounds.bottom.coerceIn(0, mutable.height - 1)
            )
            if (r.width() > 4 && r.height() > 4) {
                canvas.drawRect(r, stroke)
            }
            val radius = text.textSize * 0.85f
            val cx = mark.labelAt.left.toFloat().coerceIn(radius, mutable.width - radius)
            val cy = mark.labelAt.top.toFloat().coerceIn(radius, mutable.height - radius)
            canvas.drawCircle(cx, cy, radius, fill)
            val baseline = cy - (text.descent() + text.ascent()) / 2f
            canvas.drawText(mark.index.toString(), cx, baseline, text)
        }
        return mutable
    }
}
