package dev.phoneagent.desktop.gui

import dev.phoneagent.desktop.proactive.PipelineInput
import dev.phoneagent.desktop.suggest.CommandResponse
import dev.phoneagent.desktop.suggest.PreparedProposal
import dev.phoneagent.desktop.suggest.SuggestionSurfaceController
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.GridLayout
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.border.EmptyBorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Binds the EXISTING suggestion surface. Every button is a text command the
 * terminal REPL already understands (`accept`, `dismiss`, `evidence`, …).
 * Accept prepares a [PreparedProposal] — it does **not** execute anything.
 * Running a prepared plan is a separate, explicit action that still goes
 * through [AgentRunController] → GuardedActionRunner approvals.
 */
class SuggestionsPanel(
    private val surface: SuggestionSurfaceController?,
    private val onExecutePlan: (PreparedProposal) -> Unit,
) : JPanel(BorderLayout()) {

    internal val body = JTextArea()
    internal val status = JLabel("suggestions use the same pipeline as the CLI")
    internal val acceptButton = JButton("Accept")
    internal val dismissButton = JButton("Dismiss")
    internal val evidenceButton = JButton("Evidence")
    internal val pauseButton = JButton("Pause")
    internal val muteButton = JButton("Mute")
    internal val refreshButton = JButton("Refresh")
    internal val executeButton = JButton("Run prepared plan")
    internal var lastProposal: PreparedProposal? = null
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        background = Theme.Panel
        border = EmptyBorder(Theme.SpacingS, Theme.SpacingS, Theme.SpacingS, Theme.SpacingS)
        body.apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            background = Theme.PanelRaised
            foreground = Theme.Text
            font = Theme.smallFont()
            text = if (surface == null) {
                "suggestion pipeline not wired in this session"
            } else {
                "no suggestions yet — Refresh asks the existing pipeline.\n" +
                    "Accept prepares a proposal; nothing runs until you confirm."
            }
        }
        status.foreground = Theme.TextMuted
        status.font = Theme.smallFont()
        executeButton.isEnabled = false
        executeButton.toolTipText = "Starts a new agent run whose task is the prepared plan. Per-action approvals still apply."

        val buttons = JPanel(GridLayout(0, 2, Theme.SpacingXS, Theme.SpacingXS)).apply {
            background = Theme.Panel
            add(refreshButton)
            add(acceptButton)
            add(dismissButton)
            add(evidenceButton)
            add(pauseButton)
            add(muteButton)
        }
        style(refreshButton); style(acceptButton); style(dismissButton)
        style(evidenceButton); style(pauseButton); style(muteButton); style(executeButton)

        refreshButton.addActionListener { refresh() }
        acceptButton.addActionListener { command("accept") }
        dismissButton.addActionListener { command("dismiss") }
        evidenceButton.addActionListener { command("evidence") }
        pauseButton.addActionListener {
            val paused = surface?.isPaused() == true
            command(if (paused) "resume" else "pause")
        }
        muteButton.addActionListener {
            val muted = (surface?.mutedUntil() ?: 0) > System.currentTimeMillis()
            command(if (muted) "unmute" else "mute")
        }
        executeButton.addActionListener {
            val proposal = lastProposal ?: return@addActionListener
            onExecutePlan(proposal)
        }

        val south = JPanel(BorderLayout()).apply {
            background = Theme.Panel
            add(buttons, BorderLayout.CENTER)
            add(
                JPanel(FlowLayout(FlowLayout.LEFT, 0, Theme.SpacingXS)).apply {
                    background = Theme.Panel
                    add(executeButton)
                },
                BorderLayout.SOUTH,
            )
        }
        add(status, BorderLayout.NORTH)
        add(
            JScrollPane(body).apply { border = BorderFactory.createLineBorder(Theme.BorderSoft) },
            BorderLayout.CENTER,
        )
        add(south, BorderLayout.SOUTH)
        val enabled = surface != null
        listOf(refreshButton, acceptButton, dismissButton, evidenceButton, pauseButton, muteButton)
            .forEach { it.isEnabled = enabled }
    }

    internal fun command(line: String): CommandResponse? {
        val s = surface ?: return null
        val response = s.handle(line)
        applyResponse(response)
        return response
    }

    internal fun refresh() {
        val s = surface ?: return
        scope.launch {
            val turn = s.step(PipelineInput(nowMs = System.currentTimeMillis()))
            SwingUtilities.invokeLater {
                val text = buildString {
                    if (turn.rendered.isEmpty()) {
                        append("no suggestions this pass")
                        if (turn.heldCount > 0) append(" (held ${turn.heldCount})")
                    } else {
                        turn.rendered.forEach { append(it).append('\n') }
                    }
                }
                body.text = text
                status.text = if (s.isPaused()) "paused" else "live — ${turn.decisions.size} decision(s)"
            }
        }
    }

    private fun applyResponse(response: CommandResponse) {
        body.text = response.text
        if (response.proposal != null) {
            lastProposal = response.proposal
            executeButton.isEnabled = true
            status.text = "proposal prepared — confirm to run (approvals still apply)"
        }
        if (response.stateChanged) {
            pauseButton.text = if (surface?.isPaused() == true) "Resume" else "Pause"
            val muted = (surface?.mutedUntil() ?: 0) > System.currentTimeMillis()
            muteButton.text = if (muted) "Unmute" else "Mute"
        }
    }

    fun shutdown() {
        scope.cancel()
    }

    private fun style(b: JButton) {
        b.font = Theme.smallFont()
        b.foreground = Theme.Text
        b.background = Theme.PanelRaised
        b.isFocusPainted = false
        b.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.Border),
            EmptyBorder(Theme.SpacingXS, Theme.SpacingS, Theme.SpacingXS, Theme.SpacingS),
        )
    }
}
