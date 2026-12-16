package dev.phoneagent.desktop.surface.uia

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.desktop.DesktopSurface
import java.security.MessageDigest
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Windows UI Automation desktop surface — tree-first, same node grammar as
 * Android accessibility and [dev.phoneagent.desktop.surface.cdp.CdpSurface].
 *
 * Observe walks the foreground window (plus a short top-level window list).
 * No screenshots, no values from edit fields, no password contents. Actions
 * use Invoke/Value/Scroll patterns, then clickable-point / SendInput.
 *
 * Linux/mac: [observe] returns null (honest "could not read the screen").
 */
class UiaSurface internal constructor(
    private val driver: UiaDriver,
) : DesktopSurface {

    constructor() : this(PowershellUiaDriver())

    @Volatile
    override var lastObservation: Observation? = null
        private set

    @Volatile
    private var lastNodes: List<UiaNode> = emptyList()

    override suspend fun observe(): Observation? {
        if (!driver.isAvailable()) return null
        return try {
            val raw = driver.snapshot() ?: return null
            val snap = parseObserve(raw) ?: return null
            val nodes = snap.nodes.take(MAX_NODES)
            val tree = buildTree(nodes)
            lastNodes = nodes
            val obs = Observation(
                packageName = snap.process.ifEmpty { "windows" },
                activityName = snap.title.ifEmpty { null },
                treeText = tree,
                hash = sha16(snap.process + "\n" + snap.title + "\n" + tree),
                nodeCount = nodes.size,
                truncated = snap.nodes.size > MAX_NODES,
                passwordFieldPresent = nodes.any { it.password },
                nodeLabels = nodes.mapNotNull { n -> n.name?.let { n.id to it } }.toMap(),
                nodeResources = nodes.mapNotNull { n -> n.autoId?.let { n.id to it } }.toMap(),
                editableNodes = nodes.filter { it.edit }.map { it.id }.toSet(),
            )
            lastObservation = obs
            obs
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun execute(action: Action): String {
        if (!driver.isAvailable()) {
            return "Windows UI Automation is not available on this OS"
        }
        return try {
            when (action) {
                is Action.Tap -> reply(driver.click(action.x, action.y), "tapped (${action.x}, ${action.y})")
                is Action.TapNode -> {
                    val node = lastNodes.firstOrNull { it.id == action.nodeId }
                        ?: return "no node ${action.nodeId} on the current tree; re-observe and pick a listed node"
                    reply(driver.invoke(action.nodeId), "tapped ${node.id} (${node.name ?: node.role})")
                }
                is Action.TypeText -> {
                    val focused = action.nodeId?.let { id ->
                        lastNodes.firstOrNull { it.id == id }
                            ?: return "no node $id on the current tree; cannot focus it"
                    }
                    if (focused?.password == true) {
                        return "refusing to type into a password field"
                    }
                    val r = driver.type(action.nodeId, action.text)
                    if (r.ok) "typed ${action.text.length} characters" else r.message
                }
                is Action.Scroll -> {
                    val dir = action.direction.lowercase()
                    if (dir !in setOf("up", "down", "left", "right")) {
                        return "unknown scroll direction '${action.direction}'"
                    }
                    reply(driver.scroll(action.nodeId, dir, action.amount), "scrolled $dir by ${action.amount}")
                }
                is Action.Press -> {
                    val key = action.button.lowercase()
                    if (key !in setOf("enter", "back", "tab", "esc")) {
                        return "press '$key' is not available on the desktop surface (enter, back, tab, esc)"
                    }
                    reply(driver.press(key), "pressed $key")
                }
                is Action.OpenApp -> {
                    val name = safeProcessName(action.packageOrName)
                        ?: return "FAILED: open_app rejected that name; use an installed Windows Start menu name"
                    reply(driver.open(name), "requested launch of $name; verify the next screen")
                }
                is Action.OpenUrl -> {
                    val url = action.url.trim()
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        return "open_url needs an http(s) URL"
                    }
                    reply(driver.open(url), "opened $url")
                }
                is Action.Wait -> {
                    delay(action.ms)
                    "waited ${action.ms} ms"
                }
                is Action.Swipe -> "swipe is not supported on the desktop surface; use scroll"
                Action.RequestScreenshot ->
                    "screenshots are not used on the UI Automation surface (tree-first)"
                is Action.ReadFile ->
                    "file reads are not available on the UI Automation surface"
                else -> "${action.name} is handled by the loop, not the surface"
            }
        } catch (e: Exception) {
            "desktop surface error: ${e.message ?: e::class.simpleName}"
        }
    }

    override fun close() {
        driver.close()
    }

    private fun reply(r: UiaReply, okText: String): String = if (r.ok) okText else "FAILED: ${r.message}"

    internal companion object {
        internal const val MAX_NODES = 120

        private val json = Json { ignoreUnknownKeys = true }

        internal data class UiaNode(
            val id: String,
            val role: String,
            val name: String?,
            val autoId: String?,
            val x: Int,
            val y: Int,
            val w: Int,
            val h: Int,
            val invoke: Boolean,
            val edit: Boolean,
            val scroll: Boolean,
            val password: Boolean,
            val enabled: Boolean,
        )

        internal data class UiaSnapshot(
            val process: String,
            val title: String,
            val nodes: List<UiaNode>,
        )

        internal fun parseObserve(raw: String): UiaSnapshot? {
            return try {
            val root = json.parseToJsonElement(raw).jsonObject
            if (root["ok"]?.jsonPrimitive?.content == "false") return null
            val nodes = root["nodes"]?.jsonArray?.mapIndexedNotNull { index, el ->
                val o = el.jsonObject
                val x = o["x"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapIndexedNotNull null
                val y = o["y"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapIndexedNotNull null
                val w = o["w"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapIndexedNotNull null
                val h = o["h"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapIndexedNotNull null
                val id = o["id"]?.jsonPrimitive?.content?.ifBlank { null } ?: "n$index"
                UiaNode(
                    id = id,
                    role = o["role"]?.jsonPrimitive?.content ?: "unknown",
                    name = o["name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    autoId = o["autoId"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    x = x, y = y, w = w, h = h,
                    invoke = o["invoke"]?.jsonPrimitive?.content == "true",
                    edit = o["edit"]?.jsonPrimitive?.content == "true",
                    scroll = o["scroll"]?.jsonPrimitive?.content == "true",
                    password = o["password"]?.jsonPrimitive?.content == "true",
                    enabled = o["enabled"]?.jsonPrimitive?.content != "false",
                )
            } ?: emptyList()
            UiaSnapshot(
                process = root["process"]?.jsonPrimitive?.content ?: "",
                title = root["title"]?.jsonPrimitive?.content ?: "",
                nodes = nodes,
            )
        } catch (_: Exception) {
            null
        }
        }

        /** Same line grammar as UiTreeFormatter / CdpSurface. */
        internal fun buildTree(nodes: List<UiaNode>): String = nodes.joinToString("\n") { n ->
            val sb = StringBuilder()
            sb.append(n.id).append(' ').append(n.role)
            n.name?.let { sb.append(" \"").append(it.replace('\n', ' ')).append('"') }
            n.autoId?.let { sb.append(" #").append(it.replace(' ', '_')) }
            sb.append(" [").append(n.x).append(',').append(n.y)
                .append("][").append(n.x + n.w).append(',').append(n.y + n.h).append(']')
            val flags = ArrayList<String>(4)
            if (n.edit) flags.add("edit")
            else if (n.invoke || n.role != "TextView") flags.add("tap")
            if (n.scroll) flags.add("scroll")
            if (!n.enabled) flags.add("disabled")
            if (n.password) flags.add("password")
            if (flags.isNotEmpty()) sb.append(' ').append(flags.joinToString(","))
            sb.toString()
        }

        internal fun safeProcessName(name: String): String? {
            val t = name.trim().trimEnd('.', '!', '?')
            if (t.length !in 1..64) return null
            // Android package IDs are not Windows application names.
            if (Regex("^(com|org|net)\\.[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)+$", RegexOption.IGNORE_CASE).matches(t)) return null
            if (t.any { it in "\\/<>|\"&%;`$\n\r" }) return null
            return t
        }

        private fun sha16(input: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(16)
    }
}
