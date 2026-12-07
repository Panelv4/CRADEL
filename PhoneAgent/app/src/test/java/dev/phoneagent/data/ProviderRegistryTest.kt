package dev.phoneagent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2-1: provider registry codec, migration, and active-profile selection. */
class ProviderRegistryTest {

    private val defaultProfile = ProviderProfile(
        id = ProviderProfile.DEFAULT_ID,
        label = "Default endpoint",
        baseUrl = "http://127.0.0.1:8080/v1",
        modelName = "LFM2.5-VL",
        kind = ProviderProfile.Kind.LOCAL,
        screenshotsConsented = false,
    )

    @Test
    fun `codec round-trips every field`() {
        val profiles = listOf(
            defaultProfile,
            ProviderProfile(
                id = "openrouter",
                label = "OpenRouter",
                baseUrl = "https://openrouter.ai/api/v1",
                modelName = "some/hosted-model",
                kind = ProviderProfile.Kind.CLOUD,
                screenshotsConsented = true,
            ),
        )
        val decoded = ProviderCodec.decode(ProviderCodec.encode(profiles))
        assertEquals(profiles, decoded)
    }

    @Test
    fun `consent defaults to false when the field is absent`() {
        // Forward compatibility: an older payload without the consent key stays safe.
        val decoded = ProviderCodec.decode(
            """[{"id":"x","label":"X","baseUrl":"https://h/v1","modelName":"m","kind":"CLOUD"}]"""
        )
        assertNotNull(decoded)
        assertFalse(decoded!!.single().screenshotsConsented)
    }

    @Test
    fun `decode heals a model id polluted with pasted multiline junk`() {
        // The corruption seen in the field: the id on line one, a pasted paragraph
        // after it. The healed value must be the bare id — otherwise it goes out in
        // the request and comes back echoed inside the provider's 404.
        val raw = """[{"id":"g","label":"Groq",
            "baseUrl":"https://api.groq.com/openai/v1",
            "modelName":"openai/gpt-oss-120b\nBrow ridge off ...\nrelative to the nose.20b",
            "kind":"CLOUD"}]""".trimIndent()
        val decoded = ProviderCodec.decode(raw)
        assertNotNull(decoded)
        assertEquals("openai/gpt-oss-120b", decoded!!.single().modelName)
        // every single-line field is healed, and the rest survives
        assertEquals("Groq", decoded.single().label)
        assertEquals("https://api.groq.com/openai/v1", decoded.single().baseUrl)
        assertEquals(ProviderProfile.Kind.CLOUD, decoded.single().kind)
    }

    @Test
    fun `form validation rejects whitespace inside the model id`() {
        assertNotNull(
            ProviderForm.validate(
                "Groq",
                "https://api.groq.com/openai/v1",
                "openai/gpt-oss-120b\nrelative to the nose",
            )
        )
        assertNotNull(ProviderForm.validate("Groq", "https://api.groq.com/openai/v1", "two words"))
        assertNull(
            ProviderForm.validate("Groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-120b")
        )
        // a multi-line label is rejected too — the card renders it inline
        assertNotNull(
            ProviderForm.validate("Groq\nextra", "https://api.groq.com/openai/v1", "openai/gpt-oss-120b")
        )
    }

    @Test
    fun `malformed registry decodes to null not to a guess`() {
        assertNull(ProviderCodec.decode("not json"))
        assertNull(ProviderCodec.decode("[{\"id\":"))
        assertNull(ProviderCodec.decode(null))
        assertNull(ProviderCodec.decode("   "))
    }

    @Test
    fun `migration marks loopback local and everything else cloud`() {
        assertEquals(
            ProviderProfile.Kind.LOCAL,
            ProviderMigration.kindFor("http://127.0.0.1:8080/v1")
        )
        assertEquals(
            ProviderProfile.Kind.LOCAL,
            ProviderMigration.kindFor("http://localhost:8080")
        )
        assertEquals(
            ProviderProfile.Kind.LOCAL,
            ProviderMigration.kindFor("http://[::1]:8080/v1")
        )
        // Non-loopback leaves the phone — consent-gated (conservative labeling)
        assertEquals(
            ProviderProfile.Kind.CLOUD,
            ProviderMigration.kindFor("https://openrouter.ai/api/v1")
        )
        assertEquals(
            ProviderProfile.Kind.CLOUD,
            ProviderMigration.kindFor("http://192.168.1.20:8080/v1")
        )
        // Unparseable URLs are never treated as staying on device
        assertEquals(ProviderProfile.Kind.CLOUD, ProviderMigration.kindFor("not a url"))
    }

    @Test
    fun `initial profile preserves the legacy slot and never pre-grants consent`() {
        val p = ProviderMigration.initialProfile("http://127.0.0.1:8080/v1/", "  qwen3  ")
        assertEquals(ProviderProfile.DEFAULT_ID, p.id)
        assertEquals("http://127.0.0.1:8080/v1", p.baseUrl) // trailing slash trimmed
        assertEquals("qwen3", p.modelName) // whitespace trimmed
        assertEquals(ProviderProfile.Kind.LOCAL, p.kind)
        assertFalse(p.screenshotsConsented)

        val cloud = ProviderMigration.initialProfile("https://api.example.com/v1", "m")
        assertEquals(ProviderProfile.Kind.CLOUD, cloud.kind)
        assertFalse("D18a: consent starts off", cloud.screenshotsConsented)
    }

    @Test
    fun `active selection prefers the configured id then first then fallback`() {
        val a = defaultProfile
        val b = defaultProfile.copy(id = "b", baseUrl = "https://b/v1")
        assertEquals(b, ProviderSelection.activeOrInitial(listOf(a, b), "b", "x", "y"))
        assertEquals(a, ProviderSelection.activeOrInitial(listOf(a, b), "missing", "x", "y"))
        assertEquals(a, ProviderSelection.activeOrInitial(listOf(a, b), null, "x", "y"))
        // Empty registry: derive from the legacy fallback rather than failing a run
        val fallback = ProviderSelection.activeOrInitial(emptyList(), null, "http://10.0.0.2:9", "m2")
        assertEquals("http://10.0.0.2:9", fallback.baseUrl)
        assertEquals("m2", fallback.modelName)
        assertEquals(ProviderProfile.Kind.CLOUD, fallback.kind)
    }

    @Test
    fun `active selection never resurrects consent for a switched profile`() {
        val granted = defaultProfile.copy(id = "cloud", kind = ProviderProfile.Kind.CLOUD,
            screenshotsConsented = true)
        val fresh = defaultProfile.copy(id = "other-cloud", kind = ProviderProfile.Kind.CLOUD)
        val active = ProviderSelection.activeOrInitial(listOf(granted, fresh), "other-cloud", "u", "m")
        assertFalse("consent is per provider (D18a)", active.screenshotsConsented)
    }
}
