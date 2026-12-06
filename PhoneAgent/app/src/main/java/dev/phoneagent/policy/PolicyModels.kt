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

/** What the loop must do with one action. */
sealed interface ActionDecision {
    data object Allow : ActionDecision

    /** Ask the user. [reason] is shown verbatim in the dialog and stored in the audit log. */
    data class RequireApproval(val risk: RiskClass, val reason: String) : ActionDecision

    /** Never do it. The run stops and explains. */
    data class Deny(val risk: RiskClass, val reason: String) : ActionDecision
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
