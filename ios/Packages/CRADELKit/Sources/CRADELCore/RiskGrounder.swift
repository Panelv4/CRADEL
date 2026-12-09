import Foundation
import CRADELProtocol

// MARK: P1.3 (DEF-1 hardened): deterministic risk grounding
//
// Grounding gives `confirmRiskyActions` real, deterministic semantics WITHOUT
// weakening any floor. Decision consequences live in PolicyEngine (DEF-1):
//
//   • LOW  (benign): allow, unless step-by-step mode confirms everything.
//   • HIGH (financial, securitySettings, auth): approval REQUIRED in both
//     confirm modes — the flag can never bypass a mandatory category (DEF-1).
//   • MEDIUM + confirm ON: approval required.
//   • MEDIUM + confirm OFF: destructive/install are refused outright
//     (fail closed, rule `<rule>.confirm-off`); ordinary sends stay allowed.
//   • openURL/runShortcut approvals and every floor (password fields, scheme,
//     capability, untrusted content) apply in both modes regardless.
//
// Classification word lists and the strongest-rank-first priority mirror
// Android PolicyEngine (PAYMENT/AUTH/INSTALL/DELETE/PERMISSION/SEND word
// sets, escalate() keeping the highest rank). Evidence differs by platform —
// Android grounds on the accessibility tree/typed phrase, iOS on the bound
// element label + typed payload — so vectors in
// shared/contract/policy-parity-vectors.json pin the shared canonical cases.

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
        // Priority = Android escalate() strongest-rank-first:
        // AUTH(6) > SECURITY_SETTINGS(5) > INSTALL(4) > DESTRUCTIVE(3) >
        // FINANCIAL(2) > SENSITIVE(1). First match in this order wins, which is
        // equivalent to Android's highest-rank-wins accumulation for these sets.
        if containsAny(text, authWords) { return .auth }
        if containsAny(text, securityWords) { return .securitySettings }
        if containsAny(text, installWords) { return .install }
        if containsAny(text, deleteWords) { return .destructive }
        if containsAny(text, paymentWords) { return .financial }
        if containsAny(text, sendWords) { return .sensitive }
        return .benign
    }

    // Word lists aligned with Android PolicyEngine companion word sets.
    // ("install" substring-matches "uninstall", as on Android; the install
    // bucket is checked before delete, so "Uninstall" grounds INSTALL not
    // DESTRUCTIVE — identical to Android's strongest-rank-wins outcome.)
    private static let authWords = [
        "password", "passcode", "pin", "otp", "sign in", "sign-in", "log in",
        "login", "verification code", "one-time code", "2fa", "authenticate",
    ]
    private static let securityWords = [
        "permission", "privacy", "device admin", "security settings", "accessibility",
    ]
    private static let installWords = [
        "install", "update app", "download and install", "package installer", "apk",
    ]
    private static let deleteWords = [
        "delete", "remove", "erase", "wipe", "clear data", "reset", "format",
        "discard", "trash",
    ]
    private static let paymentWords = [
        // Android PAYMENT_WORDS…
        "pay", "payment", "checkout", "confirm order", "place order", "buy now",
        "subscribe", "upi", "amount", "₹", "credit card", "cvv",
        // …plus the iOS prototype's stricter extras (superset: only ever adds
        // approvals/denials, never removes one Android would apply).
        "purchase", "wire transfer", "transfer", "add card", "price",
    ]
    private static let sendWords = [
        // Android SEND_WORDS (superset of the prototype's "send to"/"share with"/…).
        "send", "share", "post", "publish", "submit", "reply", "forward", "call",
    ]

    private static func containsAny(_ text: String, _ needles: [String]) -> Bool {
        needles.contains { text.contains($0) }
    }
}
