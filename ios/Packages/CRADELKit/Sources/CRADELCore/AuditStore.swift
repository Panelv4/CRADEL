import Foundation
import CRADELProtocol

// MARK: - P0.1: durable, append-only JSONL audit storage
//
// Storage contract (shared/contract/audit-schema.json → iosProfile):
//   one JSON object per line, keys: seq, timestamp, runId, step, kind, <payload…flat>.
//   Append-only: files are never truncated; each day gets its own file so a relaunch
//   can never overwrite a previous session. Readers are tolerant: a line interrupted
//   by a crash is skipped and counted, never fabricated.

public enum AuditStoreError: Error, Equatable, Sendable {
    case cannotPrepare(String)
    case cannotWrite(String)

    public var description: String {
        switch self {
        case .cannotPrepare(let d): return "audit storage unavailable: \(d)"
        case .cannotWrite(let d): return "audit write failed: \(d)"
        }
    }
}

public enum AuditFileDestination {
    /// `<root>/audit/audit-yyyy-MM-dd.jsonl` (Android file-name parity).
    public static func dailyFile(root: URL, date: Date = Date()) -> URL {
        let day = ISO8601DateFormatter().string(from: date).prefix(10)
        return root
            .appendingPathComponent("audit", isDirectory: true)
            .appendingPathComponent("audit-\(day).jsonl")
    }

    /// Creates the directory if needed; throws when the location is unusable so the
    /// caller can surface the failure instead of silently running without persistence.
    public static func prepare(root: URL) throws -> URL {
        let dir = root.appendingPathComponent("audit", isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        } catch {
            throw AuditStoreError.cannotPrepare("cannot create \(dir.path): \(error.localizedDescription)")
        }
        return dir
    }
}

public enum JSONLAuditCodec {

    private static let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    private static let sensitiveKeyPattern = try! NSRegularExpression(
        pattern: "(?i)(api[_-]?key|authorization|access[_-]?token|refresh[_-]?token|password|passwd|secret|credential|cookie|session[_-]?id)"
    )
    private static let bearerPattern = try! NSRegularExpression(
        pattern: "(?i)bearer\\s+[A-Za-z0-9._~+/=-]+"
    )
    private static let openaiKeyPattern = try! NSRegularExpression(
        pattern: "sk-[A-Za-z0-9_-]{8,}"
    )

    /// Redaction is applied to EVERY event before it reaches disk. Rules (deterministic,
    /// unit-tested): sensitive key names → "[redacted]"; values carrying a Bearer token
    /// or an sk- style key → "[redacted]". Credentials never live in payload values we
    /// generate, but this is the last line of defense for forwarded strings.
    public static func redact(_ payload: [String: String]) -> [String: String] {
        var out: [String: String] = [:]
        for (key, value) in payload {
            if matches(sensitiveKeyPattern, key) {
                out[key] = "[redacted]"
            } else if matches(bearerPattern, value) || matches(openaiKeyPattern, value) {
                out[key] = "[redacted]"
            } else {
                out[key] = value
            }
        }
        return out
    }

    private static func matches(_ re: NSRegularExpression, _ s: String) -> Bool {
        re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) != nil
    }

    /// Flat JSON object: shared contract keys (timestamp/runId/step) + kind + payload.
    public static func line(for event: AuditEvent) -> String {
        var obj: [String: Any] = [
            "seq": event.seq,
            "timestamp": isoFormatter.string(from: event.at),
            "runId": event.sessionID,
            "step": event.step,
            "kind": event.kind.rawValue,
        ]
        for (k, v) in redact(event.payload) { obj[k] = v }
        let data = (try? JSONSerialization.data(withJSONObject: obj, options: [.sortedKeys])) ?? Data("{}".utf8)
        return String(data: data, encoding: .utf8) ?? "{}"
    }

    /// Tolerant parse: returns nil for anything that is not a well-formed event line
    /// (crash-truncated tail, foreign content, half-written record).
    public static func parse(line: String) -> AuditEvent? {
        let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty,
              let data = trimmed.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let kindRaw = obj["kind"] as? String,
              let kind = AuditEventKind(rawValue: kindRaw),
              let seq = intValue(obj["seq"]),
              let runId = obj["runId"] as? String,
              let step = intValue(obj["step"]),
              let ts = obj["timestamp"] as? String,
              let at = isoFormatter.date(from: ts)
        else { return nil }
        var payload: [String: String] = [:]
        for (k, v) in obj {
            if ["seq", "timestamp", "runId", "step", "kind"].contains(k) { continue }
            payload[k] = String(describing: v)
        }
        return AuditEvent(seq: seq, at: at, sessionID: runId, step: step,
                          kind: kind, payload: payload)
    }

    private static func intValue(_ any: Any?) -> Int? {
        if let i = any as? Int { return i }
        if let d = any as? Double { return Int(d) }
        if let s = any as? String { return Int(s) }
        return nil
    }
}

public enum AuditInspection {
    /// Reads a JSONL file, skipping malformed/interrupted lines. `skipped` makes a
    /// damaged tail visible instead of silently ignored.
    public static func read(url: URL) -> (events: [AuditEvent], skipped: Int) {
        guard let data = FileManager.default.contents(atPath: url.path),
              let text = String(data: data, encoding: .utf8) else {
            return ([], 0)
        }
        var events: [AuditEvent] = []
        var skipped = 0
        for raw in text.split(separator: "\n", omittingEmptySubsequences: true) {
            if let e = JSONLAuditCodec.parse(line: String(raw)) { events.append(e) }
            else { skipped += 1 }
        }
        return (events, skipped)
    }

    /// Reads every `audit-*.jsonl` under a root, newest first — session restoration
    /// and audit inspection entry points.
    public static func readAll(root: URL) -> (events: [AuditEvent], skipped: Int) {
        let dir = root.appendingPathComponent("audit", isDirectory: true)
        guard let files = try? FileManager.default.contentsOfDirectory(
            at: dir, includingPropertiesForKeys: nil) else { return ([], 0) }
        var all: [AuditEvent] = []
        var skipped = 0
        for f in files where f.lastPathComponent.hasPrefix("audit-") && f.pathExtension == "jsonl" {
            let r = read(url: f)
            all.append(contentsOf: r.events)
            skipped += r.skipped
        }
        let sorted = all.sorted { ($0.at, $0.seq) < ($1.at, $1.seq) }
        return (sorted, skipped)
    }

    /// Distinct sessions in the events, oldest first, with counts — used by the app to
    /// show "session N (id) — M events".
    public static func sessions(in events: [AuditEvent]) -> [(runId: String, count: Int, first: Date, last: Date)] {
        var order: [String] = []
        var grouped: [String: [AuditEvent]] = [:]
        for e in events {
            if grouped[e.sessionID] == nil { order.append(e.sessionID) }
            grouped[e.sessionID, default: []].append(e)
        }
        return order.compactMap { id in
            guard let list = grouped[id], let first = list.first, let last = list.last else { return nil }
            return (id, list.count, first.at, last.at)
        }
    }
}
