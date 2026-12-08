import Foundation
import CRADELProtocol
#if canImport(UIKit) && !os(watchOS)
import UIKit
#endif

// MARK: - URL launching (open_url)

public protocol URLLaunching: Sendable {
    /// Returns true only if the system accepted the open request.
    func open(_ url: URL) async -> Bool
}

/// iOS/macOS implementation. Uses the public UIApplication.open path only —
/// no private APIs, no undocumented schemes on CRADEL's side. Launching other apps
/// via registered URL schemes is a documented, intended use of UIApplication.open.
public struct SystemURLLauncher: URLLaunching {
    public init() {}

    public func open(_ url: URL) async -> Bool {
        #if canImport(UIKit) && !os(watchOS)
        return await withCheckedContinuation { continuation in
            let work = {
                UIApplication.shared.open(url, options: [:]) { ok in
                    continuation.resume(returning: ok)
                }
            }
            if Thread.isMainThread { work() }
            else { DispatchQueue.main.async(execute: work) }
        }
        #elseif os(macOS)
        // macOS path exists only so the type compiles for `swift test` on CI.
        return false
        #else
        return false
        #endif
    }
}

// MARK: - Shortcuts (run_shortcut)

public protocol ShortcutRunning: Sendable {
    func run(name: String, input: String?) async -> ExecutionResult
}

/// Bridges to the user's installed Shortcuts via the documented `shortcuts://`
/// URL scheme. Sending the URL needs no entitlement; what happens headlessly after
/// the app returns is UNKNOWN until device validation (spike: ShortcutsSpike.swift).
public struct URLLaunchShortcutRunner: ShortcutRunning {
    private let launcher: URLLaunching

    public init(launcher: URLLaunching) {
        self.launcher = launcher
    }

    public static func shortcutsURL(name: String, input: String?) -> URL? {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        guard let encName = name.addingPercentEncoding(withAllowedCharacters: allowed) else { return nil }
        var s = "shortcuts://run-shortcut?name=\(encName)"
        if let input, !input.isEmpty,
           let encInput = input.addingPercentEncoding(withAllowedCharacters: allowed) {
            s += "&input=\(encInput)&input-as-text"
        }
        return URL(string: s)
    }

    public func run(name: String, input: String?) async -> ExecutionResult {
        guard let url = Self.shortcutsURL(name: name, input: input) else {
            return .failed(reason: "Shortcut name could not be encoded.")
        }
        let ok = await launcher.open(url)
        return ok
            ? .executed(detail: "requested Shortcut \"\(name.truncated(60))\"", changed: nil)
            : .failed(reason: "iOS refused the shortcuts:// request (Shortcuts missing or name unknown).")
    }
}

// MARK: - Composite surface

/// Routes platform actions to their proper adapters and keeps the primary surface
/// (DOM / future own-UI) focused on observation + element actions.
public final class RoutingSurface: AgentSurface, @unchecked Sendable {
    public let id: String
    public let capabilities: Set<Capability>
    private let primary: AgentSurface
    private let urlLauncher: URLLaunching?
    private let shortcutRunner: ShortcutRunning?

    public init(primary: AgentSurface, urlLauncher: URLLaunching? = nil,
                shortcutRunner: ShortcutRunning? = nil) {
        self.primary = primary
        self.urlLauncher = urlLauncher
        self.shortcutRunner = shortcutRunner
        var caps = primary.capabilities
        if urlLauncher != nil { caps.insert(.openURL) }
        if shortcutRunner != nil { caps.insert(.runShortcut) }
        self.capabilities = caps
        self.id = primary.id
    }

    public func observe() async throws -> ScreenObservation {
        try await primary.observe()
    }

    public func execute(_ action: AgentAction) async throws -> ExecutionResult {
        switch action {
        case .openURL(let urlString):
            guard capabilities.contains(.openURL), let launcher = urlLauncher else {
                return .denied(reason: "URL opening is not available on this platform.")
            }
            guard let url = URL(string: urlString),
                  let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https" else {
                return .denied(reason: "Only http(s) URLs may be opened.")
            }
            let ok = await launcher.open(url)
            return ok ? .executed(detail: "opened \(urlString.truncated(80))", changed: nil)
                      : .failed(reason: "iOS refused to open this URL.")

        case .runShortcut(let name, let input):
            guard capabilities.contains(.runShortcut), let runner = shortcutRunner else {
                return .denied(reason: "Shortcuts integration is not available.")
            }
            return await runner.run(name: name, input: input)

        default:
            return try await primary.execute(action)
        }
    }
}
