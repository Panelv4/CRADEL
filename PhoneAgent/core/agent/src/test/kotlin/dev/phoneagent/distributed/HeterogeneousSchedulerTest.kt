package dev.phoneagent.distributed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HeterogeneousSchedulerTest {

    private fun worker(
        id: String,
        total: Int,
        available: Int,
        host: String = "127.0.0.1",
        thermal: String? = null,
        battery: Int? = 80,
        charging: Boolean = true,
        availableFlag: Boolean = true,
    ) = WorkerCapabilities(
        deviceId = id,
        displayName = id,
        totalRamMb = total,
        availableRamMb = available,
        storageMb = 8000,
        cpuAbi = "arm64-v8a",
        cpuCores = 8,
        androidSdk = 34,
        thermalStatus = thermal,
        batteryPct = battery,
        charging = charging,
        rpcHost = host,
        available = availableFlag,
    )

    @Test
    fun `2 GB phone is excluded — usable RAM after OS reserve is too small`() {
        val tablet = worker("tablet", 8192, 5000)
        val p8 = worker("phone8", 8192, 4500, host = "10.0.0.8")
        val p2 = worker("phone2", 2048, 1100, host = "10.0.0.2")
        val plan = HeterogeneousScheduler.plan(3L * 1024 * 1024 * 1024, tablet, listOf(p8, p2))
        val p2a = plan.assignments.first { it.deviceId == "phone2" }
        assertEquals(HeterogeneousScheduler.Role.EXCLUDED, p2a.role)
        assertTrue(p2a.reason.contains("Usable RAM"), p2a.reason)
        assertTrue(plan.rpcEndpoints.none { it.startsWith("10.0.0.2") })
    }

    @Test
    fun `marginal worker is dropped when heavier nodes already fit`() {
        val tablet = worker("tablet", 8192, 5000)
        val p8 = worker("phone8", 8192, 4500, host = "10.0.0.8")
        // usable = 2200-1536 = 664 MiB — above the floor, below HEAVY_MIN.
        val small = worker("small", 4096, 2200, host = "10.0.0.3")
        val plan = HeterogeneousScheduler.plan(2L * 1024 * 1024 * 1024, tablet, listOf(p8, small))
        val sm = plan.assignments.first { it.deviceId == "small" }
        assertEquals(HeterogeneousScheduler.Role.EXCLUDED, sm.role)
        assertTrue(sm.reason.contains("Lightweight"), sm.reason)
    }

    @Test
    fun `shares are not equal — 8 GB gets more than 4 GB`() {
        val tablet = worker("tablet", 8192, 5000)
        val p8 = worker("phone8", 8192, 4500, host = "10.0.0.8")
        val p4 = worker("phone4", 4096, 2800, host = "10.0.0.4")
        val plan = HeterogeneousScheduler.plan(2L * 1024 * 1024 * 1024, tablet, listOf(p8, p4))
        val s8 = plan.assignments.first { it.deviceId == "phone8" }.share
        val s4 = plan.assignments.first { it.deviceId == "phone4" }.share
        assertTrue(s8 > s4, "8 GB share $s8 vs 4 GB $s4")
    }

    @Test
    fun `severe thermal excludes a worker`() {
        val tablet = worker("tablet", 8192, 5000)
        val hot = worker("hot", 8192, 4500, host = "10.0.0.9", thermal = "severe")
        val plan = HeterogeneousScheduler.plan(1024L * 1024 * 1024, tablet, listOf(hot))
        assertEquals(
            HeterogeneousScheduler.Role.EXCLUDED,
            plan.assignments.first { it.deviceId == "hot" }.role,
        )
        assertTrue(plan.rpcEndpoints.isEmpty())
    }

    @Test
    fun `usable RAM subtracts OS reserve`() {
        val w = worker("p", 2048, 1800)
        assertEquals(1800 - WorkerCapabilities.OS_RESERVE_MB, w.usableRamMb)
        assertTrue(w.usableRamMb < 1800)
    }

    @Test
    fun `plan is not viable when the cluster cannot hold the weights`() {
        val tablet = worker("tablet", 2048, 1700)
        val p2 = worker("phone2", 2048, 1600, host = "10.0.0.2")
        val huge = 40L * 1024 * 1024 * 1024
        val plan = HeterogeneousScheduler.plan(huge, tablet, listOf(p2))
        assertFalse(plan.viable)
    }
}
