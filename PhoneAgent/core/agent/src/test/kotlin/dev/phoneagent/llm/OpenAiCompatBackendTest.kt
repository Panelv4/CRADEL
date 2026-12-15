package dev.phoneagent.llm

import dev.phoneagent.actions.ActionParser
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Transport-level tests against a real loopback socket — no mocking library, no new
 * dependencies. They cover: metrics (TTFB/duration), grammar capability fallback,
 * dead-endpoint classification, and coroutine cancellation actually aborting the call.
 */
class OpenAiCompatBackendTest {

    // ------------------------------------------------------------------ helpers

    private fun readRequestBody(sock: Socket): String {
        val inp = sock.getInputStream()
        val out = StringBuilder()
        val buf = ByteArray(8192)
        while (!out.contains("\r\n\r\n")) {
            val n = inp.read(buf)
            if (n < 0) break
            out.append(String(buf, 0, n, Charsets.ISO_8859_1))
        }
        val headerEnd = out.indexOf("\r\n\r\n")
        if (headerEnd < 0) return out.toString()
        val headers = out.substring(0, headerEnd)
        val contentLength = headers.lineSequence()
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        var body = out.substring(headerEnd + 4)
        while (body.toByteArray(Charsets.ISO_8859_1).size < contentLength) {
            val n = inp.read(buf)
            if (n < 0) break
            body += String(buf, 0, n, Charsets.ISO_8859_1)
        }
        return body
    }

    private fun respond(sock: Socket, code: Int, body: String) {
        val reason = if (code == 200) "OK" else "Bad Request"
        val bytes = body.toByteArray(Charsets.UTF_8)
        val payload = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n" + body
        sock.getOutputStream().write(payload.toByteArray(Charsets.ISO_8859_1))
        sock.getOutputStream().flush()
    }

