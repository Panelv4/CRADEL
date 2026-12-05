package dev.phoneagent.llm

import dev.phoneagent.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P6-1 (G1/D4): the honest-backend contract — ON_DEVICE refuses a run with a
 * truthful message instead of pretending to work; usable backends never refuse;
 * every kind explains itself; the default stays the Termux sidecar.
 */
class BackendKindTest {

    @Test
    fun `ON_DEVICE refuses to start a run — with the missing pieces named`() {
        val reason = BackendKind.ON_DEVICE.runRefusal()
        assertNotNull("ON_DEVICE must refuse", reason)
        assertTrue(reason!!, reason.contains("not in this build"))
        assertTrue("names the missing native pieces", reason.contains("NDK"))
        assertTrue("points at the working path", reason.contains("Termux"))
    }

    @Test
    fun `usable backends never refuse`() {
        assertNull(BackendKind.LLAMA_SERVER.runRefusal())
        assertNull(BackendKind.HOSTED.runRefusal())
    }

    @Test
    fun `every backend has a non-blank explanation`() {
        for (kind in BackendKind.entries) {
            assertTrue("explain() blank for $kind", kind.explain().isNotBlank())
        }
    }

    @Test
    fun `default setting keeps the Termux sidecar — no silent engine switch`() {
        assertEquals(BackendKind.LLAMA_SERVER, AppSettings().backendKind)
    }

    @Test
    fun `local-only semantics unchanged — ON_DEVICE counts as local`() {
        assertTrue(BackendKind.ON_DEVICE.isLocal)
        assertTrue(BackendKind.LLAMA_SERVER.isLocal)
        assertEquals(false, BackendKind.HOSTED.isLocal)
    }
}
