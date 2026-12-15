package dev.phoneagent.llm

import dev.phoneagent.actions.Action
import dev.phoneagent.actions.ActionParser
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Gemini native provider: request shape, vision, function-call mapping into the
 * existing PhoneAgent action format, honest error surfacing, structured-output
 * fallback and audit redaction — all against a local fake (com.sun.net.httpserver
 * is not on the unit-test classpath; a BufferedReader would over-buffer the body).
 */
class GeminiBackendTest {

    /** Minimal single-threaded HTTP/1.1 server with a response queue for retries. */
    private class FakeGeminiServer : AutoCloseable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort

        @Volatile var hits = 0
        @Volatile var lastPath: String? = null
        @Volatile var lastBody: String? = null
        private val headerMap = ConcurrentHashMap<String, String>()
        fun header(name: String): String? = headerMap[name.lowercase()]

        @Volatile var respondStatus = 200
        @Volatile var respondBody =
            """{"candidates":[{"content":{"parts":[{"text":"ok"}],"role":"model"},"finishReason":"STOP"}]}"""

        private val lock = Any()
        private val queued = ArrayDeque<Pair<Int, String>>()
        fun enqueue(status: Int, body: String) = synchronized(lock) { queued.addLast(status to body) }
        private fun next(): Pair<Int, String> = synchronized(lock) {
            if (queued.isNotEmpty()) queued.removeFirst() else respondStatus to respondBody
        }

