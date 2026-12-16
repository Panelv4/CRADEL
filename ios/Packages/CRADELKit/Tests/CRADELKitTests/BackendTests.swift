import XCTest
import CRADELProtocol
import CRADELCore

/// Wire-level tests for the OpenAI-compatible backend using a URLProtocol mock —
/// this is real validation of request shape, error mapping and the local-only floor.
final class BackendTests: XCTestCase {

    final class MockProtocol: URLProtocol {
        struct Stub {
            let status: Int
            let body: Data
            let error: Error?
        }
        static var stub: Stub?
        static var lastRequest: URLRequest?

        override class func canInit(with request: URLRequest) -> Bool { true }
        override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

        override func startLoading() {
            Self.lastRequest = request
            guard let stub = Self.stub else {
                client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
                return
            }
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

        /// URLProtocol hands the request over with the body moved into a stream.
        static func body(of request: URLRequest) -> Data? {
            if let data = request.httpBody { return data }
            guard let stream = request.httpBodyStream else { return nil }
            stream.open()
            defer { stream.close() }
            var data = Data()
            let size = 1024
            let buf = UnsafeMutablePointer<UInt8>.allocate(capacity: size)
            defer { buf.deallocate() }
            while stream.hasBytesAvailable {
                let n = stream.read(buf, maxLength: size)
                if n <= 0 { break }
                data.append(buf, count: n)
            }
            return data
        }
    }

    private func makeBackend(baseUrl: String = "https://api.example.test/v1",
                             localOnly: Bool = false) -> OpenAICompatBackend {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [MockProtocol.self]
        let session = URLSession(configuration: config)
        return OpenAICompatBackend(config: .init(baseUrl: baseUrl, modelName: "test-model",
                                                apiKey: "sk-test", localOnly: localOnly),
                                   session: session)
    }

    override func tearDown() {
        MockProtocol.stub = nil
        MockProtocol.lastRequest = nil
    }

