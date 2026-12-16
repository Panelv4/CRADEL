package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals

class LiveFrameCadenceTest {
    @Test fun `paces fast responses and leaves a gap after slow responses`() {
        assertEquals(3_000L, LiveFrameCadence.nextDelayMs(1_000, 4_000))
        assertEquals(750L, LiveFrameCadence.nextDelayMs(10_000, 4_000))
    }
    @Test fun `bounds user supplied period`() {
        assertEquals(2_000L, LiveFrameCadence.nextDelayMs(0, 1))
        assertEquals(15_000L, LiveFrameCadence.nextDelayMs(0, 100_000))
    }
}
