package dev.phoneagent.desktop

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.agent.ScreenObserver

/**
 * The desktop observation/execution seam. [StubSurface] is the CI fallback;
 * `surface.cdp.CdpSurface` drives Chromium; `surface.uia.UiaSurface` drives
 * native Windows apps through UI Automation (tree-first). The loop only ever
 * sees [ScreenObserver]; the guarded runner only sees the execute lambda plus
 * the latest observation — exactly how Android wires its accessibility surface.
 */
interface DesktopSurface : ScreenObserver {
    /** Latest observation (null before the first successful read). */
    val lastObservation: Observation?

    /** Executes one action against the platform; returns a human-readable line. */
    suspend fun execute(action: Action): String

    /** Release OS resources (CDP socket, UIA worker). Default is a no-op. */
    fun close() {}
}
