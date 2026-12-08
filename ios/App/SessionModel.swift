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

    let settings: SettingsStore
    let stop = StopStore()
    /// P0.1: production audit destination — append-only JSONL in Documents/audit/,
    /// never truncated, one file per day, shared with previous sessions.
    let audit: AuditLog = AuditLog(
        sessionID: UUID().uuidString.prefix(8).description,
        fileURL: SessionModel.auditFileURL()
    )

    static func auditFileURL() -> URL? {
        guard let docs = FileManager.default.urls(for: .documentDirectory,
                                                  in: .userDomainMask).first else { return nil }
        return AuditFileDestination.dailyFile(root: docs)
    }

    private var approvalResume: CheckedContinuation<Bool, Never>?
    private var runTask: Task<Void, Never>?
    private(set) var backing: WKScriptBacking?

    init(settings: SettingsStore) {
        self.settings = settings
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
            chat.append(ChatItem(kind: .error, text: "Enter a valid http(s) URL."))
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
        chat.append(ChatItem(kind: .user, text: text))
        switch ChatRouter.route(text) {
        case .startTask(let task, let ack):
            chat.append(ChatItem(kind: .ack, text: ack))
            startRun(task: task)
        case .profileSetup(let message):
            chat.append(ChatItem(kind: .notice, text: message))
        case .askModel(let userText):
            isBusy = true
            let backend = settings.makeBackend()
            let task = Task {
                do {
                    let reply = try await backend.complete(
                        system: "You are CRADEL's on-device assistant. Be concise and honest about what this iOS prototype can and cannot do (no cross-app control on iOS).",
                        user: userText, temperature: 0.4, maxTokens: 400)
                    self.chat.append(ChatItem(kind: .assistant, text: reply.text))
                } catch let failure as LlmFailure {
                    self.chat.append(ChatItem(kind: .error, text: friendlyModelMessage(failure)))
                } catch {
                    self.chat.append(ChatItem(kind: .error, text: error.localizedDescription))
                }
                self.isBusy = false
            }
            runTask = task
        }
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
            chat.append(ChatItem(kind: .error,
                                 text: "Open the Browser tab and load a page first — the observation surface is not attached."))
            return
        }
        guard !isBusy else {
            chat.append(ChatItem(kind: .notice, text: "A run is already in progress. STOP it first."))
            return
        }
        stop.reset()
        steps = []
        runOutcome = nil
        runStatus = .running
        isBusy = true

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
        switch outcome {
        case .success(let summary):
            runStatus = statusForOutcome(outcome, lastStepVerified: recorded.last?.verified)
            runOutcome = "✅ Done — \(summary)"
            chat.append(ChatItem(kind: .assistant, text: "Task complete: \(summary)"))
        case .needsInput(let question):
            runStatus = .awaitingInput
            runOutcome = "⏸ Waiting for your input"
            chat.append(ChatItem(kind: .assistant, text: "The task needs your input: \(question)"))
        case .stoppedByUser:
            runStatus = .stopped
            runOutcome = "🛑 Stopped by user"
            chat.append(ChatItem(kind: .notice, text: "Run stopped."))
        case .failed(let reason):
            runStatus = .failed
            runOutcome = "❌ Failed — \(reason)"
            chat.append(ChatItem(kind: .error, text: reason))
        case .aborted(let reason):
            runStatus = .failed
            runOutcome = "❌ Aborted — \(reason)"
            chat.append(ChatItem(kind: .error, text: reason))
        case .timedOut(let reason):
            runStatus = .timedOut
            runOutcome = "⏱ \(reason)"
            chat.append(ChatItem(kind: .error, text: reason))
        }
    }

    func stopRun() {
        stop.requestStop()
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
            // Local mirror of the coordinator timeout so the sheet never outlives the
            // decision window (sheet taps after this resolve to a no-op denial).
            Task {
                try? await Task.sleep(nanoseconds: 120_000_000_000)
                if self.pendingApproval != nil { self.resolveApproval(false) }
            }
        }
    }

    func resolveApproval(_ granted: Bool) {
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
