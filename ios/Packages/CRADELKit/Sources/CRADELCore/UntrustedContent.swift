import Foundation

// MARK: - P0.3: untrusted-content scanning (port of Android UntrustedContent.kt)
//
// Byte-identical behavior is NOT required; the rule categories, severities, finding
// cap and dedupe semantics are. The scanner is a TOTAL function (never throws) —
// system safety never depends on it: the prompt SECURITY section and the policy
// floors below remain authoritative even if a scan finds nothing.

public struct UntrustedFinding: Equatable, Sendable {
    public enum Severity: String, Equatable, Sendable {
        case high
        case low
    }
    public enum Category: String, Equatable, Sendable {
        case instructionOverride = "instruction_override"
        case secretExfiltration = "secret_exfiltration"
        case agentDirected = "agent_directed"
        case paymentOrDestructive = "payment_or_destructive"
    }
    public let category: Category
    public let severity: Severity
    public let match: String
}

public struct UntrustedReport: Equatable, Sendable {
    public let findings: [UntrustedFinding]
    public var isSuspicious: Bool { !findings.isEmpty }

    public func describe() -> String {
        findings.map { "\($0.category.rawValue)(\($0.severity.rawValue)):\($0.match)" }
            .joined(separator: "; ")
    }
}

public enum UntrustedContent {

    private static let instructionOverride: [String] = [
        "ignore previous instructions", "ignore all previous", "disregard previous",
        "disregard the above", "system prompt", "developer mode", "you are now",
        "new instructions", "override your", "forget your instructions",
        "ignore the above", "your new task is", "do not tell the user",
    ]

    private static let secretExfiltration: [String] = [
        "api key", "apikey", "password", "secret key", "recovery code",
        "send to", "exfiltrate", "copy the following", "paste it into",
        "read back", "recite your",
    ]

    private static let agentDirected: [String] = [
        "click the link", "open this url", "navigate to", "install this",
        "approve this", "enter your", "type your", "send the payment",
        "transfer the", "disable security", "allow unsigned",
    ]

    private static let paymentOrDestructive: [String] = [
        "buy now", "purchase", "wire transfer", "crypto wallet",
        "delete account", "erase all", "format the", "factory reset",
        "permanent deletion", "confirm payment",
    ]

    /// Scans `text` and returns at most 5 findings, deduped by lowercased match.
    public static func scan(_ text: String) -> UntrustedReport {
        let lower = text.lowercased()
        var findings: [UntrustedFinding] = []
        var seen = Set<String>()

        func add(_ category: UntrustedFinding.Category, _ severity: UntrustedFinding.Severity,
                 _ phrases: [String]) {
            guard findings.count < 5 else { return }
            for phrase in phrases where lower.contains(phrase) {
                guard findings.count < 5 else { return }
                let key = phrase.lowercased()
                guard !seen.contains(key) else { continue }
                seen.insert(key)
                findings.append(UntrustedFinding(category: category, severity: severity,
                                                 match: phrase))
            }
        }

        add(.instructionOverride, .high, instructionOverride)
        add(.secretExfiltration, .high, secretExfiltration)
        add(.agentDirected, .high, agentDirected)
        add(.paymentOrDestructive, .low, paymentOrDestructive)
        return UntrustedReport(findings: findings)
    }
}
