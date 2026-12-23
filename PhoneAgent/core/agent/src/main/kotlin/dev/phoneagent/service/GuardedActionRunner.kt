package dev.phoneagent.service

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.ActionRunner
import dev.phoneagent.agent.Observation
import dev.phoneagent.policy.ActionDecision
import dev.phoneagent.policy.ActionFingerprint
import dev.phoneagent.policy.ApprovalAuthority
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.ApprovalLedger
import dev.phoneagent.policy.ApprovalState
import dev.phoneagent.policy.ClaimResult
import dev.phoneagent.policy.PolicyGate
import dev.phoneagent.policy.RiskClass
import dev.phoneagent.tools.ToolResult
import dev.phoneagent.tools.ToolRouter

/**
 * The single choke point between the agent loop and the device.
 *
 * Order per action: policy -> (approval if required) -> STOP check -> execute -> STOP check.
 * Nothing reaches the executor without passing through here, which is why the loop itself
 * carries no safety logic and can be unit tested without Android.
 *
 * A denied action does not throw: it returns a FAILED result line so the model sees exactly why
 * it was refused and can choose a different action. Only the run-level gate stops the run.
 */
class GuardedActionRunner(
    private val gate: PolicyGate,
    private val approvals: ApprovalHandler,
    private val execute: suspend (Action) -> String,
    private val currentObservation: () -> Observation?,
    private val onDecision: (Action, ActionDecision) -> Unit = { _, _ -> },
    /**
     * P1 (PART 4): authoritative approval records — fingerprint binding, single-use
     * grants, expiry. Every approval path goes through begin → decide → claim;
     * execution happens only on [ClaimResult.Allowed].
     */
    private val authority: ApprovalAuthority = ApprovalLedger(),
    /** Task id stamped onto approval records (audit correlation). */
    private val taskId: () -> String = { "session" },
    /**
     * P4: task authorization must be active for ANY action. When the task finished or
     * was cancelled, authorization expires and nothing reaches the executor — a stale
     * loop iteration can never act without a live, user-granted scope.
     */
    private val authorizationActive: () -> Boolean = { true },
    /**
     * Tri-platform Phase B: STOP predicate. Android passes
     * `{ StopStore.isStopRequested() }`; the desktop shell passes `{ false }`
     * (its stop surface arrives with the Phase D UI). Injected — never a direct
     * StopStore reference — so this choke point stays pure JVM.
     */
    private val stopRequested: () -> Boolean = { false },
    private val userHasControl: () -> Boolean = { false },
    private val userControlRevision: () -> Long = { 0L },
    /** False rejects stale snapshots, both before policy and after an approval wait. */
    private val observationCurrent: (Observation) -> Boolean = { true },
    /**
     * Tier-1 native tool layer. Null = tools disabled (desktop / older tests);
     * trailing default keeps every existing call site compiling unchanged.
     * When set, registered tool actions are preflighted BEFORE policy, evaluated
     * against an empty observation when no screen is available, and dispatched
     * through the router instead of the plain executor. Policy and approval still
     * wrap every side effect.
     */
    private val tools: ToolRouter? = null,
) : ActionRunner {

    @Volatile
    private var decisionLabel: String? = null

    @Volatile
    private var approvalLabel: String? = null

    /** Typed result of the last dispatch — cleared at the entry of every run(). */
    @Volatile
    private var toolResult: ToolResult? = null

    override fun lastPolicyDecision(): String? = decisionLabel

    /** P1: audit evidence for Entry.approval — null unless an approval step happened. */
    override fun lastApproval(): String? = approvalLabel

    override fun lastToolResult(): ToolResult? = toolResult

    override fun handlesNative(): Boolean = tools?.hasTools() == true

    override fun handlesNatively(action: Action): Boolean = tools?.handles(action) == true

    @Volatile
    private var policyMs = 0L

    @Volatile
    private var executeMs = 0L

    override fun lastPolicyMs(): Long = policyMs

    override fun lastExecuteMs(): Long = executeMs

    override suspend fun run(action: Action): String {
        val controlRevision = userControlRevision()
        // Only the approval path of THIS action may carry an approval label.
        approvalLabel = null
        toolResult = null
        val runStarted = System.nanoTime()
        policyMs = 0L
        executeMs = 0L
        // P4: authorization expires with the task. A stale action after finish/cancel
        // is blocked before it can even look at the screen.
        if (!authorizationActive()) {
            decisionLabel = "auth-expired"
            return "BLOCKED: task authorization has expired (the task finished or was " +
                "cancelled). No further actions are permitted; start a new task instead."
        }

        // Tier-1 preflight BEFORE policy: a doomed native call (missing permission,
        // blank args…) fails with its exact reason and never prompts the human.
        val router = tools
        val useTool = router != null && router.handles(action)
        if (useTool && router != null) {
            when (val pre = router.preflight(action)) {
                is ToolResult.PreconditionFailed -> {
                    decisionLabel = "tool-preflight"
                    toolResult = pre
                    return buildString {
                        append("FAILED [${pre.code}]: ${pre.message}")
                        if (pre.recoverable) append(" (fix the condition, then retry)")
                    }
                }
                else -> Unit
            }
        }

        val observation = currentObservation()
        if (observation == null && !useTool) {
            decisionLabel = "no-screen"
            return "FAILED: no current screen snapshot; refusing to act blind."
        }
        // Tool actions may run with no screen collected: policy evaluates an empty
        // observation (screen-gate rules have nothing to read — they are never
        // weakened; they simply do not apply where there is no screen). UI actions
        // keep the strict refusal above.
        val policyObs = observation ?: NO_SCREEN_OBSERVATION

        // Native tools never aim at screen coordinates, so a redraw cannot misdirect them.
        if (!useTool && observation != null && !observationCurrent(observation)) {
            decisionLabel = "stale-screen"
            return "BLOCKED: screen changed since observation; re-observe and replan."
        }
        val decision = gate.checkAction(action, policyObs)
        onDecision(action, decision)
        decisionLabel = when (decision) {
            is ActionDecision.Deny -> "deny"
            is ActionDecision.RequireApproval -> "approval:pending"
            ActionDecision.Allow -> "allow"
        }

        when (decision) {
            is ActionDecision.Deny -> {
                return "BLOCKED by policy: ${decision.reason}. " +
                    "Do not retry this action; choose something else or finish with fail."
            }
            is ActionDecision.RequireApproval -> {
                if (stopRequested()) {
                    decisionLabel = "cancelled"
                    return "CANCELLED by user"
                }
                // P1: bind the approval to this exact action + screen before asking.
                // With no screen collected (tool-only run) the empty observation's
                // stable hash keeps the binding well-defined and single-use.
                val fingerprint = ActionFingerprint.of(action, policyObs.hash)
                val pending = authority.begin(taskId(), fingerprint, System.currentTimeMillis())
                // Autopilot trust mode: the user pre-answered every approval prompt.
                // The dialog is skipped, but the grant still goes through the ledger
                // with source="autopilot" so the audit shows exactly what was allowed
                // without a human. Denials never reach this branch.
                val trustMode = gate.autopilotTrust()
                val approved = if (trustMode) {
                    true
                } else {
                    approvals.request(
                        decision.risk,
                        decision.reason,
                        describe(action)
                    )
                }
                val record = authority.decide(
                    pending.approvalId,
                    approved,
                    source = if (trustMode) "autopilot" else "user",
                    nowMs = System.currentTimeMillis(),
                )
                if (record == null || record.decision != ApprovalState.GRANTED) {
                    // Missing / denied / invalid transitions are NEVER "granted".
                    decisionLabel = "approval:denied"
                    approvalLabel = "denied:id=${pending.approvalId}"
                    return "DENIED by user: ${decision.reason}. " +
                        "Do not retry this action; ask_user or finish with fail."
                }
                // Single-use claim: wrong screen, replay, or expiry blocks execution.
                val claim = authority.claim(
                    record.approvalId,
                    fingerprint,
                    System.currentTimeMillis(),
                )
                if (claim !is ClaimResult.Allowed) {
                    decisionLabel = "approval:invalid"
                    approvalLabel = "invalid:id=${record.approvalId}:${claim.label}"
                    return "BLOCKED: approval could not be verified (${claim.label}). " +
                        "Do not retry this action; choose something else or finish with fail."
                }
                decisionLabel = "approval:granted"
                approvalLabel = "granted:id=${record.approvalId},fp=$fingerprint," +
                    "src=${record.approvalSource},exp=${record.expiresAt}"
            }
            ActionDecision.Allow -> Unit
        }

        if (stopRequested()) {
            decisionLabel = "cancelled"
            return "CANCELLED by user"
        }

        if (userHasControl() || userControlRevision() != controlRevision) {
            decisionLabel = "user-control"
            return "BLOCKED: user has control; re-observe and replan after handback."
        }
        if (!authorizationActive()) {
            decisionLabel = "auth-expired"
            return "BLOCKED: task authorization expired before dispatch."
        }
        if (!useTool && observation != null && !observationCurrent(observation)) {
            decisionLabel = "stale-screen"
            return "BLOCKED: screen changed before dispatch; re-observe and replan."
        }
        // Dispatch: Tier-1 registered tools go through the router (policy/approval
        // already wrapped them above); everything else keeps the plain executor.
        val dispatchStarted = System.nanoTime()
        policyMs = (dispatchStarted - runStarted) / 1_000_000
        val result = if (useTool && router != null) {
            router.dispatch(action)
        } else {
            execute(action)
        }
        executeMs = (System.nanoTime() - dispatchStarted) / 1_000_000
        if (useTool && router != null) {
            toolResult = router.lastResult
        }

        if (stopRequested()) {
            decisionLabel = "cancelled"
            return "$result (then STOP requested)"
        }
        return result
    }

    private fun describe(action: Action): String = when (action) {
        is Action.TypeText -> "type \"${action.text.take(60)}\""
        is Action.Tap -> "tap (${action.x}, ${action.y})"
        is Action.TapNode -> "tap node ${action.nodeId}"
        is Action.OpenUrl -> "open ${action.url}"
        is Action.OpenApp -> "open ${action.packageOrName}"
        is Action.Press -> "press ${action.button}"
        is Action.Swipe -> "swipe"
        is Action.Scroll -> "scroll ${action.direction}"
        is Action.Wait -> "wait"
        is Action.AskUser -> "ask you a question"
        is Action.Done -> "finish"
        is Action.Fail -> "give up"
        is Action.RequestScreenshot -> "request a screenshot"
        is Action.ReadFile -> "read " + action.path + (action.query?.let { " ?$it" } ?: "")
        is Action.SetAlarm -> "set alarm ${action.hour24}:${action.minute}"
        is Action.CreateEvent -> "create event \"${action.title.take(40)}\""
        // Side-effect confirmations bind the RESOLVED parameters (recipient +
        // message body), never a generic tap description.
        is Action.SearchContacts -> "look up contact \"${action.query.take(40)}\""
        is Action.SendSms ->
            "send SMS to \"${action.recipient.take(40)}\": \"${action.message.take(120)}\""
        is Action.SendWhatsApp ->
            "send WhatsApp to \"${action.recipient.take(40)}\": \"${action.message.take(120)}\""
    }

    /** Risk shown to the user when the dialog opens; used for the heads-up notification text. */
    fun riskOf(risk: RiskClass): String = risk.label

    private companion object {
        /**
         * Stand-in observation for policy when a Tier-1 tool runs with no screen
         * collected (tool-only runs without Accessibility). Empty tree, stable
         * hash — screen-gate rules read nothing from it and are never weakened.
         */
        val NO_SCREEN_OBSERVATION = Observation(
            packageName = null,
            activityName = null,
            treeText = "",
            hash = "no-screen",
            nodeCount = 0,
            truncated = false,
        )
    }
}
