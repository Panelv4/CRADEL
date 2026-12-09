import XCTest
import CRADELProtocol
import CRADELCore

/// P0.5 — backend parity: top_p 0.95, default json_schema rung with honest
/// capability-detect fallback, 180 s read, timeout→.timedOut vs unreachable,
/// transport retries with Android's backoff ladder, metrics.
final class BackendParityTests: XCTestCase {

    final class ParityMock: URLProtocol {
        struct Stub {
            let status: Int
            let body: Data
            let error: Error?
            static func ok(_ json: String) -> Stub {
                Stub(status: 200, body: Data(json.utf8), error: nil)
            }
            static func http(_ status: Int, _ json: String) -> Stub {
                Stub(status: status, body: Data(json.utf8), error: nil)
            }
            static func fail(_ error: Error) -> Stub {
                Stub(status: 0, body: Data(), error: error)
            }
        }
        static var stubs: [Stub] = []
        static var requests: [URLRequest] = []

        override class func canInit(with request: URLRequest) -> Bool { true }
        override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

        override func startLoading() {
            Self.requests.append(request)
            let stub: Stub = Self.stubs.count > 1 ? Self.stubs.removeFirst()
                : (Self.stubs.first ?? .fail(URLError(.notConnectedToInternet)))
            if let error = stub.error {
                client?.urlProtocol(self, didFailWithError: error)
                return
            }
            let response = HTTPURLResponse(url: request.url!, statusCode: stub.status,
                                           httpVersion: "HTTP/1.1", headerFields: nil)!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: stub.body)
            client?.urlProtocolDidFinishLoading(self)
        }
        override func stopLoading() {}