    func testSuccessfulReplyParsesContent() async throws {
        let body = """
        {"choices":[{"message":{"role":"assistant","content":"{\\"action\\":\\"done\\"}"},
        "finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}
        """
        MockProtocol.stub = .init(status: 200, body: Data(body.utf8), error: nil)
        let reply = try await makeBackend().complete(system: "s", user: "u",
                                                     temperature: 0.2, maxTokens: 512)
        XCTAssertEqual(reply.text, #"{"action":"done"}"#)
        XCTAssertEqual(reply.finishReason, "stop")
        XCTAssertEqual(reply.promptTokens, 10)

        // Request shape: Authorization header, model, both messages.
        let req = MockProtocol.lastRequest!
        XCTAssertEqual(req.value(forHTTPHeaderField: "Authorization"), "Bearer sk-test")
        XCTAssertEqual(req.value(forHTTPHeaderField: "Content-Type"), "application/json")
        let requestBody = try XCTUnwrap(MockProtocol.body(of: req), "request body missing")
        let payload = try JSONSerialization.jsonObject(with: requestBody) as! [String: Any]
        XCTAssertEqual(payload["model"] as? String, "test-model")
        XCTAssertEqual(payload["max_tokens"] as? Int, 512)
        let messages = payload["messages"] as! [[String: Any]]
        XCTAssertEqual(messages.count, 2)
        XCTAssertEqual(messages[0]["role"] as? String, "system")
        XCTAssertTrue(req.url!.absoluteString.hasSuffix("/chat/completions"))
    }

    func testHttp404MapsToReadableError() async throws {
        let body = #"{"error":{"message":"model not found"}}"#
        MockProtocol.stub = .init(status: 404, body: Data(body.utf8), error: nil)
        do {
            _ = try await makeBackend().complete(system: "s", user: "u",
                                                 temperature: 0, maxTokens: 10)
            XCTFail("expected throw")
        } catch let failure as LlmFailure {
            guard case .http(let code, let detail) = failure else { return XCTFail("\(failure)") }
            XCTAssertEqual(code, 404)
            XCTAssertTrue(detail.contains("model not found"))
            XCTAssertEqual(failure.message, "HTTP 404: model not found")
        }
    }

    func testMalformedBodyMapsToMalformed() async throws {
        MockProtocol.stub = .init(status: 200, body: Data(#"{"weird":true}"#.utf8), error: nil)
        do {
            _ = try await makeBackend().complete(system: "s", user: "u",
                                                 temperature: 0, maxTokens: 10)
            XCTFail("expected throw")
        } catch let failure as LlmFailure {
            guard case .malformed = failure else { return XCTFail("\(failure)") }
        }
    }

    func testTransportErrorMapsToUnreachable() async throws {
        MockProtocol.stub = .init(status: 0, body: Data(), error: URLError(.cannotConnectToHost))
        do {
            _ = try await makeBackend().complete(system: "s", user: "u",
                                                 temperature: 0, maxTokens: 10)
            XCTFail("expected throw")
        } catch let failure as LlmFailure {
            guard case .unreachable = failure else { return XCTFail("\(failure)") }
        }
    }

    func testLocalOnlyBlocksRemoteEndpointBeforeAnyRequest() async throws {
        MockProtocol.stub = .init(status: 200, body: Data(#"{"choices":[]}"#.utf8), error: nil)
        do {
            _ = try await makeBackend(localOnly: true).complete(system: "s", user: "u",
                                                                temperature: 0, maxTokens: 10)
            XCTFail("expected throw")
        } catch let failure as LlmFailure {
            guard case .policyBlocked(let detail) = failure else { return XCTFail("\(failure)") }
            XCTAssertTrue(detail.contains("not this device"))
        }
        XCTAssertNil(MockProtocol.lastRequest, "no bytes may leave in local-only mode")
    }

    func testLocalOnlyAllowsLoopback() async throws {
        MockProtocol.stub = .init(status: 200, body: Data(
            #"{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}"#.utf8), error: nil)
        let reply = try await makeBackend(baseUrl: "http://127.0.0.1:8080/v1",
                                         localOnly: true)
            .complete(system: "s", user: "u", temperature: 0, maxTokens: 10)
        XCTAssertEqual(reply.text, "ok")
    }

    func testEndpointClassifier() {
        XCTAssertTrue(EndpointClassifier.classify("http://127.0.0.1:8080/v1")!.isLoopback)
        XCTAssertTrue(EndpointClassifier.classify("http://localhost:11434/v1")!.isLoopback)
        XCTAssertFalse(EndpointClassifier.classify("https://api.openai.com/v1")!.isLoopback)
        XCTAssertTrue(EndpointClassifier.classify("https://api.openai.com/v1")!.isCleartext == false)
        XCTAssertNil(EndpointClassifier.classify("not a url"))
        XCTAssertNil(EndpointClassifier.classify("ftp://x.test"))
    }
    func testVisualRequestIncludesImageAndDoesNotUseAgentSchema() async throws {
        MockProtocol.stub = .init(status: 200, body: Data(#"{"choices":[{"message":{"content":"{}"}}]}"#.utf8), error: nil)
        _ = try await makeBackend().completeVisual(system: "draw", user: "look", jpeg: Data([1, 2, 3]))
        let req = try XCTUnwrap(MockProtocol.lastRequest)
        let body = try XCTUnwrap(MockProtocol.body(of: req))
        let payload = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertNil(payload["response_format"])
        let messages = try XCTUnwrap(payload["messages"] as? [[String: Any]])
        let parts = try XCTUnwrap(messages.last?["content"] as? [[String: Any]])
        let image = try XCTUnwrap(parts.last?["image_url"] as? [String: String])
        XCTAssertEqual(image["url"], "data:image/jpeg;base64,AQID")
    }

    func testVisualRequestRespectsLocalOnly() async {
        do {
            _ = try await makeBackend(localOnly: true).completeVisual(system: "x", user: "y", jpeg: Data([1]))
            XCTFail("Remote endpoint must be refused before sending camera data")
        } catch { XCTAssertNil(MockProtocol.lastRequest) }
    }
}
