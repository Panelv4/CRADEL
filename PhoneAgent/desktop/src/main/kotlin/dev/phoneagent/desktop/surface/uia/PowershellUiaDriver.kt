package dev.phoneagent.desktop.surface.uia

import dev.phoneagent.desktop.win.WindowsShell
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * One long-lived PowerShell worker speaking JSON lines. Spawning pwsh per
 * observe would destroy Fast/Fastest pacing; the worker stays up for the run.
 */
internal interface UiaDriver {
    fun isAvailable(): Boolean
    fun snapshot(): String?
    fun invoke(nodeId: String): UiaReply
    fun click(x: Int, y: Int): UiaReply
    fun type(nodeId: String?, text: String): UiaReply
    fun scroll(nodeId: String?, direction: String, amount: Int): UiaReply
    fun press(key: String): UiaReply
    fun open(name: String): UiaReply
    fun close()
}

internal data class UiaReply(val ok: Boolean, val message: String)

internal class PowershellUiaDriver : UiaDriver {

    private val lock = Any()
    private var proc: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var scriptFile: File? = null
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "craedel-uia").apply { isDaemon = true }
    }

    override fun isAvailable(): Boolean =
        WindowsShell.isWindows() && WindowsShell.findPowershell() != null

    override fun snapshot(): String? = request("""{"op":"observe"}""", OBSERVE_MS)

    override fun invoke(nodeId: String): UiaReply =
        parseReply(request("""{"op":"invoke","id":"${esc(nodeId)}"}""", ACTION_MS), "invoke failed")

    override fun click(x: Int, y: Int): UiaReply =
        parseReply(request("""{"op":"click","x":$x,"y":$y}""", ACTION_MS), "click failed")

    override fun type(nodeId: String?, text: String): UiaReply {
        val id = nodeId?.let { "\"${esc(it)}\"" } ?: "null"
        return parseReply(
            request("""{"op":"type","id":$id,"text":"${esc(text)}"}""", ACTION_MS),
            "type failed",
        )
    }

    override fun scroll(nodeId: String?, direction: String, amount: Int): UiaReply {
        val id = nodeId?.let { "\"${esc(it)}\"" } ?: "null"
        return parseReply(
            request(
                """{"op":"scroll","id":$id,"direction":"${esc(direction)}","amount":$amount}""",
                ACTION_MS,
            ),
            "scroll failed",
        )
    }

    override fun press(key: String): UiaReply =
        parseReply(request("""{"op":"press","key":"${esc(key)}"}""", ACTION_MS), "press failed")

    override fun open(name: String): UiaReply =
        parseReply(request("""{"op":"open","name":"${esc(name)}"}""", ACTION_MS), "open failed")

    override fun close() {
        synchronized(lock) {
            runCatching {
                writer?.write("QUIT")
                writer?.newLine()
                writer?.flush()
            }
            runCatching { writer?.close() }
            runCatching { reader?.close() }
            proc?.destroyForcibly()
            proc = null
            writer = null
            reader = null
        }
        io.shutdownNow()
        scriptFile?.delete()
        scriptFile = null
    }

    private fun request(line: String, timeoutMs: Long): String? = synchronized(lock) {
        if (!ensureAlive()) return null
        return try {
            writer!!.write(line)
            writer!!.newLine()
            writer!!.flush()
            val future = io.submit<String> { reader!!.readLine() }
            try {
                future.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                future.cancel(true)
                killLocked()
                null
            }
        } catch (_: Exception) {
            killLocked()
            null
        }
    }

    private fun ensureAlive(): Boolean {
        if (!isAvailable()) return false
        val live = proc
        if (live != null && live.isAlive && writer != null && reader != null) return true
        killLocked()
        val ps = WindowsShell.findPowershell() ?: return false
        val script = extractScript() ?: return false
        return try {
            val p = ProcessBuilder(
                ps, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                "-File", script.absolutePath,
            ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            proc = p
            writer = BufferedWriter(OutputStreamWriter(p.outputStream, Charsets.UTF_8))
            reader = BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))
            true
        } catch (_: Exception) {
            killLocked()
            false
        }
    }

    private fun killLocked() {
        runCatching { writer?.close() }
        runCatching { reader?.close() }
        proc?.destroyForcibly()
        proc = null
        writer = null
        reader = null
    }

    private fun extractScript(): File? {
        scriptFile?.let { if (it.isFile) return it }
        val stream = PowershellUiaDriver::class.java.getResourceAsStream("worker.ps1")
            ?: return null
        val file = File.createTempFile("craedel-uia-", ".ps1")
        file.deleteOnExit()
        stream.use { input -> file.outputStream().use { input.copyTo(it) } }
        scriptFile = file
        return file
    }

    companion object {
        private const val OBSERVE_MS = 4_000L
        private const val ACTION_MS = 2_000L

        internal fun esc(s: String): String = buildString(s.length + 8) {
            for (c in s) {
                when (c) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c.code < 32) append("\\u%04x".format(c.code)) else append(c)
                }
            }
        }

        internal fun parseReply(raw: String?, fallback: String): UiaReply {
            if (raw.isNullOrBlank()) return UiaReply(false, fallback)
            val ok = raw.contains("\"ok\":true")
            val msg = messageOf(raw) ?: if (ok) "ok" else fallback
            return UiaReply(ok, msg)
        }

        internal fun messageOf(raw: String): String? {
            val key = "\"message\":"
            val at = raw.indexOf(key)
            if (at < 0) return null
            val rest = raw.substring(at + key.length).trimStart()
            if (!rest.startsWith('"')) return rest.takeWhile { it != ',' && it != '}' }.trim()
            val sb = StringBuilder()
            var i = 1
            while (i < rest.length) {
                val c = rest[i]
                if (c == '\\' && i + 1 < rest.length) {
                    sb.append(rest[i + 1]); i += 2; continue
                }
                if (c == '"') break
                sb.append(c); i++
            }
            return sb.toString().takeIf { it.isNotEmpty() }
        }
    }
}
