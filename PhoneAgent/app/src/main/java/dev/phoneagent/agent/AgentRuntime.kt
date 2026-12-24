package dev.phoneagent.agent

import android.content.Context
import dev.phoneagent.actions.Action
import dev.phoneagent.actions.ActionExecutor
import dev.phoneagent.data.AppSettings
import dev.phoneagent.data.AuditLog
import dev.phoneagent.llm.ProviderProtocol
import dev.phoneagent.llm.createBackend
import dev.phoneagent.observation.SettleWatcher
import dev.phoneagent.observation.UiTreeFormatter
import dev.phoneagent.policy.ActionDecision
import dev.phoneagent.policy.ScreenDecision
import dev.phoneagent.service.GuardedActionRunner
import dev.phoneagent.service.LiveHud
import dev.phoneagent.service.PhoneAgentAccessibilityService
import dev.phoneagent.ui.stop.ApprovalBroker
import dev.phoneagent.ui.stop.StopStore
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the single active run and binds the pure [AgentLoop] to the device.
 *
 * Phase 4 changes:
 *  - actions go through [GuardedActionRunner] (policy -> approval -> execute),
 *  - the screen is checked before it is read, and denylisted screens stop the run,
 *  - STOP cancels through [StopStore] as well as job cancellation,
 *  - every step is appended to the [AuditLog].
 *
 * One run at a time by design: two loops fighting over one screen is a bug factory, and STOP
 * must have an unambiguous target.
 */
object AgentRuntime {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(RunSnapshot())
    val state: StateFlow<RunSnapshot> = _state.asStateFlow()

    /** Set by the foreground service before each run. */
    @Volatile
    var policy: dev.phoneagent.policy.PolicyGate = dev.phoneagent.policy.PolicyGate.Permissive

    /**
     * P5-3: set by the loop's request_screenshot hook, consumed once by the next
     * observation (password gate + VisionGate still apply to the actual capture).
     */
    @Volatile
    private var forceCaptureOnce: Boolean = false

    private var job: Job? = null
    private var activeSettings: AppSettings? = null

    val isRunning: Boolean get() = job?.isActive == true

    /**
     * True while the running task is the autopilot survey (Autopilot.IDLE_TASK).
     * Idle runs are preemptible — a real task takes over — and they are the only
     * runs that post completion notices to chat. Cleared by the next non-idle start.
     */
    @Volatile
    var isIdleRun: Boolean = false
        private set

