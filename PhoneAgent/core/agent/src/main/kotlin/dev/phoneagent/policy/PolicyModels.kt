package dev.phoneagent.policy

/**
 * P2 risk-based approval tiers: how often a class may interrupt the user.
 *  - [LOW]  — routine actions execute without repeated confirmation inside an
 *    authorized task (open apps, navigate, scroll, read labels, screenshots).
 *  - [MEDIUM] — contextual confirmation; the prompt states the task scope.
 *  - [HIGH] — mandatory explicit, informed confirmation immediately before the
 *    action, even with routine confirmations disabled. General task
 *    authorization NEVER covers this tier.
 */
enum class RiskTier { LOW, MEDIUM, HIGH }

/**
 * How dangerous an action is. The order matters: [rank] is used to pick the strongest reason
 * when several rules match, so the user is told the worst thing that is about to happen.
 * [tier] drives the P2 approval cadence (see [RiskTier]).
 */
enum class RiskClass(val rank: Int, val label: String, val tier: RiskTier) {
    BENIGN(0, "routine", RiskTier.LOW),
    SENSITIVE(1, "sends something", RiskTier.MEDIUM),
    FINANCIAL(2, "money", RiskTier.HIGH),
    DESTRUCTIVE(3, "deletes data", RiskTier.MEDIUM),
    INSTALL(4, "installs/uninstalls", RiskTier.MEDIUM),
    SECURITY_SETTINGS(5, "changes security settings", RiskTier.HIGH),
    AUTH(6, "login / password", RiskTier.HIGH);

    companion object {
        fun strongest(a: RiskClass, b: RiskClass): RiskClass = if (a.rank >= b.rank) a else b
    }
}

/**
 * P-audit: the four permission categories the policy must distinguish. Every decision
 * reports which category it fell into, so the audit log answers "why" structurally.
 *  - [READ]      — open/inspect/list/search files and screens; read-only, normally allowed.
 *  - [ROUTINE]   — taps, focus, navigation, ordinary text, opening apps; normally allowed.
 *  - [MODIFY]    — edits, sends, installs-class changes; scoped, contextually confirmed.
 *  - [HIGH_IMPACT] — deletion, money, credentials, security; always explicitly confirmed.
 */
enum class PermissionCategory(val label: String) {
    READ("read"),
    ROUTINE("routine"),
    MODIFY("modify"),
    HIGH_IMPACT("high-impact");

    companion object {
        fun of(risk: RiskClass): PermissionCategory = when (risk) {
            RiskClass.BENIGN -> ROUTINE
            RiskClass.SENSITIVE, RiskClass.DESTRUCTIVE, RiskClass.INSTALL -> MODIFY
            RiskClass.FINANCIAL, RiskClass.SECURITY_SETTINGS, RiskClass.AUTH -> HIGH_IMPACT
        }
    }
}

/** What the loop must do with one action. */
sealed interface ActionDecision {
    data object Allow : ActionDecision

    /**
     * Ask the user. [reason] is shown verbatim in the dialog and stored in the audit log.
     * [rule] is the machine id of the policy rule that fired (audit explainability),
     * [target] the grounded element/file it fired on, [category] the permission category.
     */
    data class RequireApproval(
        val risk: RiskClass,
        val reason: String,
        val rule: String = "",
        val target: String? = null,
        val category: PermissionCategory = PermissionCategory.of(risk),
    ) : ActionDecision

    /** Never do it. The run stops and explains. Same structured fields as the approval. */
    data class Deny(
        val risk: RiskClass,
        val reason: String,
        val rule: String = "",
        val target: String? = null,
        val category: PermissionCategory = PermissionCategory.of(risk),
    ) : ActionDecision
}

/** Whether this screen may be read, sent to a model, and acted on at all. */
sealed interface ScreenDecision {
    data object Allow : ScreenDecision
    data class Deny(val reason: String) : ScreenDecision
}

/**
 * The seam between the agent loop and the safety rules.
 *
 * Implementations must be pure and fast: the loop calls them on every step. The app wires
 * [AppPolicyEngine]; tests use [PermissiveGate] or fakes.
 */
interface PolicyGate {
    fun checkScreen(observation: dev.phoneagent.agent.Observation): ScreenDecision
    fun checkAction(
        action: dev.phoneagent.actions.Action,
        observation: dev.phoneagent.agent.Observation
    ): ActionDecision

    /**
     * Autopilot trust mode (default off): while true, the runner answers approval
     * prompts itself with source="autopilot" instead of waiting for a human. Denials
     * (deny-listed money apps, password fields, secure windows) are NOT affected —
     * they never reach the approval path.
     */
    fun autopilotTrust(): Boolean = false

    companion object {
        /** Used by tests and by dry-run-only paths. Never ship this as the default. */
        val Permissive: PolicyGate = object : PolicyGate {
            override fun checkScreen(observation: dev.phoneagent.agent.Observation) = ScreenDecision.Allow
            override fun checkAction(
                action: dev.phoneagent.actions.Action,
                observation: dev.phoneagent.agent.Observation
            ) = ActionDecision.Allow
        }
    }
}

/** Asks the human. Returns true to proceed. Implemented by the dialog + notification broker. */
fun interface ApprovalHandler {
    suspend fun request(risk: RiskClass, reason: String, detail: String): Boolean

    companion object {
        /** Used by tests: never approve anything. */
        val DenyAll: ApprovalHandler = ApprovalHandler { _, _, _ -> false }

        /** Used by dry-run/headless paths: nothing is executed anyway. */
        val AllowAll: ApprovalHandler = ApprovalHandler { _, _, _ -> true }
    }
}

/** One thing that must be confirmed before it happens, for the settings screen. */
data class PolicyExplanation(
    val risk: RiskClass,
    val title: String,
    val detail: String
)
