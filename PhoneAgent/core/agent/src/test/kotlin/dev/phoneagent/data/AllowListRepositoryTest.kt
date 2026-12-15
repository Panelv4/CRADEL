package dev.phoneagent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AllowListRepositoryTest {

    @Test
    fun `allow and deny are mutually exclusive`() {
        var s = AllowListRepository.deny(AppSettings(), "com.example.app")
        assertTrue(s.denylist.contains("com.example.app"))
        s = AllowListRepository.allow(s, "com.example.app")
        assertTrue(s.allowlist.contains("com.example.app"))
        assertFalse(s.denylist.contains("com.example.app"))
    }

    @Test
    fun `clear removes from both lists`() {
        var s = AllowListRepository.allow(AppSettings(), "com.example.app")
        s = AllowListRepository.deny(s, "com.example.app")
        s = AllowListRepository.clear(s, "com.example.app")
        assertTrue(s.allowlist.isEmpty())
        assertTrue(s.denylist.isEmpty())
    }

    @Test
    fun `package ids are normalized to lowercase`() {
        assertEquals("com.example.app", AllowListRepository.normalize("  COM.Example.App "))
    }

    @Test
    fun `invalid package ids are rejected`() {
        assertNull(AllowListRepository.normalize(""))
        assertNull(AllowListRepository.normalize("not a package"))
        assertNull(AllowListRepository.normalize("nodots"))
    }

    @Test
    fun `invalid input leaves settings untouched`() {
        val before = AppSettings()
        assertEquals(before, AllowListRepository.allow(before, "bad id"))
    }

    @Test
    fun `membership check is case insensitive`() {
        assertTrue(AllowListRepository.contains(setOf("com.example.app"), "COM.EXAMPLE.APP"))
    }
}
