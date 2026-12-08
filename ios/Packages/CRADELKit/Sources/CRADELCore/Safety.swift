import Foundation
import CRADELProtocol

// MARK: - StopSwitch (concrete)

/// The kill switch. Same semantics as Android StopStore: synchronous read on the hot
/// path, checked before AND after execution, cancels pending approvals.
public final class StopStore: StopSwitch, @unchecked Sendable {
    private let lock = NSLock()
    private var stopped = false

    public init() {}

    public var isStopRequested: Bool {
        lock.lock(); defer { lock.unlock() }
        return stopped
    }

    public func requestStop() {
        lock.lock(); stopped = true; lock.unlock()
    }

    public func reset() {
        lock.lock(); stopped = false; lock.unlock()
    }
}

// MARK: - ApprovalCoordinator

/// Explicit user approval with three hard rules:
///  1. default-DENY — timeout, dismissal, cancellation, or STOP all yield `false`;
///  2. the prompt is injected (UI provides it), so the core stays UIKit-free;
///  3. the timeout clock is injectable for tests.
public final class ApprovalCoordinator: ApprovalAuthorizing, @unchecked Sendable {

    public typealias Prompt = @Sendable (RiskClass, String, String) async -> Bool?

    private let prompt: Prompt
    private let timeoutSeconds: TimeInterval
    private let stop: StopSwitch

    public init(timeoutSeconds: TimeInterval = 120,
                stop: StopSwitch,
                prompt: @escaping Prompt) {
        self.timeoutSeconds = max(0, timeoutSeconds)
        self.stop = stop
        self.prompt = prompt
    }

    public func request(risk: RiskClass, reason: String, actionDescription: String) async -> Bool {
        if stop.isStopRequested { return false }        // STOP cancels approvals
        if timeoutSeconds == 0 { return false }         // tests: instant default-deny

        let prompt = self.prompt
        let risk = risk, reason = reason, actionDescription = actionDescription
        let stop = self.stop
        let timeout = self.timeoutSeconds

        return await withTaskGroup(of: Bool?.self) { group in
            group.addTask { await prompt(risk, reason, actionDescription) }   // nil = dismissed
            group.addTask {
                try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000))
                return nil                                                   // timeout → deny
            }
            group.addTask {
                while !stop.isStopRequested {
                    try? await Task.sleep(nanoseconds: 50_000_000)           // 50 ms poll
                }
                return nil                                                   // STOP → deny
            }
            var answer = false
            for await value in group {
                if let value { answer = value }
                group.cancelAll()
                break
            }
            return answer
        }
    }
}

// MARK: - AuditLog

/// Append-only audit. Every event is sequenced per session; the file sink mirrors the
/// Android JSONL posture (one JSON object per line, no console logging of payloads).
public actor AuditLog: AuditSink {
    public private(set) var events: [AuditEvent] = []
    private let sessionID: String
    private let fileURL: URL?
    private var seq = 0

    public init(sessionID: String, fileURL: URL? = nil) {
        self.sessionID = sessionID
        self.fileURL = fileURL
    }

    public func append(_ event: AuditEvent) async {
        var e = event
        if e.sessionID.isEmpty || e.seq == 0 {
            seq += 1
            e = AuditEvent(seq: seq, at: event.at, sessionID: sessionID,
                           step: event.step, kind: event.kind, payload: event.payload)
        }
        events.append(e)
        guard let fileURL else { return }
        let line = Self.encode(e) + "\n"
        if let data = line.data(using: .utf8) {
            if !FileManager.default.fileExists(atPath: fileURL.path) {
                FileManager.default.createFile(atPath: fileURL.path, contents: data)
            } else if let handle = try? FileHandle(forWritingTo: fileURL) {
                defer { try? handle.close() }
                _ = try? handle.seekToEnd()
                try? handle.write(contentsOf: data)
            }
        }
    }

    public func snapshot() -> [AuditEvent] { events }

    public static func encode(_ e: AuditEvent) -> String {
        let formatter = ISO8601DateFormatter()
        var obj: [String: Any] = [
            "seq": e.seq,
            "timestamp": formatter.string(from: e.at),
            "runId": e.sessionID,
            "step": e.step,
            "kind": e.kind.rawValue,
        ]
        for (k, v) in e.payload { obj[k] = v }
        let data = (try? JSONSerialization.data(withJSONObject: obj, options: [.sortedKeys])) ?? Data()
        return String(data: data, encoding: .utf8) ?? "{}"
    }
}
