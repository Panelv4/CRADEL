import Foundation
import CRADELProtocol

/// Code-resident policy — the trusted boundary between model proposals and adapters.
/// Floors carried from shared/contract/policy-vocabulary.v2.json (v1 preserved),
/// scoped to the surfaces iOS actually has (own app + in-app browser + URL launches
/// + user shortcuts). What Android guards with a denylist of packages, iOS guards
/// with capabilities and sensitive-field detection: there is no cross-app surface
/// to deny in the first place.
public struct PolicyEngine: PolicyEvaluating, Sendable {

    public struct Config: Sendable {
        public let capabilities: Set<Capability>
        /// When true, EVERY non-terminal action requires approval (step-by-step mode).
        public let stepByStep: Bool
        /// When true, every grounded MEDIUM+ action requires approval (the
        /// prototype/Android `confirmRiskyActions` flag).
        /// When false, ordinary (SENSITIVE) work stays allowed, but the
        /// mandatory categories can NEVER be bypassed by this flag (DEF-1,
        /// Android parity): HIGH always requires approval, and the
        /// unrecoverable MEDIUM classes (destructive, install) are refused
        /// outright (fail closed, rule `<rule>.confirm-off`).
        public let confirmRiskyActions: Bool

        public init(capabilities: Set<Capability>, stepByStep: Bool = false,
                    confirmRiskyActions: Bool = true) {
            self.capabilities = capabilities
            self.stepByStep = stepByStep
            self.confirmRiskyActions = confirmRiskyActions
        }
    }

    public let config: Config

    public init(config: Config) {
        self.config = config
    }

    // MARK: screen gate — a denied screen is never shown to the model

    public func checkScreen(_ observation: ScreenObservation) -> ScreenDecision {
        if observation.isEmpty {
            return .deny(reason: "The surface has no readable content (rule: screen.empty). It may still be loading or blocked. Handing control back to you.")
        }
        return .allow
    }

    // MARK: action gate

    public func checkAction(_ action: AgentAction, observation: ScreenObservation,
                            task: String) -> PolicyDecision {
        // P0.3 defense-in-depth (iOS-additive, documented): a PROPOSED side-effecting
        // action carrying HIGH-severity injection text (instruction override, secret
        // exfiltration, agent-directed command) is denied before any other evaluation.
        // LOW findings are advisory only; control actions are never scanned so a
        // benign `done` summary can not be blocked. Safety never depends on this scan —
        // the prompt SECURITY section and the floors below apply regardless.
        switch action {
        case .requestObservation, .askUser, .done, .fail:
            break
        default:
            let hostile = UntrustedContent.scan(action.describe)
            if let finding = hostile.findings.first(where: { $0.severity == .high }) {
                return .deny(reason: "Untrusted content in proposed action (\(finding.category.rawValue)): \(finding.match)",
                             rule: "untrusted.content")
            }
        }

        switch action {
        case .requestObservation, .askUser, .done, .fail:
            return .allow            // control actions: no device side effect

        case .wait:
            return config.stepByStep
                ? .requireApproval(risk: .benign, reason: "Step-by-step mode: confirm this wait.", rule: "routine.step-by-step")
                : .allow

        case .typeText:
            // Floor: password-like fields are never typed into (both platforms).
            if observation.sensitiveFieldsPresent {
                return .deny(reason: "A sensitive field is on this surface; CRADEL never types into it.",
                             rule: "auth.password-field")
            }
            if let missing = surfaceCapabilityReason(observation) {
                return .deny(reason: missing, rule: "capability.missing")
            }
            // DEF-1: grounded decision in BOTH confirm modes (floors above still
            // hold with confirmations OFF).
            return groundedDecision(action: action, observation: observation,
                                    task: task, fallbackRule: "routine.type")

        case .tap, .scroll:
            if let missing = surfaceCapabilityReason(observation) {
                return .deny(reason: missing, rule: "capability.missing")
            }
            // DEF-1: grounded decision in BOTH confirm modes (floors above already
            // applied and are unaffected either way).
            return groundedDecision(action: action, observation: observation,
                                    task: task, fallbackRule: "routine.touch")

        case .openURL:
            // Floor: http(s) only (contract: url.scheme).
            guard let scheme = URL(string: action.urlString)?.scheme?.lowercased(),
                  scheme == "http" || scheme == "https" else {
                return .deny(reason: "Only http(s) URLs may be opened.", rule: "url.scheme")
            }
            guard config.capabilities.contains(.openURL) else {
                return .deny(reason: "This platform cannot open URLs (capability unavailable).",
                             rule: "capability.missing")
            }
            // Leaving the active surface is a user-visible act: always confirm once.
            return .requireApproval(risk: .auth,
                                    reason: "Opening \(action.urlString.truncated(80)) leaves the current surface.",
                                    rule: "url.launch")

        case .runShortcut:
            guard config.capabilities.contains(.runShortcut) else {
                return .deny(reason: "Shortcuts integration is not enabled on this platform.",
                             rule: "capability.missing")
            }
            // A shortcut can do anything the user's shortcut does — explicit approval,
            // never covered by "confirmations off" (unrecoverable-class posture).
            return .requireApproval(risk: .sensitive,
                                    reason: "Running Shortcut \"\(action.nameParameter)\" executes the user's own automation outside CRADEL's sight.",
                                    rule: "shortcut.execute")
        }
    }

