import Foundation

/// Intent routing only; games and drawing content are supplied by the model.
public enum VisualIntent {
    public enum Mode: Equatable { case drawing, camera }
    public static func match(_ text: String) -> Mode? {
        let value = text.lowercased()
        func has(_ pattern: String) -> Bool { value.range(of: pattern, options: .regularExpression) != nil }
        if has(#"\b(how to|how do|how can|what is|explain|why)\b"#) { return nil }
        if has(#"\b(camera|live stream|live view)\b"#) && has(#"\b(open|start|show|use|turn on|look|see|stream)\b"#) { return .camera }
        if has(#"\b(draw|sketch|illustrate|paint)\b"#) && !has(#"\b(money|cash|funds|blood|conclusions?)\b"#) { return .drawing }
        if has(#"\bplay\b"#) && !has(#"\b(music|song|songs|video|movie|podcast|playlist|spotify|youtube)\b"#) { return .camera }
        return nil
    }
}
