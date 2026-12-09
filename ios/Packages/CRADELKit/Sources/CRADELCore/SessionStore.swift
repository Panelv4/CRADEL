import Foundation
import CRADELProtocol

// MARK: - P0.2: session continuity (chat, run state, interruption classification)
//
// Fail-safe decoding (Android RunStateCodec parity): a malformed or missing file is
// "no record", never a crash and never a fabricated success. Restoring a snapshot must
// NEVER start execution — only the user can do that, and only through a fresh loop
// iteration (observe → policy first).

public struct PersistedChatItem: Codable, Equatable, Sendable {
    public let kind: String          // ChatItem.Kind raw
    public let text: String
    public let at: Date

    public init(kind: String, text: String, at: Date = Date()) {
        self.kind = kind
        self.text = text
        self.at = at
    }
}

/// One run row — the iOS analog of Android's PersistedRun.
public struct PersistedRun: Codable, Equatable, Sendable {
    /// RunStatus raw values (shared/contract spellings) for terminal states, plus the
    /// lifecycle states a row can be found in after relaunch.
    public enum State: String, Codable, Sendable {
        case running = "RUNNING"
        case awaitingInput = "AWAITING_INPUT"
        case interrupted = "INTERRUPTED"
        case done = "DONE"
        case failed = "FAILED"
        case stopped = "STOPPED"
        case timedOut = "TIMED_OUT"
        case unverified = "UNVERIFIED"
        case awaitingApproval = "AWAITING_APPROVAL"
    }

    public let sessionId: String      // audit runId association
    public let task: String
    public var state: State
    public var step: Int
    public var pendingQuestion: String?
    public var startedAt: Date
    public var updatedAt: Date
    public var endedAt: Date?
    public var interruptedAt: Date?

    public init(sessionId: String, task: String, state: State, step: Int = 0,
                pendingQuestion: String? = nil, startedAt: Date = Date(),
                updatedAt: Date = Date(), endedAt: Date? = nil,
                interruptedAt: Date? = nil) {
        self.sessionId = sessionId
        self.task = task
        self.state = state
        self.step = step
        self.pendingQuestion = pendingQuestion
        self.startedAt = startedAt
        self.updatedAt = updatedAt
        self.endedAt = endedAt
        self.interruptedAt = interruptedAt
    }

    public var isTerminal: Bool {
        switch state {
        case .done, .failed, .stopped, .timedOut, .unverified, .interrupted: return true
        case .running, .awaitingInput, .awaitingApproval: return false
        }
    }
}

public struct SessionSnapshot: Codable, Equatable, Sendable {
    public var chat: [PersistedChatItem]
    public var run: PersistedRun?

    public init(chat: [PersistedChatItem] = [], run: PersistedRun? = nil) {
        self.chat = chat
        self.run = run
    }
}

public enum SessionRestoration: Equatable, Sendable {
    /// Nothing to restore, or the stored run already finished.
    case none
    case restoredTerminal(PersistedRun)
    /// The user was waiting on a question — the answer resumes via a FRESH run.
    case resumable(PersistedRun)
    /// The app died mid-run (or mid-approval). Execution status is ambiguous:
    /// nothing is replayed; only a new run with a fresh observation may continue.
    case interrupted(PersistedRun)
}

public enum SessionRestorer {
    /// Pure classification of a loaded run row. Never returns "auto-resume".
    public static func classify(_ run: PersistedRun?, now: Date = Date()) -> SessionRestoration {
        guard let run else { return .none }
        switch run.state {
        case .awaitingInput:
            guard let q = run.pendingQuestion, !q.isEmpty else {
                return .interrupted(run)   // awaiting input without a question is corrupt → ambiguous
            }
            return .resumable(run)
        case .running, .awaitingApproval:
            // Ambiguous execution status → interrupted; a later run must re-observe
            // and re-evaluate policy before any action (fresh-loop guarantee).
            var r = run
            r.state = .interrupted
            r.interruptedAt = now
            r.updatedAt = now
            return .interrupted(r)
        default:
            return .restoredTerminal(run)
        }
    }

    /// Builds the task text for an explicit user answer. Guarantees (asserted by test):
    /// original task context, the Q&A pair, and a fresh-observation mandate — the new
    /// run's first act is observe + policy, so no pre-interruption action can replay.
    public static func resumeTask(original: String, question: String, answer: String) -> String {
        """
        \(original)

        HUMAN ANSWER (from an earlier session that asked you):
        Question: \(question)
        Answer: \(answer)

        This is a FRESH run: re-observe the current screen first and re-check what is
        still true before acting. Do not assume any earlier step was completed; do not
        repeat an action unless the current observation proves it is still needed.
        """
    }
}

/// JSON persistence for chat + one run row, under `<directory>/`.
public final class SessionStore: @unchecked Sendable {
    private let directory: URL
    private let lock = NSLock()
    private let chatURL: URL
    private let runURL: URL
    private let decoder = JSONDecoder()
    private let encoder = JSONEncoder()

    public init(directory: URL) {
        self.directory = directory
        self.chatURL = directory.appendingPathComponent("chat.json")
        self.runURL = directory.appendingPathComponent("run.json")
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    public static func defaultDirectory(root: URL) -> URL {
        root.appendingPathComponent("session", isDirectory: true)
    }

    /// Fail-safe load: malformed or absent files decode to empty, never throw.
    public func load() -> SessionSnapshot {
        lock.lock(); defer { lock.unlock() }
        var chat: [PersistedChatItem] = []
        if let data = FileManager.default.contents(atPath: chatURL.path),
           let decoded = try? decoder.decode(SessionSnapshot.self, from: data) {
            chat = decoded.chat
        } else if let data = FileManager.default.contents(atPath: chatURL.path),
                  let items = try? decoder.decode([PersistedChatItem].self, from: data) {
            chat = items   // tolerate the older single-array shape
        }
        var run: PersistedRun?
        if let data = FileManager.default.contents(atPath: runURL.path) {
            run = try? decoder.decode(PersistedRun.self, from: data)   // nil = no record
        }
        return SessionSnapshot(chat: chat, run: run)
    }

    public func saveChat(_ items: [PersistedChatItem]) throws {
        lock.lock(); defer { lock.unlock() }
        let data = try encoder.encode(items)
        try data.write(to: chatURL, options: .atomic)   // atomic: never a half-written file
    }

    public func saveRun(_ run: PersistedRun) throws {
        lock.lock(); defer { lock.unlock() }
        let data = try encoder.encode(run)
        try data.write(to: runURL, options: .atomic)
    }

    /// Chat cap so a long life cannot grow the file without bound (Android-style cap).
    public static let maxPersistedChatItems = 500
}
