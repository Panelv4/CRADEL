package dev.phoneagent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The JSONL field contract (master prompt §19.1 / Phase 1 task P1-1). Every field the
 * audit log promises must appear in the written line — this is the test the acceptance
 * criterion refers to ("unit tests over AuditLog.toJson for every field").
 */
class AuditJsonTest {

    private fun fullEntry() = AuditLog.Entry(
        timestamp = 1_700_000_000_000,
        runId = "ab12cd34",
        step = 3,
        packageName = "com.android.settings",
        thought = "open wifi",
        action = "tap node n1",
        result = "clicked node n1",
        screenChanged = true,
        decision = "allow",
        risk = null,
        approval = null,
        rawModelOutput = """{"thought":"tap","action":"tap_node"}""",
        parsedJson = """{"action":"tap_node"}""",
        finishReason = "stop",
        constraintsSent = true,
        rung = "json_schema",
        policyDecision = "approval:granted",
        relevance = "off_task",
        contextContractTokens = 4_321,
        executionStarted = true,
        settled = true,
        verified = true,
        retryOf = 1,
        attemptRetries = 2,
        budgetMs = 120_000,
        latenciesMs = linkedMapOf("capture" to 12L, "model" to 345L),
        requestHash = "deadbeefcafe0001",
        requestChars = 2_048,
        requestBodyRedacted = "model=m messages=hi",
        providerId = "default",
        providerKind = "LOCAL",
        visionConsent = false
    )

    @Test
    fun `every field is present in the written line`() {
        val json = AuditJson.write(fullEntry())
        val keys = listOf(
            "\"ts\":", "\"run\":", "\"step\":", "\"pkg\":", "\"thought\":", "\"action\":",
            "\"result\":", "\"changed\":", "\"decision\":", "\"risk\":", "\"approval\":",
            "\"raw\":", "\"parsed\":", "\"finish\":", "\"schema\":",
            // P1-1 additions
            "\"rung\":", "\"policy\":", "\"ctx_tokens\":", "\"executed\":", "\"settled\":",
            "\"verified\":", "\"retry_of\":", "\"retries\":", "\"budget_ms\":",
            "\"latencies_ms\":", "\"req_hash\":", "\"req_chars\":", "\"request_body\":",
            // P2-4 additions (R4 evidence)
            "\"provider\":", "\"provider_kind\":", "\"vision_consent\":",
            // P2 (task-state) addition
            "\"relevance\":"
        )
        for (key in keys) {
            assertTrue("missing $key in $json", json.contains(key))
        }
    }

    @Test
    fun `P1-1 values are written verbatim`() {
        val json = AuditJson.write(fullEntry())
        assertTrue(json.contains("\"rung\":\"json_schema\""))
        assertTrue(json.contains("\"policy\":\"approval:granted\""))
        assertTrue(json.contains("\"ctx_tokens\":4321"))
        assertTrue(json.contains("\"executed\":true"))
        assertTrue(json.contains("\"settled\":true"))
        assertTrue(json.contains("\"verified\":true"))
        assertTrue(json.contains("\"retry_of\":1"))
        assertTrue(json.contains("\"retries\":2"))
        assertTrue(json.contains("\"budget_ms\":120000"))
        assertTrue(json.contains("\"req_hash\":\"deadbeefcafe0001\""))
        assertTrue(json.contains("\"req_chars\":2048"))
        assertTrue(json.contains("\"request_body\":\"model=m messages=hi\""))
        // P2-4: provider identity + consent are part of the line (R4)
        assertTrue(json.contains("\"provider\":\"default\""))
        assertTrue(json.contains("\"provider_kind\":\"LOCAL\""))
        assertTrue(json.contains("\"vision_consent\":false"))
        // P2: task-state relevance is on the line
        assertTrue(json.contains("\"relevance\":\"off_task\""))
    }

    @Test
    fun `latencies are a flat object keyed by stage`() {
        val json = AuditJson.write(fullEntry())
        assertTrue(json.contains("\"latencies_ms\":{\"capture\":12,\"model\":345}"))
    }

    @Test
    fun `absent fields are explicit nulls not missing keys`() {
        val json = AuditJson.write(
            AuditLog.Entry(
                timestamp = 1,
                runId = "r",
                step = 0,
                packageName = null,
                thought = null,
                action = "(screen check)",
                result = "ok",
                screenChanged = false,
                decision = "deny-screen",
                risk = null,
                approval = null
            )
        )
        for (key in listOf(
            "\"rung\":null", "\"policy\":null", "\"ctx_tokens\":null",
            "\"executed\":null", "\"settled\":null", "\"verified\":null",
            "\"retry_of\":null", "\"retries\":null", "\"budget_ms\":null",
            "\"latencies_ms\":null", "\"req_hash\":null", "\"req_chars\":null",
            "\"request_body\":null",
            "\"provider\":null", "\"provider_kind\":null", "\"vision_consent\":null",
            "\"relevance\":null",
            "\"raw\":null", "\"schema\":null"
        )) {
            assertTrue("missing $key in $json", json.contains(key))
        }
    }

    @Test
    fun `strings are escaped like the rest of the log`() {
        val json = AuditJson.write(
            fullEntry().copy(policyDecision = "allow \"quoted\"\nline")
        )
        assertTrue(json.contains("\"policy\":\"allow \\\"quoted\\\"\\nline\""))
        // The line must stay a single physical line (JSONL invariant).
        assertEquals(-1, json.indexOf('\n'))
    }
}
