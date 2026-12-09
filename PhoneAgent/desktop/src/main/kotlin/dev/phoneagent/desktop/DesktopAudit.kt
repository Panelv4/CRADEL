package dev.phoneagent.desktop

import dev.phoneagent.agent.StepRecord
import java.io.File
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Desktop audit writer — the SAME JSONL line format as Android's
 * `AuditJson` in `:app` (keys pinned to `shared/contract/audit-schema.json`).
 *
 * Why a second writer instead of sharing `AuditJson`: that object lives next to
 * the Context-coupled `AuditLog` class in `:app`. The schema is the contract;
 * [REQUIRED_KEYS] is pinned here and asserted by tests so drift fails CI.
 * Fields Android fills from its UI broker (risk/approval/policy_explain are
 * per-step there via the runtime's pending state) are passed in by the caller —
 * the CLI mirrors AgentRuntime's post-run assembly semantics.
 */
object DesktopAudit {

    /** Exact key set AuditJson emits — pinned; a mismatch fails DesktopLoopIT. */
    val REQUIRED_KEYS: List<String> = listOf(
        "ts", "run", "step", "pkg", "thought", "action", "result", "changed",
        "decision", "risk", "approval", "raw", "parsed", "finish", "schema",
        "rung", "policy", "relevance", "policy_explain", "ctx_tokens",
        "executed", "settled", "verified", "retry_of", "retries", "budget_ms",
        "latencies_ms", "req_hash", "req_chars", "request_body", "provider",
        "provider_kind", "vision_consent",
    )

    private fun s(v: String?) = v?.let(::JsonPrimitive) ?: JsonNull
    private fun n(v: Int?) = v?.let(::JsonPrimitive) ?: JsonNull
    private fun n(v: Long?) = v?.let(::JsonPrimitive) ?: JsonNull
    private fun b(v: Boolean?) = v?.let(::JsonPrimitive) ?: JsonNull

    /** One JSONL row per loop step — field-for-field like AuditJson.write. */
    fun stepLine(
        runId: String,
        step: StepRecord,
        decision: String?,
        risk: String?,
        approval: String?,
        policyExplain: String?,
        providerId: String,
        providerKind: String,
    ): String = buildJsonObject {
        put("ts", step.atMillis)
        put("run", runId)
        put("step", step.index)
        put("pkg", s(step.packageName))
        put("thought", s(step.thought))
        put("action", s(step.actionDetail))
        put("result", s(step.result))
        put("changed", b(step.screenChanged))
        put("decision", s(decision))
        put("risk", s(risk))
        put("approval", s(approval))
        put("raw", s(step.rawModelOutput))
        put("parsed", s(step.parsedJson))
        put("finish", s(step.finishReason))
        put("schema", b(step.constraintsSent))
        put("rung", s(step.rung))
        put("policy", s(step.policyDecision))
        put("relevance", s(step.relevance))
        put("policy_explain", s(policyExplain))
        put("ctx_tokens", n(step.contextContractTokens))
        put("executed", b(step.executionStarted))
        put("settled", b(step.settled))
        put("verified", b(step.verified))
        put("retry_of", n(step.retryOf))
        put("retries", n(step.attemptRetries))
        put("budget_ms", n(step.budgetMs))
        put(
            "latencies_ms",
            step.latenciesMs?.let { m ->
                buildJsonObject { m.forEach { (k, v) -> put(k, v) } }
            } ?: JsonNull,
        )
        put("req_hash", s(step.requestHash))
        put("req_chars", n(step.requestChars))
        put("request_body", s(step.requestBodyRedacted))
        put("provider", s(providerId))
        put("provider_kind", s(providerKind))
        put("vision_consent", b(false))
    }.toString()

    /** Terminal row — mirrors Android's "(run finished)" entry. */
    fun endLine(
        runId: String,
        stepCount: Int,
        currentPackage: String?,
        result: String,
        providerId: String,
        providerKind: String,
    ): String = buildJsonObject {
        put("ts", System.currentTimeMillis())
        put("run", runId)
        put("step", stepCount)
        put("pkg", s(currentPackage))
        put("thought", JsonNull)
        put("action", "(run finished)")
        put("result", s(result))
        put("changed", b(false))
        put("decision", "end")
        put("risk", JsonNull)
        put("approval", JsonNull)
        put("raw", JsonNull)
        put("parsed", JsonNull)
        put("finish", JsonNull)
        put("schema", JsonNull)
        put("rung", JsonNull)
        put("policy", JsonNull)
        put("relevance", JsonNull)
        put("policy_explain", JsonNull)
        put("ctx_tokens", JsonNull)
        put("executed", JsonNull)
        put("settled", JsonNull)
        put("verified", JsonNull)
        put("retry_of", JsonNull)
        put("retries", JsonNull)
        put("budget_ms", JsonNull)
        put("latencies_ms", JsonNull)
        put("req_hash", JsonNull)
        put("req_chars", JsonNull)
        put("request_body", JsonNull)
        put("provider", s(providerId))
        put("provider_kind", s(providerKind))
        put("vision_consent", b(false))
    }.toString()

    /** Writes `<dir>/audit-<runId>.jsonl` and returns the file. */
    fun write(dir: File, runId: String, lines: List<String>): File {
        dir.mkdirs()
        val file = File(dir, "audit-$runId.jsonl")
        file.writeText(lines.joinToString("\n") + "\n")
        return file
    }
}
