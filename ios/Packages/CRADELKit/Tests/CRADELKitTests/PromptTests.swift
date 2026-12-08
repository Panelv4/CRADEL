import XCTest
import CRADELProtocol
import CRADELCore

final class PromptTests: XCTestCase {
    let builder = PromptBuilder()

    func testSystemContainsContractDelimitersAndRules() {
        let s = builder.systemPrompt(capabilities: [.webSurface])
        XCTAssertTrue(s.contains("exactly ONE JSON object"))
        XCTAssertTrue(s.contains("CURRENT SCREEN"))
        XCTAssertTrue(s.contains("ask_user"))
        XCTAssertFalse(s.contains("open_url"), "capability-gated action hidden when absent")
    }

    func testCapabilityGatedActionsAppear() {
        let s = builder.systemPrompt(capabilities: [.webSurface, .openURL, .runShortcut])
        XCTAssertTrue(s.contains("open_url"))
        XCTAssertTrue(s.contains("run_shortcut"))
    }

    func testUserPromptWrapsScreenInContractDelimiters() {
        let u = builder.userPrompt(task: "tap Go", observation: makeObs(),
                                   history: [], lastError: nil,
                                   stepIndex: 0, maxSteps: 30, unchangedStreak: 0)
        XCTAssertTrue(u.contains(PromptBuilder.screenOpen))
        XCTAssertTrue(u.contains(PromptBuilder.screenClose))
        XCTAssertTrue(u.contains("TASK\ntap Go"))
        XCTAssertTrue(u.contains("STEP 1 of 30"))
        XCTAssertTrue(u.contains("e0 [button] \"Go\""))
    }

    func testHistoryLineFormatMatchesContract() {
        let line = PromptBuilder.historyLine(index: 1, action: "tap_node {\"e1\"}",
                                             result: "tapped e1", changed: true)
        XCTAssertEqual(line, #"1. tap_node {"e1"} -> tapped e1 [changed]"#)
        let noChange = PromptBuilder.historyLine(index: 2, action: "wait 800ms",
                                                 result: "waited", changed: false)
        XCTAssertEqual(noChange, "2. wait 800ms -> waited [NO CHANGE]")
    }

    func testSummaryLineFormatMatchesContract() {
        let s = PromptBuilder.summaryLine(actionCounts: [("tap_node", 3), ("wait", 1)],
                                          stepCount: 12, unchanged: 2)
        XCTAssertEqual(s, "Earlier: 12 steps (tap_node x3, wait x1); 2 produced no visible change.")
    }

    func testCorrectionsDifferPerAttemptAndKind() {
        let a1 = PromptBuilder.correction(kind: .malformed, message: "bad json", attempt: 1, max: 3)
        let a2 = PromptBuilder.correction(kind: .malformed, message: "bad json", attempt: 2, max: 3)
        XCTAssertNotEqual(a1, a2)
        XCTAssertTrue(a1.contains("attempt 1 of 3"))
        let truncated = PromptBuilder.correction(kind: .truncated, message: "cut", attempt: 1, max: 3)
        XCTAssertTrue(truncated.contains("token limit"))
    }

    func testSensitiveFieldWarningRendered() {
        let u = builder.userPrompt(task: "t", observation: makeObs(sensitive: true),
                                   history: [], lastError: nil,
                                   stepIndex: 0, maxSteps: 5, unchangedStreak: 0)
        XCTAssertTrue(u.contains("password-like field"))
    }

    func testLastErrorBlockRendered() {
        let u = builder.userPrompt(task: "t", observation: makeObs(),
                                   history: [], lastError: "attempt 1 of 3: fix it",
                                   stepIndex: 1, maxSteps: 5, unchangedStreak: 0)
        XCTAssertTrue(u.contains("REJECTED — correct this:\nattempt 1 of 3: fix it"))
    }
}
