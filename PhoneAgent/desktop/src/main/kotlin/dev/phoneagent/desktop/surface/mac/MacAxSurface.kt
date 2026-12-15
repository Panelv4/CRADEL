package dev.phoneagent.desktop.surface.mac

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import dev.phoneagent.desktop.DesktopSurface
import dev.phoneagent.desktop.os.MacShell
import java.security.MessageDigest
import kotlinx.coroutines.delay

/**
 * macOS Accessibility tree — how Skydive is *allowed* to click (the AX
 * permission). We do **not** stream Screen Recording video; observe is
 * System Events UI elements, same grammar as Windows UIA / Android.
 *
 * Linux/Windows: [observe] returns null.
 */
class MacAxSurface internal constructor(
    private val runner: (String) -> String?,
    private val enabled: Boolean,
) : DesktopSurface {

    constructor() : this({ osascript(it) }, MacShell.isMac())

    @Volatile
    override var lastObservation: Observation? = null
        private set

    @Volatile
    private var lastNodes: List<AxNode> = emptyList()

    override suspend fun observe(): Observation? {
        if (!enabled) return null
        return try {
            val raw = runner(OBSERVE_JS) ?: return null
            val snap = parseObserve(raw) ?: return null
            val nodes = snap.nodes.take(MAX)
            val tree = buildTree(nodes)
            lastNodes = nodes
            val obs = Observation(
                packageName = snap.app.ifEmpty { "macos" },
                activityName = snap.window.ifEmpty { null },
                treeText = tree,
                hash = sha16(snap.app + "\n" + snap.window + "\n" + tree),
                nodeCount = nodes.size,
                truncated = snap.nodes.size > MAX,
                nodeLabels = nodes.mapNotNull { n -> n.name?.let { n.id to it } }.toMap(),
            )
            lastObservation = obs
            obs
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun execute(action: Action): String {
        if (!enabled) {
            return "macOS Accessibility is not available on this OS"
        }
        return when (action) {
            is Action.TapNode -> {
                val node = lastNodes.firstOrNull { it.id == action.nodeId }
                    ?: return "no node ${action.nodeId} on the current tree"
                val r = runner(clickJs(node.x + node.w / 2, node.y + node.h / 2))
                if (r == null) "click failed" else "tapped ${node.id} (${node.name ?: node.role})"
            }
            is Action.Tap -> {
                runner(clickJs(action.x, action.y))
                "tapped (${action.x}, ${action.y})"
            }
            is Action.TypeText -> {
                val text = action.text.replace("\\", "\\\\").replace("\"", "\\\"")
                runner("Application('System Events').keystroke(\"$text\"); 'ok'")
                "typed ${action.text.length} characters"
            }
            is Action.Press -> when (action.button.lowercase()) {
                "enter" -> {
                    runner("Application('System Events').keyCode(36); 'ok'")
                    "pressed enter"
                }
                "back", "esc" -> {
                    runner("Application('System Events').keyCode(53); 'ok'")
                    "pressed esc"
                }
                else -> "press '${action.button}' is not available on macOS (enter, esc)"
            }
            is Action.OpenApp -> {
                val name = action.packageOrName.replace("\"", "")
                runner("Application('$name').activate(); 'ok'")
                "opened $name"
            }
            is Action.OpenUrl -> {
                runner("Application('Safari').openLocation('${action.url}'); 'ok'")
                "opened ${action.url}"
            }
            is Action.Wait -> {
                delay(action.ms)
                "waited ${action.ms} ms"
            }
            is Action.Scroll -> "scroll: use swipe on a trackpad surface; AX scroll is limited"
            Action.RequestScreenshot -> "screenshots are not used on the Accessibility surface (tree-first)"
            is Action.ReadFile -> "file reads are not available on the Accessibility surface"
            is Action.Swipe -> "swipe is not supported; use scroll"
            else -> "${action.name} is handled by the loop, not the surface"
        }
    }

    internal data class AxNode(
        val id: String,
        val role: String,
        val name: String?,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
    )

    internal data class AxSnap(val app: String, val window: String, val nodes: List<AxNode>)

    companion object {
        internal const val MAX = 120

        internal val OBSERVE_JS: String = """
            function run() {
              var se = Application('System Events');
              var procs = se.applicationProcesses.whose({frontmost: true});
              if (procs.length === 0) return 'app=\nwindow=\n';
              var p = procs[0];
              var app = p.name();
              var win = '';
              try { win = p.windows[0].name(); } catch (e) {}
              var out = 'app=' + app + '\nwindow=' + win + '\n';
              var elems = [];
              try { elems = p.windows[0].uiElements(); } catch (e) { return out; }
              var n = 0;
              for (var i = 0; i < elems.length && n < 120; i++) {
                var e = elems[i];
                var role = '';
                var title = '';
                var x = 0, y = 0, w = 0, h = 0;
                try { role = e.role(); } catch (ex) {}
                try { title = e.title(); } catch (ex) {}
                if (!title) { try { title = e.description(); } catch (ex) {} }
                try {
                  var pos = e.position();
                  var sz = e.size();
                  x = pos[0]; y = pos[1]; w = sz[0]; h = sz[1];
                } catch (ex) {}
                if (w <= 1 || h <= 1) continue;
                title = (title || '').toString().replace(/[\r\n|]/g, ' ').slice(0, 80);
                role = (role || 'AXUnknown').toString().replace(/^AX/, '');
                out += 'n' + n + '|' + role + '|' + title + '|' + x + '|' + y + '|' + w + '|' + h + '\n';
                n++;
              }
              return out;
            }
        """.trimIndent()

        internal fun parseObserve(raw: String): AxSnap? {
            val lines = raw.lines().map { it.trimEnd() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return null
            var app = ""
            var window = ""
            val nodes = ArrayList<AxNode>()
            for (line in lines) {
                when {
                    line.startsWith("app=") -> app = line.removePrefix("app=")
                    line.startsWith("window=") -> window = line.removePrefix("window=")
                    line.startsWith("n") && line.contains('|') -> {
                        val p = line.split('|')
                        if (p.size < 7) continue
                        val x = p[3].toIntOrNull() ?: continue
                        val y = p[4].toIntOrNull() ?: continue
                        val w = p[5].toIntOrNull() ?: continue
                        val h = p[6].toIntOrNull() ?: continue
                        nodes += AxNode(
                            id = p[0],
                            role = p[1].ifBlank { "Unknown" },
                            name = p[2].takeIf { it.isNotBlank() },
                            x = x, y = y, w = w, h = h,
                        )
                    }
                }
            }
            return AxSnap(app, window, nodes)
        }

        internal fun buildTree(nodes: List<AxNode>): String = nodes.joinToString("\n") { n ->
            val sb = StringBuilder()
            sb.append(n.id).append(' ').append(n.role)
            n.name?.let { sb.append(" \"").append(it).append('"') }
            sb.append(" [").append(n.x).append(',').append(n.y)
                .append("][").append(n.x + n.w).append(',').append(n.y + n.h).append(']')
            sb.append(" tap")
            sb.toString()
        }

        private fun clickJs(x: Int, y: Int): String =
            "Application('System Events').clickAt([$x, $y]); 'ok'"

        private fun osascript(script: String): String? = runCatching {
            val p = ProcessBuilder("osascript", "-l", "JavaScript", "-e", script)
                .redirectErrorStream(true)
                .start()
            val out = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly()
                return@runCatching null
            }
            if (p.exitValue() != 0) null else out
        }.getOrNull()

        private fun sha16(input: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(16)
    }
}
