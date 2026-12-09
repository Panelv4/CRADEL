package dev.phoneagent.desktop.proactive

import java.io.File

/**
 * The CHECKPOINT 3 pipeline: intake → generate → assess → policy → decide →
 * persist, in one suspend step. Stages remain individually constructible for
 * unit tests; this class only sequences them and writes every decision to
 * `suggestions.jsonl` (surfaced AND suppressed — AC8).
 *
 * Not thread-safe: one instance per run.
 */
class OpportunityPipeline(
    private val intake: SignalIntake = SignalIntake(),
    private val generator: CandidateGenerator,
    private val assessor: EvidenceAssessor,
    private val policy: PolicyCheck,
    private val engine: DecisionEngine,
    val tracker: OutcomeTracker,
    private val log: SuggestionLog,
) {
    /** Runs one pipeline pass; returns every decision in evaluation order. */
    suspend fun step(input: PipelineInput): List<Decision> {
        val accepted = input.signals.mapNotNull { intake.offer(it, input.nowMs) }
        val scoped = input.copy(signals = accepted)

        val candidates = generator.generate(scoped)
        val decisions = candidates.map { candidate ->
            val assessed = assessor.assess(candidate, input.nowMs)
            val block = policy.check(candidate, input.nowMs)
            engine.decide(assessed, block, input.nowMs)
        }
        decisions.forEach { log.append(it) }
        return decisions
    }

    /** Stage 3 (suggestion surface) records user outcomes through here. */
    fun recordOutcome(outcome: OutcomeRecord) {
        tracker.record(outcome)
    }
}

/** Convenience wiring used by the CLI (and tests) — all defaults injectable. */
fun buildPipeline(
    permissions: dev.phoneagent.desktop.context.ContextPermissionRegistry,
    logDir: File?,
    config: EngineConfig = EngineConfig(),
    generator: CandidateGenerator = CandidateGenerator(),
    hourOf: (Long) -> Int = { ms ->
        java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).hour
    },
): OpportunityPipeline {
    val tracker = OutcomeTracker()
    return OpportunityPipeline(
        generator = generator,
        assessor = EvidenceAssessor(config.evidenceFreshMs),
        policy = PolicyCheck(permissions),
        engine = DecisionEngine(config, tracker, hourOf),
        tracker = tracker,
        log = SuggestionLog(logDir),
    )
}
