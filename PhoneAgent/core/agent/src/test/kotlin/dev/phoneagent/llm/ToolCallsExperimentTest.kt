package dev.phoneagent.llm

import dev.phoneagent.actions.Action
import dev.phoneagent.actions.ActionParser
import dev.phoneagent.data.AppSettings
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2-5 — the native tool-calls experiment rung. The property that matters:
 * the DEFAULT path is byte-identical to before (no `tools` key on the wire),
 * and the experiment only changes anything when explicitly enabled.
 *
 * Fake server on a plain ServerSocket: `com.sun.net.httpserver` is not on the
 * unit-test classpath (P2-2 CI), and a BufferedReader would over-buffer the
 * request body — read bytes until the header terminator, then exactly
 * Content-Length body bytes.
 */
class ToolCallsExperimentTest {

    private class FakeOpenAiServer(responseBody: String) : AutoCloseable {
        val requestBodies = LinkedBlockingQueue<String>()
        private val server: ServerSocket = ServerSocket(0)
        val localPort: Int get() = server.localPort
        @Volatile private var running = true
        private val thread = Thread {
            try {
                while (running) {
                    val socket = server.accept()
                    socket.use { s ->
                        val input = s.getInputStream()
                        val output = s.getOutputStream()
                        val headers = StringBuilder()
                        var previous = -1
                        while (headers.length < 65536) {
                            val current = input.read()
                            if (current == -1) break
                            headers.append(current.toChar())
                            val tail = headers.length
                            if (tail >= 4 &&
                                headers[tail - 4] == '\r' && headers[tail - 3] == '\n' &&
                                headers[tail - 2] == '\r' && headers[tail - 1] == '\n'
                            ) break
                            previous = current
                        }
                        @Suppress("UNUSED_VARIABLE")
                        val ignored = previous
                        val headerText = headers.toString()
                        val length = headerText.lineSequence()
                            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                        val body = ByteArray(length)
                        var offset = 0
                        while (offset < length) {
                            val read = input.read(body, offset, length - offset)
                            if (read == -1) break
                            offset += read
                        }
                        requestBodies.add(String(body, Charsets.UTF_8))
                        val bytes = responseBody.toByteArray(Charsets.UTF_8)
                        val head = (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${bytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.US_ASCII)
                        output.write(head)
                        output.write(bytes)
                        output.flush()
                    }
                }
            } catch (_: Exception) {
                // socket closed
            }
        }.apply { isDaemon = true; start() }

        override fun close() {
            running = false
            try { server.close() } catch (_: Exception) {}
        }
    }

    private fun contentReply() = """
        {"choices":[{"message":{"role":"assistant","content":"{\"action\":\"wait\",\"params\":{}}"}}]}
    """.trimIndent()

    private fun toolCallsReply() = """
        {"choices":[{"message":{"role":"assistant","content":null,
         "tool_calls":[{"id":"c1","type":"function",
         "function":{"name":"phoneagent_action",
         "arguments":"{\"action\":\"wait\",\"params\":{}}"}}]}}]}
    """.trimIndent()

    private fun backend(
        server: FakeOpenAiServer,
        enabled: Boolean,
        schemaEnabled: Boolean = false,
    ) = OpenAiCompatBackend(
        baseUrl = "http://127.0.0.1:${server.localPort}/v1",
        apiKey = null,
        modelName = "test-model",
        localOnly = false,
        schemaEnabled = schemaEnabled,
        toolCallsEnabled = enabled,
    )

    @Test
    fun `default flag keeps tools off the wire — request is byte-identical to before`() = runBlocking {
        FakeOpenAiServer(contentReply()).use { server ->
            val b = backend(server, enabled = false)
            b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )
            val body = server.requestBodies.take()
            assertFalse("tools must be absent when the experiment is off: $body", body.contains("\"tools\""))
            assertFalse(b.lastToolCallsSent)
            assertEquals("prompt_only", b.lastRung)
        }
    }

