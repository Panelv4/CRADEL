package dev.phoneagent.tools

import dev.phoneagent.actions.Action

/**
 * A Tier-1 native tool: executes through OS APIs / ContentProviders / Intents
 * instead of traversing the Accessibility UI tree.
 *
 * Lifecycle per dispatch:
 *  1. [preflight] — cheap capability/permission checks that must run BEFORE policy
 *     and approval (a missing permission short-circuits without prompting the human).
 *  2. [invoke] — the actual work. Returns a typed [ToolResult]; never throws for
 *     expected failures.
 */
interface NativeTool {
    val spec: ToolSpec

    /**
     * Returns a [ToolResult.PreconditionFailed] when the tool cannot run at all
     * (permission missing, app absent…), or null when preflight passes.
     * Runs before policy approval so a doomed call never prompts the human.
     */
    suspend fun preflight(args: Map<String, Any?>): ToolResult? = null

    /** Executes the tool with validated args (required params guaranteed present). */
    suspend fun invoke(args: Map<String, Any?>): ToolResult
}

/**
 * A model-proposed action mapped onto a registered tool: [name] selects the tool
 * in the [ToolRegistry], [args] are its parameters.
 */
data class ToolCall(val name: String, val args: Map<String, Any?>)

/**
 * Maps an [Action] onto its Tier-1 tool call, or null when the action has no
 * native-tool representation (gestures, typing… → Tier 3 only).
 *
 * New send/lookup actions map directly; the pre-existing intent-based actions
 * (open_app / set_alarm) map too so they can run without Accessibility.
 */
fun Action.asToolCall(): ToolCall? = when (this) {
    is Action.SearchContacts -> ToolCall(
        "search_contacts",
        mapOf("query" to query),
    )
    is Action.SendSms -> ToolCall(
        "send_sms",
        mapOf("recipient" to recipient, "message" to message),
    )
    is Action.SendWhatsApp -> ToolCall(
        "send_whatsapp",
        mapOf("recipient" to recipient, "message" to message),
    )
    is Action.OpenApp -> ToolCall(
        "open_app",
        mapOf("app" to packageOrName),
    )
    is Action.SetAlarm -> ToolCall(
        "set_alarm",
        mapOf("hour" to hour24, "minute" to minute, "label" to (message ?: "")),
    )
    else -> null
}
