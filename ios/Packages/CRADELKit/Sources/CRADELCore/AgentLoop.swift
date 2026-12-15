import Foundation
import CRADELProtocol

/// observe → reason → act → verify → repeat.
///
/// Deliberate design choices (parity with Kotlin AgentLoop):
///  - No UIKit/WebKit imports: everything device-specific arrives through the seams,
///    so the whole loop is unit tested with fakes.
///  - Six-state honesty: observed / proposed / approved-or-denied / executed-or-failed /
///    verified are distinct audit events; nothing may synthesize `executed` from a model
///    reply. Terminal control actions (done/fail/ask_user) and request_screenshot never
///    emit `executed` because nothing was executed.
///  - STOP is cooperative: checked before model calls, before approvals, before and
///    after execution.
///  - Nothing here decides what is allowed beyond calling the injected policy.
public final class AgentLoop: @unchecked Sendable {

    private let surface: AgentSurface
    private let backend: ModelBackend
    private let policy: PolicyEvaluating
    private let approvals: ApprovalAuthorizing
    private let stop: StopSwitch
    private let audit: AuditSink
    private let capabilities: Set<Capability>
    private let config: LoopConfig
    private let promptBuilder: PromptBuilding

    public private(set) var steps: [StepRecord] = []

    private let sessionID: String
    private var unchangedCount = 0

    public init(surface: AgentSurface, backend: ModelBackend, policy: PolicyEvaluating,
                approvals: ApprovalAuthorizing, stop: StopSwitch, audit: AuditSink,
                capabilities: Set<Capability>, config: LoopConfig,
                promptBuilder: PromptBuilding = PromptBuilder(),
                sessionID: String = UUID().uuidString.prefix(8).description) {
        self.surface = surface
        self.backend = backend
        self.policy = policy
        self.approvals = approvals
        self.stop = stop
        self.audit = audit
        self.capabilities = capabilities
        self.config = config
        self.promptBuilder = promptBuilder
        self.sessionID = sessionID
    }

    public func run() async -> RunOutcome {
        await audit.append(AuditEvent(seq: 0, sessionID: sessionID, step: 0,
                                      kind: .sessionStart,
                                      payload: ["task": config.task.truncated(200),
                                                "surface": surface.id,
                                                "capabilities": capabilities.map(\.rawValue).sorted().joined(separator: ",")]))
        let outcome = await mainLoop()
        let lastVerified = steps.last(where: { $0.executed })?.verified
        await audit.append(AuditEvent(seq: 0, sessionID: sessionID, step: steps.count,
                                      kind: .sessionEnd,
                                      payload: [
                                          "outcome": String(describing: outcome).truncated(300),
                                          "status": statusForOutcome(outcome, lastStepVerified: lastVerified).rawValue,
                                          "steps": String(steps.count),
                                      ]))
        return outcome
    }

