package dev.phoneagent.tools

/**
 * Tier-1 native tool contract: what the model is allowed to call, what it needs,
 * and whether calling it changes the device.
 *
 * [parametersSchema] is a compact JSON-schema string shown to the model (prompt TOOLS
 * section); [requiredParams] is what [ToolRegistry.dispatch] validates before invoke —
 * kept as a plain list so validation never has to parse the schema.
 */
data class ToolSpec(
    /** Action/tool name — matches the model-facing action vocabulary. */
    val name: String,
    /** One-line model-facing description: what it does and when to prefer it. */
    val description: String,
    /** Compact JSON schema for the args object, rendered into the prompt. */
    val parametersSchema: String,
    /** Arg keys that must be present (non-null) before the tool runs. */
    val requiredParams: List<String> = emptyList(),
    /** Android runtime/install permissions the tool checks in preflight (e.g. READ_CONTACTS). */
    val requiredPermissions: List<String> = emptyList(),
    /** Platform capabilities beyond permissions (e.g. "whatsapp-installed"). */
    val requiredCapabilities: List<String> = emptyList(),
    /** True when invoking changes device state (sends, writes, launches). */
    val sideEffect: Boolean = false,
    /** Disabled tools stay registered but are neither exposed nor dispatched. */
    val enabled: Boolean = true,
)

/** One selectable candidate of an [ToolResult.Ambiguous] result. */
data class ToolCandidate(
    /** Stable id re-sent as `selected_candidate_id` when the human picks this candidate. */
    val id: String,
    /** Primary label shown to the human (contact name, app label…). */
    val displayLabel: String,
    /** Secondary line (phone number, package name…) — may be null. */
    val secondaryDetail: String? = null,
)

/** Canonical preflight failure codes. Stable strings: they cross the model/audit boundary. */
object ToolCodes {
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
    const val APP_NOT_INSTALLED = "APP_NOT_INSTALLED"
    const val NOT_LOGGED_IN = "NOT_LOGGED_IN"
    const val UNSUPPORTED_ACTION = "UNSUPPORTED_ACTION"
    /** Bad or missing arguments (also produced by [ToolRegistry] required-param validation). */
    const val INVALID_ARGUMENTS = "INVALID_ARGUMENTS"
}

/** Shown whenever a contact name cannot be resolved because CRADEL lacks the permission. */
const val CONTACTS_PERMISSION_MESSAGE =
    "Grant Contacts permission to CRADEL (not WhatsApp/other apps) to resolve names."

/**
 * Result of one native tool invocation. Sealed so callers must handle every case —
 * the loop and the router branch on it (skip verification, pause for a choice,
 * surface a typed failure, or delegate to Tier 3).
 */
sealed interface ToolResult {
    /**
     * The tool fully handled the task. [summary] is the human/model-facing line;
     * [data] carries structured fields (resolved number, package…) for the UI and audit.
     */
    data class Success(
        val data: Map<String, Any?> = emptyMap(),
        val summary: String,
    ) : ToolResult

    /**
     * The task needs a human choice (several contacts match, several apps match…).
     * The loop pauses with numbered candidates instead of letting the model guess;
     * an injected chooser may resolve it first by re-invoking with `selected_candidate_id`.
     */
    data class Ambiguous(
        val prompt: String,
        val candidates: List<ToolCandidate>,
    ) : ToolResult

    /**
     * The tool refused before doing anything (missing permission, app not installed…).
     * Never silently retried in Tier 3 — the exact reason is surfaced to the model.
     * [recoverable] tells the model whether fixing the condition makes a retry sensible.
     */
    data class PreconditionFailed(
        val code: String,
        val message: String,
        val recoverable: Boolean,
    ) : ToolResult

    /**
     * The tool explicitly declines and yields to the existing Accessibility loop
     * for this action (Tier 3 executes it through the normal guarded path).
     */
    data class FallbackRequired(val reason: String) : ToolResult
}
