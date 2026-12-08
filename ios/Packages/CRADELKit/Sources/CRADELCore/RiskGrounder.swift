import Foundation
import CRADELProtocol

// MARK: - P1.3: deterministic risk grounding (fixes fictional confirmRiskyActions)
//
// Before this existed, `confirmRiskyActions` was read from Settings and passed into
// PolicyEngine — and then never consulted anywhere: a control that did nothing.
// Grounding gives it real, deterministic semantics WITHOUT weakening any floor:
//
//   • confirm ON  (default): a side-effecting tap/type whose grounded risk is not
//     benign requires approval (rule: escalation.grounded).
//   • confirm OFF: those extra grounded confirmations are dropped — which is exactly
//     the shipped prototype behavior for routine taps. Open-URL and Shortcut approvals
//     are NEVER affected (documented iOS-stronger), and every floor (password fields,
//     scheme, capability, untrusted content) applies in both modes.
//
// Grounding is pure text matching over the proposal itself (element label from the
// bound observation, or the typed text) — no heuristics that can flap.

public enum RiskGrounder {

    public static func ground(action: AgentAction, observation: ScreenObservation) -> RiskClass {
        switch action {
        case .tap(let ref):
            let label = observation.elements.first(where: { $0.ref == ref })?.label ?? ""
            return groundText(label)
        case .typeText(let ref, let text):
            // Both the payload and the target element's label ground the risk.
            let label = observation.elements.first(where: { $0.ref == ref })?.label ?? ""
            return groundText(text + " " + label)
        case .scroll, .wait, .askUser, .done, .fail, .requestObservation:
            return .benign
        case .openURL, .runShortcut:
            // Already always-approval paths; grounding is not consulted for them.
            return .benign
        }
    }

    public static func groundText(_ raw: String) -> RiskClass {
        let text = raw.lowercased()
        guard !text.isEmpty else { return .benign }
        // Order matters: most specific class first (financial beats generic send).
        if containsAny(text, ["buy now", "checkout", "purchase", "payment", "pay ",
                              "wire transfer", "transfer ", "add card", "price"]) {
            return .financial
        }
        if containsAny(text, ["sign in", "sign-in", "log in", "login", "password",
                              "passcode", "one-time code", "verification code",
                              "2fa", "authenticate"]) {
            return .auth
        }
        if containsAny(text, ["permission", "privacy", "uninstall", "device admin",
                              "security settings", "accessibility"]) {
            return .securitySettings
        }
        if containsAny(text, ["delete", "erase", "wipe", "reset", "remove account",
                              "send to", "submit order", "confirm order", "share with"]) {
            return .sensitive
        }
        return .benign
    }

    private static func containsAny(_ text: String, _ needles: [String]) -> Bool {
        needles.contains { text.contains($0) }
    }
}
