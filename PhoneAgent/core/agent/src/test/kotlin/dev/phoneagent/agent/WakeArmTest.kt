package dev.phoneagent.agent

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WakeArmTest {

    @AfterTest
    fun tearDown() {
        WakeArm.disarm()
    }

    @Test
    fun `bare cradel arms then the next line is the task`() {
        val t0 = 1_000_000L
        assertEquals(WakeArm.Decision.Listening, WakeArm.decide("CRADEL", t0))
        val next = WakeArm.decide("set an alarm for 4:00 PM", t0 + 2_000)
        assertTrue(next is WakeArm.Decision.StartTask)
        assertEquals("set an alarm for 4:00 PM", (next as WakeArm.Decision.StartTask).task)
    }

    @Test
    fun `armed window expires`() {
        val t0 = 1_000_000L
        WakeArm.decide("hey cradle", t0)
        assertEquals(
            WakeArm.Decision.Pass,
            WakeArm.decide("what's the weather", t0 + WakeArm.WINDOW_MS + 1),
        )
    }

    @Test
    fun `alarm command starts without saying cradel`() {
        val d = WakeArm.decide("Set an alarm for 4:00 PM")
        assertTrue(d is WakeArm.Decision.StartTask)
    }

    @Test
    fun `open app starts without saying cradel`() {
        val d = WakeArm.decide("Open Settings")
        assertTrue(d is WakeArm.Decision.StartTask)
        assertEquals("Open Settings", (d as WakeArm.Decision.StartTask).task)
    }

    @Test
    fun `message with recipient starts without cradel`() {
        val d = WakeArm.decide("message Shreya I'm running late")
        assertTrue(d is WakeArm.Decision.StartTask)
    }

    @Test
    fun `chit chat does not start a task`() {
        assertEquals(WakeArm.Decision.Pass, WakeArm.decide("what's the weather"))
        assertEquals(WakeArm.Decision.Pass, WakeArm.decide("hey, how's your day going?"))
        assertNull(SpokenTask.direct("how would I set an alarm"))
    }

    @Test
    fun `mic tap arms then a command is the task`() {
        val t0 = 2_000_000L
        WakeArm.arm(t0)
        val d = WakeArm.decide("turn on wifi", t0 + 500)
        assertTrue(d is WakeArm.Decision.StartTask)
        assertEquals("turn on wifi", (d as WakeArm.Decision.StartTask).task)
    }

    @Test
    fun `mic tap then a greeting stays chat`() {
        val t0 = 2_000_000L
        WakeArm.arm(t0)
        assertEquals(WakeArm.Decision.Pass, WakeArm.decide("how's your day going?", t0 + 500))
    }
}
