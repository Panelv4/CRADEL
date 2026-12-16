import XCTest
import CRADELCore

final class VisualIntentTests: XCTestCase {
    func testRoutesGeneralVisualRequests() {
        XCTAssertEqual(VisualIntent.match("draw an elephant"), .drawing)
        XCTAssertEqual(VisualIntent.match("play a game with me"), .camera)
        XCTAssertEqual(VisualIntent.match("open live camera"), .camera)
    }
    func testKeepsAdviceAndMusicOut() {
        XCTAssertNil(VisualIntent.match("how do I draw an elephant"))
        XCTAssertNil(VisualIntent.match("play music on Spotify"))
        XCTAssertNil(VisualIntent.match("draw cash from my bank"))
    }
}
