package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import dev.phoneagent.actions.ActionParser
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.LlmFailure
import dev.phoneagent.llm.actionJsonText
import dev.phoneagent.observation.CoordinateMapper
import dev.phoneagent.observation.NodeResolver
import dev.phoneagent.observation.awaitUiUpdate
import dev.phoneagent.policy.UntrustedContent
import dev.phoneagent.recovery.ProviderRetryPolicy
import dev.phoneagent.tools.ToolResult
import kotlin.random.Random
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * observe -> reason -> act -> verify -> repeat.
 *
 * Deliberate design choices:
 *  - No Android imports. Everything device-specific arrives through [ScreenObserver] and
 *    [ActionRunner], so the whole loop (including retries, loop detection, verification and
 *    cancellation) is unit tested on the JVM.
 *  - Cancellation is cooperative: a STOP cancels the caller's job, which cancels the in-flight
 *    model request (OkHttp call inside a coroutine) and the gesture. Checks are re-run between
 *    every await so a stop lands within one network/gesture boundary, not one full step.
 *  - Verification is explicit: the screen hash after the action is compared with the hash
 *    before it, and "no visible change" is reported to the model instead of being hidden.
 *  - Nothing here decides what is allowed. Policy (Phase 4) wraps [ActionRunner].
 */
class AgentLoop(
    private val backend: LlmBackend,
    private val observer: ScreenObserver,
    private val runner: ActionRunner,
    private val config: LoopConfig,
    private val screenBudgetChars: Int = 4000,
    private val options: AgentLoopOptions = AgentLoopOptions()
) {
    private val _state = MutableStateFlow(RunSnapshot(task = config.task, dryRun = config.dryRun))
    val state: StateFlow<RunSnapshot> = _state.asStateFlow()

    // Loop instances contain mutable task history and must never run twice concurrently
    // (or be reused after completion). A platform scheduler must still lease task IDs.
    private val claimed = AtomicBoolean(false)
    private val steps = ArrayList<StepRecord>()
    private val verbatimHistory = ArrayDeque<String>()
    private val summarized = ArrayList<StepRecord>()
    private var startedAt = 0L

    suspend fun run(): RunOutcome {
        if (!claimed.compareAndSet(false, true)) {
            return RunOutcome.Failed("This agent loop is already running or has finished.")
        }
        startedAt = System.currentTimeMillis()
        update {
            it.copy(
                status = RunStatus.RUNNING,
                startedAtMillis = startedAt,
                task = config.task,
                maxSteps = config.maxSteps,
            )
        }

        val deadline = startedAt + config.maxRuntimeMs
        val guard = LoopGuard(config.loopAbortThreshold)
        /** P2: deterministic task-state + action relevance (anchors from the task text). */
        val taskState = TaskStateTracker(config.task)
        val runKey = config.runId.ifBlank { "run-${startedAt.toString(16)}" }
        val slots = TaskSlots.isolate(runKey, config.task)
        var order = ActionOrder(slots)
        /** First step index per (screen hash, action signature) — feeds StepRecord.retryOf. */
        val actionFirstIndex = HashMap<String, Int>()
        // Recovery-ladder state (§14): set when the guard escalates, applied to the NEXT
        // request/observation, cleared when the screen verifiably changes.
        var forceShortPrompt = false
        var forceReobserve = false
        var stepIndex = 0
        var previousPackage: String? = null
        var unchangedStreak = 0
        // A provider retry is always a new observation and model plan, never a replay.
        var providerRetryAttempt = 0
        var recoveringProvider = false
        // Tier-1 tool context: true only after a native tool fully handled a step
        // (Success without handoff) — the next step then runs on a synthetic
        // observation with zero observer calls (no UI tree, no screenshot).
        // Cleared when a UI action is blocked in a synthetic step (re-observe next)
        // or when a real observation happens again.
        var nativeContext = false
        // An app handoff is verified by the NEXT step's observation, never by an
        // extra observe/settle inside the native action's own step.
        var pendingHandoff: PendingHandoff? = null

        val plainOpen = if (options.finishSingleNativeCommand) {
            SingleCommand.plainOpenTarget(config.task)
        } else {
            null
        }

        try {
            stepLoop@ while (stepIndex < config.maxSteps) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() > deadline) {
                    return finish(RunOutcome.TimedOut("Runtime limit of ${config.maxRuntimeMs / 60000} min reached."))
                }

                val controlRevision = options.userControlRevision()

                // ---- observe
                update { it.copy(status = stepStatus(forceShortPrompt || forceReobserve)) }
                val hotStarted = System.nanoTime()
                // A plain "message X" is one native call: ask for it with no UI tree at
                // all, instead of opening the app and sending its screen to the model.
                val directSend = if (stepIndex == 0 && !recoveringProvider) directSendProbe(slots) else null
                val toolOnlyStart = directSend != null && !forceReobserve &&
                    runner.handlesNatively(directSend) && options.nativeStartAllowed(directSend)
                val hot = if (stepIndex == 0 && !recoveringProvider && !toolOnlyStart) {
                    plainOpen?.let { Action.OpenApp(it) }
                        ?.takeIf { runner.handlesNatively(it) }
                        ?: NativeHotPath.commit(slots)
                } else {
                    null
                }
                // A hot-path native tool needs no screen at all: decide BEFORE observing.
                val nativeStart = hot != null && !forceReobserve &&
                    runner.handlesNatively(hot) && options.nativeStartAllowed(hot)
                val hotPathMs = (System.nanoTime() - hotStarted) / 1_000_000
                var syntheticStep = false
                var observeMs = 0L
                var settleMs = 0L
                val handoff = pendingHandoff
                pendingHandoff = null
                if (handoff != null) {
                    val settleStarted = System.nanoTime()
                    // Returns on the first window event after dispatch, else times out.
                    awaitUiUpdate(
                        handoff.revision,
                        if (options.awaitUiChange != null) options.handoffTimeoutMs else options.delayAfter(),
                        options.awaitUiChange,
                    )
                    settleMs = (System.nanoTime() - settleStarted) / 1_000_000
                }
                val observeStarted = System.nanoTime()
                var before: Observation
                if (nativeStart || toolOnlyStart || (nativeContext && !forceReobserve)) {
                    // Tier-1 handled the previous step: skip collecting the UI tree and
                    // screenshot entirely (the token/latency save the tool layer exists for).
                    before = toolContextObservation()
                    syntheticStep = true
                } else {
                    val observed = observer.observe()
                    if (observed == null) {
                        // Screen unavailable. Tier-1 tools may still run (tool-only mode);
                        // a screen REFUSAL (denylist/secure window) must keep ending the run.
                        if (runner.handlesNative() && !options.screenRefusal()) {
                            before = toolContextObservation()
                            syntheticStep = true
                            // T2 asked for a re-observe; we tried and there is no screen.
                            // Stop reporting RECOVERING — the synthetic context IS the state.
                            forceReobserve = false
                        } else {
                            return finish(RunOutcome.Failed("Could not read the screen (accessibility service not connected?)."))
                        }
                    } else {
                        before = observed
                        // A real screen ends any tool-only context (incl. T2's forced re-observe).
                        nativeContext = false
                        before.screenshotError?.let { err ->
                            update { it.copy(lastError = err) }
                        }
                        if (before.isEmpty) {
                            return finish(
                                RunOutcome.Failed(
                                    "The screen has no readable content. It may be a secure (FLAG_SECURE) screen, " +
                                        "a blank window, or the app is still loading. Handing control back to you."
                                )
                            )
                        }
                        // Recovery ladder T2: a fresh settle + snapshot before spending another
                        // request on a screen we keep failing against.
                        if (forceReobserve) {
                            forceReobserve = false
                            delay(options.extraSettleMs)
                            val again = observer.observe()
                            if (again == null) {
                                if (runner.handlesNative() && !options.screenRefusal()) {
                                    before = toolContextObservation()
                                    syntheticStep = true
                                } else {
                                    return finish(RunOutcome.Failed("Could not read the screen (accessibility service not connected?)."))
                                }
                            } else if (again.isEmpty) {
                                return finish(
                                    RunOutcome.Failed(
                                        "The screen has no readable content after re-observation. " +
                                            "Handing control back to you."
                                    )
                                )
                            } else {
                                before = again
                            }
                        }
                    }
                }

                // Exactly 0 when no screen was collected.
                if (!syntheticStep) observeMs = (System.nanoTime() - observeStarted) / 1_000_000
                if (handoff != null && !syntheticStep && confirmHandoff(handoff, before)) {
                    order.refresh(before.treeText)
                    guard.onScreenChanged()
                    unchangedStreak = 0
                }

                // ---- reason (with up to N retries on malformed output)
                val injectionReport = UntrustedContent.scan(before.treeText)
                var parsed: ActionParser.Parsed? = null
                var lastError: String? = null
                var attempts = 0
                if (hot != null) {
                    parsed = ActionParser.Parsed(thought = "native hot path", action = hot)
                }
                if (parsed == null && options.enableSpeculative && stepIndex == 0 && !recoveringProvider &&
                    !toolOnlyStart
                ) {
                    SpeculativeStart.propose(config.task, before.treeText)?.let { fast ->
                        parsed = ActionParser.Parsed(thought = "speculative", action = fast)
                    }
                }
                var lastRaw: String? = null
                var lastCandidate: String? = null
                // P1-1 audit fields, filled during the attempt loop, read when the record
                // for this step is built (values are from the final attempt).
                var stepContractTokens: Int? = null
                var stepLatencies: Map<String, Long>? = null
                var promptMs = 0L
                var llmMs = 0L

                while (parsed == null && attempts <= config.maxRetriesPerStep) {
                    currentCoroutineContext().ensureActive()
                    update { it.copy(status = RunStatus.AWAITING_MODEL, lastError = lastError) }

                    // Requirement: never resend the identical expensive image prompt. The
                    // first attempt of a step carries the screenshot; retries (same screen,
                    // same bytes) go text-only with the correction hint — the accessibility
                    // tree is the primary source of UI state either way. Recovery ladder T1
                    // (forceShortPrompt) also drops history and the image for the next try.
                    val sendImage = attempts == 0 && !forceShortPrompt && before.hasImage &&
                        !before.screenshotBase64.isNullOrBlank() && options.speed.allowVision
                    val promptObservation = if (sendImage) {
                        before
                    } else {
                        before.copy(screenshotBase64 = null, marksText = null)
                    }

                    val promptStarted = System.nanoTime()
                    val prompt = PromptBuilder.userPrompt(
                        task = config.task,
                        observation = promptObservation,
                        history = if (forceShortPrompt) emptyList() else historyLines(),
                        lastError = lastError,
                        screenBudgetChars = TokenBudget.treeBudgetChars(
                            config.maxPromptChars,
                            PromptBuilder.systemPrompt().length + 500,
                            reserveForReplyChars = 500
                        ).coerceAtMost(screenBudgetChars),
                        stepIndex = stepIndex,
                        maxSteps = config.maxSteps,
                        previousPackage = previousPackage,
                        unchangedStreak = unchangedStreak,
                        taskStateLine = buildString {
                            taskState.promptLine()?.let { append(it) }
                            options.pollDirective()?.takeIf { it.isNotBlank() }?.let { d ->
                                if (isNotEmpty()) append('\n')
                                append("LIVE DIRECTIVE (user, now): ")
                                append(d.take(400))
                            }
                        }.ifBlank { null }
                    )

                    // Tool-selection turns (no screen collected) carry the compact system
                    // prompt and no Accessibility dump.
                    val systemPrompt = if (syntheticStep) PromptBuilder.toolTurnSystemPrompt() else prompt.system
                    promptMs += (System.nanoTime() - promptStarted) / 1_000_000
                    val imageBytes = if (sendImage) {
                        (before.screenshotBase64?.length ?: 0) * 3L / 4
                    } else {
                        0L
                    }

                    // Context contract (master prompt §13): refuse BEFORE spending a request
                    // the server cannot hold. Text + attached image + reply reserve must fit
                    // the configured window — a truncated system prompt (H6) shows up as a
                    // silent behaviour change, so we fail loudly instead. Retries without the
                    // screenshot re-check with the smaller payload.
                    val contract = TokenBudget.contextContract(
                        system = systemPrompt,
                        user = prompt.user,
                        imageBytes = imageBytes,
                        maxOutputTokens = config.maxOutputTokens,
                        contextWindow = config.contextWindow
                    )
                    if (!contract.fits) {
                        return finish(RunOutcome.Failed(contract.refusal()))
                    }
                    stepContractTokens = contract.totalTokens

                    val requestStarted = System.nanoTime()
                    val reply = try {
                        withTimeoutOrNull(options.modelTimeoutMs) {
                            val image = before.screenshotBase64
                            if (sendImage && image != null) {
                                backend.completeVision(
                                    systemPrompt = systemPrompt,
                                    userPrompt = prompt.user,
                                    jpegBase64 = image,
                                    temperature = config.temperature,
                                    maxTokens = config.maxOutputTokens
                                )
                            } else {
                                backend.complete(
                                    messages = listOf(
                                        ChatMessage.system(systemPrompt),
                                        ChatMessage.user(prompt.user)
                                    ),
                                    temperature = config.temperature,
                                    maxTokens = config.maxOutputTokens
                                )
                            }
                        } ?: run {
                            // Timeout is a measured outcome: count it, then fail fast — a dead
                            // or frozen endpoint must not be retried as a malformed reply.
                            update { s ->
                                s.copy(
                                    metrics = s.metrics.plus(
                                        promptChars = prompt.estimatedChars,
                                        modelMs = (System.nanoTime() - requestStarted) / 1_000_000,
                                        ttfbMs = null,
                                        completionTokens = 0,
                                        timeout = true,
                                        imageBytes = imageBytes,
                                        captureMs = if (attempts == 0) before.captureGrabMs else 0L,
                                        encodeMs = if (attempts == 0) before.captureEncodeMs else 0L,
                                        serializeMs = backend.lastSerializeMs ?: 0L
                                    )
                                )
                            }
                            return finish(
                                RunOutcome.TimedOut(
                                    "The model did not answer within ${options.modelTimeoutMs / 1000}s."
                                )
                            )
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        val failure = e as? LlmFailure.Http
                        val plan = when {
                            failure != null && !ProviderRetryPolicy.isPermanentQuotaFailure(failure.message.orEmpty()) ->
                                ProviderRetryPolicy.plan(failure.code, failure.retryHeaders, providerRetryAttempt + 1,
                                    System.currentTimeMillis(), Random.nextLong(0, 1001))
                            e is LlmFailure.Unreachable && providerRetryAttempt < 3 ->
                                ProviderRetryPolicy.Plan((3_000L shl providerRetryAttempt) + Random.nextLong(0, 1001), "network backoff")
                            else -> null
                        }
                        if (plan == null) return finish(RunOutcome.Failed(describeFailure(e)))
                        // A changed screen does not prove the intended effect succeeded.
                        // Nor can an action signature recognize semantic duplicates. Until
                        // action reconciliation exists, never auto-resume after a dispatch.
                        val limited = failure?.takeIf { it.code == 429 }
                            ?.let { ProviderRetryPolicy.rateLimitMessage(it.message.orEmpty()) }
                        if (steps.any { it.executionStarted }) {
                            if (limited != null) {
                                return finish(RunOutcome.Failed("$limited The task stopped after an action, so check the current screen before restarting."))
                            }
                            // The cause (HTTP status / exception) lands in the audit's
                            // "(run finished)" line, so 429s are not hidden.
                            return finish(RunOutcome.Failed("Provider unavailable after an action (${errorCause(e)}); inspect the current screen before restarting. Automatic recovery requires action reconciliation."))
                        }
                        val remaining = deadline - System.currentTimeMillis()
                        // Long cooldowns need a durable scheduler, not a sleeping service.
                        if (plan.delayMs > 60_000L || plan.delayMs >= remaining) {
                            return finish(RunOutcome.Failed(limited ?: "Provider cooldown (${plan.delayMs / 1000}s, ${plan.source}) exceeds the in-process recovery window. Inspect the task before restarting."))
                        }
                        providerRetryAttempt++
                        recoveringProvider = true
                        update { it.copy(status = RunStatus.RECOVERING,
                            lastError = "Provider temporarily unavailable; retrying after ${plan.delayMs / 1000}s (${plan.source}).") }
                        var waitRemaining = plan.delayMs
                        while (waitRemaining > 0) {
                            if (options.stopRequested()) return finish(RunOutcome.StoppedByUser)
                            val interval = minOf(waitRemaining, 250L)
                            delay(interval)
                            waitRemaining -= interval
                        }
                        if (options.stopRequested()) return finish(RunOutcome.StoppedByUser)
                        // The outer loop discards the old observation and all coordinates.
                        continue@stepLoop
                    }
                    providerRetryAttempt = 0

                    // Measured per-request metrics (prompt size, wall clock, TTFB, usage,
                    // image payload — the levers for diagnosing slow requests). The same
                    // numbers are also kept per step for the audit record (P1-1).
                    val modelMs = (System.nanoTime() - requestStarted) / 1_000_000
                    llmMs += modelMs
                    stepLatencies = buildMap {
                        if (attempts == 0) {
                            put("capture", before.captureGrabMs)
                            put("encode", before.captureEncodeMs)
                        }
                        backend.lastSerializeMs?.let { put("serialize", it) }
                        put("model", modelMs)
                        backend.lastTtfbMs?.let { put("ttfb", it) }
                        reply.timings?.promptMs?.toLong()?.let { put("prefill", it) }
                        reply.timings?.predictedMs?.toLong()?.let { put("generation", it) }
                        reply.timings?.cachedMs?.toLong()?.let { put("kv_cache", it) }
                    }
                    update { s ->
                        s.copy(
                            metrics = s.metrics.plus(
                                promptChars = prompt.estimatedChars,
                                modelMs = modelMs,
                                ttfbMs = backend.lastTtfbMs,
                                completionTokens = reply.usage?.completionTokens ?: 0,
                                promptTokens = reply.usage?.promptTokens ?: 0,
                                imageBytes = imageBytes,
                                captureMs = if (attempts == 0) before.captureGrabMs else 0L,
                                encodeMs = if (attempts == 0) before.captureEncodeMs else 0L,
                                serializeMs = backend.lastSerializeMs ?: 0L,
                                prefillMs = reply.timings?.promptMs?.toLong() ?: 0L,
                                generationMs = reply.timings?.predictedMs?.toLong() ?: 0L,
                                kvCacheMs = reply.timings?.cachedMs?.toLong() ?: 0L,
                                kvCacheTokens = reply.timings?.cachedN ?: 0L
                            )
                        )
                    }

                    // Capture the EXACT reply before parsing — raw first, extracted JSON
                    // second. Both are exposed in the run view and the audit log whether the
                    // reply parses or not (this is how format drift gets diagnosed).
                    // content first; tool_calls function.arguments as the P2-5 fallback
                    val content = reply.actionJsonText()
                    lastRaw = content?.take(4000)
                    lastCandidate = content?.let { ActionParser.extractJsonObject(it) }
                    val finishReason = backend.lastFinishReason
                        ?: reply.choices.firstOrNull()?.finishReason
                    val constraintsSent = backend.lastConstraintsSent
                    update {
                        it.copy(
                            lastRawModelOutput = lastRaw,
                            lastParsedJson = lastCandidate,
                            lastFinishReason = finishReason,
                            lastConstraintsSent = constraintsSent
                        )
                    }
                    when (val result = ActionParser.parse(content)) {
                        is ActionParser.Result.Ok -> parsed = result.value
                        is ActionParser.Result.Error -> {
                            // Kind-aware minimal correction: each retry prompt differs from the
                            // last (attempt marker + targeted hint), so we never resend the
                            // identical request after the same failure.
                            lastError = correctionText(result, attempts + 1)
                            attempts += 1
                            update {
                                it.copy(
                                    lastError = lastError,
                                    metrics = it.metrics.copy(
                                        invalidResponses = it.metrics.invalidResponses + 1
                                    )
                                )
                            }
                        }
                    }
                }

                if (parsed == null) {
                    return finish(
                        RunOutcome.Failed(
                            "The model did not produce a valid action after " +
                                "${config.maxRetriesPerStep + 1} attempts. Last error: $lastError"
                        )
                    )
                }

                val parsedAction: ActionParser.Parsed = parsed
                val rawAction = parsedAction.action

                // In vision mode the model sees a downscaled image, so any raw tap is in image
                // space. Rescale to real screen pixels here, once, before policy or execution.
                val rescaled: Action = if (before.hasImage &&
                    before.imageWidth > 0 && before.imageHeight > 0
                ) {
                    when (rawAction) {
                        is Action.Tap -> {
                            val mapper = CoordinateMapper(
                                before.imageWidth,
                                before.imageHeight,
                                options.screenWidthPx,
                                options.screenHeightPx
                            )
                            val (sx, sy) = mapper.toScreen(rawAction.x, rawAction.y)
                            Action.Tap(sx, sy)
                        }
                        else -> rawAction
                    }
                } else {
                    rawAction
                }

                // Prefer node actions: when the (screen-space) tap point provably sits inside
                // a tappable node's bounds, upgrade to tap_node. Pure lookup — if no node
                // claims the point, the coordinate tap is kept unchanged (never guess).
                val action: Action = if (rescaled is Action.Tap) {
                    NodeResolver.tapUpgrade(before.treeText, rescaled.x, rescaled.y)
                        ?.let { Action.TapNode(it) } ?: rescaled
                } else {
                    rescaled
                }
                parsedAction.thought?.let { thought -> update { it.copy(lastThought = thought) } }

                // A human may have changed the screen while the model was thinking.
                // Discard the entire plan, including terminal conclusions, after handback.
                if (options.userHasControl() || options.userControlRevision() != controlRevision) {
                    while (options.userHasControl()) {
                        update { it.copy(status = RunStatus.PAUSED) }
                        if (options.stopRequested()) return finish(RunOutcome.StoppedByUser)
                        if (System.currentTimeMillis() > deadline) {
                            return finish(RunOutcome.TimedOut("Runtime limit reached while waiting for user control."))
                        }
                        delay(25)
                    }
                    order = ActionOrder(slots)
                    lastError = "User took control; screen may have changed. Re-observe and replan."
                    continue
                }

                // ---- terminal actions
                when (action) {
                    is Action.Done -> {
                        val verdict = DonePostcondition.evaluate(
                            task = config.task,
                            summary = action.summary,
                            treeText = before.treeText,
                            slots = slots,
                        )
                        return when (verdict) {
                            is DonePostcondition.Verdict.Verified ->
                                finish(RunOutcome.Success(verdict.summary))
                            is DonePostcondition.Verdict.Unverified ->
                                finish(RunOutcome.Success(verdict.summary), forceUnverified = true)
                        }
                    }
                    is Action.Fail -> return finish(RunOutcome.Failed(action.reason))
                    // D: asking the human is a WAITING state, not a failure — the run
                    // ended because it needs an answer, and the UI says exactly that.
                    is Action.AskUser -> return finish(RunOutcome.NeedsInput(action.question))
                    // P5-3: not terminal — ask for a forced capture, then flow through
                    // guard/act/verify like any other step (executor is a no-op).
                    is Action.RequestScreenshot -> options.onRequestScreenshot()
                    else -> Unit
                }

                // ---- loop detection (before acting, so we never repeat a useless action)
                var repeatedTap: String? = null
                if (action is Action.TapNode && !config.dryRun) {
                    val target = action.nodeId + "|" +
                        ActionOrder.nodeQuoted(before.treeText, action.nodeId).orEmpty()
                    when (guard.recordTap(before.hash, target)) {
                        LoopGuard.TapVerdict.STOP -> return finish(
                            RunOutcome.Failed(
                                "Stopped: tap_node ${action.nodeId} kept being repeated without " +
                                    "finishing the task. This needs your input."
                            )
                        )
                        LoopGuard.TapVerdict.REPLAN -> repeatedTap =
                            "Repeated tap ${action.nodeId}: choose a different action, or fail."
                        LoopGuard.TapVerdict.ALLOW -> Unit
                    }
                } else {
                    guard.recordNonTap()
                }
                when (val verdict = guard.record(before.hash, action.signature())) {
                    is LoopGuard.Verdict.Abort -> return finish(RunOutcome.Aborted(verdict.reason))
                    is LoopGuard.Verdict.Recover -> when (verdict.tier) {
                        // T1: next request goes out without history or screenshot.
                        1 -> {
                            forceShortPrompt = true
                            lastError = verdict.reason
                        }
                        // T2: next step re-observes first (T1 stays in effect).
                        2 -> {
                            forceShortPrompt = true
                            forceReobserve = true
                            lastError = verdict.reason
                        }
                        // T3: the ladder is exhausted — hand the decision to the human.
                        else -> return finish(RunOutcome.Failed(verdict.reason))
                    }
                    is LoopGuard.Verdict.Proceed -> verdict.warning?.let { lastError = it }
                }

                // ---- act
                // Check again after loop detection, immediately before dispatch.
                if (options.userHasControl() || options.userControlRevision() != controlRevision) {
                    order = ActionOrder(slots)
                    lastError = "User took control; screen may have changed. Re-observe and replan."
                    continue
                }
                options.onHighlight(
                    (action as? Action.TapNode)?.nodeId.orEmpty(),
                    action.overlayLine(),
                )
                update { it.copy(status = RunStatus.ACTING) }
                // Tier-1 tool context: UI traversal has no screen to aim at — block it
                // (reason fed back to the model) and force a fresh observation next step.
                val uiTraversal = action is Action.Tap || action is Action.TapNode ||
                    action is Action.Swipe || action is Action.Scroll || action is Action.TypeText
                val syntheticUiBlock = syntheticStep && uiTraversal
                val blocked = if (syntheticUiBlock) {
                    "no screen was collected (native tool context); UI actions need a fresh observation"
                } else {
                    repeatedTap ?: order.block(action, before.treeText)
                }
                if (blocked != null) lastError = blocked
                val dispatchRevision = options.uiRevision()
                val dispatchStarted = System.nanoTime()
                val resultLine = when {
                    blocked != null -> "BLOCKED: $blocked"
                    config.dryRun -> "DRY RUN: not executed"
                    else -> {
                        try {
                            runner.run(action)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (e: Exception) {
                            "FAILED: action threw ${e::class.simpleName}: ${e.message}"
                        }
                    }
                }
                val dispatchMs = (System.nanoTime() - dispatchStarted) / 1_000_000
                if (blocked == null && !config.dryRun && actionSucceeded(resultLine)) {
                    order.note(action, before.treeText)
                }

                // Tier-1 outcome — only meaningful when run() actually executed this step
                // (blocked/dry-run never reach the router; a stale result must not leak in).
                val toolResult: ToolResult? = if (blocked == null && !config.dryRun) {
                    runner.lastToolResult()
                } else {
                    null
                }
                val toolSuccess = toolResult as? ToolResult.Success
                // handedOff=true (SMS/WhatsApp/app handoff) means another app opened:
                // the screen changed, so verification and the next observation still apply.
                val tier1Success = toolSuccess != null && toolSuccess.data["handedOff"] != true
                val ambiguous = toolResult as? ToolResult.Ambiguous
                val sendTool = action is Action.SendWhatsApp || action is Action.SendSms
                if (sendTool && toolSuccess != null) order.markPrefilled()
                // Native context persists only on a fully-handled tool step; anything
                // else (blocked, failed, handoff, plain executor) needs a real screen again.
                nativeContext = tier1Success

                // ---- verify
                val verifyStarted = System.nanoTime()
                var changed = false
                var settledOk = false
                var changeDetail: String? = null
                var afterHash = before.hash
                var afterPackage: String? = null
                // Tier-1 fully handled it (nothing on screen to observe), an ambiguous
                // pause (nothing was executed), or a UI action blocked on a synthetic
                // screen (the next step re-observes anyway).
                // Any successful native tool (handoff or not) skips this step's
                // observe + settle; a handoff is confirmed by the next observation.
                val skipVerify = toolSuccess != null || ambiguous != null || syntheticUiBlock ||
                    nativeStart || (syntheticStep && action is Action.Wait)
                // A tier-1 success is real progress: T1's history-dropping hold must not
                // outlive it (verify never runs on this path, so `changed` can't clear it).
                if (toolSuccess != null) forceShortPrompt = false
                var verifyRan = false
                if (!config.dryRun && !skipVerify) {
                    verifyRan = true
                    val wait = options.delayAfter()
                    if (wait > 0) {
                        if (blocked == null && actionSucceeded(resultLine)) {
                            // Events only shorten the existing pacing wait. They are not
                            // verification: a full post-action observation still follows.
                            awaitUiUpdate(dispatchRevision, wait, options.awaitUiChange)
                        } else {
                            delay(wait)
                        }
                    }
                    var after = withTimeoutOrNull(options.verifyTimeout()) { observer.observe() }
                    // The interface may still be settling: in text mode (no screenshot to
                    // re-capture) give it one short extra beat and re-observe once before
                    // reporting "no change". Vision mode skips this — a re-capture costs
                    // tokens and risks OEM screenshot rate limits. Fast/Fastest skip the
                    // extra pass — that beat is the old loop's largest avoidable wait.
                    if (after != null && !before.hasImage &&
                        after.hash == before.hash && after.packageName == before.packageName &&
                        options.speed.extraVerifyPass
                    ) {
                        val extra = options.extraSettle()
                        if (extra > 0) awaitUiUpdate(options.uiRevision(), extra, options.awaitUiChange)
                        after = withTimeoutOrNull(options.verifyTimeout()) { observer.observe() }
                    }
                    if (after != null) {
                        settledOk = true
                        afterHash = after.hash
                        afterPackage = after.packageName
                        order.refresh(after.treeText)
                        // P1-4: hash, package AND activity each prove an effect; the line
                        // diff then says which node changed (node-level feedback).
                        changed = after.hash != before.hash ||
                            (after.packageName != null && after.packageName != before.packageName) ||
                            (after.activityName != null && after.activityName != before.activityName)
                        changeDetail = if (changed) {
                            dev.phoneagent.observation.ScreenDiff
                                .summarize(before.treeText, after.treeText)
                        } else {
                            null
                        }
                    }
                }

                val verifyMs = (System.nanoTime() - verifyStarted) / 1_000_000
                if (changed) {
                    guard.onScreenChanged()
                    // Progress: the ladder resets with the screen.
                    forceShortPrompt = false
                    forceReobserve = false
                }

                val ran = blocked == null && !config.dryRun
                val policyMs = if (ran) runner.lastPolicyMs() ?: 0L else 0L
                val executeMs = if (ran) runner.lastExecuteMs() ?: dispatchMs else 0L
                options.stepLog(
                    "step=${stepIndex + 1} action=${action.name} hotpath=${hotPathMs}ms " +
                        "observe=${observeMs}ms llm=${llmMs}ms policy=${policyMs}ms " +
                        "execute=${executeMs}ms settle=${settleMs + if (verifyRan) verifyMs else 0L}ms"
                )

                // Retry linkage: same action on the same screen hash as an earlier step.
                val actionKey = "${before.hash}|${action.signature()}"
                val priorIndex = actionFirstIndex.putIfAbsent(actionKey, stepIndex)

                val screenNote = if (changed) {
                    " | screen: ${changeDetail ?: "changed (no text diff)"}"
                } else {
                    ""
                }
                // P2: record task-state relevance of this step (deterministic; feeds the
                // next prompt's TASK STATE line and the audit `relevance` field).
                val stepRelevance = taskState.recordStep(
                    action.describe(),
                    afterPackage ?: before.packageName
                ).label()
                val record = StepRecord(
                    index = stepIndex,
                    atMillis = System.currentTimeMillis(),
                    screenHash = before.hash,
                    packageName = before.packageName,
                    thought = parsedAction.thought,
                    actionName = action.name,
                    actionDetail = action.describe(),
                    result = (if (injectionReport.isSuspicious) {
                        "$resultLine [SUSPICIOUS SCREEN TEXT: ${injectionReport.describe()}]"
                    } else {
                        resultLine
                    }) + screenNote,
                    screenChanged = changed,
                    modelError = lastError,
                    rawModelOutput = lastRaw,
                    parsedJson = lastCandidate,
                    finishReason = backend.lastFinishReason,
                    constraintsSent = backend.lastConstraintsSent,
                    rung = backend.lastRung,
                    policyDecision = if (config.dryRun) "dry-run" else runner.lastPolicyDecision(),
                    relevance = stepRelevance,
                    contextContractTokens = stepContractTokens,
                    executionStarted = !config.dryRun && blocked == null,
                    settled = settledOk,
                    verified = changed,
                    retryOf = priorIndex,
                    attemptRetries = attempts,
                    budgetMs = options.modelTimeoutMs,
                    latenciesMs = buildMap {
                        stepLatencies?.let { putAll(it) }
                        put("hotpath", hotPathMs)
                        put("observe", observeMs)
                        put("llm", llmMs)
                        put("policy", policyMs)
                        put("execute", executeMs)
                        put("settle", settleMs + if (verifyRan) verifyMs else 0L)
                        put("observation", observeMs)
                        put("prompt", promptMs)
                        if (blocked == null && !config.dryRun) put("dispatch", dispatchMs)
                        if (verifyRan) put("verification", verifyMs)
                    },
                    requestHash = backend.lastRequestHash,
                    requestChars = backend.lastRequestChars,
                    requestBodyRedacted = backend.lastRequestBodyRedacted
                )
                appendStep(record)
                if (toolSuccess != null && toolSuccess.data["handedOff"] == true) {
                    pendingHandoff = PendingHandoff(
                        revision = dispatchRevision,
                        stepIndex = record.index,
                        targetPackage = toolSuccess.data["package"] as? String,
                        beforeHash = before.hash.takeUnless { syntheticStep },
                        beforePackage = before.packageName,
                        beforeTree = before.treeText,
                    )
                }

                update {
                    it.copy(
                        steps = steps.toList(),
                        currentPackage = before.packageName,
                        lastError = null,
                        status = stepStatus(forceShortPrompt || forceReobserve)
                    )
                }

                // The message is prefilled in the other app and only the user can send it.
                // End here: follow-up taps on "Send" would just collide with the guards.
                if (sendTool && toolSuccess != null && toolSuccess.data["handedOff"] == true) {
                    return finish(RunOutcome.Success(toolSuccess.summary), forceUnverified = true)
                }

                // Ambiguous tool result: pause with numbered candidates instead of
                // letting the model guess — same waiting state as ask_user, and no
                // second model call. (Android resolves via the tool-chooser dialog
                // before this point; null/timeout lands here.)
                if (ambiguous != null) {
                    return finish(RunOutcome.NeedsInput(ambiguousQuestion(ambiguous)))
                }

                previousPackage = before.packageName
                // Tier-1 and synthetic steps carry no screen-change signal (verify was
                // skipped) — leave the dead-end detector alone for them.
                if (toolSuccess == null && !syntheticStep) {
                    if (changed) unchangedStreak = 0 else unchangedStreak += 1
                }
                stepIndex += 1
                // A strictly single native command is complete once its tool succeeds:
                // no model round-trip just to say "done". Reported as unverified.
                if (options.finishSingleNativeCommand && nativeStart && tier1Success &&
                    action is Action.SetAlarm && SingleCommand.isPlainAlarm(config.task)
                ) {
                    return finish(RunOutcome.Success(toolSuccess?.summary.orEmpty()), forceUnverified = true)
                }
                // Same for a bare "open <app>" once that very app was launched.
                if (plainOpen != null && stepIndex == 1 && action is Action.OpenApp && toolSuccess != null &&
                    (SingleCommand.isSameApp(plainOpen, action.packageOrName) ||
                        SingleCommand.isSameApp(plainOpen, toolSuccess.data["label"] as? String))
                ) {
                    return finish(RunOutcome.Success(toolSuccess.summary), forceUnverified = true)
                }
                // P3: a screen that never changes is a dead end. The prompt note at
                // >=2 steps is advisory; at the configured streak the run ends and
                // asks the human instead of burning the rest of the budget. Dry-run
                // never verifies, so "unchanged" carries no signal there.
                if (!config.dryRun && unchangedStreak == config.unchangedAbortStreak) {
                    return finish(
                        RunOutcome.Failed(
                            "The screen has not changed for ${config.unchangedAbortStreak} consecutive " +
                                "steps — the current approach is not working. " +
                                "This task needs your input."
                        )
                    )
                }
                // If nothing changed, the next prompt carries that fact (see historyLines).
            }

            return finish(
                RunOutcome.Aborted("Reached the step limit of ${config.maxSteps} without finishing.")
            )
        } catch (c: CancellationException) {
            return finishStopped()
        } catch (e: Exception) {
            return finish(RunOutcome.Failed("Unexpected error: ${e.message}"))
        }
    }

    /**
     * Synthetic observation used when a step was driven entirely by Tier-1 tools:
     * the loop needs a `before` snapshot for bookkeeping, but no screen was (or
     * could be) collected. Constant hash — the LoopGuard ladder still catches
     * repeated actions on it, and detectOscillation skips all-same windows.
     */
    private fun toolContextObservation() = Observation(
        packageName = null,
        activityName = null,
        treeText = "(native tool context — screen not collected)",
        hash = "native-ctx",
        nodeCount = 1,
        truncated = false,
    )

    /** The native send this task most likely needs, or null when it is not a plain send. */
    private fun directSendProbe(slots: TaskSlots): Action? {
        val task = config.task
        val named = slots.kind == TaskSlots.Kind.MESSAGE && slots.body != null
        if (!named && !(SEND_TO_NUMBER.containsMatchIn(task))) return null
        val who = slots.recipient.orEmpty()
        val body = slots.body.orEmpty()
        return when {
            task.contains("whatsapp", ignoreCase = true) -> Action.SendWhatsApp(who, body)
            SMS_WORD.containsMatchIn(task) -> Action.SendSms(who, body)
            else -> null
        }
    }

    /** `ask_user`-style question for an ambiguous tool result: numbered candidates. */
    private fun ambiguousQuestion(ambiguous: ToolResult.Ambiguous): String = buildString {
        append(ambiguous.prompt)
        ambiguous.candidates.forEachIndexed { index, candidate ->
            append("\n${index + 1}) ${candidate.displayLabel}")
            candidate.secondaryDetail?.let { detail -> append(" — $detail") }
        }
        append("\nReply with the number of your choice.")
    }

    private class PendingHandoff(
        val revision: Long,
        val stepIndex: Int,
        val targetPackage: String?,
        /** Null when no screen was collected before the handoff. */
        val beforeHash: String?,
        val beforePackage: String?,
        val beforeTree: String,
    )

    /** Deferred verification of an app handoff, using the next step's observation. */
    private fun confirmHandoff(handoff: PendingHandoff, after: Observation): Boolean {
        val changed = (handoff.targetPackage != null && after.packageName == handoff.targetPackage) ||
            (handoff.beforeHash != null &&
                (after.hash != handoff.beforeHash || after.packageName != handoff.beforePackage))
        val at = steps.indexOfLast { it.index == handoff.stepIndex }
        if (!changed || at < 0) return false
        val old = steps[at]
        val diff = handoff.beforeHash?.let {
            dev.phoneagent.observation.ScreenDiff.summarize(handoff.beforeTree, after.treeText)
        }
        val confirmed = old.copy(
            settled = true,
            verified = true,
            screenChanged = true,
            result = old.result + " | screen: ${diff ?: "changed (no text diff)"}",
        ).enforceStages()
        steps[at] = confirmed
        if (verbatimHistory.isNotEmpty()) {
            verbatimHistory.removeLast()
            verbatimHistory.addLast(
                PromptBuilder.historyLine(
                    confirmed.index + 1, confirmed.actionDetail, confirmed.result, true
                )
            )
        }
        update { it.copy(steps = steps.toList()) }
        return true
    }

    private fun appendStep(record: StepRecord) {
        // P6: the stage contract (executed ⊇ settled ⊇ verified) is enforced at
        // recording time — neither the live view, the audit, nor statusForOutcome
        // can ever read an impossible stage combination.
        val safe = record.enforceStages()
        steps.add(safe)
        verbatimHistory.addLast(
            PromptBuilder.historyLine(
                safe.index + 1, safe.actionDetail, safe.result, safe.screenChanged
            )
        )
        while (verbatimHistory.size > config.historyKeepVerbatim) {
            summarized.add(safe)
            verbatimHistory.removeFirst()
        }
    }

    private fun historyLines(): List<String> {
        val lines = ArrayList<String>()
        if (summarized.isNotEmpty()) {
            lines.add(PromptBuilder.summaryLine(summarized))
        }
        // P4: only the MOST RECENT read_file result keeps its payload — older inspection
        // lines collapse to the standard compact form so history stays bounded even
        // after several file reads (full results always live in the audit log).
        val lastReadIndex = verbatimHistory.indexOfLast { it.contains(". read_file ") }
        verbatimHistory.forEachIndexed { index, line ->
            lines.add(
                if (index != lastReadIndex && line.contains(". read_file ")) {
                    val arrow = line.indexOf(" -> ")
                    if (arrow >= 0) {
                        line.substring(0, arrow + 4) + line.substring(arrow + 4).take(80) + "…"
                    } else {
                        line
                    }
                } else {
                    line
                }
            )
        }
        return lines
    }

    private fun finish(outcome: RunOutcome, forceUnverified: Boolean = false): RunOutcome {
        val lastVerified = if (forceUnverified) {
            false
        } else {
            steps.lastOrNull { it.executionStarted }?.verified
        }
        val status = statusForOutcome(outcome, lastVerified)
        TaskSlots.release(config.runId.ifBlank { "run-${startedAt.toString(16)}" })
        update { it.copy(status = status, outcome = outcome, steps = steps.toList()) }
        return outcome
    }

    private fun finishStopped(): RunOutcome {
        // A cancel with the STOP switch down is the user's decision; anything else is an
        // external interruption (service teardown) and must say so honestly.
        TaskSlots.release(config.runId.ifBlank { "run-${startedAt.toString(16)}" })
        val status = if (options.stopRequested()) RunStatus.STOPPED else RunStatus.INTERRUPTED
        update {
            it.copy(
                status = status,
                outcome = RunOutcome.StoppedByUser,
                steps = steps.toList()
            )
        }
        return RunOutcome.StoppedByUser
    }

    private fun update(transform: (RunSnapshot) -> RunSnapshot) {
        _state.value = transform(_state.value)
    }

    /** Attempt-tagged, kind-specific correction appended to the REJECTED block. */
    private fun correctionText(result: ActionParser.Result.Error, attempt: Int): String {
        val hint = when (result.kind) {
            ActionParser.ErrorKind.EMPTY -> "Your reply was empty; send the JSON object itself."
            ActionParser.ErrorKind.TRUNCATED ->
                "Cut off by the token limit: shorten values (or drop \"thought\") so the whole object fits."
            ActionParser.ErrorKind.MALFORMED, ActionParser.ErrorKind.UNKNOWN ->
                "Reply with ONE short, complete JSON object."
            ActionParser.ErrorKind.MISSING_ACTION ->
                "Add an \"action\" field; see the ACTIONS list."
            ActionParser.ErrorKind.MISSING_FIELD ->
                "Add exactly the parameter the message names. Never invent ids or coordinates."
            ActionParser.ErrorKind.UNSUPPORTED_ACTION ->
                "Use only action names from the ACTIONS list."
            ActionParser.ErrorKind.INVALID_VALUE ->
                "Fix the named value; do not substitute made-up values."
        }
        return "attempt $attempt of ${config.maxRetriesPerStep + 1}: ${result.message} $hint"
    }

    /** Exception type plus message; an [LlmFailure.Http] message starts with "HTTP <code>". */
    private fun errorCause(e: Exception): String {
        val message = e.message?.replace(Regex("\\s+"), " ")?.take(300).orEmpty()
        return "${e::class.simpleName}: $message"
    }

    private fun describeFailure(e: Exception): String = when (e) {
        is LlmFailure.Unreachable -> e.message ?: "Model endpoint unreachable."
        is LlmFailure.Http ->
            if (e.code == 429 && !ProviderRetryPolicy.isPermanentQuotaFailure(e.message.orEmpty())) {
                ProviderRetryPolicy.rateLimitMessage(e.message.orEmpty())
            } else {
                "The model endpoint returned ${e.message}."
            }
        is LlmFailure.Malformed -> "The model endpoint sent an unusable response: ${e.message}"
        is LlmFailure.PolicyBlocked -> e.message ?: "Endpoint blocked by policy."
        else -> "Model request failed: ${e.message}"
    }

    companion object {
        private val SEND_TO_NUMBER = Regex("""(?i)\b(?:send|message|text)\b.*\+?\d{10,}""")
        private val SMS_WORD = Regex("""(?i)\bsms\b""")

        const val MODEL_TIMEOUT_MS = 90_000L
        const val VERIFY_TIMEOUT_MS = 4_000L
    }
}

