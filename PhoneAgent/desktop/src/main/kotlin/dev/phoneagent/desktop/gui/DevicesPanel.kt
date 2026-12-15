package dev.phoneagent.desktop.gui

import dev.phoneagent.collab.CollabNode
import dev.phoneagent.collab.PairingHandshake
import dev.phoneagent.collab.TaskStatus
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridLayout
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.border.EmptyBorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Additive Devices tab. Headless-safe: no JFrame, no dialogs.
 * Listen/connect only start when the user clicks.
 */
class DevicesPanel(
    private val node: CollabNode?,
) : JPanel(BorderLayout()) {

    internal val identityLabel = JLabel("collaboration offline in this session")
    internal val statusLabel = JLabel("not paired")
    internal val pinLabel = JLabel("PIN: —")
    internal val hostField = JTextField()
    internal val pinField = JTextField()
    internal val taskField = JTextField()
    internal val listenToggle = JCheckBox("Accept collaborations")
    internal val proactiveToggle = JCheckBox("Suggest work to the peer (off by default)")
    internal val log = JTextArea()
    private val peerModel = DefaultListModel<String>()
    private val taskModel = DefaultListModel<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        background = Theme.Panel
        border = EmptyBorder(Theme.SpacingS, Theme.SpacingS, Theme.SpacingS, Theme.SpacingS)
        val north = JPanel(GridLayout(0, 1, 0, Theme.SpacingXS)).apply {
            background = Theme.Panel
            add(identityLabel.apply { foreground = Theme.Text; font = Theme.headingFont() })
            add(statusLabel.apply { foreground = Theme.TextMuted; font = Theme.smallFont() })
            add(pinLabel.apply { foreground = Theme.Cyan; font = Theme.monoFont(13) })
        }
        add(north, BorderLayout.NORTH)

        val center = JPanel(BorderLayout(0, Theme.SpacingS)).apply { background = Theme.Panel }

        val form = JPanel(GridLayout(0, 1, 0, Theme.SpacingXS)).apply { background = Theme.Panel }
        form.add(labeled("Peer host:port", hostField))
        form.add(labeled("Pairing PIN", pinField))
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, Theme.SpacingS, 0)).apply { background = Theme.Panel }
        val listenBtn = JButton("Show PIN & listen")
        val joinBtn = JButton("Join")
        val revokeBtn = JButton("Revoke selected")
        val proposeBtn = JButton("Send task to peer")
        val acceptBtn = JButton("Accept selected task")
        val declineBtn = JButton("Decline")
        val cancelBtn = JButton("Cancel task")
        buttons.add(listenBtn)
        buttons.add(joinBtn)
        buttons.add(revokeBtn)
        form.add(buttons)
        form.add(listenToggle.apply { foreground = Theme.Text; isOpaque = false })
        form.add(proactiveToggle.apply { foreground = Theme.Text; isOpaque = false })
        form.add(labeled("Task for the peer", taskField))
        val taskBtns = JPanel(FlowLayout(FlowLayout.LEFT, Theme.SpacingS, 0)).apply { background = Theme.Panel }
        taskBtns.add(proposeBtn)
        taskBtns.add(acceptBtn)
        taskBtns.add(declineBtn)
        taskBtns.add(cancelBtn)
        form.add(taskBtns)

        val lists = JPanel(GridLayout(1, 2, Theme.SpacingS, 0)).apply { background = Theme.Panel }
        val peers = JList(peerModel)
        val tasks = JList(taskModel)
        lists.add(scroll("Paired devices", peers))
        lists.add(scroll("Tasks", tasks))

        log.apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            background = Theme.PanelRaised
            foreground = Theme.Text
            font = Theme.monoFont(12)
        }
        center.add(form, BorderLayout.NORTH)
        center.add(lists, BorderLayout.CENTER)
        center.add(JScrollPane(log).apply { preferredSize = Dimension(200, 90) }, BorderLayout.SOUTH)
        add(center, BorderLayout.CENTER)

        if (node == null) {
            listenBtn.isEnabled = false
            joinBtn.isEnabled = false
            proposeBtn.isEnabled = false
        } else {
            identityLabel.text = "This device ${node.identity().deviceId} · ${node.identity().displayName}"
            refresh()
            node.onEvent { event ->
                SwingUtilities.invokeLater {
                    append(event.toString())
                    refresh()
                }
            }
            listenBtn.addActionListener {
                val n = node
                val pin = PairingHandshake.generatePin()
                pinLabel.text = "PIN: $pin"
                val port = n.prefs.load().listenPort
                n.startListening(port, pin)
                val prefs = n.prefs.load().copy(acceptCollaborations = true)
                n.prefs.save(prefs)
                listenToggle.isSelected = true
                statusLabel.text = "listening on $port"
                append("listening on 0.0.0.0:$port — enter this PIN on the other device")
            }
            joinBtn.addActionListener {
                val spec = hostField.text.trim()
                val pin = pinField.text.trim()
                val parts = spec.split(":")
                if (parts.size != 2 || pin.length < 4) {
                    append("need host:port and a PIN")
                    return@addActionListener
                }
                scope.launch {
                    try {
                        node.connect(parts[0], parts[1].toInt(), pin)
                        SwingUtilities.invokeLater {
                            statusLabel.text = "connected"
                            refresh()
                        }
                    } catch (e: Exception) {
                        SwingUtilities.invokeLater { append("join failed: ${e.message}") }
                    }
                }
            }
            revokeBtn.addActionListener {
                val value = peers.selectedValue ?: return@addActionListener
                val id = value.substringBefore(" ")
                node.revokePeer(id)
                refresh()
            }
            proposeBtn.addActionListener {
                val text = taskField.text
                scope.launch {
                    try {
                        val t = node.propose(text)
                        SwingUtilities.invokeLater {
                            append("proposed ${t.id}")
                            refresh()
                        }
                    } catch (e: Exception) {
                        SwingUtilities.invokeLater { append("propose failed: ${e.message}") }
                    }
                }
            }
            acceptBtn.addActionListener {
                val id = selectedTaskId(tasks) ?: return@addActionListener
                scope.launch {
                    try {
                        node.accept(id)
                    } catch (e: Exception) {
                        SwingUtilities.invokeLater { append("accept failed: ${e.message}") }
                    }
                }
            }
            declineBtn.addActionListener {
                val id = selectedTaskId(tasks) ?: return@addActionListener
                scope.launch { node.decline(id, "declined in UI") }
            }
            cancelBtn.addActionListener {
                val id = selectedTaskId(tasks) ?: return@addActionListener
                scope.launch { node.cancel(id, "cancelled in UI") }
            }
            listenToggle.addActionListener {
                if (!listenToggle.isSelected) node.stopListening()
            }
            proactiveToggle.addActionListener {
                node.prefs.save(node.prefs.load().copy(proactive = proactiveToggle.isSelected))
            }
        }
    }

    internal fun refresh() {
        val n = node ?: return
        peerModel.clear()
        n.pairing.peers().forEach { p ->
            val tag = if (p.revokedAtMs != null) "revoked" else "active"
            peerModel.addElement("${p.deviceId} ${p.displayName} ($tag)")
        }
        taskModel.clear()
        n.tasks.all().forEach { t ->
            taskModel.addElement("${t.id} ${t.status} ${t.title.take(40)}")
        }
        val peer = n.peer
        statusLabel.text = when {
            n.isConnected() -> "connected to ${peer?.displayName ?: peer?.deviceId}"
            else -> "not connected"
        }
        proactiveToggle.isSelected = n.prefs.load().proactive
        val open = n.tasks.open()
        if (open.any { it.status == TaskStatus.PROPOSED && it.assigneeDeviceId == n.identity().deviceId }) {
            statusLabel.text = "incoming proposal — accept or decline"
        }
    }

    private fun selectedTaskId(list: JList<String>): String? =
        list.selectedValue?.substringBefore(" ")

    private fun labeled(label: String, field: JTextField): JPanel {
        field.background = Theme.PanelRaised
        field.foreground = Theme.Text
        field.caretColor = Theme.Cyan
        return JPanel(BorderLayout()).apply {
            background = Theme.Panel
            add(JLabel(label).apply { foreground = Theme.TextMuted; font = Theme.smallFont() }, BorderLayout.NORTH)
            add(field, BorderLayout.CENTER)
        }
    }

    private fun scroll(title: String, list: JList<String>): JPanel {
        list.background = Theme.PanelRaised
        list.foreground = Theme.Text
        return JPanel(BorderLayout()).apply {
            background = Theme.Panel
            border = BorderFactory.createTitledBorder(title)
            add(JScrollPane(list), BorderLayout.CENTER)
        }
    }

    private fun append(line: String) {
        log.append(line)
        log.append("\n")
    }

    fun shutdown() {
        node?.shutdown()
    }
}
