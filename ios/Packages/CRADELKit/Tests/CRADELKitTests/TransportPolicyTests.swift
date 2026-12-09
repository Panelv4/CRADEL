import XCTest
import CRADELProtocol
import CRADELCore

/// P0.4 — cleartext blocking + redirect protection.
/// Android comparison: Android's platform default (network security config,
/// cleartextTrafficPermitted=false on API 28+) refuses public http the same way; the
/// loopback dev server is the documented exception on BOTH platforms. iOS already has
/// ATS (only NSAllowsLocalNetworking, no exception domains) — these tests cover the
/// app-layer guard that ATS does not provide for redirects and for uniform errors.
final class TransportPolicyTests: XCTestCase {

    private func url(_ s: String) -> URL { URL(string: s)! }

    // MARK: load validation

    func testPublicCleartextIsBlocked() {
        let v = TransportPolicy.violation(for: url("http://example.com/v1/chat"))
        XCTAssertEqual(v, .clearestBlocked(host: "example.com"))
        XCTAssertTrue(TransportPolicy.denyReason(v!).contains("transport.cleartext"))
    }

    func testHTTPSIsAllowed() {
        XCTAssertNil(TransportPolicy.violation(for: url("https://api.openai.com/v1/chat")))
    }

    func testLoopbackHTTPIsTheDocumentedException() {
        for host in ["http://localhost:8080/v1", "http://127.0.0.1:8080/v1",
                     "http://[::1]:8080/v1"] {
            XCTAssertNil(TransportPolicy.violation(for: url(host)), host)
        }
        // …and the exception can be refused entirely (fail-closed posture switch).
        XCTAssertEqual(TransportPolicy.violation(for: url("http://localhost:8080"),
                                                 allowLocalhost: false),
                       .clearestBlocked(host: "localhost"))
    }

    func testHostNormalizationIsStrict() {
        // Trailing dot + case normalize to loopback…
        XCTAssertTrue(TransportPolicy.isLoopback("LOCALHOST."))
        // …but lookalike domains do NOT.
        XCTAssertFalse(TransportPolicy.isLoopback("127.0.0.1.evil.com"))
        XCTAssertFalse(TransportPolicy.isLoopback("localhost.evil.com"))
        XCTAssertFalse(TransportPolicy.isLoopback(nil))
        XCTAssertFalse(TransportPolicy.isLoopback("192.168.1.10"))
    }

    func testNonHTTPSchemesAreBlockedForNetworkLoads() {
        XCTAssertEqual(TransportPolicy.violation(for: url("ftp://example.com/x")),
                       .nonHTTPScheme(scheme: "ftp"))
        XCTAssertEqual(TransportPolicy.violation(for: url("file:///etc/passwd")),
                       .nonHTTPScheme(scheme: "file"))
    }

    func testLocalOnlyRefusesNonLoopback() {
        XCTAssertEqual(TransportPolicy.violation(for: url("https://api.openai.com/v1"),
                                                 localOnly: true),
                       .localRefused(host: "api.openai.com"))
        XCTAssertNil(TransportPolicy.violation(for: url("http://127.0.0.1:8080/v1"),
                                               localOnly: true))
    }

    // MARK: redirects

    func testRedirectRefusesHTTPSPublicDowngrade() {
        let d = TransportPolicy.decideRedirect(from: url("https://api.example.com/v1"),
                                               to: url("http://evil.example.com/collect"))
        guard case .deny(let reason) = d else {
            return XCTFail("https→http public downgrade must be denied")
        }
        XCTAssertTrue(reason.contains("transport.cleartext"))
    }

    func testRedirectRefusesSchemeChange() {
        XCTAssertEqual(TransportPolicy.decideRedirect(from: url("https://a.test/x"),
                                                      to: url("custom://payload")),
                       .deny(reason: TransportPolicy.denyReason(.nonHTTPScheme(scheme: "custom"))))
    }

    func testRedirectSameOriginAllowed() {
        XCTAssertEqual(TransportPolicy.decideRedirect(from: url("https://a.test/v1/chat"),
                                                      to: url("https://a.test/v1/chat?n=1")),
                       .allow)
    }

    func testCrossOriginRedirectStripsCredentials() {
        XCTAssertEqual(TransportPolicy.decideRedirect(from: url("https://a.test/v1"),
                                                      to: url("https://b.test/v1")),
                       .allowStripCredentials)
        // Loopback→loopback stays allowed (dev-server redirect); the origin string
        // differs (localhost vs 127.0.0.1) so credentials are stripped anyway.
        XCTAssertEqual(TransportPolicy.decideRedirect(from: url("http://localhost:8080/a"),
                                                      to: url("http://127.0.0.1:8080/b")),
                       .allowStripCredentials)
    }

    func testRedirectIntoLoopbackFromPublicHTTPSIsAllowedWithoutCredentials() {
        // Not a downgrade; origin changes → credentials stripped.
        XCTAssertEqual(TransportPolicy.decideRedirect(from: url("https://a.test/v1"),
                                                      to: url("http://localhost:9000/v1")),
                       .allowStripCredentials)
    }

    // MARK: failure honesty

    func testDenyReasonsCarryContractRules() {
        XCTAssertTrue(TransportPolicy.denyReason(.clearestBlocked(host: "h")).contains("transport.cleartext"))
        XCTAssertTrue(TransportPolicy.denyReason(.nonHTTPScheme(scheme: "ftp")).contains("transport.scheme"))
        XCTAssertTrue(TransportPolicy.denyReason(.localRefused(host: "h")).contains("transport.local-only"))
    }
}
