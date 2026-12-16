package dev.phoneagent.desktop.gui

import dev.phoneagent.agent.ActionSpeed
import dev.phoneagent.agent.AgentLoop
import dev.phoneagent.agent.AgentLoopOptions
import dev.phoneagent.agent.LoopConfig
import dev.phoneagent.agent.PromptBuilder
import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.agent.RunSnapshot
import dev.phoneagent.desktop.desktopAgentSurface
import dev.phoneagent.desktop.DesktopAudit
import dev.phoneagent.desktop.DesktopSurface
import dev.phoneagent.desktop.StubSurface
import dev.phoneagent.desktop.memory.TaskLog
import dev.phoneagent.desktop.memory.UserMemory
import dev.phoneagent.desktop.surface.cdp.CdpSurface
import dev.phoneagent.desktop.surface.mac.MacAxSurface
import dev.phoneagent.desktop.surface.uia.UiaSurface
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.createBackend
import dev.phoneagent.policy.ActionDecision
import dev.phoneagent.policy.AppPolicyEngine
import dev.phoneagent.policy.ApprovalHandler
import dev.phoneagent.policy.PolicyEngine
import dev.phoneagent.policy.PolicyExplainer
import dev.phoneagent.policy.PolicyGate
import dev.phoneagent.service.GuardedActionRunner
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Phase 1: the GUI's binding to the EXISTING agent runtime.
 *
 * This class intentionally contains no Swing types — presentation goes
 * through [ApprovalPresenter] and the state flows — so the whole run
 * lifecycle is testable on a headless CI runner. It wraps the very same
 * [AgentLoop] + [GuardedActionRunner] + [ApprovalHandler] chain the CLI
 * uses: there is no second agent implementation, and the policy/authority
 * semantics are untouched.
 *
 * Threading: runs execute on [Dispatchers.Default]; consumers (the panels)
 * marshal to the EDT themselves. UI-only state never lives here.
 */
