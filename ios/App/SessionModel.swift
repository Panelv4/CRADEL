import Foundation
import SwiftUI
import CRADELProtocol
import CRADELCore
import CRADELAdapter
#if canImport(WebKit)
import WebKit
#endif

// MARK: - Settings (endpoint + key; key lives in Keychain only)

@MainActor
final class SettingsStore: ObservableObject {
    @Published var baseUrl: String {
        didSet { UserDefaults.standard.set(baseUrl, forKey: "baseUrl") }
    }
    @Published var modelName: String {
        didSet { UserDefaults.standard.set(modelName, forKey: "modelName") }
    }
    @Published var localOnly: Bool {
        didSet { UserDefaults.standard.set(localOnly, forKey: "localOnly") }
    }
    @Published var confirmationsOff: Bool {
        didSet { UserDefaults.standard.set(confirmationsOff, forKey: "confirmationsOff") }
    }

    private let keychain = KeychainStore(service: "dev.phoneagent.ios.cradel")

    init() {
        let d = UserDefaults.standard
        baseUrl = d.string(forKey: "baseUrl") ?? "http://127.0.0.1:8080/v1"
        modelName = d.string(forKey: "modelName") ?? "qwen2.5-3b-instruct"
        localOnly = d.bool(forKey: "localOnly") || d.object(forKey: "localOnly") == nil
        confirmationsOff = d.bool(forKey: "confirmationsOff")
    }

    var apiKey: String? { keychain.load(account: "openai-key") }

    func setApiKey(_ value: String) {
        if value.isEmpty { keychain.delete(account: "openai-key") }
        else { keychain.save(value, account: "openai-key") }
    }

    func makeBackend() -> OpenAICompatBackend {
        OpenAICompatBackend(config: .init(baseUrl: baseUrl, modelName: modelName,
                                          apiKey: apiKey, localOnly: localOnly))
    }
}

// MARK: - Session: wires the loop to SwiftUI

struct ApprovalPrompt: Identifiable, Equatable {
    let id = UUID()
    let risk: RiskClass
    let reason: String
    let actionDescription: String
}

struct ChatItem: Identifiable, Equatable {
    enum Kind: Equatable { case user, assistant, ack, notice, error }
    let id = UUID()
    let kind: Kind
    let text: String
}

@MainActor
final class SessionModel: ObservableObject {
    @Published var chat: [ChatItem] = [
        ChatItem(kind: .notice, text: """
        CRADEL iOS prototype. Type "task: …" to start an agent run on the in-app \
        browser surface, or just chat. Every action is shown for approval before it runs.
        """)
    ]
    @Published var input = ""
    @Published var steps: [StepRecord] = []
    @Published var runStatus: RunStatus = .idle
    @Published var runOutcome: String?
    @Published var pendingApproval: ApprovalPrompt?
    @Published var browserURL = "https://example.com"
    @Published var isBusy = false
    @Published var showingVisual = false
    @Published var visualPrompt = ""
    @Published var visualCamera = false
    private var voiceArmedUntil = Date.distantPast

    let settings: SettingsStore
    let stop = StopStore()
    /// P0.1: production audit destination — append-only JSONL in Documents/audit/,
    /// never truncated, one file per day, shared with previous sessions.
    /// The id is kept here too so the run row can reference it without reaching
    /// into the actor from outside its module.
    let auditSessionID: String
    let audit: AuditLog

    static func auditFileURL() -> URL? {
        guard let docs = FileManager.default.urls(for: .documentDirectory,
                                                  in: .userDomainMask).first else { return nil }
        return AuditFileDestination.dailyFile(root: docs)
    }

    /// P0.2: durable chat + run-state (Documents/session/), restored on launch.
    let store: SessionStore
    /// P1.1: id-bound notification approval presentation (the sheet remains primary).
    let notifications = NotificationApprovalPresenter.shared
    /// Context carried across the answer-and-resume boundary.
    private var runTaskText = ""
    @Published var pendingQuestion: String?

    private var approvalResume: CheckedContinuation<Bool, Never>?
    private var runTask: Task<Void, Never>?
    private(set) var backing: WKScriptBacking?

