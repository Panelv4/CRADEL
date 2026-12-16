package dev.phoneagent.desktop.gui

import dev.phoneagent.agent.RunOutcome
import dev.phoneagent.llm.ProviderProtocol
import dev.phoneagent.policy.RiskClass

/**
 * Phase 1 GUI data model.
 *
 * Everything here is deliberately free of Swing imports: the controller and
 * these types must be unit-testable on a headless CI runner. UI state (drafts,
 * tabs, form fields) lives in the panels — never here. [GuiRunSettings] holds
 * no secret material beyond an in-memory API key that is never logged,
 * persisted, or rendered as plain text.
 */
data class GuiRunSettings(
    val endpoint: String = "http://localhost:11434/v1",
    val protocol: ProviderProtocol = ProviderProtocol.OPENAI_COMPAT,
    val model: String = "llama3.2",
    /** In-memory only: sourced from the env or a password field, never persisted. */
    val apiKey: String? = null,
    val maxSteps: Int = 30,
    val dryRun: Boolean = false,
    val surface: String = "stub",
    val cdpUrl: String = "http://localhost:9222",
    val auditDir: String = "audit",
    val actionSpeed: dev.phoneagent.agent.ActionSpeed = dev.phoneagent.agent.ActionSpeed.DEFAULT,
    /** Always-on-top orb (status mascot; wake word starts work). */
    val floatingOrb: Boolean = false,
    /** Speak the run outcome through Windows SAPI. */
    val speakResults: Boolean = true,
    /** Hey-Google-style: mic stays on and “CRADEL …” starts a task. */
    val wakeWord: Boolean = false,
    /** Gmail identity for Absorb / daily apps. Not a password. */
    val gmailAddress: String = "",
    val canvasUrl: String = "",
    /** In-memory only, never written to user.md. */
    val canvasToken: String? = null,
    /** Empty = use [auditDir]. GUI sets ~/.craedel. */
    val memoryDir: String = "",
) {
    /** One-line model/backend descriptor for the header — never includes the key. */
    fun modelLine(): String {
        // Provider URLs may carry credentials; never echo userinfo, query or fragment.
        val safe = runCatching {
            val uri = java.net.URI(endpoint)
            if (uri.host == null) "configured endpoint" else
                java.net.URI(uri.scheme, null, uri.host, uri.port, uri.path, null, null).toString()
        }.getOrDefault("configured endpoint")
        return "${protocol.name.lowercase()} · $model · $safe"
    }
}

fun memoryDirOf(settings: GuiRunSettings): java.io.File =
    java.io.File(settings.memoryDir.ifBlank { settings.auditDir })

/** Lifecycle of one agent run as the GUI sees it (execution state, not UI state). */
sealed interface GuiPhase {
    data object Idle : GuiPhase

    /** A run is executing; [task] is the text the human submitted. */
    data class Running(val task: String) : GuiPhase

    /** Terminal state of a run that the loop finished (any outcome incl. failure). */
    data class Finished(
        val outcome: RunOutcome,
        val exitCode: Int,
        val auditPath: String?,
        val runId: String,
    ) : GuiPhase

    /** The run could not even start (bad settings, construction failure). */
    data class Failed(val message: String) : GuiPhase
}

/** A live approval request — the orb shows AWAITING_APPROVAL while non-null. */
data class ApprovalPrompt(
    val risk: RiskClass,
    val reason: String,
    val detail: String,
)

/**
 * One real activity entry. [kind] is a coarse bucket for icons/filtering; the
 * text always describes an event that actually happened (no simulated
 * progress, ever).
 */
data class ActivityEvent(
    val atMs: Long,
    val kind: Kind,
    val text: String,
) {
    enum class Kind { RUN, STEP, APPROVAL, ERROR, OUTCOME, AUDIT, SUGGESTION, SYSTEM }
}
