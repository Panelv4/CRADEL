package dev.phoneagent.hands

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CI unit tests for the miniature-hands engine: real-coordinate fidelity, per-action
 * choreography, keystroke synchronization, screen scaling, and the core honesty
 * invariants —
 *  (a) no performed action event => no plan => nothing is ever visible;
 *  (b) the pressing fingertip lands exactly on the real action coordinate;
 *  (c) the swiping finger travels exactly between the real gesture endpoints;
 *  (d) the bus never throws and never replays old actions to new listeners.
 */
class HandsCoreTest {

    // ---------------------------------------------------------------- geometry / events

    @Test
    fun `screen rect center and emptiness`() {
        val r = ScreenRect(100, 200, 300, 400)
        assertEquals(200, r.centerX)
        assertEquals(300, r.centerY)
        assertFalse(r.isEmpty)
        assertTrue(ScreenRect(5, 5, 5, 9).isEmpty)
        assertTrue(ScreenRect(9, 5, 5, 9).isEmpty)
    }

    @Test
    fun `tap event uses the real element bounds center when bounds exist`() {
        val bounds = ScreenRect(40, 80, 200, 160)
        val e = HandEvents.tapAt(0, 0, bounds)
        assertEquals(120, e.x)
        assertEquals(120, e.y)
        assertEquals(bounds, e.bounds)
        assertEquals(HandActionKind.TAP, e.kind)
    }

    @Test
    fun `tap event keeps the real raw coordinate without bounds`() {
        val e = HandEvents.tapAt(321, 654)
        assertEquals(321, e.x)
        assertEquals(654, e.y)
        assertEquals(null, e.bounds)
    }

    @Test
    fun `swipe event carries the exact real gesture endpoints`() {
        val e = HandEvents.swipeGesture(10, 20, 300, 40)
        assertEquals(10, e.x); assertEquals(20, e.y)
        assertEquals(300, e.endX); assertEquals(40, e.endY)
    }

    @Test
    fun `scroll event coerces the real repeat count to at least one`() {
        assertEquals(1, HandEvents.scrollGesture(1, 2, 3, 4, 0).amount)
        assertEquals(3, HandEvents.scrollGesture(1, 2, 3, 4, 3).amount)
    }

    @Test
    fun `typing event carries the real character count and the field's real lower edge`() {
        val bounds = ScreenRect(0, 900, 1080, 1000)
        val e = HandEvents.typedText(bounds, 12)
        assertEquals(12, e.charCount)
        assertEquals(540, e.x)
        assertEquals(1000, e.y)
    }

    // ---------------------------------------------------------------- choreography

    @Test
    fun `every user-visible action kind has its own distinct animation plan`() {
        // The spec lists these behaviours, and each has its own unique phase signature.
        val distinctKinds = listOf(
            HandActionKind.APP_OPEN,
            HandActionKind.TAP,
            HandActionKind.TYPE,
            HandActionKind.SELECT,
            HandActionKind.COPY_TRANSFER,
            HandActionKind.IDLE,
            HandActionKind.COMPLETE,
        )
        val signatures = distinctKinds.map { kind ->
            HandChoreography.planFor(HandActionEvent(kind = kind))
                .phases.joinToString("|") { it.name }
        }
        assertEquals(
            "each performed action kind must have its own animation",
            signatures.size,
            signatures.toSet().size,
        )
    }

    @Test
    fun `swipe scroll and navigate share the glide family but keep their own timing`() {
        // A raw swipe and a scroll ARE swipes by design (the real screen really swipes);
        // they differ in duration rules: swipe follows the real gesture distance, scroll
        // follows the real repeat count, navigation uses a fixed edge-swipe rhythm.
        val longSwipe = HandChoreography.planFor(HandEvents.swipeGesture(0, 0, 0, 800))
        val navigate = HandChoreography.planFor(HandEvents.navigation(1074, 1200, 700, 1200))
        assertNotEquals(
            longSwipe.phaseDurationMs(HandChoreography.GLIDE),
            navigate.phaseDurationMs(HandChoreography.GLIDE),
        )
    }

    @Test
    fun `app open plan emerges grips presses and releases`() {
        val plan = HandChoreography.planFor(HandEvents.appOpen(ScreenRect(100, 200, 200, 300), "x"))
        val names = plan.phases.map { it.name }
        assertTrue(names.indexOf(HandChoreography.EMERGE) < names.indexOf(HandChoreography.GRIP))
        assertTrue(names.indexOf(HandChoreography.GRIP) < names.indexOf(HandChoreography.PRESS))
        assertTrue(names.indexOf(HandChoreography.PRESS) < names.indexOf(HandChoreography.RELEASE))
        assertEquals(2, plan.handCount)
    }