class AgentRunController(
    private val presenter: ApprovalPresenter,
    private val settings: () -> GuiRunSettings,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    // Injection seams — production defaults below; tests substitute scripted
    // doubles so no test ever touches the network or a display.
    private val backendFactory: (GuiRunSettings) -> LlmBackend = { s ->
        createBackend(
            protocol = s.protocol,
            baseUrl = s.endpoint,
            apiKey = s.apiKey,
            modelName = s.model,
            localOnly = false,
            grammar = null,
            schemaEnabled = true,
            toolCallsEnabled = false,
        )
    },
    private val surfaceFactory: (GuiRunSettings) -> DesktopSurface = { s ->
        when (s.surface.lowercase()) {
            "cdp" -> CdpSurface(s.cdpUrl)
            "uia", "win", "windows" -> UiaSurface()
            "ax", "mac", "macos" -> MacAxSurface()
            else -> StubSurface()
        }
    },
    private val gate: PolicyGate = AppPolicyEngine,
) {
    private val stopFlag = AtomicBoolean(false)
    private val userControl = AtomicBoolean(false)
    private val liveDirective = AtomicReference<String?>(null)
    private val highlight = MutableStateFlow<Pair<String, String>?>(null)
    val liveHighlight: StateFlow<Pair<String, String>?> get() = highlight
    private var job: Job? = null

    private val _snapshot = MutableStateFlow<RunSnapshot?>(null)
    val snapshot: StateFlow<RunSnapshot?> = _snapshot.asStateFlow()

    private val _phase = MutableStateFlow<GuiPhase>(GuiPhase.Idle)
    val phase: StateFlow<GuiPhase> = _phase.asStateFlow()

    private val _approval = MutableStateFlow<ApprovalPrompt?>(null)
    /** Non-null exactly while an approval dialog should be up (orb signal). */
    val approval: StateFlow<ApprovalPrompt?> = _approval.asStateFlow()

    private val _activity = MutableStateFlow<List<ActivityEvent>>(emptyList())
    val activity: StateFlow<List<ActivityEvent>> = _activity.asStateFlow()

    val isRunning: Boolean
        get() = job?.isActive == true

    /** Header line — protocol · model · endpoint. Never includes the API key. */
    fun settingsLine(): String = settings().modelLine()

    /**
     * Starts one run. Returns false when the task is blank or a run is
     * already active (never two concurrent loops). Exactly-once semantics
     * are enforced by the EDT-only caller plus this guard.
     */
    @Synchronized
    fun start(task: String): Boolean {
        val trimmed = task.trim()
        if (trimmed.isEmpty()) return false
        if (isRunning) return false
        stopFlag.set(false)
        val s = settings()
        job = scope.launch { runTask(trimmed, s) }
        return true
    }

    /**
     * User STOP: flips the single flag both [GuardedActionRunner] and
     * [AgentLoopOptions.stopRequested] poll, then cancels the run coroutine.
     * The loop converts that cancellation into [RunOutcome.StoppedByUser]
     * with status STOPPED (not INTERRUPTED) because the flag is set — the
     * same flag+cancel pair the Android service uses.
     */
    @Synchronized
    /** Spoken/typed redirect while a run is live — next model step sees it. */
    fun bargeIn(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        liveDirective.set(trimmed)
        log(ActivityEvent.Kind.SYSTEM, "live directive: ${trimmed.take(80)}")
    }

    fun setUserHasControl(held: Boolean) {
        userControl.set(held)
    }

    fun stop() {
        stopFlag.set(true)
        val active = job
        if (active != null && active.isActive) {
            log(ActivityEvent.Kind.SYSTEM, "STOP requested — ending at the next boundary")
            active.cancel()
        }
    }

    /** Window shutdown: stop, then cancel everything in flight. */
    @Synchronized
    fun shutdown() {
        stopFlag.set(true)
        job?.cancel()
        scope.cancel()
    }

    private suspend fun runTask(task: String, s: GuiRunSettings) {
        val runId = "desktop-" + UUID.randomUUID().toString().take(8)
        var backend: LlmBackend? = null
        var runner: GuardedActionRunner? = null
        var loop: AgentLoop? = null
        var surface: DesktopSurface? = null
        var pendingDecision: ActionDecision = ActionDecision.Allow
        var pendingExplain: String? = null
        try {
            _snapshot.value = null
            _phase.value = GuiPhase.Running(task)
            log(ActivityEvent.Kind.RUN, "run $runId started — $task")

            backend = backendFactory(s)
            // Same defaults the CLI applies at run start.
            AppPolicyEngine.configure(PolicyEngine.PolicyConfig())
            val mem = memoryDirOf(s)
            PromptBuilder.memorySummary = UserMemory.renderSummary(UserMemory.load(mem))
            TaskLog.appendOpen(mem, task)
            surface = surfaceFactory(s)

            runner = GuardedActionRunner(
                gate = gate,
                approvals = ApprovalHandler { risk, reason, detail ->
                    _approval.value = ApprovalPrompt(risk, reason, detail)
                    log(ActivityEvent.Kind.APPROVAL, "approval required [${risk.label}] $reason")
                    try {
                        val approved = presenter.request(risk, reason, detail)
                        log(
                            ActivityEvent.Kind.APPROVAL,
                            if (approved) "approval granted — $reason" else "approval denied — $reason",
                        )
                        approved
                    } finally {
                        _approval.value = null
                    }
                },
                execute = { action -> surface!!.execute(action) },
                currentObservation = { surface!!.lastObservation },
                onDecision = { action, decision ->
                    pendingDecision = decision
                    pendingExplain = PolicyExplainer.toJson(action, decision)
                },
                taskId = { runId },
                stopRequested = { stopFlag.get() },
            )

            loop = AgentLoop(
                backend = backend,
                observer = surface!!,
                runner = runner,
                config = LoopConfig(
                    task = task,
                    surface = desktopAgentSurface(s.surface),
                    maxSteps = s.maxSteps,
                    dryRun = s.dryRun,
                ),
                options = AgentLoopOptions(
                    speed = s.actionSpeed,
                    stopRequested = { stopFlag.get() },
                    enableSpeculative = false,
                    pollDirective = { liveDirective.getAndSet(null) },
                    userHasControl = { userControl.get() },
                    onHighlight = { id, label -> highlight.value = id to label },
                ),
            )

            val liveLoop = loop
            val outcome = try {
                coroutineScope {
                    val collector = launch { liveLoop.state.collect { _snapshot.value = it } }
                    try {
                        liveLoop.run()
                    } finally {
                        _snapshot.value = liveLoop.state.value
                        collector.cancel()
                    }
                }
            } catch (ce: CancellationException) {
                // Parent job was cancelled (user STOP). loop.run() maps that to
                // StoppedByUser when it can; otherwise we synthesize the same
                // outcome so the GUI never stays stuck on "running".
                liveLoop.state.value.outcome ?: RunOutcome.StoppedByUser
            }

            withContext(NonCancellable) {
                recordFinished(
                    runId = runId,
                    s = s,
                    backend = backend,
                    runner = runner,
                    snapshot = liveLoop.state.value,
                    pendingDecision = pendingDecision,
                    pendingExplain = pendingExplain,
                    outcome = outcome,
                )
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                val outcome = loop?.state?.value?.outcome ?: RunOutcome.StoppedByUser
                val b = backend
                val r = runner
                val l = loop
                if (b != null && r != null && l != null) {
                    recordFinished(
                        runId = runId,
                        s = s,
                        backend = b,
                        runner = r,
                        snapshot = l.state.value,
                        pendingDecision = pendingDecision,
                        pendingExplain = pendingExplain,
                        outcome = outcome,
                    )
                } else {
                    log(ActivityEvent.Kind.OUTCOME, "run $runId finished: $outcome")
                    _phase.value = GuiPhase.Finished(outcome, exitCodeOf(outcome), null, runId)
                }
            }
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: e::class.simpleName ?: "unknown error"
            log(ActivityEvent.Kind.ERROR, "run failed: $msg")
            _phase.value = GuiPhase.Failed(msg)
        } finally {
            runCatching { surface?.close() }
            _approval.value = null
        }
    }

    /**
     * Post-run audit assembly — mirrors the CLI's execute() field-for-field —
     * then publishes [GuiPhase.Finished]. Runs under [NonCancellable] so a
     * user STOP still leaves an audit file and a terminal phase.
     */
    private fun recordFinished(
        runId: String,
        s: GuiRunSettings,
        backend: LlmBackend,
        runner: GuardedActionRunner,
        snapshot: RunSnapshot,
        pendingDecision: ActionDecision,
        pendingExplain: String?,
        outcome: RunOutcome,
    ) {
        val providerId = backend.description
        val providerKind = s.protocol.name
        val risk = (pendingDecision as? ActionDecision.RequireApproval)?.risk?.label
        val decisionLabel = when (pendingDecision) {
            is ActionDecision.Deny -> "deny"
            is ActionDecision.RequireApproval -> "approval"
            ActionDecision.Allow -> "allow"
        }
        val approval = runner.lastApproval()
        val lines = snapshot.steps.map { step ->
            DesktopAudit.stepLine(
                runId = runId,
                step = step,
                decision = decisionLabel,
                risk = risk,
                approval = approval,
                policyExplain = pendingExplain,
                providerId = providerId,
                providerKind = providerKind,
            )
        } + DesktopAudit.endLine(
            runId = runId,
            stepCount = snapshot.stepCount,
            currentPackage = snapshot.currentPackage,
            result = "$outcome | ${snapshot.metrics.summary()}",
            providerId = providerId,
            providerKind = providerKind,
        )
        val auditFile = DesktopAudit.write(File(s.auditDir), runId, lines)
        val exitCode = exitCodeOf(outcome)
        log(ActivityEvent.Kind.OUTCOME, "run $runId finished: $outcome")
        log(ActivityEvent.Kind.AUDIT, "audit: ${auditFile.absolutePath}")
        if (snapshot.task.isNotBlank()) {
            TaskLog.mark(memoryDirOf(s), snapshot.task, done = outcome is RunOutcome.Success)
        }
        _phase.value = GuiPhase.Finished(outcome, exitCode, auditFile.absolutePath, runId)
    }

    private fun log(event: ActivityEvent) {
        _activity.update { (it + event).takeLast(ACTIVITY_CAP) }
    }

    private fun log(kind: ActivityEvent.Kind, text: String) =
        log(ActivityEvent(System.currentTimeMillis(), kind, text))

    companion object {
        /** Bounded activity history — no unbounded memory growth in long sessions. */
        const val ACTIVITY_CAP = 500

        fun exitCodeOf(outcome: RunOutcome): Int = when (outcome) {
            is RunOutcome.Success -> 0
            is RunOutcome.NeedsInput -> 3
            RunOutcome.StoppedByUser -> 130
            else -> 1
        }
    }
}
