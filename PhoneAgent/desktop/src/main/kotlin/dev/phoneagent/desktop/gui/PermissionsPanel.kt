package dev.phoneagent.desktop.gui

import dev.phoneagent.desktop.context.CdpBrowserProvider
import dev.phoneagent.desktop.context.ContextPermission
import dev.phoneagent.desktop.context.ContextPermissionRegistry
import dev.phoneagent.desktop.context.SharePolicy
import dev.phoneagent.desktop.context.TaskStateProvider
import dev.phoneagent.desktop.context.WorkspaceProvider
import java.awt.BorderLayout
import java.awt.GridLayout
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.border.EmptyBorder

/**
 * Honest permission UI over the existing [ContextPermissionRegistry].
 * Missing = denied. Device sharing is not a desktop capability and is
 * labelled as such rather than faked.
 */
class PermissionsPanel(
    private val registry: ContextPermissionRegistry,
) : JPanel(BorderLayout()) {

    internal val taskStatus = JLabel()
    internal val browserStatus = JLabel()
    internal val workspaceStatus = JLabel()
    internal val deviceStatus = JLabel("device sharing: not available on desktop")

    init {
        background = Theme.Panel
        border = EmptyBorder(Theme.SpacingS, Theme.SpacingS, Theme.SpacingS, Theme.SpacingS)
        val intro = JLabel(
            "<html>CRADEL desktop can only see what you grant. Missing = denied.<br>" +
                "Revoke at any time. Browser access needs a CDP surface; workspace " +
                "needs an explicit root.</html>",
        ).apply {
            foreground = Theme.TextMuted
            font = Theme.smallFont()
        }
        val rows = JPanel(GridLayout(0, 1, 0, Theme.SpacingS)).apply {
            background = Theme.Panel
            add(row("Task state", TaskStateProvider.ID, taskStatus, "the current run's own state"))
            add(row("Browser (CDP)", CdpBrowserProvider.ID, browserStatus, "active tab via DevTools"))
            add(row("Workspace", WorkspaceProvider.ID, workspaceStatus, "an explicit folder root"))
        }
        deviceStatus.foreground = Theme.TextDim
        deviceStatus.font = Theme.smallFont()
        add(intro, BorderLayout.NORTH)
        add(rows, BorderLayout.CENTER)
        add(deviceStatus, BorderLayout.SOUTH)
        refresh()
    }

    internal fun refresh() {
        val now = System.currentTimeMillis()
        fun label(id: String): String {
            val permitted = registry.isPermitted(id, now)
            val p = registry.get(id)
            return when {
                p == null -> "denied (not granted)"
                p.revokedAtMs != null -> "revoked"
                permitted -> "granted · ${p.sharePolicy.name.lowercase().replace('_', ' ')}"
                else -> "denied"
            }
        }
        taskStatus.text = label(TaskStateProvider.ID)
        browserStatus.text = label(CdpBrowserProvider.ID)
        workspaceStatus.text = label(WorkspaceProvider.ID)
    }

    private fun row(title: String, id: String, status: JLabel, hint: String): JPanel {
        val panel = JPanel(BorderLayout(Theme.SpacingS, 0)).apply {
            background = Theme.PanelRaised
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BorderSoft),
                EmptyBorder(Theme.SpacingS, Theme.SpacingS, Theme.SpacingS, Theme.SpacingS),
            )
        }
        val left = JPanel(BorderLayout()).apply {
            background = Theme.PanelRaised
            add(JLabel(title).apply { foreground = Theme.Text; font = Theme.headingFont() }, BorderLayout.NORTH)
            add(JLabel(hint).apply { foreground = Theme.TextDim; font = Theme.smallFont() }, BorderLayout.SOUTH)
        }
        status.foreground = Theme.TextMuted
        status.font = Theme.smallFont()
        val grant = JButton("Grant").also { style(it) }
        val revoke = JButton("Revoke").also { style(it) }
        grant.addActionListener {
            registry.set(
                ContextPermission(
                    providerId = id,
                    observe = true,
                    sharePolicy = SharePolicy.LOCAL_ONLY,
                ),
            )
            refresh()
        }
        revoke.addActionListener {
            registry.revoke(id, System.currentTimeMillis())
            refresh()
        }
        val buttons = JPanel(GridLayout(1, 2, Theme.SpacingXS, 0)).apply {
            background = Theme.PanelRaised
            add(grant)
            add(revoke)
        }
        val right = JPanel(BorderLayout()).apply {
            background = Theme.PanelRaised
            add(status, BorderLayout.NORTH)
            add(buttons, BorderLayout.SOUTH)
        }
        panel.add(left, BorderLayout.CENTER)
        panel.add(right, BorderLayout.EAST)
        return panel
    }

    private fun style(b: JButton) {
        b.font = Theme.smallFont()
        b.foreground = Theme.Text
        b.background = Theme.Panel
        b.isFocusPainted = false
    }
}
