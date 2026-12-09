package dev.phoneagent.desktop

import dev.phoneagent.agent.Observation
import dev.phoneagent.agent.ScreenObserver
import dev.phoneagent.actions.Action

/**
 * Phase B screen surface: honest stub. The loop observes a static marker tree
 * whose hash changes on every read (so verification never false-fires), and
 * every action is recorded — never executed. Real PC control arrives in
 * Phase C as a Chrome DevTools Protocol surface; this stub exists so the brain
 * loop can boot end-to-end on a plain JVM today.
 */
class StubSurface : ScreenObserver {

    @Volatile
    var lastObservation: Observation? = null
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

    fun execute(action: Action): String {
        val line = "recorded by stub surface (no OS control in Phase B; CDP lands in Phase C): ${action.name}"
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
