import Foundation

// MARK: - P0.4: transport policy — cleartext blocking + redirect protection
//
// Defense in depth on top of ATS (project.yml enables only NSAllowsLocalNetworking:
// no exception domains, so ATS already refuses public cleartext). This layer makes the
// rule explicit, testable, uniform across URLSession and WKWebView, and it is what
// guards REDIRECTS (ATS does not stop an https→http downgrade mid-navigation).
//
// Android comparison: Android's platform default (network security config,
// cleartextTrafficPermitted=false for API 28+) blocks public cleartext the same way;
// loopback development servers are the documented exception on both platforms.

public enum TransportPolicy {

    public enum LoadViolation: Equatable, Sendable {
        case clearestBlocked(host: String)   // public http://
        case nonHTTPScheme(scheme: String)
        case localRefused(host: String)      // loopback while local-only is enforced
    }

    /// Loopback host check with normalization: lowercase, no trailing dot, exact
    /// match on IPv4/IPv6 loopback literals and "localhost". "127.0.0.1.evil.com"
    /// is NOT loopback.
    public static func isLoopback(_ host: String?) -> Bool {
        guard var h = host?.lowercased() else { return false }
        if h.hasSuffix(".") { h = String(h.dropLast()) }
        return h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "[::1]"
    }

    /// Pre-bytes validation for any network load (API calls, web navigations).
    /// - Parameters:
    ///   - allowLocalhost: the documented local exception (dev server over http on
    ///     loopback). Production posture: keep true ONLY because CRADEL's supported
    ///     local backend runs on 127.0.0.1; public cleartext is never allowed.
    ///   - localOnly: when true, ONLY loopback targets are permitted (parity with
    ///     Android EndpointPolicy / iOS Settings → Local-only).
    public static func violation(for url: URL, allowLocalhost: Bool = true,
                                 localOnly: Bool = false) -> LoadViolation? {
        let scheme = url.scheme?.lowercased() ?? ""
        guard scheme == "http" || scheme == "https" else {
            return .nonHTTPScheme(scheme: scheme.isEmpty ? "none" : scheme)
        }
        let host = url.host
        let loopback = isLoopback(host)
        if localOnly && !loopback {
            return .localRefused(host: host ?? "unknown")
        }
        if scheme == "http" {
            if loopback && allowLocalhost { return nil }   // documented local exception
            return .clearestBlocked(host: host ?? "unknown")
        }
        return nil
    }

    public enum RedirectDecision: Equatable, Sendable {
        case allow
        /// Cross-origin redirect: follow WITHOUT forwarding credentials/headers.
        case allowStripCredentials
        case deny(reason: String)
    }

    /// Redirect guard: never downgrade https→http (public), never follow a redirect
    /// into a non-http(s) scheme, strip credentials when the origin changes.
    public static func decideRedirect(from current: URL, to target: URL,
                                      allowLocalhost: Bool = true) -> RedirectDecision {
        if let v = violation(for: target, allowLocalhost: allowLocalhost) {
            return .deny(reason: denyReason(v))
        }
        let fromOrigin = origin(of: current)
        let toOrigin = origin(of: target)
        if fromOrigin != toOrigin {
            return .allowStripCredentials
        }
        return .allow
    }

    public static func denyReason(_ v: LoadViolation) -> String {
        switch v {
        case .clearestBlocked(let host):
            return "Cleartext HTTP to \(host) is blocked (rule: transport.cleartext). Use https — loopback dev servers are the only documented exception."
        case .nonHTTPScheme(let scheme):
            return "Scheme \(scheme) is not permitted for network loads (rule: transport.scheme)."
        case .localRefused(let host):
            return "Local-only mode refuses non-loopback host \(host) (rule: transport.local-only)."
        }
    }

    private static func origin(of url: URL) -> String {
        let scheme = url.scheme?.lowercased() ?? ""
        let host = (url.host ?? "").lowercased()
        let port = url.map { _ in
            // default ports normalize away so http://x and http://x:80 differ only by scheme
            if let p = url.port { return ":\(p)" }
            return ""
        } ?? ""
        return "\(scheme)://\(host)\(port)"
    }
}

/// URLSession redirect guard: applies TransportPolicy to every redirect the backend
/// follows — https→http public downgrades are refused (request ends as a 3xx that the
/// backend reports as a policy block), cross-origin hops drop Authorization/Cookie.
final class TransportRedirectDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        guard let target = request.url else {
            completionHandler(nil)
            return
        }
        let current = task.originalRequest?.url ?? task.currentRequest?.url ?? target
        switch TransportPolicy.decideRedirect(from: current, to: target) {
        case .allow:
            completionHandler(request)
        case .allowStripCredentials:
            var stripped = request
            stripped.setValue(nil, forHTTPHeaderField: "Authorization")
            stripped.setValue(nil, forHTTPHeaderField: "Cookie")
            completionHandler(stripped)
        case .deny:
            completionHandler(nil)   // refuse the redirect; backend maps 3xx → policyBlocked
        }
    }
}
