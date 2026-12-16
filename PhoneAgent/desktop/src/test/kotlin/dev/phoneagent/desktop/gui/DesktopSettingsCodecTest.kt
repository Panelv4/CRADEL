package dev.phoneagent.desktop.gui

import dev.phoneagent.llm.ProviderProtocol
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class DesktopSettingsCodecTest {
    @Test fun `microphone and floating mark are opt in by default`() {
        val defaults = GuiRunSettings()
        assertFalse(defaults.wakeWord)
        assertFalse(defaults.floatingOrb)
    }

    @Test fun `safe settings round trip without secrets`() {
        val original = GuiRunSettings(endpoint = "https://api.example.com/v1", protocol = ProviderProtocol.GEMINI,
            model = "model", apiKey = "secret-key", canvasToken = "private-token", floatingOrb = true,
            wakeWord = false, maxSteps = 55)
        val props = DesktopSettingsCodec.encode(original)
        assertFalse(props.toString().contains("secret-key"))
        assertFalse(props.toString().contains("private-token"))
        val restored = DesktopSettingsCodec.decode(props, GuiRunSettings())
        assertEquals(original.endpoint, restored.endpoint)
        assertEquals(original.protocol, restored.protocol)
        assertEquals(55, restored.maxSteps)
        assertEquals(true, restored.floatingOrb)
        assertNull(restored.apiKey)
    }

    @Test fun `urls with embedded credentials are never saved`() {
        val props = DesktopSettingsCodec.encode(GuiRunSettings(endpoint = "https://user:secret@example.com/v1?key=secret"))
        assertFalse(props.toString().contains("secret"))
        assertNull(props.getProperty("endpoint"))
    }

    @Test fun `model line hides endpoint credentials`() {
        val line = GuiRunSettings(endpoint = "https://user:secret@example.com/v1?key=secret").modelLine()
        assertFalse(line.contains("secret"))
        assertFalse(line.contains("user@"))
    }

    @Test fun `malformed settings use safe defaults`() {
        val props = Properties().apply { setProperty("maxSteps", "9999"); setProperty("protocol", "bad"); setProperty("surface", "unknown") }
        val default = GuiRunSettings()
        val restored = DesktopSettingsCodec.decode(props, default)
        assertEquals(default.maxSteps, restored.maxSteps)
        assertEquals(default.protocol, restored.protocol)
        assertEquals(default.surface, restored.surface)
    }
}
