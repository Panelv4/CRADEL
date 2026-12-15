package dev.phoneagent.desktop.gui

import dev.phoneagent.desktop.win.WindowsShell
import java.awt.GraphicsEnvironment
import java.util.concurrent.TimeUnit

/**
 * Desktop voice: Windows System.Speech (SAPI) via PowerShell, no extra Gradle
 * speech library. Transcripts are not logged here — callers put them in the
 * task field. Speak uses stdin so user text never lands on a command line.
 *
 * Wake listen ("CRADEL do …") keeps the mic open, Hey-Google style.
 * [listen] is a one-shot fallback (Talk / Ctrl+Space). Linux/mac: unavailable.
 */
data class ListenResult(val text: String?, val error: String?)

interface DesktopSpeechClient {
    fun isAvailable(): Boolean
    fun listen(timeoutSec: Int = 8): ListenResult
    fun speak(text: String)
    /** Start continuous dictation. [onHeard] gets raw recognizer lines (not logged). */
    fun startWakeListen(onHeard: (String) -> Unit): Boolean = false
    fun stopWakeListen() {}
}

object DesktopSpeech : DesktopSpeechClient {

    private val wakeLock = Any()
    private var wakeProc: Process? = null
    private var wakeScript: java.io.File? = null
    @Volatile private var chosenVoice: String? = null

    override fun isAvailable(): Boolean =
        WindowsShell.isWindows() && WindowsShell.findPowershell() != null