        static func body(of request: URLRequest) -> Data? {
            if let data = request.httpBody { return data }
            guard let stream = request.httpBodyStream else { return nil }
            stream.open()
            defer { stream.close() }
            var data = Data()
            let buf = UnsafeMutablePointer<UInt8>.allocate(capacity: 1024)
            defer { buf.deallocate() }
            while stream.hasBytesAvailable {
                let n = stream.read(buf, maxLength: 1024)
                if n <= 0 { break }
                data.append(buf, count: n)
            }
            return data
        }
    }

    private let goodReply = """
    {"choices":[{"message":{"content":"{\\"thought\\":\\"t\\",\\"action\\":\\"done\\",\\"params\\":{}}"},"finish_reason":"stop"}],
     "usage":{"prompt_tokens":10,"completion_tokens":5}}
    """

    override func tearDown() {
        ParityMock.stubs = []
        ParityMock.requests = []
    }

    private func makeBackend(backoff: [Int] = [0, 0, 0]) -> OpenAICompatBackend {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [ParityMock.self]
        return OpenAICompatBackend(
            config: .init(baseUrl: "https://api.example.test/v1", modelName: "m",
                          apiKey: "sk-t", localOnly: false,
                          transportRetryBackoffMs: backoff),
            session: URLSession(configuration: cfg))
    }

    private func bodyJSON(_ index: Int = 0) -> [String: Any] {
        let req = ParityMock.requests[index]
        let data = ParityMock.body(of: req)!
        return try! JSONSerialization.jsonObject(with: data) as! [String: Any]
    }

    // MARK: request shape

    func testRequestBodyCarriesTopPAndDefaultJSONSchemaRung() async throws {
        ParityMock.stubs = [.ok(goodReply)]
        let backend = makeBackend()
        _ = try await backend.complete(system: "s", user: "u", temperature: 0.4, maxTokens: 512)
        let body = bodyJSON()
        XCTAssertEqual(body["top_p"] as? Double, 0.95)
        XCTAssertEqual(body["temperature"] as? Double, 0.4)
        let rf = body["response_format"] as? [String: Any]
        XCTAssertEqual(rf?["type"] as? String, "json_schema")
        let schema = rf?["json_schema"] as? [String: Any]
        XCTAssertEqual(schema?["name"] as? String, "agent_action")
        XCTAssertEqual(backend.lastResponseFormatRung, "json_schema")
        XCTAssertEqual(backend.lastLatencyMs != nil, true)
    }

    func testDefaultReadTimeoutIs180Seconds() {
        let config = OpenAICompatBackend.Config(baseUrl: "https://x.test/v1", modelName: "m",
                                                apiKey: nil, localOnly: false)
        XCTAssertEqual(config.timeoutSeconds, 180)
    }

    // MARK: error taxonomy

    func testReadTimeoutMapsToTimedOutAndDoesNotRetry() async {
        ParityMock.stubs = [.fail(URLError(.timedOut))]
        do {
            _ = try await makeBackend().complete(system: "s", user: "u",
                                                 temperature: 0, maxTokens: 10)
            XCTFail("expected timedOut")
        } catch let failure as LlmFailure {
            guard case .timedOut(let seconds) = failure else {
                return XCTFail("expected .timedOut, got \(failure)")
            }
            XCTAssertEqual(seconds, 180)
        } catch { XCTFail("wrong error type \(error)") }
        XCTAssertEqual(ParityMock.requests.count, 1, "read timeout = 1 attempt (Android)")
    }

    func testUnreachableRetriesWithBackoffThenSucceeds() async throws {
        ParityMock.stubs = [
            .fail(URLError(.cannotConnectToHost)),
            .fail(URLError(.dnsLookupFailed)),
            .ok(goodReply),
        ]
        let backend = makeBackend(backoff: [0, 0, 0])
        let reply = try await backend.complete(system: "s", user: "u",
                                               temperature: 0, maxTokens: 10)
        XCTAssertFalse(reply.text.isEmpty)
        XCTAssertEqual(ParityMock.requests.count, 3, "transport errors retry up to the ladder")
    }

    func testUnreachableExhaustsLadderAndStaysUnreachable() async {
        ParityMock.stubs = [
            .fail(URLError(.notConnectedToInternet)),
            .fail(URLError(.notConnectedToInternet)),
        ]
        do {
            _ = try await makeBackend(backoff: [0, 0]).complete(
                system: "s", user: "u", temperature: 0, maxTokens: 10)
            XCTFail("expected unreachable")
        } catch let failure as LlmFailure {
            guard case .unreachable = failure else {
                return XCTFail("expected .unreachable, got \(failure)")
            }
        } catch { XCTFail("wrong error type \(error)") }
        XCTAssertEqual(ParityMock.requests.count, 2)
    }

    func testMalformedBodyStillMapsToMalformed() async {
        ParityMock.stubs = [.ok("{\"choices\": []}")]
        do {
            _ = try await makeBackend().complete(system: "s", user: "u",
                                                 temperature: 0, maxTokens: 10)
            XCTFail("expected malformed")
        } catch let failure as LlmFailure {
            guard case .malformed = failure else {
                return XCTFail("expected .malformed, got \(failure)")
            }
        } catch { XCTFail("wrong error type \(error)") }
    }

    // MARK: honest response-format capability fallback

    func testUnsupportedJSONSchemaFallsBackOnceAndIsRecorded() async throws {
        ParityMock.stubs = [
            .http(400, #"{"error":{"message":"response_format json_schema is not supported by this model"}}"#),
            .ok(goodReply),
        ]
        let backend = makeBackend()
        let reply = try await backend.complete(system: "s", user: "u",
                                               temperature: 0, maxTokens: 10)
        XCTAssertFalse(reply.text.isEmpty)
        XCTAssertEqual(backend.lastResponseFormatRung, "prompt_only",
                       "the fallback must be recorded, never hidden")
        XCTAssertEqual(ParityMock.requests.count, 2)
        let first = bodyJSON(0)
        XCTAssertNotNil(first["response_format"], "first attempt used the json_schema rung")
        let second = bodyJSON(1)
        XCTAssertNil(second["response_format"], "fallback attempt must drop response_format")
    }

    func testUnrelated400DoesNotTriggerFallback() async {
        ParityMock.stubs = [.http(400, #"{"error":{"message":"model not found"}}"#)]
        do {
            _ = try await makeBackend().complete(system: "s", user: "u",
                                                 temperature: 0, maxTokens: 10)
            XCTFail("expected http 400")
        } catch let failure as LlmFailure {
            guard case .http(let code, _) = failure else {
                return XCTFail("expected .http, got \(failure)")
            }
            XCTAssertEqual(code, 400)
        } catch { XCTFail("wrong error type \(error)") }
        XCTAssertEqual(ParityMock.requests.count, 1, "no fallback for unrelated errors")
    }
}
