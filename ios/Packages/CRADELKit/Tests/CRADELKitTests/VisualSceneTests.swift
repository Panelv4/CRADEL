import XCTest
import CRADELCore

final class VisualSceneTests: XCTestCase {
    func testValidDrawingAndState() {
        let raw = #"{"message":"Hi","state":{"turn":"user"},"shapes":[{"type":"curve","x":0,"y":0,"cx":0.5,"cy":0.5,"x2":1,"y2":1},{"type":"circle","x":0.5,"y":0.5,"radius":0.1,"fill":true}]}"#
        let scene = VisualSceneParser.parse(raw)
        XCTAssertEqual(scene?.shapes.count, 2)
        XCTAssertEqual(scene?.shapes[0].cx, 0.5)
        XCTAssertEqual(scene?.shapes[1].fill, true)
        XCTAssertEqual(scene?.json, raw)
    }
    func testRejectsMalformedAndUnsafeScenes() {
        XCTAssertNil(VisualSceneParser.parse(#"{"shapes":[{"type":"script","x":0,"y":0}]}"#))
        XCTAssertNil(VisualSceneParser.parse(#"{"shapes":[{"type":"circle","x":2,"y":0,"radius":0.1}]}"#))
        XCTAssertNil(VisualSceneParser.parse(#"{"state":[],"shapes":[]}"#))
        XCTAssertNil(VisualSceneParser.parse(String(repeating: "x", count: 60_001)))
    }
}
