import Foundation
import CommonCrypto

// MARK: - Observation

/// A structured snapshot of whatever surface the adapter can legally read.
/// `id` is a content hash: verification compares ids, never screenshots.
public struct ScreenObservation: Equatable, Sendable {
    public let id: String
    public let surface: String
    public let title: String?
    public let text: String
    public let elements: [UIElement]
    public let sensitiveFieldsPresent: Bool
    public let via: String
    public let capturedAt: Date

    public init(id: String, surface: String, title: String?, text: String,
                elements: [UIElement], sensitiveFieldsPresent: Bool, via: String,
                capturedAt: Date = Date()) {
        self.id = id
        self.surface = surface
        self.title = title
        self.text = text
        self.elements = elements
        self.sensitiveFieldsPresent = sensitiveFieldsPresent
        self.via = via
        self.capturedAt = capturedAt
    }

    public var isEmpty: Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// Content hash used for change detection (sha256, first 16 hex — audit parity).
    public static func hash(text: String, elements: [UIElement]) -> String {
        let material = text + "\u{1E}" + elements.map { "\($0.ref)|\($0.role)|\($0.label)|\($0.value ?? "")" }.joined(separator: "\u{1F}")
        var bytes = [UInt8](repeating: 0, count: 32)
        material.data(using: .utf8)!.withUnsafeBytes { raw in
            _ = CC_SHA256(raw.baseAddress, CC_LONG(raw.count), &bytes)
        }
        return bytes.map { String(format: "%02x", $0) }.joined().prefix(16).description
    }
}

public struct UIElement: Equatable, Sendable, Codable {
    public let ref: String
    public let role: String
    public let label: String
    public let value: String?
    public let enabled: Bool
    public let actionable: Bool

    public init(ref: String, role: String, label: String, value: String? = nil,
                enabled: Bool = true, actionable: Bool = true) {
        self.ref = ref
        self.role = role
        self.label = label
        self.value = value
        self.enabled = enabled
        self.actionable = actionable
    }
}

// MARK: - Actions

public enum ScrollDirection: String, Codable, Sendable {
    case up, down, left, right
}

/// Exactly the union of shared/contract/action-schema.json (+ iosExtensions).
/// iOS executes only what its capabilities back — the policy engine enforces that
/// before any adapter is reached.
public enum AgentAction: Equatable, Sendable {
    case tap(ref: String)
    case typeText(ref: String, text: String)
    case scroll(direction: ScrollDirection, ref: String?)
    case openURL(url: String)
    case runShortcut(name: String, input: String?)
    case wait(ms: Int)
    case askUser(question: String)
    case done(summary: String)
    case fail(reason: String)
    case requestObservation

    /// Stable one-line description for prompts, history and audit (contract history line).
    public var describe: String {
        switch self {
        case .tap(let ref): return "tap_node {\"\(ref)\"}"
        case .typeText(let ref, let text): return "type_text \"\(text.truncated(40))\" -> \(ref)"
        case .scroll(let dir, let ref): return "scroll \(dir.rawValue)\(ref.map { " \($0)" } ?? "")"
        case .openURL(let url): return "open_url \(url)"
        case .runShortcut(let name, let input):
            let inputDesc = input.map { "\"\($0.truncated(120))\"" } ?? "null"
            return "run_shortcut \(name) input=\(inputDesc)"
        case .wait(let ms): return "wait \(ms)ms"
        case .askUser(let q): return "ask_user \"\(q.truncated(60))\""
        case .done(let s): return "done \"\(s.truncated(60))\""
        case .fail(let r): return "fail \"\(r.truncated(60))\""
        case .requestObservation: return "request_screenshot {}"
        }
    }

    /// Audit action name (contract vocabulary).
    public var name: String {
        switch self {
        case .tap: return "tap_node"
        case .typeText: return "type_text"
        case .scroll: return "scroll"
        case .openURL: return "open_url"
        case .runShortcut: return "run_shortcut"
        case .wait: return "wait"
        case .askUser: return "ask_user"
        case .done: return "done"
        case .fail: return "fail"
        case .requestObservation: return "request_screenshot"
        }
    }
}

/// What the adapter ACTUALLY did. Optimism is a bug: only `.executed` means side effects.
public enum ExecutionResult: Equatable, Sendable {
    case executed(detail: String, changed: Bool?)
    case failed(reason: String)
    case denied(reason: String)
    case cancelled(reason: String)
}

// MARK: - Policy

