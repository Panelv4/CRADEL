package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.data.AppSettings

/**
 * Android-side facade around the pure [PolicyEngine].
 *
 * Why the indirection: the rules themselves must stay free of Android so they can be tested,
 * while the app needs one stable object the runtime can call. The config is rebuilt when a run
 * starts, so edits in Settings apply to the next task (never silently mid-task).
 */
object AppPolicyEngine : PolicyGate {

    @Volatile
    private var engine: PolicyEngine = PolicyEngine(PolicyEngine.PolicyConfig())

    @Volatile
    private var lastConfig: PolicyEngine.PolicyConfig = PolicyEngine.PolicyConfig()

    fun configure(config: PolicyEngine.PolicyConfig) {
        lastConfig = config
        engine = PolicyEngine(config)
    }

    /** Autopilot trust probe for the runner (PolicyGate default is false). */
    override fun autopilotTrust(): Boolean = lastConfig.autopilotTrust

    fun configFrom(
        settings: AppSettings,
        packageName: String = "dev.phoneagent",
        taskText: String = ""
    ) =
        PolicyEngine.PolicyConfig(
            allowlist = settings.allowlist,
            denylist = settings.denylist,
            confirmRiskyActions = settings.confirmRiskyActions,
            packageName = packageName,
            taskText = taskText,
            stepByStep = settings.stepByStep,
            autopilotTrust = settings.autopilot,
            fastMode = settings.fastMode,
        )

    override fun checkScreen(observation: Observation): ScreenDecision =
        engine.checkScreen(observation)

    override fun checkAction(action: Action, observation: Observation): ActionDecision =
        engine.checkAction(action, observation)

    /** Used by the settings screen to explain what will be blocked. */
    fun snapshot(): PolicyEngine = engine
}
