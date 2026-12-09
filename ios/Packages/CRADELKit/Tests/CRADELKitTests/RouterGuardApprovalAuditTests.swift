import XCTest
import CRADELProtocol
import CRADELCore
import CRADELAdapter

final class RouterGuardApprovalAuditTests: XCTestCase {

    // MARK: ChatRouter (deterministic contract rules)

    func testTaskPrefixRoutesToLoopVerbatim() {
        guard case .startTask(let task, let ack) = ChatRouter.route("task: open the browser") else {
            return XCTFail()
        }
        XCTAssertEqual(task, "open the browser")
        XCTAssertTrue(ack.contains("open the browser"))
    }

    func testTaskPrefixIsCaseInsensitiveAndTrims() {
        guard case .startTask(let task, _) = ChatRouter.route("  Task:   find my notes  ") else {
            return XCTFail()
        }
        XCTAssertEqual(task, "find my notes")
    }

    func testEmptyTaskDoesNotStartALoop() {
        guard case .askModel = ChatRouter.route("task:") else { return XCTFail() }
    }

    func testProfilePhrasesAnswerLocally() {
        guard case .profileSetup(let msg) = ChatRouter.route("please learn about me") else {
            return XCTFail()
        }
        XCTAssertTrue(msg.contains("on this device"))
        XCTAssertTrue(msg.contains("never message text"))
    }

    func testOrdinaryChatGoesToModel() {
        guard case .askModel(let text) = ChatRouter.route("hello there") else { return XCTFail() }
        XCTAssertEqual(text, "hello there")
    }

    // MARK: LoopGuard

    func testLoopGuardAbortLadder() {
        let g = LoopGuard(abortAt: 5)
        var results: [LoopGuard.Verdict] = []
        for _ in 0..<5 { results.append(g.record(screenID: "s", action: "tap e1")) }
        guard case .abort(let reason) = results[4] else { return XCTFail("\(results)") }
        XCTAssertTrue(reason.contains("5 times"))
        guard case .proceed(let warning) = results[0] else { return XCTFail() }
        XCTAssertNil(warning)
        guard case .proceed = results[1] else { return XCTFail() }
        guard case .recover(let tier, _) = results[2] else { return XCTFail("\(results)") }
        XCTAssertEqual(tier, 1)
        guard case .recover(let tier2, _) = results[3] else { return XCTFail() }
        XCTAssertEqual(tier2, 2)
    }

    func testLoopGuardResetsOnScreenChange() {
        let g = LoopGuard(abortAt: 5)
        for _ in 0..<4 { _ = g.record(screenID: "s", action: "a") }
        g.onScreenChanged()
        guard case .proceed = g.record(screenID: "s", action: "a") else { return XCTFail() }
    }

    // MARK: ApprovalCoordinator — default-deny in every non-answer path

    func testCoordinatorInstantDenyWhenTimeoutZero() async {
        let stop = StopStore()
        let c = ApprovalCoordinator(timeoutSeconds: 0, stop: stop) { _, _, _ in true }
        let granted = await c.request(risk: .auth, reason: "r", actionDescription: "a")
        XCTAssertFalse(granted)
    }

    func testCoordinatorPassesThroughUserAnswer() async {
        let c = ApprovalCoordinator(timeoutSeconds: 5, stop: StopStore()) { _, _, _ in true }
        let granted = await c.request(risk: .auth, reason: "r", actionDescription: "a")
        XCTAssertTrue(granted)
    }

    func testCoordinatorDismissalDenies() async {
        let c = ApprovalCoordinator(timeoutSeconds: 5, stop: StopStore()) { _, _, _ in nil }
        let granted = await c.request(risk: .auth, reason: "r", actionDescription: "a")
        XCTAssertFalse(granted)
    }

    func testCoordinatorTimeoutDenies() async {
        let c = ApprovalCoordinator(timeoutSeconds: 0.05, stop: StopStore()) { _, _, _ in
            try? await Task.sleep(nanoseconds: 500_000_000)
            return true
        }
        let granted = await c.request(risk: .financial, reason: "r", actionDescription: "a")
        XCTAssertFalse(granted, "timeout must default-deny even if the user eventually answers")
    }

    func testCoordinatorStopDenies() async {
        let stop = StopStore()
        stop.requestStop()
        let c = ApprovalCoordinator(timeoutSeconds: 5, stop: stop) { _, _, _ in true }
        let granted = await c.request(risk: .auth, reason: "r", actionDescription: "a")
        XCTAssertFalse(granted)
    }

    // MARK: AuditLog — sequence, encoding, contract fields

    func testAuditAssignsGapFreeSequence() async {
        let log = AuditLog(sessionID: "s1")
        await log.append(AuditEvent(seq: 0, sessionID: "s1", step: 0, kind: .sessionStart))
        await log.append(AuditEvent(seq: 0, sessionID: "s1", step: 1, kind: .observed))
        await log.append(AuditEvent(seq: 0, sessionID: "s1", step: 1, kind: .sessionEnd))
        let events = await log.snapshot()
        XCTAssertEqual(events.map(\.seq), [1, 2, 3])
        XCTAssertEqual(events.map(\.kind), [.sessionStart, .observed, .sessionEnd])
    }