    private func mainLoop() async -> RunOutcome {
        let deadline = Date().addingTimeInterval(Double(config.maxRuntimeMs) / 1000.0)
        var stepIndex = 0
        var lastError: String?
        var recoveryTier = 0
        let guard_ = LoopGuard(abortAt: config.unchangedAbortStreak + 2)

        while stepIndex < config.maxSteps {
            if stop.isStopRequested {
                await emit(.stopped, step: stepIndex, ["at": "loop-top"])
                return .stoppedByUser
            }
            if Date() > deadline {
                return .timedOut(reason: "Runtime limit of config.maxRuntimeMs reached.")
            }

            // ---- observe (screen gate BEFORE the model sees anything)
            var observation: ScreenObservation
            do {
                observation = try await surface.observe()
            } catch {
                await emit(.error, step: stepIndex, ["error": "observe failed: \(error.localizedDescription)"])
                return .failed(reason: "Could not read the surface (\(surface.id)): \(error.localizedDescription). Handing control back to you.")
            }
            if case .deny(let reason) = policy.checkScreen(observation) {
                await emit(.observed, step: stepIndex, ["result": "denied", "reason": reason])
                await emit(.denied, step: stepIndex, ["rule": "screen.gate", "reason": reason])
                return .failed(reason: reason)
            }
            await emit(.observed, step: stepIndex, [
                "surface": observation.surface,
                "observationId": observation.id,
                "elements": String(observation.elements.count),
                "sensitive": String(observation.sensitiveFieldsPresent),
            ])

            // ---- P0.3: untrusted-content scan of the observation (Android parity).
            // Advisory to the model + audit trail. Safety does NOT depend on this: the
            // prompt SECURITY section and the policy floors (passwords, hard blocks)
            // apply even when the scan finds nothing.
            var modelObservation = observation
            let injection = UntrustedContent.scan(
                observation.text + "\n" + (observation.title ?? ""))
            if injection.isSuspicious {
                await emit(.untrustedInput, step: stepIndex,
                           ["findings": injection.describe().truncated(300)])
                modelObservation = ScreenObservation(
                    id: observation.id, surface: observation.surface,
                    title: observation.title,
                    text: observation.text
                        + "\n[SUSPICIOUS SCREEN TEXT: \(injection.describe())]",
                    elements: observation.elements,
                    sensitiveFieldsPresent: observation.sensitiveFieldsPresent,
                    via: observation.via, capturedAt: observation.capturedAt)
            }

            // ---- reason (attempt loop with kind-aware corrections)
            var parsed: ActionParser.Parsed?
            var attempts = 0
            var lastRaw: String?
            var stepRetries = 0

            while parsed == nil && attempts <= config.maxRetriesPerStep {
                if stop.isStopRequested {
                    await emit(.stopped, step: stepIndex, ["at": "pre-model"])
                    return .stoppedByUser
                }
                let system = promptBuilder.systemPrompt(capabilities: capabilities)
                let user = promptBuilder.userPrompt(
                    task: config.task, observation: modelObservation,
                    history: currentHistory(), lastError: lastError,
                    stepIndex: stepIndex, maxSteps: config.maxSteps,
                    unchangedStreak: unchangedCount)
                if system.count + user.count > 60_000 {
                    return .failed(reason: "Context contract refused the request: prompt (\(system.count + user.count) chars) exceeds the safe budget. Shorten the task or the surface.")
                }
                let reply: ModelReply
                do {
                    reply = try await backend.complete(system: system, user: user,
                                                       temperature: config.temperature,
                                                       maxTokens: config.maxOutputTokens)
                } catch let failure as LlmFailure {
                    await emit(.error, step: stepIndex, ["error": failure.message])
                    switch failure {
                    case .timedOut: return .timedOut(reason: failure.message)
                    case .policyBlocked: return .failed(reason: failure.message)
                    default: return .failed(reason: failure.message)
                    }
                } catch is CancellationError {
                    // P0.6: STOP cancelled the in-flight request — a user stop, never a
                    // network failure. Audit it as stopped, with where it happened.
                    await emit(.stopped, step: stepIndex, ["at": "model-request"])
                    return .stoppedByUser
                } catch {
                    if stop.isStopRequested { return .stoppedByUser }
                    await emit(.error, step: stepIndex, ["error": error.localizedDescription])
                    return .failed(reason: "Model request failed: \(error.localizedDescription)")
                }
                lastRaw = reply.text
                switch ActionParser.parse(reply.text) {
                case .ok(let value):
                    parsed = value
                case .error(let message, let kind):
                    lastError = PromptBuilder.correction(kind: kind, message: message,
                                                         attempt: attempts + 1,
                                                         max: config.maxRetriesPerStep + 1)
                    attempts += 1
                    stepRetries = attempts
                }
            }

            guard let parsed else {
                await emit(.error, step: stepIndex, ["error": lastError ?? "unparseable reply"])
                return .failed(reason: "The model did not produce a valid action after \(config.maxRetriesPerStep + 1) attempts. Last error: \(lastError ?? "unknown")")
            }
            let action = parsed.action
            await emit(.proposed, step: stepIndex, [
                "action": action.name,
                "detail": action.describe,
                "thought": parsed.thought ?? "",
                "raw": (lastRaw ?? "").truncated(1_500),
                "attemptRetries": String(stepRetries),
            ])

            // ---- control actions: terminal or re-observe (no execution, no `executed` event)
            switch action {
            case .done(let summary):
                let record = makeRecord(stepIndex, observation, parsed, result: "task complete: \(summary.truncated(120))",
                                        policy: "allow", approval: nil, executed: false, settled: nil, verified: nil,
                                        retries: stepRetries)
                appendStep(record)
                return .success(summary: summary)
            case .fail(let reason):
                appendStep(makeRecord(stepIndex, observation, parsed, result: "failed: \(reason.truncated(120))",
                                      policy: "allow", approval: nil, executed: false, settled: nil, verified: nil,
                                      retries: stepRetries))
                return .failed(reason: reason)
            case .askUser(let question):
                appendStep(makeRecord(stepIndex, observation, parsed, result: "waiting for the human",
                                      policy: "allow", approval: nil, executed: false, settled: nil, verified: nil,
                                      retries: stepRetries))
                return .needsInput(question: question)
            case .requestObservation:
                // Next loop iteration re-observes anyway; recorded honestly as NOT executed.
                appendStep(makeRecord(stepIndex, observation, parsed,
                                      result: "observation requested — re-reading the surface next step",
                                      policy: "allow", approval: nil, executed: false, settled: nil, verified: nil,
                                      retries: stepRetries))
                stepIndex += 1
                continue
            default:
                break
            }

            // ---- loop guard (before acting)
            switch guard_.record(screenID: observation.id, action: action.describe) {
            case .abort(let reason):
                appendStep(makeRecord(stepIndex, observation, parsed, result: "ABORTED: \(reason)",
                                      policy: "abort", approval: nil, executed: false, settled: nil, verified: nil,
                                      retries: stepRetries))
                return .aborted(reason: reason)
            case .recover(let tier, let reason):
                recoveryTier = tier
                lastError = reason
            case .proceed(let warning):
                if let warning { lastError = warning }
            }

            // ---- policy
            let decision = policy.checkAction(action, observation: observation, task: config.task)
            var approvalLabel: String?
            switch decision {
            case .deny(let reason, let rule):
                await emit(.denied, step: stepIndex, ["rule": rule, "reason": reason, "source": "policy"])
                appendStep(makeRecord(stepIndex, observation, parsed,
                                      result: "BLOCKED by policy: \(reason). Do not retry this action; choose something else or finish with fail.",
                                      policy: "deny", approval: nil, executed: false, settled: nil, verified: nil,
                                      retries: stepRetries))
                stepIndex += 1
                continue

            case .requireApproval(let risk, let reason, let rule):
                if stop.isStopRequested {
                    await emit(.stopped, step: stepIndex, ["at": "pre-approval"])
                    return .stoppedByUser
                }
                let granted = await approvals.request(
                    risk: risk, reason: reason,
                    actionDescription: Self.groundedDescription(action,
                                                               observation: observation))
                if stop.isStopRequested {
                    await emit(.stopped, step: stepIndex, ["at": "approval"])
                    return .stoppedByUser
                }
                guard granted else {
                    approvalLabel = "denied"
                    await emit(.denied, step: stepIndex, [
                        "rule": rule, "reason": reason, "source": "user-or-timeout",
                        "note": "default-deny: timeout, dismissal and STOP all deny",
                    ])
                    appendStep(makeRecord(stepIndex, observation, parsed,
                                          result: "NOT APPROVED: \(reason). The user did not approve — do not retry; choose something else or finish with fail.",
                                          policy: "approval:denied", approval: "denied", executed: false,
                                          settled: nil, verified: nil, retries: stepRetries))
                    stepIndex += 1
                    continue
                }
                approvalLabel = "granted"
                // P1.4/§3.6: bind the grant evidence to WHAT was approved — the
                // observation id (screen hash) + the exact action line — so an audit
                // reader can verify the granted scope against the executed step.
                await emit(.approved, step: stepIndex, [
                    "rule": rule, "risk": risk.auditPhrase, "source": "user",
                    "observationId": observation.id,
                    "action": action.describe,
                ])

            case .allow:
                approvalLabel = nil
            }

            // ---- execute (only here can `executed` ever be emitted)
            if stop.isStopRequested {
                await emit(.stopped, step: stepIndex, ["at": "pre-execute"])
                return .stoppedByUser
            }
            do {
                if config.stepDelayMs > 0 {
                    try? await Task.sleep(nanoseconds: config.stepDelayMs * 1_000_000)
                }
                let result = try await surface.execute(action)
                switch result {
                case .executed(let detail, _):
                    await emit(.executed, step: stepIndex, [
                        "detail": detail, "policy": decision.auditLabel,
                        "approval": approvalLabel ?? "not-required",
                    ])
                    appendStep(makeRecord(stepIndex, observation, parsed, result: detail,
                                          policy: decision.auditLabel, approval: approvalLabel,
                                          executed: true, settled: nil, verified: nil, retries: stepRetries))
                case .failed(let reason):
                    await emit(.failed, step: stepIndex, ["reason": reason])
                    appendStep(makeRecord(stepIndex, observation, parsed, result: "FAILED: \(reason)",
                                          policy: decision.auditLabel, approval: approvalLabel,
                                          executed: false, settled: nil, verified: nil, retries: stepRetries))
                case .denied(let reason):
                    await emit(.denied, step: stepIndex, ["source": "adapter", "reason": reason])
                    appendStep(makeRecord(stepIndex, observation, parsed, result: "ADAPTER DENIED: \(reason)",
                                          policy: decision.auditLabel, approval: approvalLabel,
                                          executed: false, settled: nil, verified: nil, retries: stepRetries))
                case .cancelled(let reason):
                    await emit(.stopped, step: stepIndex, ["at": "execute", "reason": reason])
                    return .stoppedByUser
                }
                // Adapter's `changed` hint is advisory only — verification below is
                // authoritative (fresh observation, id comparison).
            } catch {
                if stop.isStopRequested {
                    await emit(.stopped, step: stepIndex, ["at": "execute"])
                    return .stoppedByUser
                }
                await emit(.failed, step: stepIndex, ["reason": error.localizedDescription])
                appendStep(makeRecord(stepIndex, observation, parsed, result: "FAILED: \(error.localizedDescription)",
                                      policy: decision.auditLabel, approval: approvalLabel,
                                      executed: false, settled: nil, verified: nil, retries: stepRetries))
                stepIndex += 1
                lastError = "The last action failed: \(error.localizedDescription). Do something different."
                continue
            }

            // ---- verify (fresh observation; ids, not screenshots)
            if stop.isStopRequested {
                await emit(.stopped, step: stepIndex, ["at": "pre-verify"])
                return .stoppedByUser
            }
            var settled = false
            var verified = false
            var verifyNote = ""
            do {
                let after = try await surface.observe()
                settled = true
                verified = after.id != observation.id
                verifyNote = verified ? "changed" : "NO CHANGE"
                if verified { guard_.onScreenChanged(); recoveryTier = 0; unchangedCount = 0 }
                else { unchangedCount += 1 }
            } catch {
                settled = false
                verified = false
                verifyNote = "verify failed: \(error.localizedDescription)"
                unchangedCount += 1
            }
            await emit(.verified, step: stepIndex, [
                "settled": String(settled), "changed": String(verified), "note": verifyNote,
            ])

            if let last = steps.last, last.executed {
                // back-fill verification onto the record we already appended
                let patched = StepRecord(index: last.index, at: last.at, observationID: last.observationID,
                                         thought: last.thought, actionName: last.actionName,
                                         actionDetail: last.actionDetail, result: last.result,
                                         policyDecision: last.policyDecision, approval: last.approval,
                                         executed: last.executed, settled: settled, verified: verified,
                                         attemptRetries: last.attemptRetries)
                steps[steps.count - 1] = patched
            }

            if unchangedCount >= config.unchangedAbortStreak {
                let reason = "The screen has not changed for \(unchangedCount) consecutive steps — the current approach is not working. This task needs your input."
                return .failed(reason: reason)
            }
            stepIndex += 1
            if recoveryTier > 0 { recoveryTier = 0; lastError = nil }
            if steps.last?.verified == true || steps.last?.executed == false { lastError = nil }
        }
        return .aborted(reason: "Reached the step limit of \(config.maxSteps) without finishing.")
    }

