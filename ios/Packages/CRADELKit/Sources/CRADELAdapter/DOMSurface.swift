import Foundation
import CRADELProtocol

// MARK: - DOM observation model (platform-neutral within the adapter)

/// One element extracted from a DOM snapshot. `index` maps to the observation's
/// `ref` ("e0", "e1", …) — refs are valid for the observation that produced them.
public struct DOMElement: Equatable, Sendable {
    public let index: Int
    public let role: String
    public let label: String
    public let value: String?
    public let enabled: Bool
    public let actionable: Bool
}

public struct DOMSnapshot: Equatable, Sendable {
    public let title: String
    public let url: String
    public let text: String
    public let elements: [DOMElement]
    public let sensitiveFieldsPresent: Bool
}

public enum DOMSurfaceError: Error, LocalizedError, Sendable {
    case noWebView
    case javascriptFailed(String)
    case unsupportedAction(String)

    public var errorDescription: String? {
        switch self {
        case .noWebView: return "The browser view is not attached yet."
        case .javascriptFailed(let d): return "DOM read failed: \(d)"
        case .unsupportedAction(let d): return d
        }
    }
}

// MARK: - The seam any DOM-backed view can implement

public protocol DOMBackingView: AnyObject, Sendable {
    func runScript(_ script: String) async throws -> Any?
}

/// Observation + execution over a DOM, independent of WebKit (unit tests use a fake
/// backing view; WKWebViewDOMSurface binds the real one on iOS/macOS).
public final class DOMSurface: AgentSurface, @unchecked Sendable {
    public let id: String
    public let capabilities: Set<Capability> = [.webSurface]
    private let view: DOMBackingView

    public init(id: String, view: DOMBackingView) {
        self.id = id
        self.view = view
    }