    fun start(
        context: Context,
        task: String,
        settings: AppSettings,
        apiKey: String?,
        /** Autopilot: the idle survey run (preemptible, notices to chat). */
        idle: Boolean = false,
        /** P2-4: the provider profile this run executes against (consent + audit fields). */
        provider: dev.phoneagent.data.ProviderProfile =
            dev.phoneagent.data.ProviderMigration.initialProfile(settings.baseUrl, settings.modelName),
    ): Boolean {
        if (isRunning) return false
        val service = PhoneAgentAccessibilityService.instance
        // T-1: an idle SURVEY run needs the screen — without the service it would
        // spin, so AgentService's autopilot-pause (start()==false) still holds.
        // A real task may run tool-only: Tier-1 native tools need no Accessibility.
        if (idle && service == null) return false

        StopStore.reset()
        isIdleRun = idle
        activeSettings = settings
        val runId = UUID.randomUUID().toString().take(8)
        // P4: the user's explicit task request IS the authorization scope. It expires
        // at every run exit (stop() and the job's finally below).
        dev.phoneagent.policy.TaskAuthorizationTracker.grant(runId, task)
        val audit = AuditLog(context)
        val appCtx = context.applicationContext
        // Absorb user.md + profile facts — capped, names only, never tokens.
        PromptBuilder.memorySummary = dev.phoneagent.memory.PhoneAbsorb.promptSummary(appCtx)
        if (!idle) {
            dev.phoneagent.memory.TaskLog.appendOpen(
                dev.phoneagent.memory.PhoneAbsorb.memoryDir(appCtx),
                task,
            )
        }

        var lastObservation: Observation? = null

        val metrics = context.resources.displayMetrics
        val capturer = service?.let { dev.phoneagent.observation.ScreenshotCapturer(it) }

        // Profile drives prompt size, output budget, temperature and timeout; an explicit
        // model-timeout setting overrides the profile's default.
        val profile = dev.phoneagent.llm.ModelProfiles.resolve(settings)
        val modelTimeoutMs = if (settings.modelTimeoutSeconds > 0) {
            settings.modelTimeoutSeconds * 1000L
        } else {
            profile.timeoutMs
        }

        val observer = ScreenObserver {
            withContext(Dispatchers.Main) {
                val builder = service?.treeBuilder ?: return@withContext null
                SettleWatcher.awaitSettled()
                // Capture before traversing; an event during the traversal or image
                // capture invalidates the observation rather than blessing a mixed tree.
                val snapshotVersion = PhoneAgentAccessibilityService.uiChanges.revisions.value.number
                val snapshot = builder.snapshot(maxNodes = treeNodeLimit(settings))

                var imageBase64: String? = null
                var imageW = 0
                var imageH = 0
                var marksText: String? = null
                var shotError: String? = null
                var secureCaptureFailed = false
                var shotGrabMs = 0L
                var shotEncodeMs = 0L

                // Capture per ObservationStrategy: NEVER on a password screen (hard rule),
                // always in VISION, and in ADAPTIVE only when the tree is too thin to act on.
                // P5-3: a request_screenshot hook force-captures ONCE — the password gate
                // still wins (strategy), and VisionGate (R4) still gates the bytes.
                val forceRequested = forceCaptureOnce
                if (forceRequested) forceCaptureOnce = false
                if (forceRequested && snapshot.passwordFieldsPresent) {
                    shotError = "Screenshot request skipped: password screen."
                }
                val capture = dev.phoneagent.observation.ObservationStrategy.shouldCaptureScreenshot(
                    mode = settings.observationMode,
                    nodeCount = snapshot.nodeCount,
                    treeText = snapshot.flat.text,
                    passwordFieldsPresent = snapshot.passwordFieldsPresent,
                    forceRequested = forceRequested,
                )
                if (capture) {
                    // P2-4: consent gate BEFORE capture — a blocked screenshot is never
                    // even taken (R4). The reason flows into Observation.screenshotError
                    // → loop lastError → UI + audit, so the run degrades to text-only
                    // observation with an explicit note instead of failing silently.
                    when (val gate = dev.phoneagent.observation.VisionGate.decide(provider)) {
                        is dev.phoneagent.observation.VisionGate.Decision.Block -> {
                            shotError = gate.reason
                        }
                        dev.phoneagent.observation.VisionGate.Decision.Attach -> {
                            // Non-null: the builder guard above returned when service was null.
                            val cap = capturer ?: return@withContext null
                            when (val shot = cap.capture(
                                maxDimension = settings.imageMaxDimension,
                                marks = snapshot.flat.nodes,
                                drawMarks = settings.setOfMarks,
                                jpegQuality = settings.jpegQuality
                            )) {
                                is dev.phoneagent.observation.ScreenshotCapturer.Result.Ok -> {
                                    imageBase64 = shot.shot.base64
                                    imageW = shot.shot.imageWidth
                                    imageH = shot.shot.imageHeight
                                    shotGrabMs = shot.shot.grabMs
                                    shotEncodeMs = shot.shot.encodeMs
                                    if (settings.setOfMarks) {
                                        marksText = dev.phoneagent.observation.SetOfMarks.describe(
                                            shot.shot.marks
                                        )
                                    }
                                }
                                is dev.phoneagent.observation.ScreenshotCapturer.Result.Failed -> {
                                    shotError = shot.reason
                                    secureCaptureFailed = shot.secure
                                }
                            }
                        }
                    }
                }

                Observation(
                    packageName = snapshot.packageName,
                    activityName = snapshot.activityName,
                    treeText = snapshot.flat.text,
                    hash = snapshot.hash,
                    nodeCount = snapshot.nodeCount,
                    truncated = snapshot.flat.truncated,
                    passwordFieldPresent = snapshot.passwordFieldsPresent,
                    screenshotBase64 = imageBase64,
                    imageWidth = imageW,
                    imageHeight = imageH,
                    marksText = marksText,
                    screenshotError = shotError,
                    secureCaptureFailed = secureCaptureFailed,
                    captureGrabMs = shotGrabMs,
                    captureEncodeMs = shotEncodeMs,
                    nodeLabels = snapshot.flat.nodes.mapNotNull { node ->
                        node.label?.let { node.nodeId to it }
                    }.toMap(),
                    nodeResources = snapshot.flat.nodes.mapNotNull { node ->
                        node.resourceId?.takeIf { it.isNotBlank() }
                            ?.let { node.nodeId to it }
                    }.toMap(),
                    editableNodes = snapshot.flat.nodes.filter { it.editable }
                        .map { it.nodeId }.toSet(),
                    stateVersion = snapshotVersion
                )
            }
        }

        // Screen gate: a denied screen ends the run before the model ever sees it.
        // T-1: screenRefused (false each observe, true only on Deny) feeds
        // AgentLoopOptions.screenRefusal so a refused screen never degrades into
        // tool-only mode; service-off leaves it false (tools may still run).
        var screenRefused = false
        val gatedObserver = ScreenObserver {
            screenRefused = false
            val snap = observer.observe()
            lastObservation = snap
            if (snap != null) {
                when (val decision = policy.checkScreen(snap)) {
                    is ScreenDecision.Deny -> {
                        screenRefused = true
                        audit.append(
                            AuditLog.Entry(
                                timestamp = System.currentTimeMillis(),
                                runId = runId,
                                step = 0,
                                packageName = snap.packageName,
                                thought = null,
                                action = "(screen check)",
                                result = decision.reason,
                                screenChanged = false,
                                decision = "deny-screen",
                                risk = null,
                                approval = null,
                                providerId = provider.id,
                                providerKind = provider.kind.name,
                                visionConsent = provider.screenshotsConsented
                            )
                        )
                        null
                    }
                    ScreenDecision.Allow -> snap
                }
            } else {
                null
            }
        }

        // One switch point for provider switching (Settings → Providers → Activate):
        // the profile's base URL selects the wire protocol — OpenAI-compatible or
        // Gemini native (see ProviderProtocol) — behind the same LlmBackend seam.
        val primaryBackend = createBackend(
            protocol = ProviderProtocol.fromBaseUrl(settings.baseUrl),
            baseUrl = settings.baseUrl,
            apiKey = apiKey,
            modelName = settings.modelName,
            localOnly = settings.localOnly,
            // Optional GBNF constraint (llama.cpp `grammar` field); null when the user has
            // not opted in, and auto-dropped by the backend if the server rejects it.
            // Gemini has no GBNF equivalent — createBackend drops it for that protocol.
            grammar = if (settings.grammarConstrained) {
                dev.phoneagent.llm.ActionGrammar.GBNF
            } else {
                null
            },
            // json_schema rung (the F1 fix) — default on; off only for the E2 matrix.
            schemaEnabled = settings.schemaConstrained,
            // P2-5 experiment (default OFF) — native tool-calls rung.
            toolCallsEnabled = settings.toolCallsExperiment,
            readTimeoutMs = modelTimeoutMs,
            reasoningEffort = dev.phoneagent.llm.resolveReasoningEffort(
                settings.reasoningEffort, settings.modelName,
            ),
        )
        val backend = withRateLimitFallback(primaryBackend, settings, modelTimeoutMs)

        var pendingDecision: ActionDecision = ActionDecision.Allow
        var pendingExplain: String? = null
        // T-1: Tier-1 native tools — registry + router in front of the loop. The
        // SAME execute lambda is the router's Tier-3 fallback, so FallbackRequired
        // and every non-tool action take the identical guarded path.
        val registry = dev.phoneagent.tools.ToolRegistry().apply {
            register(dev.phoneagent.tools.SearchContactsTool(appCtx))
            register(dev.phoneagent.tools.SendSmsTool(appCtx))
            register(dev.phoneagent.tools.SendWhatsAppTool(appCtx))
            register(dev.phoneagent.tools.OpenAppTool(appCtx))
            register(dev.phoneagent.tools.SetAlarmTool(appCtx))
        }
        val executeDevice: suspend (Action) -> String = { action ->
            if (action is Action.ReadFile) {
                // P4: inspection is read-only and runs off the accessibility path —
                // direct app-dir reads, SAF for user-granted trees, accurate errors.
                dev.phoneagent.service.FileAccessService.read(context.applicationContext, action)
            } else {
                executeOnDevice(service, action)
            }
        }
        val router = dev.phoneagent.tools.ToolRouter(
            registry = registry,
            choose = { ambiguous -> dev.phoneagent.ui.tools.ToolChooser.choose(ambiguous) },
            tier3 = executeDevice,
        )
        // Prompt's NATIVE TOOLS section mirrors the registry (omitted when empty).
        PromptBuilder.toolSchemas = router.enabledSchemas()
        val runner = GuardedActionRunner(
            gate = policy,
            approvals = ApprovalBroker,
            execute = executeDevice,
            currentObservation = { lastObservation },
            onDecision = { action, decision ->
                pendingDecision = decision
                pendingExplain = dev.phoneagent.policy.PolicyExplainer.toJson(action, decision)
            },
            taskId = { runId },
            // P4: every action requires a live task authorization (granted above,
            // revoked at stop/finish) — expired scope executes nothing.
            authorizationActive = {
                dev.phoneagent.policy.TaskAuthorizationTracker.isActive()
            },
            // Tri-platform: the runner lives in :core:agent now; the Android STOP
            // store is injected here so the choke point stays pure JVM.
            stopRequested = { StopStore.isStopRequested() },
            userHasControl = { StopStore.userHasControl() },
            userControlRevision = { StopStore.controlRevision() },
            observationCurrent = { observation ->
                !settings.experimentalStaleScreenGuard || (observation.stateVersion?.let { version ->
                    PhoneAgentAccessibilityService.uiChanges.revisions.value.number == version
                } ?: false)
            },
            tools = router,
        )

        val loop = AgentLoop(
            backend = backend,
            observer = gatedObserver,
            runner = runner,
            config = LoopConfig(
                task = task,
                runId = runId,
                maxSteps = settings.maxSteps,
                maxRuntimeMs = settings.maxRuntimeMinutes * 60_000L,
                dryRun = settings.dryRun,
                maxPromptChars = profile.promptBudgetChars,
                historyKeepVerbatim = profile.historyKeepVerbatim,
                temperature = profile.temperature,
                maxOutputTokens = profile.outputTokenBudget,
                contextWindow = settings.contextWindow
            ),
            screenBudgetChars = profile.treeBudgetChars,
            options = AgentLoopOptions(
                speed = settings.actionSpeed,
                screenWidthPx = metrics.widthPixels,
                screenHeightPx = metrics.heightPixels,
                modelTimeoutMs = modelTimeoutMs,
                stopRequested = { StopStore.isStopRequested() },
                onRequestScreenshot = { forceCaptureOnce = true },
                enableSpeculative = settings.actionSpeed ==
                    dev.phoneagent.agent.ActionSpeed.FAST ||
                    settings.actionSpeed == dev.phoneagent.agent.ActionSpeed.FASTEST,
                userHasControl = { StopStore.userHasControl() },
                userControlRevision = { StopStore.controlRevision() },
                uiRevision = { PhoneAgentAccessibilityService.windowChanges.revisions.value.number },
                awaitUiChange = if (service != null) {
                    { revision, timeout ->
                        PhoneAgentAccessibilityService.windowChanges.awaitAfter(revision, timeout)
                    }
                } else null,
                stepLog = { android.util.Log.i("CradelLatency", it) },
                finishSingleNativeCommand = true,
                // Hot path skips the tree walk only when the foreground app would not
                // change the policy outcome; otherwise the normal screen gate runs.
                nativeStartAllowed = { action ->
                    withContext(Dispatchers.Main) {
                        if (service == null) return@withContext true
                        val pkg = service.rootInActiveWindow?.packageName?.toString()
                            ?: return@withContext false
                        val foreground = Observation(
                            packageName = pkg,
                            activityName = dev.phoneagent.observation.ActivityTracker.current(),
                            treeText = "(foreground probe)",
                            hash = "probe",
                            nodeCount = 1,
                            truncated = false,
                        )
                        val blank = foreground.copy(packageName = null, activityName = null)
                        policy.checkScreen(foreground) is ScreenDecision.Allow &&
                            policy.checkAction(action, foreground) == policy.checkAction(action, blank)
                    }
                },
                onHighlight = { _, label ->
                    LiveHud.ensure(appCtx)
                    LiveHud.setAction(label)
                },
                // T-1: a REFUSED screen (denylist/secure window) must end the run,
                // never fall back to tool-only. Read from the gated observer above.
                screenRefusal = { screenRefused },
            )
        )

        job = scope.launch {
            val forward = launch {
                loop.state.collect { snapshot ->
                    _state.value = snapshot.copy(dryRun = settings.dryRun)
                }
            }
            val watcher = launch {
                StopStore.stopEvents.collect { event ->
                    if (event > 0 && StopStore.isStopRequested()) {
                        ApprovalBroker.cancelAll()
                        dev.phoneagent.ui.tools.ToolChooser.cancelAll()
                        stop()
                    }
                }
            }
            var lastAudited = 0
            var finished: RunOutcome? = null
            try {
                val outcome = loop.run()
                finished = outcome
                // Record measured speed for the settings screen (EMA inside the tracker).
                // Only when the server actually reported token usage — no invented numbers.
                loop.state.value.metrics.takeIf { it.completionTokens > 0 }?.let { m ->
                    dev.phoneagent.ui.settings.ThroughputTrackerHolder.tracker.record(
                        dev.phoneagent.llm.Throughput.Sample(
                            modelLabel = settings.modelName,
                            promptTokens = 0,
                            completionTokens = m.completionTokens,
                            elapsedMs = m.modelMsTotal.coerceAtLeast(1)
                        )
                    )
                }

                // Audit every step that the loop recorded (once).
                withContext(NonCancellable) {
                    val steps = loop.state.value.steps.drop(lastAudited)
                    lastAudited = loop.state.value.steps.size
                    for (step in steps) {
                        audit.append(
                            AuditLog.Entry(
                                timestamp = step.atMillis,
                                runId = runId,
                                step = step.index,
                                packageName = step.packageName,
                                thought = step.thought,
                                action = step.actionDetail,
                                result = step.result,
                                screenChanged = step.screenChanged,
                                decision = when (pendingDecision) {
                                    is ActionDecision.Deny -> "deny"
                                    is ActionDecision.RequireApproval -> "approval"
                                    ActionDecision.Allow -> "allow"
                                },
                                risk = (pendingDecision as? ActionDecision.RequireApproval)
                                    ?.risk?.label,
                                // P1 root-cause fix: granted approvals were logged as
                                // null (audit showed policy=approval:granted with no
                                // approval evidence). The runner is the authority.
                                approval = runner.lastApproval(),
                                rawModelOutput = step.rawModelOutput,
                                parsedJson = step.parsedJson,
                                finishReason = step.finishReason,
                                constraintsSent = step.constraintsSent,
                                rung = step.rung,
                                policyDecision = step.policyDecision,
                                policyExplain = pendingExplain,
                                relevance = step.relevance,
                                contextContractTokens = step.contextContractTokens,
                                executionStarted = step.executionStarted,
                                settled = step.settled,
                                verified = step.verified,
                                retryOf = step.retryOf,
                                attemptRetries = step.attemptRetries,
                                budgetMs = step.budgetMs,
                                latenciesMs = step.latenciesMs,
                                requestHash = step.requestHash,
                                requestChars = step.requestChars,
                                requestBodyRedacted = step.requestBodyRedacted,
                                providerId = provider.id,
                                providerKind = provider.kind.name,
                                visionConsent = provider.screenshotsConsented
                            )
                        )
                    }
                    audit.append(
                        AuditLog.Entry(
                            timestamp = System.currentTimeMillis(),
                            runId = runId,
                            step = loop.state.value.stepCount,
                            packageName = _state.value.currentPackage,
                            thought = null,
                            action = "(run finished)",
                            result = "${outcome} | ${loop.state.value.metrics.summary()}",
                            screenChanged = false,
                            decision = "end",
                            risk = null,
                            approval = null,
                            rawModelOutput = loop.state.value.lastRawModelOutput,
                            parsedJson = loop.state.value.lastParsedJson,
                            finishReason = loop.state.value.lastFinishReason,
                            constraintsSent = loop.state.value.lastConstraintsSent,
                            providerId = provider.id,
                            providerKind = provider.kind.name,
                            visionConsent = provider.screenshotsConsented
                        )
                    )
                }
            } finally {
                forward.cancel()
                watcher.cancel()
                // P4: task authorization expires the moment the task ends — success,
                // failure, timeout or crash all land here.
                dev.phoneagent.policy.TaskAuthorizationTracker.revoke()
                if (!idle) {
                    dev.phoneagent.memory.TaskLog.mark(
                        dev.phoneagent.memory.PhoneAbsorb.memoryDir(appCtx),
                        task,
                        done = finished is RunOutcome.Success,
                    )
                }
                activeSettings = null
            }
        }
        return true
    }

