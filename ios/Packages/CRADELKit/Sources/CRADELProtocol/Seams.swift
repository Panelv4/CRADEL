import Foundation

// MARK: - The five seams (documented verbatim in CRADEL_IOS_API_CONTRACTS.md §1)

/// Observation + execution over one legally-readable surface.
/// Implementations: WKWebView DOM adapter (iOS), fakes (tests).
public protocol AgentSurface: Sendable {
    var id: String { get }
    var capabilities: Set<Capability> { get }
    func observe() async throws -> ScreenObservation
    func execute(_ action: AgentAction) async throws -> ExecutionResult
}

public protocol ModelBackend: Sendable {
    func complete(system: String, user: String,
                  temperature: Double, maxTokens: Int) async throws -> ModelReply
}

/// MUST default-deny: timeout, dismissal or cancellation all yield `false`.
public protocol ApprovalAuthorizing: Sendable {
    func request(risk: RiskClass, reason: String, actionDescription: String) async -> Bool
}

public protocol StopSwitch: AnyObject, Sendable {
    var isStopRequested: Bool { get }
    func requestStop()
}

public protocol AuditSink: Sendable {
    func append(_ event: AuditEvent) async
}

public protocol PolicyEvaluating: Sendable {
    func checkScreen(_ observation: ScreenObservation) -> ScreenDecision
    func checkAction(_ action: AgentAction,
                     observation: ScreenObservation,
                     task: String) -> PolicyDecision
}

/// Prompt construction (byte-shape parity rules in shared/contract/prompt-contract.md).
public protocol PromptBuilding: Sendable {
    func systemPrompt(capabilities: Set<Capability>) -> String
    func userPrompt(task: String, observation: ScreenObservation,
                    history: [String], lastError: String?, stepIndex: Int,
                    maxSteps: Int, unchangedStreak: Int) -> String
}
