package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopPromptTest {
    @Test fun `windows prompt declares real surface and does not advertise android controls`() {
        val prompt = PromptBuilder.systemPrompt(AgentSurface.WINDOWS_UIA)
        assertContains(prompt, "Windows UI Automation")
        assertContains(prompt, "exact displayed Windows Start menu name")
        assertFalse(prompt.contains("You are PhoneAgent, an Android automation agent"))
        assertFalse(prompt.contains("quick_settings|enter"))
        assertTrue(unsupportedOnSurface(AgentSurface.WINDOWS_UIA, Action.Press("home")))
        assertTrue(unsupportedOnSurface(AgentSurface.WINDOWS_UIA, Action.Swipe(0, 0, 2, 2)))
        assertFalse(unsupportedOnSurface(AgentSurface.WINDOWS_UIA, Action.OpenApp("Example App")))
        assertTrue(dev.phoneagent.actions.ActionParser.parse("""{"action":"press","params":{"button":"tab"}}""") is dev.phoneagent.actions.ActionParser.Result.Ok)
        assertTrue(dev.phoneagent.actions.ActionParser.parse("""{"action":"press","params":{"button":"esc"}}""") is dev.phoneagent.actions.ActionParser.Result.Ok)
    }

    @Test fun `browser and mac prompts reflect their surface`() {
        assertContains(PromptBuilder.systemPrompt(AgentSurface.BROWSER_CDP), "one Chromium page")
        assertContains(PromptBuilder.systemPrompt(AgentSurface.MAC_AX), "macOS")
        assertTrue(unsupportedOnSurface(AgentSurface.BROWSER_CDP, Action.OpenApp("Settings")))
        assertFalse(unsupportedOnSurface(AgentSurface.ANDROID, Action.Press("home")))
    }
}
