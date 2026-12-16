package dev.phoneagent.desktop.gui

import dev.phoneagent.agent.RunSnapshot
import dev.phoneagent.agent.RunStatus
import dev.phoneagent.agent.WakeArm
import dev.phoneagent.desktop.context.ContextPermissionRegistry

import dev.phoneagent.desktop.suggest.PreparedProposal
import dev.phoneagent.desktop.suggest.SuggestionSurfaceController
import java.awt.AWTEvent
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GraphicsEnvironment
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.SwingConstants
import javax.swing.Timer
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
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
 * CRADEL desktop workspace: header (orb + identity), conversation log,
 * task input, and a side pane for activity / suggestions / permissions /
 * settings. Long-running work stays on the controller's dispatcher; this
 * panel only observes StateFlows and marshals to the EDT.
 *
 * Headless-safe: no JFrame and no dialogs, so CI can construct it.
 */
class DesktopGuiPanel(
    private val controller: AgentRunController,
    private val settingsStore: GuiSettingsStore = GuiSettingsStore(),
    private val permissions: ContextPermissionRegistry = ContextPermissionRegistry(),
    suggestions: SuggestionSurfaceController? = null,
    devices: DevicesPanel? = null,
    private val speech: DesktopSpeechClient = DesktopSpeech,
    onExecutePlan: (PreparedProposal) -> Unit = { proposal ->
        val task = buildString {
            append(proposal.summary)
            if (proposal.plan.isNotEmpty()) {
                append('\n')
                proposal.plan.forEach { append("- ").append(it).append('\n') }
            }
        }
        controller.start(task)
    },
) : JPanel(BorderLayout()) {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var lastStepSeen = 0
    private var lastActivitySeen = 0
    private var lastErrorSeen: String? = null

    internal val orb = OrbPanel()
    internal val floatingOrb = FloatingOrbWindow(
        onTalk = { startVoice() },
        onStop = { controller.stop() },
        onHide = { settingsStore.update { it.copy(floatingOrb = false) } },
    )
    internal val activityPanel = ActivityPanel()
    internal val suggestionsPanel = SuggestionsPanel(suggestions, onExecutePlan)
    internal val permissionsPanel = PermissionsPanel(permissions)
    internal val settingsPanel = SettingsPanel(settingsStore) { reduced ->
        orb.reducedMotion = reduced
        floatingOrb.setReducedMotion(reduced)
    }
    internal val devicesPanel = devices ?: DevicesPanel(null)
    internal val lifePanel = LifePanel(settingsStore, memoryDir = { memoryDirOf(settingsStore.value) })

    internal val modelLabel = JLabel("no run yet")
    internal val statusLabel = JLabel("idle")
    internal val logArea = JTextArea()
    internal val taskField = JTextField()
    internal val runButton = JButton("Run")
    internal val talkButton = JButton("Talk")
    internal val stopButton = JButton("Stop")
    internal val hud = LiveDriveHud { controller.stop() }
    @Volatile private var voiceListening = false
    @Volatile private var wakeArmed = false
    private var lastEscAt = 0L
    private val resumeTimer = Timer(500) { controller.setUserHasControl(false) }.apply {
        isRepeats = false
    }
    private val keyDispatcher = KeyEventDispatcher { e ->
        if (e.id == KeyEvent.KEY_PRESSED && e.isControlDown && e.keyCode == KeyEvent.VK_SPACE) {
            startVoice()
            true
        } else if (e.id == KeyEvent.KEY_PRESSED && e.keyCode == KeyEvent.VK_ESCAPE) {
            val now = System.currentTimeMillis()
            if (now - lastEscAt <= 1_000L) {
                controller.stop()
                true
            } else {
                lastEscAt = now
                false
            }
        } else {
            false
        }
    }

    init {
        background = Theme.Background
        border = EmptyBorder(0, 0, 0, 0)
        val tabs = JTabbedPane().apply {
            background = Theme.Panel
            foreground = Theme.Text
            font = Theme.smallFont()
            tabLayoutPolicy = JTabbedPane.SCROLL_TAB_LAYOUT
            addTab("Activity", activityPanel)
            addTab("Suggestions", suggestionsPanel)
            addTab("Permissions", permissionsPanel)
            addTab("Devices", devicesPanel)
            addTab("Life", lifePanel)
            addTab("Settings", JScrollPane(settingsPanel).apply { border = null })
        }
        val header = buildHeader()
        val workspace = JPanel(BorderLayout()).apply {
            background = Theme.Background
            border = EmptyBorder(24, 24, 18, 18)
            val title = JPanel(BorderLayout()).apply {
                background = Theme.Background
                border = EmptyBorder(0, 0, 20, 0)
                add(JLabel("YOUR WORKSPACE").apply {
                    foreground = Theme.Cyan
                    font = Theme.smallFont().deriveFont(java.awt.Font.BOLD)
                }, BorderLayout.NORTH)
                add(JLabel("What are we working on?").apply {
                    foreground = Theme.Text
                    font = java.awt.Font(Theme.FontFamily, java.awt.Font.BOLD, 28)
                    border = EmptyBorder(8, 0, 5, 0)
                }, BorderLayout.CENTER)
                add(JLabel("Give CRADEL a goal. You stay in control of every run.").apply {
                    foreground = Theme.TextMuted
                    font = Theme.bodyFont()
                }, BorderLayout.SOUTH)
            }
            add(title, BorderLayout.NORTH)
            add(buildLog(), BorderLayout.CENTER)
            add(buildInput(), BorderLayout.SOUTH)
        }
        tabs.preferredSize = Dimension(350, 400)
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, workspace, tabs).apply {
            resizeWeight = 0.72
            border = null
            dividerSize = 5
            background = Theme.Background
        }
        add(header, BorderLayout.NORTH)
        add(buildNavigation(tabs), BorderLayout.WEST)
        add(split, BorderLayout.CENTER)
        add(buildStatusBar(), BorderLayout.SOUTH)
        modelLabel.text = controller.settingsLine()
        wireActions()
        observeAll()
        refreshOrb()
        installLiveControls()
        if (settingsStore.value.floatingOrb) floatingOrb.showOnDisplay()
        syncWakeListen()
    }

    // ------------------------------------------------------------------ UI

    private fun buildNavigation(tabs: JTabbedPane): JPanel {
        val nav = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = Theme.Panel
            preferredSize = Dimension(172, 400)
            border = EmptyBorder(25, 12, 18, 12)
        }
        nav.add(JLabel("CONTROL STUDIO").apply {
            foreground = Theme.TextDim
            font = Theme.smallFont().deriveFont(java.awt.Font.BOLD)
            border = EmptyBorder(0, 10, 14, 0)
        })
        val names = listOf("01   Activity", "02   Suggestions", "03   Permissions", "04   Devices", "05   Life", "06   Settings")
        val buttons = names.mapIndexed { index, title ->
            JButton(title).apply {
                horizontalAlignment = SwingConstants.LEFT
                maximumSize = Dimension(Int.MAX_VALUE, 42)
                preferredSize = Dimension(148, 42)
                font = Theme.bodyFont()
                isFocusPainted = false
                isBorderPainted = false
                isOpaque = true
                border = EmptyBorder(0, 10, 0, 10)
                addActionListener { tabs.selectedIndex = index }
            }
        }
        fun refreshNav() {
            buttons.forEachIndexed { index, button ->
                val selected = tabs.selectedIndex == index
                button.background = if (selected) Theme.PanelRaised else Theme.Panel
                button.foreground = if (selected) Theme.Cyan else Theme.TextMuted
            }
        }
        tabs.addChangeListener { refreshNav() }
        buttons.forEach { nav.add(it); nav.add(Box.createVerticalStrut(4)) }
        refreshNav()
        nav.add(Box.createVerticalGlue())
        nav.add(JLabel("DESIGNED FOR CONTROL").apply {
            foreground = Theme.TextDim
            font = Theme.smallFont().deriveFont(9f)
            border = EmptyBorder(0, 10, 0, 0)
        })
        return nav
    }

    private fun buildHeader(): JPanel {
        val header = JPanel(BorderLayout(16, 0)).apply {
            background = Theme.Panel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.Border),
                EmptyBorder(10, 20, 10, 24),
            )
        }
        orb.preferredSize = Dimension(48, 48)
        orb.minimumSize = Dimension(48, 48)
        orb.toolTipText = "CRADEL status. Voice only listens when enabled in Settings."
        header.add(orb, BorderLayout.WEST)
        val titles = JPanel(BorderLayout()).apply {
            background = Theme.Panel
            add(JLabel("C R A D E L").apply {
                font = java.awt.Font(Theme.FontFamily, java.awt.Font.BOLD, 19)
                foreground = Theme.Text
            }, BorderLayout.NORTH)
            modelLabel.apply { font = Theme.smallFont(); foreground = Theme.TextMuted }
            add(modelLabel, BorderLayout.SOUTH)
        }
        header.add(titles, BorderLayout.CENTER)
        header.add(JLabel("CONTROL STUDIO  /  DESKTOP").apply {
            font = Theme.smallFont().deriveFont(java.awt.Font.BOLD)
            foreground = Theme.TextDim
        }, BorderLayout.EAST)
        return header
    }

    private fun buildLog(): JScrollPane {
        logArea.apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            background = Theme.PanelRaised
            foreground = Theme.Text
            caretColor = Theme.Cyan
            font = Theme.bodyFont()
            border = EmptyBorder(Theme.SpacingM, Theme.SpacingM, Theme.SpacingM, Theme.SpacingM)
        }
        return JScrollPane(logArea).apply {
            background = Theme.PanelRaised
            border = BorderFactory.createLineBorder(Theme.BorderSoft)
            preferredSize = Dimension(480, 300)
        }
    }

    private fun buildInput(): JPanel {
        val row = JPanel(BorderLayout(Theme.SpacingS, 0)).apply {
            background = Theme.Background
            border = EmptyBorder(16, 0, 0, 0)
        }
        taskField.apply {
            font = Theme.bodyFont()
            background = Theme.PanelRaised
            foreground = Theme.Text
            caretColor = Theme.Cyan
            toolTipText = "Describe a task, then choose Run. Enter also starts the task."
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.Border), EmptyBorder(12, 12, 12, 12))
        }
        row.add(taskField, BorderLayout.CENTER)

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, Theme.SpacingS, 0)).apply {
            background = Theme.Background
        }
        stylePrimaryButton(runButton)
        styleQuietButton(talkButton)
        styleQuietButton(stopButton)
        stopButton.foreground = Theme.Danger
        stopButton.toolTipText = "Stop the active run"
        talkButton.toolTipText = "Push-to-talk fallback. Prefer: say “CRADEL” then your task. Ctrl+Space."
        stopButton.isEnabled = false
        buttons.add(talkButton)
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
        b.isOpaque = true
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
        b.isOpaque = true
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
        talkButton.addActionListener { startVoice() }
        stopButton.addActionListener { controller.stop() }
    }

    internal fun startVoice() {
        if (voiceListening) return
        if (!speech.isAvailable()) {
            statusLabel.text = "Voice uses Windows Speech. On Windows, say “CRADEL” then your task — or use Talk / Ctrl+Space."
            statusLabel.foreground = Theme.Warning
            return
        }
        voiceListening = true
        talkButton.text = "…"
        talkButton.isEnabled = false
        refreshOrb()
        statusLabel.text = "listening — speak a task"
        statusLabel.foreground = Theme.Warning
        uiScope.launch {
            val result = speech.listen()
            SwingUtilities.invokeLater {
                voiceListening = false
                talkButton.text = "Talk"
                talkButton.isEnabled = true
                refreshOrb()
                val text = result.text?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    taskField.text = text
                    submitTask()
                } else {
                    statusLabel.text = result.error ?: "No speech was recognised."
                    statusLabel.foreground = Theme.TextMuted
                }
            }
        }
    }

    internal fun submitTask(): Boolean {
        if (controller.isRunning) {
            val text = taskField.text.trim()
            if (text.isEmpty()) return false
            controller.bargeIn(text)
            statusLabel.text = "live directive sent — acting on it at the next step"
            return true
        }
        val started = controller.start(taskField.text)
        if (!started) {
            if (taskField.text.isBlank()) {
                statusLabel.text = "type a task first — nothing was started"
            }
        }
        return started
    }

    private fun installLiveControls() {
        if (GraphicsEnvironment.isHeadless()) return
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyDispatcher)
        Toolkit.getDefaultToolkit().addAWTEventListener(
            { ev ->
                if (ev is MouseEvent && ev.id == MouseEvent.MOUSE_MOVED && controller.isRunning) {
                    controller.setUserHasControl(true)
                    resumeTimer.restart()
                }
            },
            AWTEvent.MOUSE_MOTION_EVENT_MASK,
        )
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
        observe(controller.phase) { phase ->
            onPhase(phase)
            activityPanel.showPhase(phase)
            refreshOrb()
            if (phase is GuiPhase.Finished || phase is GuiPhase.Idle) lifePanel.refresh()
        }
        observe(controller.snapshot) { snap ->
            snap?.let { onSnapshot(it) }
            refreshOrb()
        }
        observe(controller.activity) { list ->
            onActivity(list)
            activityPanel.ingest(list)
        }
        observe(controller.approval) { prompt ->
            if (prompt != null) {
                statusLabel.text = "approval required [${prompt.risk.label}] ${prompt.reason}"
                statusLabel.foreground = Theme.Warning
            }
            refreshOrb()
        }
        observe(settingsStore.flow) {
            modelLabel.text = it.modelLine()
            if (it.floatingOrb) floatingOrb.showOnDisplay() else floatingOrb.hide()
            syncWakeListen()
        }
        observe(controller.liveHighlight) { pair ->
            hud.setHighlight(pair?.let { "${it.first} ${it.second}".take(80) } ?: " ")
        }
    }

    private fun refreshOrb() {
        val state = if (voiceListening) {
            OrbState.LISTENING
        } else {
            orbStateOf(controller.phase.value, controller.snapshot.value, controller.approval.value)
        }
        orb.state = state
        floatingOrb.setOrbState(state)
    }

    private fun onPhase(phase: GuiPhase) {
        when (phase) {
            is GuiPhase.Idle -> {
                statusLabel.text = wakeStatusLine() ?: "idle"
                statusLabel.foreground = Theme.TextMuted
                runButton.isEnabled = true
                runButton.text = "Run"
                stopButton.isEnabled = false
                hud.hide()
            }
            is GuiPhase.Running -> {
                lastStepSeen = 0
                lastErrorSeen = null
                modelLabel.text = controller.settingsLine()
                statusLabel.text = "live — ${phase.task.take(80)}"
                statusLabel.foreground = Theme.Cyan
                runButton.isEnabled = true
                runButton.text = "Steer"
                stopButton.isEnabled = true
                hud.setStatus("CRADEL Live · ${phase.task.take(48)}")
                hud.showOnDisplay()
            }
            is GuiPhase.Finished -> {
                statusLabel.text = "finished (exit ${phase.exitCode}) — audit: ${phase.auditPath}"
                statusLabel.foreground = if (phase.exitCode == 0) Theme.Success else Theme.Warning
                runButton.isEnabled = true
                runButton.text = "Run"
                stopButton.isEnabled = false
                hud.hide()
                maybeSpeak(
                    when (val o = phase.outcome) {
                        is dev.phoneagent.agent.RunOutcome.Success -> "Done. ${o.summary}"
                        is dev.phoneagent.agent.RunOutcome.Failed -> "Failed. ${o.reason}"
                        is dev.phoneagent.agent.RunOutcome.TimedOut -> "Timed out. ${o.reason}"
                        is dev.phoneagent.agent.RunOutcome.Aborted -> "Stopped. ${o.reason}"
                        is dev.phoneagent.agent.RunOutcome.NeedsInput -> "Need your input. ${o.question}"
                        dev.phoneagent.agent.RunOutcome.StoppedByUser -> "Stopped."
                    },
                )
            }
            is GuiPhase.Failed -> {
                statusLabel.text = "error — ${phase.message}"
                statusLabel.foreground = Theme.Danger
                runButton.isEnabled = true
                runButton.text = "Run"
                stopButton.isEnabled = false
                hud.hide()
                maybeSpeak("Error. ${phase.message}")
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
            RunStatus.RECOVERING -> {
                statusLabel.text = snap.lastError ?: "Recovering…"
                statusLabel.foreground = Theme.Warning
            }
            RunStatus.ACTING -> {
                statusLabel.text = "acting (step ${snap.stepCount}/${snap.maxSteps})"
                statusLabel.foreground = Theme.ElectricBlue
            }
            else -> Unit
        }
        activityPanel.showSnapshot(snap.status.name.lowercase(), snap.stepCount, snap.maxSteps)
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
            if (e.kind == ActivityEvent.Kind.STEP) continue
            appendLine("[${e.kind.name.lowercase()}] ${e.text}\n")
        }
    }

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

    private fun maybeSpeak(text: String) {
        if (!settingsStore.value.speakResults) return
        uiScope.launch { speech.speak(text) }
    }

    private fun wakeStatusLine(): String? =
        if (wakeArmed) "Say “CRADEL” then your task — microphone is on" else null

    private fun syncWakeListen() {
        if (settingsStore.value.wakeWord && speech.isAvailable()) {
            wakeArmed = speech.startWakeListen { raw ->
                when (val decision = WakeArm.decide(raw)) {
                    is WakeArm.Decision.StartTask ->
                        SwingUtilities.invokeLater { onWakeCommand(decision.task) }
                    WakeArm.Decision.Listening ->
                        SwingUtilities.invokeLater {
                            statusLabel.text = "Listening. Say the task."
                            statusLabel.foreground = Theme.TextMuted
                        }
                    WakeArm.Decision.Pass -> Unit
                }
            }
        } else {
            speech.stopWakeListen()
            wakeArmed = false
        }
        if (controller.phase.value is GuiPhase.Idle && !voiceListening) {
            statusLabel.text = wakeStatusLine() ?: "idle"
            statusLabel.foreground = Theme.TextMuted
        }
    }

    internal fun onWakeCommand(cmd: String) {
        if (cmd.isBlank()) return
        taskField.text = cmd
        submitTask()
    }

    fun shutdown() {
        speech.stopWakeListen()
        wakeArmed = false
        suggestionsPanel.shutdown()
        devicesPanel.shutdown()
        hud.hide()
        floatingOrb.hide()
        voiceListening = false
        talkButton.text = "Talk"
        talkButton.isEnabled = true
        resumeTimer.stop()
        runCatching {
            KeyboardFocusManager.getCurrentKeyboardFocusManager()
                .removeKeyEventDispatcher(keyDispatcher)
        }
        uiScope.cancel()
        orb.reducedMotion = true // stops the timer if it was running
    }
}