    public func observe() async throws -> ScreenObservation {
        let raw = try await view.runScript(Self.extractScript)
        let dict: [String: Any]
        if let d = raw as? [String: Any] {
            dict = d
        } else if let s = raw as? String,
                  let data = s.data(using: .utf8),
                  let parsed = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            dict = parsed
        } else {
            throw DOMSurfaceError.javascriptFailed("no snapshot object")
        }
        if let err = dict["error"] as? String, !err.isEmpty {
            throw DOMSurfaceError.javascriptFailed(err)
        }
        let text = dict["text"] as? String ?? ""
        let title = dict["title"] as? String
        let url = dict["url"] as? String ?? ""
        let sensitive = dict["sensitive"] as? Bool ?? false
        var elements: [UIElement] = []
        if let rawElements = dict["elements"] as? [[String: Any]] {
            for (i, e) in rawElements.enumerated() {
                elements.append(UIElement(
                    ref: "e\(i)",
                    role: e["role"] as? String ?? "text",
                    label: e["label"] as? String ?? "",
                    value: e["value"] as? String,
                    enabled: e["enabled"] as? Bool ?? true,
                    actionable: e["actionable"] as? Bool ?? true))
            }
        }
        let surfaceName = "web:\(url)"
        return ScreenObservation(
            id: ScreenObservation.hash(text: (title ?? "") + "\u{1E}" + url + "\u{1E}" + text, elements: elements),
            surface: surfaceName,
            title: title,
            text: text.isEmpty ? "(empty page)" : text,
            elements: elements,
            sensitiveFieldsPresent: sensitive,
            via: id)
    }

    public func execute(_ action: AgentAction) async throws -> ExecutionResult {
        switch action {
        case .tap(let ref):
            guard ref.hasPrefix("e"), let index = Int(ref.dropFirst()) else {
                return .denied(reason: "Unknown element id '\(ref)'.")
            }
            let ok = try await view.runScript(Self.tapScript(index: index)) as? Bool ?? false
            return ok ? .executed(detail: "tapped \(ref)", changed: nil)
                      : .failed(reason: "Element \(ref) is gone or not clickable (page changed?).")

        case .typeText(let ref, let text):
            guard ref.hasPrefix("e"), let index = Int(ref.dropFirst()) else {
                return .denied(reason: "Unknown element id '\(ref)'.")
            }
            let ok = try await view.runScript(Self.typeScript(index: index, text: text)) as? Bool ?? false
            return ok ? .executed(detail: "typed \(text.count) chars into \(ref)", changed: nil)
                      : .failed(reason: "Element \(ref) rejected the text (gone, read-only, or sensitive).")

        case .scroll(let dir, let ref):
            let ok = try await view.runScript(Self.scrollScript(direction: dir, ref: ref)) as? Bool ?? false
            return ok ? .executed(detail: "scrolled \(dir.rawValue)", changed: nil)
                      : .failed(reason: "Nothing to scroll on this surface.")

        case .wait(let ms):
            try await Task.sleep(nanoseconds: UInt64(max(0, min(ms, 10_000))) * 1_000_000)
            return .executed(detail: "waited \(ms)ms", changed: nil)

        default:
            // openURL / runShortcut are routed by RoutingSurface; anything else is
            // rejected here rather than pretended.
            throw DOMSurfaceError.unsupportedAction("The web surface cannot execute \(action.name).")
        }
    }

    // MARK: scripts

    static let extractScript = """
    (function() {
      try {
        var sel = 'a, button, input, textarea, select, [role=button], [role=link], [role=checkbox], [role=tab], [onclick]';
        var nodes = Array.prototype.slice.call(document.querySelectorAll(sel));
        var els = [];
        var sensitive = document.querySelectorAll('input[type=password]').length > 0;
        for (var i = 0; i < nodes.length && i < 200; i++) {
          var n = nodes[i];
          var tag = n.tagName.toLowerCase();
          var role = (n.getAttribute('role') || (tag === 'a' ? 'link' :
                      (tag === 'button' ? 'button' :
                      (tag === 'input' ? ('' + (n.getAttribute('type') || 'text')) :
                      (tag === 'textarea' ? 'textarea' :
                      (tag === 'select' ? 'select' : tag))))));
          var label = (n.getAttribute('aria-label') || (n.innerText || '').trim() ||
                       n.getAttribute('placeholder') || n.getAttribute('name') ||
                       n.getAttribute('title') || '').trim();
          var value = null;
          var type = (n.getAttribute('type') || '').toLowerCase();
          if (tag === 'input' || tag === 'textarea') {
            if (type !== 'password') { value = (n.value || '').slice(0, 200); }
          }
          var disabled = n.disabled === true || n.getAttribute('aria-disabled') === 'true';
          els.push({ role: role, label: label.slice(0, 120), value: value,
                    enabled: !disabled, actionable: !disabled });
        }
        var body = document.body ? (document.body.innerText || '') : '';
        return JSON.stringify({
          title: document.title || '',
          url: location.href || '',
          text: body.slice(0, 20000),
          elements: els,
          sensitive: sensitive
        });
      } catch (e) { return JSON.stringify({ error: String(e) }); }
    })()
    """

    static func tapScript(index: Int) -> String {
        """
        (function() {
          try {
            var sel = 'a, button, input, textarea, select, [role=button], [role=link], [role=checkbox], [role=tab], [onclick]';
            var n = document.querySelectorAll(sel)[\(index)];
            if (!n) return false;
            n.scrollIntoView({block: 'center'});
            n.click();
            if (typeof n.click === 'undefined') {
              n.dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true}));
            }
            return true;
          } catch (e) { return false; }
        })()
        """
    }

    static func typeScript(index: Int, text: String) -> String {
        let escaped = text
            .replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: "'", with: "\\'")
            .replacingOccurrences(of: "\n", with: "\\n")
            .replacingOccurrences(of: "\r", with: "")
        return """
        (function() {
          try {
            var sel = 'a, button, input, textarea, select, [role=button], [role=link], [role=checkbox], [role=tab], [onclick]';
            var n = document.querySelectorAll(sel)[\(index)];
            if (!n) return false;
            var tag = (n.tagName || '').toLowerCase();
            if (tag !== 'input' && tag !== 'textarea' && n.isContentEditable !== true) return false;
            var type = (n.getAttribute('type') || '').toLowerCase();
            if (type === 'password') return false;
            n.focus();
            if (n.isContentEditable) {
              n.innerText = '\(escaped)';
              n.dispatchEvent(new Event('input', {bubbles: true}));
              return true;
            }
            var proto = (n.tagName === 'TEXTAREA') ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
            setter.call(n, '\(escaped)');
            n.dispatchEvent(new Event('input', {bubbles: true}));
            n.dispatchEvent(new Event('change', {bubbles: true}));
            return true;
          } catch (e) { return false; }
        })()
        """
    }

    static func scrollScript(direction: ScrollDirection, ref: String?) -> String {
        var dy = "400"
        var dx = "0"
        switch direction {
        case .down: dy = "400"
        case .up: dy = "-400"
        case .right: dx = "400"
        case .left: dx = "-400"
        }
        if let ref, ref.hasPrefix("e"), let index = Int(ref.dropFirst()) {
            return """
            (function() {
              try {
                var sel = 'a, button, input, textarea, select, [role=button], [role=link], [role=checkbox], [role=tab], [onclick]';
                var n = document.querySelectorAll(sel)[\(index)];
                if (!n) return false;
                n.scrollBy(\(dx), \(dy));
                return true;
              } catch (e) { return false; }
            })()
            """
        }
        return """
        (function() {
          try { window.scrollBy(\(dx), \(dy)); return true; } catch (e) { return false; }
        })()
        """
    }
}
