import Foundation
import XCTest
import CRADELProtocol
import CRADELCore

/// DEF-2 / Checkpoint 3 — cross-platform parity against the shared contract files:
///  1. `policy-vocabulary.v2.json` must match the iOS `RiskClass` implementation
///     exactly (file ↔ enum enforcement, closing the gap that let v1 drift).
///  2. `policy-parity-vectors.json` — the SAME vectors Android runs in
///     `PolicyParityVectorsTest` — must produce the expected decisions here.
/// No vector is skipped silently: `platform` filtering is explicit and asserted.
final class PolicyParityTests: XCTestCase {

    // MARK: contract file loading (repo-relative via #filePath, walk-up)

    private static func contractFile(_ name: String) throws -> URL {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        for _ in 0..<12 {
            let candidate = dir.appendingPathComponent("shared/contract/\(name)")
            if FileManager.default.fileExists(atPath: candidate.path) { return candidate }
            let parent = dir.deletingLastPathComponent()
            if parent.path == dir.path { break }
            dir = parent
        }
        throw XCTSkip("shared/contract/\(name) not found above \(#filePath)")
    }

    private static func json(_ name: String) throws -> [String: Any] {
        let url = try contractFile(name)
        let data = try Data(contentsOf: url)
        let object = try JSONSerialization.jsonObject(with: data)
        guard let dict = object as? [String: Any] else {
            throw XCTSkip("\(name) root is not an object")
        }
        return dict
    }

    // MARK: 1 — v2 file ↔ RiskClass enum

    func testContractV2MatchesRiskClassEnum() throws {
        let doc = try Self.json("policy-vocabulary.v2.json")
        XCTAssertEqual(doc["version"] as? Int, 2, "must be the v2 contract")
        guard let classes = doc["riskClasses"] as? [[String: Any]] else {
            return XCTFail("riskClasses missing")
        }
        XCTAssertEqual(classes.count, RiskClass.allCases.count,
                       "contract and enum must carry the same class count")
        for entry in classes {
            guard let name = entry["name"] as? String,
                  let rank = entry["rank"] as? Int,
                  let tier = entry["tier"] as? String,
                  let risk = RiskClass.allCases.first(where: { $0.label == name }) else {
                return XCTFail("contract class not implementable: \(entry)")
            }
            XCTAssertEqual(risk.rank, rank, "\(name).rank")
            XCTAssertEqual(risk.tier.rawValue.uppercased(), tier, "\(name).tier")
        }
        // Phrases pinned (DEF-3 audit vocabulary).
        if let phrases = doc["riskClassPhrases"] as? [String: String] {
            for risk in RiskClass.allCases {
                XCTAssertEqual(phrases[risk.label], risk.auditPhrase,
                               "\(risk.label) audit phrase")
            }
        } else {
            XCTFail("riskClassPhrases missing from v2")
        }
    }

    // MARK: 2 — identical vectors on both platforms

    private struct Vector: Decodable {
        let id: String
        let platform: String
        let action: String
        let label: String?
        let text: String?
        let url: String?
        let name: String?
        let passwordFloor: Bool?
        let confirm: Bool
        let stepByStep: Bool?
        let task: String?
        let expect: String
        let risk: String?
        let rule: String?
        let ruleSuffix: String?
        let note: String?
    }
    private struct VectorFile: Decodable { let vectors: [Vector] }

    func testParityVectorsAgainstIOSPolicy() throws {
        let url = try Self.contractFile("policy-parity-vectors.json")
        let data = try Data(contentsOf: url)
        let file = try JSONDecoder().decode(VectorFile.self, from: data)
        XCTAssertGreaterThanOrEqual(file.vectors.count, 20, "vector set must not shrink")

        var ran = 0
        var skipped = 0
        for vector in file.vectors {
            if vector.platform == "android" { skipped += 1; continue }
            if vector.platform != "both" && vector.platform != "ios" {
                return XCTFail("\(vector.id): unknown platform \(vector.platform)")
            }
            try runIOS(vector)
            ran += 1
        }
        XCTAssertGreaterThanOrEqual(ran, 15, "most vectors must run on iOS")
        XCTAssertEqual(skipped, 2, "exactly the documented android-only deltas (V19, V21)")
    }

    private func runIOS(_ v: Vector) throws {
        let capabilities: Set<Capability> = [.webSurface, .openURL, .runShortcut]
        let engine = PolicyEngine(config: .init(
            capabilities: capabilities,
            stepByStep: v.stepByStep ?? false,
            confirmRiskyActions: v.confirm))
        let task = v.task ?? ""

        let decision: PolicyDecision
        switch v.action {
        case "tap":
            let label = v.label ?? "Go"
            let obs = makeObs(elements: [UIElement(ref: "e0", role: "button", label: label)])
            decision = engine.checkAction(.tap(ref: "e0"), observation: obs, task: task)
        case "typeText":
            let obs = makeObs(sensitive: v.passwordFloor ?? false)
            decision = engine.checkAction(.typeText(ref: "e0", text: v.text ?? ""),
                                          observation: obs, task: task)
        case "openURL":
            decision = engine.checkAction(.openURL(url: v.url ?? ""),
                                          observation: makeObs(), task: task)
        case "runShortcut":
            decision = engine.checkAction(.runShortcut(name: v.name ?? "X", input: nil),
                                          observation: makeObs(), task: task)
        default:
            return XCTFail("\(v.id): unknown action \(v.action)")
        }

        switch v.expect {
        case "allow":
            XCTAssertEqual(decision, .allow, "\(v.id) \(v.note ?? "")")
        case "requireApproval":
            guard case .requireApproval(let risk, _, let fired) = decision else {
                return XCTFail("\(v.id): expected requireApproval, got \(decision)")
            }
            if let expected = v.risk { XCTAssertEqual(risk.label, expected, v.id) }
            if let exact = v.rule { XCTAssertEqual(fired, exact, v.id) }
            if let suffix = v.ruleSuffix { XCTAssertTrue(fired.hasSuffix(suffix), "\(v.id): \(fired)") }
        case "deny":
            guard case .deny(_, let fired) = decision else {
                return XCTFail("\(v.id): expected deny, got \(decision)")
            }
            if let exact = v.rule { XCTAssertEqual(fired, exact, v.id) }
            if let suffix = v.ruleSuffix { XCTAssertTrue(fired.hasSuffix(suffix), "\(v.id): \(fired)") }
        default:
            return XCTFail("\(v.id): unknown expectation \(v.expect)")
        }
    }
}