public enum RiskTier: String, Sendable {
    case low, medium, high
}

public enum RiskClass: String, Sendable, CaseIterable {
    // DEF-2 (contract v2): mirrors Android PolicyModels.RiskClass exactly —
    // seven classes, Android ranks and tiers. v1 (five classes, AUTH/SENSITIVE
    // tiers inverted) is preserved untouched in shared/contract/policy-vocabulary.json;
    // the corrected authority is shared/contract/policy-vocabulary.v2.json.
    case benign
    case sensitive
    case financial
    case destructive
    case install
    case securitySettings
    case auth

    /// Ranks per contract v2 — identical to Android `RiskClass.rank`
    /// (strongest-wins comparisons rely on these being order-identical).
    public var rank: Int {
        switch self {
        case .benign: return 0
        case .sensitive: return 1
        case .financial: return 2
        case .destructive: return 3
        case .install: return 4
        case .securitySettings: return 5
        case .auth: return 6
        }
    }

    /// Tiers per contract v2 — identical to Android `RiskClass.tier`.
    public var tier: RiskTier {
        switch self {
        case .benign: return .low
        case .sensitive: return .medium
        case .destructive: return .medium
        case .install: return .medium
        case .financial: return .high
        case .securitySettings: return .high
        case .auth: return .high
        }
    }

    /// Display label (UI): enum-style name.
    public var label: String {
        switch self {
        case .benign: return "BENIGN"
        case .sensitive: return "SENSITIVE"
        case .financial: return "FINANCIAL"
        case .destructive: return "DESTRUCTIVE"
        case .install: return "INSTALL"
        case .securitySettings: return "SECURITY_SETTINGS"
        case .auth: return "AUTH"
        }
    }

    /// Audit vocabulary (DEF-3): the phrase Android writes into the audit `risk`
    /// field (`RiskClass.label` there), pinned by contract v2
    /// `auditRiskVocabulary`. Audit lines must be cross-platform comparable, so
    /// the audit writer uses this — never `label`.
    public var auditPhrase: String {
        switch self {
        case .benign: return "routine"
        case .sensitive: return "sends something"
        case .financial: return "money"
        case .destructive: return "deletes data"
        case .install: return "installs/uninstalls"
        case .securitySettings: return "changes security settings"
        case .auth: return "login / password"
        }
    }
}

public enum PolicyDecision: Equatable, Sendable {
    case allow
    case requireApproval(risk: RiskClass, reason: String, rule: String)
    case deny(reason: String, rule: String)

    /// Audit decision label (contract decisionLabels).
    public var auditLabel: String {
        switch self {
        case .allow: return "allow"
        case .requireApproval: return "approval:pending"
        case .deny: return "deny"
        }
    }
}

public enum ScreenDecision: Equatable, Sendable {
    case allow
    case deny(reason: String)
}

// MARK: - Capabilities

public enum Capability: String, Sendable, Codable, CaseIterable {
    case webSurface
    case ownUI
    case openURL
    case runShortcut
    case screenCapture
    case notificationApprovals
}

// MARK: - Model

public struct ModelReply: Equatable, Sendable {
    public let text: String
    public let finishReason: String?
    public let promptTokens: Int?
    public let completionTokens: Int?

    public init(text: String, finishReason: String? = nil,
                promptTokens: Int? = nil, completionTokens: Int? = nil) {
        self.text = text
        self.finishReason = finishReason
        self.promptTokens = promptTokens
        self.completionTokens = completionTokens
    }
}

public enum LlmFailure: Error, Equatable, Sendable {
    case unreachable(detail: String)
    case http(code: Int, detail: String)
    case malformed(detail: String)
    case policyBlocked(detail: String)
    case timedOut(seconds: Int)

    /// User/model-facing rendering — "HTTP 404: …" parity with Kotlin LlmFailure.
    public var message: String {
        switch self {
        case .unreachable(let d): return d
        case .http(let code, let detail): return "HTTP \(code): \(detail)"
        case .malformed(let d): return d
        case .policyBlocked(let d): return d
        case .timedOut(let s): return "The model did not answer within \(s)s."
        }
    }
}

// MARK: - Run taxonomy (shared/contract/run-taxonomy.json)

public enum RunOutcome: Equatable, Sendable {
    case success(summary: String)
    case failed(reason: String)
    case needsInput(question: String)
    case stoppedByUser
    case aborted(reason: String)
    case timedOut(reason: String)

    public var isTerminal: Bool { true }
}

