package dev.phoneagent.desktop.proactive

import dev.phoneagent.desktop.context.ContextPayload
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Stage 2 of the pipeline: deterministic rule set producing candidates.
 *
 * Rules are pure functions over [PipelineInput] — they read signals, current
 * Stage 1 context records, and the contract file manifest, and they NEVER
 * call a model (AC6: rules run with zero LLM calls). Optional model reasoning
 * is layered on top via [ModelReasoner] and clearly labeled (`fromModel`);
 * additional deterministic sources (e.g. the Stage 5 intent-drift bridge)
 * plug in via [CandidateSource] without touching the built-in rules.
 */
fun interface CandidateSource {
    fun candidates(input: PipelineInput): List<Candidate>
}

class CandidateGenerator(
    private val modelReasoner: ModelReasoner? = null,
    private val extraSources: List<CandidateSource> = emptyList(),
) {
    suspend fun generate(input: PipelineInput): List<Candidate> {
        val rules = ArrayList<Candidate>()
        rules += evidenceGap(input)
        rules += contractDrift(input)
        rules += repeatedBlocker(input)
        rules += overlookedCheck(input)
        for (source in extraSources) {
            // Extra sources are deterministic but still failure-isolated (AC6).
            rules += runCatching { source.candidates(input) }.getOrElse { emptyList() }
        }
        val reasoner = modelReasoner
        if (reasoner != null) {
            // Provider failure must never corrupt the rule output (AC6).
            val extra = runCatching { reasoner.reason(input) }
                .getOrElse { emptyList() }
            rules += extra
        }
        return rules
    }

    /**
     * AC2/AC3 substrate: the task is active but NO other context record is
     * current — there is no live evidence source to substantiate results.
     */
    internal fun evidenceGap(input: PipelineInput): List<Candidate> {
        val task = input.context.firstOrNull {
            it.isCurrent(input.nowMs) && it.payload is ContextPayload.TaskState
        } ?: return emptyList()
        val otherLive = input.context.any {
            it.isCurrent(input.nowMs) &&
                it.payload !is ContextPayload.None &&
                it.payload !is ContextPayload.TaskState
        }
        if (otherLive) return emptyList()
        val state = task.payload as ContextPayload.TaskState
        return listOf(
            Candidate(
                id = "evidence-gap:task",
                ruleId = "evidence-gap",
                category = "verification",
                title = "No live evidence source for the running task",
                detail = "Task '${state.task ?: "unknown"}' is ${state.status} at step " +
                    "${state.stepCount}, but no browser or workspace context record is " +
                    "current — verify before reporting results.",
                evidenceRefs = listOf(
                    EvidenceRef(
                        kind = "context-record",
                        id = task.providerId,
                        observedAtMs = task.observedAtMs,
                        summary = "task state: ${state.status} step ${state.stepCount}",
                    ),
                ),
                generatedAtMs = input.nowMs,
                reliability = 1.0,
            ),
        )
    }

    /** Contract files the shell expects but that are absent on disk (§ drift). */
    internal fun contractDrift(input: PipelineInput): List<Candidate> {
        val missing = (input.contractFilesExpected - input.contractFilesPresent).sorted()
        if (missing.isEmpty()) return emptyList()
        return listOf(
            Candidate(
                id = "contract-drift:" + missing.joinToString(","),
                ruleId = "contract-drift",
                category = "contracts",
                title = "Shared contract file(s) missing",
                detail = "Expected contract file(s) not found under shared/contract: " +
                    missing.joinToString(", ") + ". The pinned contract set is drifting.",
                evidenceRefs = missing.map { name ->
                    EvidenceRef(
                        kind = "contract-file",
                        id = name,
                        observedAtMs = input.nowMs,
                        summary = "missing: shared/contract/$name",
                    )
                },
                generatedAtMs = input.nowMs,
                reliability = 1.0,
            ),
        )
    }

    /** The same blocker key reported by ≥2 distinct loop signals. */
    internal fun repeatedBlocker(input: PipelineInput): List<Candidate> =
        input.signals
            .filter { it.kind == SignalKind.LOOP_EVENT }
            .groupBy { it.groupKey }
            .filterValues { it.size >= 2 }
            .map { (key, hits) ->
                val sorted = hits.sortedBy { it.observedAtMs }
                Candidate(
                    id = "repeated-blocker:$key",
                    ruleId = "repeated-blocker",
                    category = "blockers",
                    title = "Blocker '$key' reported ${hits.size} times",
                    detail = "Loop events show '$key' ${hits.size} times; last: " +
                        sorted.last().payload.take(160),
                    evidenceRefs = sorted.map { s ->
                        EvidenceRef(
                            kind = "signal",
                            id = s.id,
                            observedAtMs = s.observedAtMs,
                            summary = s.payload.take(160),
                        )
                    },
                    generatedAtMs = input.nowMs,
                    reliability = 1.0,
                )
            }

    /** `check-pending:X` seen with no matching `check-done:X` — still open. */
    internal fun overlookedCheck(input: PipelineInput): List<Candidate> {
        val loopEvents = input.signals.filter { it.kind == SignalKind.LOOP_EVENT }
        val done = loopEvents
            .filter { it.payload.startsWith("check-done:") }
            .map { it.payload.removePrefix("check-done:") }
            .toSet()
        return loopEvents
            .filter { it.payload.startsWith("check-pending:") }
            .groupBy { it.payload.removePrefix("check-pending:") }
            .filterKeys { subject -> subject !in done }
            .map { (subject, pending) ->
                Candidate(
                    id = "overlooked-check:$subject",
                    ruleId = "overlooked-check",
                    category = "checks",
                    title = "Check '$subject' still pending",
                    detail = "A check-pending event for '$subject' was recorded but no " +
                        "check-done event followed — it may have been overlooked.",
                    evidenceRefs = pending.map { s ->
                        EvidenceRef(
                            kind = "signal",
                            id = s.id,
                            observedAtMs = s.observedAtMs,
                            summary = s.payload.take(160),
                        )
                    },
                    generatedAtMs = input.nowMs,
                    reliability = 1.0,
                )
            }
    }
}

