package dev.phoneagent.desktop.proactive

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Persistence for CHECKPOINT 3: append-only `suggestions.jsonl`, one JSON
 * object per decision — INCLUDING suppressions and deferrals, because AC8
 * requires every decision to be auditable with its reason code and evidence
 * refs. Key discipline mirrors [dev.phoneagent.desktop.DesktopAudit]: the
 * key set below is pinned and asserted by test; the schema lives in
 * `shared/contract/suggestions-schema.v1.json` (additive file — the v1
 * audit/action contracts are untouched).
 */
class SuggestionLog(private val dir: File?) {

    /** Pinned key set — a mismatch fails the contract test. */
    val requiredKeys: List<String> = REQUIRED_KEYS

    /** Appends one decision row; returns the file (or null when disabled). */
    fun append(decision: Decision): File? {
        val target = dir ?: return null
        target.mkdirs()
        val file = File(target, FILE_NAME)
        file.appendText(line(decision) + "\n")
        return file
    }

    fun line(decision: Decision): String = buildJsonObject {
        put("ts", decision.decidedAtMs)
        put("suggestion", decision.suggestionId)
        put("candidate", decision.candidateId)
        put("rule", decision.ruleId)
        put("category", decision.category)
        put("title", decision.title)
        put("detail", decision.detail)
        put("reason", decision.reasonCode.name.lowercase())
        put("decision", decision.reasonCode.decision)
        put("score", decision.score)
        put("evidence_note", decision.evidenceNote)
        put("from_model", decision.fromModel)
        put(
            "evidence",
            buildJsonArray {
                decision.evidenceRefs.forEach { ref ->
                    add(
                        buildJsonObject {
                            put("kind", ref.kind)
                            put("id", ref.id)
                            put("observedAt", ref.observedAtMs)
                            put("summary", ref.summary)
                        },
                    )
                }
            },
        )
    }.toString()

    fun readAll(): List<JsonObject> {
        val target = dir ?: return emptyList()
        val file = File(target, FILE_NAME)
        if (!file.isFile) return emptyList()
        val json = Json { ignoreUnknownKeys = true }
        return file.readLines()
            .filter { it.isNotBlank() }
            .mapNotNull { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
    }

    companion object {
        const val FILE_NAME = "suggestions.jsonl"

        val REQUIRED_KEYS: List<String> = listOf(
            "ts", "suggestion", "candidate", "rule", "category", "title", "detail",
            "reason", "decision", "score", "evidence_note", "from_model", "evidence",
        )

        /** Reason vocabulary pinned to the directive §7 code list. */
        val REASON_VOCABULARY: Set<String> = setOf(
            "surfaced", "deferred", "suppressed", "expired_stale_context",
        )

        val DECISION_VOCABULARY: Set<String> = setOf(
            "surfaced", "deferred", "suppressed", "expired_stale_context",
        )
    }
}
