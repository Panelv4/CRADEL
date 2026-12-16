package dev.phoneagent.agent

import dev.phoneagent.actions.Action

/** Runtime enforcement complements the prompt: models can emit schema-valid unsupported actions. */
internal fun unsupportedOnSurface(surface: AgentSurface, action: Action): Boolean {
    if (surface == AgentSurface.ANDROID || surface == AgentSurface.DESKTOP_STUB) return false
    return when (action) {
        is Action.Swipe, Action.RequestScreenshot, is Action.ReadFile,
        is Action.SetAlarm, is Action.CreateEvent -> true
        is Action.OpenApp -> surface == AgentSurface.BROWSER_CDP
        is Action.Scroll -> surface == AgentSurface.MAC_AX
        is Action.Press -> when (surface) {
            AgentSurface.WINDOWS_UIA -> action.button.lowercase() !in setOf("enter", "back", "tab", "esc")
            AgentSurface.MAC_AX -> action.button.lowercase() !in setOf("enter", "back", "esc")
            AgentSurface.BROWSER_CDP -> action.button.lowercase() !in setOf("enter", "back")
            else -> false
        }
        else -> false
    }
}
