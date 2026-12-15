package dev.phoneagent.policy

import dev.phoneagent.actions.Action
import dev.phoneagent.agent.Observation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * DEF-2 / Checkpoint 3 — cross-platform parity: the IDENTICAL vector file
 * (shared/contract/policy-parity-vectors.json) that iOS runs in
 * `PolicyParityTests` is executed here against the Android production policy.
 *
 * `platform=both` vectors must decide identically on both platforms;
 * `platform=ios` vectors are skipped (documented iOS-stronger deltas) and
 * vice versa on iOS. Nothing is skipped silently — skip counts are asserted.
 *
 * Android production source is NOT modified by this test; it verifies it.
 */
class PolicyParityVectorsTest {

    private fun findFile(name: String): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        for (attempt in 0 until 10) {
            val candidate = File(dir, "shared/contract/$name")
            if (candidate.exists()) return candidate
            val parent = dir.parentFile ?: break
            dir = parent
        }
        fail("shared/contract/$name not found above ${System.getProperty("user.dir")}")
        throw IllegalStateException("unreachable")
    }

    private fun engine(confirm: Boolean, stepByStep: Boolean, task: String) = PolicyEngine(
        PolicyEngine.PolicyConfig(
            confirmRiskyActions = confirm,
            taskText = task,
            stepByStep = stepByStep,
        )
    )

    private fun observation(label: String?, password: Boolean): Observation = Observation(
        packageName = null,
        activityName = null,
        treeText = "n1 Button Continue tap",
        hash = "parity",
        nodeCount = 1,
        truncated = false,
        passwordFieldPresent = password,
        nodeLabels = if (label != null) mapOf("n0" to label) else emptyMap(),
    )

    private fun field(v: JsonObject, key: String): String? =
        v[key]?.jsonPrimitive?.contentOrNull

    private fun flag(v: JsonObject, key: String): Boolean =
        v[key]?.jsonPrimitive?.booleanOrNull ?: false

    @Test
    fun `identical shared vectors produce the expected Android decisions`() {
        val text = findFile("policy-parity-vectors.json").readText()
        val root = Json.parseToJsonElement(text).jsonObject
        val vectors = root.getValue("vectors").jsonArray
        assertTrue("vector set must not shrink", vectors.size >= 20)

        var ran = 0
        var skipped = 0
        for (element in vectors) {
            val v = element.jsonObject
            val id = field(v, "id") ?: throw AssertionError("vector without id")
            val platform = field(v, "platform")
                ?: throw AssertionError("$id: platform missing")
            if (platform == "ios") {
                skipped++
                continue
            }
            if (platform != "both" && platform != "android") {
                fail("$id: unknown platform '$platform'")
            }
            runVector(v, id)
            ran++
        }
        assertTrue("most vectors must run on Android (ran=$ran)", ran >= 15)
        assertEquals(
            "exactly the documented ios-only deltas must be skipped (V18, V20, V21i)",
            3, skipped,
        )
    }

    private fun runVector(v: JsonObject, id: String) {
        val confirm = flag(v, "confirm")
        val stepByStep = flag(v, "stepByStep")
        val task = field(v, "task") ?: ""
        val password = flag(v, "passwordFloor")
        val label = field(v, "label")
        val eng = engine(confirm, stepByStep, task)
        val obs = observation(label, password)

        val decision: ActionDecision = when (val actionName = field(v, "action")) {
            "tap" -> eng.checkAction(Action.TapNode("n0"), obs)
            "typeText" -> eng.checkAction(Action.TypeText(field(v, "text") ?: ""), obs)
            "openURL" -> eng.checkAction(Action.OpenUrl(field(v, "url") ?: ""), obs)
            "runShortcut" -> { fail("$id: runShortcut is an ios-only vector"); return }
            else -> { fail("$id: unknown action '$actionName'"); return }
        }

        when (val expect = field(v, "expect")) {
            "allow" -> assertEquals("$id: allow expected ($v)", ActionDecision.Allow, decision)
            "requireApproval" -> {
                if (decision !is ActionDecision.RequireApproval) {
                    fail("$id: expected RequireApproval, got $decision")
                }
                val approval = decision as ActionDecision.RequireApproval
                field(v, "risk")?.let {
                    assertEquals("$id: risk", it, approval.risk.name)
                }
                field(v, "rule")?.let {
                    assertEquals("$id: rule", it, approval.rule)
                }
                field(v, "ruleSuffix")?.let {
                    assertTrue("$id: rule '${approval.rule}' must end with '$it'",
                        approval.rule.endsWith(it))
                }
            }
            "deny" -> {
                if (decision !is ActionDecision.Deny) {
                    fail("$id: expected Deny, got $decision")
                }
                val deny = decision as ActionDecision.Deny
                field(v, "rule")?.let {
                    assertEquals("$id: rule", it, deny.rule)
                }
                field(v, "ruleSuffix")?.let {
                    assertTrue("$id: rule '${deny.rule}' must end with '$it'",
                        deny.rule.endsWith(it))
                }
            }
            else -> fail("$id: unknown expectation '$expect'")
        }
    }
}
