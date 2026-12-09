package dev.phoneagent.llm

import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * P2-2: the connection test uses exactly the profile values handed to it
 * (URL, model, key) and never leaks the key in failure messages (R10).
 *
 * Fake OpenAI-compatible server on 127.0.0.1 built on plain ServerSocket —
 * com.sun.net.httpserver is not on the Android unit-test compile classpath.
 */
class EndpointTesterTest {

    /** Minimal single-threaded HTTP/1.1 server: parse request, record, reply, close. */
    private class FakeOpenAiServer {
        val serverSocket: ServerSocket =
            ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = serverSocket.localPort

        @Volatile var hits = 0
        @Volatile var lastPath: String? = null
        @Volatile var lastAuth: String? = null
        @Volatile var lastBody: String? = null
        @Volatile var respondStatus = 200
        @Volatile var respondBody =
            """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""

        private val thread = Thread {
            while (!serverSocket.isClosed) {
                try {
                    val socket = serverSocket.accept()
                    handle(socket.getInputStream(), socket.getOutputStream())
                    socket.close()
                } catch (e: Exception) {
                    if (!serverSocket.isClosed) continue else break
                }
            }
        }.apply { isDaemon = true; start() }

        private fun handle(input: InputStream, out: java.io.OutputStream) {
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
            val requestLine = lines.firstOrNull() ?: return
            lastPath = requestLine.split(" ").getOrNull(1)
            var contentLength = 0
            for (line in lines.drop(1)) {
                val lower = line.lowercase()
                if (lower.startsWith("content-length:")) {
                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
                if (lower.startsWith("authorization:")) {
                    lastAuth = line.substringAfter(':').trim()
                }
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

            val payload = respondBody.toByteArray(Charsets.UTF_8)
            val statusLine = if (respondStatus == 200) "HTTP/1.1 200 OK" else "HTTP/1.1 $respondStatus Error"
            val head = (
                statusLine + "\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: ${payload.size}\r\n" +
                    "Connection: close\r\n\r\n"
                ).toByteArray(Charsets.ISO_8859_1)
            out.write(head)
            out.write(payload)
            out.flush()
        }

        fun stop() {
            try {
                serverSocket.close()
            } catch (_: Exception) {
            }
        }
    }

    private lateinit var fake: FakeOpenAiServer

    @Before
    fun startServer() {
        fake = FakeOpenAiServer()
    }

    @After
    fun stopServer() {
        fake.stop()
    }

    private fun baseUrl() = "http://127.0.0.1:${fake.port}/v1"

    @Test
    fun `test hits exactly the passed profile url model and key`() = runBlocking {
        val outcome = EndpointTester.test(
            baseUrl = baseUrl(),
            modelName = "test-model-x",
            localOnly = true,
            apiKey = "sk-test-123456",
        )
        assertTrue("expected Connected, got $outcome", outcome is EndpointTester.Outcome.Connected)
        assertEquals("ok", (outcome as EndpointTester.Outcome.Connected).reply)
        assertEquals(1, fake.hits)
        assertEquals("/v1/chat/completions", fake.lastPath)
        assertEquals("Bearer sk-test-123456", fake.lastAuth)
        assertTrue("model name must travel in the body", fake.lastBody!!.contains("test-model-x"))
    }

    @Test
    fun `no key means no authorization header`() = runBlocking {
        val outcome = EndpointTester.test(
            baseUrl = baseUrl(),
            modelName = "m",
            localOnly = true,
            apiKey = null,
        )
        assertTrue(outcome is EndpointTester.Outcome.Connected)
        assertNull(fake.lastAuth)
    }

    @Test
    fun `local-only blocks a remote url before any request leaves`() = runBlocking {
        val outcome = EndpointTester.test(
            baseUrl = "https://openrouter.ai/api/v1",
            modelName = "m",
            localOnly = true,
            apiKey = "sk-should-never-be-sent",
        )
        assertTrue(outcome is EndpointTester.Outcome.Unreachable)
        val message = (outcome as EndpointTester.Outcome.Unreachable).message
        assertTrue(
            "blocked reason mentions local-only: $message",
            message.contains("Local-only") || message.contains("local"),
        )
        assertEquals("no request may be sent", 0, fake.hits)
    }

    @Test
    fun `failure messages never contain the api key`() = runBlocking {
        fake.respondStatus = 500
        fake.respondBody = "boom"
        val outcome = EndpointTester.test(
            baseUrl = baseUrl(),
            modelName = "m",
            localOnly = true,
            apiKey = "sk-super-secret-999",
        )
        assertTrue(outcome is EndpointTester.Outcome.Unreachable)
        val message = (outcome as EndpointTester.Outcome.Unreachable).message
        assertFalse("key leaked: $message", message.contains("sk-super-secret-999"))
        assertTrue("expected HTTP failure, got: $message", message.contains("HTTP 500"))
    }

    @Test
    fun `base URL protocol routes the probe to the right backend`() {
        // Routing is a pure function of the URL — asserted without a network round-trip.
        val gemini = EndpointTester.backendFor(
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "k",
            modelName = "gemini-3.1-flash-lite",
            localOnly = false,
        )
        assertTrue(
            "expected GeminiBackend but was ${gemini::class.simpleName}",
            gemini is GeminiBackend,
        )
        val openAi = EndpointTester.backendFor(
            baseUrl = baseUrl(),
            apiKey = null,
            modelName = "m",
            localOnly = true,
        )
        assertTrue(openAi is OpenAiCompatBackend)
        // Google's own OpenAI-compat layer stays on the OpenAI protocol.
        val openAiLayer = EndpointTester.backendFor(
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            apiKey = "k",
            modelName = "m",
            localOnly = false,
        )
        assertTrue(openAiLayer is OpenAiCompatBackend)
    }
}