        @Volatile private var running = true
        init {
            Thread {
                while (running) {
                    try {
                        server.accept().use { socket -> handle(socket) }
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            }.apply { isDaemon = true; start() }
        }

        private fun handle(socket: java.net.Socket) {
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            // Read headers byte-wise up to \r\n\r\n (a buffered reader would eat body bytes).
            val headerBytes = ArrayList<Byte>()
            val seq = arrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
            while (true) {
                val b = input.read()
                if (b < 0) return
                headerBytes.add(b.toByte())
                if (headerBytes.size >= 4) {
                    val n = headerBytes.size
                    if (headerBytes[n - 4] == seq[0] && headerBytes[n - 3] == seq[1] &&
                        headerBytes[n - 2] == seq[2] && headerBytes[n - 1] == seq[3]
                    ) break
                }
            }
            val headerText = String(headerBytes.toByteArray(), Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            lastPath = lines.firstOrNull()?.split(" ")?.getOrNull(1)
            headerMap.clear()
            var contentLength = 0
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val name = line.substring(0, colon).trim().lowercase()
                val value = line.substring(colon + 1).trim()
                headerMap[name] = value
                if (name == "content-length") contentLength = value.toIntOrNull() ?: 0
            }
            val body = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(body, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            lastBody = String(body, 0, read, Charsets.UTF_8)
            hits++
            val (status, payload) = next()
            val reason = if (status in 200..299) "OK" else "Error"
            val bytes = payload.toByteArray(Charsets.UTF_8)
            val response = "HTTP/1.1 $status $reason\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n" +
                payload
            output.write(response.toByteArray(Charsets.UTF_8))
            output.flush()
        }

        override fun close() {
            running = false
            try {
                server.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun backend(
        server: FakeGeminiServer,
        apiKey: String? = "test-key-123",
        schemaEnabled: Boolean = false,
        toolCallsEnabled: Boolean = false,
    ) = GeminiBackend(
        baseUrl = "http://127.0.0.1:${server.port}/v1beta",
        apiKey = apiKey,
        modelName = "gemini-3.1-flash-lite",
        localOnly = false,
        schemaEnabled = schemaEnabled,
        toolCallsEnabled = toolCallsEnabled,
    )

    @Test
    fun `text request posts to generateContent with the api key header and system instruction`() = runBlocking {
        FakeGeminiServer().use { server ->
            val b = backend(server)
            val reply = b.complete(
                messages = listOf(ChatMessage.system("SYS PROMPT"), ChatMessage.user("hello")),
                temperature = 0.0,
                maxTokens = 8,
            )
            assertEquals("ok", reply.choices.first().message?.content)
            assertEquals("stop", reply.choices.first().finishReason)
            assertEquals(1, server.hits)
            assertEquals(
                "/v1beta/models/gemini-3.1-flash-lite:generateContent",
                server.lastPath,
            )
            assertEquals("test-key-123", server.header("x-goog-api-key"))
            assertNull("key must never travel as Authorization", server.header("authorization"))
            val body = server.lastBody!!
            assertTrue(body, body.contains("\"systemInstruction\""))
            assertTrue(body, body.contains("SYS PROMPT"))
            assertTrue(body, body.contains("\"role\":\"user\""))
            assertTrue(body, body.contains("hello"))
            assertEquals("prompt_only", b.lastRung)
            assertFalse(b.lastConstraintsSent)
            assertNotNull(b.lastTtfbMs)
            assertNotNull(b.lastDurationMs)
            assertNotNull(b.lastRequestHash)
            assertTrue(b.lastRequestChars > 0)
            assertTrue(
                "description ${b.description}",
                b.description.contains("gemini-3.1-flash-lite"),
            )
        }
    }

    @Test
    fun `vision request embeds the screenshot as inlineData`() = runBlocking {
        FakeGeminiServer().use { server ->
            val b = backend(server)
            val reply = b.completeVision(
                systemPrompt = "SYS",
                userPrompt = "what is on screen",
                jpegBase64 = "SU1BR0U=",
                temperature = 0.0,
                maxTokens = 8,
            )
            assertEquals("ok", reply.choices.first().message?.content)
            val body = server.lastBody!!
            assertTrue(body, body.contains("\"inlineData\""))
            assertTrue(body, body.contains("\"mimeType\":\"image/jpeg\""))
            assertTrue(body, body.contains("\"data\":\"SU1BR0U=\""))
            assertTrue(body, body.contains("what is on screen"))
            assertTrue(body, body.contains("SYS"))
        }
    }

    @Test
    fun `function call replies map into the action format ActionParser validates`() = runBlocking {
        FakeGeminiServer().use { server ->
            server.respondBody = """
                {"candidates":[{"content":{"parts":[
                  {"functionCall":{"name":"phoneagent_action","args":{"thought":"checking","action":"wait","params":{}}}},
                  {"text":"preamble the model added"}
                ],"role":"model"},"finishReason":"STOP"}],
                "usageMetadata":{"promptTokenCount":11,"candidatesTokenCount":4,"totalTokenCount":15}}
            """.trimIndent()
            val b = backend(server, toolCallsEnabled = true, schemaEnabled = true)
            val reply = b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )

            // Request: the action schema travels as functionDeclarations.parameters and
            // responseSchema is suppressed (same exclusivity rule as the OpenAI path).
            val body = server.lastBody!!
            assertTrue(body, body.contains("\"functionDeclarations\""))
            assertTrue(body, body.contains("\"phoneagent_action\""))
            assertTrue(body, body.contains("\"parameters\""))
            assertFalse(
                "tools and responseSchema must not travel together",
                body.contains("responseSchema"),
            )

            // Response: the preamble must not shadow the tool arguments — actionJsonText
            // reads content first, so content stays null when a function call arrived.
            val message = reply.choices.first().message
            assertNull(message?.content)
            assertEquals("tool_calls", reply.choices.first().finishReason)
            val raw = reply.actionJsonText()
            assertNotNull(raw)
            val parsed = ActionParser.parse(raw)
            assertTrue("expected Ok but was $parsed", parsed is ActionParser.Result.Ok)
            assertEquals(
                Action.Wait(800),
                (parsed as ActionParser.Result.Ok).value.action,
            )
            assertEquals(15, reply.usage?.totalTokens)
            assertEquals("tool_calls", b.lastRung)
            assertTrue(b.lastConstraintsSent)
        }
    }

    @Test
    fun `schema rung sends Gemini structured output with additionalProperties stripped`() = runBlocking {
        FakeGeminiServer().use { server ->
            val b = backend(server, schemaEnabled = true, toolCallsEnabled = false)
            b.complete(messages = listOf(ChatMessage.user("go")), temperature = 0.0, maxTokens = 8)
            val body = server.lastBody!!
            assertTrue(body, body.contains("\"responseMimeType\":\"application/json\""))
            assertTrue(body, body.contains("\"responseSchema\""))
            assertTrue(body, body.contains("\"enum\""))
            assertFalse(
                "Gemini's Schema has no additionalProperties",
                body.contains("additionalProperties"),
            )
            assertEquals("json_schema", b.lastRung)
            assertTrue(b.lastConstraintsSent)
        }
    }

    @Test
    fun `structured-output rejection drops only that rung and retries once`() = runBlocking {
        FakeGeminiServer().use { server ->
            server.enqueue(
                400,
                """{"error":{"code":400,"message":"Unknown name \"responseSchema\" at 'generationConfig'"}}""",
            )
            val b = backend(server, schemaEnabled = true)
            val reply = b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )
            assertEquals("ok", reply.choices.first().message?.content)
            assertEquals("two requests: reject then retry", 2, server.hits)
            val retried = server.lastBody!!
            assertFalse(retried.contains("responseSchema"))
            assertFalse(retried.contains("responseMimeType"))
            assertEquals("prompt_only", b.lastRung)
            assertFalse(b.lastConstraintsSent)
        }
    }

    @Test
    fun `provider HTTP errors surface the Gemini message without the key`() = runBlocking {
        FakeGeminiServer().use { server ->
            server.respondStatus = 401
            server.respondBody =
                """{"error":{"code":401,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""
            val b = backend(server, apiKey = "SUPER_SECRET_KEY")
            try {
                b.complete(messages = listOf(ChatMessage.user("go")), temperature = 0.0, maxTokens = 8)
                fail("expected LlmFailure.Http")
            } catch (h: LlmFailure.Http) {
                assertEquals(401, h.code)
                assertTrue(h.message!!, h.message!!.contains("API key not valid"))
                assertFalse(h.message!!, h.message!!.contains("SUPER_SECRET_KEY"))
            }
        }
    }

    @Test
    fun `missing API key fails fast with an actionable message and no request`() = runBlocking {
        FakeGeminiServer().use { server ->
            val b = backend(server, apiKey = null)
            try {
                b.complete(messages = listOf(ChatMessage.user("go")), temperature = 0.0, maxTokens = 8)
                fail("expected LlmFailure.Http")
            } catch (h: LlmFailure.Http) {
                assertEquals(401, h.code)
                assertTrue(h.message!!, h.message!!.contains("Settings"))
            }
            assertEquals("no request should leave the device", 0, server.hits)
        }
    }

    @Test
    fun `non-JSON reply is reported as malformed`() = runBlocking {
        FakeGeminiServer().use { server ->
            server.respondBody = "this is not json"
            val b = backend(server)
            try {
                b.complete(messages = listOf(ChatMessage.user("go")), temperature = 0.0, maxTokens = 8)
                fail("expected LlmFailure.Malformed")
            } catch (m: LlmFailure.Malformed) {
                assertTrue(m.message!!, m.message!!.contains("Gemini"))
            }
        }
    }

    @Test
    fun `blocked prompt is reported honestly with the block reason`() = runBlocking {
        FakeGeminiServer().use { server ->
            server.respondBody = """{"promptFeedback":{"blockReason":"SAFETY"}}"""
            val b = backend(server)
            try {
                b.complete(messages = listOf(ChatMessage.user("go")), temperature = 0.0, maxTokens = 8)
                fail("expected LlmFailure.Malformed")
            } catch (m: LlmFailure.Malformed) {
                assertTrue(m.message!!, m.message!!.contains("SAFETY"))
            }
        }
    }

    @Test
    fun `vision bodies are redacted before they reach the audit log`() = runBlocking {
        FakeGeminiServer().use { server ->
            val b = backend(server)
            val bigImage = "A".repeat(4000)
            b.completeVision(
                systemPrompt = "SYS",
                userPrompt = "go",
                jpegBase64 = bigImage,
                temperature = 0.0,
                maxTokens = 8,
            )
            val redacted = b.lastRequestBodyRedacted!!
            assertFalse(
                "base64 must not be duplicated into the audit log",
                redacted.contains(bigImage),
            )
            assertTrue(redacted, redacted.contains("<image redacted:"))
            // The hash still covers the exact bytes.
            assertNotNull(b.lastRequestHash)
        }
    }
}
