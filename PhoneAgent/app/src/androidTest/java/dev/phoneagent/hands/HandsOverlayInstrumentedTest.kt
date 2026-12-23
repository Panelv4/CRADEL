package dev.phoneagent.hands

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Miniature hands on REAL Android graphics (emulator/device): the overlay view renders
 * the hands over the real action coordinates and renders nothing when no action was
 * performed. The pure engine is covered by HandsCoreTest; this proves the Canvas layer
 * the JVM tests cannot.
 */
@RunWith(AndroidJUnit4::class)
class HandsOverlayInstrumentedTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun measuredView(w: Int, h: Int): HandOverlayView {
        val view = HandOverlayView(context)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, w, h)
        return view
    }

    private fun renderToBitmap(view: View, w: Int, h: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    private fun Bitmap.opaquePixelsNear(cx: Int, cy: Int, radius: Int): Int {
        var count = 0
        for (x in (cx - radius)..(cx + radius)) {
            for (y in (cy - radius)..(cy + radius)) {
                if (x in 0 until width && y in 0 until height) {
                    if ((getPixel(x, y) ushr 24) != 0) count++
                }
            }
        }
        return count
    }

    @Test
    fun noPerformedAction_rendersAbsolutelyNothing() {
        val view = measuredView(480, 800)
        val bitmap = renderToBitmap(view, 480, 800)
        assertEquals(
            "no action event => no hands drawn, ever",
            0,
            bitmap.opaquePixelsNear(240, 400, 240),
        )
    }

    @Test
    fun realTap_rendersHandsAtTheRealCoordinate() {
        val view = measuredView(480, 800)
        val event = HandEvents.tapAt(240, 400)
        val plan = HandChoreography.planFor(event)
        // Start the gesture slightly in the past so the press phase is on screen now.
        val pressAt = plan.phaseStartMs(HandChoreography.PRESS)!!
        view.play(event, plan, SystemClock.uptimeMillis() - (pressAt + 40))
        val bitmap = renderToBitmap(view, 480, 800)
        assertTrue(
            "the pressing fingertip must paint pixels at the real tap coordinate",
            bitmap.opaquePixelsNear(240, 400, 60) > 0,
        )
    }

    @Test
    fun idleEvent_clearsTheHands() {
        val view = measuredView(480, 800)
        val event = HandEvents.tapAt(240, 400)
        val plan = HandChoreography.planFor(event)
        view.play(event, plan, SystemClock.uptimeMillis() - 150)
        assertTrue(renderToBitmap(view, 480, 800).opaquePixelsNear(240, 400, 60) > 0)
        view.clearHands()
        assertEquals(0, renderToBitmap(view, 480, 800).opaquePixelsNear(240, 400, 240))
    }

    @Test
    fun busRoundTrip_deliversOnRealAndroid() {
        val got = mutableListOf<HandActionEvent>()
        val listener: (HandActionEvent) -> Unit = { got.add(it) }
        HandsBus.addListener(listener)
        try {
            HandsBus.emit(HandEvents.swipeGesture(10, 20, 30, 40))
            assertEquals(1, got.size)
            assertEquals(30, got[0].endX)
        } finally {
            HandsBus.removeListener(listener)
        }
    }
}