    // MARK: helpers

    /// DEF-1 — Android-parity grounded decision for tap/scroll/typeText proposals.
    /// Mirrors `PolicyEngine.decide()` tier flow exactly:
    ///   LOW    → allow (step-by-step may still confirm — iOS is never looser).
    ///   HIGH   → RequireApproval in BOTH confirm modes; the flag never bypasses
    ///            a mandatory category, and task text never covers it.
    ///   MEDIUM → confirm ON: RequireApproval.
    ///            confirm OFF: unrecoverable classes (destructive, install)
    ///            refused outright (fail closed); ordinary sends allowed.
    /// Default-deny, floors, STOP and cancellation are handled outside this
    /// helper and are unaffected.
    private func groundedDecision(action: AgentAction, observation: ScreenObservation,
                                  task: String, fallbackRule: String) -> PolicyDecision {
        let risk = RiskGrounder.ground(action: action, observation: observation)
        switch risk.tier {
        case .low:
            return touchDecision(rule: fallbackRule)

        case .high:
            // Mandatory explicit confirmation immediately before the action —
            // even with confirmations off, and never covered by the task.
            // (iOS has no autopilot trust mode; nothing here can auto-approve.)
            let scope = task.trimmingCharacters(in: .whitespacesAndNewlines)
            var reason = "The model proposes \(action.truncatedDescribe) — grounded as " +
                "\(risk.rawValue) risk. High-risk action: your explicit confirmation " +
                "is required immediately before it happens."
            if scope.isEmpty {
                reason += " Task authorization never covers this."
            } else {
                reason += " Task authorization (\"\(scope.prefix(120))\") never covers this."
            }
            return .requireApproval(risk: risk, reason: reason, rule: "escalation.grounded")

        case .medium:
            if config.confirmRiskyActions {
                return .requireApproval(
                    risk: risk,
                    reason: "The model proposes \(action.truncatedDescribe) — grounded as \(risk.rawValue) risk.",
                    rule: "escalation.grounded")
            }
            // Confirmations off: unrecoverable classes stop outright (fail
            // closed) — never silently allowed; ordinary sends remain permitted.
            if Self.hardBlockedRisks.contains(risk) {
                return .deny(
                    reason: "Confirmations are off, so CRADEL refuses \(risk.label) actions " +
                        "outright instead of doing them unattended.",
                    rule: "escalation.grounded.confirm-off")
            }
            return touchDecision(rule: fallbackRule)
        }
    }

    /// Risks that must be refused even when the user disabled confirmations
    /// (Android `hardBlockedRisks()`; AUTH/SECURITY_SETTINGS also appear there
    /// but reach this set only via the HIGH path, which requires approval).
    static let hardBlockedRisks: Set<RiskClass> = [.destructive, .install, .auth, .securitySettings]

    /// Capability gate per observation surface (fail-closed: missing capability is a
    /// policy denial, never an adapter crash).
    private func surfaceCapabilityReason(_ o: ScreenObservation) -> String? {
        if o.surface.hasPrefix("web:") {
            return config.capabilities.contains(.webSurface) ? nil
                : "This platform has no web surface capability."
        }
        if o.surface.hasPrefix("ownui") {
            return config.capabilities.contains(.ownUI) ? nil
                : "This platform has no own-UI capability."
        }
        return nil
    }

    private func touchDecision(rule: String) -> PolicyDecision {
        if config.stepByStep {
            return .requireApproval(risk: .benign, reason: "Step-by-step mode: confirm this action.", rule: "routine.step-by-step")
        }
        return .allow
    }
}

extension AgentAction {
    /// Short, safe description for approval reasons.
    public var truncatedDescribe: String {
        String(describe.prefix(120))
    }

    /// URL for openURL actions (safe accessor used by policy + adapter).
    public var urlString: String {
        if case .openURL(let u) = self { return u }
        return ""
    }

    /// Name parameter for run_shortcut (safe accessor).
    public var nameParameter: String {
        if case .runShortcut(let n, _) = self { return n }
        return ""
    }
}