/**
 * Tunables that differ between tests and production.
 * Top-level so callers can reference `AgentLoop.Options`-equivalent without a nested import.
 */
data class AgentLoopOptions(
    val speed: ActionSpeed = ActionSpeed.DEFAULT,
    /** Negative = use [speed]. Explicit values keep older tests/callers working. */
    val delayAfterActionMs: Long = -1L,
    val modelTimeoutMs: Long = AgentLoop.MODEL_TIMEOUT_MS,
    /** Real screen size, needed to rescale vision coordinates. 0 means "not known". */
    val screenWidthPx: Int = 0,
    val screenHeightPx: Int = 0,
    /** Extra settle time before the one re-observation of an unchanged text-mode screen. */
    val extraSettleMs: Long = -1L,
    val verifyTimeoutMs: Long = 0L,
    /**
     * Why the run was cancelled: true = a user STOP (status STOPPED), false = external
     * cancellation such as service teardown (status INTERRUPTED). Injected so the loop
     * stays free of UI/store imports and both branches stay testable.
     */
    val stopRequested: () -> Boolean = { false },
    /**
     * P5-3 (D26): the model asked for a fresh screenshot — the runtime force-captures
     * once (password gate + VisionGate still apply). Injected so the loop stays free
     * of Android imports and the hook stays testable.
     */
    val onRequestScreenshot: () -> Unit = {},
    /**
     * Unique-node first tap without a model round-trip. Off in tests; production
     * Fast/Fastest turns it on.
     */
    val enableSpeculative: Boolean = false,
    /** Mid-run spoken/typed redirect. Consumed once, prepended to the next prompt. */
    val pollDirective: () -> String? = { null },
    /** User grabbed the pointer/keyboard — pause acting until this returns false. */
    val userHasControl: () -> Boolean = { false },
    /** Monotonic revision incremented whenever the user takes control. */
    val userControlRevision: () -> Long = { 0L },
    /** Optional platform event hint; never evidence of an action's success. */
    val uiRevision: () -> Long = { 0L },
    val awaitUiChange: (suspend (revision: Long, timeoutMs: Long) -> Boolean)? = null,
    /** Overlay: circle the node we are about to use. */
    val onHighlight: (nodeId: String, label: String) -> Unit = { _, _ -> },
    /**
     * True when the last observe() returned null because the screen gate REFUSED
     * the screen (denylist / secure window), not because Accessibility is merely
     * unavailable. A refusal must never fall back to tool-only mode — the
     * banking/UPI denylist guardrail keeps ending the run. Injected so the loop
     * stays free of Android imports; default false preserves old behaviour.
     */
    val screenRefusal: () -> Boolean = { false },
    /** One line of per-stage timings per step (Android passes Log.i). */
    val stepLog: (String) -> Unit = {},
    /**
     * Cheap foreground check before a hot-path action skips observation. False
     * falls back to the normal observe path so screen policy applies unchanged.
     */
    val nativeStartAllowed: suspend (Action) -> Boolean = { true },
    /** End a plain "set an alarm for X" run right after the tool succeeds. */
    val finishSingleNativeCommand: Boolean = false,
    /** Cap on waiting for a launched app's first window event. */
    val handoffTimeoutMs: Long = 1_000L,
) {
    fun delayAfter(): Long = if (delayAfterActionMs >= 0) delayAfterActionMs else speed.delayAfterActionMs
    fun extraSettle(): Long = if (extraSettleMs >= 0) extraSettleMs else speed.extraSettleMs
    fun verifyTimeout(): Long = if (verifyTimeoutMs > 0) verifyTimeoutMs else speed.verifyTimeoutMs
}

/** Runner results are human-readable; treat explicit refusals and errors as non-execution. */
internal fun actionSucceeded(result: String): Boolean {
    val text = result.trimStart()
    return listOf("FAILED", "BLOCKED", "DENIED", "CANCELLED", "DRY RUN", "ERROR")
        .none { text.startsWith(it, ignoreCase = true) }
}