public enum RunStatus: String, Sendable {
    // Raw values are exactly the shared/contract/run-taxonomy.json spellings.
    case idle = "IDLE"
    case running = "RUNNING"
    case awaitingModel = "AWAITING_MODEL"
    case acting = "ACTING"
    case recovering = "RECOVERING"
    case awaitingApproval = "AWAITING_APPROVAL"
    case done = "DONE"
    case failed = "FAILED"
    case stopped = "STOPPED"
    case timedOut = "TIMED_OUT"
    case unverified = "UNVERIFIED"
    case interrupted = "INTERRUPTED"
    case awaitingInput = "AWAITING_INPUT"
}

/// Mirrors Kotlin statusForOutcome, including Success→unverified when the last
/// executed step was not verified.
public func statusForOutcome(_ outcome: RunOutcome, lastStepVerified: Bool?) -> RunStatus {
    switch outcome {
    case .success:
        return lastStepVerified == false ? .unverified : .done
    case .failed, .aborted:
        return .failed
    case .needsInput:
        return .awaitingInput
    case .timedOut:
        return .timedOut
    case .stoppedByUser:
        return .stopped
    }
}

// MARK: - Audit

public enum AuditEventKind: String, Sendable, Codable, CaseIterable {
    case sessionStart, observed, assumed, proposed, approved, denied
    case executed, failed, verified, stopped, error, sessionEnd
    /// P0.3 additive: an observation carried untrusted-content findings
    /// (documented in shared/contract audit-schema iosProfile).
    case untrustedInput
}

public struct AuditEvent: Equatable, Sendable, Codable {
    public let seq: Int
    public let at: Date
    public let sessionID: String
    public let step: Int
    public let kind: AuditEventKind
    public let payload: [String: String]

    public init(seq: Int, at: Date = Date(), sessionID: String, step: Int,
                kind: AuditEventKind, payload: [String: String] = [:]) {
        self.seq = seq
        self.at = at
        self.sessionID = sessionID
        self.step = step
        self.kind = kind
        self.payload = payload
    }
}

// MARK: - Loop config

public struct LoopConfig: Sendable {
    public let task: String
    public let maxSteps: Int
    public let maxRuntimeMs: Int
    public let maxRetriesPerStep: Int
    public let unchangedAbortStreak: Int
    public let temperature: Double
    public let maxOutputTokens: Int
    public let historyKeepVerbatim: Int
    public let stepDelayMs: UInt64

    public init(task: String,
                maxSteps: Int = 30,
                maxRuntimeMs: Int = 10 * 60 * 1000,
                maxRetriesPerStep: Int = 2,
                unchangedAbortStreak: Int = 5,
                temperature: Double = 0.2,
                maxOutputTokens: Int = 512,
                historyKeepVerbatim: Int = 8,
                stepDelayMs: UInt64 = 350) {
        self.task = task
        self.maxSteps = maxSteps
        self.maxRuntimeMs = maxRuntimeMs
        self.maxRetriesPerStep = maxRetriesPerStep
        self.unchangedAbortStreak = unchangedAbortStreak
        self.temperature = temperature
        self.maxOutputTokens = maxOutputTokens
        self.historyKeepVerbatim = historyKeepVerbatim
        self.stepDelayMs = stepDelayMs
    }
}

// MARK: - Step record (UI mirror; audit is the authority)

public struct StepRecord: Equatable, Sendable {
    public let index: Int
    public let at: Date
    public let observationID: String
    public let thought: String?
    public let actionName: String
    public let actionDetail: String
    public let result: String
    public let policyDecision: String
    public let approval: String?
    public let executed: Bool
    public let settled: Bool?
    public let verified: Bool?
    public let attemptRetries: Int

    public init(index: Int, at: Date = Date(), observationID: String, thought: String?,
                actionName: String, actionDetail: String, result: String,
                policyDecision: String, approval: String?, executed: Bool,
                settled: Bool?, verified: Bool?, attemptRetries: Int) {
        self.index = index
        self.at = at
        self.observationID = observationID
        self.thought = thought
        self.actionName = actionName
        self.actionDetail = actionDetail
        self.result = result
        self.policyDecision = policyDecision
        self.approval = approval
        self.executed = executed
        self.settled = settled
        self.verified = verified
        self.attemptRetries = attemptRetries
    }
}

extension String {
    public func truncated(_ n: Int) -> String {
        count <= n ? self : String(prefix(n)) + "…"
    }
}
