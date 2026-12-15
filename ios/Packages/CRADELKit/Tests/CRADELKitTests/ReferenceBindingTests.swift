import XCTest
import CRADELProtocol
import CRADELAdapter

/// P1.2 — observation-bound DOM references: fingerprint + label/role recheck,
/// stale refs denied. Eight cases per the remediation plan.
/// (The JS half of the recheck runs inside a real page — NOT executable in unit
/// tests; these tests pin the Swift side and the contract with the script.)
final class ReferenceBindingTests: XCTestCase {

    final class RecordingBacking: DOMBackingView, @unchecked Sendable {
        private let lock = NSLock()
        private var queued: [Any] = []
        private(set) var scripts: [String] = []

        func queue(_ responses: [Any]) {
            lock.lock(); queued.append(contentsOf: responses); lock.unlock()
        }

        func runScript(_ script: String) async throws -> Any? {
            lock.lock(); scripts.append(script)
            let next = queued.isEmpty ? false : queued.removeFirst()
            lock.unlock()
            return next
        }
    }

    private let snapshotJSON = """
    {"title":"Page","url":"https://x.test/","text":"hello",
     "sensitive":false,
     "elements":[
       {"role":"link","label":"Home","enabled":true,"actionable":true},
       {"role":"button","label":"Buy now","enabled":true,"actionable":true}]}
    """

    private func observedSurface(_ backing: RecordingBacking) async throws -> DOMSurface {
        backing.queue([snapshotJSON])
        let surface = DOMSurface(id: "web", view: backing)
        _ = try await surface.observe()
        return surface
    }

    // 1. Bound execute with a live matching element → executed.
    func testBoundTapWithMatchingElementExecutes() async throws {
        let backing = RecordingBacking()
        let surface = try await observedSurface(backing)
        backing.queue(["ok"])
        let result = try await surface.execute(.tap(ref: "e1"))
        guard case .executed = result else { return XCTFail("\(result)") }
        XCTAssertEqual(backing.scripts.count, 2, "observe + tap")
    }

    // 2. Script reports fingerprint/identity mismatch → DENIED as stale.
    func testScriptStaleIsDeniedNotFailed() async throws {
        let backing = RecordingBacking()
        let surface = try await observedSurface(backing)
        backing.queue(["stale"])
        let result = try await surface.execute(.tap(ref: "e1"))
        guard case .denied(let reason) = result else {
            return XCTFail("expected denied, got \(result)")
        }
        XCTAssertTrue(reason.contains("Stale reference"))
        XCTAssertTrue(reason.contains("e1"))
        XCTAssertTrue(reason.contains("Re-observe"))
    }

    // 3. Plain failure (element matched but not actionable) stays a failure.
    func testScriptFailStaysFailed() async throws {
        let backing = RecordingBacking()
        let surface = try await observedSurface(backing)
        backing.queue(["fail"])
        let result = try await surface.execute(.tap(ref: "e0"))
        guard case .failed = result else { return XCTFail("expected failed, got \(result)") }
    }

    // 4. Ref outside the current observation → denied BEFORE any script runs.
    func testRefOutsideObservationDeniedWithoutScript() async throws {
        let backing = RecordingBacking()
        let surface = try await observedSurface(backing)
        let scriptsAfterObserve = backing.scripts.count
        let result = try await surface.execute(.tap(ref: "e99"))
        guard case .denied(let reason) = result else {
            return XCTFail("expected denied, got \(result)")
        }
        XCTAssertTrue(reason.contains("Stale reference"))
        XCTAssertEqual(backing.scripts.count, scriptsAfterObserve,
                       "out-of-scope ref must never reach the page")
    }

    // 5. Never-observed surface keeps the legacy seam (documented test path;
    //    the production loop always observes before proposing).
    func testNeverObservedSurfaceKeepsLegacyBehavior() async throws {
        let backing = RecordingBacking()
        backing.queue([true])
        let surface = DOMSurface(id: "web", view: backing)
        let result = try await surface.execute(.tap(ref: "e3"))
        guard case .executed = result else { return XCTFail("\(result)") }
        XCTAssertEqual(backing.scripts.count, 1)
    }

    // 6. typeText is guarded the same way.
    func testTypeTextStaleIsDenied() async throws {
        let backing = RecordingBacking()
        let surface = try await observedSurface(backing)
        backing.queue(["stale"])
        let result = try await surface.execute(.typeText(ref: "e0", text: "hi"))
        guard case .denied(let reason) = result else {
            return XCTFail("expected denied, got \(result)")
        }
        XCTAssertTrue(reason.contains("Stale reference"))
    }

    // 7. The recheck script carries the bound fingerprint (label/role contract).
    func testExecuteScriptContainsBoundFingerprint() async throws {
        let backing = RecordingBacking()
        let surface = try await observedSurface(backing)
        backing.queue(["ok"])
        _ = try await surface.execute(.tap(ref: "e1"))
        let tap = backing.scripts.last ?? ""
        let expected = DOMSurface.fingerprint(role: "button", label: "Buy now")
        XCTAssertTrue(tap.contains(DOMSurface.jsEscape(expected)),
                      "tap script must carry the observation's fingerprint")
        XCTAssertTrue(tap.contains("\\u001F") || tap.contains("\u{1F}"),
                      "fingerprint separator participates in the JS comparison")
        XCTAssertTrue(tap.contains("'stale'"), "script must be able to answer stale")
    }

    // 8. Fingerprint is label/role-sensitive: a changed label changes the binding.
    func testFingerprintChangesWhenLabelOrRoleChanges() {
        let a = DOMSurface.fingerprint(role: "button", label: "Buy")
        let labelChanged = DOMSurface.fingerprint(role: "button", label: "Buy now")
        let roleChanged = DOMSurface.fingerprint(role: "link", label: "Buy")
        XCTAssertNotEqual(a, labelChanged, "label change must invalidate")
        XCTAssertNotEqual(a, roleChanged, "role change must invalidate")
        XCTAssertEqual(a, DOMSurface.fingerprint(role: "button", label: "Buy"),
                       "identical identity must be stable")
        XCTAssertTrue(a.contains("\u{1F}"), "separator is part of the contract")
    }
}
