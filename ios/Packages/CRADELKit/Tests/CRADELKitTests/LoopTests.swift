import XCTest
import CRADELProtocol
import CRADELCore
import CRADELAdapter

/// Checkpoint 5: approval-state, STOP, verification, audit-integrity and
/// failure/recovery tests — the behavioral core of the prototype.
final class LoopTests: XCTestCase {

    // MARK: happy path: observe → propose → execute → verify → done

    func testHappyPathExecutesAndVerifies() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A"), makeObs(id: "B")])
        let backend = ScriptedBackend(texts: [
            #"{"thought":"go","action":"tap_node","params":{"node_id":"e0"}}"#,
            #"{"thought":"done","action":"done","params":{"summary":"all good"}}"#,
        ])
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()

        guard case .success(let summary) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(summary, "all good")
        XCTAssertEqual(surface.executed, [.tap(ref: "e0")])

        let events = await log.snapshot()
        let seq = events.map(\.kind)
        // Six-state honesty: observed → proposed → executed → verified, then sessionEnd.
        XCTAssertEqual(seq.first, .sessionStart)
        XCTAssertEqual(seq.last, .sessionEnd)
        let firstStep = Array(seq.prefix(6))
        XCTAssertEqual(firstStep, [.sessionStart, .observed, .proposed, .executed, .verified, .observed])
        XCTAssertFalse(seq.contains(.approved), "LOW-tier action needs no approval event")

        // Verified requires a real observation difference (A → B).
        let verified = events.first { $0.kind == .verified }
        XCTAssertEqual(verified?.payload["changed"], "true")
        XCTAssertEqual(verified?.payload["settled"], "true")