    @Test
    fun `tap plan presses and lift follows the press`() {
        val plan = HandChoreography.planFor(HandEvents.tapAt(5, 5))
        assertTrue(plan.phases.any { it.name == HandChoreography.PRESS })
        assertTrue(plan.phaseStartMs(HandChoreography.LIFT)!! > plan.phaseStartMs(HandChoreography.PRESS)!!)
        assertEquals(1, plan.handCount)
    }

    @Test
    fun `typing duration is synchronized with the actual characters typed`() {
        assertEquals(HandChoreography.KEYSTROKE_MS, HandChoreography.typingDurationMs(1))
        assertEquals(10 * HandChoreography.KEYSTROKE_MS, HandChoreography.typingDurationMs(10))
        // Bounded: a huge paste never animates for half a minute.
        assertEquals(HandChoreography.MAX_TYPE_MS, HandChoreography.typingDurationMs(10_000))
    }

    @Test
    fun `typing keystroke index alternates once per real character`() {
        val event = HandEvents.typedText(ScreenRect(0, 0, 100, 50), 4)
        assertEquals(4, HandChoreography.keystrokeCount(event))
        assertEquals(0, HandChoreography.keystrokeIndexAt(event, 0))
        assertEquals(0, HandChoreography.keystrokeIndexAt(event, 30))
        assertEquals(1, HandChoreography.keystrokeIndexAt(event, HandChoreography.KEYSTROKE_MS))
        assertEquals(3, HandChoreography.keystrokeIndexAt(event, 3 * HandChoreography.KEYSTROKE_MS))
        assertEquals(-1, HandChoreography.keystrokeIndexAt(event, 4 * HandChoreography.KEYSTROKE_MS))
        assertEquals(-1, HandChoreography.keystrokeIndexAt(event, -5))
    }

    @Test
    fun `scroll glide lasts one real drag per real repeat`() {
        val one = HandChoreography.planFor(HandEvents.scrollGesture(0, 0, 0, 500, 1))
        val three = HandChoreography.planFor(HandEvents.scrollGesture(0, 0, 0, 500, 3))
        assertEquals(HandChoreography.SCROLL_GLIDE_MS, one.phaseDurationMs(HandChoreography.GLIDE))
        assertEquals(3 * HandChoreography.SCROLL_GLIDE_MS, three.phaseDurationMs(HandChoreography.GLIDE))
    }

    @Test
    fun `copy plan transfers out and back`() {
        val plan = HandChoreography.planFor(HandEvents.copyTransfer(ScreenRect(0, 0, 400, 80)))
        val names = plan.phases.map { it.name }
        assertTrue(names.indexOf(HandChoreography.TRANSFER_OUT) < names.indexOf(HandChoreography.TRANSFER_BACK))
        assertEquals(2, plan.handCount)
    }

    @Test
    fun `idle plan has zero hands and completion retracts`() {
        assertEquals(0, HandChoreography.planFor(HandEvents.idle()).handCount)
        val complete = HandChoreography.planFor(HandEvents.complete())
        assertTrue(complete.phases.any { it.name == HandChoreography.RETRACT })
    }

    // ---------------------------------------------------------------- pose engine invariants

    @Test
    fun `no event means no hands - nothing can ever be simulated`() {
        val frame = HandPoseEngine.frameAt(null, null, 50, 1080, 2400, 2.75f)
        assertFalse(frame.visible)
        assertEquals(0f, frame.alpha, 0f)
    }

    @Test
    fun `idle events never render anything`() {
        val idle = HandEvents.idle()
        val plan = HandChoreography.planFor(idle)
        assertFalse(HandPoseEngine.frameAt(idle, plan, 0, 1080, 2400, 2.75f).visible)
        assertFalse(HandPoseEngine.frameAt(idle, plan, 1, 1080, 2400, 2.75f).visible)
    }

    @Test
    fun `hands disappear the moment their gesture is over`() {
        val event = HandEvents.tapAt(500, 900)
        val plan = HandChoreography.planFor(event)
        assertFalse(HandPoseEngine.frameAt(event, plan, plan.totalMs, 1080, 2400, 2.75f).visible)
        assertFalse(HandPoseEngine.frameAt(event, plan, plan.totalMs + 500, 1080, 2400, 2.75f).visible)
    }

    @Test
    fun `an unlaid-out overlay renders nothing`() {
        val event = HandEvents.tapAt(500, 900)
        val plan = HandChoreography.planFor(event)
        assertFalse(HandPoseEngine.frameAt(event, plan, 150, 0, 0, 2.75f).visible)
    }

