import XCTest
import CRADELProtocol
import CRADELCore

/// P0.1 — durable audit persistence: append/reload, multi-session, sequence
/// continuity, interrupted records, redaction, storage failure, schema compatibility.
final class AuditPersistenceTests: XCTestCase {

    private var tempRoot: URL!

    override func setUpWithError() throws {
        tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("audit-tests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: tempRoot, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        if let tempRoot { try? FileManager.default.removeItem(at: tempRoot) }
    }

    private func dailyFile() -> URL {
        AuditFileDestination.dailyFile(root: tempRoot)
    }

    private func makeEvent(_ kind: AuditEventKind, step: Int,
                           payload: [String: String] = [:]) -> AuditEvent {
        AuditEvent(seq: 0, sessionID: "s1", step: step, kind: kind, payload: payload)
    }

    // MARK: append and reload

    func testAppendAndReloadRoundTrip() async throws {
        let log = AuditLog(sessionID: "run-A", fileURL: dailyFile())
        await log.append(makeEvent(.sessionStart, step: 0, payload: ["task": "t"]))
        await log.append(makeEvent(.observed, step: 1, payload: ["surface": "web:https://x.test"]))
        await log.append(makeEvent(.sessionEnd, step: 2, payload: ["status": "DONE"]))

        let (events, skipped) = AuditInspection.read(url: dailyFile())
        XCTAssertEqual(skipped, 0)
        XCTAssertEqual(events.count, 3)
        XCTAssertEqual(events.map(\.kind), [.sessionStart, .observed, .sessionEnd])
        XCTAssertEqual(events.map(\.seq), [1, 2, 3])
        XCTAssertEqual(events[1].payload["surface"], "web:https://x.test")
        XCTAssertEqual(events[2].payload["status"], "DONE")
        XCTAssertEqual(events[0].sessionID, "run-A")
    }

    // MARK: multiple sessions share a file without clobbering

    func testMultipleSessionsAppendWithoutOverwrite() async throws {
        let first = AuditLog(sessionID: "run-1", fileURL: dailyFile())
        await first.append(makeEvent(.sessionStart, step: 0))
        await first.append(makeEvent(.sessionEnd, step: 1))
        let second = AuditLog(sessionID: "run-2", fileURL: dailyFile())
        await second.append(makeEvent(.sessionStart, step: 0))

        let (events, skipped) = AuditInspection.read(url: dailyFile())
        XCTAssertEqual(skipped, 0)
        XCTAssertEqual(events.count, 3)
        let sessions = AuditInspection.sessions(in: events)
        XCTAssertEqual(sessions.count, 2)
        XCTAssertEqual(sessions[0].runId, "run-1")
        XCTAssertEqual(sessions[0].count, 2)
        XCTAssertEqual(sessions[1].runId, "run-2")
        XCTAssertEqual(sessions[1].count, 1)
        // Each session's own sequence is gap-free and starts at 1.
        for id in ["run-1", "run-2"] {
            let seqs = events.filter { $0.sessionID == id }.map(\.seq)
            XCTAssertEqual(seqs, Array(1...seqs.count), "gap in \(id)")
        }
    }

    // MARK: interrupted / malformed records are skipped and counted

    func testInterruptedAndMalformedLinesAreSkipped() async throws {
        let log = AuditLog(sessionID: "run-A", fileURL: dailyFile())
        await log.append(makeEvent(.sessionStart, step: 0))
        // Simulate a crash: a truncated line and foreign garbage appended after.
        var handle = try FileHandle(forWritingTo: dailyFile())
        try handle.seekToEnd()
        // Trailing newline matters: without it the next append would glue itself to
        // the garbage line, which is a different (also valid) failure mode to cover.
        try handle.write(contentsOf: Data("""
        {"seq":2,"kind":"obse
        not json at all

        """.utf8))
        try handle.close()
        await log.append(makeEvent(.sessionEnd, step: 1))

        let (events, skipped) = AuditInspection.read(url: dailyFile())
        XCTAssertEqual(events.map(\.kind), [.sessionStart, .sessionEnd])
        XCTAssertEqual(skipped, 2, "truncated line + garbage must both be counted")
    }

    // MARK: redaction

    func testRedactionOfSensitiveKeysAndValues() {
        let redacted = JSONLAuditCodec.redact([
            "apiKey": "sk-supersecret-value",
            "authorization": "Bearer abc",
            "detail": "tapped e1",
            "note": "header was Bearer eyJhbGciOi.secret",
            "thought": "open the sk-abcdefghijklmnop page",
        ])
        XCTAssertEqual(redacted["apiKey"], "[redacted]")
        XCTAssertEqual(redacted["authorization"], "[redacted]")
        XCTAssertEqual(redacted["detail"], "tapped e1", "ordinary values must survive")
        XCTAssertEqual(redacted["note"], "[redacted]")
        XCTAssertEqual(redacted["thought"], "[redacted]")
    }

    func testRedactionAppliesBeforeWrite() async throws {
        let log = AuditLog(sessionID: "run-A", fileURL: dailyFile())
        await log.append(makeEvent(.proposed, step: 1,
                                   payload: ["raw": "x", "apiKey": "sk-leak"]))
        let (events, _) = AuditInspection.read(url: dailyFile())
        XCTAssertEqual(events[0].payload["apiKey"], "[redacted]")
        let text = try String(contentsOf: dailyFile(), encoding: .utf8)
        XCTAssertFalse(text.contains("sk-leak"), "credential must never reach disk")
    }

    // MARK: storage failure is visible, never silent

    func testStorageFailureIsCountedAndExposed() async throws {
        // Parent path is a FILE, so directory creation must fail.
        let blockingFile = tempRoot.appendingPathComponent("blocker")
        try Data("x".utf8).write(to: blockingFile)
        let badURL = blockingFile.appendingPathComponent("audit").appendingPathComponent("audit-x.jsonl")

        let log = AuditLog(sessionID: "run-B", fileURL: badURL)
        await log.append(makeEvent(.sessionStart, step: 0))
        await log.append(makeEvent(.sessionEnd, step: 1))

        let diag = await log.diagnostics()
        XCTAssertGreaterThan(diag.writeFailures, 0, "failures must be counted")
        XCTAssertNotNil(diag.lastError)
        // In-memory truth is preserved even when disk fails.
        let snap = await log.snapshot()
        XCTAssertEqual(snap.count, 2)
        XCTAssertFalse(FileManager.default.fileExists(atPath: badURL.path))
    }

    // MARK: schema compatibility with the shared contract

    func testLineUsesSharedContractKeys() async throws {
        let log = AuditLog(sessionID: "run-A", fileURL: dailyFile())
        await log.append(makeEvent(.executed, step: 3,
                                   payload: ["detail": "tapped e1", "approval": "granted"]))
        let text = try String(contentsOf: dailyFile(), encoding: .utf8)
        let obj = try JSONSerialization.jsonObject(with: Data(text.trimmingCharacters(in: .newlines).utf8))
            as! [String: Any]
        // Shared names (Android Entry parity) + iOS profile keys.
        for key in ["timestamp", "runId", "step", "kind", "seq"] {
            XCTAssertNotNil(obj[key], "missing contract key \(key)")
        }
        XCTAssertEqual(obj["kind"] as? String, "executed")
        XCTAssertEqual(obj["runId"] as? String, "run-A")
        XCTAssertEqual(obj["step"] as? Int, 3)
        XCTAssertEqual(obj["detail"] as? String, "tapped e1", "payload keys are flat")
        XCTAssertNil(obj["payload"], "payload must be flat, not nested")
        let ts = obj["timestamp"] as! String
        XCTAssertNotNil(ISO8601DateFormatter().date(from: ts))
    }

    func testCodecRejectsNonEventJSON() {
        XCTAssertNil(JSONLAuditCodec.parse(line: #"{"foo":1}"#))
        XCTAssertNil(JSONLAuditCodec.parse(line: "hello"))
        XCTAssertNil(JSONLAuditCodec.parse(line: ""))
        XCTAssertNil(JSONLAuditCodec.parse(line: #"{"kind":"nope","seq":1,"runId":"x","step":0,"timestamp":"2026-12-08T00:00:00Z"}"#))
    }

    // MARK: inspection helpers

    func testReadAllMergesAndSorts() async throws {
        let log = AuditLog(sessionID: "run-A", fileURL: dailyFile())
        await log.append(makeEvent(.sessionStart, step: 0))
        let (all, skipped) = AuditInspection.readAll(root: tempRoot)
        XCTAssertEqual(all.count, 1)
        XCTAssertEqual(skipped, 0)
        XCTAssertEqual(AuditInspection.sessions(in: all).count, 1)
    }
}
