package dev.phoneagent.desktop

import dev.phoneagent.agent.AgentSurface

/** Prompt and capability contract must match the selected executor, not the host OS. */
fun desktopAgentSurface(surface: String): AgentSurface = when (surface.lowercase()) {
    "uia", "win", "windows" -> AgentSurface.WINDOWS_UIA
    "ax", "mac", "macos" -> AgentSurface.MAC_AX
    "cdp" -> AgentSurface.BROWSER_CDP
    else -> AgentSurface.DESKTOP_STUB
}
