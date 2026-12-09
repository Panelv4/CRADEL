package dev.phoneagent.desktop

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.agent.ScreenObserver

/**
 * The desktop observation/execution seam. Phase B ships [StubSurface]; Phase C
 * adds the real browser surface (`surface.cdp.CdpSurface`). The loop only ever
 * sees [ScreenObserver]; the guarded runner only sees the execute lambda plus
 * the latest observation — exactly how Android wires its accessibility surface.
 */
interface DesktopSurface : ScreenObserver {
    /** Latest observation (null before the first successful read). */
    val lastObservation: Observation?

    /** Executes one action against the platform; returns a human-readable line. */
    suspend fun execute(action: Action): String
}
