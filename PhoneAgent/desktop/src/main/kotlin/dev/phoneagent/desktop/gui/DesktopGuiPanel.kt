package dev.phoneagent.desktop.gui

import dev.phoneagent.agent.RunSnapshot
import dev.phoneagent.agent.RunStatus
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.border.EmptyBorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Phase 1 shell of the CRADEL desktop workspace: header (identity + model
 * line), live log (real activity events + real step records only), task
 * input with Run/Stop, and a status bar.
 *
 * Headless-safe by construction: a lightweight panel with no JFrame and no
 * dialogs, so CI tests can construct it, drive it, and read it offscreen.
 * Phase 2 adds the orb and the activity/suggestions/permissions/settings
 * panels around this same composition root.
 */
class DesktopGuiPanel(
    private val controller: AgentRunController,
) : JPanel(BorderLayout()) {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var lastStepSeen = 0
    private var lastActivitySeen = 0
    private var lastErrorSeen: String? = null

    // Internal for tests.
    internal val modelLabel = JLabel("no run yet")
    internal val statusLabel = JLabel("idle")
    internal val logArea = JTextArea()
    internal val taskField = JTextField()
    internal val runButton = JButton("Run")
    internal val stopButton = JButton("Stop")

    init {
        background = Theme.Background
        border = EmptyBorder(0, 0, 0, 0)
        val header = buildHeader()
        val logScroll = buildLog()
        val inputRow = buildInput()
        val statusBar = buildStatusBar()
        val south = JPanel(BorderLayout()).apply {
            background = Theme.Background
            add(inputRow, BorderLayout.NORTH)
            add(statusBar, BorderLayout.SOUTH)
        }
        add(header, BorderLayout.NORTH)
        add(logScroll, BorderLayout.CENTER)
        add(south, BorderLayout.SOUTH)
        modelLabel.text = controller.settingsLine()
        wireActions()
        observeAll()
    }

    // ------------------------------------------------------------------ UI

    private fun buildHeader(): JPanel {
        val header = JPanel(BorderLayout(Theme.SpacingM, 0)).apply {
            background = Theme.Panel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BorderSoft),
                EmptyBorder(Theme.SpacingM, Theme.SpacingL, Theme.SpacingM, Theme.SpacingL),
            )
        }
        header.add(
            JLabel("CRADEL Desktop").apply {
                font = Theme.titleFont()
                foreground = Theme.Text
            },
            BorderLayout.WEST,
        )
        modelLabel.apply {
            font = Theme.smallFont()
            foreground = Theme.TextMuted
            horizontalAlignment = JLabel.RIGHT
        }
        header.add(modelLabel, BorderLayout.EAST)
        return header
    }

    private fun buildLog(): JScrollPane {
        logArea.apply {
            isEditable = false
            lineWrap = false
            background = Theme.PanelRaised
            foreground = Theme.Text
            caretColor = Theme.Cyan
            font = Theme.monoFont(13)
            border = EmptyBorder(Theme.SpacingM, Theme.SpacingM, Theme.SpacingM, Theme.SpacingM)
        }
        return JScrollPane(logArea).apply {
            background = Theme.PanelRaised
            border = BorderFactory.createLineBorder(Theme.BorderSoft)
            preferredSize = Dimension(760, 380)
        }
    }

    private fun buildInput(): JPanel {
        val row = JPanel(BorderLayout(Theme.SpacingS, 0)).apply {
            background = Theme.Background
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BorderSoft),
                EmptyBorder(Theme.SpacingS, Theme.SpacingM, Theme.SpacingS, Theme.SpacingM),
            )
        }
        taskField.apply {
            font = Theme.bodyFont()
            background = Theme.PanelRaised
            foreground = Theme.Text
            caretColor = Theme.Cyan
            toolTipText = "What should the agent accomplish?"
        }
        row.add(taskField, BorderLayout.CENTER)

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, Theme.SpacingS, 0)).apply {
            background = Theme.Background
        }
        stylePrimaryButton(runButton)
        styleQuietButton(stopButton)
        stopButton.isEnabled = false
        buttons.add(runButton)
        buttons.add(stopButton)
        row.add(buttons, BorderLayout.EAST)
        return row
    }

    private fun buildStatusBar(): JPanel {
        val bar = JPanel(BorderLayout()).apply {
            background = Theme.Panel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BorderSoft),
                EmptyBorder(Theme.SpacingXS, Theme.SpacingM, Theme.SpacingXS, Theme.SpacingM),
            )
        }
        statusLabel.apply {
            font = Theme.smallFont()
            foreground = Theme.TextMuted
        }
        bar.add(statusLabel, BorderLayout.WEST)
        return bar
    }

    private fun stylePrimaryButton(b: JButton) {
        b.font = Theme.headingFont()
        b.foreground = Theme.Background
        b.background = Theme.Cyan
        b.isFocusPainted = false
        b.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.Cyan),
            EmptyBorder(Theme.SpacingXS, Theme.SpacingL, Theme.SpacingXS, Theme.SpacingL),
        )
        b.toolTipText = "Start one agent run (per-action approvals still apply)"
    }

    private fun styleQuietButton(b: JButton) {
        b.font = Theme.bodyFont()
        b.foreground = Theme.Text
        b.background = Theme.PanelRaised
        b.isFocusPainted = false
        b.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.Border),
            EmptyBorder(Theme.SpacingXS, Theme.SpacingM, Theme.SpacingXS, Theme.SpacingM),
        )
        b.toolTipText = "STOP the current run at the next boundary"
    }

    // -------------------------------------------------------------- actions

    private fun wireActions() {
        runButton.addActionListener { submitTask() }
        taskField.addActionListener { submitTask() }
        stopButton.addActionListener { controller.stop() }
    }

    /** Submit the current task text; shared by the button, Enter key, tests. */
    internal fun submitTask(): Boolean {
        val started = controller.start(taskField.text)
        if (!started) {
            if (taskField.text.isBlank()) {
                statusLabel.text = "type a task first — nothing was started"
            } else if (controller.isRunning) {
                statusLabel.text = "a run is already active — STOP it first"
            }
        }
        return started
    }

    // ------------------------------------------------------------- observers

    private fun <T> observe(flow: StateFlow<T>, onChange: (T) -> Unit) {
        uiScope.launch {
            flow.collect { value ->
                SwingUtilities.invokeLater { onChange(value) }
            }
        }
    }

    private fun observeAll() {
        observe(controller.phase) { phase -> onPhase(phase) }
        observe(controller.snapshot) { snap -> snap?.let { onSnapshot(it) } }
        observe(controller.activity) { list -> onActivity(list) }
        observe(controller.approval) { prompt ->
            if (prompt != null) {
                statusLabel.text = "approval required [${prompt.risk.label}] ${prompt.reason}"
                statusLabel.foreground = Theme.Warning
            }
        }
    }

    private fun onPhase(phase: GuiPhase) {
        when (phase) {
            is GuiPhase.Idle -> {
                statusLabel.text = "idle"
                statusLabel.foreground = Theme.TextMuted
                runButton.isEnabled = true
                stopButton.isEnabled = false
            }
            is GuiPhase.Running -> {
                lastStepSeen = 0
                lastErrorSeen = null
                modelLabel.text = controller.settingsLine()
                statusLabel.text = "running — ${phase.task.take(80)}"
                statusLabel.foreground = Theme.Cyan
                runButton.isEnabled = false
                stopButton.isEnabled = true
            }
            is GuiPhase.Finished -> {
                statusLabel.text = "finished (exit ${phase.exitCode}) — audit: ${phase.auditPath}"
                statusLabel.foreground = if (phase.exitCode == 0) Theme.Success else Theme.Warning
                runButton.isEnabled = true
                stopButton.isEnabled = false
            }
            is GuiPhase.Failed -> {
                statusLabel.text = "error — ${phase.message}"
                statusLabel.foreground = Theme.Danger
                runButton.isEnabled = true
                stopButton.isEnabled = false
            }
        }
    }

    private fun onSnapshot(snap: RunSnapshot) {
        val steps = snap.steps
        while (lastStepSeen < steps.size) {
            val step = steps[lastStepSeen]
            lastStepSeen++
            val line = buildString {
                append("[step ${step.index}] ")
                append(step.actionName)
                step.actionDetail.takeIf { it.isNotBlank() }?.let { append(" — $it") }
                append(" → ${step.result.take(160)}")
                step.policyDecision?.let { append(" · policy=$it") }
                append('\n')
            }
            appendLine(line)
        }
        when (snap.status) {
            RunStatus.AWAITING_MODEL -> {
                statusLabel.text = "awaiting model…"
                statusLabel.foreground = Theme.ElectricBlue
            }
            RunStatus.ACTING -> {
                statusLabel.text = "acting (step ${snap.stepCount}/${snap.maxSteps})"
                statusLabel.foreground = Theme.ElectricBlue
            }
            else -> Unit
        }
        val err = snap.lastError
        if (err == null) {
            lastErrorSeen = null
        } else if (err != lastErrorSeen) {
            lastErrorSeen = err
            appendLine("[model error] $err\n")
        }
    }

    private fun onActivity(list: List<ActivityEvent>) {
        if (lastActivitySeen > list.size) lastActivitySeen = list.size
        while (lastActivitySeen < list.size) {
            val e = list[lastActivitySeen]
            lastActivitySeen++
            appendLine("[${e.kind.name.lowercase()}] ${e.text}\n")
        }
    }

    /**
     * Plain-text append (JTextArea is not a styled document). Color is applied
     * to the status bar / buttons; the log stays monochrome so this panel
     * constructs cleanly on a headless CI runner.
     */
    private fun appendLine(text: String) {
        val doc = logArea.document
        val cap = 400_000
        if (doc.length > cap) {
            doc.remove(0, doc.length - cap / 2)
            lastStepSeen = 0
        }
        logArea.append(text)
        logArea.caretPosition = doc.length
    }

    /** Cancel observers; the controller itself is owned by the frame. */
    fun shutdown() {
        uiScope.cancel()
    }
}
