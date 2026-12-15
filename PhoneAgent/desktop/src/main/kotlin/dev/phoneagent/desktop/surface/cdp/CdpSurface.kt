package dev.phoneagent.desktop.surface.cdp

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.desktop.DesktopSurface
import java.security.MessageDigest
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Phase C browser surface: observes and acts on one Chromium page through the
 * Chrome DevTools Protocol.
 *
 * Contract notes (verified against core):
 *  - tree lines use the same grammar as [dev.phoneagent.observation.UiTreeFormatter]
 *    (`n0 Button "Save" [10,10][90,40] tap`) so the model and parser see one shape;
 *  - node ids are `n0, n1, …` so `tap_node` + `ActionParser.normalizeNodeId` work;
 *  - `passwordFieldPresent` is set from the page's password inputs — the policy
 *    engine hard-denies typing into password fields exactly like on Android;
 *  - `nodeLabels` is populated because policy rules read labels (send buttons,
 *    text-field grounding);
 *  - observe() returns null on ANY failure — the loop then reports "could not
 *    read the screen" instead of inventing state.
 *
 * Privacy: the page script returns labels and boxes only — never input values,
 * never full text content, never screenshots (data minimization, directive §4).
 */
class CdpSurface(
    private val baseUrl: String,
    private val client: CdpClient = CdpClient(baseUrl),
) : DesktopSurface {

    @Volatile
    override var lastObservation: Observation? = null
        private set

    private var conn: CdpConnection? = null
    private var lastNodes: List<CdpNode> = emptyList()

    /** Last successfully observed tab identity — feed for CdpBrowserProvider. */
    @Volatile
    var lastPageRef: PageRef? = null
        private set

    /** Tab identity captured alongside an observation (Stage 0 → Stage 1 seam). */
    data class PageRef(val url: String, val title: String, val host: String)

    private suspend fun connection(): CdpConnection {
        conn?.let { return it }
        val fresh = client.connectToPage()
        conn = fresh
        return fresh
    }

    private fun dropConnection() {
        runCatching { conn?.close() }
        conn = null
    }

    override suspend fun observe(): Observation? {
        return try {
            val cdp = connection()
            val result = cdp.send(
                "Runtime.evaluate",
                buildJsonObject {
                    put("expression", OBSERVE_JS)
                    put("returnByValue", true)
                },
            )
            val raw = result["result"]?.jsonObject?.get("value")?.jsonPrimitive?.content
                ?: return null
            val page = parseObserve(raw) ?: return null
            val nodes = page.nodes.take(MAX_NODES)
            val tree = buildTree(nodes)
            lastNodes = nodes
            lastPageRef = PageRef(url = page.url, title = page.title, host = page.host)
            val obs = Observation(
                packageName = page.host.ifEmpty { null },
                activityName = page.title.ifEmpty { null },
                treeText = tree,
                hash = sha16(page.url + "\n" + tree),
                nodeCount = nodes.size,
                truncated = page.nodes.size > MAX_NODES,
                passwordFieldPresent = nodes.any { it.sensitive },
                nodeLabels = nodes.mapNotNull { n -> n.label?.let { n.nodeId to it } }.toMap(),
            )
            lastObservation = obs
            obs
        } catch (e: Exception) {
            // Honest failure: null observation ⇒ the loop reports it, never a stub.
            dropConnection()
            null
        }
    }

    override suspend fun execute(action: Action): String {
        return try {
            when (action) {
            is Action.Tap -> {
                click(action.x, action.y)
                "tapped the page at (${action.x}, ${action.y})"
            }
            is Action.TapNode -> {
                val node = lastNodes.firstOrNull { it.nodeId == action.nodeId }
                    ?: return "no node ${action.nodeId} on the current page; re-observe and pick a listed node"
                click(node.centerX, node.centerY)
                "tapped ${node.nodeId} (${node.label ?: node.role})"
            }
            is Action.TypeText -> {
                val focused = action.nodeId?.let { id ->
                    lastNodes.firstOrNull { it.nodeId == id }
                        ?: return "no node $id on the current page; cannot focus it"
                }
                if (focused != null) {
                    click(focused.centerX, focused.centerY)
                } else if (!activeElementIsEditable()) {
                    return "no editable field is focused; tap_node an input first, then type"
                }
                cdp().send("Input.insertText", buildJsonObject { put("text", action.text) })
                "typed ${action.text.length} characters"
            }
            is Action.Scroll -> {
                val point = action.nodeId
                    ?.let { id -> lastNodes.firstOrNull { it.nodeId == id } }
                val (x, y) = point?.let { it.centerX to it.centerY } ?: viewportCenter()
                val (dx, dy) = when (action.direction) {
                    "down" -> 0 to 120 * action.amount
                    "up" -> 0 to -120 * action.amount
                    "right" -> 120 * action.amount to 0
                    "left" -> -120 * action.amount to 0
                    else -> return "unknown scroll direction '${action.direction}'"
                }
                cdp().send(
                    "Input.dispatchMouseEvent",
                    buildJsonObject {
                        put("type", "mouseWheel")
                        put("x", x)
                        put("y", y)
                        put("deltaX", dx)
                        put("deltaY", dy)
                    },
                )
                "scrolled ${action.direction} by ${action.amount}"
            }
            is Action.Press -> when (action.button) {
                "back" -> {
                    evaluate("history.back()")
                    "navigated back"
                }
                "enter" -> {
                    key("Enter", 13)
                    "pressed enter"
                }
                else -> "press '${action.button}' is not available on the browser surface (back and enter only)"
            }
            is Action.OpenUrl -> {
                cdp().send("Page.navigate", buildJsonObject { put("url", action.url) })
                "navigated to ${action.url}"
            }
            is Action.Wait -> {
                delay(action.ms)
                "waited ${action.ms} ms"
            }
            is Action.Swipe -> "swipe is not supported on the browser surface; use scroll"
            is Action.OpenApp -> "open_app is not available on the browser surface"
            Action.RequestScreenshot ->
                "screenshots are not available on the browser surface (text observation only)"
            is Action.ReadFile ->
                "file reads are not available on the browser surface"
                else -> "${action.name} is handled by the loop, not the surface"
            }
        } catch (e: Exception) {
            dropConnection()
            "browser surface error: ${e.message ?: e::class.simpleName}"
        }
    }

    override fun close() {
        dropConnection()
    }

    // ------------------------------------------------------------------ helpers

    private fun cdp(): CdpConnection = conn ?: throw CdpException("surface not connected")

    private suspend fun click(x: Int, y: Int) {
        val cdp = cdp()
        for (type in listOf("mousePressed", "mouseReleased")) {
            cdp.send(
                "Input.dispatchMouseEvent",
                buildJsonObject {
                    put("type", type)
                    put("x", x)
                    put("y", y)
                    put("button", "left")
                    put("clickCount", 1)
                },
            )
        }
    }

    private suspend fun key(key: String, keyCode: Int) {
        val cdp = cdp()
        for (type in listOf("keyDown", "keyUp")) {
            cdp.send(
                "Input.dispatchKeyEvent",
                buildJsonObject {
                    put("type", type)
                    put("key", key)
                    put("code", key)
                    put("windowsVirtualKeyCode", keyCode)
                    put("nativeVirtualKeyCode", keyCode)
                },
            )
        }
    }

    private suspend fun evaluate(expression: String): String? {
        val result = cdp().send(
            "Runtime.evaluate",
            buildJsonObject {
                put("expression", expression)
                put("returnByValue", true)
            },
        )
        return result["result"]?.jsonObject?.get("value")?.jsonPrimitive?.content
    }

    private suspend fun activeElementIsEditable(): Boolean {
        val tag = evaluate(
            "(function(){var a=document.activeElement;return a?(a.tagName||'').toLowerCase():'none';})()",
        ) ?: return false
        return tag == "input" || tag == "textarea" || tag == "select"
    }

    private suspend fun viewportCenter(): Pair<Int, Int> {
        val raw = evaluate(
            "(function(){return Math.round(window.innerWidth/2)+','+Math.round(window.innerHeight/2);})()",
        ) ?: return 400 to 300
        val parts = raw.split(',')
        val x = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: return 400 to 300
        val y = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: return 400 to 300
        return x to y
    }

    private fun sha16(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(16)

    // ------------------------------------------------------------ pure parsing

    internal companion object {
        internal const val MAX_NODES = 120

        private val json: Json = Json { ignoreUnknownKeys = true }

        internal data class CdpNode(
            val nodeId: String,
            val role: String,
            val label: String?,
            val x: Int,
            val y: Int,
            val w: Int,
            val h: Int,
            val sensitive: Boolean,
            val editable: Boolean,
            val scrollable: Boolean,
        ) {
            val centerX: Int get() = x + w / 2
            val centerY: Int get() = y + h / 2
        }

        internal data class PageSnapshot(
            val url: String,
            val title: String,
            val host: String,
            val nodes: List<CdpNode>,
        )

        /** Parses the page script's JSON payload; null on anything malformed. */
        internal fun parseObserve(raw: String): PageSnapshot? = try {
            val root = json.parseToJsonElement(raw).jsonObject
            val nodes = root["nodes"]?.jsonArray?.mapIndexedNotNull { index, el ->
                val o = el.jsonObject
                val x = o["x"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapIndexedNotNull null
                val y = o["y"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapIndexedNotNull null
                val w = o["w"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapIndexedNotNull null
                val h = o["h"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapIndexedNotNull null
                CdpNode(
                    nodeId = "n$index",
                    role = o["role"]?.jsonPrimitive?.content ?: "unknown",
                    label = o["label"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    x = x,
                    y = y,
                    w = w,
                    h = h,
                    sensitive = o["sensitive"]?.jsonPrimitive?.content == "true",
                    editable = o["editable"]?.jsonPrimitive?.content == "true",
                    scrollable = o["scrollable"]?.jsonPrimitive?.content == "true",
                )
            } ?: emptyList()
            PageSnapshot(
                url = root["url"]?.jsonPrimitive?.content ?: "",
                title = root["title"]?.jsonPrimitive?.content ?: "",
                host = root["host"]?.jsonPrimitive?.content ?: "",
                nodes = nodes,
            )
        } catch (e: Exception) {
            null
        }

        /** Same line grammar as UiTreeFormatter.render, minus the depth indent. */
        internal fun buildTree(nodes: List<CdpNode>): String = nodes.joinToString("\n") { n ->
            val sb = StringBuilder()
            sb.append(n.nodeId).append(' ').append(n.role)
            n.label?.let { sb.append(" \"").append(it.replace('\n', ' ')).append('"') }
            sb.append(" [").append(n.x).append(',').append(n.y)
                .append("][").append(n.x + n.w).append(',').append(n.y + n.h).append(']')
            val flags = ArrayList<String>(3)
            if (n.editable) {
                flags.add("edit")
            } else if (n.role != "TextView") {
                flags.add("tap")
            }
            if (n.scrollable) flags.add("scroll")
            if (flags.isNotEmpty()) sb.append(' ').append(flags.joinToString(","))
            sb.toString()
        }

        /**
         * Page-side observation script. Returns LABELS AND BOXES ONLY — no input
         * values, no page text bodies (data minimization). Password inputs are
         * flagged `sensitive` so the policy floor can deny typing into them.
         */
        internal val OBSERVE_JS: String = """
            (function(){
              var sel = 'a,button,input,select,textarea,h1,h2,h3,label,summary,[role],[onclick]';
              var els = Array.prototype.slice.call(document.querySelectorAll(sel));
              var out = [];
              for (var i = 0; i < els.length && out.length < 200; i++) {
                var el = els[i];
                var r = el.getBoundingClientRect();
                if (r.width <= 0 || r.height <= 0) continue;
                var tag = (el.tagName || '').toLowerCase();
                var type = (el.getAttribute('type') || '').toLowerCase();
                var sensitive = (tag === 'input' && type === 'password');
                var role = el.getAttribute('role') || tag;
                if (tag === 'input' && !type) role = 'input';
                if (tag === 'input' && ['text','password','email','search','tel','url','number'].indexOf(type) >= 0) role = 'input';
                if (tag === 'input' && ['button','submit','reset','image'].indexOf(type) >= 0) role = 'button';
                var label = el.getAttribute('aria-label') || el.getAttribute('placeholder') ||
                            el.getAttribute('name') || el.id || '';
                if (!label) { label = (el.innerText || '').trim(); }
                label = label.replace(/\s+/g, ' ').slice(0, 80);
                out.push({
                  role: role,
                  label: label,
                  x: Math.round(r.left), y: Math.round(r.top),
                  w: Math.round(r.width), h: Math.round(r.height),
                  sensitive: sensitive,
                  editable: (tag === 'input' && type !== 'checkbox' && type !== 'radio' && type !== 'button' && type !== 'submit' && type !== 'reset') || tag === 'textarea' || tag === 'select',
                  scrollable: (tag === 'textarea') || el.getAttribute('aria-label') === 'scrollable'
                });
              }
              return JSON.stringify({
                url: location.href, title: document.title, host: location.hostname, nodes: out
              });
            })()
        """.trimIndent()
    }
}
