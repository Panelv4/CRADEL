package dev.phoneagent.llm

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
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
 * Runs against a local fake OpenAI-compatible server on 127.0.0.1.
 */
class EndpointTesterTest {

    private lateinit var server: HttpServer
    @Volatile private var hits = 0
    @Volatile private var lastPath: String? = null
    @Volatile private var lastAuth: String? = null
    @Volatile private var lastBody: String? = null
    @Volatile private var respondStatus = 200
    @Volatile private var respondBody =
        """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""

    @Before
    fun startServer() {
        hits = 0
        respondStatus = 200
        respondBody = """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            hits++
            lastPath = exchange.requestURI.path
            lastAuth = exchange.requestHeaders.getFirst("Authorization")
            lastBody = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val bytes = respondBody.toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(respondStatus, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    private fun baseUrl() = "http://127.0.0.1:${server.address.port}/v1"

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
        assertEquals(1, hits)
        assertEquals("/v1/chat/completions", lastPath)
        assertEquals("Bearer sk-test-123456", lastAuth)
        assertTrue("model name must travel in the body", lastBody!!.contains("test-model-x"))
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
        assertNull(lastAuth)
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
        assertTrue("blocked reason mentions local-only: $message",
            message.contains("Local-only") || message.contains("local"))
        assertEquals("no request may be sent", 0, hits)
    }

    @Test
    fun `failure messages never contain the api key`() = runBlocking {
        respondStatus = 500
        respondBody = "boom"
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
}
