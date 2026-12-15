package dev.phoneagent.desktop.gui

import dev.phoneagent.desktop.connectors.CanvasClient
import dev.phoneagent.desktop.connectors.DailyApps
import dev.phoneagent.desktop.memory.TaskLog
import dev.phoneagent.desktop.memory.UserMemory
import java.awt.BorderLayout
import java.awt.Desktop
import java.awt.FlowLayout
import java.awt.GraphicsEnvironment
import java.awt.GridLayout
import java.io.File
import java.net.URI
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.border.EmptyBorder

/**
 * Daily-life tab: Absorb → user.md, tasks.md, Gmail/Canvas identity.
 * Headless-safe (no dialogs). Tokens stay in the password field / store —
 * never copied into user.md.
 */
class LifePanel(
    private val store: GuiSettingsStore,
    private val memoryDir: () -> File,
    private val home: File = File(System.getProperty("user.home") ?: "."),
) : JPanel(BorderLayout()) {

    internal val absorbButton = JButton("Absorb")
    internal val status = JLabel("local memory — press Absorb to learn names, not the whole disk")
    internal val gmail = JTextField()
    internal val canvasUrl = JTextField()
    internal val canvasToken = JPasswordField()
    internal val preview = JTextArea()
    internal val tasksView = JTextArea()

    init {
        background = Theme.Panel
        border = EmptyBorder(Theme.SpacingS, Theme.SpacingS, Theme.SpacingS, Theme.SpacingS)
        val intro = JLabel(
            "<html>Absorb reads <b>Desktop / Documents / Downloads names</b> only — " +
                "not the whole PC, not passwords. Connect Gmail (identity) and Canvas " +
                "(API token, in memory). Open daily apps in the browser.</html>",
        ).apply {
            foreground = Theme.TextMuted
            font = Theme.smallFont()
        }
        absorbButton.font = Theme.headingFont()
        absorbButton.foreground = Theme.Background
        absorbButton.background = Theme.Cyan
        absorbButton.isFocusPainted = false
        absorbButton.addActionListener { absorb() }
        status.foreground = Theme.TextDim
        status.font = Theme.smallFont()

        val top = JPanel(BorderLayout(Theme.SpacingS, Theme.SpacingS)).apply {
            background = Theme.Panel
            add(intro, BorderLayout.NORTH)
            val row = JPanel(FlowLayout(FlowLayout.LEFT, Theme.SpacingS, 0)).apply {
                background = Theme.Panel
                add(absorbButton)
                add(status)
            }
            add(row, BorderLayout.SOUTH)
        }

        val form = JPanel(GridLayout(0, 1, 0, 4)).apply {
            background = Theme.Panel
            add(field("Gmail address", gmail))
            add(field("Canvas URL", canvasUrl))
            add(field("Canvas token (not saved to disk)", canvasToken))
            val apps = JPanel(FlowLayout(FlowLayout.LEFT, Theme.SpacingXS, 0)).apply {
                background = Theme.Panel
            }
            for (app in DailyApps.ALL) {
                val b = JButton(app.title).also { styleQuiet(it) }
                b.addActionListener { openUrl(app.url) }
                apps.add(b)
            }
            add(apps)
        }

        preview.apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            background = Theme.PanelRaised
            foreground = Theme.Text
            font = Theme.monoFont(12)
            border = EmptyBorder(6, 6, 6, 6)
        }
        tasksView.apply {
            isEditable = false
            background = Theme.PanelRaised
            foreground = Theme.Text
            font = Theme.monoFont(12)
            border = EmptyBorder(6, 6, 6, 6)
        }

        val body = JPanel(GridLayout(1, 2, Theme.SpacingS, 0)).apply {
            background = Theme.Panel
            add(JScrollPane(preview).also { it.border = BorderFactory.createTitledBorder("user.md") })
            add(JScrollPane(tasksView).also { it.border = BorderFactory.createTitledBorder("tasks.md") })
        }

        add(top, BorderLayout.NORTH)
        add(form, BorderLayout.CENTER)
        add(body, BorderLayout.SOUTH)
        loadFields()
        refresh()
    }

    internal fun absorb(interactive: Boolean = !GraphicsEnvironment.isHeadless()): File? {
        if (interactive) {
            val ok = JOptionPane.showConfirmDialog(
                this,
                "Absorb looks at Desktop, Documents, and Downloads file names only.\n" +
                    "Not the whole disk. Not passwords. Not .ssh / .env.\nContinue?",
                "CRADEL Absorb",
                JOptionPane.OK_CANCEL_OPTION,
            )
            if (ok != JOptionPane.OK_OPTION) return null
        }
        persistIdentity()
        val s = store.value
        val canvasHost = CanvasClient.normalizeBase(s.canvasUrl)?.let {
            runCatching {
                val tok = s.canvasToken
                if (tok.isNullOrBlank()) it
                else CanvasClient.fetchSelf(it, tok)?.let { self -> "${self.name} @ ${self.host}" } ?: it
            }.getOrDefault(it)
        }
        val dir = memoryDir()
        val snap = UserMemory.scanHome(
            home = home,
            gmail = s.gmailAddress.ifBlank { null },
            canvas = canvasHost,
        )
        val file = UserMemory.absorb(dir, snap)
        status.text = "wrote ${file.absolutePath}"
        status.foreground = Theme.Success
        refresh()
        return file
    }

    internal fun refresh() {
        val dir = memoryDir()
        preview.text = UserMemory.load(dir).ifBlank { "(no user.md yet — press Absorb)" }
        tasksView.text = TaskLog.load(dir).ifBlank { "(no tasks yet)" }
    }

    private fun persistIdentity() {
        val chars = canvasToken.password
        val token = String(chars).ifBlank { null }
        chars.fill('\u0000')
        store.update {
            it.copy(
                gmailAddress = gmail.text.trim(),
                canvasUrl = canvasUrl.text.trim(),
                canvasToken = token ?: it.canvasToken,
            )
        }
    }

    private fun loadFields() {
        val s = store.value
        gmail.text = s.gmailAddress
        canvasUrl.text = s.canvasUrl
        canvasToken.text = s.canvasToken ?: ""
    }

    private fun field(label: String, field: java.awt.Component): JPanel {
        field.background = Theme.PanelRaised
        field.foreground = Theme.Text
        field.font = Theme.bodyFont()
        return JPanel(BorderLayout(Theme.SpacingS, 0)).apply {
            background = Theme.Panel
            add(JLabel(label).apply { foreground = Theme.TextMuted; font = Theme.smallFont() }, BorderLayout.WEST)
            add(field, BorderLayout.CENTER)
        }
    }

    private fun styleQuiet(b: JButton) {
        b.font = Theme.smallFont()
        b.foreground = Theme.Text
        b.background = Theme.PanelRaised
        b.isFocusPainted = false
    }

    private fun openUrl(url: String) {
        if (GraphicsEnvironment.isHeadless()) return
        runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
            }
        }
    }
}
