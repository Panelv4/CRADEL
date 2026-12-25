package dev.phoneagent.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The audit writer redacts credentials on the way to disk. Drives the real writer
 * ([AuditJson.write], the function [AuditLog.append] persists) with secrets in several fields.
 */
class AuditRedactionWriteTest {
    private val jwt = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyLTEifQ.c2lnbmF0dXJlMTIzNA"

    private fun entry(raw: String?, body: String?) = AuditLog.Entry(
        timestamp = 1_700_000_000_000,
        runId = "ab12cd34",
        step = 1,
        packageName = "com.example",
        thought = "debugging Bearer sk-live-SECRET123456 for the user",
        action = "open_app",
        result = "token $jwt returned",
        screenChanged = false,
        decision = "allow",
        risk = null,
        approval = null,
        rawModelOutput = raw,
        requestBodyRedacted = body,
    )

    @Test
    fun `an audit write strips Bearer tokens, JWTs and sk- keys`() {
        val line = AuditJson.write(
            entry(
                raw = "Authorization: Bearer abc.DEF-123_xyz and {\"access_token\":\"tok-987654321\"}",
                body = "{\"api_key\":\"sk-proj-ABCDEFGH12345678\",\"messages\":[]}",
            ),
        )
        assertFalse("bearer token leaked", line.contains("abc.DEF-123_xyz"))
        assertFalse("jwt leaked", line.contains(jwt))
        assertFalse("sk- key in thought leaked", line.contains("sk-live-SECRET123456"))
        assertFalse("sk- key in request body leaked", line.contains("sk-proj-ABCDEFGH12345678"))
        assertFalse("access_token value leaked", line.contains("tok-987654321"))
    }

    @Test
    fun `the row stays one valid JSON object with its fields after redaction`() {
        val line = AuditJson.write(entry(raw = "Bearer abc.DEF-123_xyz", body = null))
        assertTrue(line.startsWith("{") && line.endsWith("}"))
        assertFalse(line.contains("\n"))
        assertTrue(line.contains("\"action\":\"open_app\""))
        assertTrue(line.contains("\"pkg\":\"com.example\""))
        assertTrue(line.contains("[redacted]"))
    }

    @Test
    fun `ordinary audit text is written unchanged`() {
        val line = AuditJson.write(entry(raw = "tap the Wi-Fi row", body = null))
        assertTrue(line.contains("\"raw\":\"tap the Wi-Fi row\""))
    }
}
