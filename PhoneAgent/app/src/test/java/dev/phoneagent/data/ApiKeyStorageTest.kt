package dev.phoneagent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2-2: per-profile key blob naming — one profile can never read another's key. */
class ApiKeyStorageTest {

    @Test
    fun `blob keys are distinct per profile`() {
        val a = ApiKeyStorage.blobKey("default")
        val b = ApiKeyStorage.blobKey("openrouter")
        assertTrue(a != b)
        assertEquals("api_key_blob::default", a)
    }

    @Test
    fun `default profile falls back to the legacy single-slot blob`() {
        val order = ApiKeyStorage.readOrder(ProviderProfile.DEFAULT_ID)
        assertEquals(ApiKeyStorage.blobKey(ProviderProfile.DEFAULT_ID), order.first())
        assertTrue("legacy key must remain readable for the migrated default profile",
            order.contains(ApiKeyStorage.LEGACY_BLOB_KEY))
    }

    @Test
    fun `non-default profiles never read the legacy blob`() {
        for (id in listOf("openrouter", "cloud-1", "x")) {
            val order = ApiKeyStorage.readOrder(id)
            assertFalse("profile $id must not fall back to the legacy key",
                order.contains(ApiKeyStorage.LEGACY_BLOB_KEY))
            assertEquals(listOf(ApiKeyStorage.blobKey(id)), order)
        }
    }

    @Test
    fun `legacy blob key itself is outside every profile namespace`() {
        // The raw legacy key must not equal any generated profile key, otherwise a
        // profile could shadow it.
        val legacy = ApiKeyStorage.LEGACY_BLOB_KEY
        assertTrue(ApiKeyStorage.readOrder("default").first() != legacy)
        assertFalse(ApiKeyStorage.blobKey(legacy) == legacy)
    }
}
