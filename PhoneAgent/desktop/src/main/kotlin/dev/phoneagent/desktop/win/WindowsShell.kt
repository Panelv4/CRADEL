package dev.phoneagent.desktop.win

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Shared Windows process helpers. Speech (SAPI) and UI Automation both talk to
 * the OS through PowerShell so we do not take a JNI / COM Gradle dependency.
 */
object WindowsShell {

    fun isWindows(osName: String = System.getProperty("os.name").orEmpty()): Boolean =
        osName.lowercase().contains("win")

    fun findPowershell(): String? {
        System.getenv("SystemRoot")?.let { root ->
            val bundled = File(root, "System32/WindowsPowerShell/v1.0/powershell.exe")
            if (bundled.isFile) return bundled.absolutePath
        }
        for (name in listOf("powershell.exe", "pwsh.exe")) {
            val ok = runCatching {
                val p = ProcessBuilder(name, "-NoProfile", "-Command", "exit 0").start()
                val finished = p.waitFor(2, TimeUnit.SECONDS)
                if (p.isAlive) p.destroyForcibly()
                finished
            }.getOrDefault(false)
            if (ok) return name
        }
        return null
    }
}
