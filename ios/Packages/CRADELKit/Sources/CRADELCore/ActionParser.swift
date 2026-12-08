import Foundation
import CRADELProtocol

/// Parses exactly one JSON action object from a model reply.
/// Error taxonomy mirrors shared/contract/action-schema.json.errorKinds.
public enum ActionParser {

    public enum ErrorKind: String, Sendable, Equatable {
        case empty
        case truncated
        case malformed
        case unknown
        case missingAction
        case missingField
        case unsupportedAction
        case invalidValue
    }

    public struct Parsed: Equatable, Sendable {
        public let thought: String?
        public let action: AgentAction
    }

    public enum Result: Equatable, Sendable {
        case ok(Parsed)
        case error(message: String, kind: ErrorKind)
    }

    /// Extracts the first balanced JSON object from arbitrary prose (parity with Kotlin
    /// ActionParser.extractJsonObject: string-aware depth counting).
    public static func extractJsonObject(_ raw: String) -> String? {
        guard let start = raw.firstIndex(of: "{") else { return nil }
        var depth = 0
        var inString = false
        var escaped = false
        var end: String.Index? = nil
        for i in raw.indices[start...] {
            let c = raw[i]
            if inString {
                if escaped { escaped = false }
                else if c == "\\" { escaped = true }
                else if c == "\"" { inString = false }
            } else {
                if c == "\"" { inString = true }
                else if c == "{" { depth += 1 }
                else if c == "}" {
                    depth -= 1
                    if depth == 0 { end = raw.index(after: i); break }
                }
            }
        }
        guard let end else {
            return nil
        }
        return String(raw[start..<end])
    }

    public static func parse(_ raw: String?) -> Result {
        guard let raw, !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return .error(message: "Empty response. Reply with one JSON object.", kind: .empty)
        }
        // LFM-family wrappers — strip before looking for JSON.
        var cleaned = raw
        for tag in ["<|tool_call_start|>", "<|tool_call_end|>", "```json", "```"] {
            cleaned = cleaned.replacingOccurrences(of: tag, with: " ")
        }
        guard let objectText = extractJsonObject(cleaned) else {
            if cleaned.contains("{") {
                return .error(message: "The JSON object never closed.", kind: .truncated)
            }
            return .error(message: "No JSON object found in the reply.", kind: .malformed)
        }
        guard let data = objectText.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return .error(message: "The JSON object could not be read.", kind: .malformed)
        }
        guard let actionName = obj["action"] as? String, !actionName.isEmpty else {
            return .error(message: "Missing \"action\" field.", kind: .missingAction)
        }
        let params = obj["params"] as? [String: Any] ?? [:]
        let thought = obj["thought"] as? String

        switch actionName {
        case "tap_node", "tap":
            // iOS is element-based: raw x/y taps have no legal implementation.
            if let x = params["x"], params["node_id"] == nil, params["ref"] == nil {
                return .error(message: "iOS cannot tap raw coordinates (\(x)). Use tap_node with an element id from CURRENT SCREEN.",
                              kind: .invalidValue)
            }
            guard let ref = (params["node_id"] as? String) ?? (params["ref"] as? String), !ref.isEmpty else {
                return .error(message: "tap_node requires \"node_id\".", kind: .missingField)
            }
            return .ok(Parsed(thought: thought, action: .tap(ref: ref)))

        case "type_text":
            guard let text = params["text"] as? String else {
                return .error(message: "type_text requires \"text\".", kind: .missingField)
            }
            let ref = (params["node_id"] as? String) ?? (params["ref"] as? String) ?? ""
            return .ok(Parsed(thought: thought, action: .typeText(ref: ref, text: text)))

        case "scroll":
            guard let dirRaw = params["direction"] as? String,
                  let dir = ScrollDirection(rawValue: dirRaw) else {
                return .error(message: "scroll requires direction up|down|left|right.", kind: .missingField)
            }
            let ref = (params["node_id"] as? String) ?? (params["ref"] as? String)
            return .ok(Parsed(thought: thought, action: .scroll(direction: dir, ref: ref)))

        case "open_url", "openURL":
            guard let url = params["url"] as? String, !url.isEmpty else {
                return .error(message: "open_url requires \"url\".", kind: .missingField)
            }
            return .ok(Parsed(thought: thought, action: .openURL(url: url)))

        case "run_shortcut":
            guard let name = params["name"] as? String, !name.isEmpty else {
                return .error(message: "run_shortcut requires \"name\".", kind: .missingField)
            }
            let input = params["input"] as? String
            return .ok(Parsed(thought: thought, action: .runShortcut(name: name, input: input)))

        case "wait":
            guard let ms = (params["ms"] as? Int) ?? (params["ms"] as? Double).map(Int.init) else {
                return .error(message: "wait requires \"ms\" (int).", kind: .missingField)
            }
            return .ok(Parsed(thought: thought, action: .wait(ms: max(0, min(ms, 10_000)))))

        case "ask_user":
            guard let q = params["question"] as? String, !q.isEmpty else {
                return .error(message: "ask_user requires \"question\".", kind: .missingField)
            }
            return .ok(Parsed(thought: thought, action: .askUser(question: q)))

        case "done":
            guard let s = params["summary"] as? String else {
                return .error(message: "done requires \"summary\".", kind: .missingField)
            }
            return .ok(Parsed(thought: thought, action: .done(summary: s)))

        case "fail":
            guard let r = params["reason"] as? String else {
                return .error(message: "fail requires \"reason\".", kind: .missingField)
            }
            return .ok(Parsed(thought: thought, action: .fail(reason: r)))

        case "request_screenshot":
            return .ok(Parsed(thought: thought, action: .requestObservation()))

        case "press", "open_app", "swipe", "read_file":
            return .error(message: "Action \"\(actionName)\" does not exist on iOS permitted surfaces.",
                          kind: .unsupportedAction)

        default:
            return .error(message: "Unknown action \"\(actionName)\".", kind: .unsupportedAction)
        }
    }
}
