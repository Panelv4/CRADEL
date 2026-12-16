import Foundation
import CoreFoundation

/// Model output is treated as bounded data, not executable code.
public struct VisualShape: Equatable {
    public let type: String
    public let x: Double, y: Double, x2: Double, y2: Double, cx: Double, cy: Double, radius: Double, width: Double
    public let color: String, text: String
    public let fill: Bool
}

public struct VisualScene: Equatable {
    public let message: String
    public let shapes: [VisualShape]
    /// Complete validated scene supplied to the model on the next turn.
    public let json: String
}

public enum VisualSceneParser {
    public static func parse(_ raw: String) -> VisualScene? {
        guard raw.utf8.count <= 60_000 else { return nil }
        var body = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if body.hasPrefix("```json") { body.removeFirst(7) }
        else if body.hasPrefix("```") { body.removeFirst(3) }
        if body.hasSuffix("```") { body.removeLast(3) }
        body = body.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let data = body.data(using: .utf8),
              let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let array = root["shapes"] as? [[String: Any]], array.count <= 120 else { return nil }
        if let state = root["state"] {
            guard let object = state as? [String: Any],
                  let encoded = try? JSONSerialization.data(withJSONObject: object), encoded.count <= 4000 else { return nil }
        }
        func number(_ obj: [String: Any], _ key: String) -> Double? {
            guard let value = obj[key] as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID() else { return nil }
            let n = value.doubleValue
            return n.isFinite && (0...1).contains(n) ? n : nil
        }
        var shapes: [VisualShape] = []
        for obj in array {
            guard let type = obj["type"] as? String,
                  ["line", "rect", "circle", "curve", "text"].contains(type),
                  let x = number(obj, "x"), let y = number(obj, "y") else { return nil }
            let needsEnd = ["line", "rect", "curve"].contains(type)
            guard !needsEnd || (number(obj, "x2") != nil && number(obj, "y2") != nil),
                  type != "curve" || (number(obj, "cx") != nil && number(obj, "cy") != nil),
                  type != "circle" || number(obj, "radius") != nil,
                  type != "text" || obj["text"] is String else { return nil }
            let color = obj["color"] as? String ?? "#FFFFFF"
            guard color.range(of: "^#[0-9a-fA-F]{6}$", options: .regularExpression) != nil else { return nil }
            let text = String((obj["text"] as? String ?? "").prefix(100))
            shapes.append(VisualShape(type: type, x: x, y: y, x2: number(obj, "x2") ?? 0,
                                      y2: number(obj, "y2") ?? 0, cx: number(obj, "cx") ?? 0,
                                      cy: number(obj, "cy") ?? 0, radius: number(obj, "radius") ?? 0,
                                      width: min(0.04, max(0.002, number(obj, "width") ?? 0.008)),
                                      color: color, text: text, fill: obj["fill"] as? Bool ?? false))
        }
        return VisualScene(message: String((root["message"] as? String ?? "").prefix(600)),
                           shapes: shapes, json: body)
    }
}
