package dev.phoneagent.tools

import dev.phoneagent.actions.Action

/**
 * Tier 2 hook for future connectors (NotificationListener, OAuth-backed APIs…).
 * Returns null when the connector does not handle the action, so the router
 * falls through to Tier 3 (the existing Accessibility loop).
 */
fun interface Tier2Connector {
    /** Returns a completed result line for [action], or null → not handled here. */
    fun handle(action: Action): String?

    companion object {
        /** Default stub: no connectors wired yet. */
        val None = Tier2Connector { null }
    }
}

/**
 * Routes one parsed action through the three tiers:
 *
 *  1. **Tier 1** — registered [NativeTool]s (OS APIs / ContentProviders / Intents).
 *     When a tool fully handles the task ([ToolResult.Success]) the loop skips
 *     collecting/sending the UI tree and screenshots.
 *  2. **Tier 2** — [Tier2Connector] stub for future platform connectors.
 *  3. **Tier 3** — the existing Accessibility loop, only when no native tool
 *     matches or a tool returns [ToolResult.FallbackRequired].
 *
 * [choose] is the human-choice hook for [ToolResult.Ambiguous]: when present it is
 * called once with the candidates; a returned candidate re-invokes the tool once
 * with `selected_candidate_id`. When absent (or it returns null) the Ambiguous
 * result propagates so the loop can pause with numbered candidates instead of
 * letting the model guess.
 */
class ToolRouter(
    private val registry: ToolRegistry,
    private val tier2: Tier2Connector = Tier2Connector.None,
    private val choose: (suspend (ToolResult.Ambiguous) -> ToolCandidate?)? = null,
    private val tier3: suspend (Action) -> String,
) {
    /** Result of the most recent [dispatch] — read by the loop/runner to skip
     *  verification on Success or pause on Ambiguous. Cleared at dispatch start. */
    var lastResult: ToolResult? = null
        private set

    /** True when this action maps onto a registered Tier-1 tool. */
    fun handles(action: Action): Boolean {
        val call = action.asToolCall() ?: return false
        return registry.find(call.name) != null
    }

    /** True when any Tier-1 tool is registered (loop may proceed screen-less). */
    fun hasTools(): Boolean = !registry.isEmpty()

    /** Schemas of enabled tools for the model prompt. */
    fun enabledSchemas(): List<ToolSpec> = registry.enabledSchemas()

    /**
     * Cheap capability/permission check run before policy + approval.
     * Returns null when there is nothing to check (no tier-1 match) or preflight passes.
     */
    suspend fun preflight(action: Action): ToolResult? {
        val call = action.asToolCall() ?: return null
        val tool = registry.find(call.name) ?: return null
        return tool.preflight(call.args)
    }

    /**
     * Dispatches [action] through the tiers and returns the model-facing result line.
     * Never throws for expected failures; [lastResult] carries the typed outcome.
     */
    suspend fun dispatch(action: Action): String {
        lastResult = null
        val call = action.asToolCall()
        val tool = call?.let { registry.find(it.name) }
        if (call == null || tool == null) {
            // No Tier-1 match → Tier 2 stub → Tier 3 Accessibility loop.
            return tier2.handle(action) ?: tier3(action)
        }

        var result = registry.dispatch(call.name, call.args)
        if (result is ToolResult.Ambiguous) {
            val picked = choose?.invoke(result)
            if (picked != null) {
                // One bounded re-invoke with the human's choice — never a guess loop.
                result = registry.dispatch(
                    call.name,
                    call.args + ("selected_candidate_id" to picked.id),
                )
            }
        }
        lastResult = result
        return when (result) {
            is ToolResult.Success -> "OK: ${result.summary}"
            is ToolResult.Ambiguous -> ambiguousLine(result)
            is ToolResult.PreconditionFailed -> buildString {
                append("FAILED [${result.code}]: ${result.message}")
                if (result.recoverable) append(" (fix the condition, then retry)")
            }
            is ToolResult.FallbackRequired -> tier3(action)
        }
    }

    private fun ambiguousLine(result: ToolResult.Ambiguous): String = buildString {
        append("AMBIGUOUS: ${result.prompt}\n")
        result.candidates.forEachIndexed { i, c ->
            append("  ${i + 1}) ${c.displayLabel}")
            c.secondaryDetail?.let { append(" — $it") }
            append('\n')
        }
        append("Ask the user which one to use.")
    }
}
