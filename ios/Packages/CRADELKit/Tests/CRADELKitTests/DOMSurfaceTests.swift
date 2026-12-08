import XCTest
import CRADELProtocol
import CRADELCore
import CRADELAdapter

/// DOM surface against a scripted backing view — validates observation parsing,
/// element addressing and the sensitive-field rule without a real browser.
final class DOMSurfaceTests: XCTestCase {

    final class FakeBacking: DOMBackingView, @unchecked Sendable {
        var next: Any?
        var lastScript = ""
        func runScript(_ script: String) async throws -> Any? {
            lastScript = script
            return next
        }
    }

    func makeSurface(_ backing: FakeBacking) -> DOMSurface {
        DOMSurface(id: "web-test", view: backing)
    }

    func testObserveParsesJSONStringSnapshot() async throws {
        let backing = FakeBacking()
        backing.next = """
        {"title":"Inbox","url":"https://mail.test/inbox",
         "text":"3 unread messages","sensitive":false,
         "elements":[{"role":"button","label":"Compose","value":null,
                      "enabled":true,"actionable":true},
                     {"role":"link","label":"Message 1","value":null,
                      "enabled":true,"actionable":true}]}
        """
        let obs = try await makeSurface(backing).observe()
        XCTAssertEqual(obs.title, "Inbox")
        XCTAssertEqual(obs.surface, "web:https://mail.test/inbox")
        XCTAssertEqual(obs.elements.count, 2)
        XCTAssertEqual(obs.elements[0].ref, "e0")
        XCTAssertEqual(obs.elements[1].ref, "e1")
        XCTAssertEqual(obs.elements[1].role, "link")
        XCTAssertFalse(obs.sensitiveFieldsPresent)
        XCTAssertFalse(obs.isEmpty)
        XCTAssertEqual(obs.via, "web-test")
    }

    func testSensitiveFlagPropagates() async throws {
        let backing = FakeBacking()
        backing.next = #"{"title":"Login","url":"https://a.test/login","text":"Sign in","sensitive":true,"elements":[]}"#
        let obs = try await makeSurface(backing).observe()
        XCTAssertTrue(obs.sensitiveFieldsPresent)
    }

    func testJavascriptErrorSurfacesAsError() async throws {
        let backing = FakeBacking()
        backing.next = #"{"error":"securityError: blocked"}"#
        do {
            _ = try await makeSurface(backing).observe()
            XCTFail("expected throw")
        } catch let error as DOMSurfaceError {
            guard case .javascriptFailed(let d) = error else { return XCTFail("\(error)") }
            XCTAssertTrue(d.contains("securityError"))
        }
    }

    func testEmptySnapshotStillProducesObservation() async throws {
        let backing = FakeBacking()
        backing.next = #"{"title":"","url":"about:blank","text":"","sensitive":false,"elements":[]}"#
        let obs = try await makeSurface(backing).observe()
        XCTAssertEqual(obs.text, "(empty page)")
        XCTAssertEqual(obs.elements, [])
        // Policy must deny this — verified in PolicyTests.checkScreen(empty).
        XCTAssertTrue(obs.text != "")
    }

    func testTapExecutesScriptForRef() async throws {
        let backing = FakeBacking()
        backing.next = "true"
        let result = try await makeSurface(backing).execute(.tap(ref: "e3"))
        guard case .executed(let detail, _) = result else { return XCTFail("\(result)") }
        XCTAssertTrue(detail.contains("e3"))
        XCTAssertTrue(backing.lastScript.contains("[3]"))
        XCTAssertTrue(backing.lastScript.contains(".click()"))
    }

    func testTapWithBogusRefDeniedWithoutScript() async throws {
        let backing = FakeBacking()
        let result = try await makeSurface(backing).execute(.tap(ref: "banana"))
        guard case .denied = result else { return XCTFail("\(result)") }
        XCTAssertEqual(backing.lastScript, "")
    }

    func testTypeTextNeverTargetsPasswordFields() async throws {
        let backing = FakeBacking()
        backing.next = "true"
        _ = try await makeSurface(backing).execute(.typeText(ref: "e1", text: "hello"))
        XCTAssertTrue(backing.lastScript.contains("type === 'password'"),
                      "script itself must refuse password inputs")
        XCTAssertTrue(backing.lastScript.contains("hello"))
    }

    func testUnsupportedActionThrowsInsteadOfPretending() async throws {
        let backing = FakeBacking()
        do {
            _ = try await makeSurface(backing).execute(.done(summary: "x"))
            XCTFail("expected throw")
        } catch let error as DOMSurfaceError {
            guard case .unsupportedAction = error else { return XCTFail("\(error)") }
        }
    }

    func testObservationHashChangesWithContent() {
        let a = ScreenObservation.hash(text: "one", elements: [])
        let b = ScreenObservation.hash(text: "two", elements: [])
        let c = ScreenObservation.hash(text: "one", elements: [])
        XCTAssertNotEqual(a, b)
        XCTAssertEqual(a, c)
        XCTAssertEqual(a.count, 16, "sha256 prefix — audit parity length")
    }
}