    @Test
    fun `enabled flag attaches tools with the action function and reports rung tool_calls`() = runBlocking {
        FakeOpenAiServer(contentReply()).use { server ->
            val b = backend(server, enabled = true)
            b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )
            val body = server.requestBodies.take()
            assertTrue("tools present: $body", body.contains("\"tools\""))
            assertTrue("action function named: $body", body.contains("phoneagent_action"))
            assertTrue(b.lastToolCallsSent)
            assertEquals("tool_calls", b.lastRung)
        }
    }

    @Test
    fun `vision requests carry tools too when enabled (screenshot steps are the normal path)`() = runBlocking {
        FakeOpenAiServer(contentReply()).use { server ->
            val b = backend(server, enabled = true)
            b.completeVision(
                systemPrompt = "sys",
                userPrompt = "go",
                jpegBase64 = "AAAA",
                temperature = 0.0,
                maxTokens = 8,
            )
            val body = server.requestBodies.take()
            assertTrue("tools in vision body: $body", body.contains("\"tools\""))
        }
    }

    @Test
    fun `tool_calls response deserializes and the parser sees function arguments`() = runBlocking {
        FakeOpenAiServer(toolCallsReply()).use { server ->
            val b = backend(server, enabled = true)
            val reply = b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )
            assertEquals(
                "{\"action\":\"wait\",\"params\":{}}",
                reply.actionJsonText()
            )
        }
    }

    @Test
    fun `plain content still wins when present (no behavior change for normal replies)`() = runBlocking {
        FakeOpenAiServer(contentReply()).use { server ->
            val b = backend(server, enabled = false)
            val reply = b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )
            assertEquals("{\"action\":\"wait\",\"params\":{}}", reply.actionJsonText())
        }
    }

    @Test
    fun `experiment flag defaults to off`() {
        assertFalse(AppSettings().toolCallsExperiment)
    }

    // ---------------------------------------------------- Groq HTTP 400 regression
    // "json mode cannot be combined with tool/function calling" — the tools[] rung
    // must omit response_format; without tools the json_schema rung stays.

    @Test
    fun `groq json mode conflict - tools enabled omits response_format from the wire`() = runBlocking {
        FakeOpenAiServer(contentReply()).use { server ->
            // The failing setup: schemaConstrained default ON + toolCallsExperiment ON.
            val b = backend(server, enabled = true, schemaEnabled = true)
            b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )
            val body = server.requestBodies.take()
            assertTrue("tools must still go out: $body", body.contains("\"tools\""))
            assertTrue("action function named: $body", body.contains("phoneagent_action"))
            assertFalse(
                "response_format must not be combined with tools (Groq HTTP 400): $body",
                body.contains("\"response_format\""),
            )
            // Audit honesty: the schema still travelled (inside tools[].function.parameters).
            assertTrue(b.lastToolCallsSent)
            assertEquals("tool_calls", b.lastRung)
            assertTrue(b.lastConstraintsSent)
        }
    }

    @Test
    fun `without tools the json_schema response_format is retained (llama cpp default path)`() = runBlocking {
        FakeOpenAiServer(contentReply()).use { server ->
            val b = backend(server, enabled = false, schemaEnabled = true)
            b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )
            val body = server.requestBodies.take()
            assertTrue("response_format must stay when no tools: $body", body.contains("\"response_format\""))
            assertTrue("json_schema rung: $body", body.contains("json_schema"))
            assertTrue("action schema name: $body", body.contains("phoneagent_action"))
            assertFalse("no tools key without the experiment: $body", body.contains("\"tools\""))
            assertTrue(b.lastConstraintsSent)
            assertEquals("json_schema", b.lastRung)
        }
    }

    @Test
    fun `vision with tools also omits response_format (screenshot path hits groq too)`() = runBlocking {
        FakeOpenAiServer(contentReply()).use { server ->
            val b = backend(server, enabled = true, schemaEnabled = true)
            b.completeVision(
                systemPrompt = "sys",
                userPrompt = "go",
                jpegBase64 = "AAAA",
                temperature = 0.0,
                maxTokens = 8,
            )
            val body = server.requestBodies.take()
            assertTrue("tools in vision body: $body", body.contains("\"tools\""))
            assertFalse(
                "response_format must not be combined with tools: $body",
                body.contains("\"response_format\""),
            )
        }
    }

    // ---------------------------------------------------- tool_calls → PhoneAgent action

    @Test
    fun `tool_calls response converts into a PhoneAgent action through ActionParser`() = runBlocking {
        FakeOpenAiServer(toolCallsReply()).use { server ->
            val b = backend(server, enabled = true)
            val reply = b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )
            val call = reply.choices.first().message?.toolCalls?.first()
            assertEquals("phoneagent_action", call?.function?.name)
            val raw = reply.actionJsonText()
            val parsed = ActionParser.parse(raw)
            assertTrue("expected Ok but was $parsed", parsed is ActionParser.Result.Ok)
            val action = (parsed as ActionParser.Result.Ok).value.action
            assertEquals(Action.Wait(800), action)
        }
    }

    @Test
    fun `action json prefers the tool call naming phoneagent_action when several arrive`() = runBlocking {
        val multi = """{"choices":[{"message":{"role":"assistant","content":null,
         "tool_calls":[
          {"id":"c1","type":"function",
           "function":{"name":"decoy_tool","arguments":"{\"action\":\"done\",\"params\":{\"summary\":\"decoy\"}}"}} ,
          {"id":"c2","type":"function",
           "function":{"name":"phoneagent_action","arguments":"{\"action\":\"wait\",\"params\":{}}"}}]}}]}""".trimIndent()
        FakeOpenAiServer(multi).use { server ->
            val b = backend(server, enabled = true)
            val reply = b.complete(
                messages = listOf(ChatMessage.user("go")),
                temperature = 0.0,
                maxTokens = 8,
            )
            assertEquals(
                "the hallucinated decoy_tool call must not drive the agent",
                "{\"action\":\"wait\",\"params\":{}}",
                reply.actionJsonText(),
            )
        }
    }
}
