package dev.phoneagent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2-3: templates, form validation, D17a kind cross-check, consent-after-edit. */
class ProviderTemplatesTest {

    @Test
    fun `d3 shortlist has the four ratified templates with the right kinds`() {
        assertEquals(
            listOf("Termux llama.cpp", "OpenRouter", "OpenAI-compatible", "Google Gemini"),
            ProviderTemplates.ALL.map { it.label },
        )
        val byLabel = ProviderTemplates.ALL.associateBy { it.label }
        assertEquals(ProviderProfile.Kind.LOCAL, byLabel.getValue("Termux llama.cpp").kind)
        assertEquals(ProviderProfile.Kind.CLOUD, byLabel.getValue("OpenRouter").kind)
        assertEquals(ProviderProfile.Kind.CLOUD, byLabel.getValue("OpenAI-compatible").kind)
        assertEquals(ProviderProfile.Kind.CLOUD, byLabel.getValue("Google Gemini").kind)
        assertEquals("gemini-3.1-flash-lite", byLabel.getValue("Google Gemini").modelName)
        // The Gemini template must select the Gemini wire protocol (provider switching).
        assertEquals(
            dev.phoneagent.llm.ProviderProtocol.GEMINI,
            dev.phoneagent.llm.ProviderProtocol.fromBaseUrl(
                byLabel.getValue("Google Gemini").baseUrl
            ),
        )
        // Local template must be loopback so runs work with localOnly on
        assertTrue(
            dev.phoneagent.llm.EndpointClassifier.classify(
                byLabel.getValue("Termux llama.cpp").baseUrl
            )!!.isLoopback
        )
    }

    @Test
    fun `validate requires label url model and a parseable url`() {
        assertNotNull(ProviderForm.validate("", "http://127.0.0.1:1/v1", "m"))
        assertNotNull(ProviderForm.validate("x", "   ", "m"))
        // EndpointClassifier is lenient (anything parses as a host with a default
        // scheme) — genuinely rejected forms: wrong scheme and no authority.
        assertNotNull(ProviderForm.validate("x", "ftp://example.com/v1", "m"))
        assertNotNull(ProviderForm.validate("x", "http://", "m"))
        assertNotNull(ProviderForm.validate("x", "http://127.0.0.1:1/v1", "  "))
        assertNull(ProviderForm.validate("x", " http://127.0.0.1:1/v1 ", " m "))
    }

    @Test
    fun `newId never collides with existing profiles`() {
        assertEquals("p1", ProviderForm.newId(emptyList()))
        assertEquals(
            "p3",
            ProviderForm.newId(
                listOf(
                    ProviderProfile("p1", "a", "u", "m", ProviderProfile.Kind.LOCAL),
                    ProviderProfile("p2", "b", "u", "m", ProviderProfile.Kind.LOCAL),
                    ProviderProfile("default", "d", "u", "m", ProviderProfile.Kind.LOCAL),
                )
            )
        )
        // p2 exists but p1 is free
        assertEquals(
            "p1",
            ProviderForm.newId(
                listOf(
                    ProviderProfile("default", "d", "u", "m", ProviderProfile.Kind.LOCAL),
                    ProviderProfile("p2", "b", "u", "m", ProviderProfile.Kind.LOCAL),
                )
            )
        )
    }

    @Test
    fun `kind warning fires only on mismatch (D17a cross-check)`() {
        // Matched pairs: no warning
        assertNull(
            ProviderForm.kindWarning(ProviderProfile.Kind.LOCAL, "http://127.0.0.1:8080/v1")
        )
        assertNull(
            ProviderForm.kindWarning(ProviderProfile.Kind.CLOUD, "https://openrouter.ai/api/v1")
        )
        // Mismatches: warnings both ways
        val localButRemote = ProviderForm.kindWarning(
            ProviderProfile.Kind.LOCAL, "https://openrouter.ai/api/v1"
        )
        assertNotNull(localButRemote)
        assertTrue(localButRemote!!.contains("CLOUD"))
        val cloudButLocal = ProviderForm.kindWarning(
            ProviderProfile.Kind.CLOUD, "http://localhost:8080/v1"
        )
        assertNotNull(cloudButLocal)
        assertTrue(cloudButLocal!!.contains("LOCAL"))
        // Unparseable URL (rejected scheme): no kind warning (validate() rejects it first)
        assertNull(ProviderForm.kindWarning(ProviderProfile.Kind.LOCAL, "ftp://example.com"))
    }

    @Test
    fun `cloud activation requires local-only off, local never does`() {
        val cloud = ProviderProfile(
            "c", "Cloud", "https://x/v1", "m", ProviderProfile.Kind.CLOUD
        )
        val local = ProviderProfile(
            "l", "Local", "http://127.0.0.1:8080/v1", "m", ProviderProfile.Kind.LOCAL
        )
        assertNotNull(ProviderForm.canActivate(cloud, localOnly = true))
        assertNull(ProviderForm.canActivate(cloud, localOnly = false))
        assertNull(ProviderForm.canActivate(local, localOnly = true))
        assertNull(ProviderForm.canActivate(local, localOnly = false))
    }

    @Test
    fun `consent survives edits only when the kind is unchanged`() {
        val granted = ProviderProfile(
            "c", "Cloud", "https://a/v1", "m",
            ProviderProfile.Kind.CLOUD, screenshotsConsented = true,
        )
        assertTrue(ProviderForm.consentAfterEdit(granted, ProviderProfile.Kind.CLOUD))
        assertFalse(
            "changing kind is a new destination — consent restarts off",
            ProviderForm.consentAfterEdit(granted, ProviderProfile.Kind.LOCAL)
        )
        assertFalse(
            ProviderForm.consentAfterEdit(
                granted.copy(screenshotsConsented = false),
                ProviderProfile.Kind.CLOUD
            )
        )
        assertFalse(ProviderForm.consentAfterEdit(null, ProviderProfile.Kind.CLOUD))
    }
}
