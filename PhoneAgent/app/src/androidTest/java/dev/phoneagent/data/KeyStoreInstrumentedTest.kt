package dev.phoneagent.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P9-1 / R9 — AndroidKeyStore can ONLY be proven on a device or emulator: the JVM
 * suite deliberately does not touch it (audit: "KeyStore not unit-tested (Android-only)").
 * This is the instrumented counterpart: round-trip, per-profile isolation, masking.
 */
@RunWith(AndroidJUnit4::class)
class KeyStoreInstrumentedTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val ids = listOf(ProviderProfile.DEFAULT_ID, "it-profile-a", "it-profile-b")

    @Before
    fun wipe() = runBlocking {
        ids.forEach { KeyStore(context).clear(it) }
    }

    @After
    fun cleanup() = runBlocking {
        ids.forEach { KeyStore(context).clear(it) }
    }

    @Test
    fun roundTripSaveLoadClear() = runBlocking {
        val store = KeyStore(context)
        assertFalse(store.hasApiKey())

        store.saveApiKey("sk-instrumented-secret")
        assertEquals("sk-instrumented-secret", store.loadApiKey())
        assertTrue(store.hasApiKey())

        store.clear()
        assertNull(store.loadApiKey())
        assertFalse(store.hasApiKey())
    }

    @Test
    fun perProfileIsolation() = runBlocking {
        val store = KeyStore(context)
        store.saveApiKey("it-profile-a", "alpha-key")
        store.saveApiKey("it-profile-b", "beta-key")

        assertEquals("alpha-key", store.loadApiKey("it-profile-a"))
        assertEquals("beta-key", store.loadApiKey("it-profile-b"))

        store.clear("it-profile-a")
        assertNull("cleared profile must forget", store.loadApiKey("it-profile-a"))
        assertEquals(
            "other profile must be untouched",
            "beta-key",
            store.loadApiKey("it-profile-b"),
        )
    }

    @Test
    fun maskedKeyNeverLeaksTheSecret() = runBlocking {
        val store = KeyStore(context)
        store.saveApiKey("it-profile-a", "sk-abcdefghijklmnop")

        val masked = store.maskedApiKey("it-profile-a")
        // Masking rule: eight dots + the real last four characters of the stored key.
        // "sk-abcdefghijklmnop" ends in "mnop" (the old "cdef" expectation never ran:
        // this workflow died with exit 127 before the emulator booted, so the suite
        // had in fact never executed until it was fixed).
        assertEquals("••••••••mnop", masked)
        assertNotEquals(masked, store.loadApiKey("it-profile-a"))

        // toString is a standing redaction rule (R10): never contains the key.
        assertFalse(store.toString().contains("sk-abcdefghijklmnop"))
        assertTrue(store.toString().contains("redacted"))
    }
}