    @Test
    fun `pressing fingertip lands exactly on the real tap coordinate`() {
        val event = HandEvents.tapAt(321, 654)
        val plan = HandChoreography.planFor(event)
        val pressAt = plan.phaseStartMs(HandChoreography.PRESS)!!
        val frame = HandPoseEngine.frameAt(event, plan, pressAt + 55, 1080, 2400, 2.75f)
        assertTrue(frame.visible)
        val pose = frame.right!!
        assertEquals(1f, pose.press, 0f)
        assertEquals(321f, HandPoseEngine.fingertipX(pose), 0.01f)
        assertEquals(654f, HandPoseEngine.fingertipY(pose), 0.01f)
    }

    @Test
    fun `tap coordinate fidelity holds on any screen size`() {
        val event = HandEvents.tapAt(77, 88)
        val plan = HandChoreography.planFor(event)
        val pressAt = plan.phaseStartMs(HandChoreography.PRESS)!!
        listOf(720 to 1280, 1080 to 2400, 1440 to 3200).forEach { (w, h) ->
            val frame = HandPoseEngine.frameAt(event, plan, pressAt + 55, w, h, 2f)
            val pose = frame.right!!
            assertEquals("x on ${w}x$h", 77f, HandPoseEngine.fingertipX(pose), 0.01f)
            assertEquals("y on ${w}x$h", 88f, HandPoseEngine.fingertipY(pose), 0.01f)
        }
    }

    @Test
    fun `swiping finger travels exactly along the real gesture`() {
        val event = HandEvents.swipeGesture(200, 1500, 800, 900)
        val plan = HandChoreography.planFor(event)
        val glideAt = plan.phaseStartMs(HandChoreography.GLIDE)!!
        val glideTotal = plan.phaseDurationMs(HandChoreography.GLIDE)

        // Mid-glide: fingertip on the straight line between the real endpoints.
        val mid = HandPoseEngine.frameAt(event, plan, glideAt + glideTotal / 2, 1080, 2400, 2.75f)
        val midPose = mid.right!!
        val fx = HandPoseEngine.fingertipX(midPose)
        val fy = HandPoseEngine.fingertipY(midPose)
        assertTrue("x strictly between endpoints: $fx", fx in 200f..800f)
        assertTrue("y strictly between endpoints: $fy", fy in 900f..1500f)
        // Collinearity: the point sits on the real segment (cross product ~ 0).
        val cross = (fx - 200f) * (900f - 1500f) - (fy - 1500f) * (800f - 200f)
        assertEquals("fingertip must stay on the real gesture line", 0f, cross, 1.5f)

        // End of glide: fingertip arrives at the real endpoint.
        val end = HandPoseEngine.frameAt(event, plan, glideAt + glideTotal - 1, 1080, 2400, 2.75f)
        val endPose = end.right!!
        assertEquals(800f, HandPoseEngine.fingertipX(endPose), 6f)
        assertEquals(900f, HandPoseEngine.fingertipY(endPose), 6f)
    }

    @Test
    fun `hand size is miniature and scales with display density and element size`() {
        // Without bounds the miniature hand is a fixed dp size: linear in density.
        val atOne = HandPoseEngine.handSizePx(1f, null)
        val atTwo = HandPoseEngine.handSizePx(2f, null)
        assertEquals("size scales with density", atOne * 2f, atTwo, 0.01f)

        // With bounds it is relative to the real element, clamped around the base size.
        val bounds = ScreenRect(0, 1000, 400, 1120) // 120px-tall element
        val relative = HandPoseEngine.handSizePx(1f, bounds)
        val base1 = HandPoseEngine.BASE_HAND_DP
        assertTrue("clamped around base: $relative", relative in (base1 * 0.6f - 0.01f)..(base1 * 1.3f + 0.01f))

        // A larger real element gets a larger (still miniature) hand than a tiny one.
        val small = HandPoseEngine.handSizePx(2f, ScreenRect(0, 0, 200, 80))
        val large = HandPoseEngine.handSizePx(2f, ScreenRect(0, 0, 200, 200))
        assertTrue("adaptive to the element: $small vs $large", large > small)

        // Clamped: never oversized, never cursor-sized.
        val huge = HandPoseEngine.handSizePx(2f, ScreenRect(0, 0, 500, 2000))
        val base = HandPoseEngine.BASE_HAND_DP * 2f
        assertTrue("never oversized: $huge vs base $base", huge <= base * 1.3f + 0.01f)
        val tiny = HandPoseEngine.handSizePx(2f, ScreenRect(0, 0, 10, 10))
        assertTrue("never cursor-sized: $tiny vs base $base", tiny >= base * 0.6f - 0.01f)
    }

