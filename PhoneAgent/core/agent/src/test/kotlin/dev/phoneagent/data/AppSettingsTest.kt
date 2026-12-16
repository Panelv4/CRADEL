package dev.phoneagent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {

    @Test
    fun `defaults target a local llama cpp server`() {
        val s = AppSettings()
        assertEquals("http://127.0.0.1:8080/v1", s.baseUrl)
        assertTrue(s.localOnly)
        assertEquals(ObservationMode.TEXT_ONLY, s.observationMode)
        assertEquals(dev.phoneagent.agent.ActionSpeed.FAST, s.actionSpeed)
        assertFalse(s.experimentalEventPacing)
        assertFalse(s.experimentalStaleScreenGuard)
        assertTrue(s.copy(experimentalEventPacing = true).sanitized().experimentalEventPacing)
        assertEquals(30, s.maxSteps)
        assertTrue(s.wakeWord)
        assertTrue(s.speakResults)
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

    @Test
    fun `vision image defaults favour latency and jpeg quality is clamped`() {
        // Latency spec: default longest edge 768 px (was 1024) and quality 70 (was 80).
        val defaults = AppSettings()
        assertEquals(768, defaults.imageMaxDimension)
        assertEquals(70, defaults.jpegQuality)
        assertEquals(768, defaults.sanitized().imageMaxDimension)
        assertEquals(30, AppSettings(jpegQuality = 1).sanitized().jpegQuality)
        assertEquals(95, AppSettings(jpegQuality = 999).sanitized().jpegQuality)
        assertEquals(70, AppSettings(jpegQuality = 70).sanitized().jpegQuality)
    }

    @Test
    fun `context window defaults to 8192 and is clamped to the slider range`() {
        assertEquals(8192, AppSettings().contextWindow)
        assertEquals(8192, AppSettings().sanitized().contextWindow)
        // Below the floor / above the ceiling both snap into range.
        assertEquals(
            AppSettings.CONTEXT_WINDOW_RANGE.first,
            AppSettings(contextWindow = 128).sanitized().contextWindow
        )
        assertEquals(
            AppSettings.CONTEXT_WINDOW_RANGE.last,
            AppSettings(contextWindow = 999_999).sanitized().contextWindow
        )
        // The value is usable as-is after sanitize (no further rounding surprises).
        assertEquals(4096, AppSettings(contextWindow = 4096).sanitized().contextWindow)
    }

    @Test
    fun `new inference settings default safely and survive sanitize`() {
        val defaults = AppSettings()
        assertEquals("auto", defaults.modelProfile)
        assertEquals(0, defaults.modelTimeoutSeconds)
        assertFalse(defaults.grammarConstrained)
        // The F1 fix must stay on unless someone explicitly opts out for the E2 matrix.
        assertTrue(defaults.schemaConstrained)
        assertEquals(ObservationMode.TEXT_ONLY, defaults.observationMode)

        assertEquals("auto", AppSettings(modelProfile = "bogus").sanitized().modelProfile)
        assertEquals("hosted", AppSettings(modelProfile = "hosted").sanitized().modelProfile)
        assertEquals(0, AppSettings(modelTimeoutSeconds = 0).sanitized().modelTimeoutSeconds)
        assertEquals(0, AppSettings(modelTimeoutSeconds = -5).sanitized().modelTimeoutSeconds)
        assertEquals(15, AppSettings(modelTimeoutSeconds = 10).sanitized().modelTimeoutSeconds)
        assertEquals(900, AppSettings(modelTimeoutSeconds = 9_999).sanitized().modelTimeoutSeconds)
        assertTrue(AppSettings(grammarConstrained = true).sanitized().grammarConstrained)
        assertEquals(
            ObservationMode.ADAPTIVE,
            AppSettings(observationMode = ObservationMode.ADAPTIVE).sanitized().observationMode
        )
    }

}
