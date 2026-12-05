package dev.phoneagent.shizuku

import dev.phoneagent.actions.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuPolicyTest {

    private fun ok(result: ShizukuPolicy.Validation): ShizukuPolicy.Command {
        assertTrue("expected Ok but was $result", result is ShizukuPolicy.Validation.Ok)
        return (result as ShizukuPolicy.Validation.Ok).command
    }

    private fun rejected(result: ShizukuPolicy.Validation): String {
        assertTrue("expected Rejected but was $result", result is ShizukuPolicy.Validation.Rejected)
        return (result as ShizukuPolicy.Validation.Rejected).reason
    }

    @Test
    fun `radio toggle builds an argv list, never a shell string`() {
        assertEquals(listOf("svc", "wifi", "enable"), ok(ShizukuPolicy.validateRadio("wifi", true)).argv)
        assertEquals(listOf("svc", "data", "disable"), ok(ShizukuPolicy.validateRadio("data", false)).argv)
    }

    @Test
    fun `unsupported radios are rejected`() {
        assertTrue(
            rejected(ShizukuPolicy.validateRadio("bluetooth", true)).contains("not allowed")
        )
    }

    @Test
    fun `shell metacharacters in a radio name are rejected`() {
        rejected(ShizukuPolicy.validateRadio("wifi; reboot", true))
    }

    @Test
    fun `only allow-listed settings keys are accepted`() {
        ok(ShizukuPolicy.validateSetting("global", "wifi_on", "1"))
        assertTrue(
            rejected(ShizukuPolicy.validateSetting("global", "device_provisioned", "0"))
                .contains("allow list")
        )
    }

    @Test
    fun `unknown setting namespaces are rejected`() {
        rejected(ShizukuPolicy.validateSetting("root", "wifi_on", "1"))
    }

    @Test
    fun `setting values with shell syntax are rejected`() {
        listOf("1; reboot", "`id`", "$(whoami)", "1 2").forEach { value ->
            rejected(ShizukuPolicy.validateSetting("global", "wifi_on", value))
        }
    }

    @Test
    fun `package ids are validated before starting an activity`() {
        ok(ShizukuPolicy.validateStartActivity("com.android.settings"))
        rejected(ShizukuPolicy.validateStartActivity("com.android.settings; rm -rf /"))
        rejected(ShizukuPolicy.validateStartActivity("nodots"))
    }

    @Test
    fun `activity names accept inner classes and reject separators`() {
        ok(
            ShizukuPolicy.validateStartActivity(
                "com.android.settings",
                "com.android.settings.Settings\$WirelessSettingsActivity"
            )
        )
        rejected(ShizukuPolicy.validateStartActivity("com.android.settings", "a|b"))
    }

    @Test
    fun `only open_app maps to a shell command`() {
        assertTrue(
            ShizukuPolicy.fromAction(
                Action.OpenApp("Settings"),
                resolvedPackage = "com.android.settings"
            ) is ShizukuPolicy.Validation.Ok
        )
        listOf(
            Action.TapNode("n1"),
            Action.Press("back"),
            Action.TypeText("hello"),
            Action.OpenUrl("https://example.com")
        ).forEach { action ->
            assertTrue(
                "unexpected shell mapping for $action",
                ShizukuPolicy.fromAction(action, "com.android.settings") == null
            )
        }
    }

    @Test
    fun `unresolved package means no shell command`() {
        assertTrue(ShizukuPolicy.fromAction(Action.OpenApp("Nothing"), null) == null)
    }

    @Test
    fun `enter maps to the fixed keyevent argv and nothing else does`() {
        assertEquals(
            listOf("input", "keyevent", "66"),
            ok(ShizukuPolicy.validateKeyEvent("enter")).argv
        )
        assertEquals(
            listOf("input", "keyevent", "66"),
            ok(ShizukuPolicy.validateKeyEvent("ENTER")).argv
        )
        listOf("power", "1; reboot", "$(reboot)", "delete").forEach { key ->
            val reason = rejected(ShizukuPolicy.validateKeyEvent(key))
            assertTrue(reason, reason.contains("not allowed"))
        }
    }
}
