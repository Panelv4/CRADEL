import XCTest
import CRADELProtocol
import CRADELCore

/// P0.6 — STOP cancels the real request; five STOP timings; cancellation is never
/// reported as a network failure; audit records where the stop landed.
final class StopTimingTests: XCTestCase {

    /// Backend that blocks inside the model call until its Task is cancelled —
    /// stands in for an in-flight URLSession request.
    final class BlockingBackend: ModelBackend, @unchecked Sendable {
        private let lock = NSLock()
        private(set) var calls = 0
        func complete(system: String, user: String,
                      temperature: Double, maxTokens: Int) async throws -> ModelReply {
            lock.lock(); calls += 1; lock.unlock()
            try await Task.sleep(nanoseconds: 60_000_000_000)   // throws on cancel
            return ModelReply(text: "{}", finishReason: "stop")
        }
    }

    /// Backend that requests STOP itself just before returning a proposal — a stop
    /// arriving between the model response and execution.
    final class StopThenProposeBackend: ModelBackend, @unchecked Sendable {
        let stop: StopStore
        init(stop: StopStore) { self.stop = stop }
        func complete(system: String, user: String,
                      temperature: Double, maxTokens: Int) async throws -> ModelReply {
            await stop.requestStop()
            return ModelReply(text: #"{"thought":"t","action":"tap","params":{"node_id":"e0"}}"#,
                              finishReason: "stop")
        }
    }

    /// makeLoop() takes the concrete ScriptedBackend; these timings need other
    /// backend doubles, so build the loop directly with the same defaults.
    private func makeDirectLoop(surface: FakeSurface, backend: ModelBackend,
                                policy: PolicyEngine? = nil,
                                approvals: ApprovalAuthorizing? = nil,
                                stop: StopStore? = nil)
        -> (AgentLoop, AuditLog, StopStore) {
        let s = stop ?? StopStore()
        let a = AuditLog(sessionID: "stop-timing-tests")
        let loop = AgentLoop(surface: surface, backend: backend,
                             policy: policy ?? PolicyEngine(config: .init(capabilities: [.webSurface])),
                             approvals: approvals ?? SpyApprovals(results: [true]),
                             stop: s, audit: a, capabilities: [.webSurface],
                             config: LoopConfig(task: "stop timing", maxSteps: 10, stepDelayMs: 0))
        return (loop, a, s)
    }

    // MARK: timing 1 — STOP before the model is ever called

    func testStopBeforeModelCallNeverReachesBackend() async throws {
        let surface = FakeSurface(observations: [makeObs()])
        let backend = ScriptedBackend(texts: ["never used"])
        let (loop, audit, stop) = try makeLoop(surface: surface, backend: backend)
        await stop.requestStop()
        let outcome = await loop.run()
        XCTAssertEqual(outcome, .stoppedByUser)
        XCTAssertTrue(backend.requests.isEmpty, "STOP before the model must not call it")
        let k = await kinds(audit)
        XCTAssertTrue(k.contains(.stopped), "audit records the stop")
        XCTAssertFalse(k.contains(.executed))
    }

    // MARK: timing 2 — STOP while the model request is in flight

    func testCancelDuringModelCallStopsWithoutNetworkFailure() async throws {
        let surface = FakeSurface(observations: [makeObs()])
        let backend = BlockingBackend()
        let (loop, audit, _) = makeDirectLoop(surface: surface, backend: backend)
        let task = Task { await loop.run() }
        try await Task.sleep(nanoseconds: 150_000_000)   // let it enter backend.complete
        task.cancel()                                    // cooperative cancel, no stop flag
        let outcome = await task.value
        XCTAssertEqual(outcome, .stoppedByUser,
                       "cancellation must surface as a user stop, never .failed/.unreachable")
        let k = await kinds(audit)
        XCTAssertTrue(k.contains(.stopped))
        XCTAssertFalse(k.contains(.failed), "no network-failure audit for a cancelled request")
        XCTAssertFalse(k.contains(.executed))
    }

    // MARK: timing 3 — STOP between model response and execution

    func testStopAfterProposalNeverExecutes() async throws {
        let surface = FakeSurface(observations: [makeObs()])
        let stopStore = StopStore()
        let backend = StopThenProposeBackend(stop: stopStore)
        let (loop, audit, _) = makeDirectLoop(surface: surface, backend: backend,
                                              stop: stopStore)
        let outcome = await loop.run()
        XCTAssertEqual(outcome, .stoppedByUser)
        XCTAssertTrue(surface.executed.isEmpty,
                      "a proposal that raced STOP must never execute")
        let k = await kinds(audit)
        XCTAssertTrue(k.contains(.proposed), "the proposal is still audited")
        XCTAssertTrue(k.contains(.stopped))
        XCTAssertFalse(k.contains(.executed))
    }

    // MARK: timing 4 — STOP between execution and verification

    func testStopAfterExecuteSkipsVerificationButKeepsAudit() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A"), makeObs(id: "B")])
        let backend = ScriptedBackend(texts: [
            #"{"thought":"t","action":"tap","params":{"node_id":"e0"}}"#,
        ])
        let (loop, audit, stop) = try makeLoop(surface: surface, backend: backend)
        let landed = DispatchSemaphore(value: 0)
        surface.executeHandler = { _ in
            // Deterministic ordering: STOP lands while execute is still running.
            Task { await stop.requestStop(); landed.signal() }
            landed.wait()
            return .executed(detail: "tapped", changed: nil)
        }
        let outcome = await loop.run()
        XCTAssertEqual(outcome, .stoppedByUser)
        let k = await kinds(audit)
        XCTAssertTrue(k.contains(.executed), "the real execution stays on the record")
        XCTAssertTrue(k.contains(.stopped))
        XCTAssertFalse(k.contains(.verified),
                       "verification never ran after STOP — no invented confirmation")
    }

    // MARK: timing 5 — STOP while waiting on an approval sheet

    func testStopDuringApprovalDeniesThenStops() async throws {
        let surface = FakeSurface(observations: [makeObs()])
        // tap on a surface with approval required via step-by-step policy.
        let policy = PolicyEngine(config: .init(capabilities: [.webSurface],
                                                stepByStep: true))
        let backend = ScriptedBackend(texts: [
            #"{"thought":"t","action":"tap","params":{"node_id":"e0"}}"#,
        ])
        let stopStore = StopStore()
        // Approver that only resolves when STOP fires (mirrors the app sheet+STOP path).
        let slowApprover = SlowApprover(stop: stopStore)
        let (loop, audit, _) = try makeLoop(surface: surface, backend: backend,
                                            policy: policy, approvals: slowApprover,
                                            stop: stopStore)
        let task = Task { await loop.run() }
        try await Task.sleep(nanoseconds: 150_000_000)
        await stopStore.requestStop()
        let outcome = await task.value
        XCTAssertEqual(outcome, .stoppedByUser)
        let k = await kinds(audit)
        XCTAssertTrue(k.contains(.stopped))
        XCTAssertTrue(surface.executed.isEmpty, "denied-by-STOP approval never executes")
    }
}

/// Approval that hangs until STOP (like a sheet the user never taps) — the stop
/// path must deny and stop, not time out into a different outcome.
final class SlowApprover: ApprovalAuthorizing, @unchecked Sendable {
    private let stop: StopStore
    init(stop: StopStore) { self.stop = stop }
    func request(risk: RiskClass, reason: String, actionDescription: String) async -> Bool {
        while true {
            if await stop.isStopRequested { return false }
            try? await Task.sleep(nanoseconds: 20_000_000)
        }
    }
}
