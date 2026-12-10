package dev.phoneagent.desktop.gui

import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.agent.RunSnapshot
import dev.phoneagent.agent.RunStatus
import dev.phoneagent.policy.RiskClass
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OrbStateTest {

    @Test
    fun `idle phase is IDLE`() {
        assertEquals(OrbState.IDLE, orbStateOf(GuiPhase.Idle, null, null))
    }

    @Test
    fun `live approval always wins`() {
        val prompt = ApprovalPrompt(RiskClass.SENSITIVE, "confirm", "tap")
        assertEquals(
            OrbState.AWAITING_APPROVAL,
            orbStateOf(GuiPhase.Running("t"), RunSnapshot(status = RunStatus.ACTING), prompt),
        )
        assertEquals(
            OrbState.AWAITING_APPROVAL,
            orbStateOf(GuiPhase.Idle, null, prompt),
        )
    }

    @Test
    fun `running statuses map to thinking working paused error`() {
        fun running(status: RunStatus) =
            orbStateOf(GuiPhase.Running("t"), RunSnapshot(status = status), null)
        assertEquals(OrbState.THINKING, running(RunStatus.AWAITING_MODEL))
        assertEquals(OrbState.WORKING, running(RunStatus.ACTING))
        assertEquals(OrbState.WORKING, running(RunStatus.RUNNING))
        assertEquals(OrbState.WORKING, running(RunStatus.RECOVERING))
        assertEquals(OrbState.PAUSED, running(RunStatus.PAUSED))
        assertEquals(OrbState.PAUSED, running(RunStatus.AWAITING_INPUT))
        assertEquals(OrbState.ERROR, running(RunStatus.FAILED))
        assertEquals(OrbState.COMPLETED, running(RunStatus.DONE))
    }

    @Test
    fun `finished outcomes map to completed error paused`() {
        fun finished(outcome: RunOutcome) =
            orbStateOf(GuiPhase.Finished(outcome, 0, null, "r"), null, null)
        assertEquals(OrbState.COMPLETED, finished(RunOutcome.Success("ok")))
        assertEquals(OrbState.ERROR, finished(RunOutcome.Failed("no")))
        assertEquals(OrbState.ERROR, finished(RunOutcome.TimedOut("late")))
        assertEquals(OrbState.PAUSED, finished(RunOutcome.StoppedByUser))
        assertEquals(OrbState.PAUSED, finished(RunOutcome.NeedsInput("?")))
        assertEquals(OrbState.ERROR, orbStateOf(GuiPhase.Failed("boom"), null, null))
    }

    @Test
    fun `orb paints offscreen for every state without a frame`() {
        val panel = OrbPanel()
        for (state in OrbState.entries) {
            panel.state = state
            panel.reducedMotion = true
            val image = BufferedImage(96, 96, BufferedImage.TYPE_INT_ARGB)
            panel.renderTo(image)
            var painted = false
            for (x in 0 until 96) {
                for (y in 0 until 96) {
                    if (image.getRGB(x, y) != 0) {
                        painted = true
                        break
                    }
                }
                if (painted) break
            }
            assertTrue(painted, "orb state $state produced an empty image")
        }
    }

    @Test
    fun `reduced motion does not require a display`() {
        val panel = OrbPanel()
        panel.reducedMotion = true
        panel.state = OrbState.WORKING
        assertFalse(panel.isDisplayable)
    }
}
