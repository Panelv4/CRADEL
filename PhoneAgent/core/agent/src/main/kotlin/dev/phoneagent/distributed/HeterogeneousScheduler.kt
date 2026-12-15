package dev.phoneagent.distributed

/**
 * Assigns llama.cpp RPC layer shares from measured RAM, not equal splits.
 * Does not run inference. Does not claim a cluster works until hardware proves it.
 */
object HeterogeneousScheduler {

    enum class Role { COORDINATOR, PRIMARY, SECONDARY, LIGHTWEIGHT, EXCLUDED }

    data class Assignment(
        val deviceId: String,
        val role: Role,
        val share: Double,
        val reason: String,
    )

    data class Plan(
        val viable: Boolean,
        val assignments: List<Assignment>,
        val notes: List<String>,
        /** Host:port list for `llama-server --rpc`, excluding coordinator. */
        val rpcEndpoints: List<String>,
    )

    /**
     * @param modelBytes on-disk GGUF size
     * @param coordinator the tablet
     * @param workers phones, any order
     */
    fun plan(
        modelBytes: Long,
        coordinator: WorkerCapabilities,
        workers: List<WorkerCapabilities>,
    ): Plan {
        val notes = mutableListOf<String>()
        val modelMb = (modelBytes / (1024L * 1024L)).toInt().coerceAtLeast(1)
        notes.add("Model file ≈ ${modelMb} MiB. Q4 weights do not equal free RAM.")

        val ranked = workers
            .filter { it.available }
            .sortedByDescending { it.usableRamMb }

        val excluded = mutableListOf<Assignment>()
        val included = mutableListOf<WorkerCapabilities>()

        for (w in ranked) {
            val hot = w.thermalStatus.equals("severe", ignoreCase = true) ||
                w.thermalStatus.equals("critical", ignoreCase = true)
            val lowBatt = (w.batteryPct ?: 100) < 15 && !w.charging
            when {
                !w.available -> excluded += Assignment(
                    w.deviceId, Role.EXCLUDED, 0.0, "Worker marked unavailable.",
                )
                w.usableRamMb < MIN_WORKER_MB -> excluded += Assignment(
                    w.deviceId, Role.EXCLUDED, 0.0,
                    "Usable RAM ${w.usableRamMb} MiB < ${MIN_WORKER_MB} MiB after OS reserve.",
                )
                hot -> excluded += Assignment(
                    w.deviceId, Role.EXCLUDED, 0.0, "Thermal status ${w.thermalStatus}.",
                )
                lowBatt -> excluded += Assignment(
                    w.deviceId, Role.EXCLUDED, 0.0, "Battery ${w.batteryPct}% and not charging.",
                )
                else -> included += w
            }
        }

        val pool = included.sumOf { it.usableRamMb } + coordinator.usableRamMb
        notes.add("Usable pool ≈ ${pool} MiB (coordinator ${coordinator.usableRamMb} + workers).")

        val localFits = coordinator.usableRamMb >= modelMb
        if (included.isEmpty()) {
            notes.add("No eligible workers. Use LOCAL mode.")
            return Plan(
                viable = localFits,
                assignments = listOf(
                    Assignment(
                        coordinator.deviceId, Role.COORDINATOR, 1.0,
                        "Coordinator-only. Distributed idle.",
                    ),
                ) + excluded,
                notes = notes,
                rpcEndpoints = emptyList(),
            )
        }

        // A 2 GB class phone is LIGHTWEIGHT and stays out of the pipeline when
        // the model already fits on coordinator + larger phones.
        val heavy = included.filter { it.usableRamMb >= HEAVY_MIN_MB }
        val light = included.filter { it.usableRamMb < HEAVY_MIN_MB }
        val heavyPool = heavy.sumOf { it.usableRamMb } + coordinator.usableRamMb
        val useLight = light.isNotEmpty() && heavyPool < modelMb

        val pipeline = buildList {
            add(coordinator)
            addAll(heavy)
            if (useLight) addAll(light) else {
                for (w in light) {
                    excluded += Assignment(
                        w.deviceId, Role.EXCLUDED, 0.0,
                        "Lightweight device excluded: larger nodes can hold the weights; " +
                            "an extra Wi-Fi hop would slow decode.",
                    )
                }
            }
        }

        val shareSum = pipeline.sumOf { it.usableRamMb }.coerceAtLeast(1)
        val assignments = pipeline.mapIndexed { index, w ->
            val role = when {
                index == 0 -> Role.COORDINATOR
                index == 1 -> Role.PRIMARY
                w.usableRamMb < HEAVY_MIN_MB -> Role.LIGHTWEIGHT
                else -> Role.SECONDARY
            }
            Assignment(
                deviceId = w.deviceId,
                role = role,
                share = w.usableRamMb.toDouble() / shareSum,
                reason = "Share proportional to usable ${w.usableRamMb} MiB.",
            )
        } + excluded

        val rpc = pipeline.drop(1).map { "${it.rpcHost}:${it.rpcPort}" }
        val distributedFits = shareSum >= modelMb
        if (!distributedFits) {
            notes.add(
                "Cluster usable RAM ${shareSum} MiB < model ${modelMb} MiB. " +
                    "Do not start distributed inference.",
            )
        } else if (localFits) {
            notes.add(
                "Model already fits on the coordinator. Distributed mode is optional and " +
                    "usually slower (every token crosses the network).",
            )
        } else {
            notes.add(
                "Coordinator cannot hold the model alone. Distributed may increase " +
                    "capacity; speed is not assumed.",
            )
        }

        return Plan(
            viable = distributedFits && rpc.isNotEmpty(),
            assignments = assignments,
            notes = notes,
            rpcEndpoints = rpc,
        )
    }

    private const val MIN_WORKER_MB = 512
    private const val HEAVY_MIN_MB = 2048
}
