import Foundation
import CRADELProtocol

/// Deterministic chat routing (iOS v1). Parity rules from the contract:
///  - a message starting with "task:" ALWAYS goes to the agent loop, verbatim remainder;
///  - profile-setup phrasing is answered locally (no model, no scraping);
///  - everything else is ordinary chat handled by the configured backend.
/// The Android model-based intent envelope is deliberately NOT ported for v1 — fewer
/// moving parts, zero risk of a conversation silently starting device execution.
public enum ChatRouter {

    public enum Route: Equatable, Sendable {
        case startTask(task: String, ack: String)
        case profileSetup(message: String)
        case askModel(userText: String)
    }

    static let profilePhrases: [String] = [
        "learn about me", "set up my profile", "profile setup",
        "know me better", "my profile",
    ]

    public static func route(_ text: String) -> Route {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.lowercased().hasPrefix("task:") {
            let task = String(trimmed.dropFirst(5)).trimmingCharacters(in: .whitespacesAndNewlines)
            if task.isEmpty {
                return .askModel(userText: text)
            }
            return .startTask(task: task, ack: "On it — running your task:\n\"\(task.truncated(160))\"")
        }
        let lower = trimmed.lowercased()
        if profilePhrases.contains(where: { lower.contains($0) }) {
            return .profileSetup(message: """
            Profile & memory stays on this device: CRADEL stores only capped facts \
            (device model, OS, language, time zone — never message text, passwords or photos). \
            The Android app collects these through its setup flow; iOS ships the same policy \
            without a scraper.
            """)
        }
        return .askModel(userText: text)
    }
}

// MARK: - LoopGuard

/// Same-action + same-screen repetition detector (contract: recovery ladder).
public final class LoopGuard: @unchecked Sendable {
    public enum Verdict: Equatable, Sendable {
        case proceed(warning: String?)
        case recover(tier: Int, reason: String)
        case abort(reason: String)
    }

    private var counts: [String: Int] = [:]
    private let abortAt: Int

    public init(abortAt: Int = 5) {
        self.abortAt = max(3, abortAt)
    }

    public func record(screenID: String, action: String) -> Verdict {
        let key = screenID + "|" + action
        let n = (counts[key] ?? 0) + 1
        counts[key] = n
        if n >= abortAt {
            return .abort(reason: "The same action was attempted \(n) times on the same screen without any change. The current approach is not working.")
        }
        if n == abortAt - 2 {
            return .recover(tier: 1, reason: "Repeating the same action on the same screen (\(n)x) — drop history and try differently.")
        }
        if n == abortAt - 1 {
            return .recover(tier: 2, reason: "Still stuck (\(n)x) — re-observe before spending another request.")
        }
        return .proceed(warning: n >= 2 ? "Possible repetition: this action+screen pair is at \(n)x." : nil)
    }

    public func onScreenChanged() {
        counts.removeAll()
    }
}
