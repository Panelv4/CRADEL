import Foundation
import XCTest
import CRADELProtocol
import CRADELCore
import CRADELAdapter

// MARK: - Shared fakes for the whole suite

final class FakeSurface: AgentSurface, @unchecked Sendable {
    let id: String
    var capabilities: Set<Capability>
    private let lock = NSLock()
    private let scripted: [ScreenObservation]
    private var cursor = 0
    private(set) var observeCount = 0
    private(set) var executed: [AgentAction] = []
    var observeError: Error?
    var executeHandler: ((AgentAction) -> ExecutionResult)?

    init(id: String = "fake",
         capabilities: Set<Capability> = [.webSurface],
         observations: [ScreenObservation]) {
        self.id = id
        self.capabilities = capabilities
        self.scripted = observations
    }

    func observe() async throws -> ScreenObservation {
        lock.lock(); defer { lock.unlock() }
        if let error = observeError { throw error }
        observeCount += 1
        guard !scripted.isEmpty else { throw DOMSurfaceError.noWebView }
        let obs = cursor < scripted.count ? scripted[cursor] : scripted[scripted.count - 1]
        cursor += 1
        return obs
    }

    func execute(_ action: AgentAction) async throws -> ExecutionResult {
        lock.lock(); executed.append(action); let handler = executeHandler; lock.unlock()
        if let handler { return handler(action) }
        return .executed(detail: "ok \(action.name)", changed: nil)
    }
}

final class ScriptedBackend: ModelBackend, @unchecked Sendable {
    enum Item {
        case reply(String)
        case failure(Error)
    }
    private let lock = NSLock()
    private var items: [Item]
    private(set) var requests: [(system: String, user: String)] = []

    init(_ replies: [Item]) {
        self.items = replies
    }

    convenience init(texts: [String]) {
        self.init(texts.map { .reply($0) })
    }

    func complete(system: String, user: String,
                  temperature: Double, maxTokens: Int) async throws -> ModelReply {
        lock.lock()
        requests.append((system, user))
        let item: Item
        if items.count > 1 { item = items.removeFirst() }
        else { item = items[0] }
        lock.unlock()
        switch item {
        case .reply(let t): return ModelReply(text: t, finishReason: "stop")
        case .failure(let e): throw e
        }
    }
}

final class SpyApprovals: ApprovalAuthorizing, @unchecked Sendable {
    private let lock = NSLock()
    private var results: [Bool]
    private(set) var calls: [(risk: RiskClass, reason: String)] = []
    var onCall: (() -> Void)?

    init(results: [Bool]) {
        self.results = results
    }

    func request(risk: RiskClass, reason: String, actionDescription: String) async -> Bool {
        lock.lock()
        calls.append((risk, reason))
        let onCall = self.onCall
        let result: Bool
        if results.count > 1 { result = results.removeFirst() }
        else { result = results[0] }
        lock.unlock()
        onCall?()
        return result
    }
}

func makeObs(id: String = "A",
             surface: String = "web:https://example.test/page",
             title: String? = "Page",
             text: String = "Hello world",
             elements: [UIElement] = [UIElement(ref: "e0", role: "button", label: "Go")],
             sensitive: Bool = false) -> ScreenObservation {
    ScreenObservation(id: id, surface: surface, title: title, text: text,
                      elements: elements, sensitiveFieldsPresent: sensitive,
                      via: "fake", capturedAt: Date())
}

func makeLoop(surface: FakeSurface, backend: ScriptedBackend,
              policy: PolicyEvaluating? = nil,
              approvals: ApprovalAuthorizing? = nil,
              stop: StopSwitch? = nil,
              audit: AuditLog? = nil,
              capabilities: Set<Capability> = [.webSurface, .openURL, .runShortcut],
              config: LoopConfig? = nil,
              approvalTimeout: TimeInterval = 5) throws -> (AgentLoop, AuditLog, StopStore) {
    let stopStore = stop as? StopStore ?? StopStore()
    let auditLog = audit ?? AuditLog(sessionID: "test-session")
    let engine = policy ?? PolicyEngine(config: .init(capabilities: capabilities))
    let approver = approvals ?? SpyApprovals(results: [true])
    let cfg = config ?? LoopConfig(task: "test task", maxSteps: 10, stepDelayMs: 0)
    let loop = AgentLoop(surface: surface, backend: backend, policy: engine,
                         approvals: approver, stop: stopStore, audit: auditLog,
                         capabilities: capabilities, config: cfg)
    _ = approvalTimeout
    return (loop, auditLog, stopStore)
}

func kinds(_ log: AuditLog) async -> [AuditEventKind] {
    await log.snapshot().map(\.kind)
}
