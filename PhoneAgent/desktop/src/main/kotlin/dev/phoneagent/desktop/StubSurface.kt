package dev.phoneagent.desktop

import dev.phoneagent.agent.Observation
import dev.phoneagent.actions.Action

/**
 * Honest stub. The loop observes a static marker tree whose hash changes on
 * every read (so verification never false-fires), and every action is recorded
 * — never executed. Real PC control is [dev.phoneagent.desktop.surface.uia.UiaSurface]
 * (Windows UI Automation, tree-first) or CDP for Chromium. This stub exists so
 * the brain loop can boot end-to-end on a plain JVM / CI runner.
 */
class StubSurface : DesktopSurface {

    @Volatile
    override var lastObservation: Observation? = null
        private set

    /** Every action the loop tried to execute, in order — asserted by tests. */
    val executed = mutableListOf<String>()

    private var reads = 0

    override suspend fun observe(): Observation {
        reads += 1
        // nodeCount must be > 0: Observation.isEmpty (= nodeCount == 0) makes the
        // loop fail fast with "no readable content" — the stub reports one node.
        val obs = Observation(
            packageName = "dev.phoneagent.desktop",
            activityName = "StubSurface",
            treeText = TREE,
            hash = "stub-$reads",
            nodeCount = 1,
            truncated = false,
        )
        lastObservation = obs
        return obs
    }

    override suspend fun execute(action: Action): String {
        val line = "recorded by stub surface (use --surface uia on Windows, or cdp for Chromium): ${action.name}"
        synchronized(executed) { executed += line }
        println("  [stub] $line")
        return line
    }

    companion object {
        /** Same node grammar the accessibility tree uses, so prompts parse it. */
        const val TREE =
            "n0 Button \"stub control (no OS surface in Phase B; CDP lands in Phase C)\" " +
                "#stub [10,10][300,90] tap"
    }
}
