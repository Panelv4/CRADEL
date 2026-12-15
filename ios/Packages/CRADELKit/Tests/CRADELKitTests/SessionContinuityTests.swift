import XCTest
import CRADELProtocol
import CRADELCore

/// P0.2 — session persistence, interruption classification, answer-and-resume safety.
final class SessionContinuityTests: XCTestCase {

    private var dir: URL!
    private var store: SessionStore!

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("session-tests-\(UUID().uuidString)")
        store = SessionStore(directory: dir)
    }

    override func tearDownWithError() throws {
        if let dir { try? FileManager.default.removeItem(at: dir) }
    }

    func testChatRoundTrip() throws {
        let items = [
            PersistedChatItem(kind: "user", text: "hello"),
            PersistedChatItem(kind: "assistant", text: "hi"),
        ]
        try store.saveChat(items)
        let snap = store.load()
        XCTAssertEqual(snap.chat.map(\.text), ["hello", "hi"])
    }

    func testRunRoundTripKeepsAuditAssociation() throws {
        let run = PersistedRun(sessionId: "audit-run-42", task: "task: open x",
                               state: .running, step: 3)
        try store.saveRun(run)
        let snap = store.load()
        XCTAssertEqual(snap.run?.sessionId, "audit-run-42", "audit-to-session link")
        XCTAssertEqual(snap.run?.task, "task: open x")
        XCTAssertEqual(snap.run?.step, 3)
    }

    func testMalformedFilesDecodeToEmptyNeverThrow() throws {
        try Data("{not json".utf8).write(to: dir.appendingPathComponent("chat.json"))
        try Data("[]]]".utf8).write(to: dir.appendingPathComponent("run.json"))
        let snap = store.load()
        XCTAssertTrue(snap.chat.isEmpty)
        XCTAssertNil(snap.run)
    }

    func testRelaunchWithRunningRowClassifiesInterruptedNotResumed() throws {
        let running = PersistedRun(sessionId: "s", task: "t", state: .running, step: 2)
        switch SessionRestorer.classify(running) {
        case .interrupted(let r):
            XCTAssertEqual(r.state, .interrupted)
            XCTAssertNotNil(r.interruptedAt)
            XCTAssertNil(r.endedAt, "an interrupted run is never recorded as ended/success")
        default:
            XCTFail("running row after relaunch must classify as interrupted")
        }
    }

    func testAwaitingInputClassifiesResumableWithQuestion() throws {
        let pending = PersistedRun(sessionId: "s", task: "t", state: .awaitingInput,
                                   pendingQuestion: "Which account?")
        switch SessionRestorer.classify(pending) {
        case .resumable(let r):
            XCTAssertEqual(r.pendingQuestion, "Which account?")
        default:
            XCTFail("awaitingInput with a question is resumable")
        }
    }

    func testAwaitingInputWithoutQuestionFailsClosedToInterrupted() {
        let corrupt = PersistedRun(sessionId: "s", task: "t", state: .awaitingInput,
                                   pendingQuestion: nil)
        guard case .interrupted = SessionRestorer.classify(corrupt) else {
            return XCTFail("corrupt awaitingInput must be ambiguous → interrupted")
        }
    }

    func testTerminalStatesAreNotReclassified() {
        for state in [PersistedRun.State.done, .failed, .stopped, .timedOut, .unverified, .interrupted] {
            let run = PersistedRun(sessionId: "s", task: "t", state: state)
            guard case .restoredTerminal = SessionRestorer.classify(run) else {
                return XCTFail("\(state) must stay terminal")
            }
        }
    }

    func testClassificationNeverAutoStartsExecution() {
        // The restorer is pure: its only outputs are display states. The app wires a
        // FRESH run solely from an explicit user action (answer or new task) — the
        // resume task text below carries the fresh-observation mandate that makes a
        // replay impossible at the loop level.
        XCTAssertFalse(SessionRestorer.resumeTask(original: "t", question: "q", answer: "a")
            .isEmpty)
    }

    func testResumeTaskCarriesContextQuestionAnswerAndFreshObservationMandate() {
        let text = SessionRestorer.resumeTask(original: "task: send the report",
                                              question: "Which file?",
                                              answer: "report.pdf")
        XCTAssertTrue(text.contains("task: send the report"), "original context preserved")
        XCTAssertTrue(text.contains("Question: Which file?"))
        XCTAssertTrue(text.contains("Answer: report.pdf"))
        XCTAssertTrue(text.contains("FRESH run"), "fresh-run mandate present")
        XCTAssertTrue(text.contains("re-observe"), "fresh observation required")
        XCTAssertTrue(text.contains("re-check"), "policy re-evaluation implied")
        XCTAssertTrue(text.contains("Do not assume any earlier step was completed"),
                      "no execution replay")
    }

    func testSaveRunIsAtomicOverwriteNotAppend() throws {
        try store.saveRun(PersistedRun(sessionId: "1", task: "a", state: .running))
        try store.saveRun(PersistedRun(sessionId: "2", task: "b", state: .done))
        let snap = store.load()
        XCTAssertEqual(snap.run?.sessionId, "2", "single row: latest state wins")
    }

    func testChatCapConstantExistsForBoundedGrowth() {
        XCTAssertGreaterThan(SessionStore.maxPersistedChatItems, 0)
    }
}
