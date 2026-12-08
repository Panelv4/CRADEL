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

    /// Resumes the caller exactly once — timeout, dismissal, STOP and a late user
    /// answer all funnel through here, so double-resume is impossible.
    final class ResumeOnce: @unchecked Sendable {
        private let lock = NSLock()
        private var continuation: CheckedContinuation<Bool, Never>?
        private var settledFlag = false
        var onSettle: (() -> Void)?

        var settled: Bool {
            lock.lock(); defer { lock.unlock() }
            return settledFlag
        }

        func attach(_ c: CheckedContinuation<Bool, Never>) {
            lock.lock(); continuation = c; lock.unlock()
        }

        func finish(_ value: Bool) {
            lock.lock()
            if settledFlag { lock.unlock(); return }
            settledFlag = true
            let c = continuation
            let hook = onSettle
            lock.unlock()
            c?.resume(returning: value)
            hook?()
        }
    }

    public func request(risk: RiskClass, reason: String, actionDescription: String) async -> Bool {
        if stop.isStopRequested { return false }        // STOP cancels approvals
        if timeoutSeconds == 0 { return false }         // tests: instant default-deny

        let prompt = self.prompt
        let stop = self.stop
        let timeout = self.timeoutSeconds
        let box = ResumeOnce()

        return await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
            box.attach(continuation)
            let work = Task {
                let answer = await prompt(risk, reason, actionDescription)
                box.finish(answer ?? false)             // nil = dismissed → deny
            }
            let timer = Task {
                try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000))
                box.finish(false)                       // timeout → default-deny
            }
            let watcher = Task {
                while !stop.isStopRequested && !box.settled {
                    try? await Task.sleep(nanoseconds: 50_000_000)
                }
                if stop.isStopRequested { box.finish(false) }
            }
            box.onSettle = {
                work.cancel(); timer.cancel(); watcher.cancel()
            }
        }
    }
}

// MARK: - AuditLog

/// Append-only audit sink. Every event is sequenced per session; production passes a
/// file URL so events also reach `Documents/audit/audit-yyyy-MM-dd.jsonl` (Android
/// naming parity). The in-memory array remains the immediate source of truth for the
/// UI; disk writes are best-effort but their failures are COUNTED AND EXPOSED — the
/// app must never pretend events were saved when they were not.
public actor AuditLog: AuditSink {
    public private(set) var events: [AuditEvent] = []
    private let sessionID: String
    private let fileURL: URL?
    private var seq = 0
    private var writeFailures = 0
    private var lastWriteError: String?

    public init(sessionID: String, fileURL: URL? = nil) {
        self.sessionID = sessionID
        self.fileURL = fileURL
        if let fileURL {
            // Prepare the directory eagerly so a bad location is visible immediately.
            let dir = fileURL.deletingLastPathComponent()
            do {
                try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            } catch {
                writeFailures += 1
                lastWriteError = AuditStoreError.cannotPrepare(
                    "cannot create \(dir.path): \(error.localizedDescription)").description
            }
        }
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
        writeLine(JSONLAuditCodec.line(for: e), to: fileURL)
    }

    private func writeLine(_ line: String, to url: URL) {
        let data = Data((line + "\n").utf8)
        do {
            if !FileManager.default.fileExists(atPath: url.path) {
                guard FileManager.default.createFile(atPath: url.path, contents: data) else {
                    throw AuditStoreError.cannotWrite("createFile returned false")
                }
            } else {
                let handle = try FileHandle(forWritingTo: url)
                defer { try? handle.close() }
                try handle.seekToEnd()
                try handle.write(contentsOf: data)
            }
        } catch {
            writeFailures += 1
            lastWriteError = AuditStoreError.cannotWrite(error.localizedDescription).description
        }
    }

    public func snapshot() -> [AuditEvent] { events }

    /// Persistence health for the Settings screen: a non-zero count means the audit
    /// trail is incomplete and the user is told so.
    public func diagnostics() -> (events: Int, writeFailures: Int, lastError: String?) {
        (events.count, writeFailures, lastWriteError)
    }

    public static func encode(_ e: AuditEvent) -> String {
        JSONLAuditCodec.line(for: e)
    }
}
