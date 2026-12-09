import SwiftUI
import CRADELAdapter
import CRADELCore
#if canImport(WebKit)
import WebKit

/// The in-app browser: the observation + execution surface of the prototype.
/// Everything here is the app's OWN WebKit content — no cross-app UI is read or driven.
struct BrowserSheet: View {
    @EnvironmentObject var session: SessionModel
    @Environment(\.dismiss) private var dismiss
    @State private var pageText = "…"
    @State private var blockNotice: String?

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                HStack {
                    TextField("https://…", text: $session.browserURL)
                        .textFieldStyle(.roundedBorder)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                    Button("Go") { session.loadBrowserPage() }
                }
                .padding(8)
                WebViewRepresentable(urlText: session.browserURL,
                                     backing: session.backing,
                                     onPageText: { pageText = $0 },
                                     onBlocked: { reason in
                                         blockNotice = reason
                                         pageText = "⛔ \(reason)"
                                     })
                    .overlay(alignment: .bottomLeading) {
                        Text(blockNotice ?? pageText)
                            .font(.caption2)
                            .padding(6)
                            .background(.ultraThinMaterial)
                            .clipShape(RoundedRectangle(cornerRadius: 6))
                            .padding(8)
                            .allowsHitTesting(false)
                    }
            }
            .navigationTitle("Browser surface")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }
}

struct WebViewRepresentable: UIViewRepresentable {
    let urlText: String
    let backing: WKScriptBacking?
    let onPageText: (String) -> Void
    var onBlocked: (String) -> Void = { _ in }

    func makeUIView(context: Context) -> WKWebView {
        let webView = WKWebView(frame: .zero)
        webView.navigationDelegate = context.coordinator
        backing?.webView = webView
        if let url = URL(string: urlText) {
            webView.load(URLRequest(url: url))
        }
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    func makeCoordinator() -> Coordinator {
        let c = Coordinator(onPageText: onPageText)
        c.onBlocked = onBlocked
        return c
    }

    final class Coordinator: NSObject, WKNavigationDelegate {
        let onPageText: (String) -> Void
        var onBlocked: (String) -> Void = { _ in }
        init(onPageText: @escaping (String) -> Void) { self.onPageText = onPageText }

        /// P0.4: block disallowed loads BEFORE they happen (public cleartext,
        /// non-http(s) schemes). Applies to link taps AND server redirects — WebKit
        /// consults this for every navigation action, including after a 3xx.
        func webView(_ webView: WKWebView,
                     decidePolicyFor navigationAction: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            if let url = navigationAction.request.url,
               url.scheme != "about",
               let violation = TransportPolicy.violation(for: url) {
                let reason = TransportPolicy.denyReason(violation)
                DispatchQueue.main.async { self.onBlocked(reason) }
                decisionHandler(.cancel)
                return
            }
            decisionHandler(.allow)
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            let script = "document.body ? (document.body.innerText || '').slice(0, 200) : ''"
            webView.evaluateJavaScript(script) { result, _ in
                if let text = result as? String {
                    DispatchQueue.main.async { self.onPageText(text.replacingOccurrences(of: "\n", with: " ⏎ ")) }
                }
            }
        }
    }
}
#else
struct BrowserSheet: View {
    var body: some View { Text("WebKit unavailable on this platform.") }
}
#endif
