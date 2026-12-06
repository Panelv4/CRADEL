package dev.phoneagent.ui.setup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P3.8: Android runtime permissions remain user-controlled — the state machine can
 * only report GRANTED when Android actually granted, and granted permissions are
 * never re-requested (P3.5).
 */
class PermissionStatusTest {

    @Test
    fun `granted is reported only when android granted`() {
        assertEquals(
            PermissionStatus.GRANTED,
            PermissionStatusPolicy.ofRuntime(granted = true, everRequested = false, canShowRationale = false),
        )
        assertEquals(
            PermissionStatus.GRANTED,
            PermissionStatusPolicy.ofRuntime(granted = true, everRequested = true, canShowRationale = true),
        )
    }

    @Test
    fun `before the first ask the state is not requested, not denied`() {
        assertEquals(
            PermissionStatus.NOT_REQUESTED,
            PermissionStatusPolicy.ofRuntime(granted = false, everRequested = false, canShowRationale = false),
        )
    }

    @Test
    fun `denied once stays askable and permanent denial points to settings`() {
        assertEquals(
            PermissionStatus.DENIED,
            PermissionStatusPolicy.ofRuntime(granted = false, everRequested = true, canShowRationale = true),
        )
        assertEquals(
            PermissionStatus.PERMANENTLY_DENIED,
            PermissionStatusPolicy.ofRuntime(granted = false, everRequested = true, canShowRationale = false),
        )
    }

    @Test
    fun `no input combination fabricates a grant`() {
        for (granted in listOf(false, false, false, true)) {
            for (requested in listOf(false, true)) {
                for (rationale in listOf(false, true)) {
                    val status = PermissionStatusPolicy.ofRuntime(granted, requested, rationale)
                    if (status == PermissionStatus.GRANTED) {
                        assertTrue("grant fabricated for ($granted,$requested,$rationale)", granted)
                    }
                }
            }
        }
    }

    @Test
    fun `system-settings permissions are never claimed granted while off`() {
        assertEquals(PermissionStatus.REQUIRES_SYSTEM_SETTINGS, PermissionStatusPolicy.ofSystemSetting(false))
        assertEquals(PermissionStatus.GRANTED, PermissionStatusPolicy.ofSystemSetting(true))
    }

    @Test
    fun `granted runtime permissions are never re-requested`() {
        assertFalse(PermissionStatusPolicy.shouldRequestRuntime(granted = true))
        assertTrue(PermissionStatusPolicy.shouldRequestRuntime(granted = false))
    }

    @Test
    fun `rationale explains why before any dialog`() {
        assertTrue(PermissionStatusPolicy.NOTIFICATION_RATIONALE.contains("Notifications"))
        assertTrue(PermissionStatusPolicy.NOTIFICATION_RATIONALE.contains("approval"))
    }
}