    @Test
    fun `app open hands grip the real icon's upper edge symmetrically`() {
        val icon = ScreenRect(400, 1200, 600, 1400)
        val event = HandEvents.appOpen(icon, "com.example.app")
        val plan = HandChoreography.planFor(event)
        val gripAt = plan.phaseStartMs(HandChoreography.GRIP)!!
        val frame = HandPoseEngine.frameAt(event, plan, gripAt + 100, 1080, 2400, 2.75f)
        assertTrue(frame.visible)
        val left = frame.left!!
        val right = frame.right!!
        assertTrue("left hand renders mirrored", left.mirrored)
        assertFalse("right hand is not mirrored", right.mirrored)
        // Symmetric around the real icon's centre; fingers grip near its real top edge.
        val center = icon.centerX.toFloat()
        assertEquals(center - left.wristX, right.wristX - center, 0.01f)
        assertTrue(left.wristY >= icon.top)
    }

    @Test
    fun `typing hands alternate over the real field`() {
        val field = ScreenRect(100, 1000, 900, 1100)
        val event = HandEvents.typedText(field, 6)
        val plan = HandChoreography.planFor(event)
        val typeAt = plan.phaseStartMs(HandChoreography.TYPE_RUN)!!

        val first = HandPoseEngine.frameAt(event, plan, typeAt + 5, 1080, 2400, 2.75f)
        assertEquals("first keystroke presses the left hand", 1f, first.left!!.press, 0f)
        assertEquals(0f, first.right!!.press, 0f)

        val second = HandPoseEngine.frameAt(event, plan, typeAt + HandChoreography.KEYSTROKE_MS + 5, 1080, 2400, 2.75f)
        assertEquals("second keystroke presses the right hand", 1f, second.right!!.press, 0f)
        assertEquals(0f, second.left!!.press, 0f)

        // Hands sit around the real field's centre, below its real lower edge.
        assertTrue(first.left!!.wristX < field.centerX)
        assertTrue(first.right!!.wristX > field.centerX)
        assertTrue(first.left!!.wristY > field.bottom)
    }

    @Test
    fun `completion retracts the hands downward`() {
        val event = HandEvents.complete()
        val plan = HandChoreography.planFor(event)
        val early = HandPoseEngine.frameAt(event, plan, 60, 1080, 2400, 2.75f)
        val late = HandPoseEngine.frameAt(event, plan, 250, 1080, 2400, 2.75f)
        assertTrue(early.visible)
        assertTrue(
            "hands retract downward",
            late.left!!.wristY > early.left!!.wristY,
        )
    }

    @Test
    fun `unknown bounds never place hands at the meaningless origin`() {
        val event = HandEvents.appOpen(null, "com.example.app")
        val plan = HandChoreography.planFor(event)
        val frame = HandPoseEngine.frameAt(event, plan, 200, 1080, 2400, 2.75f)
        assertTrue(frame.visible)
        assertTrue("hand must not sit at the meaningless origin", kotlin.math.abs(frame.right!!.wristX) > 1f)
        assertTrue(frame.right!!.wristY > 100f)
    }

    // ---------------------------------------------------------------- bus

    private val received = mutableListOf<HandActionEvent>()
    private val listener: (HandActionEvent) -> Unit = { received.add(it) }

    @After
    fun detach() {
        HandsBus.removeListener(listener)
        received.clear()
    }

    @Test
    fun `bus delivers real events in emission order`() {
        HandsBus.addListener(listener)
        val a = HandEvents.tapAt(1, 2)
        val b = HandEvents.swipeGesture(3, 4, 5, 6)
        HandsBus.emit(a)
        HandsBus.emit(b)
        assertEquals(listOf(a, b), received)
    }

    @Test
    fun `bus emit never throws even with a broken listener`() {
        val broken: (HandActionEvent) -> Unit = { error("listener exploded") }
        HandsBus.addListener(broken)
        HandsBus.addListener(listener)
        HandsBus.emit(HandEvents.tapAt(9, 9)) // must not throw
        assertEquals(1, received.size)
        HandsBus.removeListener(broken)
    }

    @Test
    fun `bus never replays old actions to a new listener`() {
        HandsBus.emit(HandEvents.tapAt(7, 7)) // emitted before anyone listens
        HandsBus.addListener(listener)
        assertTrue("no replay — hands cannot animate the past", received.isEmpty())
        HandsBus.emit(HandEvents.tapAt(8, 8))
        assertEquals(1, received.size)
        assertEquals(8, received[0].x)
    }
}
