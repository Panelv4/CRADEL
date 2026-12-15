#if canImport(WebKit)
import Foundation
import WebKit
import CRADELProtocol

/// Binds the DOM seam to a real WKWebView. The web view itself is owned by the app
/// shell (it must live on the main thread and be in the hierarchy); this backing holds
/// it so scripts can run from the loop's async context.
/// Runtime status: compile-validated in CI, exercised only when the app runs
/// (simulator/device) — see CRADEL_IOS_API_CONTRACTS.md.
public final class WKScriptBacking: DOMBackingView, @unchecked Sendable {
    private let lock = NSLock()
    private var _webView: WKWebView?

    public init(webView: WKWebView? = nil) {
        self._webView = webView
    }

    public var webView: WKWebView? {
        get { lock.lock(); defer { lock.unlock() }; return _webView }
        set { lock.lock(); _webView = newValue; lock.unlock() }
    }

    public func runScript(_ script: String) async throws -> Any? {
        guard let webView else { throw DOMSurfaceError.noWebView }
        return try await withCheckedThrowingContinuation { continuation in
            let work = {
                webView.evaluateJavaScript(script) { result, error in
                    if let error {
                        continuation.resume(throwing: DOMSurfaceError.javascriptFailed(error.localizedDescription))
                    } else {
                        continuation.resume(returning: result)
                    }
                }
            }
            if Thread.isMainThread { work() }
            else { DispatchQueue.main.async(execute: work) }
        }
    }
}
#endif
