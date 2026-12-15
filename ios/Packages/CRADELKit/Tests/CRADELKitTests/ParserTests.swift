import XCTest
import CRADELProtocol
import CRADELCore

final class ParserTests: XCTestCase {

    func testValidTapNode() throws {
        let r = ActionParser.parse("""
        {"thought":"tap go","action":"tap_node","params":{"node_id":"e3"}}
        """)
        guard case .ok(let p) = r else { return XCTFail("\(r)") }
        XCTAssertEqual(p.thought, "tap go")
        XCTAssertEqual(p.action, .tap(ref: "e3"))
    }

    func testExtractsJSONFromProse() throws {
        let r = ActionParser.parse("""
        Sure! Here you go:
        {"action":"done","params":{"summary":"finished ok"}}
        hope that helps
        """)
        guard case .ok(let p) = r else { return XCTFail("\(r)") }
        XCTAssertEqual(p.action, .done(summary: "finished ok"))
    }

    func testEmptyReply() {
        guard case .error(_, let kind) = ActionParser.parse("   ") else { return XCTFail() }
        XCTAssertEqual(kind, .empty)
    }

    func testTruncatedObject() {
        guard case .error(_, let kind) = ActionParser.parse(#"{"action":"tap_node","params":{"node_id":"e1"#)
        else { return XCTFail() }
        XCTAssertEqual(kind, .truncated)
    }

    func testMalformedJSON() {
        guard case .error(_, let kind) = ActionParser.parse("{not json}") else { return XCTFail() }
        XCTAssertEqual(kind, .malformed)
    }

    func testMissingAction() {
        guard case .error(_, let kind) = ActionParser.parse(#"{"thought":"hi"}"#) else { return XCTFail() }
        XCTAssertEqual(kind, .missingAction)
    }

    func testMissingField() {
        guard case .error(_, let kind) = ActionParser.parse(#"{"action":"tap_node","params":{}}"#)
        else { return XCTFail() }
        XCTAssertEqual(kind, .missingField)
    }

    func testUnsupportedAndroidOnlyAction() {
        guard case .error(_, let kind) = ActionParser.parse(#"{"action":"press","params":{"key":"back"}}"#)
        else { return XCTFail() }
        XCTAssertEqual(kind, .unsupportedAction)
    }

    func testRawCoordinateTapIsRejectedOnIOS() {
        guard case .error(_, let kind) = ActionParser.parse(
            #"{"action":"tap","params":{"x":10,"y":20}}"#) else { return XCTFail() }
        XCTAssertEqual(kind, .invalidValue)
    }

    func testScrollDirections() throws {
        let r = ActionParser.parse(#"{"action":"scroll","params":{"direction":"down","node_id":"e9"}}"#)
        guard case .ok(let p) = r else { return XCTFail("\(r)") }
        XCTAssertEqual(p.action, .scroll(direction: .down, ref: "e9"))
    }

    func testRunShortcutWithInput() throws {
        let r = ActionParser.parse(
            #"{"action":"run_shortcut","params":{"name":"My Light","input":"on"}}"#)
        guard case .ok(let p) = r else { return XCTFail("\(r)") }
        XCTAssertEqual(p.action, .runShortcut(name: "My Light", input: "on"))
    }

    func testWaitClampsToTenSeconds() throws {
        let r = ActionParser.parse(#"{"action":"wait","params":{"ms":999999}}"#)
        guard case .ok(let p) = r else { return XCTFail("\(r)") }
        XCTAssertEqual(p.action, .wait(ms: 10_000))
    }

    func testExtractBalancesBracesInsideStrings() {
        let raw = #"before {"action":"done","params":{"summary":"a } b { c"}} after"#
        let out = ActionParser.extractJsonObject(raw)
        XCTAssertNotNil(out)
        XCTAssertTrue(out!.hasPrefix(#"{"action":"done""#))
        XCTAssertTrue(out!.hasSuffix(#"}}"#))
    }

    func testMarkdownFenceStripped() throws {
        let r = ActionParser.parse("""
        ```json
        {"action":"done","params":{"summary":"x"}}
        ```
        """)
        guard case .ok = r else { return XCTFail("\(r)") }
    }

    func testErrorKindsMatchContractVocabulary() {
        let contractKinds = ["empty", "truncated", "malformed", "unknown", "missingAction",
                             "missingField", "unsupportedAction", "invalidValue"]
        for k in contractKinds {
            XCTAssertEqual(ActionParser.ErrorKind(rawValue: k)?.rawValue, k)
        }
    }
}
