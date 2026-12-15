package dev.phoneagent.distributed

import dev.phoneagent.llm.TermuxGuide

/**
 * Optional coordinator for llama.cpp RPC workers. Does not replace [dev.phoneagent.llm.LlmBackend].
 * Default path remains LOCAL (existing Termux llama-server / hosted).
 *
 * This object never talks to the network itself. It plans layer shares and emits
 * Termux commands. Multi-device execution is **not verified** until those commands
 * run on hardware and `/v1/chat/completions` returns a real completion.
 */
object DistributedInferenceEngine {

    fun selectMode(
        requested: ComputeMode,
        plan: HeterogeneousScheduler.Plan,
        localFits: Boolean,
    ): ComputeMode = when (requested) {
        ComputeMode.LOCAL -> ComputeMode.LOCAL
        ComputeMode.DISTRIBUTED ->
            if (plan.viable) ComputeMode.DISTRIBUTED else ComputeMode.LOCAL
        ComputeMode.AUTOMATIC -> when {
            localFits -> ComputeMode.LOCAL
            plan.viable -> ComputeMode.DISTRIBUTED
            else -> ComputeMode.LOCAL
        }
    }

    fun workerCommand(port: Int = 50052): String = TermuxGuide.rpcWorkerCommand(port)

    fun coordinatorCommand(
        port: Int,
        modelFile: String,
        contextSize: Int,
        threads: Int,
        plan: HeterogeneousScheduler.Plan,
    ): String {
        check(plan.viable && plan.rpcEndpoints.isNotEmpty()) {
            "No viable RPC plan — stay on LOCAL."
        }
        return TermuxGuide.rpcCoordinatorCommand(
            port = port,
            modelFile = modelFile,
            contextSize = contextSize,
            threads = threads,
            rpcEndpoints = plan.rpcEndpoints,
        )
    }
}
