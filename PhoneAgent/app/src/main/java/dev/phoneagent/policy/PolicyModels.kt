package dev.phoneagent.policy

/**
 * How dangerous an action is. The order matters: [rank] is used to pick the strongest reason
 * when several rules match, so the user is told the worst thing that is about to happen.
 */
enum class RiskClass(val rank: Int, val label: String) {
    BENIGN(0, "routine"),
    SENSITIVE(1, "sends something"),
    FINANCIAL(2, "money"),
    DESTRUCTIVE(3, "deletes data"),
    INSTALL(4, "installs/uninstalls"),
    SECURITY_SETTINGS(5, "changes security settings"),
    AUTH(6, "login / password");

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
