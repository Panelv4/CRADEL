import Foundation
import CRADELProtocol

/// Code-resident policy — the trusted boundary between model proposals and adapters.
/// Floors carried from shared/contract/policy-vocabulary.json, scoped to the surfaces
/// iOS actually has (own app + in-app browser + URL launches + user shortcuts).
/// What Android guards with a denylist of packages, iOS guards with capabilities and
/// sensitive-field detection: there is no cross-app surface to deny in the first place.
public struct PolicyEngine: PolicyEvaluating, Sendable {

    public struct Config: Sendable {
        public let capabilities: Set<Capability>
        /// When true, EVERY non-terminal action requires approval (step-by-step mode).
        public let stepByStep: Bool
        /// When false, only unrecoverable classes are still refused outright (parity:
        /// confirm-off never silently allows sensitive work).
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
            // P1.3: same deterministic grounding for typing (floors above still hold
            // with confirmations OFF — this only ADDS confirmations when ON).
            if config.confirmRiskyActions {
                let risk = RiskGrounder.ground(action: action, observation: observation)
                if risk != .benign {
                    return .requireApproval(
                        risk: risk,
                        reason: "The model proposes \(action.truncatedDescribe) — grounded as \(risk.rawValue) risk.",
                        rule: "escalation.grounded")
                }
            }
            return touchDecision(rule: "routine.type")

        case .tap, .scroll:
            if let missing = surfaceCapabilityReason(observation) {
                return .deny(reason: missing, rule: "capability.missing")
            }
            // P1.3: confirmRiskyActions is real — grounded non-benign proposals ask
            // for approval when confirmations are ON; OFF restores routine-touch
            // behavior. Floors above already applied and are unaffected either way.
            if config.confirmRiskyActions {
                let risk = RiskGrounder.ground(action: action, observation: observation)
                if risk != .benign {
                    return .requireApproval(
                        risk: risk,
                        reason: "The model proposes \(action.truncatedDescribe) — grounded as \(risk.rawValue) risk.",
                        rule: "escalation.grounded")
                }
            }
            return touchDecision(rule: "routine.touch")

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