    init(settings: SettingsStore) {
        self.settings = settings
        let sid = UUID().uuidString.prefix(8).description
        self.auditSessionID = sid
        self.audit = AuditLog(sessionID: sid, fileURL: SessionModel.auditFileURL())
        let docs = FileManager.default.urls(for: .documentDirectory,
                                            in: .userDomainMask).first
        self.store = SessionStore(directory: SessionStore.defaultDirectory(
            root: docs ?? FileManager.default.temporaryDirectory))

        // P0.2 restore — classification only; NOTHING starts executing here. Any later
        // action requires an explicit user step that begins with a fresh observation.
        let snapshot = store.load()
        if !snapshot.chat.isEmpty {
            chat = snapshot.chat.map { ChatItem(kind: SessionModel.kind(fromRaw: $0.kind),
                                                text: $0.text) }
            chat.append(ChatItem(kind: .notice,
                                 text: "Session restored: \(snapshot.chat.count) message(s) loaded."))
        }
        switch SessionRestorer.classify(snapshot.run) {
        case .none, .restoredTerminal:
            break
        case .resumable(let run):
            pendingQuestion = run.pendingQuestion
            runTaskText = run.task
            runOutcome = "⏸ Answer the question below to continue your task."
            runStatus = .awaitingInput
            chat.append(ChatItem(kind: .assistant,
                                 text: "Paused while waiting for your answer: \(run.pendingQuestion ?? "")"))
        case .interrupted(let run):
            runTaskText = run.task
            runOutcome = "Previous run was interrupted mid-execution. Nothing was replayed — start a new run to continue from a fresh observation."
            runStatus = .interrupted
            chat.append(ChatItem(kind: .notice,
                                 text: "The previous run ended unexpectedly. No actions were re-executed; the next run re-observes the screen first."))
        }
        configureNotificationApprovals()
    }

    private func configureNotificationApprovals() {
        notifications.stopCheck = { [weak self] in
            self?.stop.isStopRequested ?? false
        }
        notifications.onStopRequested = { [weak self] in
            self?.stopRun()
        }
    }

    private static func kind(fromRaw raw: String) -> ChatItem.Kind {
        switch raw {
        case "user": return .user
        case "ack": return .ack
        case "notice": return .notice
        case "error": return .error
        default: return .assistant
        }
    }

    private static func rawKind(_ kind: ChatItem.Kind) -> String {
        switch kind {
        case .user: return "user"
        case .assistant: return "assistant"
        case .ack: return "ack"
        case .notice: return "notice"
        case .error: return "error"
        }
    }

    // MARK: chat + run persistence (P0.2)

    /// Single write-path for chat so every message is durable.
    func appendChat(_ item: ChatItem) {
        chat.append(item)
        persistChat()
    }

    private func persistChat() {
        let items = chat.suffix(SessionStore.maxPersistedChatItems).map {
            PersistedChatItem(kind: SessionModel.rawKind($0.kind), text: $0.text)
        }
        try? store.saveChat(Array(items))
    }

    private func persistRun(state: PersistedRun.State, step: Int? = nil,
                            question: String? = nil, ended: Bool = false) {
        let now = Date()
        var run = PersistedRun(sessionId: auditSessionID, task: runTaskText,
                               state: state, step: step ?? 0,
                               pendingQuestion: question,
                               updatedAt: now)
        if ended { run.endedAt = now }
        try? store.saveRun(run)
    }

    private func terminalState(for outcome: RunOutcome, recorded: [StepRecord]) -> PersistedRun.State {
        switch outcome {
        case .success: return recorded.last?.verified == true ? .done : .unverified
        case .needsInput: return .awaitingInput
        case .stoppedByUser: return .stopped
        case .failed, .aborted: return .failed
        case .timedOut: return .timedOut
        }
    }

    /// P0.2 answer-and-resume: the ONLY way a paused run continues. Builds a fresh
    /// task (context + Q&A + re-observe mandate) and starts a NEW loop — no replay.
    func resumeWithAnswer(_ answer: String) {
        let trimmed = answer.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let question = pendingQuestion, !trimmed.isEmpty, !isBusy else { return }
        pendingQuestion = nil
        startRun(task: SessionRestorer.resumeTask(original: runTaskText,
                                                   question: question,
                                                   answer: trimmed))
    }

    // MARK: browser

    func attachWebView(_ webView: Any) {
        #if canImport(WebKit)
        if let wv = webView as? WKWebView {
            if backing == nil { backing = WKScriptBacking(webView: wv) }
            else { backing?.webView = wv }
        }
        #endif
    }

