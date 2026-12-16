package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VisualRoutingTest {
    @Test fun `general visual requests are routed without naming specific games`() {
        assertEquals(VisualRouting.Mode.CANVAS, VisualRouting.match("CRADEL draw an elephant"))
        assertEquals(VisualRouting.Mode.CAMERA, VisualRouting.match("play tick tak toe with me"))
        assertEquals(VisualRouting.Mode.CAMERA, VisualRouting.match("play chess with me"))
        assertEquals(VisualRouting.Mode.CAMERA, VisualRouting.match("open live camera"))
    }
    @Test fun `advice and media stay outside visual workspace`() {
        assertNull(VisualRouting.match("how do I draw an elephant"))
        assertNull(VisualRouting.match("play music on Spotify"))
        assertNull(VisualRouting.match("draw money from my bank"))
        assertEquals(VisualRouting.Mode.AMBIGUOUS, VisualRouting.match("play a melody"))
        assertEquals(VisualRouting.Mode.AMBIGUOUS, VisualRouting.match("play tic tac toe"))
    }
}
