package dev.phoneagent.desktop.surface.cdp

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.time.Duration

/**
 * Chrome DevTools Protocol client — Phase C of the tri-platform plan.
 *
 * Transport = plain HTTP target discovery (`/json/list`) + one WebSocket per
 * page target, both on okhttp (already a project dependency). Every command is
 * request/response with an id, correlated via [CompletableDeferred] and bounded
 * by a timeout. Browser events are ignored in v1: the surface re-reads state on
 * demand (event-driven intake belongs to the proactive pipeline later).
 *
 * Failure model: entry points either return a value or throw [CdpException] /
 * timeout; the surface converts failures into honest "could not read the
 * screen" outcomes instead of inventing state.
 */
class CdpException(message: String, cause: Throwable? = null) : Exception(message, cause)

class CdpClient(
    private val baseUrl: String,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(Duration.ofSeconds(3))
        .readTimeout(Duration.ofSeconds(15))
        .build(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    data class Target(
        val type: String,
        val title: String,
        val url: String,
        val webSocketDebuggerUrl: String,
    )

    /** GET {baseUrl}/json/list — the standard DevTools target index. */
    suspend fun targets(): List<Target> {
        val request = Request.Builder().url("$baseUrl/json/list").build()
        val body = http.newCall(request).awaitBody()
        val array = json.parseToJsonElement(body)
        if (array !is JsonArray) throw CdpException("CDP /json/list did not return an array")
        return array.mapNotNull { el ->
            val o = el.jsonObject
            val ws = o["webSocketDebuggerUrl"]?.jsonPrimitive?.content ?: return@mapNotNull null
            Target(
                type = o["type"]?.jsonPrimitive?.content ?: "page",
                title = o["title"]?.jsonPrimitive?.content ?: "",
                url = o["url"]?.jsonPrimitive?.content ?: "",
                webSocketDebuggerUrl = ws,
            )
        }
    }

    /** First page target — the tab CRADEL observes and acts on. */
    suspend fun pageTarget(): Target =
        targets().firstOrNull { it.type == "page" }
            ?: throw CdpException(
                "no page target at $baseUrl (is the browser running with --remote-debugging-port?)",
            )

    /** Opens a WebSocket session against a target's debugger URL. */
    fun connect(wsUrl: String): CdpConnection {
        val connection = CdpConnection(json)
        val request = Request.Builder().url(wsUrl).build()
        http.newWebSocket(request, connection.listener)
        return connection
    }

    /** Discover the page target and connect in one step. */
    suspend fun connectToPage(): CdpConnection = connect(pageTarget().webSocketDebuggerUrl)
}

/**
 * One live CDP WebSocket session. okhttp delivers callbacks on its own thread;
 * command results hop to the caller via [CompletableDeferred].
 */
class CdpConnection(private val json: Json = Json { ignoreUnknownKeys = true }) {
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
    private val nextId = AtomicLong(1)
    private val opened = CompletableDeferred<Unit>()

    @Volatile
    private var ws: WebSocket? = null

    @Volatile
    private var failure: String? = null

    val listener: WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            ws = webSocket
            opened.complete(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            val id = msg["id"]?.let { (it as? JsonPrimitive)?.content?.toLongOrNull() } ?: return
            val deferred = pending.remove(id) ?: return
            val error = msg["error"]?.jsonObject
            if (error != null) {
                val message = error["message"]?.jsonPrimitive?.content ?: "cdp error"
                deferred.completeExceptionally(CdpException("CDP $message"))
            } else {
                deferred.complete(msg["result"]?.jsonObject ?: JsonObject(emptyMap()))
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            failWith("CDP connection lost: ${t.message}", t)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            failWith("CDP closed: ${reason.ifEmpty { "code $code" }}", null)
        }
    }

    private fun failWith(message: String, cause: Throwable?) {
        failure = message
        pending.values.forEach { it.completeExceptionally(CdpException(message, cause)) }
        pending.clear()
    }

    /** Sends one CDP command and awaits its `result` object (15 s bound). */
    suspend fun send(method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
        failure?.let { throw CdpException(it) }
        // Wait for the handshake: the first commands often race onOpen.
        withTimeout(5_000) { opened.await() }
        failure?.let { throw CdpException(it) }
        val socket = ws ?: throw CdpException("CDP socket not open")
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonObject>()
        pending[id] = deferred
        val payload = buildJsonObject {
            put("id", id)
            put("method", method)
            put("params", params)
        }.toString()
        if (!socket.send(payload)) {
            pending.remove(id)
            throw CdpException("CDP send rejected (socket closing)")
        }
        return withTimeout(15_000) { deferred.await() }
    }

    fun close() {
        ws?.close(1000, "craedel done")
        ws = null
    }
}

/** Await the body of an okhttp call (okhttp is callback-based). */
private suspend fun okhttp3.Call.awaitBody(): String =
    suspendCancellableCoroutine { cont ->
        enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (cont.isActive) {
                    cont.resumeWith(Result.failure(CdpException("CDP discovery failed: ${e.message}", e)))
                }
            }

            override fun onResponse(call: okhttp3.Call, response: Response) {
                val body = response.use { it.body?.string() }
                if (cont.isActive) {
                    if (!response.isSuccessful || body == null) {
                        cont.resumeWith(Result.failure(CdpException("CDP discovery HTTP ${response.code}")))
                    } else {
                        cont.resumeWith(Result.success(body))
                    }
                }
            }
        })
    }
