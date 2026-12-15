package dev.phoneagent.distributed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DistributedInferenceEngineTest {

    @Test
    fun `automatic stays local when the tablet already fits`() {
        val mode = DistributedInferenceEngine.selectMode(
            requested = ComputeMode.AUTOMATIC,
            plan = HeterogeneousScheduler.Plan(
                viable = true,
                assignments = emptyList(),
                notes = emptyList(),
                rpcEndpoints = listOf("10.0.0.8:50052"),
            ),
            localFits = true,
        )
        assertEquals(ComputeMode.LOCAL, mode)
    }

    @Test
    fun `distributed request falls back to local when the plan is not viable`() {
        val mode = DistributedInferenceEngine.selectMode(
            requested = ComputeMode.DISTRIBUTED,
            plan = HeterogeneousScheduler.Plan(
                viable = false,
                assignments = emptyList(),
                notes = emptyList(),
                rpcEndpoints = emptyList(),
            ),
            localFits = false,
        )
        assertEquals(ComputeMode.LOCAL, mode)
    }

    @Test
    fun `coordinator command refuses an empty plan`() {
        val dead = HeterogeneousScheduler.Plan(
            viable = false,
            assignments = emptyList(),
            notes = emptyList(),
            rpcEndpoints = emptyList(),
        )
        assertFailsWith<IllegalStateException> {
            DistributedInferenceEngine.coordinatorCommand(
                port = 8080,
                modelFile = "m.gguf",
                contextSize = 4096,
                threads = 4,
                plan = dead,
            )
        }
    }
}
