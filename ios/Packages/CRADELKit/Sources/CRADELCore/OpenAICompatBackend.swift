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
        /// Android RetryPolicy parity: transport errors (unreachable) retry with this
        /// backoff ladder — total attempts = count (first attempt immediate).
        /// Read timeouts do NOT retry (Android: read timeout = 1 attempt).
        public let transportRetryBackoffMs: [Int]

        public init(baseUrl: String, modelName: String, apiKey: String?,
                    localOnly: Bool, timeoutSeconds: TimeInterval = 180,
                    transportRetryBackoffMs: [Int] = [0, 500, 2000]) {
            self.baseUrl = baseUrl
            self.modelName = modelName
            self.apiKey = apiKey
            self.localOnly = localOnly
            self.timeoutSeconds = timeoutSeconds
            self.transportRetryBackoffMs = transportRetryBackoffMs.isEmpty
                ? [0] : transportRetryBackoffMs
        }
    }

    public let config: Config
    private let session: URLSession
    private let visualSession: URLSession
    public private(set) var lastFinishReason: String?
    public private(set) var lastPromptTokens: Int?
    public private(set) var lastCompletionTokens: Int?
    /// Which response_format rung the last successful call used: "json_schema"
    /// (default) or "prompt_only" after the endpoint demonstrated it cannot take
    /// structured output. Never faked — a fallback is recorded, not hidden.
    public private(set) var lastResponseFormatRung: String = "json_schema"
    /// Round-trip latency of the last attempt (metrics parity with Android step timing).
    public private(set) var lastLatencyMs: Int?

    /// - Parameter session: injected only by tests (URLProtocol stubs). Production
    ///   uses an internally owned session whose redirect delegate enforces
    ///   TransportPolicy (https→http public downgrades refused, credentials stripped
    ///   cross-origin).
    public init(config: Config, session: URLSession? = nil) {
        self.config = config
        if let session {
            self.session = session
            self.visualSession = session
        } else {
            self.session = URLSession(configuration: .default,
                                      delegate: TransportRedirectDelegate(),
                                      delegateQueue: nil)
            self.visualSession = URLSession(configuration: .ephemeral,
                                            delegate: VisualRedirectDelegate(),
                                            delegateQueue: nil)
        }
    }

    public func complete(system: String, user: String,
                         temperature: Double, maxTokens: Int) async throws -> ModelReply {
        // ---- P0.5 orchestration: transport retries (unreachable only) + honest
        // response-format capability fallback (json_schema → prompt_only).
        var attempt = 0
        while true {
            do {
                return try await completeOnce(system: system, user: user,
                                              temperature: temperature, maxTokens: maxTokens,
                                              includeResponseFormat: true)
            } catch let failure as LlmFailure {
                switch failure {
                case .http(let code, let detail) where code == 400
                    && Self.isResponseFormatRejection(detail)
                    && lastResponseFormatRung == "json_schema":
                    // Capability detection: the endpoint said it cannot take
                    // structured output → drop to prompt_only, record it, retry ONCE.
                    lastResponseFormatRung = "prompt_only"
                    return try await completeOnce(system: system, user: user,
                                                  temperature: temperature,
                                                  maxTokens: maxTokens,
                                                  includeResponseFormat: false)
                case .unreachable where attempt < config.transportRetryBackoffMs.count - 1:
                    attempt += 1
                    let delayMs = config.transportRetryBackoffMs[attempt]
                    if delayMs > 0 {
                        // Propagates CancellationError: a STOP during backoff must abort
                        // the retry ladder, not silently fire another request.
                        try await Task.sleep(nanoseconds: UInt64(delayMs) * 1_000_000)
                    }
                    continue
                default:
                    throw failure
                }
            }
        }
    }

    /// Visual workspace uses its own prompt-only schema; image bytes go only to the
    /// configured origin and never through the agent-action response schema.
    public func completeVisual(system: String, user: String, jpeg: Data? = nil) async throws -> ModelReply {
        if let jpeg, jpeg.count > 2_000_000 {
            throw LlmFailure.malformed(detail: "Camera frame is too large.")
        }
        return try await completeOnce(system: system, user: user, temperature: 0.2,
                                      maxTokens: 1800, includeResponseFormat: false,
                                      jpeg: jpeg, visual: true)
    }

    private static func isResponseFormatRejection(_ detail: String) -> Bool {
        let d = detail.lowercased()
        return d.contains("response_format") || d.contains("json_schema")
            || d.contains("structured output")
    }

    private func completeOnce(system: String, user: String,
                              temperature: Double, maxTokens: Int,
                              includeResponseFormat: Bool, jpeg: Data? = nil,
                              visual: Bool = false) async throws -> ModelReply {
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
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let key = config.apiKey, !key.isEmpty {
            request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        }
        let userContent: Any
        if let jpeg {
            userContent = [
                ["type": "text", "text": user],
                ["type": "image_url", "image_url": ["url": "data:image/jpeg;base64,\(jpeg.base64EncodedString())"]],
            ] as [[String: Any]]
        } else {
            userContent = user
        }
        var body: [String: Any] = [
            "model": config.modelName,
            "messages": [
                ["role": "system", "content": system],
                ["role": "user", "content": userContent],
            ] as [[String: Any]],
            "temperature": temperature,
            "top_p": 0.95,
            "max_tokens": maxTokens,
        ]
        if includeResponseFormat {
            body["response_format"] = [
                "type": "json_schema",
                "json_schema": [
                    "name": "agent_action",
                    "schema": [
                        "type": "object",
                        "properties": [
                            "thought": ["type": "string"],
                            "action": ["type": "string"],
                            "params": ["type": "object"],
                        ],
                        "required": ["thought", "action"],
                    ],
                ],
            ] as [String: Any]
        }
        request.httpBody = try? JSONSerialization.data(withJSONObject: body)

        let started = Date()
        let data: Data
        let http: HTTPURLResponse
        do {
            (data, http) = try await perform(request, visual: visual)
        } catch let failure as LlmFailure {
            lastLatencyMs = Int(Date().timeIntervalSince(started) * 1000)
            throw failure
        } catch {
            lastLatencyMs = Int(Date().timeIntervalSince(started) * 1000)
            // P0.6: cancellation is NOT a network failure.
            if Task.isCancelled || (error as? URLError)?.code == .cancelled {
                throw CancellationError()
            }
            if let urlError = error as? URLError {
                if urlError.code == .timedOut {
                    // Contract: read timeout → .timedOut (distinct from unreachable).
                    throw LlmFailure.timedOut(seconds: Int(config.timeoutSeconds))
                }
                let detail = urlError.localizedDescription
                throw LlmFailure.unreachable(detail: "The model could not be reached: \(detail). The endpoint may be down or this device may be offline.")
            }
            throw LlmFailure.unreachable(detail: "The model request failed: \(error.localizedDescription)")
        }
        lastLatencyMs = Int(Date().timeIntervalSince(started) * 1000)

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

    /// P0.6: URLSession's async API is cooperatively cancellable — cancelling this
    /// Task cancels the REAL URLSessionDataTask in flight. Cancellation surfaces as
    /// URLError(.cancelled) and is re-thrown as CancellationError so it can never be
    /// mistaken for a network failure (cancellation ≠ unreachable).
    private func perform(_ request: URLRequest, visual: Bool = false) async throws -> (Data, HTTPURLResponse) {
        let (data, response) = try await (visual ? visualSession : session).data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw LlmFailure.unreachable(detail: "No HTTP response.")
        }
        return (data, http)
    }
}

/// Camera data and visual prompts must not be forwarded to a different origin.
private final class VisualRedirectDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        guard let source = task.originalRequest?.url, let destination = request.url else {
            completionHandler(nil); return
        }
        switch TransportPolicy.decideRedirect(from: source, to: destination) {
        case .allow: completionHandler(request)
        case .allowStripCredentials, .deny: completionHandler(nil)
        }
    }
}
