import XCTest
import CRADELProtocol
import CRADELCore

final class PolicyTests: XCTestCase {

    func engine(_ caps: Set<Capability> = [.webSurface, .openURL, .runShortcut],
                stepByStep: Bool = false) -> PolicyEngine {
        PolicyEngine(config: .init(capabilities: caps, stepByStep: stepByStep))
    }

    // MARK: screen gate

    func testEmptyScreenIsDeniedBeforeModel() {
        let d = engine().checkScreen(makeObs(text: "", elements: []))
        guard case .deny(let reason) = d else { return XCTFail("expected deny") }
        XCTAssertTrue(reason.lowercased().contains("no readable content"))
    }

    func testReadableScreenAllowed() {
        XCTAssertEqual(engine().checkScreen(makeObs()), .allow)
    }

    // MARK: floors

    func testPasswordFloorDeniesTyping() {
        let d = engine().checkAction(.typeText(ref: "e1", text: "hunter2"),
                                     observation: makeObs(sensitive: true), task: "t")
        guard case .deny(_, let rule) = d else { return XCTFail("expected deny") }
        XCTAssertEqual(rule, "auth.password-field")
    }

    func testNonHttpSchemeDenied() {
        let d = engine().checkAction(.openURL(url: "prefs:root=WIFI"),
                                     observation: makeObs(), task: "t")
        guard case .deny(_, let rule) = d else { return XCTFail("expected deny") }
        XCTAssertEqual(rule, "url.scheme")
    }

    func testMissingOpenURLCapabilityDenied() {
        let d = engine([.webSurface]).checkAction(.openURL(url: "https://a.test"),
                                                  observation: makeObs(), task: "t")
        guard case .deny(_, let rule) = d else { return XCTFail("expected deny") }
        XCTAssertEqual(rule, "capability.missing")
    }

    func testOpenURLRequiresApproval() {
        let d = engine().checkAction(.openURL(url: "https://a.test"),
                                     observation: makeObs(), task: "t")
        guard case .requireApproval(_, _, let rule) = d else { return XCTFail("expected approval") }
        XCTAssertEqual(rule, "url.launch")
    }

    func testRunShortcutAlwaysRequiresApproval() {
        let d = engine().checkAction(.runShortcut(name: "Lights", input: nil),
                                     observation: makeObs(), task: "t")
        guard case .requireApproval(let risk, _, let rule) = d else { return XCTFail("expected approval") }
        XCTAssertEqual(rule, "shortcut.execute")
        XCTAssertEqual(risk, .sensitive)
    }

    func testMissingWebSurfaceCapabilityDeniesTap() {
        let d = engine([.openURL]).checkAction(.tap(ref: "e0"),
                                               observation: makeObs(surface: "web:https://x.test"),
                                               task: "t")
        guard case .deny(_, let rule) = d else { return XCTFail("expected deny") }
        XCTAssertEqual(rule, "capability.missing")
    }

    func testStepByStepForcesApprovalOnTouch() {
        let d = engine(stepByStep: true).checkAction(.tap(ref: "e0"),
                                                     observation: makeObs(), task: "t")
        guard case .requireApproval(_, _, let rule) = d else { return XCTFail("expected approval") }
        XCTAssertEqual(rule, "routine.step-by-step")
    }

    func testControlActionsAlwaysAllowed() {
        for action in [AgentAction.askUser(question: "?"),
                       .done(summary: "s"),
                       .fail(reason: "r"),
                       .requestObservation,
                       .wait(ms: 100)] {
            XCTAssertEqual(engine().checkAction(action, observation: makeObs(), task: "t"), .allow)
        }
    }

    func testTapAllowedOnWebSurface() {
        XCTAssertEqual(engine().checkAction(.tap(ref: "e0"),
                                            observation: makeObs(surface: "web:https://x.test"),
                                            task: "t"), .allow)
    }

    // MARK: risk vocabulary matches shared contract v2 (DEF-2)

    func testRiskTiersMatchContract() {
        // Pins shared/contract/policy-vocabulary.v2.json == Android RiskClass
        // (seven classes; ranks and tiers identical to PolicyModels.kt).
        XCTAssertEqual(RiskClass.allCases.count, 7)
        XCTAssertEqual(RiskClass.benign.rank, 0);      XCTAssertEqual(RiskClass.benign.tier, .low)
        XCTAssertEqual(RiskClass.sensitive.rank, 1);   XCTAssertEqual(RiskClass.sensitive.tier, .medium)
        XCTAssertEqual(RiskClass.financial.rank, 2);   XCTAssertEqual(RiskClass.financial.tier, .high)
        XCTAssertEqual(RiskClass.destructive.rank, 3); XCTAssertEqual(RiskClass.destructive.tier, .medium)
        XCTAssertEqual(RiskClass.install.rank, 4);     XCTAssertEqual(RiskClass.install.tier, .medium)
        XCTAssertEqual(RiskClass.securitySettings.rank, 5); XCTAssertEqual(RiskClass.securitySettings.tier, .high)
        XCTAssertEqual(RiskClass.auth.rank, 6);        XCTAssertEqual(RiskClass.auth.tier, .high)
        // Display labels (UI): enum-style names.
        XCTAssertEqual(RiskClass.allCases.map(\.label),
                       ["BENIGN", "SENSITIVE", "FINANCIAL", "DESTRUCTIVE", "INSTALL",
                        "SECURITY_SETTINGS", "AUTH"])
        // DEF-3: audit vocabulary = Android RiskClass.label phrases
        // (contract v2 auditRiskVocabulary) — cross-platform audit comparability.
        XCTAssertEqual(RiskClass.allCases.map(\.auditPhrase),
                       ["routine", "sends something", "money", "deletes data",
                        "installs/uninstalls", "changes security settings",
                        "login / password"])
    }

    func testMissingRunShortcutCapabilityDenied() {
        let d = engine([.webSurface]).checkAction(.runShortcut(name: "Lights", input: nil),
                                                  observation: makeObs(), task: "t")
        guard case .deny(_, let rule) = d else { return XCTFail("expected deny") }
        XCTAssertEqual(rule, "capability.missing")
    }
}