    private suspend fun executeOnDevice(
        service: PhoneAgentAccessibilityService?,
        action: Action
    ): String = withContext(Dispatchers.Main) {
        val executor: ActionExecutor = service?.executor
            ?: return@withContext "FAILED: Accessibility service is not connected; action skipped."
        when (val result = executor.execute(action)) {
            is ActionExecutor.Result.Ok -> result.detail
            is ActionExecutor.Result.Failed -> "FAILED: ${result.reason}"
            ActionExecutor.Result.Cancelled -> "CANCELLED by the user"
        }
    }

    /** Cancels the run immediately. The loop treats cancellation as StoppedByUser. */
    fun stop() {
        // P5: clear a pending approval HERE, not only in the watcher — paths that
        // cancel the job directly (ACTION_STOP) can kill the watcher before it
        // observes the stop event, which would leave a stale dialog + ongoing
        // notification that no live request can ever answer.
        ApprovalBroker.cancelAll()
        dev.phoneagent.ui.tools.ToolChooser.cancelAll()
        // P4: cancellation expires task authorization immediately — before the job's
        // finally runs, so no late iteration can slip through.
        dev.phoneagent.policy.TaskAuthorizationTracker.revoke()
        job?.cancel()
        job = null
        PhoneAgentAccessibilityService.instance?.emergencyStop()
        _state.value = _state.value.copy(
            status = RunStatus.STOPPED,
            outcome = RunOutcome.StoppedByUser
        )
    }

    fun clear() {
        if (!isRunning) _state.value = RunSnapshot()
    }

    fun treeNodeLimit(settings: AppSettings): Int =
        if (settings.observationMode == dev.phoneagent.data.ObservationMode.VISION) {
            UiTreeFormatter.DEFAULT_MAX_NODES / 2
        } else {
            UiTreeFormatter.DEFAULT_MAX_NODES
        }
}