    func testAuditJSONLineShape() async throws {
        let log = AuditLog(sessionID: "abc123")
        await log.append(AuditEvent(seq: 0, sessionID: "abc123", step: 2, kind: .executed,
                                    payload: ["detail": "tapped e1", "approval": "granted"]))
        let events = await log.snapshot()
        let line = AuditLog.encode(events[0])
        let obj = try JSONSerialization.jsonObject(with: Data(line.utf8)) as! [String: Any]
        XCTAssertEqual(obj["kind"] as? String, "executed")
        XCTAssertEqual(obj["runId"] as? String, "abc123")
        XCTAssertEqual(obj["step"] as? Int, 2)
        XCTAssertEqual(obj["detail"] as? String, "tapped e1")
        XCTAssertNotNil(obj["timestamp"])
    }

    func testAuditEventKindsMatchContractVocabulary() {
        let contract = ["session_start", "observed", "assumed", "proposed", "approved",
                        "denied", "executed", "failed", "verified", "stopped", "error",
                        "session_end"]
        // Swift enum uses camelCase raw values; the JSONL kind field is the raw value.
        // Map the contract snake_case to the Swift cases for a round-trip check.
        let mapped = contract.map { $0.replacingOccurrences(of: "_", with: "")
            .replacingOccurrences(of: "sessionstart", with: "sessionStart")
            .replacingOccurrences(of: "sessionend", with: "sessionEnd") }
        for name in mapped {
            XCTAssertNotNil(AuditEventKind(rawValue: name), "missing kind \(name)")
        }
        // 12 contract kinds + 1 documented iOS-additive kind (untrustedInput, P0.3,
        // recorded in shared/contract audit-schema iosProfile — never silent).
        XCTAssertEqual(AuditEventKind.allCases.count, 13)
        XCTAssertNotNil(AuditEventKind(rawValue: "untrustedInput"))
    }

    // MARK: Shortcuts URL construction (pure, unit-tested)

    func testShortcutsURLWithNameAndInput() throws {
        let url = URLLaunchShortcutRunner.shortcutsURL(name: "Turn On Lights", input: "kitchen")
        XCTAssertNotNil(url)
        let s = url!.absoluteString
        XCTAssertTrue(s.hasPrefix("shortcuts://run-shortcut?name="))
        XCTAssertTrue(s.contains("Turn%20On%20Lights"))
        XCTAssertTrue(s.contains("input=kitchen"))
        XCTAssertTrue(s.contains("input-as-text"))
    }

    func testShortcutsURLEncodesDangerousCharacters() throws {
        let url = URLLaunchShortcutRunner.shortcutsURL(name: "a&b=c+d", input: nil)
        XCTAssertNotNil(url)
        let s = url!.absoluteString
        XCTAssertFalse(s.contains("a&b=c+d"), "raw & = would corrupt the query")
        XCTAssertTrue(s.contains("a%26b%3Dc%2Bd"))
    }

    // MARK: Notification approval content (pure)

    func testApprovalNotificationContentDefaultsToDenyWording() {
        let pair = ApprovalCategoryBuilder.approvalRequestContent(
            risk: .auth, reason: "opens a URL", actionDescription: "open_url https://a.test")
        XCTAssertTrue(pair.title.contains("AUTH"))
        XCTAssertTrue(pair.body.contains("defaults to Deny"))
        XCTAssertEqual(ApprovalCategoryBuilder.approvalActions.map(\.id), ["APPROVE", "DENY"])
        XCTAssertEqual(ApprovalCategoryBuilder.stopActions.map(\.id), ["STOP"])
    }

    // MARK: RoutingSurface delegation

    func testRoutingSurfaceRoutesOpenURLToLauncher() async throws {
        final class SpyLauncher: URLLaunching, @unchecked Sendable {
            var opened: [URL] = []
            func open(_ url: URL) async -> Bool { opened.append(url); return true }
        }
        let primary = FakeSurface(observations: [makeObs(id: "A")])
        let spy = SpyLauncher()
        let routing = RoutingSurface(primary: primary, urlLauncher: spy)
        let result = try await routing.execute(.openURL(url: "https://example.test/x"))
        guard case .executed = result else { return XCTFail("\(result)") }
        XCTAssertEqual(spy.opened.count, 1)
        XCTAssertEqual(primary.executed, [], "openURL must not hit the DOM surface")
    }

    func testRoutingSurfaceDeniesNonHttpSchemes() async throws {
        let primary = FakeSurface(observations: [makeObs(id: "A")])
        let routing = RoutingSurface(primary: primary, urlLauncher: SystemURLLauncher())
        let result = try await routing.execute(.openURL(url: "tel:123456"))
        guard case .denied = result else { return XCTFail("\(result)") }
    }
}
