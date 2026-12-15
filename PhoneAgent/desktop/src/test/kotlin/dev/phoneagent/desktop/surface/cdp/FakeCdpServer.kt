package dev.phoneagent.desktop.surface.cdp

import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * In-process CDP endpoint for tests: serves `/json/list` discovery and one
 * page WebSocket that speaks just enough DevTools to drive [CdpSurface].
 * Hand-rolled RFC 6455 framing keeps the test free of extra dependencies
 * (Phase C rule: no new Gradle deps beyond the version-catalog aliases).
 *
 * Not a product surface — test fixture only.
 */
class FakeCdpServer(
    /** What Runtime.evaluate returns for the observation script. */
    var observeJson: String = DEFAULT_OBSERVE_JSON,
) {
    private val serverSocket: ServerSocket = ServerSocket().apply {
        bind(java.net.InetSocketAddress("127.0.0.1", 0))
    }
    private val running = java.util.concurrent.atomic.AtomicBoolean(true)

    val port: Int get() = serverSocket.localPort
    val baseUrl: String get() = "http://127.0.0.1:$port"
    val wsUrl: String get() = "ws://127.0.0.1:$port/devtools/page/fake-page-1"

    /** Every Input.dispatchMouseEvent seen, as its params. */
    val mouseEvents = CopyOnWriteArrayList<Map<String, String>>()
    /** Every Input.insertText payload. */
    val insertedText = CopyOnWriteArrayList<String>()
    /** Every Runtime.evaluate expression (observation script included). */
    val evaluations = CopyOnWriteArrayList<String>()
    /** Every Page.navigate url. */
    val navigations = CopyOnWriteArrayList<String>()

    private val thread = Thread({
        while (running.get()) {
            val sock = runCatching { serverSocket.accept() }.getOrNull() ?: break
            Thread { runCatching { handle(sock) } }.apply { isDaemon = true }.start()
        }
    }, "fake-cdp-accept").apply { isDaemon = true; start() }

    fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
    }

    // ------------------------------------------------------------- connection

    private fun handle(sock: Socket) {
        sock.use { s ->
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()
            val requestLine = readLine(input) ?: return
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: return
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] =
                        line.substring(idx + 1).trim()
                }
            }
            val target = requestLine.split(" ").getOrNull(1) ?: return
            val wsKey = headers["sec-websocket-key"]
            if (wsKey != null) {
                writeUpgrade(output, wsKey)
                wsLoop(input, output)
                return
            }
            if (target.startsWith("/json/list")) {
                val body = buildString {
                    append("[{\"type\":\"page\",\"id\":\"fake-page-1\",")
                    append("\"title\":\"Fake\",\"url\":\"http://shop.local/\",")
                    append("\"webSocketDebuggerUrl\":\"")
                    append(wsUrl)
                    append("\"}]")
                }.toByteArray()
                output.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                        .toByteArray(),
                )
                output.write(body)
                output.flush()
                return
            }
            output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
            output.flush()
        }
    }

    private fun wsLoop(input: BufferedInputStream, output: OutputStream) {
        while (running.get()) {
            val payload = readTextFrame(input) ?: return
            val id = extractId(payload)
            val method = extractString(payload, "method") ?: continue
            val params = payload
            when (method) {
                "Runtime.evaluate" -> {
                    val expr = extractNested(payload, "expression") ?: ""
                    evaluations += expr
                    val value =
                        if (expr.contains("location.href") || expr.contains("getBoundingClientRect")) {
                            observeJson
                        } else {
                            "ok"
                        }
                    writeText(
                        output,
                        buildJsonObject {
                            put("id", id)
                            put(
                                "result",
                                buildJsonObject {
                                    put(
                                        "result",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("value", value)
                                        },
                                    )
                                },
                            )
                        }.toString(),
                    )
                }
                "Input.dispatchMouseEvent" -> {
                    val map = mapOf(
                        "type" to (extractString(params, "type") ?: ""),
                        "x" to (extractNested(params, "x") ?: "0"),
                        "y" to (extractNested(params, "y") ?: "0"),
                        "deltaX" to (extractNested(params, "deltaX") ?: "0"),
                        "deltaY" to (extractNested(params, "deltaY") ?: "0"),
                    )
                    mouseEvents += map
                    writeText(output, ok(id))
                }
                "Input.insertText" -> {
                    insertedText += extractNested(payload, "text") ?: ""
                    writeText(output, ok(id))
                }
                "Input.dispatchKeyEvent" -> writeText(output, ok(id))
                "Page.navigate" -> {
                    navigations += extractNested(payload, "url") ?: ""
                    writeText(output, ok(id))
                }
                else -> writeText(output, ok(id))
            }
        }
    }

    private fun ok(id: Long): String =
        buildJsonObject { put("id", id); put("result", buildJsonObject { }) }.toString()

    // ------------------------------------------------------------ json crumbs

    /** Minimal extraction without a JSON dependency in the hot path. */
    private fun extractId(payload: String): Long =
        Regex("\"id\"\\s*:\\s*(\\d+)").find(payload)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

    private fun extractString(payload: String, key: String): String? =
        Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(payload)?.groupValues?.get(1)

    private fun extractNested(payload: String, key: String): String? =
        extractString(payload, key)
            ?: Regex("\"$key\"\\s*:\\s*(-?\\d+)").find(payload)?.groupValues?.get(1)

    // ---------------------------------------------------------------- framing

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
    }

    private fun readTextFrame(input: BufferedInputStream): String? {
        val b0 = input.read()
        if (b0 == -1) return null
        val b1 = input.read()
        if (b1 == -1) return null
        val opcode = b0 and 0x0f
        val masked = (b1 and 0x80) != 0
        var len = (b1 and 0x7f).toLong()
        if (len == 126L) {
            len = ((input.read() shl 8) or input.read()).toLong()
        } else if (len == 127L) {
            len = 0
            repeat(8) { len = (len shl 8) or input.read().toLong() }
        }
        val maskKey = if (masked) ByteArray(4).also { input.readNBytes(it, 0, 4) } else null
        val payload = ByteArray(len.toInt().coerceAtMost(1 shl 20))
        var read = 0
        while (read < payload.size) {
            val n = input.read(payload, read, payload.size - read)
            if (n == -1) break
            read += n
        }
        if (opcode == 0x8) return null // close
        if (opcode == 0x9) return ""   // ping: ignore (tests do not send pings)
        maskKey?.let { key ->
            for (i in 0 until read) {
                payload[i] = (payload[i].toInt() xor key[i and 3].toInt()).toByte()
            }
        }
        return String(payload, 0, read, Charsets.UTF_8)
    }

    private fun writeText(output: OutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        output.write(0x81)
        if (bytes.size < 126) {
            output.write(bytes.size)
        } else {
            output.write(126)
            output.write((bytes.size shr 8) and 0xff)
            output.write(bytes.size and 0xff)
        }
        output.write(bytes)
        output.flush()
    }

    private fun writeUpgrade(output: OutputStream, wsKey: String) {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
        val accept = Base64.getEncoder().encodeToString(digest)
        output.write(
            ("HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(),
        )
        output.flush()
    }

    companion object {
        /** A four-node checkout page: text input, password input, button, link. */
        val DEFAULT_OBSERVE_JSON: String = """
            {"url":"http://shop.local/checkout","title":"Checkout","host":"shop.local","nodes":[
              {"role":"input","label":"Card number","x":100,"y":100,"w":300,"h":40,"sensitive":false,"editable":true,"scrollable":false},
              {"role":"input","label":"Password","x":100,"y":160,"w":300,"h":40,"sensitive":true,"editable":true,"scrollable":false},
              {"role":"button","label":"Buy now","x":100,"y":240,"w":120,"h":44,"sensitive":false,"editable":false,"scrollable":false},
              {"role":"a","label":"Help","x":10,"y":400,"w":60,"h":20,"sensitive":false,"editable":false,"scrollable":false}
            ]}
        """.trimIndent()
    }
}