/**
 * OPTIONAL model reasoning behind the existing [LlmBackend] (AC6: rules must
 * not depend on it). Best-effort parse; ANY failure returns an empty list —
 * never a fabricated candidate. Output is labeled `fromModel` with
 * reliability < 1.0, and carries no evidence refs (the assessor then applies
 * the honest "can't find evidence" wording, AC3).
 */
class ModelReasoner(
    private val backend: LlmBackend,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun reason(input: PipelineInput): List<Candidate> {
        return try {
            val signalDigest = input.signals
                .take(20)
                .joinToString("\n") { "- [${it.kind}] ${it.payload.take(120)}" }
                .ifEmpty { "(no signals)" }
            val response = backend.complete(
                messages = listOf(
                    ChatMessage.system(
                        "You identify overlooked engineering opportunities from signals. " +
                            "Reply with ONLY a JSON array (possibly empty) of objects with " +
                            "keys ruleId, title, detail. Never invent facts not in the input.",
                    ),
                    ChatMessage.user(signalDigest),
                ),
                temperature = 0.0,
                maxTokens = 500,
            )
            val text = response.choices.firstOrNull()?.message?.content ?: return emptyList()
            val arrayText = text.substringAfter('[', "").substringBeforeLast(']', "")
                .let { if (it.isEmpty()) text else "[$it]" }
            json.parseToJsonElement(arrayText).jsonArray.mapIndexedNotNull { index, el ->
                val o = el.jsonObject
                val title = o["title"]?.jsonPrimitive?.content ?: return@mapIndexedNotNull null
                Candidate(
                    id = "model:$index:${title.hashCode()}",
                    ruleId = o["ruleId"]?.jsonPrimitive?.content ?: "model-reasoning",
                    category = "model",
                    title = title,
                    detail = o["detail"]?.jsonPrimitive?.content ?: title,
                    evidenceRefs = emptyList(),
                    generatedAtMs = nowMs(),
                    reliability = 0.5,
                    fromModel = true,
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
