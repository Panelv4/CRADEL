package dev.phoneagent.auth

import dev.phoneagent.llm.BackendKind

/**
 * The ChatGPT plan route is used only when the connection is `granted`. In every other state the
 * caller shows the state's recovery message and does NOT fall back to any other route — in
 * particular never to a bundled developer key.
 */
object PlanRouting {
    /** User-facing refusal to show before a run, or null when the selected backend may run. */
    fun refusal(kind: BackendKind, state: ConnectionState): String? =
        if (kind == BackendKind.CHATGPT_PLAN && state != ConnectionState.GRANTED) state.recovery else null
}