    func loadBrowserPage() {
        guard let url = URL(string: browserURL.trimmingCharacters(in: .whitespaces)),
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https"
        else {
            appendChat(ChatItem(kind: .error, text: "Enter a valid http(s) URL."))
            return
        }
        // P0.4 pre-bytes validation (same rule the WKWebView delegate enforces).
        if let violation = TransportPolicy.violation(for: url) {
            appendChat(ChatItem(kind: .error, text: TransportPolicy.denyReason(violation)))
            return
        }
        #if canImport(WebKit)
        backing?.webView?.load(URLRequest(url: url))
        #endif
    }

    // MARK: chat

    func send() {
        let text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !isBusy else { return }
        input = ""
        appendChat(ChatItem(kind: .user, text: text))
        if let mode = VisualIntent.match(text) {
            visualPrompt = text
            visualCamera = mode == .camera
            showingVisual = true
            return
        }
        switch ChatRouter.route(text) {
        case .startTask(let task, let ack):
            appendChat(ChatItem(kind: .ack, text: ack))
            startRun(task: task)
        case .profileSetup(let message):
            appendChat(ChatItem(kind: .notice, text: message))
        case .askModel(let userText):
            isBusy = true
            let backend = settings.makeBackend()
            let task = Task {
                do {
                    let reply = try await backend.complete(
                        system: "You are CRADEL's on-device assistant. Be concise and honest about what this iOS prototype can and cannot do (no cross-app control on iOS).",
                        user: userText, temperature: 0.4, maxTokens: 400)
                    self.appendChat(ChatItem(kind: .assistant, text: reply.text))
                } catch let failure as LlmFailure {
                    self.appendChat(ChatItem(kind: .error, text: friendlyModelMessage(failure)))
                } catch {
                    self.appendChat(ChatItem(kind: .error, text: error.localizedDescription))
                }
                self.isBusy = false
            }
            runTask = task
        }
    }

