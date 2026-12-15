package dev.phoneagent.desktop.intent

import dev.phoneagent.desktop.proactive.EvidenceRef

/**
 * The single intent registry (§10: "no duplicate guardian — one registry").
 * Objectives, decisions, and constraints live here as typed records with
 * explicit provenance; transitions (complete/supersede/withdraw) are the
 * only way records leave ACTIVE state, and every mutation is queryable so
 * [DriftDetector] can trace findings to exact records.
 *
 * Not thread-safe: one registry per session.
 */
class IntentRegistry(
    private val idGenerator: () -> String = { "intent-" + java.util.UUID.randomUUID() },
) {
    private val records = LinkedHashMap<String, IntentRecord>()

    fun all(): List<IntentRecord> = records.values.toList()

    fun get(id: String): IntentRecord? = records[id]

    fun active(kind: IntentKind? = null): List<IntentRecord> =
        records.values.filter {
            it.status == IntentStatus.ACTIVE && (kind == null || it.kind == kind)
        }

    /** User-confirmed record — the strongest provenance tier. */
    fun confirm(
        kind: IntentKind,
        text: String,
        atMs: Long,
        evidenceRefs: List<EvidenceRef> = emptyList(),
        conflictsWith: Set<String> = emptySet(),
        supersedes: String? = null,
        sourceRef: String? = null,
    ): IntentRecord = add(
        IntentRecord(
            id = idGenerator(),
            kind = kind,
            text = text,
            provenance = Provenance.USER_CONFIRMED,
            status = IntentStatus.ACTIVE,
            createdAtMs = atMs,
            evidenceRefs = evidenceRefs,
            conflictsWith = conflictsWith,
            supersedes = supersedes,
            sourceRef = sourceRef,
        ),
    )

    /** Inferred record — never equal to a user confirmation in drift rules. */
    fun infer(
        kind: IntentKind,
        text: String,
        atMs: Long,
        evidenceRefs: List<EvidenceRef> = emptyList(),
        conflictsWith: Set<String> = emptySet(),
        supersedes: String? = null,
        sourceRef: String? = null,
    ): IntentRecord = add(
        IntentRecord(
            id = idGenerator(),
            kind = kind,
            text = text,
            provenance = Provenance.INFERENCE,
            status = IntentStatus.ACTIVE,
            createdAtMs = atMs,
            evidenceRefs = evidenceRefs,
            conflictsWith = conflictsWith,
            supersedes = supersedes,
            sourceRef = sourceRef,
        ),
    )

    /** Marks COMPLETED and appends the completion evidence (may be empty —
     *  an empty list is exactly what completion-without-evidence detects). */
    fun complete(id: String, evidenceRefs: List<EvidenceRef>, atMs: Long): IntentRecord {
        val current = requireNotNull(records[id]) { "unknown intent $id" }
        require(current.status == IntentStatus.ACTIVE) {
            "intent $id is ${current.status}, only ACTIVE records complete"
        }
        val updated = current.copy(
            status = IntentStatus.COMPLETED,
            updatedAtMs = atMs,
            evidenceRefs = current.evidenceRefs + evidenceRefs,
        )
        records[id] = updated
        return updated
    }

    /**
     * Replaces [oldId] with [replacement]; old becomes SUPERSEDED and the
     * replacement is linked via `supersedes`. The replacement may already be
     * registered (created through [confirm]/[infer] first) or brand new —
     * both call styles are supported; only duplicate NEW ids are refused.
     */
    fun supersede(oldId: String, replacement: IntentRecord): IntentRecord {
        val old = requireNotNull(records[oldId]) { "unknown intent $oldId" }
        require(old.status == IntentStatus.ACTIVE) {
            "intent $oldId is ${old.status}, only ACTIVE records supersede"
        }
        require(replacement.id != oldId) { "a record cannot supersede itself" }
        val existing = records[replacement.id]
        val linked = (existing ?: replacement).copy(supersedes = oldId)
        records[replacement.id] = linked
        records[oldId] = old.copy(
            status = IntentStatus.SUPERSEDED,
            updatedAtMs = replacement.createdAtMs,
        )
        return linked
    }

    fun withdraw(id: String, atMs: Long): IntentRecord {
        val current = requireNotNull(records[id]) { "unknown intent $id" }
        val updated = current.copy(status = IntentStatus.WITHDRAWN, updatedAtMs = atMs)
        records[id] = updated
        return updated
    }

    private fun add(record: IntentRecord): IntentRecord {
        require(record.id !in records) { "duplicate intent ${record.id}" }
        records[record.id] = record
        return record
    }
}