    override fun listen(timeoutSec: Int): ListenResult {
        val ps = WindowsShell.findPowershell()
            ?: return ListenResult(null, "Voice uses Windows Speech. PowerShell was not found.")
        if (!WindowsShell.isWindows()) {
            return ListenResult(null, "Voice uses Windows Speech (SAPI) on this desktop.")
        }
        val timeout = timeoutSec.coerceIn(3, 20)
        val script = """
            ${'$'}ErrorActionPreference = 'Stop'
            Add-Type -AssemblyName System.Speech
            ${'$'}eng = New-Object System.Speech.Recognition.SpeechRecognitionEngine
            try {
              ${'$'}eng.SetInputToDefaultAudioDevice()
              ${'$'}eng.LoadGrammar((New-Object System.Speech.Recognition.DictationGrammar))
              ${'$'}eng.BabbleTimeout = New-TimeSpan -Seconds 2
              ${'$'}eng.InitialSilenceTimeout = New-TimeSpan -Seconds 5
              ${'$'}eng.EndSilenceTimeout = New-TimeSpan -Milliseconds 800
              ${'$'}res = ${'$'}eng.Recognize((New-TimeSpan -Seconds $timeout))
              if (${'$'}res -and ${'$'}res.Text) { [Console]::Out.Write(${'$'}res.Text) }
            } catch {
              [Console]::Error.Write(${'$'}_.Exception.Message)
              exit 2
            } finally {
              ${'$'}eng.Dispose()
            }
        """.trimIndent()
        return try {
            val proc = ProcessBuilder(ps, "-NoProfile", "-NonInteractive", "-Command", "-")
                .redirectErrorStream(false)
                .start()
            proc.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(script) }
            val stdout = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
            val stderr = proc.errorStream.bufferedReader(Charsets.UTF_8).readText()
            val finished = proc.waitFor((timeout + 4).toLong(), TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return ListenResult(null, "Listening timed out.")
            }
            parseListenOutput(stdout, stderr, proc.exitValue())
        } catch (e: Exception) {
            ListenResult(null, e.message ?: "Could not start the speech recognizer.")
        }
    }

    override fun speak(text: String) {
        val spoken = text.trim().take(400)
        if (spoken.isEmpty()) return
        val ps = WindowsShell.findPowershell() ?: return
        if (!WindowsShell.isWindows()) return
        try {
            val voice = resolveVoice()
            val select = if (voice == null) {
                ""
            } else {
                val safe = voice.replace("'", "''")
                "try { \$s.SelectVoice('$safe'); } catch {} "
            }
            val proc = ProcessBuilder(
                ps, "-NoProfile", "-NonInteractive", "-Command",
                "Add-Type -AssemblyName System.Speech; " +
                    "\$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; " +
                    select +
                    "\$s.Speak([Console]::In.ReadToEnd()); \$s.Dispose()",
            ).start()
            proc.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(spoken) }
            proc.waitFor(20, TimeUnit.SECONDS)
            if (proc.isAlive) proc.destroyForcibly()
        } catch (_: Exception) {
            // TTS is best-effort; never fail a run because the speaker is muted.
        }
    }

    internal fun resolveVoice(): String? {
        chosenVoice?.let { return it }
        val names = listVoices()
        val pick = VoicePicker.pick(names, System.getProperty("user.name").orEmpty())
        chosenVoice = pick
        return pick
    }

    internal fun listVoices(): List<String> {
        val ps = WindowsShell.findPowershell() ?: return emptyList()
        if (!WindowsShell.isWindows()) return emptyList()
        return runCatching {
            val proc = ProcessBuilder(
                ps, "-NoProfile", "-NonInteractive", "-Command",
                "Add-Type -AssemblyName System.Speech; " +
                    "(New-Object System.Speech.Synthesis.SpeechSynthesizer)." +
                    "GetInstalledVoices() | ForEach-Object { \$_.VoiceInfo.Name }",
            ).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            if (!proc.waitFor(4, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return@runCatching emptyList()
            }
            out.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        }.getOrDefault(emptyList())
    }

    override fun startWakeListen(onHeard: (String) -> Unit): Boolean {
        if (!isAvailable()) return false
        if (GraphicsEnvironment.isHeadless()) return false
        synchronized(wakeLock) {
            if (wakeProc?.isAlive == true) return true
            val ps = WindowsShell.findPowershell() ?: return false
            val script = extractWakeScript() ?: return false
            return try {
                val p = ProcessBuilder(
                    ps, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                    "-File", script.absolutePath,
                ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
                wakeProc = p
                Thread(
                    {
                        try {
                            p.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isNotBlank()) onHeard(line)
                                }
                            }
                        } catch (_: Exception) {
                            // Process died or was stopped.
                        }
                    },
                    "craedel-wake",
                ).apply { isDaemon = true; start() }
                true
            } catch (_: Exception) {
                stopWakeLocked()
                false
            }
        }
    }

    override fun stopWakeListen() {
        synchronized(wakeLock) { stopWakeLocked() }
    }

    private fun stopWakeLocked() {
        runCatching {
            wakeProc?.outputStream?.bufferedWriter(Charsets.UTF_8)?.use { w ->
                w.write("QUIT")
                w.newLine()
                w.flush()
            }
        }
        wakeProc?.destroyForcibly()
        wakeProc = null
    }

    private fun extractWakeScript(): java.io.File? {
        wakeScript?.let { if (it.isFile) return it }
        val stream = DesktopSpeech::class.java.getResourceAsStream("wake-worker.ps1") ?: return null
        val file = java.io.File.createTempFile("craedel-wake-", ".ps1")
        file.deleteOnExit()
        stream.use { input -> file.outputStream().use { input.copyTo(it) } }
        wakeScript = file
        return file
    }

    fun supportedOs(osName: String): Boolean = WindowsShell.isWindows(osName)

    fun parseListenOutput(stdout: String, stderr: String, exit: Int): ListenResult {
        val text = stdout.trim().takeIf { it.isNotEmpty() }
        if (exit != 0 && text == null) {
            val err = stderr.trim().ifBlank { "Speech recognizer failed (exit $exit)." }
            return ListenResult(null, err.take(240))
        }
        if (text == null) return ListenResult(null, "No speech was recognised.")
        return ListenResult(text, null)
    }

    internal fun findPowershell(): String? = WindowsShell.findPowershell()
}