    /// Spoken wake/task routing is limited to CRADEL's in-app browser surface on iOS.
    func sendSpoken(_ raw: String) {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        if VisualIntent.match(text) != nil { input = text; send(); return }
        let pattern = #"^(?:(?:hey|ok|okay)\s+)?(?:cradel|cradle)\b[\s,:.!-]*"#
        if let range = text.range(of: pattern, options: [.regularExpression, .caseInsensitive]) {
            let task = String(text[range.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
            if task.isEmpty {
                voiceArmedUntil = Date().addingTimeInterval(12)
                appendChat(ChatItem(kind: .notice, text: "Listening. Say the task for CRADEL's in-app browser."))
                return
            }
            voiceArmedUntil = .distantPast
            input = "task: " + task
        } else if Date() < voiceArmedUntil {
            voiceArmedUntil = .distantPast
            input = "task: " + text
        } else { input = text }
        send()
    }

    private func friendlyModelMessage(_ failure: LlmFailure) -> String {
        var base = failure.message
        if case .http(let code, _) = failure, code == 404 {
            base += "\n\nCheck Settings → model name and endpoint URL."
        }
        if case .policyBlocked = failure {
            base += "\n\nSettings → Local-only must be OFF for hosted models."
        }
        return base
    }

    // MARK: agent run

    func startRun(task: String) {
        guard let backing else {
            appendChat(ChatItem(kind: .error,
                                 text: "Open the Browser tab and load a page first — the observation surface is not attached."))
            return
        }
        guard !isBusy else {
            appendChat(ChatItem(kind: .notice, text: "A run is already in progress. STOP it first."))
            return
        }
        stop.reset()
        steps = []
        runOutcome = nil
        runStatus = .running
        isBusy = true
        runTaskText = task
        persistRun(state: .running, step: 0)

        let primary = DOMSurface(id: "web", view: backing)
        let surface = RoutingSurface(primary: primary,
                                     urlLauncher: SystemURLLauncher(),
                                     shortcutRunner: URLLaunchShortcutRunner(launcher: SystemURLLauncher()))
        let policy = PolicyEngine(config: .init(capabilities: surface.capabilities,
                                                stepByStep: false,
                                                confirmRiskyActions: !settings.confirmationsOff))
        let backend = settings.makeBackend()
        let approvals = ApprovalCoordinator(timeoutSeconds: 120, stop: stop) { [weak self] risk, reason, desc in
            await self?.askApproval(risk: risk, reason: reason, desc: desc) ?? false
        }
        let config = LoopConfig(task: task, maxSteps: 30, stepDelayMs: 350)

        let loop = AgentLoop(surface: surface, backend: backend, policy: policy,
                             approvals: approvals, stop: stop, audit: audit,
                             capabilities: surface.capabilities, config: config)

        runTask = Task {
            let outcome = await loop.run()
            self.finishRun(outcome, steps: loop.steps)
        }
    }

    private func finishRun(_ outcome: RunOutcome, steps recorded: [StepRecord]) {
        self.steps = recorded
        self.isBusy = false
        self.pendingApproval = nil
        if let cont = approvalResume { approvalResume = nil; cont.resume(returning: false) }
        let question: String? = {
            if case .needsInput(let q) = outcome { return q }
            return nil
        }()
        pendingQuestion = question
        persistRun(state: terminalState(for: outcome, recorded: recorded),
                   step: recorded.count, question: question, ended: question == nil)
        switch outcome {
        case .success(let summary):
            runStatus = statusForOutcome(outcome, lastStepVerified: recorded.last?.verified)
            runOutcome = "✅ Done — \(summary)"
            appendChat(ChatItem(kind: .assistant, text: "Task complete: \(summary)"))
        case .needsInput(let question):
            runStatus = .awaitingInput
            runOutcome = "⏸ Waiting for your input"
            appendChat(ChatItem(kind: .assistant, text: "The task needs your input: \(question)"))
        case .stoppedByUser:
            runStatus = .stopped
            runOutcome = "🛑 Stopped by user"
            appendChat(ChatItem(kind: .notice, text: "Run stopped."))
        case .failed(let reason):
            runStatus = .failed
            runOutcome = "❌ Failed — \(reason)"
            appendChat(ChatItem(kind: .error, text: reason))
        case .aborted(let reason):
            runStatus = .failed
            runOutcome = "❌ Aborted — \(reason)"
            appendChat(ChatItem(kind: .error, text: reason))
        case .timedOut(let reason):
            runStatus = .timedOut
            runOutcome = "⏱ \(reason)"
            appendChat(ChatItem(kind: .error, text: reason))
        }
    }

    func stopRun() {
        stop.requestStop()
        notifications.cancelForStop()   // P1.1: STOP denies any pending notification
        // P0.6: also cancel the running Task so an in-flight URLSession request is
        // cancelled for real (cooperative cancellation → URLError.cancelled →
        // CancellationError → stoppedByUser, never a network failure).
        runTask?.cancel()
        // Unstick a waiting sheet immediately (coordinator also denies on STOP).
        if let cont = approvalResume {
            approvalResume = nil
            pendingApproval = nil
            cont.resume(returning: false)
        }
    }

    // MARK: approval sheet (default-deny; the coordinator owns the real timeout)

    private func askApproval(risk: RiskClass, reason: String, desc: String) async -> Bool {
        await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
            self.approvalResume = continuation
            self.pendingApproval = ApprovalPrompt(risk: risk, reason: reason,
                                                  actionDescription: desc)
            // P1.1: id-bound notification twin of the sheet. Whichever surface answers
            // first wins; the other becomes a no-op — one continuation, at most one
            // resolve, never a duplicate authorization.
            Task { [weak self] in
                guard let self else { return }
                await self.notifications.schedule(
                    risk: risk, reason: reason, actionDescription: desc,
                    timeout: 120) { granted in
                        self.resolveApproval(granted)
                    }
            }
            // Local mirror of the coordinator timeout so the sheet never outlives the
            // decision window (sheet taps after this resolve to a no-op denial).
            Task {
                try? await Task.sleep(nanoseconds: 120_000_000_000)
                if self.pendingApproval != nil { self.resolveApproval(false) }
            }
        }
    }

    func resolveApproval(_ granted: Bool) {
        notifications.abandon()   // drop the notification twin — no second decision
        guard let cont = approvalResume else { return }
        approvalResume = nil
        pendingApproval = nil
        cont.resume(returning: granted)
    }

    // MARK: audit export / inspection (reads DISK, so past sessions are included)

    func exportAudit() async -> String {
        if let docs = FileManager.default.urls(for: .documentDirectory,
                                               in: .userDomainMask).first {
            let (fromDisk, skipped) = AuditInspection.readAll(root: docs)
            if !fromDisk.isEmpty {
                return fromDisk.map(AuditLog.encode).joined(separator: "\n")
                    + (skipped > 0 ? "\n<!-- skipped \(skipped) malformed line(s) -->" : "")
            }
        }
        let events = await audit.snapshot()
        return events.map(AuditLog.encode).joined(separator: "\n")
    }

    func auditDiagnostics() async -> (events: Int, writeFailures: Int, lastError: String?) {
        await audit.diagnostics()
    }
}
