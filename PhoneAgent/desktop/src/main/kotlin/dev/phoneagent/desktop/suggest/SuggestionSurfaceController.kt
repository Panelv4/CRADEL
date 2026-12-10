package dev.phoneagent.desktop.suggest

import dev.phoneagent.desktop.proactive.Decision
import dev.phoneagent.desktop.proactive.OutcomeKind
import dev.phoneagent.desktop.proactive.OutcomeRecord
import dev.phoneagent.desktop.proactive.OpportunityPipeline
import dev.phoneagent.desktop.proactive.PipelineInput
import dev.phoneagent.desktop.proactive.ReasonCode
import dev.phoneagent.desktop.proactive.Signal
import java.time.Instant
import java.time.ZoneId

/**
 * The terminal suggestion surface (§8): gates what the user actually SEES
 * (pause, mute, quiet hours, frequency), turns commands into tracker
 * outcomes, and converts `accept` into a prepare-only [PreparedProposal].
 *
 * AC5 by construction: this class holds no ActionRunner, no DesktopSurface,
 * and no LlmBackend — there is nothing here that could execute anything.
 *
 * Not thread-safe: one controller per CLI session.
 */
class SuggestionSurfaceController(
    private val pipeline: OpportunityPipeline,
    private val config: SurfaceConfig = SurfaceConfig(),
    private val hourOf: (Long) -> Int = { ms ->
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).hour
    },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private var paused = false
    private var mutedUntilMs: Long? = null
    private val shownAt = ArrayDeque<Long>()
    private val recent = LinkedHashMap<String, Decision>()
    private val pendingFollowUps = mutableListOf<Signal>()
    private var current: Decision? = null

    fun isPaused(): Boolean = paused

    fun mutedUntil(): Long? = mutedUntilMs

    /** Read-only view of queued follow-up signals (tests + diagnostics). */
    fun pendingFollowUps(): List<Signal> = pendingFollowUps.toList()

    /** Null = show it now; otherwise the §8 control that is holding it. */
    fun holdReason(now: Long): String? = when {
        paused -> "paused"
        mutedUntilMs?.let { now < it } == true -> "muted"
        hourOf(now) in config.quietHours -> "quiet-hours"
        !frequencyOk(now) -> "frequency"
        else -> null
    }

    /** One pipeline pass + surfacing gate. */
    suspend fun step(input: PipelineInput): SurfaceTurn {
        val merged = if (pendingFollowUps.isEmpty()) {
            input
        } else {
            input.copy(signals = input.signals + pendingFollowUps.toList()).also {
                pendingFollowUps.clear()
            }
        }
        val decisions = pipeline.step(merged)
        val now = nowMs()
        val rendered = mutableListOf<String>()
        var held = 0
        for (decision in decisions) {
            if (decision.reasonCode != ReasonCode.SURFACED) continue
            recent[decision.suggestionId] = decision
            if (holdReason(now) != null) {
                held += 1
                continue
            }
            current = decision
            shownAt.addLast(now)
            rendered += SuggestionView.render(decision)
        }
        return SurfaceTurn(rendered, held, decisions)
    }

    /** Handles one terminal command line. */
    fun handle(line: String): CommandResponse {
        val command = SuggestionCommands.parse(line)
        val now = nowMs()
        return when (command) {
            is SuggestionCommand.Accept -> withDecision(command.suggestionId) { d ->
                val proposal = prepare(d, now)
                val outcome = OutcomeRecord(
                    suggestionId = d.suggestionId,
                    candidateId = d.candidateId,
                    category = d.category,
                    kind = OutcomeKind.ACCEPTED,
                    atMs = now,
                )
                pipeline.recordOutcome(outcome)
                CommandResponse(
                    text = SuggestionView.renderProposal(proposal),
                    outcome = outcome,
                    proposal = proposal,
                )
            }
            is SuggestionCommand.Dismiss -> withDecision(command.suggestionId) { d ->
                val outcome = OutcomeRecord(
                    d.suggestionId, d.candidateId, d.category, OutcomeKind.DISMISSED, now,
                )
                pipeline.recordOutcome(outcome)
                CommandResponse(
                    text = "dismissed ${d.suggestionId} — this candidate will be " +
                        "suppressed from now on (dismissal memory)",
                    outcome = outcome,
                )
            }
            is SuggestionCommand.Defer -> withDecision(command.suggestionId) { d ->
                val outcome = OutcomeRecord(
                    d.suggestionId, d.candidateId, d.category, OutcomeKind.DEFERRED, now,
                )
                pipeline.recordOutcome(outcome)
                CommandResponse(
                    text = "deferred ${d.suggestionId} — recorded as DEFERRED; " +
                        "silence from it is not consent",
                    outcome = outcome,
                )
            }
            is SuggestionCommand.Evidence -> withDecision(command.suggestionId) { d ->
                val text = if (d.evidenceRefs.isEmpty()) {
                    "evidence for ${d.suggestionId}: ${d.evidenceNote}"
                } else {
                    buildString {
                        appendLine("evidence for ${d.suggestionId}:")
                        d.evidenceRefs.forEach {
                            appendLine("  - ${it.kind} '${it.id}' @${it.observedAtMs}: ${it.summary}")
                        }
                        append(d.evidenceNote)
                    }
                }
                CommandResponse(text = text)
            }
            is SuggestionCommand.Why -> withDecision(command.suggestionId) { d ->
                CommandResponse(text = SuggestionView.renderWhy(d))
            }
            is SuggestionCommand.FollowUp -> withDecision(command.suggestionId) { d ->
                val signal = Signal(
                    id = "follow-up:${d.candidateId}:$now",
                    kind = dev.phoneagent.desktop.proactive.SignalKind.LOOP_EVENT,
                    source = "suggestion-surface",
                    observedAtMs = now,
                    payload = "follow-up requested for ${d.candidateId}",
                    groupKey = d.candidateId,
                )
                pendingFollowUps += signal
                CommandResponse(
                    text = "queued a follow-up check for '${d.candidateId}' — it will " +
                        "be re-evaluated on the next pass",
                    followUpSignal = signal,
                )
            }
            SuggestionCommand.Pause -> {
                paused = true
                CommandResponse(
                    text = "surface paused — no suggestions will be shown until resume",
                    stateChanged = true,
                )
            }
            SuggestionCommand.Resume -> {
                paused = false
                CommandResponse(text = "surface resumed", stateChanged = true)
            }
            is SuggestionCommand.Mute -> {
                val minutes = command.minutes ?: (config.defaultMuteMs / 60_000)
                mutedUntilMs = now + minutes * 60_000
                CommandResponse(
                    text = "muted for $minutes minute(s)",
                    stateChanged = true,
                )
            }
            SuggestionCommand.Unmute -> {
                mutedUntilMs = null
                CommandResponse(text = "unmuted", stateChanged = true)
            }
            SuggestionCommand.ListSuggestions -> {
                val text = if (recent.isEmpty()) {
                    "no suggestions in this session"
                } else {
                    recent.values.joinToString("\n") { d ->
                        "${d.suggestionId} [${d.reasonCode.name.lowercase()}] ${d.title}"
                    }
                }
                CommandResponse(text = text)
            }
            SuggestionCommand.Help -> CommandResponse(text = SuggestionCommands.HELP_TEXT)
            SuggestionCommand.Quit -> CommandResponse(text = "bye", quit = true)
            is SuggestionCommand.Unknown -> CommandResponse(
                text = "unknown command '${command.raw}' — type help",
            )
        }
    }

    /** Prepare-only acceptance (AC5): plan for review, never an execution. */
    private fun prepare(d: Decision, now: Long): PreparedProposal = PreparedProposal(
        suggestionId = d.suggestionId,
        candidateId = d.candidateId,
        title = d.title,
        summary = "Prepared for review: ${d.title}",
        plan = listOf(
            "Verify evidence: ${d.evidenceRefs.size} ref(s) — ${d.evidenceNote}",
            "Intended change: ${d.detail}",
            "Route through the existing approval flow (approve/deny); " +
                "no action runs without explicit approval.",
        ),
        evidenceRefs = d.evidenceRefs,
        requiresApproval = true,
        preparedAtMs = now,
    )

    private fun withDecision(
        explicitId: String?,
        block: (Decision) -> CommandResponse,
    ): CommandResponse {
        val target = explicitId?.let { recent[it] } ?: current
            ?: return CommandResponse(
                text = "no suggestion in focus — pass an id or run a surface pass first",
            )
        return block(target)
    }

    private fun frequencyOk(now: Long): Boolean {
        val cutoff = now - config.windowMs
        while (shownAt.isNotEmpty() && shownAt.first() < cutoff) {
            shownAt.removeFirst()
        }
        return shownAt.size < config.maxPerWindow
    }
}
