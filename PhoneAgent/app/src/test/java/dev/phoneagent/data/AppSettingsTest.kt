package dev.phoneagent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {

    @Test
    fun `defaults target a local llama cpp server`() {
        val s = AppSettings()
        assertEquals("http://127.0.0.1:8080/v1", s.baseUrl)
        assertTrue(s.localOnly)
        assertEquals(ObservationMode.TEXT_ONLY, s.observationMode)
        assertEquals(30, s.maxSteps)
    }

    @Test
    fun `sanitize trims url and strips trailing slash`() {
        val s = AppSettings(baseUrl = "  http://127.0.0.1:8080/v1/ ").sanitized()
        assertEquals("http://127.0.0.1:8080/v1", s.baseUrl)
    }

    @Test
    fun `step limit can never be disabled by a bad value`() {
        assertEquals(5, AppSettings(maxSteps = 0).sanitized().maxSteps)
        assertEquals(5, AppSettings(maxSteps = -99).sanitized().maxSteps)
        assertEquals(100, AppSettings(maxSteps = 5_000).sanitized().maxSteps)
    }

    @Test
    fun `runtime and image size are clamped`() {
        assertEquals(1, AppSettings(maxRuntimeMinutes = 0).sanitized().maxRuntimeMinutes)
        assertEquals(512, AppSettings(imageMaxDimension = 10).sanitized().imageMaxDimension)
    }
}
