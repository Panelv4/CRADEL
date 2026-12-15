package dev.phoneagent.distributed

/**
 * Optional inference placement. Default [LOCAL] is the existing Termux llama.cpp
 * (or hosted) backend. Distributed is opt-in and reversible.
 */
enum class ComputeMode {
    /** Existing tablet/phone local engine only. */
    LOCAL,
    /** Use paired Android workers via llama.cpp RPC when a plan is valid. */
    DISTRIBUTED,
    /** Prefer local unless a measured plan says distributed can load a larger model. */
    AUTOMATIC,
}
