package dev.phoneagent.auth

import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * One-shot HTTP listener on 127.0.0.1 that receives the OpenAI redirect for a single sign-in
 * attempt (OAuth loopback redirect, RFC 8252). It binds an ephemeral port, so the redirect is
 * `http://127.0.0.1:<port>/auth/callback`, and it only accepts that path.
 *
 * Open it before the browser is launched and close it when the attempt ends. The caller passes
 * the full callback URI to the controller, which checks `state` before using `code`.
 */
class LoopbackCallbackServer private constructor(private val socket: ServerSocket) : Closeable {

    /** The redirect URI for this attempt. Send the same value in the authorize and token requests. */
    val redirectUri: String = "http://127.0.0.1:${socket.localPort}${AuthConfig.LOOPBACK_PATH}"

    /**
     * Blocks until the browser returns to the callback path, then returns the full callback URI
     * (with `code`, `state`, and any `error`). Requests for other paths get a 404 and are ignored.
     * Throws [AuthException] on timeout or when the listener was closed.
     */
    fun awaitCallback(timeoutMs: Int): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) throw AuthException(TIMEOUT_MESSAGE)
            socket.soTimeout = remaining.toInt()
            val conn = try {
                socket.accept()
            } catch (_: SocketTimeoutException) {
                throw AuthException(TIMEOUT_MESSAGE)
            } catch (_: java.io.IOException) {
                throw AuthException("Sign-in was cancelled.")
            }
            val target = try {
                handle(conn)
            } finally {
                runCatching { conn.close() }
            }
            if (target != null) return "http://127.0.0.1:${socket.localPort}$target"
        }
    }

    /** Reads one request, answers it, and returns the target when it is the callback. */
    private fun handle(conn: Socket): String? {
        conn.soTimeout = READ_TIMEOUT_MS
        val requestLine = BufferedReader(InputStreamReader(conn.getInputStream(), Charsets.US_ASCII))
            .readLine()
            .orEmpty()
        val target = requestLine.split(' ').getOrNull(1).orEmpty()
        val isCallback = target == AuthConfig.LOOPBACK_PATH || target.startsWith("${AuthConfig.LOOPBACK_PATH}?")
        val status = if (isCallback) "200 OK" else "404 Not Found"
        val body = if (isCallback) PAGE else "Not found"
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        conn.getOutputStream().apply {
            write(head.toByteArray(Charsets.US_ASCII))
            write(bytes)
            flush()
        }
        return if (isCallback) target else null
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        /** Binds 127.0.0.1 on a free port. Call before opening the browser. */
        fun open(): LoopbackCallbackServer {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
            return LoopbackCallbackServer(socket)
        }

        private const val READ_TIMEOUT_MS = 10_000
        private const val TIMEOUT_MESSAGE = "Sign-in timed out. Try again."
        private const val PAGE =
            "<!doctype html><html><body style=\"font-family:sans-serif\">" +
                "<p>You can return to CRADEL now.</p></body></html>"
    }
}
