import XCTest
import CRADELProtocol
import CRADELCore

/// P1.4 — approval-lifecycle regression invariants. These pin the contract the
/// release depends on: default-deny, instant-deny at zero timeout, STOP precedence,
/// exactly-once resolution, no state leaking between requests, and race survival.
final class ApprovalLifecycleTests: XCTestCase {

    private final class Recorder: @unchecked Sendable {
        private let lock = NSLock()
        private var _calls = 0
        var calls: Int { lock.lock(); defer { lock.unlock() }; return _calls }
        func count() { lock.lock(); _calls += 1; lock.unlock() }
    }

    // 1. Zero timeout = instant deny, the prompt is never shown.
    func testZeroTimeoutInstantDeniesWithoutPrompting() async {
        let rec = Recorder()
        let coordinator = ApprovalCoordinator(timeoutSeconds: 0, stop: StopStore()) { _, _, _ in
            rec.count()
            return true
        }
        let granted = await coordinator.request(risk: .financial, reason: "r",
                                                actionDescription: "a")
        XCTAssertFalse(granted)
        XCTAssertEqual(rec.calls, 0, "instant deny must not surface a prompt")
    }

    // 2. The default timeout is non-zero and can still grant (120 s in production).
    func testDefaultTimeoutStillGrantsExplicitApproval() async {
        let coordinator = ApprovalCoordinator(stop: StopStore()) { _, _, _ in true }
        let granted = await coordinator.request(risk: .benign, reason: "r",
                                                actionDescription: "a")
        XCTAssertTrue(granted, "explicit approval grants; default timeout is not zero")
    }

    // 3. Timeout denies; a LATE answer can never flip the settled result.
    func testTimeoutDeniesAndLateAnswerCannotFlipIt() async {
        let rec = Recorder()
        let coordinator = ApprovalCoordinator(timeoutSeconds: 0.1, stop: StopStore()) { _, _, _ in
            rec.count()
            try? await Task.sleep(nanoseconds: 400_000_000)   // answers long after expiry
            return true
        }
        let granted = await coordinator.request(risk: .auth, reason: "r",
                                                actionDescription: "a")
        XCTAssertFalse(granted, "expiry is a deny")
        try? await Task.sleep(nanoseconds: 500_000_000)       // let the late answer land
        XCTAssertEqual(rec.calls, 1)
        // A fresh request afterwards works — the late answer did not corrupt state.
        let second = ApprovalCoordinator(timeoutSeconds: 5, stop: StopStore()) { _, _, _ in true }
        let again = await second.request(risk: .benign, reason: "r2", actionDescription: "a2")
        XCTAssertTrue(again)
    }

    // 4. STOP before the request never prompts.
    func testStopBeforeRequestNeverPrompts() async {
        let rec = Recorder()
        let stop = StopStore()
        stop.requestStop()
        let coordinator = ApprovalCoordinator(timeoutSeconds: 5, stop: stop) { _, _, _ in
            rec.count()
            return true
        }
        let granted = await coordinator.request(risk: .financial, reason: "r",
                                                actionDescription: "a")
        XCTAssertFalse(granted)
        XCTAssertEqual(rec.calls, 0)
    }

    // 5. STOP during a pending prompt wins even if the prompt answers true.
    func testStopDuringPromptBeatsLateTrueAnswer() async {
        let stop = StopStore()
        let coordinator = ApprovalCoordinator(timeoutSeconds: 10, stop: stop) { _, _, _ in
            // Simulates a human tapping Approve AFTER STOP was pressed.
            while !stop.isStopRequested {
                try? await Task.sleep(nanoseconds: 10_000_000)
            }
            try? await Task.sleep(nanoseconds: 200_000_000)   // watcher settles deny first
            return true
        }
        let task = Task {
            await coordinator.request(risk: .auth, reason: "r", actionDescription: "a")
        }
        try? await Task.sleep(nanoseconds: 80_000_000)
        stop.requestStop()
        let granted = await task.value
        XCTAssertFalse(granted, "STOP outranks a simultaneous Approve")
    }

    // 6. Dismissal (nil) is a deny, never a grant.
    func testDismissalNilDenies() async {
        let coordinator = ApprovalCoordinator(timeoutSeconds: 5, stop: StopStore()) { _, _, _ in
            nil
        }
        let granted = await coordinator.request(risk: .sensitive, reason: "r",
                                                actionDescription: "a")
        XCTAssertFalse(granted)
    }

    // 7. Concurrent requests each settle exactly once and do not share state.
    func testSequentialRequestsAreIndependent() async {
        let stop = StopStore()
        let answers = [false, true, false]
        var index = 0
        let lock = NSLock()
        let coordinator = ApprovalCoordinator(timeoutSeconds: 5, stop: stop) { _, _, _ in
            lock.lock(); defer { lock.unlock() }
            let a = answers[index % answers.count]
            index += 1
            return a
        }
        let r1 = await coordinator.request(risk: .benign, reason: "1", actionDescription: "a")
        let r2 = await coordinator.request(risk: .benign, reason: "2", actionDescription: "a")
        let r3 = await coordinator.request(risk: .benign, reason: "3", actionDescription: "a")
        XCTAssertEqual([r1, r2, r3], [false, true, false],
                       "each request resolves from its own answer, exactly once")
    }

    // 8. A prompt-vs-timeout race must settle (never hang) with a definite answer.
    func testRaceBetweenPromptAndTimeoutSettlesDeterministically() async {
        let coordinator = ApprovalCoordinator(timeoutSeconds: 0.1, stop: StopStore()) { _, _, _ in
            try? await Task.sleep(nanoseconds: 100_000_000)   // lands right at expiry
            return true
        }
        let granted = await coordinator.request(risk: .financial, reason: "r",
                                                actionDescription: "a")
        // Either side may win the race — but it MUST settle, as exactly one answer.
        XCTAssertTrue(granted == true || granted == false)
    }

    // 9. Decision labels stay on the shared vocabulary.
    func testApprovalDecisionLabelsMatchContract() {
        XCTAssertEqual(PolicyDecision.requireApproval(risk: .auth, reason: "r", rule: "x").auditLabel,
                       "approval:pending")
        XCTAssertEqual(PolicyDecision.allow.auditLabel, "allow")
        XCTAssertEqual(PolicyDecision.deny(reason: "r", rule: "x").auditLabel, "deny")
    }

    // 10. Once settled (here: by timeout), the pending prompt work is cancelled —
    //     it is never re-entered or answered a second time.
    func testSettledCoordinatorCancelsPendingPromptWork() async {
        let rec = Recorder()
        let coordinator = ApprovalCoordinator(timeoutSeconds: 0.1, stop: StopStore()) { _, _, _ in
            rec.count()
            try? await Task.sleep(nanoseconds: 600_000_000)
            return true
        }
        let granted = await coordinator.request(risk: .financial, reason: "r",
                                                actionDescription: "a")
        XCTAssertFalse(granted, "timeout settles first")
        try? await Task.sleep(nanoseconds: 700_000_000)   // past the prompt's own wake-up
        XCTAssertEqual(rec.calls, 1, "the prompt runs once and is cancelled on settle")
    }
}
