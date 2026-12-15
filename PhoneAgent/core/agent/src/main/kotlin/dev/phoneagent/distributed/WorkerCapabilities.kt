package dev.phoneagent.distributed

/**
 * Self-reported worker facts. Advertised RAM is not treated as fully free.
 * [usableRamMb] is what the scheduler may assign.
 */
data class WorkerCapabilities(
    val deviceId: String,
    val displayName: String,
    val totalRamMb: Int,
    val availableRamMb: Int,
    val storageMb: Int,
    val cpuAbi: String,
    val cpuCores: Int,
    val androidSdk: Int,
    val thermalStatus: String? = null,
    val batteryPct: Int? = null,
    val charging: Boolean = false,
    val rpcHost: String,
    val rpcPort: Int = 50052,
    val available: Boolean = true,
    val accelerator: String? = null,
) {
    /**
     * Android and the UI keep ~1.5 GB. Never plan against [availableRamMb] raw.
     */
    val usableRamMb: Int
        get() = (availableRamMb - OS_RESERVE_MB).coerceAtLeast(0)

    companion object {
        const val OS_RESERVE_MB: Int = 1536
    }
}