    // MARK: helpers

    private func makeRecord(_ step: Int, _ obs: ScreenObservation, _ parsed: ActionParser.Parsed,
                            result: String, policy: String, approval: String?,
                            executed: Bool, settled: Bool?, verified: Bool?,
                            retries: Int) -> StepRecord {
        StepRecord(index: step, observationID: obs.id, thought: parsed.thought,
                   actionName: parsed.action.name, actionDetail: parsed.action.describe,
                   result: result, policyDecision: policy, approval: approval,
                   executed: executed, settled: settled, verified: verified,
                   attemptRetries: retries)
    }

    private func appendStep(_ record: StepRecord) {
        steps.append(record)
    }

    /// History window over the REAL records (post back-fill), contract line format.
    private func currentHistory() -> [String] {
        guard !steps.isEmpty else { return [] }
        var lines: [String] = []
        let verbatimStart = max(0, steps.count - config.historyKeepVerbatim)
        if verbatimStart > 0 {
            let older = Array(steps[..<verbatimStart])
            var counts: [String: Int] = [:]
            for s in older { counts[s.actionName, default: 0] += 1 }
            let unchangedOlder = older.filter { $0.verified == false }.count
            let summary = PromptBuilder.summaryLine(actionCounts: counts.map { ($0.key, $0.value) },
                                                    stepCount: older.count, unchanged: unchangedOlder)
            if !summary.isEmpty { lines.append(summary) }
        }
        for s in steps[verbatimStart...] {
            lines.append(PromptBuilder.historyLine(index: s.index + 1,
                                                   action: s.actionDetail,
                                                   result: s.result,
                                                   changed: s.verified == true))
        }
        return lines
    }

    /// Approval detail a human can act on: the element's LABEL as seen in the
    /// observation, e.g. `tap "Submit" (e3)` — not just the opaque ref (audit S7).
    static func groundedDescription(_ action: AgentAction,
                                    observation: ScreenObservation) -> String {
        switch action {
        case .tap(let ref):
            if let el = observation.elements.first(where: { $0.ref == ref }) {
                return "tap \"\(el.label.truncated(40))\" (\(ref))"
            }
        case .typeText(let ref, _):
            if let el = observation.elements.first(where: { $0.ref == ref }) {
                return "type into \"\(el.label.truncated(40))\" (\(ref))"
            }
        default:
            break
        }
        return action.describe
    }

    private func emit(_ kind: AuditEventKind, step: Int, _ payload: [String: String]) async {
        await audit.append(AuditEvent(seq: 0, sessionID: sessionID, step: step,
                                      kind: kind, payload: payload))
    }
}
