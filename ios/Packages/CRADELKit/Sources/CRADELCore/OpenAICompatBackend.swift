import Foundation
import CRADELProtocol

// MARK: - Endpoint policy (parity with Kotlin EndpointPolicy, pure)

public struct EndpointInfo: Equatable, Sendable {
    public let scheme: String
    public let host: String
    public let port: Int?
    public let isLoopback: Bool
    public let isCleartext: Bool
}

public enum EndpointClassifier {
    private static let loopbackHosts: Set<String> = ["127.0.0.1", "localhost", "::1", "[::1]"]

    public static func classify(_ raw: String) -> EndpointInfo? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty else { return nil }
        return EndpointInfo(scheme: scheme, host: host.lowercased(), port: url.port,
                            isLoopback: loopbackHosts.contains(host.lowercased()),
                            isCleartext: scheme == "http")
    }

    /// local-only floor: non-loopback endpoints are refused before any bytes leave.
    public static func blockedByLocalOnly(_ raw: String, localOnly: Bool) -> String? {
        guard localOnly else { return nil }
        guard let info = classify(raw) else {
            return "Local-only mode: the base URL could not be understood."
        }
        if !info.isLoopback {
            return "Local-only mode is ON: '\(info.host)' is not this device. Turn it off in Settings to use a hosted model."
        }
        return nil
    }
}

// MARK: - OpenAI-compatible backend

/// Wire parity with Android OpenAiCompatBackend for the rungs iOS v1 ships:
/// prompt_only (no response_format/tools attached — see API_CONTRACTS §2).
/// Errors map 1:1 to LlmFailure (shared/contract error taxonomy).
public final class OpenAICompatBackend: ModelBackend, @unchecked Sendable {

    public struct Config: Sendable {
        public let baseUrl: String        // e.g. https://api.openai.com/v1
        public let modelName: String
        public let apiKey: String?
        public let localOnly: Bool
        public let timeoutSeconds: TimeInterval

        public init(baseUrl: String, modelName: String, apiKey: String?,
                    localOnly: Bool, timeoutSeconds: TimeInterval = 90) {
            self.baseUrl = baseUrl
            self.modelName = modelName
            self.apiKey = apiKey
            self.localOnly = localOnly
            self.timeoutSeconds = timeoutSeconds
        }
    }

    public let config: Config
    private let session: URLSession
    public private(set) var lastFinishReason: String?
    public private(set) var lastPromptTokens: Int?
    public private(set) var lastCompletionTokens: Int?

    /// - Parameter session: injected only by tests (URLProtocol stubs). Production
    ///   uses an internally owned session whose redirect delegate enforces
    ///   TransportPolicy (https→http public downgrades refused, credentials stripped
    ///   cross-origin).
    public init(config: Config, session: URLSession? = nil) {
        self.config = config
        if let session {
            self.session = session
        } else {
            self.session = URLSession(configuration: .default,
                                      delegate: TransportRedirectDelegate(),
                                      delegateQueue: nil)
        }
    }

    public func complete(system: String, user: String,
                         temperature: Double, maxTokens: Int) async throws -> ModelReply {
        if let blocked = EndpointClassifier.blockedByLocalOnly(config.baseUrl, localOnly: config.localOnly) {
            throw LlmFailure.policyBlocked(detail: blocked)
        }
        guard let url = URL(string: config.baseUrl.hasSuffix("/")
            ? config.baseUrl + "chat/completions"
            : config.baseUrl + "/chat/completions") else {
            throw LlmFailure.policyBlocked(detail: "The base URL is not a valid URL.")
        }
        // P0.4 pre-bytes validation: refuse cleartext/non-http(s) BEFORE writing bytes.
        if let violation = TransportPolicy.violation(for: url, localOnly: config.localOnly) {
            throw LlmFailure.policyBlocked(detail: TransportPolicy.denyReason(violation))
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = config.timeoutSeconds
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        if let key = config.apiKey, !key.isEmpty {
            request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        }
        let body: [String: Any] = [
            "model": config.modelName,
            "messages": [
                ["role": "system", "content": system],
                ["role": "user", "content": user],
            ],
            "temperature": temperature,
            "max_tokens": maxTokens,
        ]
        request.httpBody = try? JSONSerialization.data(withJSONObject: body)

        let data: Data
        let http: HTTPURLResponse
        do {
            (data, http) = try await perform(request)
        } catch let failure as LlmFailure {
            throw failure
        } catch {
            if error is URLError {
                let detail = (error as? URLError)?.localizedDescription ?? "network error"
                throw LlmFailure.unreachable(detail: "The model could not be reached: \(detail). The endpoint may be down or this device may be offline.")
            }
            throw LlmFailure.unreachable(detail: "The model request failed: \(error.localizedDescription)")
        }

        guard (200..<300).contains(http.statusCode) else {
            if (300..<400).contains(http.statusCode) {
                // A refused redirect (TransportRedirectDelegate) or a redirect with no
                // usable Location ends here — report it as a policy block, not a generic
                // HTTP error, so the refusal is visible and honest.
                throw LlmFailure.policyBlocked(detail:
                    "Redirect refused by transport policy (HTTP \(http.statusCode)): the endpoint tried to send the request to a destination transport policy does not allow.")
            }
            var message = ""
            if let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                if let err = obj["error"] as? [String: Any] {
                    message = (err["message"] as? String) ?? ""
                } else if let msg = obj["message"] as? String {
                    message = msg
                }
            }
            if message.isEmpty {
                message = String(data: data.prefix(300), encoding: .utf8) ?? "unknown error"
            }
            throw LlmFailure.http(code: http.statusCode, detail: message)
        }

        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let choices = obj["choices"] as? [[String: Any]],
              let first = choices.first else {
            throw LlmFailure.malformed(detail: "The model endpoint sent an unusable response (no choices).")
        }
        let text: String
        if let content = first["message"] as? [String: Any], let c = content["content"] as? String {
            text = c
        } else if let content = first["text"] as? String {
            text = content
        } else {
            throw LlmFailure.malformed(detail: "The model endpoint sent an unusable response (no message content).")
        }
        lastFinishReason = first["finish_reason"] as? String
        if let usage = obj["usage"] as? [String: Any] {
            lastPromptTokens = usage["prompt_tokens"] as? Int
            lastCompletionTokens = usage["completion_tokens"] as? Int
        } else {
            lastPromptTokens = nil
            lastCompletionTokens = nil
        }
        return ModelReply(text: text, finishReason: lastFinishReason,
                          promptTokens: lastPromptTokens, completionTokens: lastCompletionTokens)
    }

    private func perform(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        try await withCheckedThrowingContinuation { continuation in
            let task = session.dataTask(with: request) { data, response, error in
                if let error {
                    continuation.resume(throwing: error)
                } else if let http = response as? HTTPURLResponse, let data {
                    continuation.resume(returning: (data, http))
                } else {
                    continuation.resume(throwing: LlmFailure.unreachable(detail: "No HTTP response."))
                }
            }
            task.resume()
        }
    }
}