        // Stage contract on the step record.
        let step0 = loop.steps[0]
        XCTAssertTrue(step0.executed)
        XCTAssertEqual(step0.settled, true)
        XCTAssertEqual(step0.verified, true)
    }

    func testProposalNeverMarkedExecutedWhenDenied() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A")])
        let backend = ScriptedBackend(texts: [
            #"{"thought":"open","action":"open_url","params":{"url":"https://a.test"}}"#,
            #"{"thought":"stop","action":"done","params":{"summary":"gave up"}}"#,
        ])
        let approvals = SpyApprovals(results: [false])   // user says no
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend,
                                          approvals: approvals)
        let outcome = await loop.run()

        guard case .success = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(surface.executed, [], "denied action must never reach the adapter")
        let seq = await kinds(log)
        XCTAssertTrue(seq.contains(.proposed))
        XCTAssertTrue(seq.contains(.denied))
        XCTAssertFalse(seq.contains(.executed), "no executed event without execution")
        XCTAssertEqual(loop.steps[0].executed, false)
        XCTAssertEqual(loop.steps[0].approval, "denied")
        // The denial is fed back to the model so it stops retrying.
        XCTAssertTrue(backend.requests[1].user.contains("NOT APPROVED"))
    }

    func testApprovedActionEmitsApprovalThenExecution() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A"), makeObs(id: "B")])
        let backend = ScriptedBackend(texts: [
            #"{"thought":"open","action":"open_url","params":{"url":"https://a.test"}}"#,
            #"{"action":"done","params":{"summary":"opened"}}"#,
        ])
        let approvals = SpyApprovals(results: [true])
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend,
                                          approvals: approvals)
        _ = await loop.run()
        let seq = await kinds(log)
        guard let proposedIdx = seq.firstIndex(of: .proposed),
              let approvedIdx = seq.firstIndex(of: .approved),
              let executedIdx = seq.firstIndex(of: .executed) else {
            return XCTFail("missing events: \(seq)")
        }
        XCTAssertLessThan(proposedIdx, approvedIdx)
        XCTAssertLessThan(approvedIdx, executedIdx)
        XCTAssertEqual(approvals.calls.count, 1)
        XCTAssertEqual(approvals.calls[0].risk, .auth)
    }

    // MARK: STOP

    func testStopBeforeStartYieldsStoppedWithoutObserving() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A")])
        let backend = ScriptedBackend(texts: [#"{"action":"done","params":{"summary":"x"}}"#])
        let (loop, log, stop) = try makeLoop(surface: surface, backend: backend)
        stop.requestStop()
        let outcome = await loop.run()
        XCTAssertEqual(outcome, .stoppedByUser)
        XCTAssertEqual(surface.observeCount, 0)
        let seq = await kinds(log)
        // P0.6: the honored stop is now audited (at: loop-top) before sessionEnd —
        // a stop that never observes must still leave a record of WHERE it stopped.
        XCTAssertEqual(seq, [.sessionStart, .stopped, .sessionEnd])
    }

    func testStopDuringApprovalCancelsAndDenies() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A")])
        let backend = ScriptedBackend(texts: [
            #"{"action":"open_url","params":{"url":"https://a.test"}}"#,
            #"{"action":"done","params":{"summary":"x"}}"#,
        ])
        let stop = StopStore()
        let approvals = SpyApprovals(results: [true])
        approvals.onCall = { stop.requestStop() }
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend,
                                          approvals: approvals, stop: stop)
        let outcome = await loop.run()
        XCTAssertEqual(outcome, .stoppedByUser)
        XCTAssertEqual(surface.executed, [], "STOP cancels approvals before execution")
        let seq = await kinds(log)
        XCTAssertTrue(seq.contains(.stopped))
        XCTAssertFalse(seq.contains(.executed))
    }

    func testStopStoreSemantics() {
        let s = StopStore()
        XCTAssertFalse(s.isStopRequested)
        s.requestStop()
        XCTAssertTrue(s.isStopRequested)
        s.reset()
        XCTAssertFalse(s.isStopRequested)
    }

    // MARK: policy denial path

    func testScreenGateDenyEndsRunWithoutModelSeeingContent() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A", text: "", elements: [])])
        let backend = ScriptedBackend(texts: [#"{"action":"done","params":{"summary":"never"}}"#])
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()
        guard case .failed = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(backend.requests.count, 0, "model must never see a denied screen")
        let seq = await kinds(log)
        XCTAssertFalse(seq.contains(.proposed))
        XCTAssertEqual(loop.steps.count, 0)
    }

    func testActionFloorDenyContinuesWithoutExecution() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A", sensitive: true)])
        let backend = ScriptedBackend(texts: [
            #"{"action":"type_text","params":{"text":"secret","node_id":"e0"}}"#,
            #"{"action":"done","params":{"summary":"ok"}}"#,
        ])
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()
        guard case .success = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(surface.executed, [])
        let seq = await kinds(log)
        XCTAssertTrue(seq.contains(.denied))
        XCTAssertFalse(seq.contains(.executed))
        XCTAssertTrue(backend.requests[1].user.contains("BLOCKED by policy"))
    }

    // MARK: DEF-1 — mandatory approval can never be bypassed at loop level

    func testConfirmOffHighRiskProposalStillRequiresApproval() async throws {
        // Confirmations OFF + grounded HIGH proposal → the loop must still ask,
        // and a denial must keep the action away from the adapter (DEF-1).
        let buyObs = makeObs(elements: [UIElement(ref: "e0", role: "button", label: "Buy now")])
        let surface = FakeSurface(observations: [buyObs])
        let backend = ScriptedBackend(texts: [
            #"{\"thought\":\"buy\",\"action\":\"tap_node\",\"params\":{\"node_id\":\"e0\"}}"#,
            #"{\"thought\":\"stop\",\"action\":\"done\",\"params\":{\"summary\":\"gave up\"}}"#,
        ])
        let approvals = SpyApprovals(results: [false])
        let confirmOff = PolicyEngine(config: .init(capabilities: [.webSurface],
                                                    stepByStep: false,
                                                    confirmRiskyActions: false))
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend,
                                          policy: confirmOff, approvals: approvals)
        let outcome = await loop.run()

        guard case .success = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(approvals.calls.count, 1, "mandatory category must prompt exactly once")
        XCTAssertEqual(approvals.calls[0].risk, .financial)
        XCTAssertEqual(surface.executed, [], "denied mandatory action must never execute")
        let seq = await kinds(log)
        XCTAssertTrue(seq.contains(.approved) || seq.contains(.denied))
        XCTAssertFalse(seq.contains(.executed), "no execution without authorization")
    }

    func testDuplicateDeniedProposalNeverExecutes() async throws {
        // A denied proposal re-proposed verbatim must be denied again and must
        // never reach the adapter — duplicate attempts cannot smuggle execution.
        let surface = FakeSurface(observations: [makeObs(id: "A", sensitive: true)])
        let backend = ScriptedBackend(texts: [
            #"{\"action\":\"type_text\",\"params\":{\"text\":\"secret\",\"node_id\":\"e0\"}}"#,
            #"{\"action\":\"type_text\",\"params\":{\"text\":\"secret\",\"node_id\":\"e0\"}}"#,
            #"{\"action\":\"done\",\"params\":{\"summary\":\"done\"}}"#,
        ])
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()

        guard case .success = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(surface.executed, [], "duplicate denied proposals must never execute")
        let seq = await kinds(log)
        XCTAssertEqual(seq.filter { $0 == .denied }.count, 2, "each attempt denied on its own")
        XCTAssertFalse(seq.contains(.executed))
    }

    // MARK: failure & recovery

    func testParserRetriesWithDistinctCorrectionsThenSucceeds() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A"), makeObs(id: "B")])
        let backend = ScriptedBackend(texts: [
            "I think you should tap the button!",
            #"{"action":"tap_node","params":{"node_id":"e0"}}"#,
            #"{"action":"done","params":{"summary":"done"}}"#,
        ])
        let (loop, _, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()
        guard case .success = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(backend.requests.count, 3, "one retry for the malformed reply")
        XCTAssertTrue(backend.requests[1].user.contains("REJECTED"))
        XCTAssertTrue(backend.requests[1].user.contains("attempt 1 of 3"))
        XCTAssertEqual(loop.steps[0].attemptRetries, 1)
    }

    func testExhaustedRetriesFailHonestly() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A")])
        let backend = ScriptedBackend(texts: ["nonsense", "still nonsense", "nope"])
        let (loop, _, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()
        guard case .failed(let reason) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertTrue(reason.contains("valid action"))
        XCTAssertEqual(surface.executed, [])
    }

    func testModelHttpFailureIsHonestAndFatal() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A")])
        let backend = ScriptedBackend([.failure(LlmFailure.http(code: 404, detail: "model not found"))])
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()
        guard case .failed(let reason) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(reason, LlmFailure.http(code: 404, detail: "model not found").message)
        let seq = await kinds(log)
        XCTAssertTrue(seq.contains(.error))
        XCTAssertFalse(seq.contains(.executed))
    }

    func testUnchangedScreenAbortAfterStreak() async throws {
        // Same observation id every time → verification never sees a change.
        let surface = FakeSurface(observations: [makeObs(id: "SAME")])
        let backend = ScriptedBackend(texts: [
            #"{"action":"wait","params":{"ms":1}}"#,
        ])
        let cfg = LoopConfig(task: "t", maxSteps: 30, unchangedAbortStreak: 3, stepDelayMs: 0)
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend, config: cfg)
        let outcome = await loop.run()
        guard case .failed(let reason) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertTrue(reason.contains("has not changed"))
        let seq = await kinds(log)
        let verifiedCount = seq.filter { $0 == .verified }.count
        XCTAssertEqual(verifiedCount, 3, "abort right after the streak limit")
        XCTAssertEqual(seq.last, .sessionEnd)
    }

    func testAskUserIsWaitingNotFailure() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A")])
        let backend = ScriptedBackend(texts: [
            #"{"action":"ask_user","params":{"question":"Which account?"}}"#,
        ])
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()
        guard case .needsInput(let q) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(q, "Which account?")
        XCTAssertEqual(loop.steps[0].executed, false)
        let events = await log.snapshot()
        let end = events.last { $0.kind == .sessionEnd }
        XCTAssertTrue(end?.payload["status"] == "AWAITING_INPUT",
                      "contract: needsInput → AWAITING_INPUT, never FAILED")
    }

    func testStepLimitAbort() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A"), makeObs(id: "B"),
                                                 makeObs(id: "C"), makeObs(id: "D")])
        // Every reply waits; screen always changes → guard/unchanged never fire.
        let backend = ScriptedBackend(texts: [#"{"action":"wait","params":{"ms":1}}"#])
        let cfg = LoopConfig(task: "t", maxSteps: 3, stepDelayMs: 0)
        let (loop, _, _) = try makeLoop(surface: surface, backend: backend, config: cfg)
        let outcome = await loop.run()
        guard case .aborted(let reason) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertTrue(reason.contains("step limit"))
        XCTAssertEqual(loop.steps.count, 3)
    }

    func testObserveFailureIsHonest() async throws {
        struct Boom: Error {}
        let surface = FakeSurface(observations: [makeObs(id: "A")])
        surface.observeError = Boom()
        let backend = ScriptedBackend(texts: [#"{"action":"done","params":{"summary":"x"}}"#])
        let (loop, _, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()
        guard case .failed(let reason) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertTrue(reason.contains("Could not read the surface"))
        XCTAssertEqual(backend.requests.count, 0)
    }

    // MARK: audit integrity (six states)

    func testAuditSequenceInvariants() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A"), makeObs(id: "B")])
        let backend = ScriptedBackend(texts: [
            #"{"action":"open_url","params":{"url":"https://a.test"}}"#,
            #"{"action":"done","params":{"summary":"s"}}"#,
        ])
        let approvals = SpyApprovals(results: [true])
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend,
                                          approvals: approvals)
        _ = await loop.run()

        let events = await log.snapshot()
        // Gap-free per-session sequence.
        for (i, e) in events.enumerated() {
            XCTAssertEqual(e.seq, i + 1)
            XCTAssertEqual(e.sessionID, "test-session")
        }
        let kindsOnly = events.map(\.kind)
        guard let executedIdx = kindsOnly.firstIndex(of: .executed) else { return XCTFail("\(kindsOnly)") }
        guard let approvedIdx = kindsOnly[..<executedIdx].lastIndex(of: .approved) else {
            return XCTFail("executed without approved: \(kindsOnly)")
        }
        guard let proposedIdx = kindsOnly[..<approvedIdx].lastIndex(of: .proposed) else {
            return XCTFail("approved without proposed")
        }
        XCTAssertLessThan(kindsOnly.firstIndex(of: .observed)!, proposedIdx)
        // verified follows executed and reports observation evidence.
        XCTAssertLessThan(executedIdx, kindsOnly.firstIndex(of: .verified)!)
        let executedEvent = events[executedIdx]
        XCTAssertEqual(executedEvent.payload["approval"], "granted")
    }

    func testSessionEndCarriesOutcomeAndStatus() async throws {
        let surface = FakeSurface(observations: [makeObs(id: "A")])
        let backend = ScriptedBackend(texts: [#"{"action":"fail","params":{"reason":"blocked"}}"#])
        let (loop, log, _) = try makeLoop(surface: surface, backend: backend)
        let outcome = await loop.run()
        XCTAssertEqual(outcome, .failed(reason: "blocked"))
        let events = await log.snapshot()
        let end = events.last { $0.kind == .sessionEnd }
        XCTAssertEqual(end?.payload["status"], "FAILED")
        XCTAssertEqual(end?.payload["steps"], "1")
    }

    func testStatusTaxonomyMatchesContract() {
        XCTAssertEqual(statusForOutcome(.success(summary: "x"), lastStepVerified: true), .done)
        XCTAssertEqual(statusForOutcome(.success(summary: "x"), lastStepVerified: false), .unverified)
        XCTAssertEqual(statusForOutcome(.failed(reason: "r"), lastStepVerified: nil), .failed)
        XCTAssertEqual(statusForOutcome(.needsInput(question: "q"), lastStepVerified: nil), .awaitingInput)
        XCTAssertEqual(statusForOutcome(.stoppedByUser, lastStepVerified: nil), .stopped)
        XCTAssertEqual(statusForOutcome(.timedOut(reason: "t"), lastStepVerified: nil), .timedOut)
    }
}
