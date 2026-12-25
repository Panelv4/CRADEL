package dev.phoneagent.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditRedactorTest {
    @Test
    fun `JSON token fields are masked`() {
        val line = """{"event":"auth","access_token":"sk-abcdef123456","refresh_token":"rt_987654321"}"""
        val out = AuditRedactor.redact(line)
        assertFalse(out.contains("sk-abcdef123456"))
        assertFalse(out.contains("rt_987654321"))
        assertTrue(out.contains("\"event\":\"auth\""))
    }

    @Test
    fun `authorization headers and bearer tokens are masked`() {
        val out = AuditRedactor.redact("Authorization: Bearer abc.DEF-123_xyz")
        assertFalse(out.contains("abc.DEF-123_xyz"))
    }

    @Test
    fun `raw JWTs are masked even outside a known field`() {
        val jwt = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiIxMjM0In0.c2lnbmF0dXJl"
        assertFalse(AuditRedactor.redact("id=$jwt done").contains(jwt))
    }

    @Test
    fun `developer key shapes are masked`() {
        assertFalse(AuditRedactor.redact("key sk-proj-AAAAAAAAAAAA").contains("sk-proj-AAAAAAAAAAAA"))
    }

    @Test
    fun `ordinary audit text is left alone`() {
        val line = "tool=open_app package=com.example result=ok"
        assertTrue(AuditRedactor.redact(line) == line)
    }

    @Test
    fun `TokenSet redacted copy carries no secrets`() {
        val t = TokenSet(accessToken = "a", refreshToken = "r", idToken = "i", expiresAtEpochMs = 0)
        val r = t.redacted()
        assertTrue(r.accessToken == TokenSet.REDACTED && r.refreshToken == null && r.idToken == null)
    }

    @Test
    fun `word-boundary keeps ordinary words that contain sk- intact`() {
        val line = "launch desk-lamp-tools now"
        assertTrue(AuditRedactor.redact(line) == line)
    }
}
