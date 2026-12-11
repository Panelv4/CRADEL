package dev.phoneagent.desktop.gui

import java.awt.BorderLayout
import javax.swing.BorderFactory
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.border.EmptyBorder

/**
 * Live activity: current task, current operation, and a log of events that
 * actually happened. Never fabricates progress.
 */
class ActivityPanel : JPanel(BorderLayout()) {

    internal val currentTask = JLabel("task: —")
    internal val currentOp = JLabel("operation: idle")
    internal val log = JTextArea()
    private var lastSeen = 0

    init {
        background = Theme.Panel
        border = EmptyBorder(Theme.SpacingS, Theme.SpacingS, Theme.SpacingS, Theme.SpacingS)
        val head = JPanel(BorderLayout()).apply {
            background = Theme.Panel
            add(currentTask, BorderLayout.NORTH)
            add(currentOp, BorderLayout.SOUTH)
        }
        currentTask.foreground = Theme.Text
        currentTask.font = Theme.smallFont()
        currentOp.foreground = Theme.TextMuted
        currentOp.font = Theme.smallFont()
        log.apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            background = Theme.PanelRaised
            foreground = Theme.Text
            font = Theme.monoFont(11)
            border = EmptyBorder(Theme.SpacingS, Theme.SpacingS, Theme.SpacingS, Theme.SpacingS)
        }
        add(head, BorderLayout.NORTH)
        add(
            JScrollPane(log).apply {
                border = BorderFactory.createLineBorder(Theme.BorderSoft)
            },
            BorderLayout.CENTER,
        )
    }

    fun showPhase(phase: GuiPhase) {
        when (phase) {
            is GuiPhase.Idle -> {
                currentTask.text = "task: —"
                currentOp.text = "operation: idle"
            }
            is GuiPhase.Running -> {
                currentTask.text = "task: ${phase.task.take(80)}"
                currentOp.text = "operation: running"
            }
            is GuiPhase.Finished -> {
                currentOp.text = "operation: finished (${phase.outcome})"
            }
            is GuiPhase.Failed -> {
                currentOp.text = "operation: error — ${phase.message.take(80)}"
            }
        }
    }

    fun showSnapshot(status: String, step: Int, max: Int) {
        currentOp.text = "operation: $status  step $step/$max"
    }

    fun ingest(events: List<ActivityEvent>) {
        if (lastSeen > events.size) lastSeen = events.size
        while (lastSeen < events.size) {
            val e = events[lastSeen]
            lastSeen++
            log.append("[${e.kind.name.lowercase()}] ${e.text}\n")
        }
        log.caretPosition = log.document.length
    }
}
