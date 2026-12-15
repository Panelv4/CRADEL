package dev.phoneagent.desktop.os

object MacShell {
    fun isMac(osName: String = System.getProperty("os.name").orEmpty()): Boolean =
        osName.lowercase().contains("mac") || osName.lowercase().contains("darwin")
}