    private fun jsonReply(content: String): String {
        val escaped = content.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{"choices":[{"index":0,"message":{"role":"assistant","content":"$escaped"}}],""" +
            """"usage":{"prompt_tokens":12,"completion_tokens":6,"total_tokens":18}}"""
    }

    private fun startServer(handler: (Int, Socket) -> Unit): ServerSocket {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val thread = Thread {
            var index = 0
            try {
                while (!server.isClosed) {
                    val sock = server.accept()
                    val i = index++
                    try {
                        handler(i, sock)
                    } finally {
                        runCatching { sock.close() }
                    }
                }
            } catch (_: Exception) {
                // server closed
            }
        }
        thread.isDaemon = true
        thread.start()
        return server
    }

    private fun backendTo(
        server: ServerSocket,
        grammar: String? = null,
        schemaEnabled: Boolean = true,
        apiKey: String? = null
    ) = OpenAiCompatBackend(
        baseUrl = "http://127.0.0.1:${server.localPort}/v1",
        apiKey = apiKey,
        modelName = "test-model",
        localOnly = true,
        grammar = grammar,
        schemaEnabled = schemaEnabled,
        readTimeoutMs = 30_000
    )

    // ------------------------------------------------------------------ tests

    @Test
    fun `successful request parses the reply and records transport metrics`() {
        val server = startServer { _, sock ->
            readRequestBody(sock)
            respond(sock, 200, jsonReply("hello"))
        }
        try {
            val backend = backendTo(server)
            val reply = runBlocking { backend.complete(listOf(ChatMessage.user("hi"))) }
            assertEquals("hello", reply.choices.first().message?.content)
            assertEquals(6, reply.usage?.completionTokens)
            assertTrue("ttfb should be measured", backend.lastTtfbMs != null)
            assertTrue("duration should be measured", backend.lastDurationMs != null)
            assertTrue(backend.lastTtfbMs!! >= 0)
            assertTrue(backend.lastDurationMs!! >= 0)
        } finally {
            server.close()
        }
    }

    // ---------------------------------------------------- P7 (privacy) tests

    @Test
    fun `a real api key travels only in the header — never in the body or its redacted audit copy (P7)`() {
        val secret = "sk-SECRET-VALUE-DO-NOT-LOG"
        val wireBody = java.util.concurrent.atomic.AtomicReference("")
        val server = startServer { _, sock ->
            wireBody.set(readRequestBody(sock))
            respond(sock, 200, jsonReply("ok"))
        }
        try {
            val backend = backendTo(server, apiKey = secret)
            runBlocking { backend.complete(listOf(ChatMessage.user("hi"))) }
            // The bytes on the wire must not carry the credential…
            assertFalse("wire body must not carry the key", wireBody.get().contains(secret))
            assertFalse(wireBody.get().contains("Bearer"))
            // …and neither may the redacted copy the audit log persists.
            val redacted = backend.lastRequestBodyRedacted
            assertTrue("body captured", redacted != null)
            assertFalse(redacted!!.contains(secret))
            assertFalse(redacted.contains("Bearer"))
            assertFalse(redacted.contains("Authorization"))
        } finally {
            server.close()
        }
    }

    @Test
    fun `every image data-url in the body is redacted, not only the first (P7)`() {
        val png = "data:image/png;base64,QUJDRA=="
        val jpg = "data:image/jpeg;base64,SERVBVI="
        val server = startServer { _, sock ->
            readRequestBody(sock)
            respond(sock, 200, jsonReply("ok"))
        }
        try {
            val backend = backendTo(server)
            runBlocking {
                backend.complete(
                    listOf(ChatMessage.user("first $png second $jpg third $png"))
                )
            }
            val redacted = backend.lastRequestBodyRedacted!!
            assertFalse("no data-url may survive: $redacted", redacted.contains("data:image"))
            assertFalse(redacted.contains("QUJDRA=="))
            assertFalse(redacted.contains("SERVBVI="))
            // Three occurrences were in the body; all three must be replaced.
            assertEquals(3, Regex("<image redacted:").findAll(redacted).count())
        } finally {
            server.close()
        }
    }

    @Test
    fun `redacted body size is bounded even for huge payloads (P7)`() {
        val server = startServer { _, sock ->
            readRequestBody(sock)
            respond(sock, 200, jsonReply("ok"))
        }
        try {
            val backend = backendTo(server)
            runBlocking { backend.complete(listOf(ChatMessage.user("x".repeat(50_000)))) }
            val redacted = backend.lastRequestBodyRedacted!!
            // Contract: MAX_REDACTED_BODY_CHARS (32_000) + truncation marker.
            assertTrue("ended with marker: …${redacted.takeLast(20)}", redacted.endsWith("...[truncated]"))
            assertTrue("length ${redacted.length} must stay bounded", redacted.length <= 32_000 + 14)
        } finally {
            server.close()
        }
    }

    @Test
    fun `kv-cache timings parse when present and stay null when absent (P4)`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val with = json.decodeFromString(
            ChatCompletionResponse.serializer(),
            """{"choices":[],"timings":{"prompt_n":100,"prompt_ms":50.5,""" +
                """"predicted_n":5,"predicted_ms":20.0,"cached_n":64,"cached_ms":8.5}}"""
        )
        assertEquals(64L, with.timings?.cachedN)
        assertEquals(8.5, with.timings?.cachedMs)

        // Older llama.cpp / other providers omit the fields — they must stay null
        // (unmeasured), never defaulted to zero-as-if-measured.
        val without = json.decodeFromString(
            ChatCompletionResponse.serializer(),
            """{"choices":[],"timings":{"prompt_n":100,"prompt_ms":50.5,"predicted_n":5,"predicted_ms":20.0}}"""
        )
        assertEquals(null, without.timings?.cachedN)
        assertEquals(null, without.timings?.cachedMs)
    }

    @Test
    fun `grammar rejection falls back to an unconstrained request`() {
        val bodies = mutableListOf<String>()
        val server = startServer { index, sock ->
            val body = readRequestBody(sock)
            synchronized(bodies) { bodies.add(body) }
            if (index == 0) {
                respond(
                    sock, 400,
                    """{"error":{"message":"Unknown parameter: 'grammar' is not supported."}}"""
                )
            } else {
                respond(sock, 200, jsonReply("ok"))
            }
        }
        try {
            val backend = backendTo(server, grammar = ActionGrammar.GBNF)
            val reply = runBlocking { backend.complete(listOf(ChatMessage.user("hi"))) }
            assertEquals("ok", reply.choices.first().message?.content)
            assertEquals(2, bodies.size)
            assertTrue("first request carried the grammar", bodies[0].contains("\"grammar\""))
            assertFalse("second request dropped it", bodies[1].contains("\"grammar\""))
        } finally {
            server.close()
        }
    }

    @Test
    fun `dead endpoint is unreachable, not malformed`() {
        val probe = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val deadPort = probe.localPort
        probe.close()
        val backend = OpenAiCompatBackend(
            baseUrl = "http://127.0.0.1:$deadPort/v1",
            apiKey = null,
            modelName = "test-model",
            localOnly = true,
            readTimeoutMs = 5_000
        )
        try {
            runBlocking { backend.complete(listOf(ChatMessage.user("hi"))) }
            fail("expected LlmFailure.Unreachable")
        } catch (e: LlmFailure.Unreachable) {
            assertTrue(e.message!!.contains("Could not reach"))
        } catch (e: Exception) {
            fail("expected Unreachable, got ${e::class.simpleName}: ${e.message}")
        }
    }

    @Test
    fun `cancelling the coroutine aborts the in-flight HTTP call promptly`() {
        val latch = CountDownLatch(1)
        val server = startServer { _, sock ->
            readRequestBody(sock)
            latch.countDown()
            // Hold the connection open; only cancellation (not the response) ends this.
            try {
                Thread.sleep(30_000)
            } catch (_: InterruptedException) {
                // interrupted on close
            }
        }
        try {
            val backend = backendTo(server)
            val startedAt = System.nanoTime()
            runBlocking {
                val job = launch {
                    runCatching { backend.complete(listOf(ChatMessage.user("hi"))) }
                }
                // Wait until the request is genuinely in flight, then cancel.
                latch.await(5, TimeUnit.SECONDS)
                job.cancelAndJoin()
            }
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            assertTrue(
                "cancellation took ${elapsedMs}ms — the HTTP call was not cancelled",
                elapsedMs < 10_000
            )
        } finally {
            server.close()
        }
    }

    @Test
    fun `timeout and refusal give distinct actionable advice`() {
        val timeout = OpenAiCompatBackend.unreachableHint(
            "http://127.0.0.1:8080/v1",
            java.net.SocketTimeoutException("read timed out")
        )
        assertTrue(timeout.contains("did not respond"))
        assertTrue(timeout.contains("Settings"))

        val refused = OpenAiCompatBackend.unreachableHint(
            "http://127.0.0.1:8080/v1",
            java.net.ConnectException("Connection refused")
        )
        assertTrue(refused.contains("Could not reach"))
        assertFalse(refused.contains("did not respond"))
    }

    @Test
    fun `grammar field is omitted from the wire when null`() {
        val json = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            explicitNulls = false
        }
        val messages = listOf(ChatMessage.user("hi"))
        val withGrammar = json.encodeToString(
            ChatCompletionRequest.serializer(),
            ChatCompletionRequest(model = "m", messages = messages, grammar = ActionGrammar.GBNF)
        )
        assertTrue(withGrammar.contains("\"grammar\""))
        assertTrue(withGrammar.contains("root"))

        val without = json.encodeToString(
            ChatCompletionRequest.serializer(),
            ChatCompletionRequest(model = "m", messages = messages)
        )
        assertFalse(without.contains("\"grammar\""))
    }

    @Test
    fun `unsupported-grammar messages are recognised`() {
        assertTrue(ActionGrammar.looksUnsupported("Unknown parameter: 'grammar'"))
        assertTrue(ActionGrammar.looksUnsupported("unknown field: grammar"))
        assertFalse(ActionGrammar.looksUnsupported("context length exceeded"))
    }

    @Test
    fun `tool-contract 400 messages from device recordings are recognised`() {
        assertTrue(
            ActionGrammar.looksToolContractError(
                "Tool choice is none, but model called a tool",
            ),
        )
        assertTrue(
            ActionGrammar.looksToolContractError(
                "attempted to call tool 'json' which was not in request.tools",
            ),
        )
        assertFalse(ActionGrammar.looksToolContractError("context length exceeded"))
        assertFalse(ActionGrammar.looksUnsupported("Tool choice is none, but model called a tool"))
    }

    @Test
    fun `response_format json schema is serialized alongside grammar`() {
        val json = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            explicitNulls = false
        }
        val messages = listOf(ChatMessage.user("hi"))
        val withBoth = json.encodeToString(
            ChatCompletionRequest.serializer(),
            ChatCompletionRequest(
                model = "m",
                messages = messages,
                grammar = ActionGrammar.GBNF,
                responseFormat = ActionJsonSchema.responseFormat()
            )
        )
        assertTrue(withBoth.contains("\"response_format\""))
        assertTrue(withBoth.contains("phoneagent_action"))
        assertTrue(withBoth.contains("\"enum\""))
        assertTrue(withBoth.contains("open_app"))
        assertTrue(withBoth.contains("\"grammar\""))
        assertTrue(withBoth.contains("required"))

        val plain = json.encodeToString(
            ChatCompletionRequest.serializer(),
            ChatCompletionRequest(model = "m", messages = messages)
        )
        assertFalse(plain.contains("\"response_format\""))
        assertFalse(plain.contains("\"grammar\""))
    }

    @Test
    fun `json schema is valid json with the full action enum`() {
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(
            ActionJsonSchema.SCHEMA_JSON
        ).jsonObject
        val props = parsed["properties"]!!.jsonObject
        assertTrue(props.containsKey("action"))
        assertTrue(props.containsKey("params"))
        val enumValues = props["action"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(ActionParser.ACTION_NAMES, enumValues)
        val required = parsed["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("action", "params"), required)
    }

    @Test
    fun `response_format rejections are recognised for fallback`() {
        assertTrue(ActionGrammar.looksUnsupported("Unknown parameter: 'response_format'"))
        assertTrue(ActionGrammar.looksUnsupported("unknown field: response_format"))
        assertTrue(ActionGrammar.looksUnsupported("response_format is not supported"))
        assertFalse(ActionGrammar.looksUnsupported("context length exceeded"))
    }

    @Test
    fun `response_format schema is sent even when grammar is off`() {
        // Regression for the device incident: the schema used to be gated on the opt-in
        // grammar (null by default), so requests went out with NO constraints at all.
        val bodies = mutableListOf<String>()
        val server = startServer { _, sock ->
            val body = readRequestBody(sock)
            synchronized(bodies) { bodies.add(body) }
            respond(
                sock, 200,
                """{"choices":[{"index":0,"message":{"role":"assistant","content":"hi"},"""
                    + """"finish_reason":"stop"}],"""
                    + """"usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}"""
            )
        }
        try {
            val backend = backendTo(server, grammar = null)
            val reply = runBlocking { backend.complete(listOf(ChatMessage.user("hi"))) }
            assertEquals("hi", reply.choices.first().message?.content)
            assertEquals(1, bodies.size)
            val body = bodies[0]
            assertTrue("schema must be on the wire", body.contains("\"response_format\""))
            assertTrue(body.contains("phoneagent_action"))
            assertTrue("action enum must be present", body.contains("open_app"))
            assertTrue("required must be present", body.contains("required"))
            assertFalse("grammar stays off when not opted in", body.contains("\"grammar\""))
            assertTrue(backend.lastConstraintsSent)
            assertEquals("stop", backend.lastFinishReason)
        } finally {
            server.close()
        }
    }

    @Test
    fun `schema rung can be disabled for the constraint matrix without touching grammar`() {
        // E2 matrix: grammar-only requests must not smuggle a response_format along.
        val bodies = mutableListOf<String>()
        val server = startServer { _, sock ->
            val body = readRequestBody(sock)
            synchronized(bodies) { bodies.add(body) }
            respond(sock, 200, jsonReply("""{"action":"done","params":{"summary":"x"}}"""))
        }
        try {
            val backend = backendTo(server, grammar = ActionGrammar.GBNF, schemaEnabled = false)
            runBlocking { backend.complete(listOf(ChatMessage.user("hi"))) }
            val body = bodies.single()
            assertTrue("grammar stays when it is the chosen rung", body.contains("\"grammar\""))
            assertFalse("schema must be off when schemaEnabled=false", body.contains("response_format"))
            assertEquals("grammar", backend.lastRung)
            assertTrue(backend.lastConstraintsSent) // the grammar rung counts as constrained
        } finally {
            server.close()
        }
    }

    @Test
    fun `request body is stored redacted with a hash and size`() {
        val bodies = mutableListOf<String>()
        val server = startServer { _, sock ->
            val body = readRequestBody(sock)
            synchronized(bodies) { bodies.add(body) }
            respond(sock, 200, jsonReply("ok"))
        }
        try {
            val backend = backendTo(server)
            runBlocking {
                backend.completeVision(
                    systemPrompt = "system rules",
                    userPrompt = "look at the screen",
                    jpegBase64 = "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVphYmNk",
                    temperature = 0.1,
                    maxTokens = 64
                )
            }
            val redacted = backend.lastRequestBodyRedacted
            assertTrue("body captured", redacted != null)
            // Messages stay verbatim for diagnosis…
            assertTrue(redacted!!.contains("system rules"))
            assertTrue(redacted.contains("look at the screen"))
            // …the bulk image payload does not.
            assertFalse(redacted.contains("QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVphYmNk"))
            assertTrue(redacted.contains("<image redacted:"))
            // Identity of the exact bytes (including the image) + size.
            assertEquals(16, backend.lastRequestHash!!.length)
            assertTrue(backend.lastRequestChars > redacted.length)
            // And no credentials ever appear (Authorization is a header, not body content).
            assertFalse(redacted.contains("Authorization"))
            assertFalse(redacted.contains("Bearer"))
        } finally {
            server.close()
        }
    }

    @Test
    fun `response_format400 drops only the schema and retries`() {
        val bodies = mutableListOf<String>()
        val server = startServer { index, sock ->
            val body = readRequestBody(sock)
            synchronized(bodies) { bodies.add(body) }
            if (index == 0) {
                respond(
                    sock, 400,
                    """{"error":{"message":"Unknown parameter: 'response_format'"}}"""
                )
            } else {
                respond(sock, 200, jsonReply("ok"))
            }
        }
        try {
            val backend = backendTo(server, grammar = null)
            val reply = runBlocking { backend.complete(listOf(ChatMessage.user("hi"))) }
            assertEquals("ok", reply.choices.first().message?.content)
            assertEquals(2, bodies.size)
            assertTrue(bodies[0].contains("\"response_format\""))
            assertFalse("second request must drop the schema", bodies[1].contains("\"response_format\""))
            assertFalse(backend.lastConstraintsSent)
        } finally {
            server.close()
        }
    }

    @Test
    fun `response_format500 (thinking builds before 31374) also falls back`() {
        val bodies = mutableListOf<String>()
        val server = startServer { index, sock ->
            val body = readRequestBody(sock)
            synchronized(bodies) { bodies.add(body) }
            if (index == 0) {
                respond(
                    sock, 500,
                    """{"error":{"message":"failed to apply response_format with thinking enabled"}}"""
                )
            } else {
                respond(sock, 200, jsonReply("ok"))
            }
        }
        try {
            val backend = backendTo(server, grammar = null)
            val reply = runBlocking { backend.complete(listOf(ChatMessage.user("hi"))) }
            assertEquals("ok", reply.choices.first().message?.content)
            assertEquals(2, bodies.size)
            assertTrue(bodies[0].contains("\"response_format\""))
            assertFalse(bodies[1].contains("\"response_format\""))
        } finally {
            server.close()
        }
    }


    @Test
    fun `tool choice is none 400 retries without tools as content JSON`() {
        val bodies = mutableListOf<String>()
        val server = startServer { index, sock ->
            val body = readRequestBody(sock)
            synchronized(bodies) { bodies.add(body) }
            if (index == 0) {
                respond(
                    sock, 400,
                    """{"error":{"message":"Tool choice is none, but model called a tool"}}"""
                )
            } else {
                respond(
                    sock, 200,
                    jsonReply("""{"intent":"conversation","reply":"Hi.","task":""}""")
                )
            }
        }
        try {
            val backend = backendTo(server, grammar = null, schemaEnabled = false)
            val reply = runBlocking { backend.complete(listOf(ChatMessage.user("hey"))) }
            assertTrue(reply.choices.first().message?.content?.contains("Hi") == true)
            assertEquals(2, bodies.size)
            assertFalse("chat path must not send tools[]", bodies[0].contains("\"tools\""))
            assertTrue(
                "retry must forbid tool calls",
                bodies[1].contains("Do not call tools"),
            )
            assertFalse(bodies[1].contains("\"tools\""))
        } finally {
            server.close()
        }
    }

    @Test
    fun `missing json tool 400 retries without tools as content JSON`() {
        val bodies = mutableListOf<String>()
        val server = startServer { index, sock ->
            val body = readRequestBody(sock)
            synchronized(bodies) { bodies.add(body) }
            if (index == 0) {
                respond(
                    sock, 400,
                    """{"error":{"message":"attempted to call tool 'json' which was not in request.tools"}}"""
                )
            } else {
                respond(sock, 200, jsonReply("""{"intent":"conversation","reply":"Okay.","task":""}"""))
            }
        }
        try {
            val backend = backendTo(server, grammar = null, schemaEnabled = false)
            val reply = runBlocking { backend.complete(listOf(ChatMessage.user("hey"))) }
            assertTrue(reply.choices.first().message?.content?.contains("Okay") == true)
            assertEquals(2, bodies.size)
            assertTrue(bodies[1].contains("Do not call tools"))
            assertFalse(bodies[1].contains("\"tools\""))
        } finally {
            server.close()
        }
    }
}
