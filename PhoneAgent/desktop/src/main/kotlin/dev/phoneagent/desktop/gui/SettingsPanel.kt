package dev.phoneagent.desktop.gui

import dev.phoneagent.agent.ActionSpeed
import dev.phoneagent.llm.ProviderProtocol
import java.awt.BorderLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JSpinner
import javax.swing.JTextField
import javax.swing.SpinnerNumberModel
import javax.swing.border.EmptyBorder

/**
 * Model / backend / motion settings. The API key lives in a password field
 * and is never copied into the activity log or the model-line header.
 */
class SettingsPanel(
    private val store: GuiSettingsStore,
    private val onReducedMotion: (Boolean) -> Unit,
) : JPanel(BorderLayout()) {

    internal val endpoint = JTextField()
    internal val protocol = JComboBox(ProviderProtocol.entries.toTypedArray())
    internal val model = JTextField()
    internal val apiKey = JPasswordField()
    internal val maxSteps = JSpinner(SpinnerNumberModel(30, 1, 200, 1))
    internal val actionSpeed = JComboBox(ActionSpeed.entries.toTypedArray())
    internal val dryRun = JCheckBox("Dry run (plan only — no actions executed)")
    internal val surface = JComboBox(arrayOf("stub", "cdp", "uia", "ax"))
    internal val cdpUrl = JTextField()
    internal val reducedMotion = JCheckBox("Reduced motion (static status mark)")
    internal val floatingOrb = JCheckBox("Floating status mark (always on top)")
    internal val speakResults = JCheckBox("Speak run results (Windows Speech)")
    internal val wakeWord = JCheckBox("Listen for “CRADEL …” (Windows — microphone stays on)")
    internal val applyButton = JButton("Apply")

    init {
        background = Theme.Panel
        border = EmptyBorder(Theme.SpacingS, Theme.SpacingS, Theme.SpacingS, Theme.SpacingS)
        val form = JPanel(GridBagLayout()).apply { background = Theme.Panel }
        var row = 0
        fun addRow(label: String, field: java.awt.Component) {
            val c = GridBagConstraints().apply {
                gridx = 0; gridy = row; anchor = GridBagConstraints.WEST
                insets = Insets(4, 4, 4, 8)
            }
            form.add(JLabel(label).apply { foreground = Theme.TextMuted; font = Theme.smallFont() }, c)
            form.add(
                field,
                GridBagConstraints().apply {
                    gridx = 1; gridy = row; weightx = 1.0; fill = GridBagConstraints.HORIZONTAL
                    insets = Insets(4, 0, 4, 4)
                },
            )
            row++
        }
        addRow("Endpoint", styleField(endpoint))
        addRow("Protocol", protocol)
        addRow("Model", styleField(model))
        addRow("API key (not shown in logs)", styleField(apiKey))
        addRow("Max steps", maxSteps)
        addRow("Action speed", actionSpeed)
        addRow("Surface", surface)
        addRow("CDP URL", styleField(cdpUrl))
        dryRun.foreground = Theme.Text
        dryRun.background = Theme.Panel
        dryRun.font = Theme.smallFont()
        reducedMotion.foreground = Theme.Text
        reducedMotion.background = Theme.Panel
        reducedMotion.font = Theme.smallFont()
        floatingOrb.foreground = Theme.Text
        floatingOrb.background = Theme.Panel
        floatingOrb.font = Theme.smallFont()
        speakResults.foreground = Theme.Text
        speakResults.background = Theme.Panel
        speakResults.font = Theme.smallFont()
        wakeWord.foreground = Theme.Text
        wakeWord.background = Theme.Panel
        wakeWord.font = Theme.smallFont()
        form.add(
            dryRun,
            GridBagConstraints().apply {
                gridx = 0; gridy = row; gridwidth = 2; anchor = GridBagConstraints.WEST
                insets = Insets(8, 4, 4, 4)
            },
        )
        row++
        form.add(
            reducedMotion,
            GridBagConstraints().apply {
                gridx = 0; gridy = row; gridwidth = 2; anchor = GridBagConstraints.WEST
                insets = Insets(4, 4, 4, 4)
            },
        )
        row++
        form.add(
            floatingOrb,
            GridBagConstraints().apply {
                gridx = 0; gridy = row; gridwidth = 2; anchor = GridBagConstraints.WEST
                insets = Insets(4, 4, 4, 4)
            },
        )
        row++
        form.add(
            speakResults,
            GridBagConstraints().apply {
                gridx = 0; gridy = row; gridwidth = 2; anchor = GridBagConstraints.WEST
                insets = Insets(4, 4, 4, 4)
            },
        )
        row++
        form.add(
            wakeWord,
            GridBagConstraints().apply {
                gridx = 0; gridy = row; gridwidth = 2; anchor = GridBagConstraints.WEST
                insets = Insets(4, 4, 4, 4)
            },
        )

        applyButton.font = Theme.headingFont()
        applyButton.foreground = Theme.Background
        applyButton.background = Theme.Cyan
        applyButton.isFocusPainted = false
        applyButton.addActionListener { apply() }
        reducedMotion.addActionListener { onReducedMotion(reducedMotion.isSelected) }
        floatingOrb.addActionListener { store.update { it.copy(floatingOrb = floatingOrb.isSelected) } }
        speakResults.addActionListener { store.update { it.copy(speakResults = speakResults.isSelected) } }
        wakeWord.addActionListener { store.update { it.copy(wakeWord = wakeWord.isSelected) } }

        val note = JLabel(
            "<html>Non-secret settings are saved on this computer. Keys stay in memory for this session. They are never written to disk " +
                "or printed in the activity log. Surface <b>uia</b> is Windows UI Automation, " +
                "<b>ax</b> is macOS Accessibility (tree-first). <b>cdp</b> is Chromium. " +
                "<b>stub</b> records only.</html>",
        ).apply {
            foreground = Theme.TextDim
            font = Theme.smallFont()
        }
        add(form, BorderLayout.NORTH)
        add(note, BorderLayout.CENTER)
        add(applyButton, BorderLayout.SOUTH)
        load()
    }

    internal fun load() {
        val s = store.value
        endpoint.text = s.endpoint
        protocol.selectedItem = s.protocol
        model.text = s.model
        apiKey.text = s.apiKey ?: ""
        maxSteps.value = s.maxSteps
        actionSpeed.selectedItem = s.actionSpeed
        dryRun.isSelected = s.dryRun
        surface.selectedItem = s.surface
        cdpUrl.text = s.cdpUrl
        floatingOrb.isSelected = s.floatingOrb
        speakResults.isSelected = s.speakResults
        wakeWord.isSelected = s.wakeWord
    }

    internal fun apply() {
        val keyChars = apiKey.password
        val key = String(keyChars).ifBlank { null }
        keyChars.fill('\u0000')
        store.update {
            it.copy(
                endpoint = endpoint.text.trim(),
                protocol = protocol.selectedItem as ProviderProtocol,
                model = model.text.trim().ifBlank { it.model },
                apiKey = key,
                maxSteps = (maxSteps.value as Number).toInt(),
                actionSpeed = actionSpeed.selectedItem as ActionSpeed,
                dryRun = dryRun.isSelected,
                surface = surface.selectedItem as String,
                cdpUrl = cdpUrl.text.trim().ifBlank { it.cdpUrl },
                floatingOrb = floatingOrb.isSelected,
                speakResults = speakResults.isSelected,
                wakeWord = wakeWord.isSelected,
            )
        }
    }

    private fun styleField(f: javax.swing.text.JTextComponent): javax.swing.text.JTextComponent {
        f.background = Theme.PanelRaised
        f.foreground = Theme.Text
        f.caretColor = Theme.Cyan
        f.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.Border),
            EmptyBorder(4, 6, 4, 6),
        )
        f.font = Theme.bodyFont()
        return f
    }
}
